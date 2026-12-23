package com.achooluv.nikonlink

import android.app.Application
import android.net.Network
import android.util.LruCache
import com.achooluv.nikonlink.camera.CameraFile
import com.achooluv.nikonlink.camera.CameraIdentity
import com.achooluv.nikonlink.camera.CameraProfile
import com.achooluv.nikonlink.camera.FileKind
import com.achooluv.nikonlink.data.AdaptivePreviewController
import com.achooluv.nikonlink.data.ConnectMode
import com.achooluv.nikonlink.data.SettingsStore
import com.achooluv.nikonlink.data.TransferQuality
import com.achooluv.nikonlink.data.shareJpegName
import com.achooluv.nikonlink.net.CameraWifi
import com.achooluv.nikonlink.net.LanScanner
import com.achooluv.nikonlink.ptp.Ptp
import com.achooluv.nikonlink.ptp.PtpEvent
import com.achooluv.nikonlink.ptp.PtpIpClient
import com.achooluv.nikonlink.ptp.parseNikonEvents
import com.achooluv.nikonlink.service.ConnectionService
import com.achooluv.nikonlink.transfer.CameraDiscovery
import com.achooluv.nikonlink.transfer.Downloader
import com.achooluv.nikonlink.transfer.expandRawJpegPairs
import com.achooluv.nikonlink.transfer.preferJpegSiblings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

/** Connection lifecycle as the UI sees it. */
sealed interface ConnState {
    data object Idle : ConnState
    data class Connecting(val step: String) : ConnState
    data class Connected(val model: String) : ConnState
    data class Reconnecting(val attempt: Int, val waitSeconds: Int) : ConnState
    data class Error(val message: String) : ConnState
}

/** Metadata pulled from the newest photo on the card. */
data class CameraExtras(
    val lens: String? = null,
    val exposure: String? = null,
    val shutterCount: Int? = null,
)

/** Shown when Wi-Fi station mode cannot find a camera on the current LAN. */
private const val STA_NOT_FOUND =
    "没在局域网里找到相机：确认相机和手机连的是同一个路由器 Wi-Fi，且路由器没有开启「AP 隔离」；" +
        "也可以点「手动 IP」直接填相机地址。"

/** Exponential backoff (seconds) used while re-establishing a dropped link. */
internal fun reconnectDelaySeconds(attempt: Int): Int {
    val schedule = intArrayOf(1, 2, 4, 8, 16, 30)
    return schedule[(attempt - 1).coerceIn(0, schedule.lastIndex)]
}

private const val PAGE_SIZE = 24

/**
 * Single source of truth for the camera link, the library and transfers.
 * Lives for the whole process so the PTP/IP session survives configuration
 * changes and activity restarts.
 */
class NikonLinkRepository private constructor(private val app: Application) {

    val settings = SettingsStore(app)
    init {
        // v3 defaults: every remote tool hidden, preview at 流畅.
        settings.applyToolDefaultsOnce()
    }

    val wifi = CameraWifi(app)
    private val downloader = Downloader(app, settings)
    // Stable identity: the camera remembers the pairing by this name, so it must not
    // change between versions (the version used to be part of it).
    private val client = PtpIpClient("NikonLink (Android)")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow<ConnState>(ConnState.Idle)
    val state: StateFlow<ConnState> = _state

    private val _identity = MutableStateFlow<CameraIdentity?>(null)
    val identity: StateFlow<CameraIdentity?> = _identity

    private val _profile = MutableStateFlow<CameraProfile?>(null)
    val profile: StateFlow<CameraProfile?> = _profile

    private val _files = MutableStateFlow<List<CameraFile>>(emptyList())
    val files: StateFlow<List<CameraFile>> = _files

    private val _libraryBusy = MutableStateFlow(false)
    val libraryBusy: StateFlow<Boolean> = _libraryBusy

    private val _hasMore = MutableStateFlow(false)
    val hasMore: StateFlow<Boolean> = _hasMore

    private val _progress = MutableStateFlow(Downloader.Progress())
    val progress: StateFlow<Downloader.Progress> = _progress

    /** Bumped whenever a file finishes so the grid can refresh its "downloaded" badges. */
    private val _importsVersion = MutableStateFlow(0)
    val importsVersion: StateFlow<Int> = _importsVersion

    /** False when the body refuses the PTP/IP event channel (auto-pull is then unavailable). */
    private val _eventsSupported = MutableStateFlow(true)
    val eventsSupported: StateFlow<Boolean> = _eventsSupported

    /** Files that failed in the last batch, so the browse screen can offer a retry. */
    private val _failedFiles = MutableStateFlow<List<CameraFile>>(emptyList())
    val failedFiles: StateFlow<List<CameraFile>> = _failedFiles

    /** MediaStore URI of the most recently imported file ("open in gallery"). */
    private val _lastUri = MutableStateFlow<String?>(null)
    val lastUri: StateFlow<String?> = _lastUri

    /** Lens / exposure / shutter count read from the newest photo's EXIF header. */
    private val _extras = MutableStateFlow<CameraExtras?>(null)
    val extras: StateFlow<CameraExtras?> = _extras

    private val thumbnailCache = object : LruCache<Int, ByteArray>(8 * 1024 * 1024) {
        override fun sizeOf(key: Int, value: ByteArray): Int = value.size
    }

    private val thumbMutex = Mutex()
    private val downloadMutex = Mutex()
    private val pairingMutex = Mutex()

    /** Progress of the smart-device pairing (SnapBridge-compatible registration). */
    enum class PairingState { Idle, Running, Done, Failed }

    private val _pairing = MutableStateFlow(PairingState.Idle)
    val pairing: StateFlow<PairingState> = _pairing

    private val _pairingNote = MutableStateFlow<String?>(null)
    val pairingNote: StateFlow<String?> = _pairingNote

    /**
     * Registers this phone on the camera the way SnapBridge does, so the body keeps
     * the network profile and stops showing its connection wizard. The camera must
     * be sitting on the pairing screen; the user confirms on the body.
     */
    fun pairCamera() {
        if (_state.value !is ConnState.Connected) {
            _pairing.value = PairingState.Failed
            _pairingNote.value = "先在连接页连上相机，再执行配对"
            return
        }
        val profile = _profile.value
        if (profile != null && !profile.supportsPtpPairing) {
            val model = _identity.value?.model.orEmpty().ifBlank { "当前相机" }
            _pairing.value = PairingState.Failed
            _pairingNote.value = "$model（EXPEED 6 机型）没有 PTP 配对指令，不需要配对；直接保持 Wi-Fi 连接即可"
            Diagnostics.log("配对跳过：$model 不支持 PTP 配对操作")
            return
        }
        scope.launch {
            pairingMutex.withLock {
                _pairing.value = PairingState.Running
                _pairingNote.value = "正在配对，若相机弹出确认请按 OK…"
                try {
                    val code = client.pairAsSmartDevice()
                    _pairing.value = PairingState.Done
                    _pairingNote.value = if (code.isNotBlank()) {
                        "配对完成（配对码 $code），相机应已显示已连接"
                    } else {
                        "配对完成，相机应已显示已连接"
                    }
                    Diagnostics.log("配对完成，配对码=$code")
                } catch (e: Exception) {
                    _pairing.value = PairingState.Failed
                    _pairingNote.value = "配对失败：${humanError(e)}"
                    Diagnostics.log("配对失败：${humanError(e)}")
                }
            }
        }
    }

    fun clearPairingNote() {
        _pairing.value = PairingState.Idle
        _pairingNote.value = null
    }

    /** State of the remote shutter button on the capture screen. */
    enum class CaptureState { Idle, Busy, Done, Failed }

    private val _captureState = MutableStateFlow(CaptureState.Idle)
    val captureState: StateFlow<CaptureState> = _captureState

    private val _captureNote = MutableStateFlow<String?>(null)
    val captureNote: StateFlow<String?> = _captureNote

    /** Completed by the 0xC101 event when a remote shot lands in SDRAM. */
    @Volatile
    private var sdramLatch: CompletableDeferred<Int?>? = null

    /** True while a release is in flight; heartbeats and retries must not interfere. */
    @Volatile
    private var captureInFlight = false

    /**
     * Remote shutter (op 0x9207). The body takes about a second to expose, so the
     * call runs on the IO scope and the UI disables the button while [CaptureState.Busy].
     */
    fun capture() {
        if (_state.value !is ConnState.Connected) {
            _captureState.value = CaptureState.Failed
            _captureNote.value = "相机未连接"
            return
        }
        if (_captureState.value == CaptureState.Busy) return
        scope.launch { captureOnce() }
    }

    /** One release, awaited. Shared by the shutter button and interval shooting. */
    private suspend fun captureOnce(useSelfTimer: Boolean = true) {
            _captureState.value = CaptureState.Busy
            val waitSeconds = if (useSelfTimer) settings.selfTimerSeconds.value else 0
            if (waitSeconds > 0) {
                for (left in waitSeconds downTo 1) {
                    _captureNote.value = "${left} 秒后拍摄…"
                    delay(1000)
                }
            }
            _captureNote.value = "正在拍摄…"
            try {
                captureInFlight = true
                liveViewPaused = true
                var fresh: Int? = null
                var triggered = false
                // Snapshot before the release so the fallback can only return a new
                // object; null means the body refused to enumerate and verification
                // is impossible.
                val before = snapshotHandles()
                val attempts = listOf<Pair<String, () -> Unit>>(
                    "0x9207 存卡" to { client.capture(release = Ptp.NIKON_CAPTURE_NO_AF, destination = Ptp.NIKON_RELEASE_TO_CARD) },
                    "0x9207 存SDRAM" to { client.capture(release = Ptp.NIKON_CAPTURE_NO_AF, destination = Ptp.NIKON_RELEASE_TO_SDRAM) },
                    "0x90C0 拍SDRAM" to { client.captureSdram() },
                )
                for ((label, send) in attempts) {
                    val (sent, handle) = shootAndWait(before, label, send)
                    if (sent) {
                        triggered = true
                        fresh = handle
                        break
                    }
                }
                if (fresh != null) {
                    // Show the small thumbnail immediately (fast), then swap in the
                    // large one in the background so the page is not waiting on 0x90C4.
                    _captureState.value = CaptureState.Done
                    _captureNote.value = "已拍摄"
                    _lastShot.value = runCatching { client.thumbnail(fresh) }.getOrNull()
                    Diagnostics.log("遥控拍摄成功，handle=$fresh")
                    runCatching { refreshRemoteInfo() }
                    val handle = fresh
                    scope.launch {
                        repeat(3) {
                            val big = runCatching { client.largeThumbnail(handle) }.getOrNull()
                            if (big != null) {
                                _lastShot.value = big
                                return@launch
                            }
                            delay(300)
                        }
                    }
                } else if (triggered) {
                    // The release was accepted; a slow exposure (long shutter +
                    // noise reduction) can take many seconds before the event.
                    _captureState.value = CaptureState.Done
                    _captureNote.value = "已触发拍摄，长曝光/降噪可能要等几秒"
                    Diagnostics.log("遥控拍摄：已触发但未在等待时间内收到照片")
                } else {
                    _captureState.value = CaptureState.Failed
                    _captureNote.value = "相机没有接受拍摄指令，检查挡位（M/A/P/S）与存储卡"
                    Diagnostics.log("遥控拍摄：三种指令都被拒绝")
                }
            } catch (e: Exception) {
                _captureState.value = CaptureState.Failed
                _captureNote.value = "拍摄失败：${humanError(e)}"
                Diagnostics.log("遥控拍摄失败：${humanError(e)}")
            } finally {
                captureInFlight = false
                liveViewPaused = false
                // Never leave the button stuck on "拍摄中" if something cancelled us.
                if (_captureState.value == CaptureState.Busy) {
                    _captureState.value = CaptureState.Failed
                    _captureNote.value = "拍摄超时，请重试"
                }
            }
    }

    // ------------------------------------------------------- interval shooting

    data class IntervalState(val running: Boolean = false, val shot: Int = 0, val total: Int = 0)

    private val _interval = MutableStateFlow(IntervalState())
    val interval: StateFlow<IntervalState> = _interval
    private var intervalJob: Job? = null

    /** Fires [count] shots every [seconds] seconds; count <= 0 means until stopped. */
    fun startInterval(seconds: Int, count: Int) {
        if (intervalJob?.isActive == true) return
        intervalJob = scope.launch {
            val unlimited = count <= 0
            val limit = if (unlimited) Int.MAX_VALUE else count
            var shot = 0
            try {
                while (shot < limit) {
                    // Never overlap a manual release or keep firing after a drop.
                    while (_captureState.value == CaptureState.Busy) delay(200)
                    if (_state.value !is ConnState.Connected) break
                    shot++
                    _interval.value = IntervalState(true, shot, if (unlimited) 0 else limit)
                    captureOnce(useSelfTimer = false)
                    if (shot >= limit) break
                    delay(seconds.coerceAtLeast(1) * 1000L)
                }
            } finally {
                _interval.value = IntervalState(false, shot, if (unlimited) 0 else limit)
                if (shot >= limit) _captureNote.value = "间隔拍摄完成（$shot 张）"
                else _captureNote.value = "间隔拍摄已停止（$shot 张）"
                Diagnostics.log("间隔拍摄结束 shot=$shot limit=$limit")
            }
        }
    }

    fun stopInterval() {
        intervalJob?.cancel()
        intervalJob = null
    }

    private var burstJob: Job? = null

    /** Press-and-hold shutter: keep triggering while the finger stays down. */
    /** True only when the body is set to continuous drive. */
    fun isBurstDrive(): Boolean = _controls.value.firstOrNull { it.key == "drive" }?.current == 2

    /** Reads drive mode from the body so a stale cached control cannot mis-gate burst. */
    suspend fun driveIsContinuousNow(): Boolean = withContext(Dispatchers.IO) {
        // Prefer the cached control (already verified working); reading the body is a fallback.
        _controls.value.firstOrNull { it.key == "drive" }?.let { return@withContext it.current == 2 }
        val raw = runCatching { client.readProp(0x5013) }.getOrNull()
        if (raw != null && raw.size >= 2) {
            val value = (raw[0].toInt() and 0xFF) or ((raw[1].toInt() and 0xFF) shl 8)
            Diagnostics.log("驱动读取 0x5013=$value")
            value == 2
        } else {
            isBurstDrive()
        }
    }

    fun startBurst() {
        if (burstJob?.isActive == true) return
        burstJob = scope.launch {
            var fired = 0
            var misses = 0
            val deadline = System.currentTimeMillis() + 15_000
            _captureState.value = CaptureState.Busy
            _captureNote.value = "连拍中…"
            try {
                while (isActive) {
                    if (System.currentTimeMillis() > deadline) break
                    if (_state.value !is ConnState.Connected) break
                    val result = runCatching {
                        client.capture(release = Ptp.NIKON_CAPTURE_NO_AF, destination = Ptp.NIKON_RELEASE_TO_CARD)
                    }
                    if (result.isSuccess) {
                        fired++
                        misses = 0
                        _captureNote.value = "连拍中…（$fired 张）"
                    } else {
                        misses++
                        if (misses >= 8) break
                        delay(150)
                        continue
                    }
                    delay(70)
                }
            } finally {
                liveViewPaused = false
                _captureState.value = if (fired > 0) CaptureState.Done else CaptureState.Failed
                _captureNote.value = if (fired > 0) "连拍结束（$fired 张）" else "连拍未能触发"
                Diagnostics.log("连拍结束，共 $fired 张")
            }
        }
    }

    fun stopBurst() {
        burstJob?.cancel()
        burstJob = null
    }

    fun resetCaptureState() {
        _captureState.value = CaptureState.Idle
        _captureNote.value = null
    }

    /** Remote-mode lifecycle for the capture screen. */
    enum class RemoteState { Idle, Starting, Ready, Failed }

    private val _remote = MutableStateFlow(RemoteState.Idle)

    /** Thumbnail of the last frame this app shot, shown as a capture preview. */
    private val _lastShot = MutableStateFlow<ByteArray?>(null)
    val lastShot: StateFlow<ByteArray?> = _lastShot

    /** Latest live-view JPEG while the remote page is open. */
    private val _preview = MutableStateFlow<ByteArray?>(null)
    val preview: StateFlow<ByteArray?> = _preview

    /** Live-view pipeline state, for the page's status line. */
    enum class LiveViewState { Idle, Starting, Running, Failed }
    private val _liveView = MutableStateFlow(LiveViewState.Idle)
    val liveView: StateFlow<LiveViewState> = _liveView

    /** Currently applied live-view quality (0 流畅 / 1 标准 / 2 高画质). */
    private val _previewLevel = MutableStateFlow(0)
    val previewLevel: StateFlow<Int> = _previewLevel

    /** Level picked by [AdaptivePreviewController] while auto quality is on. */
    @Volatile
    private var autoPreviewLevel = 0

    private var liveViewJob: Job? = null
    private var paramJob: Job? = null
    private var remoteStartJob: Job? = null

    /** False while the app is backgrounded: heartbeat interval is relaxed then. */
    @Volatile
    private var appInForeground = true

    fun setAppInForeground(value: Boolean) {
        if (appInForeground == value) return
        appInForeground = value
        // Re-arm the heartbeat with the foreground/background interval.
        if (_state.value is ConnState.Connected) restartKeepAlive()
    }

    /** A release holds the command channel; frames resume right after it. */
    @Volatile
    private var liveViewPaused = false

    /** Shooting parameters shown above the remote viewfinder. */
    data class RemoteInfo(
        val mode: String,
        val aperture: String,
        val iso: String,
        val shutter: String,
        val focal: String,
    )

    private val _remoteInfo = MutableStateFlow<RemoteInfo?>(null)
    val remoteInfo: StateFlow<RemoteInfo?> = _remoteInfo

    /**
     * Reads the shooting parameters once and updates both the overlay strings and
     * the control entries, so a periodic refresh costs five transactions total.
     */
    private suspend fun refreshRemoteInfo(quiet: Boolean = false) = withContext(Dispatchers.IO) {
        fun scalar(code: Int, size: Int): Int? {
            val bytes = runCatching { client.readProp(code) }.getOrNull() ?: return null
            if (bytes.size < size) return null
            var v = 0
            for (i in size - 1 downTo 0) v = (v shl 8) or (bytes[i].toInt() and 0xFF)
            return v
        }

        val modeRaw = scalar(0x500E, 2)
        val apertureRaw = scalar(0x5007, 2)
        val isoRaw = scalar(0x500F, 2)
        val shutterRaw = scalar(0x500D, 4)
        val focalBytes = runCatching { client.readProp(0x5008) }.getOrNull()

        val mode = when (modeRaw) {
            1 -> "M"
            2 -> "AUTO"
            3 -> "A"
            4 -> "S"
            5 -> "P"
            else -> "—"
        }
        val aperture = apertureRaw?.takeIf { it > 0 }?.let { "f/%.1f".format(it / 100.0) } ?: "—"
        val iso = isoRaw?.takeIf { it > 0 }?.toString() ?: "—"
        // 0x500D counts 0.1 ms units on these bodies (80 -> 8 ms -> 1/125).
        val shutterUs = shutterRaw?.takeIf { it > 0 }?.toLong()?.times(100)
        val shutter = shutterUs?.let {
            if (it >= 1_000_000) "%.1fs".format(it / 1_000_000.0) else "1/${(1_000_000.0 / it).toInt()}"
        } ?: "—"
        val focal = when {
            focalBytes == null || focalBytes.isEmpty() -> "—"
            focalBytes.size >= 4 -> {
                var v = 0L
                for (i in 3 downTo 0) v = (v shl 8) or (focalBytes[i].toLong() and 0xFF)
                if (v <= 0) "—" else if (v >= 1000) "%.0fmm".format(v / 100.0) else "${v}mm"
            }
            else -> {
                val v = (focalBytes[0].toInt() and 0xFF) or
                    (if (focalBytes.size > 1) (focalBytes[1].toInt() and 0xFF) shl 8 else 0)
                if (v <= 0) "—" else "${v}mm"
            }
        }

        _remoteInfo.value = RemoteInfo(mode, aperture, iso, shutter, focal)
        // Keep control entries in sync without reading the same property twice.
        _controls.value = _controls.value.map { control ->
            when (control.key) {
                "mode" -> modeRaw?.let { control.copy(current = it) } ?: control
                "aperture" -> apertureRaw?.let { control.copy(current = it) } ?: control
                "iso" -> isoRaw?.let { control.copy(current = it) } ?: control
                "shutter" -> shutterRaw?.let { control.copy(current = it) } ?: control
                else -> control
            }
        }
        if (!quiet) Diagnostics.log("参数 挡位=$mode 光圈=$aperture ISO=$iso 快门=$shutter 焦段=$focal")
    }



    fun beginRemote() {
        if (_state.value !is ConnState.Connected) {
            _remote.value = RemoteState.Failed
            return
        }
        if (remoteStartJob?.isActive == true) return
        // Live view is the most latency-sensitive phase: upgrade the Wi-Fi lock
        // now and start the auto preset at the fast level so the first frame lands
        // quickly, then let the controller climb if the link can afford it.
        wifi.acquireLock(lowLatency = true)
        if (settings.liveViewAuto.value) autoPreviewLevel = 0
        remoteStartJob = scope.launch {
            try {
                _remote.value = RemoteState.Starting
                _liveView.value = LiveViewState.Starting
                val t0 = System.currentTimeMillis()
                fun since() = "${System.currentTimeMillis() - t0}ms"
                // Startup must stay short: every transaction costs seconds on a weak
                // link, so only the essential takeover steps are sequential here.
                val appMode = runCatching { client.changeApplicationMode(1) }
                Diagnostics.log("0x9435(1) ApplicationMode -> ${appMode.exceptionOrNull()?.let { humanError(it) } ?: "OK"}")
                val mode = runCatching { client.changeCameraMode(1) }
                Diagnostics.log("0x90C2(1) ChangeCameraMode -> ${mode.exceptionOrNull()?.let { humanError(it) } ?: "OK"}")
                val selector = runCatching { client.writeProp(Ptp.PROP_LIVE_VIEW_SELECTOR, byteArrayOf(0)) }
                Diagnostics.log("0xD1A6=0 LiveViewSelector -> ${selector.exceptionOrNull()?.let { humanError(it) } ?: "OK"} @" + since())
                applyLiveViewQualityBlocking()

                val lv = runCatching { client.startLiveViewOnly() }
                Diagnostics.log("0x9201 StartLiveView -> ${lv.exceptionOrNull()?.let { humanError(it) } ?: "OK"} @" + since())

                // A few DeviceReady probes only; the frame loop tolerates slower starts.
                var ready = false
                repeat(6) {
                    if (!ready && runCatching { client.deviceReadyNow() }.getOrDefault(false)) {
                        ready = true
                    }
                    if (!ready) delay(150)
                }
                Diagnostics.log("0x90C8 ready=$ready @" + since() + ")")
                // The page may have been closed while the takeover was in flight.
                currentCoroutineContext().ensureActive()

                // Hand control back to the page now; parameters catch up in the background.
                _remote.value = RemoteState.Ready
                startLiveViewPolling()
                startParamRefresh()
                scope.launch {
                    runCatching { refreshControls() }
                    runCatching { refreshRemoteInfo() }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: Exception) {
                _remote.value = RemoteState.Failed
                _liveView.value = LiveViewState.Failed
                Diagnostics.log("遥控模式开启失败：${humanError(e)}")
            } finally {
                if (remoteStartJob == currentCoroutineContext()[Job]) remoteStartJob = null
            }
        }
    }

    fun endRemote() {
        val start = remoteStartJob
        remoteStartJob = null
        start?.cancel()
        // Leaving the page must not keep firing an interval sequence or burst.
        stopInterval()
        stopBurst()
        if (_remote.value == RemoteState.Idle && start == null) return
        liveViewJob?.cancel()
        liveViewJob = null
        paramJob?.cancel()
        paramJob = null
        _preview.value = null
        _liveView.value = LiveViewState.Idle
        _remoteInfo.value = null
        scope.launch {
            try {
                start?.join()
                runCatching { client.stopLiveView() }
                runCatching { client.changeApplicationMode(0) }
                runCatching { client.returnToCamera() }
            } finally {
                _remote.value = RemoteState.Idle
                // Drop back to the cheaper full-power lock once the viewfinder is
                // gone (unless a transfer still needs low latency).
                if (_state.value is ConnState.Connected) {
                    wifi.acquireLock(lowLatency = _progress.value.active)
                }
            }
        }
    }

    /** One selectable value of a camera parameter. */
    data class ParamOption(val raw: Int, val label: String)

    /** A shooting parameter the remote page can read and (maybe) write. */
    data class CameraControl(
        val key: String,
        val label: String,
        val prop: Int,
        val type: Int,
        val current: Int,
        val writable: Boolean,
        val options: List<ParamOption>,
    )

    private val _controls = MutableStateFlow<List<CameraControl>>(emptyList())
    val controls: StateFlow<List<CameraControl>> = _controls

    private fun u16(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)

    private fun u32v(b: ByteArray, o: Int): Long {
        var v = 0L
        for (i in 3 downTo 0) v = (v shl 8) or (b[o + i].toLong() and 0xFF)
        return v
    }

    private fun typeSize(type: Int): Int = when (type) {
        0x0001, 0x0002 -> 1   // INT8 / UINT8
        0x0003, 0x0004 -> 2   // INT16 / UINT16
        0x0005, 0x0006 -> 4   // INT32 / UINT32
        0x0007, 0x0008 -> 8   // INT64 / UINT64
        else -> -1
    }

    private fun readTyped(b: ByteArray, o: Int, type: Int): Int = when (typeSize(type)) {
        1 -> if (type == 0x0001) b[o].toInt() else b[o].toInt() and 0xFF
        2 -> if (type == 0x0003) u16(b, o).toShort().toInt() else u16(b, o)
        4 -> if (type == 0x0005) u32v(b, o).toInt() else u32v(b, o).toInt()
        else -> -1
    }

    private fun encodeTyped(value: Int, type: Int): ByteArray = when (typeSize(type)) {
        1 -> byteArrayOf(value.toByte())
        2 -> byteArrayOf(value.toByte(), (value ushr 8).toByte())
        4 -> byteArrayOf(
            value.toByte(), (value ushr 8).toByte(),
            (value ushr 16).toByte(), (value ushr 24).toByte(),
        )
        else -> ByteArray(0)
    }

    private fun formatAperture(raw: Int): String = "f/%.1f".format(raw / 100.0)

    /** Shutter speed from 0.1 ms units (80 -> 8 ms -> 1/125). */
    private fun formatShutter(raw: Int): String {
        if (raw <= 0) return "—"
        return if (raw >= 10_000) "%.1fs".format(raw / 10_000.0)
        else "1/${(10_000.0 / raw).toInt()}"
    }

    private fun shutterOptions(): List<ParamOption> {
        val out = ArrayList<ParamOption>()
        for (den in intArrayOf(32000, 25000, 20000, 16000, 12500, 10000, 8000, 6400, 5000, 4000, 3200, 2500, 2000, 1600, 1250, 1000, 800, 640, 500, 400, 320, 250, 200, 160, 125, 100, 80, 60, 50, 40, 30, 25, 20, 15, 13, 10, 8, 6, 5, 4, 3)) {
            val raw = Math.round(10_000.0 / den).toInt()
            out.add(ParamOption(raw, "1/$den"))
        }
        for (sec in intArrayOf(1, 2, 3, 4, 5, 6, 8, 10, 15, 20, 30)) {
            out.add(ParamOption(sec * 10_000, "${sec}s"))
        }
        return out
    }

    private fun defaultsFor(key: String): List<ParamOption> = when (key) {
        "aperture" -> listOf(
            140, 160, 180, 200, 220, 250, 280, 320, 350, 400, 450, 500, 560, 630, 710,
            800, 900, 1000, 1100, 1300, 1400, 1600, 1800, 2000, 2200, 2500, 2800, 3200,
        ).map { ParamOption(it, formatAperture(it)) }
        "iso" -> listOf(
            100, 125, 160, 200, 250, 320, 400, 500, 640, 800, 1000, 1250, 1600, 2000,
            2500, 3200, 4000, 5000, 6400, 8000, 10000, 12800, 16000, 20000, 25600, 51200,
        ).map { ParamOption(it, it.toString()) }
        "shutter" -> shutterOptions()
        "wb" -> listOf(2, 4, 5, 6, 7, 32784, 32785, 32786, 32787).map { ParamOption(it, labelFor("wb", it)) }
        "drive" -> listOf(1, 2).map { ParamOption(it, labelFor("drive", it)) }
        // Fallback: -5..+5 EV in 1/3-stop steps, in 1/1000 EV units.
        "ev" -> listOf(-5000, -4666, -4333, -4000, -3666, -3333, -3000, -2666, -2333, -2000,
            -1666, -1333, -1000, -666, -333, 0, 333, 666, 1000, 1333, 1666, 2000, 2333, 2666,
            3000, 3333, 3666, 4000, 4333, 4666, 5000)
            .map { raw -> ParamOption(raw, if (raw > 0) "+%.1f".format(raw / 1000.0) else "%.1f".format(raw / 1000.0)) }
        "mode" -> listOf(
            ParamOption(1, "M"), ParamOption(3, "A"), ParamOption(4, "S"),
            ParamOption(5, "P"), ParamOption(2, "AUTO"),
        )
        else -> emptyList()
    }

    /** Display label for the current value of a camera control. */
    fun controlLabel(control: CameraControl?): String {
        if (control == null) return "—"
        control.options.firstOrNull { it.raw == control.current }?.label?.let { return it }
        if (control.current < 0) return "—"
        return labelFor(control.key, control.current)
    }

    private fun labelFor(key: String, raw: Int): String = when (key) {
        "aperture" -> formatAperture(raw)
        "shutter" -> formatShutter(raw)
        // Nikon exposes exposure bias as 1/1000 EV steps.
        "ev" -> {
            val ev = raw / 1000.0
            if (ev > 0) "+%.1f".format(ev) else "%.1f".format(ev)
        }
        "mode" -> when (raw) {
            1 -> "M"; 2 -> "AUTO"; 3 -> "A"; 4 -> "S"; 5 -> "P"; else -> raw.toString()
        }
        "wb" -> when (raw) {
            0, 2 -> "自动"; 3 -> "一键"; 4 -> "晴天"; 5 -> "荧光"; 6 -> "白炽"; 7 -> "闪光"
            32784 -> "阴天"; 32785 -> "阴影"; 32786 -> "色温"; 32787 -> "预设"
            else -> "WB $raw"
        }
        "drive" -> when (raw) {
            1 -> "单张"; 2 -> "连拍"; 3 -> "定时"; 4 -> "安静"; else -> "自定义"
        }
        else -> raw.toString()
    }

    /** Reads descriptors for the parameters shown in the viewfinder overlay. */
    private suspend fun refreshControls() = withContext(Dispatchers.IO) {
        val defs = listOf(
            Triple("mode", "挡位", 0x500E),
            Triple("aperture", "光圈", 0x5007),
            Triple("iso", "ISO", 0x500F),
            Triple("shutter", "快门", 0x500D),
            Triple("ev", "曝光补偿", 0x5010),
            Triple("wb", "白平衡", 0x5005),
            Triple("drive", "驱动模式", 0x5013),
        )
        val out = ArrayList<CameraControl>()
        for ((key, label, prop) in defs) {
            val desc = runCatching { client.propDescriptor(prop) }.getOrNull()
            var type = 0
            var current = -1
            var writable = false
            val options = ArrayList<ParamOption>()
            if (desc != null && desc.size >= 5) {
                type = u16(desc, 2)
                writable = desc[4].toInt() == 1
                val sz = typeSize(type)
                if (sz > 0 && desc.size >= 5 + sz) current = readTyped(desc, 5, type)
                val formOff = 5 + 2 * sz
                if (sz > 0 && desc.size > formOff) {
                    when (desc[formOff].toInt()) {
                        1 -> if (desc.size >= formOff + 1 + 3 * sz) {
                            val min = readTyped(desc, formOff + 1, type)
                            val max = readTyped(desc, formOff + 1 + sz, type)
                            val step = readTyped(desc, formOff + 1 + 2 * sz, type)
                            if (step > 0 && max > min) {
                                var v = min
                                while (v <= max && options.size < 300) {
                                    options.add(ParamOption(v, labelFor(key, v)))
                                    v += step
                                }
                            }
                        }
                        2 -> if (desc.size >= formOff + 3) {
                            val count = u16(desc, formOff + 1)
                            var off = formOff + 3
                            for (i in 0 until count.coerceAtMost(300)) {
                                if (off + sz > desc.size) break
                                val v = readTyped(desc, off, type)
                                options.add(ParamOption(v, labelFor(key, v)))
                                off += sz
                            }
                        }
                    }
                }
            }
            // Shutter's descriptor form is not a plain range; use the standard list.
            if (key == "shutter" || options.isEmpty()) {
                options.clear()
                options.addAll(defaultsFor(key))
                if (key == "shutter") type = 0x0006
                if (type == 0) type = 0x0004
            }
            // 0x500D advertises Get/Set in M mode but still rejects writes with 0x201C.
            if (key == "shutter") writable = false
            // Only keep the modes a Z body actually exposes.
            if (key == "mode") {
                options.removeAll { it.raw !in setOf(1, 2, 3, 4, 5) }
            }
            if (key == "drive") {
                // Vendor-only codes (0x8000+) are not meaningful as choices.
                options.removeAll { it.raw !in setOf(1, 2, 3, 4) }
            }
            // The descriptor's "current" field is an index for some Nikon props;
            // read the real value through GetDevicePropValue instead.
            val szNow = typeSize(type)
            val valueProp = prop
            if (szNow > 0) {
                val rawValue = runCatching { client.readProp(valueProp) }.getOrNull()
                if (rawValue != null && rawValue.size >= szNow) {
                    // 0x500D reports 0.1 ms units directly; the list matches it.
                    current = readTyped(rawValue, 0, type)
                }
            }
            out.add(CameraControl(key, label, prop, type, current, writable, options))
        }
        _controls.value = out
        Diagnostics.log("参数控制：" + out.joinToString(" ") {
            "${it.label}=${it.current}${if (it.writable) "(可写)" else "(只读)"}/${it.options.size}项"
        })
    }

    /** Writes one parameter and refreshes the overlay values. */
    fun setControl(control: CameraControl, raw: Int) {
        scope.launch {
            // Hold off frame polling so the write and the read-back are not stuck
            // behind multi-second live-view transactions on a weak link.
            liveViewPaused = true
            // Optimistic update so the overlay flips immediately; the reads below
            // then reconcile with whatever the body actually accepted.
            _controls.value = _controls.value.map {
                if (it.key == control.key) it.copy(current = raw) else it
            }
            _remoteInfo.value = _remoteInfo.value?.let { info ->
                when (control.key) {
                    "mode" -> info.copy(mode = labelFor(control.key, raw))
                    "aperture" -> info.copy(aperture = labelFor(control.key, raw))
                    "iso" -> info.copy(iso = labelFor(control.key, raw))
                    "shutter" -> info.copy(shutter = labelFor(control.key, raw))
                    else -> info
                }
            }
            try {
                val payload = encodeTyped(raw, control.type)
            val result = runCatching {
                client.writeProp(control.prop, payload)
            }
                Diagnostics.log(
                    "设置 ${control.label}=${labelFor(control.key, raw)} -> " +
                        (result.exceptionOrNull()?.let { humanError(it) } ?: "OK"),
                )
                // Give the body a moment before reading back; otherwise the old
                // value wins and the overlay flips back.
                delay(450)
                runCatching { refreshRemoteInfo(quiet = true) }
            } finally {
                liveViewPaused = false
            }
        }
    }

    /** Quality actually applied right now: auto level when enabled, else manual. */
    private fun effectiveLiveViewQuality(): Int =
        (if (settings.liveViewAuto.value) autoPreviewLevel else settings.liveViewQuality.value)
            .coerceIn(0, AdaptivePreviewController.MAX_LEVEL)

    /** Toggles automatic live-view quality; enabling restarts from the fast level. */
    fun setLiveViewAuto(enabled: Boolean) {
        settings.setLiveViewAuto(enabled)
        if (enabled) autoPreviewLevel = 0
        applyLiveViewQuality()
    }

    /** True while the remote viewfinder is starting or running. */
    private fun remoteActive(): Boolean =
        _remote.value == RemoteState.Starting || _remote.value == RemoteState.Ready ||
            liveViewJob?.isActive == true || remoteStartJob?.isActive == true

    /** Applies the chosen (or automatic) preview size/compression for the next frame. */
    fun applyLiveViewQuality() {
        scope.launch(Dispatchers.IO) { applyLiveViewQualityBlocking() }
    }

    private suspend fun applyLiveViewQualityBlocking() = withContext(Dispatchers.IO) {
        val q = effectiveLiveViewQuality()
        _previewLevel.value = q
        val size = if (q == 0) 2 else 3
        val compression = if (q == 2) 4 else 0
        runCatching { client.writeProp(Ptp.PROP_LIVE_VIEW_IMAGE_SIZE, byteArrayOf(size.toByte())) }
        runCatching { client.writeProp(Ptp.PROP_LIVE_VIEW_IMAGE_COMPRESSION, byteArrayOf(compression.toByte())) }
        Diagnostics.log(
            "取景画质档位=$q (size=$size, compression=$compression, " +
                "${if (settings.liveViewAuto.value) "auto" else "manual"})",
        )
    }

    private fun startParamRefresh() {
        paramJob?.cancel()
        paramJob = scope.launch {
            while (true) {
                // Each refresh is five transactions on the same command channel as
                // the frames; 4 s keeps the OSD fresh while leaving the link to the
                // viewfinder (and skipping entirely while bytes are moving).
                delay(4000)
                if (liveViewPaused || captureInFlight || _progress.value.active) continue
                runCatching { refreshRemoteInfo(quiet = true) }
            }
        }
    }

    @Volatile
    private var afBusy = false

    /** AF-ON: run autofocus without touching the shutter. */
    fun afOn() {
        if (afBusy) return
        if (_remote.value != RemoteState.Ready) {
            _captureNote.value = "取景还在启动，稍后再对焦"
            return
        }
        scope.launch {
            afBusy = true
            liveViewPaused = true
            try {
                // The body answers DeviceBusy while a previous AF cycle runs.
                var result = runCatching { client.afDrive() }
                if (result.exceptionOrNull()?.let { humanError(it) }?.contains("DeviceBusy") == true) {
                    delay(350)
                    result = runCatching { client.afDrive() }
                }
                Diagnostics.log("AF-ON -> " + (result.exceptionOrNull()?.let { humanError(it) } ?: "OK"))
            } finally {
                liveViewPaused = false
                afBusy = false
            }
        }
    }

    /** Tap-to-focus: move the live-view AF point, then drive AF. */
    fun focusAt(normalizedX: Float, normalizedY: Float) {
        if (afBusy) return
        if (_remote.value != RemoteState.Ready) return
        scope.launch {
            afBusy = true
            val x = (normalizedX.coerceIn(0f, 1f) * 1023).toInt()
            val y = (normalizedY.coerceIn(0f, 1f) * 767).toInt()
            liveViewPaused = true
            try {
                var move = runCatching { client.changeAfArea(x, y) }
                if (move.exceptionOrNull()?.let { humanError(it) }?.contains("DeviceBusy") == true) {
                    delay(350)
                    move = runCatching { client.changeAfArea(x, y) }
                }
                Diagnostics.log(
                    "点选对焦 ($x, $y) -> " +
                        (move.exceptionOrNull()?.let { humanError(it) } ?: "OK"),
                )
                if (move.isSuccess) {
                    val focus = runCatching { client.afDrive() }
                    Diagnostics.log(
                        "AF-ON -> " + (focus.exceptionOrNull()?.let { humanError(it) } ?: "OK"),
                    )
                }
            } finally {
                liveViewPaused = false
                afBusy = false
            }
        }
    }

    /**
     * Diagnostic: prints whether each shooting property advertises Get/Set.
     * Triggered by long-pressing the model-support entry on the remote page.
     */
    fun probeWritableProps() {
        scope.launch {
            val props = listOf(
                0x5007 to "光圈", 0x500D to "快门", 0x500F to "ISO", 0x5010 to "曝光补偿",
                0x5005 to "白平衡", 0x500A to "对焦模式", 0x5013 to "驱动模式", 0x500E to "挡位",
                0xD0B4 to "ISO(厂商)", 0xD100 to "快门(厂商)", 0xD1A6 to "取景选择器",
                0xD05D to "AF 区域", 0xD061 to "AF 模式",
            )
            for ((code, label) in props) {
                val data = runCatching { client.propDescriptor(code) }.getOrNull()
                if (data == null || data.size < 5) {
                    Diagnostics.log("属性 0x${code.toString(16)} $label -> 无描述")
                    continue
                }
                val writable = data[4].toInt() == 1
                val head = data.take(10).joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }
                Diagnostics.log("属性 0x${code.toString(16)} $label -> ${if (writable) "可写" else "只读"} 头=$head")
                if (code == 0x5010 || code == 0x5005 || code == 0x5013) {
                    Diagnostics.log(
                        "描述 0x${code.toString(16)} 全量=" +
                            data.take(40).joinToString(" ") { "%02X".format(it.toInt() and 0xFF) },
                    )
                }
            }
            Diagnostics.log("属性探测完成")
        }
    }

    /** Polls 0x9428 (fallback 0x9203) while the remote page is open. */
    private fun startLiveViewPolling() {
        liveViewJob?.cancel()
        _liveView.value = LiveViewState.Starting
        liveViewJob = scope.launch {
            var legacy = false
            var frames = 0
            var failures = 0
            var lastError: String? = null
            var windowStart = System.currentTimeMillis()
            var windowFrames = 0
            var windowBytes = 0L
            val levelNames = listOf("流畅", "标准", "高画质")
            var controller = AdaptivePreviewController(effectiveLiveViewQuality())
            var lastAiLevel = controller.level
            while (true) {
                if (liveViewPaused) {
                    delay(60)
                    continue
                }
                // A running download (auto-pull, or a batch still draining) shares the
                // single command channel; pause the viewfinder rather than queueing
                // frames behind multi-megabyte chunks.
                if (_progress.value.active) {
                    delay(250)
                    continue
                }
                val frameStarted = System.currentTimeMillis()
                val attempt = runCatching {
                    if (legacy) client.liveViewImage() else client.liveViewImageEx()
                }
                val frameElapsed = System.currentTimeMillis() - frameStarted
                if (!legacy && attempt.isFailure) {
                    val msg = attempt.exceptionOrNull()?.let { humanError(it) } ?: "?"
                    if (msg.contains("0x2005") || msg.contains("不支持")) {
                        legacy = true
                        Diagnostics.log("0x9428 不可用，改用 0x9203: $msg")
                    }
                }
                val jpeg = attempt.getOrNull()?.let { extractLiveViewJpeg(it) }
                if (jpeg != null) {
                    frames++
                    failures = 0
                    val now = System.currentTimeMillis()
                    if (settings.liveViewAuto.value) {
                        val current = effectiveLiveViewQuality()
                        if (lastAiLevel != current) {
                            // A manual pick or toggle changed the preset: restart the
                            // controller from the effective level, not stale history.
                            controller = AdaptivePreviewController(current)
                            lastAiLevel = current
                        }
                        val next = controller.onFrame(frameElapsed, jpeg.size, now)
                        if (next != current) {
                            autoPreviewLevel = next
                            lastAiLevel = next
                            applyLiveViewQualityBlocking()
                            Diagnostics.log(
                                "自动取景画质 ${levelNames[current]} → ${levelNames[next]}" +
                                    "（单帧 ${frameElapsed}ms / ${jpeg.size / 1024}KB）",
                            )
                        }
                    }
                    _preview.value = jpeg
                    if (frames == 1) {
                        _liveView.value = LiveViewState.Running
                        Diagnostics.log("取景首帧 ${jpeg.size} 字节（${levelNames[effectiveLiveViewQuality()]}）")
                    }
                    windowFrames++
                    windowBytes += jpeg.size
                    if (now - windowStart >= 5000) {
                        val elapsed = (now - windowStart).coerceAtLeast(1)
                        val fps = windowFrames * 1000.0 / elapsed
                        val kbps = windowBytes * 8.0 / elapsed
                        Diagnostics.log(
                            "取景帧率 %.1f fps · %.0f kbps · 档位=%s%s".format(
                                fps, kbps, levelNames[effectiveLiveViewQuality()],
                                if (settings.liveViewAuto.value) "(自动)" else "",
                            ),
                        )
                        windowStart = now
                        windowFrames = 0
                        windowBytes = 0L
                    }
                } else {
                    failures++
                    lastError = attempt.exceptionOrNull()?.let { humanError(it) }
                    if (failures == 1) Diagnostics.log("取景失败 #1: $lastError")
                    if (failures >= 20) {
                        _liveView.value = LiveViewState.Failed
                        Diagnostics.log("取景停止：连续 $failures 次无帧（$lastError）")
                        return@launch
                    }
                    delay(150)
                    continue
                }
                // A small pacing gap caps the request rate (~20 fps) so the loop
                // does not hammer the camera or keep the CPU/radio hot.
                delay(30)
            }
        }
    }

    /** Nikon LV payloads may prepend a display-info header; keep everything from SOI on. */
    private fun extractLiveViewJpeg(bytes: ByteArray): ByteArray? {
        if (bytes.size < 4) return null
        for (i in 0 until bytes.size - 3) {
            if (bytes[i] == 0xFF.toByte() && bytes[i + 1] == 0xD8.toByte() && bytes[i + 2] == 0xFF.toByte()) {
                return bytes.copyOfRange(i, bytes.size)
            }
        }
        return null
    }

    /** All object handles on every storage (card and SDRAM); empty when the body refuses. */
    private suspend fun snapshotHandles(): Set<Int>? = withContext(Dispatchers.IO) {
        try {
            val out = HashSet<Int>()
            val storages = HashSet<Int>()
            client.storageIds().forEach { storages.add(it) }
            runCatching { client.vendorStorageIds().forEach { storages.add(it) } }
            for (storage in storages) {
                client.objectHandles(storage).forEach { out.add(it) }
            }
            out
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Fires one shutter release and then pulls events with 0x90C7 (modern Nikon
     * bodies queue ObjectAddedInSDRAM there). Returns the new handle or null.
     */
    private suspend fun shootAndWait(before: Set<Int>?, label: String, send: () -> Unit): Pair<Boolean, Int?> {
        val latch = CompletableDeferred<Int?>()
        sdramLatch = latch
        try {
            send()
            Diagnostics.log("$label 指令已返回")
        } catch (e: Exception) {
            Diagnostics.log("$label 失败：${humanError(e)}")
            return false to null
        }
        // Long exposures make the body sit in noise reduction for many seconds.
        repeat(40) {
            delay(400)
            if (latch.isCompleted) latch.await()?.let { return true to it }
            val raw = runCatching { client.getEventRaw() }.getOrNull()
            if (raw != null && raw.isNotEmpty()) {
                val events = parseNikonEvents(raw)
                val summary = events.joinToString(" ") { "0x${it.first.toString(16)}:${it.second}" }
                Diagnostics.log("$label 0x90C7 事件 [$summary]")
                events.lastOrNull()?.second?.let { return true to it }
            }
        }
        // Last resort: the shot may also show up in a normal storage. Without a
        // pre-release snapshot there is no way to prove which handle is new.
        val now = before?.let { snapshotHandles() } ?: return true to null
        val fresh = now.filter { it !in before }.maxOrNull()
        if (fresh != null) Diagnostics.log("$label 句柄列表发现新对象 $fresh")
        return true to fresh
    }


    private var thumbLargeUnsupported = false
    private var extrasLoaded = false
    private var allHandles: List<Int> = emptyList()
    private val kindByHandle = java.util.concurrent.ConcurrentHashMap<Int, com.achooluv.nikonlink.camera.FileKind>()
    private var loadedPages = 0
    private var connectJob: Job? = null
    private var reconnectJob: Job? = null
    private var keepAliveJob: Job? = null
    private var userDisconnected = false
    private var currentHost: String = ""

    /** Last host this connection attempt tried, for actionable error messages. */
    private var lastAttemptedHost: String = ""
    private var lastManualHost: String = ""
    private var lastAttemptUsedManualHost: Boolean = false

    /** Set while we deliberately close a link, so the disconnect hook stays quiet. */
    @Volatile
    private var suppressDisconnect = false

    init {
        client.onEvent = { event -> handleEvent(event) }
        client.onDisconnected = { error -> handleLinkLost(error) }
    }

    // ------------------------------------------------------------- connection

    /**
     * Joins the camera AP (when [ssid] is given), locates the PTP/IP responder and
     * opens a session. Safe to call again to retry.
     */
    fun connect(
        ssid: String? = null,
        passphrase: String? = null,
        host: String? = null,
        mode: ConnectMode = settings.mode.value,
    ) {
        val previousConnect = connectJob
        previousConnect?.cancel()
        reconnectJob?.cancel()
        reconnectJob = null
        userDisconnected = false
        settings.setMode(mode)
        // A retry must not overlap with library transactions or with a pending
        // CloseSession from the previous connection.
        lastAttemptedHost = ""
        lastManualHost = ""
        lastAttemptUsedManualHost = false
        val pendingLibrary = cancelLibraryJobs()
        connectJob = scope.launch {
            _state.value = ConnState.Connecting("正在准备连接…")
            try {
                previousConnect?.join()
                disconnectJob?.join()
                // Closing a live link fires onDisconnected synchronously; swallow it
                // so it cannot spawn a competing reconnect loop.
                suppressDisconnect = true
                runCatching { client.close() }
                suppressDisconnect = false
                // Force-closing sockets unblocks any old library transaction; wait
                // for those coroutines before reusing the client for a new connection.
                pendingLibrary.forEach { job -> withTimeoutOrNull(2_000) { job.join() } }
                // A socket factory captured from an old Network keeps dialing a dead
                // route (the "must clear app data to reconnect" bug) — always reset.
                client.socketFactory = javax.net.SocketFactory.getDefault()

                var network: Network? = null
                if (mode == ConnectMode.AP) {
                    // EXPEED 6 bodies (Z 6II / Z 7II / Z 30 / Z fc, verified on Z 30
                    // firmware C 1.20) shut down or wedge their Wi-Fi/PTP service when
                    // a TCP connection to port 15740 closes before a PTP session runs.
                    // CameraDiscovery.probe() is exactly that bare connect+close, so
                    // in AP mode never probe: go straight from the Wi-Fi association
                    // to the real PTP/IP handshake.
                    val explicitSsid = ssid?.trim()?.takeIf { it.isNotBlank() }
                    val savedSsid = settings.lastSsid.trim().takeIf { it.isNotBlank() }
                    val targetSsid = explicitSsid ?: savedSsid
                    val targetPass = passphrase ?: settings.lastPassphrase
                    val currentSsid = wifi.currentSsid()
                    val onTargetSsid = targetSsid != null &&
                        currentSsid?.equals(targetSsid, ignoreCase = true) == true
                    val onCameraWifi = onTargetSsid || wifi.looksLikeCamera(currentSsid)
                    val requested = wifi.network
                    when {
                        requested != null -> {
                            network = requested
                            Diagnostics.log("AP 直连：复用 App 已申请的网络，跳过端口预探测")
                        }
                        onCameraWifi || targetSsid == null -> {
                            // Already associated with the camera hotspot (or nothing
                            // saved to join): bind to the current Wi-Fi and connect.
                            network = wifi.currentWifiNetwork()
                            Diagnostics.log("AP 直连：复用当前 Wi-Fi，跳过端口预探测")
                        }
                        else -> {
                            wifi.release()
                            _state.value = ConnState.Connecting("正在加入相机 Wi-Fi…")
                            network = wifi.requestNetwork(targetSsid, targetPass)
                        }
                    }
                    if (network != null) client.socketFactory = network.socketFactory
                } else {
                    // STA: the phone stays on its normal Wi-Fi; the camera is a peer
                    // on that same LAN, so nothing is joined here.
                    wifi.release()
                    Diagnostics.log("STA 模式：使用当前局域网（${wifi.currentSsid() ?: "未知网络"}）")
                }

                _state.value = ConnState.Connecting(
                    if (mode == ConnectMode.STA) "正在扫描局域网…" else "正在查找相机…",
                )
                val manualHost = host?.trim()?.takeIf { it.isNotBlank() }
                lastManualHost = manualHost.orEmpty()
                lastAttemptUsedManualHost = manualHost != null

                val resolved = if (mode == ConnectMode.STA) {
                    manualHost
                        ?: rememberedHost()
                        ?: scanLanForCamera()
                        ?: throw IOException(STA_NOT_FOUND)
                } else {
                    // AP hosts answer on a fixed address (192.168.1.1 by default):
                    // connect once directly instead of probing port 15740 beforehand.
                    manualHost
                        ?: settings.hostFor(ConnectMode.AP).takeIf { it.isNotBlank() }
                        ?: CameraWifi.DEFAULT_CAMERA_HOST
                }
                lastAttemptedHost = resolved

                _state.value = ConnState.Connecting("正在建立 PTP/IP 会话…")
                Diagnostics.log("连接 $resolved:${Ptp.PORT}")
                client.connect(resolved)
                // Hold the Wi-Fi radio for the life of the session: without this,
                // Doze/screen-off lets the link sleep and the body keeps the old
                // session, so reconnects fail until Wi-Fi is toggled. Idle sessions
                // use the cheaper full-power lock; remote view / transfers upgrade it.
                wifi.acquireLock(lowLatency = false)
                _eventsSupported.value = client.eventsAvailable

                _state.value = ConnState.Connecting("正在读取相机信息…")
                val info = client.deviceInfo()
                val profile = CameraProfile.forModel(info.model)
                val shownModel = profile.displayName.ifBlank { info.model.ifBlank { "Nikon 相机" } }
                Diagnostics.log(
                    "相机 ${info.manufacturer} ${info.model}（$shownModel，${profile.generation}）" +
                        " fw=${info.deviceVersion} 事件通道=${client.eventsAvailable}",
                )
                _queueSupported.value = true
                _queue.value = emptyList()
                val partial = profile.supportsPartialObject && info.supports(Ptp.OP_GET_PARTIAL_OBJECT)

                _profile.value = profile.copy(supportsPartialObject = partial)
                currentHost = resolved
                thumbLargeUnsupported = !profile.supportsLargeThumb
                loadedPages = 0
                allHandles = emptyList()
                _files.value = emptyList()
                kindByHandle.clear()
                thumbnailCache.evictAll()
                extrasLoaded = false
                _extras.value = null

                val storage = readStorage()
                _identity.value = CameraIdentity(
                    model = shownModel,
                    serial = info.serialNumber,
                    firmware = info.deviceVersion,
                    battery = runCatching { client.batteryLevel() }.getOrNull(),
                    storageFree = storage.first,
                    storageTotal = storage.second,
                )
                Diagnostics.log("存储可用 ${storage.first} / ${storage.second}")

                if (mode == ConnectMode.AP) {
                    val savedSsid = ssid?.trim()?.takeIf { it.isNotBlank() } ?: settings.lastSsid
                    if (savedSsid.isNotBlank()) {
                        settings.lastSsid = savedSsid
                        settings.lastPassphrase = passphrase ?: settings.lastPassphrase
                    }
                }
                settings.setHost(mode, resolved)

                _state.value = ConnState.Connected(shownModel)
                // Android 12+ forbids starting a foreground service from the
                // background (screen-off reconnect). Never let that crash the app.
                runCatching {
                    ConnectionService.start(app, "已连接 $shownModel · 可传输")
                }.onFailure {
                    Diagnostics.log("前台服务启动被拒：${it.javaClass.simpleName}")
                }
                startKeepAlive()
                refreshLibrary()
                if (settings.autoPull.value) syncAutoPullBaseline()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: Exception) {
                _state.value = ConnState.Error(humanError(e))
                Diagnostics.log(
                    "连接失败：${humanError(e)}（${e.javaClass.simpleName}: ${e.message}）",
                )
                // CloseSession needs the still-associated camera Wi-Fi, so close
                // the PTP link before releasing the network.
                runCatching { client.close() }
                ConnectionService.stop(app)
                wifi.releaseLock()
                runCatching { wifi.release() }
            }
        }
    }

    /** Wipes every local preference and record, then drops the link. */
    fun resetAll() {
        disconnect()
        scope.launch {
            delay(250)
            settings.clearAll()
            runCatching {
                val base = app.getExternalFilesDir(null) ?: app.filesDir
                java.io.File(base, "incoming").deleteRecursively()
            }
            _failedFiles.value = emptyList()
            _lastUri.value = null
            _progress.value = Downloader.Progress()
            _queue.value = emptyList()
            Diagnostics.log("已重置本地连接与下载记录")
        }
    }

    /** Last camera address for STA, when it still answers — makes repeat connects instant. */
    private fun rememberedHost(): String? =
        settings.hostFor(ConnectMode.STA).takeIf {
            it.isNotBlank() && CameraDiscovery.probe(it, Ptp.PORT, null, 900)
        }

    /** Rescans the current LAN for a camera (Wi-Fi station mode). */
    private suspend fun scanLanForCamera(): String? {
        val subnets = LanScanner.localSubnets(app)
        Diagnostics.log("STA 扫描网段：${subnets.ifEmpty { listOf("未取到本机网段") }.joinToString()}")
        val found = LanScanner.scan(
            context = app,
            port = Ptp.PORT,
            extraHost = settings.hostFor(ConnectMode.STA),
        ) { done ->
            // The scanner reports from IO threads: once the user cancels, the job is
            // no longer active and stale "正在连接" updates must not come back.
            if (connectJob?.isActive == true) {
                _state.value = ConnState.Connecting("正在扫描局域网…（已检查 $done 个地址）")
            }
        }
        Diagnostics.log("局域网扫描结果：${found.ifEmpty { listOf("未发现相机") }.joinToString()}")
        return found.firstOrNull()
    }

    /** Aggregates free/total bytes across every card the body exposes. */
    private fun readStorage(): Pair<Long?, Long?> {
        return runCatching {
            var free = 0L
            var total = 0L
            var seen = false
            for (id in client.storageIds()) {
                val info = runCatching { client.storageInfo(id) }.getOrNull() ?: continue
                if (info.maxCapacity <= 0) continue
                seen = true
                free += info.freeSpace
                total += info.maxCapacity
            }
            if (!seen) null to null else free to total
        }.getOrDefault(null to null)
    }

    fun disconnect() {
        userDisconnected = true
        // Stop library work before CloseSession: an in-flight ObjectInfo /
        // thumbnail transaction holds the PTP transaction lock, so closing the
        // session behind it can leave the camera's session open.
        val pendingLibrary = cancelLibraryJobs()
        connectJob?.cancel()
        reconnectJob?.cancel()
        reconnectJob = null
        keepAliveJob?.cancel()
        paramJob?.cancel()
        paramJob = null
        liveViewJob?.cancel()
        liveViewJob = null
        ConnectionService.stop(app)
        wifi.releaseLock()
        // Flip the UI immediately; the PTP CloseSession below is a network round trip.
        _state.value = ConnState.Idle
        _identity.value = null
        _files.value = emptyList()
        allHandles = emptyList()
        kindByHandle.clear()
        thumbnailCache.evictAll()
        extrasLoaded = false
        _extras.value = null
        _progress.value = _progress.value.copy(active = false)
        _libraryBusy.value = false
        _hasMore.value = false
        // Closing the session is a PTP round trip: keep it off the UI thread.
        // close() is bounded, so a blocked library transaction can no longer
        // leave the camera holding a stale session.
        if (disconnectJob?.isActive != true) {
            Diagnostics.log("断开连接：取消库任务 ${pendingLibrary.size} 个")
            disconnectJob = scope.launch {
                suppressDisconnect = true
                try {
                    // close() is bounded: if a library transaction is still in
                    // flight it drops the sockets instead of waiting 45 seconds.
                    runCatching { client.close() }
                    Diagnostics.log("断开连接：CloseSession=${client.lastCloseSessionOk}")
                    // Let the now-unblocked library coroutines exit before a new
                    // connect() can reuse the same client object.
                    pendingLibrary.forEach { job -> withTimeoutOrNull(2_000) { job.join() } }
                } finally {
                    suppressDisconnect = false
                    client.socketFactory = javax.net.SocketFactory.getDefault()
                    runCatching { wifi.release() }
                }
            }
        }
    }

    private fun startKeepAlive() {
        keepAliveJob?.cancel()
        if (!settings.keepAlive.value) return
        keepAliveJob = scope.launch {
            while (true) {
                if (_state.value !is ConnState.Connected) break
                // One long sleep per cycle instead of ticking every second: the job
                // is re-armed when the interval or foreground state changes.
                // Backgrounded apps ping half as often.
                val base = settings.keepAliveSeconds.value.coerceAtLeast(5) * 1000L
                delay(if (appInForeground) base else base * 2)
                if (_state.value !is ConnState.Connected) break
                // Active view/transfers are already real traffic, so an extra
                // heartbeat would just queue behind frames or steal bandwidth.
                // A long exposure + noise reduction also makes the body refuse
                // everything for seconds; that is not a dead link.
                if (captureInFlight || _progress.value.active || remoteActive()) continue
                val failure = runCatching { client.keepAlive() }.exceptionOrNull()
                if (failure != null) {
                    handleLinkLost(failure)
                    break
                }
            }
        }
    }

    /** Re-arms the heartbeat after the interval preference changed. */
    fun restartKeepAlive() {
        if (_state.value is ConnState.Connected) startKeepAlive()
    }

    private fun handleLinkLost(error: Throwable) {
        if (suppressDisconnect) return
        if (connectJob?.isActive == true) return
        if (userDisconnected) {
            _state.value = ConnState.Idle
            return
        }
        if (_state.value is ConnState.Reconnecting) return
        if (reconnectJob?.isActive == true) return
        paramJob?.cancel()
        paramJob = null
        liveViewJob?.cancel()
        liveViewJob = null
        reconnectJob = scope.launch { reconnectLoop(error) }
    }

    /**
     * User pressed "stop": abort an in-flight connect attempt or the auto-reconnect
     * loop, and drop the link. The next manual connect starts from a clean slate.
     */
    fun cancelConnect() {
        userDisconnected = true
        val pendingLibrary = cancelLibraryJobs()
        connectJob?.cancel()
        connectJob = null
        reconnectJob?.cancel()
        reconnectJob = null
        keepAliveJob?.cancel()
        keepAliveJob = null
        paramJob?.cancel()
        paramJob = null
        liveViewJob?.cancel()
        liveViewJob = null
        wifi.releaseLock()
        // Leave the busy state right away: scanner callbacks are silenced by the
        // cancelled job, and the socket teardown below runs in the background.
        _state.value = ConnState.Idle
        if (disconnectJob?.isActive != true) {
            disconnectJob = scope.launch {
                suppressDisconnect = true
                try {
                    runCatching { client.close() }
                    pendingLibrary.forEach { job -> withTimeoutOrNull(2_000) { job.join() } }
                } finally {
                    suppressDisconnect = false
                    client.socketFactory = javax.net.SocketFactory.getDefault()
                    runCatching { wifi.release() }
                    ConnectionService.stop(app)
                    Diagnostics.log("用户取消了连接/重连")
                }
            }
        }
    }

    private suspend fun reconnectLoop(cause: Throwable) {
        // A link can die while its old Network/socket factory is still cached, so
        // retries must not keep dialing the stale route. In AP mode keep the camera
        // Wi-Fi association alive (EXPEED 6 bodies may power their hotspot down when
        // the only client leaves); STA mode releases the app's network request.
        if (settings.mode.value == ConnectMode.STA) wifi.release()
        client.socketFactory = javax.net.SocketFactory.getDefault()
        for (attempt in 1..30) {
            if (userDisconnected) return
            val wait = reconnectDelaySeconds(attempt)
            _state.value = ConnState.Reconnecting(attempt, wait)
            delay(wait * 1000L)
            if (userDisconnected) return
            _state.value = ConnState.Connecting("正在重新连接（第 $attempt 次）…")
            try {
                client.close()

                // The phone may have roamed back to cellular, which would leave the
                // camera AP unreachable forever. Re-request the network, then probe
                // before spending 12 s on a doomed TCP connect — but never probe in
                // AP mode: EXPEED 6 bodies (Z 6II etc.) abort their Wi-Fi/PTP service
                // when a bare TCP connection to 15740 is opened and closed.
                val mode = settings.mode.value
                val network = if (mode == ConnectMode.AP) ensureCameraNetwork() else null
                client.socketFactory = network?.socketFactory ?: javax.net.SocketFactory.getDefault()

                val host = if (mode == ConnectMode.STA) {
                    settings.hostFor(ConnectMode.STA).takeIf {
                        it.isNotBlank() && CameraDiscovery.probe(it, Ptp.PORT, null, 800)
                    } ?: scanLanForCamera() ?: currentHost.ifBlank { CameraWifi.DEFAULT_CAMERA_HOST }
                } else {
                    currentHost.ifBlank { settings.hostFor(ConnectMode.AP) }
                        .ifBlank { CameraWifi.DEFAULT_CAMERA_HOST }
                }
                if (mode == ConnectMode.STA && !CameraDiscovery.probe(host, Ptp.PORT, network, 1500)) {
                    Diagnostics.log("重连第 $attempt 次：$host 不可达")
                    continue
                }
                client.connect(host)
                wifi.acquireLock(lowLatency = false)
                currentHost = host

                val info = client.deviceInfo()
                val profile = CameraProfile.forModel(info.model)
                val shownModel = profile.displayName.ifBlank { info.model.ifBlank { "Nikon 相机" } }
                _eventsSupported.value = client.eventsAvailable
                _state.value = ConnState.Connected(shownModel)
                ConnectionService.update(app, "已重新连接 $shownModel")
                Diagnostics.log("重连成功：$host ($shownModel)")
                startKeepAlive()
                refreshIdentityStorage()
                refreshLibrary()
                return
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                // keep retrying
            }
        }
        _state.value = ConnState.Error("连接已断开：${humanError(cause)}")
        ConnectionService.stop(app)
        wifi.releaseLock()
        runCatching { wifi.release() }
    }

    /**
     * Re-joins the saved camera access point when the Wi-Fi association was lost,
     * so reconnects work even after the phone fell back to mobile data. When the
     * phone is still associated with the camera hotspot (as a system Wi-Fi network)
     * this only binds to that network and never issues a new Wi-Fi request.
     */
    private suspend fun ensureCameraNetwork(): Network? {
        wifi.network?.let { return it }
        val ssid = settings.lastSsid.trim()
        val currentSsid = wifi.currentSsid()
        val alreadyOnCamera = wifi.looksLikeCamera(currentSsid) ||
            (ssid.isNotBlank() && currentSsid?.equals(ssid, ignoreCase = true) == true)
        if (alreadyOnCamera) {
            return wifi.currentWifiNetwork()
        }
        if (ssid.isBlank()) return wifi.currentWifiNetwork()
        Diagnostics.log("重新申请相机 Wi-Fi：$ssid")
        return runCatching { wifi.requestNetwork(ssid, settings.lastPassphrase, 25_000) }
            .onFailure { Diagnostics.log("重新申请 Wi-Fi 失败：${it.message}") }
            .getOrNull()
    }

    // ---------------------------------------------------------------- library


    private var fillJob: Job? = null
    private var libraryRefreshJob: Job? = null
    private var loadMoreJob: Job? = null
    private var disconnectJob: Job? = null
    private val libraryMutex = Mutex()

    /**
     * Stops every coroutine that can still send PTP requests for the library.
     * These jobs are deliberately separate from the connection jobs: the camera
     * must not receive new transactions while CloseSession is being sent.
     */
    private fun cancelLibraryJobs(): List<Job> {
        val jobs = listOfNotNull(libraryRefreshJob, fillJob, loadMoreJob)
        libraryRefreshJob = null
        fillJob = null
        loadMoreJob = null
        jobs.forEach { it.cancel() }
        _libraryBusy.value = false
        _hasMore.value = false
        return jobs
    }

    fun refreshLibrary() {
        libraryRefreshJob?.cancel()
        libraryRefreshJob = scope.launch {
            if (_state.value !is ConnState.Connected) return@launch
            fillJob?.cancelAndJoin()
            fillJob = null
            _libraryBusy.value = true
            try {
                if (_progress.value.active || _delete.value.active) {
                    Diagnostics.log("库刷新跳过：传输/删除进行中")
                    return@launch
                }
                val ids = client.storageIds()
                val handles = ArrayList<Int>()
                for (id in ids) {
                    val info = runCatching { client.storageInfo(id) }.getOrNull()
                    Diagnostics.log("存储 0x${id.toString(16)} 描述=${info?.description ?: "?"}")
                    // SDRAM is the body's internal buffer (remote shots), not the card.
                    if (info?.description?.contains("SDRAM", ignoreCase = true) == true) continue
                    runCatching { client.objectHandles(id) }.onSuccess { handles += it.toList() }
                }
                val sorted = handles.distinct().sortedDescending()
                if (_state.value !is ConnState.Connected) return@launch
                libraryMutex.withLock {
                    val first = readSlice(sorted, 0) ?: run {
                        Diagnostics.log("库刷新跳过：传输/删除进行中")
                        return@withLock
                    }
                    allHandles = sorted
                    loadedPages = 1
                    kindByHandle.clear()
                    reconcileBaseline()
                    _files.value = first
                    _hasMore.value = sorted.size > PAGE_SIZE
                    Diagnostics.log("库刷新：相机文件 ${sorted.size} 个，首批 ${first.size} 个")
                }
                if (_state.value !is ConnState.Connected) return@launch
                if (!extrasLoaded && _files.value.isNotEmpty()) {
                    extrasLoaded = true
                    runCatching { loadExtras() }
                }
                if (_hasMore.value) startBackgroundFill()
            } catch (e: Exception) {
                // Keep the old list; a failed refresh must not blank the grid.
                Diagnostics.log("库刷新失败：${humanError(e)}")
            } finally {
                _libraryBusy.value = false
            }
        }
    }

    fun loadMore() {
        loadMoreJob?.cancel()
        loadMoreJob = scope.launch {
            if (_libraryBusy.value) return@launch
            _libraryBusy.value = true
            try {
                loadPage()
            } finally {
                _libraryBusy.value = false
            }
        }
    }


    private suspend fun readSlice(handles: List<Int>, start: Int): List<CameraFile>? {
        if (start >= handles.size) return emptyList()
        if (_state.value !is ConnState.Connected) return null
        if (_progress.value.active || _delete.value.active) return null
        val slice = handles.subList(start, minOf(start + PAGE_SIZE, handles.size))
        val loaded = ArrayList<CameraFile>(slice.size)
        for (handle in slice) {
            if (_state.value !is ConnState.Connected) return null
            if (_progress.value.active || _delete.value.active) return null
            val info = runCatching { client.objectInfo(handle) }.getOrNull() ?: continue
            if (info.isFolder) continue
            val file = CameraFile.from(info, handle)
            if (file.kind == com.achooluv.nikonlink.camera.FileKind.OTHER) continue
            kindByHandle[file.handle] = file.kind
            loaded += file
        }
        return loaded
    }

    /** Fills remaining pages slowly, yielding to transfers, so totals converge. */
    private fun startBackgroundFill() {
        fillJob?.cancel()
        if (_state.value !is ConnState.Connected) return
        fillJob = scope.launch {
            while (_hasMore.value && _state.value is ConnState.Connected) {
                if (_progress.value.active || _delete.value.active) {
                    delay(400)
                    continue
                }
                loadPage()
                delay(120)
            }
        }
    }

    private suspend fun loadPage() = libraryMutex.withLock {
        val start = loadedPages * PAGE_SIZE
        if (start >= allHandles.size) {
            _hasMore.value = false
            return@withLock
        }
        val loaded = readSlice(allHandles, start) ?: return@withLock
        loadedPages++
        _files.value = _files.value + loaded
        _hasMore.value = loadedPages * PAGE_SIZE < allHandles.size
    }

    /**
     * Reads the first 256 KiB of the newest photo and decodes lens / exposure /
     * shutter count from its EXIF, without downloading the whole file.
     */
    private suspend fun loadExtras() {
        val candidate = _files.value.firstOrNull { it.kind == com.achooluv.nikonlink.camera.FileKind.JPEG }
            ?: _files.value.firstOrNull { it.kind == com.achooluv.nikonlink.camera.FileKind.RAW }
            ?: return
        val head = runCatching { client.readHead(candidate.handle, 256 * 1024) }.getOrNull() ?: return
        val exif = com.achooluv.nikonlink.exif.ExifReader.read(head)
        if (!exif.hasAnything) return
        _extras.value = CameraExtras(
            lens = exif.lensModel,
            exposure = listOfNotNull(exif.aperture, exif.focalLength).joinToString(" · ").ifBlank { null },
            shutterCount = exif.shutterCount,
        )
        Diagnostics.log("EXIF 镜头=${exif.lensModel} 快门=${exif.shutterCount}")
    }

    // ------------------------------------------------------ camera-marked queue

    private val _queue = MutableStateFlow<List<CameraFile>>(emptyList())
    val transferQueue: StateFlow<List<CameraFile>> = _queue

    private val _queueBusy = MutableStateFlow(false)
    val queueBusy: StateFlow<Boolean> = _queueBusy

    private val _queueSupported = MutableStateFlow(true)
    val queueSupported: StateFlow<Boolean> = _queueSupported

    /**
     * Reads the photos marked on the camera body for "send to smart device"
     * (Nikon vendor ops 0x9407 lock / 0x9408 read). Bodies without the vendor
     * extension are simply reported as unsupported.
     */
    fun refreshTransferQueue() {
        scope.launch {
            if (_state.value !is ConnState.Connected) return@launch
            _queueBusy.value = true
            try {
                client.setTransferListLock(true)
                try {
                    val handles = client.transferList()
                    val files = ArrayList<CameraFile>(handles.size)
                    for (handle in handles) {
                        val info = runCatching { client.objectInfo(handle) }.getOrNull() ?: continue
                        if (info.isFolder) continue
                        files += CameraFile.from(info, handle)
                    }
                    _queue.value = files
                    Diagnostics.log("相机标记 ${files.size} 个")
                } finally {
                    runCatching { client.setTransferListLock(false) }
                }
            } catch (e: com.achooluv.nikonlink.ptp.PtpException) {
                if (e.code == Ptp.RESP_OPERATION_NOT_SUPPORTED) {
                    _queueSupported.value = false
                    _queue.value = emptyList()
                    Diagnostics.log("相机不支持发送队列（0x9407/0x9408）")
                } else {
                    Diagnostics.log("读取发送队列失败：${e.message}")
                }
            } catch (e: Exception) {
                Diagnostics.log("读取发送队列失败：${e.message}")
            } finally {
                _queueBusy.value = false
            }
        }
    }

    /** Loads a JPEG preview for [handle]; returns null when the body has none. */
    suspend fun thumbnail(handle: Int): ByteArray? {
        // Honour the "RAW 使用相机缩略图" switch: with it off, RAW cells stay as placeholders.
        if (!settings.showRawThumbnails.value &&
            kindByHandle[handle] == com.achooluv.nikonlink.camera.FileKind.RAW
        ) {
            return null
        }
        thumbnailCache.get(handle)?.let { return it }
        // PTP I/O is blocking; never run it on the caller's (main) dispatcher.
        return withContext(Dispatchers.IO) {
            thumbMutex.withLock {
                thumbnailCache.get(handle)?.let { return@withLock it }
                if (_state.value !is ConnState.Connected) return@withLock null
                val bytes = runCatching {
                    if (!thumbLargeUnsupported) {
                        try {
                            client.largeThumbnail(handle)
                        } catch (e: com.achooluv.nikonlink.ptp.PtpException) {
                            thumbLargeUnsupported = true
                            client.thumbnail(handle)
                        }
                    } else {
                        client.thumbnail(handle)
                    }
                }.getOrElse { null }
                if (bytes != null && bytes.isNotEmpty()) thumbnailCache.put(handle, bytes)
                bytes
            }
        }
    }

    private val videoPosterLock = Any()
    private val videoPosterCache = object : LinkedHashMap<String, ByteArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>): Boolean = size > 32
    }

    /** Poster frame for an already-imported movie, used when the body has no thumb. */
    suspend fun videoPoster(name: String): ByteArray? = withContext(Dispatchers.IO) {
        synchronized(videoPosterLock) { videoPosterCache[name] }?.let { return@withContext it }
        val uri = findVideoUri(name) ?: return@withContext null
        val bytes = runCatching {
            val retriever = android.media.MediaMetadataRetriever()
            try {
                retriever.setDataSource(app, uri)
                val frame = retriever.getFrameAtTime(1_000_000) ?: retriever.getFrameAtTime(0)
                    ?: return@runCatching null
                try {
                    java.io.ByteArrayOutputStream().use { out ->
                        frame.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, out)
                        out.toByteArray()
                    }
                } finally {
                    frame.recycle()
                }
            } finally {
                retriever.release()
            }
        }.getOrNull()
        if (bytes != null) synchronized(videoPosterLock) { videoPosterCache[name] = bytes }
        bytes
    }

    private fun findVideoUri(name: String): android.net.Uri? =
        findMediaUri(android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI, name)

    // -------------------------------------------------------------- transfers

    private data class PendingTransfer(val file: CameraFile, val quality: TransferQuality)

    private val pendingFiles = ArrayDeque<PendingTransfer>()
    private val pendingLock = Any()
    private var queueWorker: Job? = null

    /** Set immediately by the cancel button so late progress callbacks cannot
     *  resurrect the download banner while the current blocking PTP read drains. */
    @Volatile
    private var transferCancelled = false

    /** Handles that are queued or currently downloading, for the grid indicator. */
    private val _transferHandles = MutableStateFlow<Set<Int>>(emptySet())
    val transferHandles: StateFlow<Set<Int>> = _transferHandles

    /**
     * Adds [files] to the background transfer queue. The worker keeps running while
     * the user switches pages, and only one file hits the wire at a time.
     */
    fun download(files: List<CameraFile>) {
        if (files.isEmpty()) return
        transferCancelled = false
        val quality = settings.transferQuality.value
        val prepared = when (quality) {
            TransferQuality.ORIGINAL ->
                if (settings.pairJpeg.value) expandRawJpegPairs(files) else files
            // Share copies only need a JPEG source: for a RAW+JPG pair drop the
            // RAW and compress the JPEG; a RAW-only selection uses the camera's
            // embedded preview instead of transferring the whole NEF.
            TransferQuality.COMPRESSED -> preferJpegSiblings(files)
        }
        synchronized(pendingLock) {
            for (file in prepared) {
                if (pendingFiles.none { it.file.handle == file.handle }) {
                    pendingFiles.addLast(PendingTransfer(file, quality))
                }
            }
        }
        _transferHandles.value = _transferHandles.value + prepared.map { it.handle }
        startQueueWorker()
    }

    private fun startQueueWorker() {
        if (queueWorker?.isActive == true) return
        queueWorker = scope.launch {
            try {
                downloadMutex.withLock {
                    val chunk = settings.chunkSize.value
                    val partial = _profile.value?.supportsPartialObject ?: true
                    // Multi-MB transfers are latency-insensitive but bandwidth-hungry:
                    // ask Wi-Fi for low-latency mode while bytes are moving.
                    if (_state.value is ConnState.Connected) wifi.acquireLock(lowLatency = true)
                    while (true) {
                        // Process the queue in order, batching adjacent entries that share
                        // the same quality so toggling quality never re-labels a transfer
                        // that was already queued under the other mode.
                        val batchEntries = synchronized(pendingLock) {
                            if (pendingFiles.isEmpty()) {
                                emptyList()
                            } else {
                                val quality = pendingFiles.first().quality
                                val taken = pendingFiles.takeWhile { it.quality == quality }
                                repeat(taken.size) { pendingFiles.removeFirst() }
                                taken
                            }
                        }
                        if (batchEntries.isEmpty()) break
                        val quality = batchEntries.first().quality
                        val batch = batchEntries.map { it.file }
                        val handleByName = batch.associate { it.name to it.handle }
                        var lastDone = 0
                        val result = runCatching {
                            downloader.download(client, batch, chunk, partial, quality) { p ->
                                if (!transferCancelled) _progress.value = p
                                // Update "downloaded" badges as each file lands, not at batch end.
                                if (p.doneCount > lastDone) {
                                    lastDone = p.doneCount
                                    handleByName[p.fileName]?.let { done ->
                                        _transferHandles.value = _transferHandles.value - done
                                    }
                                    _importsVersion.value++
                                }
                            }
                        }.getOrNull()
                        // Anything left (failed or cancelled) stops showing the indicator.
                        _transferHandles.value = _transferHandles.value - batch.map { it.handle }.toSet()
                        if (result != null) {
                            if (result.failed.isNotEmpty()) {
                                _failedFiles.value = _failedFiles.value + result.failed
                            }
                            result.lastUri?.let { _lastUri.value = it }
                        } else {
                            _failedFiles.value = _failedFiles.value + batch
                        }
                        _importsVersion.value++
                        refreshIdentityStorage()
                    }
                    _progress.value = _progress.value.copy(active = false, message = "传输队列已完成")
                }
            } finally {
                // Back to the cheap idle lock (or keep low latency if remote view is on).
                if (_state.value is ConnState.Connected) {
                    wifi.acquireLock(lowLatency = remoteActive())
                }
            }
        }
    }

    /** Opens an imported photo or video from MediaStore; false when it is not there. */
    suspend fun openMedia(file: CameraFile): Boolean {
        val movie = file.kind == FileKind.MOVIE
        val uri = if (movie) {
            withContext(Dispatchers.IO) { findVideoUri(file.name) }
        } else {
            imageUriFor(file)
        } ?: return false
        val mime = if (movie) "video/*" else "image/*"
        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return withContext(Dispatchers.Main) {
            try {
                app.startActivity(intent)
                true
            } catch (e: android.content.ActivityNotFoundException) {
                Diagnostics.log("没有可打开该文件的相册/播放器：${e.message}")
                false
            }
        }
    }

    /**
     * Local MediaStore URI for an imported still; null for videos or missing files.
     * A RAW object resolves to its compressed share copy (DSC_0001.JPG) when one was
     * saved; a raw NEF itself is never offered for image filtering/preview.
     */
    suspend fun imageUriFor(file: CameraFile): android.net.Uri? {
        if (file.kind == FileKind.MOVIE) return null
        val name = if (file.kind == FileKind.RAW) shareJpegName(file.name, isRaw = true) else file.name
        return withContext(Dispatchers.IO) { findImageUri(name) }
    }

    private fun findImageUri(name: String): android.net.Uri? =
        findMediaUri(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, name)

    private fun findMediaUri(collection: android.net.Uri, name: String): android.net.Uri? = runCatching {
        val projection = arrayOf(android.provider.MediaStore.MediaColumns._ID)
        val selection = "${android.provider.MediaStore.MediaColumns.DISPLAY_NAME}=?"
        app.contentResolver.query(collection, projection, selection, arrayOf(name), null)?.use { cursor ->
            if (!cursor.moveToFirst()) null
            else android.content.ContentUris.withAppendedId(collection, cursor.getLong(0))
        }
    }.getOrNull()

    /** Re-runs only the files that failed last time. */
    fun retryFailed() {
        val failed = _failedFiles.value
        if (failed.isNotEmpty()) download(failed)
    }

    private fun deleteLocalCopy(name: String) {
        val base = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "")
        val variants = LinkedHashSet<String>()
        variants += name
        variants += if (ext.isBlank()) "$base (%)" else "$base (%).$ext"
        // A compressed RAW share copy is saved under the matching .JPG name.
        if (ext.equals("NEF", ignoreCase = true)) {
            variants += shareJpegName(name, isRaw = true)
            variants += "$base (%).JPG"
        }
        val images = android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val videos = android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        for ((collection, folder) in listOf(
            images to "Pictures/NikonLink/",
            videos to "Movies/NikonLink/",
        )) {
            try {
                val args = ArrayList<String>(variants.size + 1)
                args += folder
                val clauses = variants.map { candidate ->
                    if (candidate.contains("(%)")) {
                        args += candidate
                        "${android.provider.MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?"
                    } else {
                        args += candidate
                        "${android.provider.MediaStore.MediaColumns.DISPLAY_NAME}=?"
                    }
                }
                val selection = "${android.provider.MediaStore.MediaColumns.RELATIVE_PATH}=? AND (" +
                    clauses.joinToString(" OR ") + ")"
                val count = app.contentResolver.delete(collection, selection, args.toTypedArray())
                if (count > 0) Diagnostics.log("已删除本地副本：$name（$count 个）")
            } catch (e: SecurityException) {
                Diagnostics.log("删除本地副本失败（权限）：$name ${e.message}")
            }
        }
    }

    // ------------------------------------------------------ camera deletion

    data class DeleteState(
        val active: Boolean = false,
        val done: Int = 0,
        val total: Int = 0,
        val failed: Int = 0,
        val currentName: String = "",
        val message: String? = null,
    )

    private val _delete = MutableStateFlow(DeleteState())
    val deleteState: StateFlow<DeleteState> = _delete

    /** Clears the downloaded-file records so the grid can show them as new again. */
    fun clearImportRecords() {
        settings.clearImportRecords()
        _importsVersion.value++
    }

    fun clearDeleteState() {
        _delete.value = DeleteState()
    }

    /** Deletes the selected files from the card; phone copies only when asked. */
    fun deleteFromCamera(files: List<CameraFile>, deleteLocalCopies: Boolean) {
        if (files.isEmpty()) return
        if (queueWorker?.isActive == true || _progress.value.active) {
            _delete.value = DeleteState(message = "有传输正在进行，等结束再删除")
            return
        }
        scope.launch {
            downloadMutex.withLock {
                _delete.value = DeleteState(active = true, total = files.size)
                var done = 0
                var failed = 0
                for (file in files) {
                    val result = runCatching { client.deleteObject(file.handle) }
                    val ok = result.isSuccess
                    Diagnostics.log(
                        "删除相机文件 ${file.name} -> " +
                            (result.exceptionOrNull()?.let { humanError(it) } ?: "OK"),
                    )
                    if (ok) {
                        done++
                        if (deleteLocalCopies && isImported(file)) deleteLocalCopy(file.name)
                    } else {
                        failed++
                    }
                    _delete.value = _delete.value.copy(
                        active = true, done = done, total = files.size, failed = failed,
                        currentName = file.name,
                    )
                }
                // Verify against the card so a silently-ignored delete is reported honestly.
                val remaining = runCatching {
                    val ids = client.storageIds()
                    ids.flatMap { id -> client.objectHandles(id).toList() }.toSet()
                }.getOrNull()
                val stillThere = remaining?.let { left -> files.count { it.handle in left } } ?: 0
                val deletedHandles = remaining?.let { left ->
                    files.filter { f -> f.handle !in left }.map { it.handle }.toSet()
                } ?: emptySet()
                if (deletedHandles.isNotEmpty()) {
                    // Drop them locally: a full library refresh costs a page of objectInfo calls.
                    _files.value = _files.value.filterNot { it.handle in deletedHandles }
                    allHandles = allHandles.filterNot { it in deletedHandles }
                    deletedHandles.forEach { kindByHandle.remove(it) }
                }
                if (_queueSupported.value) refreshTransferQueue()
                refreshIdentityStorage()
                _importsVersion.value++
                Diagnostics.log("删除结束：成功 $done，失败 $failed，相机仍保留 $stillThere")
                _delete.value = DeleteState(
                    active = false, done = done, total = files.size, failed = failed,
                    message = when {
                        remaining == null -> "已执行删除，但未能核验结果"
                        stillThere > 0 -> "删除队列未完成，$stillThere 个仍在相机上"
                        failed > 0 -> "删除队列已完成，$failed 个失败"
                        else -> "删除队列已完成"
                    },
                )
            }
        }
    }


    /** Clears the "last batch" summary bar. */
    fun clearTransferResult() {
        _failedFiles.value = emptyList()
        _lastUri.value = null
        _progress.value = _progress.value.copy(message = null, doneCount = 0, failedCount = 0)
    }

    fun cancelDownloads() {
        transferCancelled = true
        _transferHandles.value = emptySet()
        synchronized(pendingLock) {
            pendingFiles.clear()
        }
        val job = queueWorker
        if (job != null && job.isActive) {
            job.cancel()
            _progress.value = _progress.value.copy(active = false, message = "已取消，已下载部分保留为断点")
        } else {
            _progress.value = _progress.value.copy(message = "没有正在进行的传输")
        }
    }

    // ----------------------------------------------------------------- events

    private fun handleEvent(event: PtpEvent) {
        if (event.code == Ptp.EVENT_OBJECT_ADDED_IN_SDRAM) {
            val handle = event.params.firstOrNull()
            Diagnostics.log("SDRAM 新照片事件 0xC101 handle=$handle")
            sdramLatch?.complete(handle)
            return
        }
        if (event.code != Ptp.EVENT_OBJECT_ADDED) return
        val handle = event.params.firstOrNull() ?: return
        if (!settings.autoPull.value) return
        if (_state.value !is ConnState.Connected) return
        // Only objects shot after auto-pull was armed; never the existing card.
        val baseline = settings.autoPullBaseline
        if (baseline >= 0 && handle <= baseline) return
        scope.launch {
            // Give the camera a moment to finish writing the file.
            delay(600)
            repeat(3) { attempt ->
                val info = runCatching { client.objectInfo(handle) }.getOrNull()
                if (info != null && !info.isFolder && info.compressedSize > 0) {
                    val file = CameraFile.from(info, handle)
                    downloadMutex.withLock {
                        downloader.download(
                            client,
                            listOf(file),
                            settings.chunkSize.value,
                            supportsPartial = _profile.value?.supportsPartialObject ?: true,
                            quality = settings.transferQuality.value,
                        ) { p -> _progress.value = p }
                    }
                    _importsVersion.value++
                    return@launch
                }
                delay(700L * (attempt + 1))
            }
        }
    }

    /**
     * Arms auto-pull at the current top of the card. Objects already on the card
     * are marked as seen; only shots taken afterwards are pulled automatically.
     */
    fun setAutoPull(enabled: Boolean) {
        if (enabled) {
            val max = allHandles.maxOrNull() ?: -1
            if (max >= 0) settings.autoPullBaseline = max
            for (file in _files.value) settings.markImported(file.handle, file.size)
            _importsVersion.value++
        }
        settings.setAutoPull(enabled)
    }

    /**
     * Keeps the baseline sane when the card changed underneath us (format or a
     * different card): stale high water marks would otherwise block every pull.
     */
    private fun reconcileBaseline() {
        val max = allHandles.maxOrNull() ?: return
        val baseline = settings.autoPullBaseline
        if (baseline < 0 || max < baseline) settings.autoPullBaseline = max
    }

    private fun syncAutoPullBaseline() = setAutoPull(true)

    /** Refreshes free/total space after a batch moved files off the card. */
    private fun refreshIdentityStorage() {
        runCatching {
            val (free, total) = readStorage()
            _identity.value = _identity.value?.copy(storageFree = free, storageTotal = total)
        }
    }

    fun humanError(e: Throwable): String = when (e) {
        is com.achooluv.nikonlink.ptp.PtpException -> "相机返回错误：${e.message}"
        is com.achooluv.nikonlink.ptp.PtpLinkException -> ptpLinkHint(e)
        is java.net.SocketTimeoutException -> timeoutHint()
        is java.net.ConnectException -> cannotReachHint()
        is java.net.UnknownHostException -> "地址无法解析，请检查手动填写的相机 IP"
        is SecurityException ->
            "无法切换 Wi-Fi：请确认已授予附近设备/位置权限，并允许 NikonLink 修改网络设置后重试。"
        is IOException -> {
            val raw = e.message.orEmpty()
            if (raw.contains("failed to connect", true) || raw.contains("timeout", true)) {
                timeoutHint()
            } else {
                raw.ifBlank { "网络错误" }
            }
        }
        else -> e.message ?: e.javaClass.simpleName
    }

    private fun ptpLinkHint(e: Throwable): String {
        val raw = e.message.orEmpty()
        return when {
            raw.contains("event", ignoreCase = true) ->
                "相机会话已建立，但事件通道被拒绝。请断开重试，或重启相机 Wi-Fi。"
            raw.contains("InitFail", ignoreCase = true) ||
                raw.contains("refused", ignoreCase = true) ->
                "相机拒绝了连接：可能仍被上一次连接占用。请等几秒后重试，或关闭再重新打开相机 Wi-Fi。"
            else -> "相机连接握手失败，请确认手机已连上相机 Wi-Fi 后重试。"
        }
    }

    private fun timeoutHint(): String {
        val host = lastAttemptedHost.ifBlank {
            currentHost.ifBlank { CameraWifi.DEFAULT_CAMERA_HOST }
        }
        val manual = lastAttemptUsedManualHost
        val manualHost = lastManualHost.ifBlank { host }
        return if (settings.mode.value == ConnectMode.STA) {
            if (manual) {
                "连接超时：手动填写的相机 IP $manualHost 无法连接。请确认地址正确，或清空 IP 后重试。"
            } else {
                "连接超时：没在 $host:${Ptp.PORT} 找到相机。确认手机和相机连的是同一个路由器 Wi-Fi，" +
                    "且没有开启「AP 隔离」；也可用「手动 IP」填写相机地址。"
            }
        } else {
            if (manual) {
                "连接超时：手动填写的相机 IP $manualHost 无法连接。可以清空 IP 让 App 自动查找，" +
                    "或填写相机屏幕上显示的实际 IP。"
            } else {
                "连接超时：没找到相机。确认手机 Wi-Fi 已连上相机热点；" +
                    "也可在「手动 SSID」中填写相机网络名，IP 留空自动查找。"
            }
        }
    }

    private fun cannotReachHint(): String =
        if (settings.mode.value == ConnectMode.STA) {
            "连不上相机端口：确认相机已加入同一个路由器 Wi-Fi，且路由器没有开启「AP 隔离」"
        } else {
            if (lastAttemptUsedManualHost) {
                "连不上手动填写的相机 IP ${lastManualHost.ifBlank { lastAttemptedHost }}。" +
                    "可以清空 IP 让 App 自动查找，或填写相机实际地址。"
            } else {
                "连不上相机端口：网络不可达。确认手机 Wi-Fi 已连上相机热点"
            }
        }

    /** "Downloaded" badge: true when an original or compressed copy is on the phone. */
    fun isImported(file: CameraFile): Boolean = settings.isImportedAny(file.handle, file.size)

    companion object {
        @Volatile
        private var instance: NikonLinkRepository? = null

        fun get(context: android.content.Context): NikonLinkRepository {
            return instance ?: synchronized(this) {
                instance ?: NikonLinkRepository(context.applicationContext as Application).also {
                    instance = it
                }
            }
        }
    }
}

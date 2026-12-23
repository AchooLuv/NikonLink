package com.achooluv.nikonlink.ptp

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import javax.net.SocketFactory
import kotlin.concurrent.withLock

/**
 * A PTP/IP client for Wi-Fi Nikon cameras.
 *
 * The transport is two TCP connections to port 15740: one command/data
 * connection that carries PTP transactions, and one event connection that the
 * camera pushes ObjectAdded/CaptureComplete events on. All transactions are
 * serialised; payloads are streamed so a 500 MB movie never lands in heap.
 */
class PtpIpClient(private val friendlyName: String) : Closeable {

    private companion object {
        /** Camera firmware drops connections that talk immediately after SYN-ACK. */
        const val POST_CONNECT_DELAY_MS = 350L

        /** Parameters for [Ptp.OP_NIKON_PAIRING_MODE]. */
        const val PAIRING_MODE_ENTER = 9
        const val PAIRING_MODE_LEAVE = 13

        /** Pause before a fresh Init while the body releases its single session slot. */
        const val SESSION_RELEASE_SETTLE_MS = 600L

        /** Pause after a stale CloseSession before retrying OpenSession. */
        const val SESSION_REOPEN_SETTLE_MS = 350L

        /** Nikon DeviceReady answers that all mean "ready" (besides RESP_OK). */
        val DEVICE_READY_CODES = setOf(0xA200, 0xA201, 0xA207)
    }

    /** Fixed initiator GUID that Nikon's own app announces, so the body treats us as a known host. */
    private val guid: ByteArray = byteArrayOf(
        0x00, 0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77,
        0x88.toByte(), 0x99.toByte(), 0xAA.toByte(), 0xBB.toByte(),
        0xCC.toByte(), 0xDD.toByte(), 0xEE.toByte(), 0xFF.toByte(),
    )

    private var cmdSocket: Socket? = null
    private var cmdOut: java.io.OutputStream? = null
    private var evtSocket: Socket? = null
    private var cmdInput: LeInput? = null

    private val txnLock = ReentrantLock()
    private var txnId = 0
    private var sessionId = 0

    @Volatile private var closed = true
    @Volatile private var eventThread: Thread? = null

    /** When the previous session/socket was torn down, for the reconnect settle delay. */
    @Volatile private var lastSessionClosedAt = 0L

    @Volatile var onEvent: ((PtpEvent) -> Unit)? = null
    @Volatile var onDisconnected: ((Throwable) -> Unit)? = null

    /** Transport-level hook used by the app to bind sockets to the camera's Wi-Fi network. */
    var socketFactory: SocketFactory = SocketFactory.getDefault()

    /** False when the body refused the event channel; downloads still work, events do not. */
    @Volatile
    var eventsAvailable: Boolean = false
        private set

    /** Last CloseSession result, for connection diagnostics. */
    @Volatile
    var lastCloseSessionOk: Boolean? = null
        private set

    /**
     * Dials [host]:[port], performs the PTP/IP handshake on both connections and
     * opens a PTP session. Blocking; call from a background dispatcher.
     */
    fun connect(host: String, port: Int = Ptp.PORT, connectTimeoutMs: Int = 12_000) {
        closeQuietly()
        settleAfterSessionClose()

        var cmdLocal: Socket? = null
        var evtLocal: Socket? = null
        try {
            val command = newSocket().also { cmdLocal = it }
            command.connect(InetSocketAddress(host, port), connectTimeoutMs)
            settleAfterConnect()
            val ack = runCatching { initCommand(command) }.getOrElse { e ->
                runCatching { command.close() }
                throw PtpLinkException("Handshake failed: ${e.message}", e)
            }

            val event = newSocket().also { evtLocal = it }
            event.connect(InetSocketAddress(host, port), connectTimeoutMs)
            settleAfterConnect()
            runCatching { event.soTimeout = 8_000 }
            // Keep the event socket open even when Init_Event_Request fails or times
            // out: closing a TCP connection to port 15740 mid-setup makes EXPEED 6
            // bodies (Z 30, Z 6II, ...) abort the whole Wi-Fi/PTP session. The
            // command session below still works; close()/closeQuietly() release the
            // socket later.
            val eventReady = runCatching { initEvent(event, ack.connectionNumber) }.isSuccess
            runCatching { event.soTimeout = 0 }

            cmdSocket = command
            cmdOut = command.getOutputStream()
            // Buffer the control channel so tiny packet headers / responses do not
            // turn into one syscall each; large data phases bypass the buffer.
            cmdInput = LeInput(BufferedInputStream(command.getInputStream(), 256 * 1024))
            evtSocket = event
            eventsAvailable = eventReady
            closed = false
            txnId = 0
            sessionId = 0

            if (eventReady) {
                eventThread = Thread({ readEventLoop(event) }, "nikonlink-events").apply {
                    isDaemon = true
                    start()
                }
            }

            openSessionRecovering(1)
        } catch (e: Exception) {
            runCatching { cmdLocal?.close() }
            runCatching { evtLocal?.close() }
            closeQuietly()
            throw e
        }
    }

    /** Waits out the tail of the camera's session-slot release window after a drop. */
    private fun settleAfterSessionClose() {
        val last = lastSessionClosedAt
        if (last <= 0L) return
        val wait = SESSION_RELEASE_SETTLE_MS - (System.currentTimeMillis() - last)
        if (wait > 0) sleepQuietly(wait)
    }

    private fun sleepQuietly(ms: Long) {
        runCatching { Thread.sleep(ms) }
    }

    /**
     * Opens the PTP session. A body that still holds the slot from a dead socket
     * answers SessionAlreadyOpen (0x201E); leaving that stale session in place makes
     * every later transaction fail, so close it and retry before giving up.
     */
    private fun openSessionRecovering(id: Int) {
        try {
            openSession(id)
            return
        } catch (e: PtpException) {
            if (e.code != Ptp.RESP_SESSION_ALREADY_OPEN) throw e
        }
        repeat(2) {
            runCatching { executeLocked(Ptp.OP_CLOSE_SESSION, IntArray(0), null, null) }
            sleepQuietly(SESSION_REOPEN_SETTLE_MS)
            try {
                executeLocked(Ptp.OP_OPEN_SESSION, intArrayOf(id), null, null)
                sessionId = id
                return
            } catch (e: PtpException) {
                if (e.code != Ptp.RESP_SESSION_ALREADY_OPEN) throw e
            }
        }
        // The body insists a session is open; adopt it like before.
        sessionId = id
    }

    private fun newSocket(): Socket = socketFactory.createSocket().apply {
        tcpNoDelay = true
        keepAlive = true
        soTimeout = 45_000
        runCatching { receiveBufferSize = 4 shl 20 }
        runCatching { sendBufferSize = 1 shl 20 }
    }

    /** Pause between the TCP handshake and the first PTP/IP packet (see [connect]). */
    private fun settleAfterConnect() {
        runCatching { Thread.sleep(POST_CONNECT_DELAY_MS) }
    }

    private class InitAck(val connectionNumber: Int)

    private fun initCommand(socket: Socket): InitAck {
        val out = socket.getOutputStream()
        val input = LeInput(socket.getInputStream())
        val payload = ByteArray(16 + friendlyName.length * 2 + 2 + 4)
        System.arraycopy(guid, 0, payload, 0, 16)
        val nameBytes = encodeUtf16z(friendlyName)
        System.arraycopy(nameBytes, 0, payload, 16, nameBytes.size)
        Le.putU32(payload, 16 + nameBytes.size, 0x00010000)
        Frame.writePacket(out, Ptp.PKT_INIT_COMMAND_REQUEST, payload)

        val (type, len) = Frame.readHeader(input)
        if (type == Ptp.PKT_INIT_FAIL) throw PtpLinkException("Camera refused the connection (InitFail)")
        if (type != Ptp.PKT_INIT_COMMAND_ACK) throw PtpLinkException("Unexpected handshake packet $type")
        val buf = ByteArray(len)
        input.readFully(buf, 0, len)
        val connNumber = Le.u32(buf, 0)
        return InitAck(connNumber)
    }

    private fun initEvent(socket: Socket, connectionNumber: Int) {
        val out = socket.getOutputStream()
        val input = LeInput(socket.getInputStream())
        val payload = ByteArray(4)
        Le.putU32(payload, 0, connectionNumber)
        Frame.writePacket(out, Ptp.PKT_INIT_EVENT_REQUEST, payload)

        val (type, len) = Frame.readHeader(input)
        if (type == Ptp.PKT_INIT_FAIL) throw PtpLinkException("Camera refused the event channel")
        if (type != Ptp.PKT_INIT_EVENT_ACK) throw PtpLinkException("Unexpected event handshake $type")
        input.skip(len.toLong())
    }

    private fun readEventLoop(socket: Socket) {
        val input = LeInput(BufferedInputStream(socket.getInputStream(), 8 * 1024))
        val out = runCatching { socket.getOutputStream() }.getOrNull()
        try {
            while (!closed) {
                val (type, len) = Frame.readHeader(input)
                when (type) {
                    Ptp.PKT_EVENT -> {
                        val buf = ByteArray(len)
                        input.readFully(buf, 0, len)
                        val event = decodeEvent(buf)
                        onEvent?.invoke(event)
                    }
                    Ptp.PKT_PROBE_REQUEST -> {
                        out?.let { Frame.writePacket(it, Ptp.PKT_PROBE_RESPONSE, ByteArray(0)) }
                    }
                    else -> input.skip(len.toLong())
                }
            }
        } catch (_: Throwable) {
            // Event channel failure only disables pushed events; the command channel
            // (downloads, live view polling, capture) keeps working.
        } finally {
            // Only touch shared state if this thread still belongs to the current
            // connection: a stale event thread must not disable a newer session.
            if (evtSocket === socket && !closed) eventsAvailable = false
        }
    }

    private fun decodeEvent(buf: ByteArray): PtpEvent {
        val code = Le.u16(buf, 0)
        val txn = Le.u32(buf, 2)
        val params = ArrayList<Int>((buf.size - 6) / 4)
        var off = 6
        while (off + 4 <= buf.size) {
            params += Le.u32(buf, off)
            off += 4
        }
        return PtpEvent(code, params.toIntArray())
    }

    /** Marks the link dead and notifies the owner exactly once per connection. */
    private fun markDead(cause: Throwable) {
        val wasOpen = !closed
        closed = true
        runCatching { cmdSocket?.close() }
        runCatching { evtSocket?.close() }
        cmdSocket = null
        evtSocket = null
        cmdInput = null
        cmdOut = null
        lastSessionClosedAt = System.currentTimeMillis()
        if (wasOpen) onDisconnected?.invoke(cause)
    }

    // ---------------------------------------------------------------- sessions

    fun openSession(id: Int = 1) {
        transaction(Ptp.OP_OPEN_SESSION, intArrayOf(id))
        sessionId = id
    }

    /**
     * Tries a graceful CloseSession, but never lets an in-flight library
     * transaction hold the app (and the camera's PTP/IP session) hostage.
     * If the transaction lock is busy, the sockets are closed instead; the
     * camera then drops the session as it does when the host disappears.
     */
    override fun close() {
        if (!closed) {
            val lockAcquired = runCatching {
                txnLock.tryLock(1_500, TimeUnit.MILLISECONDS)
            }.getOrDefault(false)
            if (lockAcquired) {
                val socket = cmdSocket
                val oldTimeout = runCatching { socket?.soTimeout }.getOrNull()
                try {
                    runCatching { socket?.soTimeout = 1_500 }
                    lastCloseSessionOk = runCatching {
                        executeLocked(Ptp.OP_CLOSE_SESSION, IntArray(0), null, null)
                        true
                    }.getOrDefault(false)
                } finally {
                    runCatching { if (oldTimeout != null) socket?.soTimeout = oldTimeout }
                    txnLock.unlock()
                }
            } else {
                lastCloseSessionOk = false
            }
        }
        markDead(PtpLinkException("Closed by app"))
        eventThread?.interrupt()
        eventThread = null
    }

    private fun closeQuietly() {
        val hadSockets = cmdSocket != null || evtSocket != null
        closed = true
        cmdSocket?.let { runCatching { it.close() } }
        evtSocket?.let { runCatching { it.close() } }
        cmdSocket = null
        evtSocket = null
        cmdInput = null
        cmdOut = null
        if (hadSockets) lastSessionClosedAt = System.currentTimeMillis()
    }

    // ------------------------------------------------------------ transactions

    /**
     * Runs one PTP transaction. [dataOut] is an optional host-to-device payload;
     * [sink] receives the device-to-host data phase as (input, byteCount).
     * Returns the response parameters.
     */
    private fun transaction(
        operation: Int,
        params: IntArray,
        dataOut: ByteArray? = null,
        sink: ((LeInput, Int) -> Unit)? = null,
    ): IntArray {
        txnLock.withLock {
            return try {
                executeLocked(operation, params, dataOut, sink)
            } catch (e: PtpException) {
                if (operation != Ptp.OP_OPEN_SESSION && e.code == Ptp.RESP_SESSION_NOT_OPEN) {
                    // Camera forgot the session after an idle drop: reopen and retry once.
                    val sid = if (sessionId == 0) 1 else sessionId
                    try {
                        reopenSessionLocked(sid)
                        executeLocked(operation, params, dataOut, sink)
                    } catch (retry: Throwable) {
                        if (retry is java.io.IOException && retry !is PtpException) markDead(retry)
                        throw retry
                    }
                } else {
                    throw e
                }
            }
        }
    }

    /** Opens a fresh session while the transaction lock is held (see [transaction]). */
    private fun reopenSessionLocked(id: Int) {
        try {
            executeLocked(Ptp.OP_OPEN_SESSION, intArrayOf(id), null, null)
            sessionId = id
        } catch (e: PtpException) {
            if (e.code != Ptp.RESP_SESSION_ALREADY_OPEN) throw e
            runCatching { executeLocked(Ptp.OP_CLOSE_SESSION, IntArray(0), null, null) }
            sleepQuietly(SESSION_REOPEN_SETTLE_MS)
            executeLocked(Ptp.OP_OPEN_SESSION, intArrayOf(id), null, null)
            sessionId = id
        }
    }

    private fun executeLocked(
        operation: Int,
        params: IntArray,
        dataOut: ByteArray?,
        sink: ((LeInput, Int) -> Unit)?,
    ): IntArray {
        val out = cmdOut ?: throw PtpLinkException("Not connected")
        val input = cmdInput ?: throw PtpLinkException("Not connected")
        if (closed) throw PtpLinkException("Not connected")

        txnId = if (txnId == Int.MAX_VALUE) 1 else txnId + 1
        val txn = txnId

        val reqPayload = ByteArray(4 + 2 + 4 + params.size * 4)
        Le.putU32(reqPayload, 0, if (dataOut != null) 2 else 1)
        Le.putU16(reqPayload, 4, operation)
        Le.putU32(reqPayload, 6, txn)
        params.forEachIndexed { i, p -> Le.putU32(reqPayload, 10 + i * 4, p) }

        try {
            Frame.writePacket(out, Ptp.PKT_OPERATION_REQUEST, reqPayload)

            if (dataOut != null) {
                val start = ByteArray(12)
                Le.putU32(start, 0, txn)
                Le.putU64(start, 4, dataOut.size.toLong())
                Frame.writePacket(out, Ptp.PKT_START_DATA, start)
                val end = ByteArray(4 + dataOut.size)
                Le.putU32(end, 0, txn)
                System.arraycopy(dataOut, 0, end, 4, dataOut.size)
                Frame.writePacket(out, Ptp.PKT_END_DATA, end)
            }

            while (true) {
                val (type, len) = Frame.readHeader(input)
                if (len > MAX_PACKET_PAYLOAD) {
                    throw PtpLinkException("PTP/IP packet too large: $len bytes")
                }
                when (type) {
                    Ptp.PKT_START_DATA -> input.skip(len.toLong())
                    Ptp.PKT_DATA, Ptp.PKT_END_DATA -> {
                        val payloadTxn = input.u32()
                        val dataLen = len - 4
                        if (payloadTxn != txn) {
                            input.skip(dataLen.toLong())
                        } else if (sink != null) {
                            sink(input, dataLen)
                        } else {
                            input.skip(dataLen.toLong())
                        }
                    }
                    Ptp.PKT_OPERATION_RESPONSE -> {
                        val buf = ByteArray(len)
                        input.readFully(buf, 0, len)
                        val code = Le.u16(buf, 0)
                        val respParams = ArrayList<Int>()
                        var off = 6
                        while (off + 4 <= buf.size) {
                            respParams += Le.u32(buf, off)
                            off += 4
                        }
                        if (code != Ptp.RESP_OK) throw PtpException(operation, code)
                        return respParams.toIntArray()
                    }
                    Ptp.PKT_PROBE_REQUEST -> Frame.writePacket(out, Ptp.PKT_PROBE_RESPONSE, ByteArray(0))
                    else -> input.skip(len.toLong())
                }
            }
        } catch (e: java.io.IOException) {
            if (e !is PtpException && e !is PtpLinkException) markDead(e)
            throw e
        }
    }

    // -------------------------------------------------------------- operations

    fun deviceInfo(): DeviceInfo = Datasets.deviceInfo(collect(Ptp.OP_GET_DEVICE_INFO, IntArray(0)))

    fun storageIds(): IntArray = Datasets.uint32Array(collect(Ptp.OP_GET_STORAGE_IDS, IntArray(0)))

    fun storageInfo(storageId: Int): StorageInfo =
        Datasets.storageInfo(storageId, collect(Ptp.OP_GET_STORAGE_INFO, intArrayOf(storageId)))

    fun objectHandles(storageId: Int, format: Int = Ptp.ALL_FORMATS, parent: Int = Ptp.ALL_HANDLES): IntArray =
        Datasets.uint32Array(collect(Ptp.OP_GET_OBJECT_HANDLES, intArrayOf(storageId, format, parent)))

    fun objectInfo(handle: Int): ObjectInfo =
        Datasets.objectInfo(collect(Ptp.OP_GET_OBJECT_INFO, intArrayOf(handle)))

    fun thumbnail(handle: Int): ByteArray = collect(Ptp.OP_GET_THUMB, intArrayOf(handle))

    /** Deletes a card object permanently (0x100B DeleteObject). */
    fun deleteObject(handle: Int) {
        collect(Ptp.OP_DELETE_OBJECT, intArrayOf(handle))
    }

    /** Nikon 640px preview; bodies that reject the vendor op throw a [PtpException]. */
    fun largeThumbnail(handle: Int): ByteArray = collect(Ptp.OP_NIKON_GET_LARGE_THUMB, intArrayOf(handle))

    fun batteryLevel(): Int {
        val raw = collect(Ptp.OP_GET_DEVICE_PROP_VALUE, intArrayOf(Ptp.PROP_BATTERY_LEVEL))
        return if (raw.isEmpty()) 0 else raw[0].toInt() and 0xFF
    }

    fun transferList(): IntArray = Datasets.uint32Array(collect(Ptp.OP_NIKON_GET_TRANSFER_LIST, IntArray(0)))

    fun setTransferListLock(lock: Boolean) {
        transaction(
            Ptp.OP_NIKON_SET_TRANSFER_LIST_LOCK,
            intArrayOf(if (lock) 3 else 0),
        )
    }

    /**
     * Registers this client as a smart device on the camera, the same way SnapBridge
     * does: enter pairing mode, read the one-time code, accept, leave the mode.
     * The camera asks the user to confirm on its screen.
     *
     * @return the pairing code, or an empty string when the body did not return one.
     */
    fun pairAsSmartDevice(): String {
        transaction(Ptp.OP_NIKON_PAIRING_MODE, intArrayOf(PAIRING_MODE_ENTER))
        val code = runCatching { readPairingCode() }.getOrDefault("")
        transaction(Ptp.OP_NIKON_COMPLETE_PAIRING, intArrayOf(Ptp.RESP_OK))
        runCatching { transaction(Ptp.OP_NIKON_PAIRING_MODE, intArrayOf(PAIRING_MODE_LEAVE)) }
        return code
    }

    private fun readPairingCode(): String =
        parsePairingCode(collect(Ptp.OP_NIKON_GET_PAIRING_CODE, IntArray(0)))

    /**
     * Releases the shutter remotely (op 0x9207). Blocks for roughly a second while
     * the body exposes; the caller runs it off the main thread.
     */
    fun capture(
        release: Int = Ptp.NIKON_CAPTURE_NO_AF,
        destination: Int = Ptp.NIKON_RELEASE_TO_SDRAM,
    ) {
        // SnapBridge arms the body first; DeviceReady may answer 0xA200/0xA201/0xA207,
        // which all mean "ready", so a failure here is not fatal.
        runCatching { transaction(Ptp.OP_NIKON_DEVICE_READY_CAPTURE, IntArray(0)) }
        transaction(Ptp.OP_NIKON_CAPTURE_RELEASE, intArrayOf(release, destination))
    }

    /** Storage IDs including the SDRAM slot; remote captures land there. */
    fun vendorStorageIds(): IntArray =
        Datasets.uint32Array(collect(Ptp.OP_NIKON_GET_VENDOR_STORAGE_IDS, IntArray(0)))



    /** Raw 0x90C7 payload; the camera may queue events here instead of the socket. */
    fun getEventRaw(): ByteArray = collect(Ptp.OP_NIKON_GET_EVENT, IntArray(0))

    /** AF-ON: asks the body to run autofocus (0x90C1, no params). */
    fun afDrive(): ByteArray = collect(Ptp.OP_NIKON_AF_DRIVE, intArrayOf())

    /** Moves the live-view AF point (0x9205) before driving focus. */
    fun changeAfArea(x: Int, y: Int): ByteArray =
        collect(Ptp.OP_NIKON_CHANGE_AF_AREA, intArrayOf(x, y))

    /** DevicePropDesc (0x1014): code, type, GetSet flag, then value/default/form. */
    fun propDescriptor(code: Int): ByteArray = collect(Ptp.OP_GET_DEVICE_PROP_DESC, intArrayOf(code))

    /** Reads one device property and returns its raw bytes (empty when absent). */
    fun readProp(code: Int): ByteArray = collect(Ptp.OP_GET_DEVICE_PROP_VALUE, intArrayOf(code))

    /** Writes a device property with the PTP data-out phase (value in the END packet). */
    fun writeProp(code: Int, value: ByteArray) {
        transaction(Ptp.OP_SET_DEVICE_PROP_VALUE, intArrayOf(code), dataOut = value)
    }

    /** Z bodies' frame getter (0x9428); payload is display-info header + JPEG. */
    fun liveViewImageEx(): ByteArray = collect(Ptp.OP_NIKON_GET_LIVE_VIEW_IMAGE_EX, IntArray(0))

    /** Legacy frame getter (0x9203), used when 0x9428 is unsupported. */
    fun liveViewImage(): ByteArray = collect(Ptp.OP_NIKON_GET_LIVE_VIEW_IMAGE, IntArray(0))

    /** Switch the body's application mode (0x9435); 1 = wireless/USB host control. */
    fun changeApplicationMode(mode: Int) {
        transaction(Ptp.OP_NIKON_CHANGE_APPLICATION_MODE, intArrayOf(mode))
    }

    /**
     * Sends an operation and returns its PTP response code instead of throwing on
     * non-OK answers. Used for busy probes such as DeviceReady (0x90C8).
     */
    fun responseCode(operation: Int, params: IntArray = IntArray(0)): Int {
        return try {
            transaction(operation, params)
            Ptp.RESP_OK
        } catch (e: PtpException) {
            e.code
        }
    }

    /** True when the body reports it finished the current operation (0x90C8 OK / 0xA200 series). */
    fun deviceReadyNow(): Boolean {
        val code = responseCode(Ptp.OP_NIKON_DEVICE_READY_CAPTURE)
        return code == Ptp.RESP_OK || code in DEVICE_READY_CODES
    }
    /** 0x90C0(0xFFFFFFFF): capture straight to SDRAM without autofocus. */
    fun captureSdram() {
        transaction(Ptp.OP_NIKON_CAPTURE_TO_SDRAM, intArrayOf(-1))
    }

    /** Individual steps so the caller can log which one the body rejects. */
    fun changeCameraMode(mode: Int) {
        transaction(Ptp.OP_NIKON_CHANGE_CAMERA_MODE, intArrayOf(mode))
    }

    fun startLiveViewOnly() {
        transaction(Ptp.OP_NIKON_START_LIVE_VIEW, IntArray(0))
    }

    /** Ends remote mode: 0x9202 is EndLiveView (not DeviceReady). */
    fun stopLiveView() {
        runCatching { transaction(Ptp.OP_NIKON_END_LIVE_VIEW, IntArray(0)) }
    }

    /** Hands live view back to the camera body (0x90C2 with 0). */
    fun returnToCamera() {
        runCatching { transaction(Ptp.OP_NIKON_CHANGE_CAMERA_MODE, intArrayOf(0)) }
    }

    /**
     * Streams [length] bytes of object [handle] starting at [offset] into [sink].
     * Returns the byte count actually written (camera-reported when available).
     */
    fun downloadRange(handle: Int, offset: Long, length: Int, sink: (LeInput, Int) -> Unit): Long {
        var written = 0L
        val params = intArrayOf(handle, offset.toInt(), length)
        val resp = transaction(Ptp.OP_GET_PARTIAL_OBJECT, params, null) { input, count ->
            sink(input, count)
            written += count
        }
        val reported = if (resp.isNotEmpty()) (resp[0].toLong() and 0xFFFFFFFFL) else written
        return if (reported > 0) reported else written
    }

    /** Streams the whole object with GetObject (no resume support). Returns bytes written. */
    fun downloadObject(handle: Int, sink: (LeInput, Int) -> Unit): Long {
        var written = 0L
        transaction(Ptp.OP_GET_OBJECT, intArrayOf(handle), null) { input, count ->
            sink(input, count)
            written += count
        }
        return written
    }

    /**
     * Streams the first [maxBytes] of an object. EXIF sits at the head of JPEG/NEF,
     * so this reads camera/lens metadata without pulling a whole RAW.
     */
    fun readHead(handle: Int, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream(maxBytes)
        transaction(Ptp.OP_GET_PARTIAL_OBJECT, intArrayOf(handle, 0, maxBytes), null) { input, count ->
            val buffer = ByteArray(count)
            input.readFully(buffer, 0, count)
            out.write(buffer, 0, count)
        }
        return out.toByteArray()
    }

    /** Cheap round-trip that keeps the idle link warm. */
    fun keepAlive() {
        storageIds()
    }

    private fun collect(operation: Int, params: IntArray): ByteArray {
        val buffer = ByteArrayOutputStream(512)
        transaction(operation, params, null) { input, count ->
            if (count < 0 || count > MAX_PACKET_PAYLOAD) {
                throw PtpLinkException("PTP/IP data phase too large: $count bytes")
            }
            val chunk = ByteArray(count)
            input.readFully(chunk, 0, count)
            buffer.write(chunk)
        }
        return buffer.toByteArray()
    }
}

/** Upper bound for a single PTP/IP payload; camera control replies are far smaller. */
private const val MAX_PACKET_PAYLOAD = 64 * 1024 * 1024

/** A PTP event delivered on the event channel. */
class PtpEvent(val code: Int, val params: IntArray)

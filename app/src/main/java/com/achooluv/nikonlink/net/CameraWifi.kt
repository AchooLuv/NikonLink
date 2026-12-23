package com.achooluv.nikonlink.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Joins the camera's own Wi-Fi access point and hands back the [Network] so the
 * PTP/IP sockets can be bound to it (the phone keeps cellular data meanwhile).
 */
class CameraWifi(private val context: Context) {

    private val connectivity: ConnectivityManager? =
        context.getSystemService(ConnectivityManager::class.java)

    @Volatile
    var network: Network? = null
        private set

    private var callback: ConnectivityManager.NetworkCallback? = null
    private var wifiLock: WifiManager.WifiLock? = null

    @Volatile
    private var lockLowLatency = false

    /**
     * Keeps the Wi-Fi radio awake while a PTP session is open. Screen-off otherwise
     * lets the link sleep, the body keeps the stale session, and reconnects fail
     * until the user toggles Wi-Fi. Low-latency mode is reserved for transfers and
     * live view; idle sessions use the cheaper full-power lock.
     */
    @Suppress("DEPRECATION")
    fun acquireLock(lowLatency: Boolean = true) {
        val manager = context.getSystemService(WifiManager::class.java) ?: return
        runCatching {
            val existing = wifiLock
            if (existing != null && existing.isHeld && lockLowLatency == lowLatency) return
            existing?.let { if (it.isHeld) it.release() }
            val mode = if (lowLatency) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL
            val lock = manager.createWifiLock(mode, "NikonLink:ptp")
            lock.acquire()
            wifiLock = lock
            lockLowLatency = lowLatency
        }
    }

    fun releaseLock() {
        runCatching { wifiLock?.takeIf { it.isHeld }?.release() }
        wifiLock = null
        lockLowLatency = false
    }

    /** SSID the phone is currently associated with, or null. */
    fun currentSsid(): String? {
        val wifi = context.getSystemService(WifiManager::class.java) ?: return null
        @Suppress("DEPRECATION")
        val info = wifi.connectionInfo ?: return null
        @Suppress("DEPRECATION")
        val raw = info.ssid ?: return null
        val ssid = raw.trim('"', ' ')
        return ssid.ifBlank { null }
    }

    /** True for the access points Nikon bodies announce ("NIKON_..."). */
    fun looksLikeCamera(ssid: String?): Boolean =
        ssid?.uppercase()?.contains("NIKON") == true

    /**
     * Finds the [Network] for the Wi-Fi the phone is currently associated with, so
     * PTP/IP sockets can be bound to it. When the camera hotspot has no internet,
     * Android's default route may be mobile data; binding keeps the session on the
     * camera's network without asking for a new Wi-Fi connection.
     */
    @Suppress("DEPRECATION")
    fun currentWifiNetwork(): Network? {
        val cm = connectivity ?: return null
        val wifi = runCatching { cm.allNetworks }.getOrNull().orEmpty().filter { n ->
            runCatching {
                cm.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            }.getOrDefault(false)
        }
        if (wifi.isEmpty()) return null
        val ssid = currentSsid()
        if (ssid != null) {
            wifi.firstOrNull { networkSsid(cm, it)?.equals(ssid, ignoreCase = true) == true }
                ?.let { return it }
        }
        val active = runCatching { cm.activeNetwork }.getOrNull()
        if (active != null) {
            wifi.firstOrNull { it == active }?.let { return it }
        }
        return wifi.singleOrNull()
    }

    private fun networkSsid(cm: ConnectivityManager, network: Network): String? {
        val caps = runCatching { cm.getNetworkCapabilities(network) }.getOrNull() ?: return null
        @Suppress("DEPRECATION")
        val info = caps.transportInfo as? android.net.wifi.WifiInfo ?: return null
        @Suppress("DEPRECATION")
        val raw = info.ssid ?: return null
        return raw.trim('"', ' ').takeIf { it.isNotBlank() && !it.contains("unknown", ignoreCase = true) }
    }

    /**
     * Requests the camera AP described by [ssid]/[passphrase]. Suspends until the
     * system reports the network as available, or throws after [timeoutMs].
     */
    suspend fun requestNetwork(
        ssid: String,
        passphrase: String,
        timeoutMs: Long = 60_000,
    ): Network = suspendCancellableCoroutine { cont ->
        val cm = connectivity ?: throw IOException("系统网络服务不可用")

        val specifierBuilder = WifiNetworkSpecifier.Builder().setSsid(ssid)
        if (passphrase.isNotBlank()) {
            // Nikon bodies can expose a WPA3-SAE hotspot. Passing that password
            // through setWpa2Passphrase makes Android report the network as
            // unavailable; pick the correct security method from scan results.
            @Suppress("DEPRECATION")
            val useWpa3 = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                runCatching {
                    context.getSystemService(WifiManager::class.java)
                        ?.scanResults
                        ?.any { it.SSID == ssid && it.capabilities.contains("SAE", true) } == true
                }.getOrDefault(false)
            if (useWpa3) {
                @Suppress("DEPRECATION")
                specifierBuilder.setWpa3Passphrase(passphrase)
            } else {
                specifierBuilder.setWpa2Passphrase(passphrase)
            }
        }

        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifierBuilder.build())
            .build()

        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                this@CameraWifi.network = network
                if (cont.isActive) cont.resume(network)
            }

            override fun onUnavailable() {
                if (cont.isActive) {
                    cont.resumeWithException(
                        IOException("无法加入相机 Wi-Fi：请确认相机 Wi-Fi 已开启、密码正确"),
                    )
                }
            }

            override fun onLost(network: Network) {
                if (this@CameraWifi.network === network) this@CameraWifi.network = null
            }
        }
        callback?.let { old -> runCatching { cm.unregisterNetworkCallback(old) } }
        callback = cb
        runCatching { cm.requestNetwork(request, cb, timeoutMs.toInt()) }
            .onFailure { if (cont.isActive) cont.resumeWithException(it) }

        cont.invokeOnCancellation {
            runCatching { cm.unregisterNetworkCallback(cb) }
            if (callback === cb) callback = null
        }
    }

    /** Releases the request-network callback, dropping the camera Wi-Fi association. */
    fun release() {
        callback?.let { cb -> runCatching { connectivity?.unregisterNetworkCallback(cb) } }
        callback = null
        network = null
    }

    companion object {
        /** Camera APs assign themselves this address when they host the network. */
        const val DEFAULT_CAMERA_HOST = "192.168.1.1"
    }
}

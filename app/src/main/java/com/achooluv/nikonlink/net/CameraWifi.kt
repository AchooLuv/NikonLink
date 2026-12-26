package com.achooluv.nikonlink.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import com.achooluv.nikonlink.Diagnostics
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

    /**
     * Keeps the Wi-Fi radio awake while a PTP session is open. Screen-off otherwise
     * lets the link sleep, the body keeps the stale session, and reconnects fail
     * until the user toggles Wi-Fi.
     */
    fun acquireLock() {
        val manager = context.getSystemService(WifiManager::class.java) ?: return
        runCatching {
            val lock = wifiLock ?: manager.createWifiLock(
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY,
                "NikonLink:ptp",
            ).also { wifiLock = it }
            if (!lock.isHeld) lock.acquire()
        }
    }

    fun releaseLock() {
        runCatching { wifiLock?.takeIf { it.isHeld }?.release() }
        wifiLock = null
    }

    /** SSID the phone is currently associated with, or null. */
    fun currentSsid(): String? {
        val wifi = context.getSystemService(WifiManager::class.java)
        @Suppress("DEPRECATION")
        val managerSsid = wifi?.connectionInfo?.ssid
        usableSsid(managerSsid)?.let { return it }

        // Some ROMs redact WifiManager.connectionInfo while the connected network's
        // transport info still carries the SSID. Try that before giving up, so a
        // visible SSID can still be compared with the saved / manual one.
        val cm = connectivity ?: return null
        val network = connectedWifiNetwork() ?: return null
        val info = runCatching {
            cm.getNetworkCapabilities(network)?.transportInfo as? android.net.wifi.WifiInfo
        }.getOrNull() ?: return null
        @Suppress("DEPRECATION")
        return usableSsid(info.ssid)
    }

    private fun usableSsid(raw: String?): String? {
        val ssid = raw?.trim('"', ' ')?.trim().orEmpty()
        return ssid.takeIf {
            it.isNotBlank() && !it.contains("unknown", ignoreCase = true) && !it.startsWith("<")
        }
    }

    /**
     * Currently connected Wi-Fi network, even when it is not the system default
     * (camera APs have no internet) and even when SSID access is restricted by
     * having location services off. Null when the phone is not on Wi-Fi.
     */
    fun connectedWifiNetwork(): Network? {
        val cm = connectivity ?: return null
        val active = cm.activeNetwork
        if (active != null &&
            cm.getNetworkCapabilities(active)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        ) {
            return active
        }
        return runCatching {
            cm.allNetworks.firstOrNull { network ->
                cm.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            }
        }.getOrNull()
    }

    /** True for the access points Nikon bodies announce ("NIKON_..."). */
    fun looksLikeCamera(ssid: String?): Boolean =
        ssid?.uppercase()?.contains("NIKON") == true

    /**
     * Requests the camera AP described by [ssid]/[passphrase]. Suspends until the
     * system reports the network as available, or throws after [timeoutMs].
     */
    suspend fun requestNetwork(
        ssid: String,
        passphrase: String,
        timeoutMs: Long = 60_000,
    ): Network {
        val hint = if (passphrase.isBlank()) null else scanWpa3Hint(ssid)
        val firstWpa3 = hint == true
        Diagnostics.log(
            "Wi-Fi 加入尝试：$ssid，扫描判断=${hint?.let { if (it) "WPA3" else "WPA2" } ?: "未知"}，" +
                "先试 ${if (firstWpa3) "WPA3" else "WPA2"}",
        )
        return try {
            requestNetworkAttempt(ssid, passphrase, timeoutMs, firstWpa3)
        } catch (e: IOException) {
            // Scan results may be stale or unavailable (e.g. no location permission).
            // Retry the other security method once on Android 10+.
            if (passphrase.isBlank() || Build.VERSION.SDK_INT < Wpa3Policy.MIN_SDK) throw e
            Diagnostics.log("Wi-Fi 加入失败：${e.message}；改用 ${if (firstWpa3) "WPA2" else "WPA3"} 重试")
            requestNetworkAttempt(ssid, passphrase, timeoutMs, !firstWpa3)
        }
    }

    @Suppress("DEPRECATION")
    private fun scanWpa3Hint(ssid: String): Boolean? {
        val wifi = context.getSystemService(WifiManager::class.java) ?: return null
        val results = runCatching { wifi.scanResults }.getOrNull() ?: return null
        val capabilities = results.filter { it.SSID == ssid }.map { it.capabilities }
        return Wpa3Policy.preference(Build.VERSION.SDK_INT, capabilities.ifEmpty { null })
    }

    private suspend fun requestNetworkAttempt(
        ssid: String,
        passphrase: String,
        timeoutMs: Long,
        useWpa3: Boolean,
    ): Network = suspendCancellableCoroutine { cont ->
        val cm = connectivity ?: throw IOException("系统网络服务不可用")

        val specifierBuilder = WifiNetworkSpecifier.Builder().setSsid(ssid)
        if (passphrase.isNotBlank()) {
            if (useWpa3 && Build.VERSION.SDK_INT >= Wpa3Policy.MIN_SDK) {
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

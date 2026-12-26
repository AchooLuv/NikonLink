package com.achooluv.nikonlink.transfer

import android.net.Network
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket

/** TCP reachability probes for a camera already found on the local network. */
object CameraDiscovery {

    /**
     * Connects to [host]:[port] and immediately closes it. Only use from STA paths:
     * a bare probe to 15740 can make EXPEED 6 bodies drop their own hotspot, so AP
     * mode connects directly with the real PTP/IP handshake instead.
     */
    fun probe(host: String, port: Int, network: Network?, timeoutMs: Int = 1500): Boolean {
        val socket = try {
            network?.socketFactory?.createSocket() ?: Socket()
        } catch (_: Exception) {
            return false
        }
        return try {
            socket.connect(InetSocketAddress(host, port), timeoutMs)
            true
        } catch (_: IOException) {
            false
        } finally {
            runCatching { socket.close() }
        }
    }
}

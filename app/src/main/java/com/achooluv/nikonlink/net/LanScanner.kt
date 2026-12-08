package com.achooluv.nikonlink.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import javax.net.SocketFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * Finds a camera that is already on the local network (Wi-Fi station mode).
 *
 * Subnets come from the [LinkProperties] of every Wi-Fi network (falling back to
 * interface enumeration), and probes are bound to that Wi-Fi network so the
 * system cannot route them over cellular.
 */
object LanScanner {

    private const val CONCURRENCY = 32
    private const val PROGRESS_EVERY = 32

    @Suppress("DEPRECATION") // allNetworks is still the only way to see both Wi-Fi links
    private fun wifiNetworks(context: Context): List<Network> {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return emptyList()
        return runCatching {
            cm.allNetworks.filter { network ->
                cm.getNetworkCapabilities(network)
                    ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            }
        }.getOrDefault(emptyList())
    }

    fun localSubnets(context: Context): List<String> {
        val fromNetworks = subnetsOf(context, wifiNetworks(context))
        return fromNetworks.ifEmpty { interfaceSubnets() }
    }

    private fun subnetsOf(context: Context, networks: List<Network>): List<String> {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return emptyList()
        val prefixes = LinkedHashSet<String>()
        networks.forEach { network ->
            runCatching { cm.getLinkProperties(network) }.getOrNull()?.let { collectPrefixes(it, prefixes) }
        }
        if (prefixes.isEmpty()) {
            runCatching { cm.getLinkProperties(cm.activeNetwork) }.getOrNull()
                ?.let { collectPrefixes(it, prefixes) }
        }
        return prefixes.toList()
    }

    private fun interfaceSubnets(): List<String> {
        val prefixes = LinkedHashSet<String>()
        runCatching {
            NetworkInterface.getNetworkInterfaces().toList().forEach { iface ->
                if (!iface.isUp || iface.isLoopback) return@forEach
                iface.inetAddresses.toList().forEach { address ->
                    val ip = address as? Inet4Address ?: return@forEach
                    if (ip.isLoopbackAddress || ip.isLinkLocalAddress) return@forEach
                    prefixes += prefixOf(ip)
                }
            }
        }
        return prefixes.toList()
    }

    private fun collectPrefixes(props: LinkProperties, into: MutableSet<String>) {
        props.linkAddresses.forEach { link ->
            val ip = link.address as? Inet4Address ?: return@forEach
            if (ip.isLoopbackAddress || ip.isLinkLocalAddress) return@forEach
            into += prefixOf(ip)
        }
    }

    private fun prefixOf(ip: Inet4Address): String {
        val b = ip.address
        return "${b[0].toInt() and 0xFF}.${b[1].toInt() and 0xFF}.${b[2].toInt() and 0xFF}."
    }

    suspend fun scan(
        context: Context,
        port: Int = 15740,
        timeoutMs: Int = 650,
        extraHost: String? = null,
        onProgress: ((Int) -> Unit)? = null,
    ): List<String> = withContext(Dispatchers.IO.limitedParallelism(CONCURRENCY)) {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val networks = wifiNetworks(context)
        val prefixNetwork = LinkedHashMap<String, Network>()
        if (cm != null) {
            networks.forEach { network ->
                runCatching { cm.getLinkProperties(network) }.getOrNull()?.let { props ->
                    val prefixes = LinkedHashSet<String>()
                    collectPrefixes(props, prefixes)
                    prefixes.forEach { prefix -> prefixNetwork.putIfAbsent(prefix, network) }
                }
            }
        }
        val prefixes = LinkedHashSet(prefixNetwork.keys)
        if (prefixes.isEmpty()) {
            prefixes += interfaceSubnets()
            prefixes.forEach { prefix -> prefixNetwork.putIfAbsent(prefix, networks.firstOrNull() ?: return@forEach) }
        }
        extraHost?.trim()?.takeIf { it.count { ch -> ch == '.' } == 3 }?.let { host ->
            prefixes += host.substringBeforeLast('.') + "."
        }
        if (prefixes.isEmpty()) return@withContext emptyList()

        val factories = prefixNetwork.mapValues { (_, network) ->
            runCatching { network.socketFactory }.getOrNull()
        }
        val targets = prefixes.flatMap { prefix ->
            val factory = factories[prefix]
            (1..254).map { host -> "$prefix$host" to factory }
        }.distinctBy { it.first }
        val gate = Semaphore(CONCURRENCY)
        val done = AtomicInteger()

        coroutineScope {
            targets.map { (host, factory) ->
                async {
                    val open = gate.withPermit { reachable(host, port, timeoutMs, factory) }
                    val checked = done.incrementAndGet()
                    if (checked % PROGRESS_EVERY == 0) onProgress?.invoke(checked)
                    if (open) host else null
                }
            }.awaitAll().filterNotNull()
        }.sortedBy { it.substringAfterLast('.').toIntOrNull() ?: 0 }
    }

    private fun reachable(host: String, port: Int, timeoutMs: Int, factory: SocketFactory?): Boolean {
        val socket: Socket = runCatching { factory?.createSocket() ?: Socket() }.getOrNull() ?: return false
        return try {
            socket.connect(InetSocketAddress(host, port), timeoutMs)
            true
        } catch (_: Exception) {
            false
        } finally {
            runCatching { socket.close() }
        }
    }
}

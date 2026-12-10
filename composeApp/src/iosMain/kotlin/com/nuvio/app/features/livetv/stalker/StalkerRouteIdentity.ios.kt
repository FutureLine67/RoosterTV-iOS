package com.nuvio.app.features.livetv.stalker

import com.nuvio.stalker.StalkerError
import com.nuvio.stalker.StalkerException
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.pointed
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import platform.posix.IFF_UP
import platform.darwin.freeifaddrs
import platform.darwin.getifaddrs
import platform.darwin.ifaddrs

internal const val IOS_DIRECT_STALKER_ROUTE = "OFF:IOS_SYSTEM_ROUTE"

internal fun iosStalkerRouteForInterfaces(interfaceNames: Iterable<String>): String? =
    if (interfaceNames.any(::isIosTunnelInterface)) null else IOS_DIRECT_STALKER_ROUTE

internal fun isIosTunnelInterface(name: String): Boolean =
    name.startsWith("utun", ignoreCase = true) ||
        name.startsWith("ipsec", ignoreCase = true) ||
        name.startsWith("ppp", ignoreCase = true) ||
        name.startsWith("tun", ignoreCase = true) ||
        name.startsWith("tap", ignoreCase = true)

@OptIn(ExperimentalForeignApi::class)
internal fun currentIosStalkerRouteIdentity(): String = memScoped {
    val head = alloc<CPointerVar<ifaddrs>>()
    if (getifaddrs(head.ptr) != 0) throw StalkerRoutingException()
    val first = head.value ?: throw StalkerRoutingException()
    try {
        val names = mutableListOf<String>()
        var item = first
        while (true) {
            val address = item.pointed
            if ((address.ifa_flags.toInt() and IFF_UP) != 0) {
                address.ifa_name?.toKString()?.takeIf { it.isNotBlank() }?.let(names::add)
            }
            item = address.ifa_next ?: break
        }
        iosStalkerRouteForInterfaces(names) ?: throw StalkerRoutingException()
    } finally {
        freeifaddrs(first)
    }
}

internal fun checkIosStalkerRoute(route: String, portalUrl: String?, actualUrl: String) {
    if (route != IOS_DIRECT_STALKER_ROUTE) throw StalkerException(StalkerError.STALE_SESSION)
    if (!iosStalkerUrlsUseSameRoute(portalUrl, actualUrl)) throw StalkerRouteMismatchException()
    if (currentIosStalkerRouteIdentity() != route) throw StalkerException(StalkerError.STALE_SESSION)
}

internal fun iosStalkerUrlsUseSameRoute(portalUrl: String?, actualUrl: String): Boolean = runCatching {
    val media = com.nuvio.stalker.StalkerWire.httpUrl(actualUrl)
    if (media.fragment.isNotEmpty()) return@runCatching false
    if (portalUrl == null) return@runCatching true
    val portal = com.nuvio.stalker.StalkerWire.httpUrl(portalUrl)
    portal.fragment.isEmpty()
}.getOrDefault(false)

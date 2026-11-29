package com.contadorpersonas.server

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface

object NetUtil {
    /** IPv4 de la interfaz Wi-Fi (o la primera IPv4 privada disponible). */
    fun localIpv4(): Inet4Address? {
        return try {
            val ifs = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                .filter { it.isUp && !it.isLoopback }
                .sortedBy { if (it.name.startsWith("wlan")) 0 else 1 }
            for (nif in ifs) {
                for (addr in nif.inetAddresses) {
                    if (addr is Inet4Address && addr.isSiteLocalAddress) return addr
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    /** true si la dirección es de red local: RFC 1918, link-local, loopback o IPv6 ULA. */
    fun isPrivate(ip: String): Boolean {
        return try {
            val clean = ip.trim().removePrefix("[").removeSuffix("]").substringBefore('%')
            if (clean.isEmpty() || !clean.all { it.isDigit() || it in "abcdefABCDEF:." }) return false
            val a = InetAddress.getByName(clean) // literal: no hace DNS
            when {
                a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress -> true
                a is Inet6Address -> (a.address[0].toInt() and 0xFE) == 0xFC
                else -> false
            }
        } catch (_: Exception) {
            false
        }
    }
}

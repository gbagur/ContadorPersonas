package com.contadorpersonas.server

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import java.net.InetAddress
import javax.jmdns.JmDNS
import javax.jmdns.ServiceInfo

/**
 * Anuncia el equipo por mDNS como "<nombre>.local" y publica el servicio HTTP (_http._tcp).
 * Se usa JmDNS porque NsdManager no permite fijar el nombre de host.
 */
class MdnsAdvertiser(context: Context) {
    private val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private var lock: WifiManager.MulticastLock? = null
    private var jmdns: JmDNS? = null

    @Volatile
    var hostName: String? = null
        private set

    /** Bloqueante: llamar desde un hilo de IO. */
    @Synchronized
    fun start(name: String, port: Int, address: InetAddress) {
        stop()
        try {
            lock = wifi.createMulticastLock("contador-mdns").apply { setReferenceCounted(false); acquire() }
            val safe = name.lowercase().replace(Regex("[^a-z0-9-]"), "-").trim('-').ifEmpty { "contador" }
            val j = JmDNS.create(address, safe)
            j.registerService(ServiceInfo.create("_http._tcp.local.", "Contador de peatones", port, "path=/"))
            jmdns = j
            hostName = "$safe.local"
            Log.i("Mdns", "Anunciado $hostName en ${address.hostAddress}:$port")
        } catch (e: Exception) {
            Log.w("Mdns", "No se pudo anunciar mDNS: ${e.message}")
            stop()
        }
    }

    @Synchronized
    fun stop() {
        try { jmdns?.unregisterAllServices() } catch (_: Exception) {}
        try { jmdns?.close() } catch (_: Exception) {}
        jmdns = null
        hostName = null
        try { lock?.release() } catch (_: Exception) {}
        lock = null
    }
}

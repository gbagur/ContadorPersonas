package com.contadorpersonas.service

import android.graphics.Bitmap
import android.view.Surface
import com.contadorpersonas.counting.TrackPoint
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.atomic.AtomicInteger

/** Estado observable del contador (lo publica el servicio; lo leen la UI y el servidor web). */
data class Status(
    val running: Boolean = false,
    val paused: Boolean = false,
    val startedAt: Long = 0,
    val fps: Float = 0f,
    val inferenceMs: Long = 0,
    val preMs: Long = 0,
    val frameMs: Long = 0,
    val backend: String = "",
    val inputSize: Int = 0,
    val night: Boolean = false,
    val brightness: Float = 0f,
    val thermalStatus: Int = 0,
    val throttled: Boolean = false,
    val batteryPct: Int = -1,
    val batteryTempC: Float = 0f,
    val charging: Boolean = false,
    val todayAB: Int = 0,
    val todayBA: Int = 0,
    val activeTracks: Int = 0,
    val ip: String? = null,
    val port: Int = 8080,
    val mdnsHost: String? = null,
    val webRunning: Boolean = false,
    val clients: Int = 0,
    val lastBucketTs: Long = 0,
    val lastFrameMs: Long = 0,
    val degraded: Boolean = false,
    val error: String? = null,
) {
    val url: String? get() = ip?.let { "http://$it:$port" }
    val mdnsUrl: String? get() = mdnsHost?.let { "http://$it:$port" }
}

data class PreviewFrame(val bitmap: Bitmap, val tracks: List<TrackPoint>, val tsMs: Long)

object CounterState {
    val status = MutableStateFlow(Status())
    val preview = MutableStateFlow<PreviewFrame?>(null)

    /** Cantidad de pantallas mirando la vista previa (si es 0 no se generan cuadros para la UI). */
    val previewSubscribers = AtomicInteger(0)

    /** Rotación de la pantalla de la actividad (landscape 90 o 270), para orientar la imagen. */
    val targetRotation = AtomicInteger(Surface.ROTATION_90)

    /** Eventos Server-Sent Events ya formateados (bloques cerrados y estado). */
    val sse = MutableSharedFlow<String>(replay = 0, extraBufferCapacity = 256, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    val sseClients = AtomicInteger(0)
}

package com.contadorpersonas.counting

import java.util.TreeMap

/** Bloque cerrado de 5 segundos. [ts] = inicio del bloque en segundos epoch UTC (múltiplo de 5). */
data class Bucket(val ts: Long, val ab: Int, val ba: Int, val degraded: Boolean)

/**
 * Acumula cruces en bloques de 5 s alineados al reloj y los entrega al [sink] cuando cierran
 * (fin del bloque + [graceMs]). Solo genera bloques mientras está activo y llegan cuadros,
 * de modo que "sin bloque" = "no se estaba contando" y "bloque en 0" = "no pasó nadie".
 */
class BucketAccumulator(
    private val graceMs: Long = 2000,
    private val sink: (Bucket) -> Unit,
) {
    companion object {
        const val BUCKET_SEC = 5L
        /** Menos de esta cantidad de cuadros en el bloque (≈ 2 FPS) lo marca como degradado. */
        const val MIN_FRAMES = 10

        fun bucketStart(tMs: Long): Long = Math.floorDiv(tMs / 1000, BUCKET_SEC) * BUCKET_SEC
    }

    private class Open(var ab: Int = 0, var ba: Int = 0, var frames: Int = 0, var degradedFrames: Int = 0)

    private val open = TreeMap<Long, Open>()

    @Volatile
    var active: Boolean = false
        private set

    @Synchronized
    fun setActive(value: Boolean) {
        if (active && !value) flushAll()
        active = value
    }

    @Synchronized
    fun onFrame(tMs: Long, degraded: Boolean) {
        if (!active) return
        val b = open.getOrPut(bucketStart(tMs)) { Open() }
        b.frames++
        if (degraded) b.degradedFrames++
    }

    @Synchronized
    fun onCrossing(tMs: Long, dir: Direction) {
        if (!active) return
        val b = open.getOrPut(bucketStart(tMs)) { Open() }
        when (dir) {
            Direction.A_TO_B -> b.ab++
            Direction.B_TO_A -> b.ba++
        }
    }

    /** Cierra los bloques vencidos. Llamar ~1 vez por segundo. */
    @Synchronized
    fun tick(nowMs: Long) {
        while (open.isNotEmpty()) {
            val first = open.firstKey()
            if ((first + BUCKET_SEC) * 1000 + graceMs > nowMs) break
            emit(first, open.remove(first)!!)
        }
    }

    @Synchronized
    fun flushAll() {
        while (open.isNotEmpty()) {
            val first = open.firstKey()
            emit(first, open.remove(first)!!)
        }
    }

    private fun emit(ts: Long, b: Open) {
        val degraded = b.frames < MIN_FRAMES || b.degradedFrames * 5 > b.frames
        sink(Bucket(ts, b.ab, b.ba, degraded))
    }
}

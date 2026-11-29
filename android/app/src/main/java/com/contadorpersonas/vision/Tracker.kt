package com.contadorpersonas.vision

/**
 * Tracker multi-objeto inspirado en ByteTrack:
 *  - Filtro de Kalman de velocidad constante (independiente por eje: cx, cy, w, h) con dt variable.
 *  - Asociación en dos etapas: primero detecciones de alta confianza, luego las de baja confianza
 *    contra los tracks que quedaron sin asociar (recupera personas parcialmente ocluidas).
 *  - Los tracks perdidos se conservan [lostTimeoutMs] para tolerar pérdidas breves de detección.
 *
 * Lógica pura de Kotlin (sin Android) para poder probarla con tests unitarios.
 */
class Tracker(
    var highThresh: Float = 0.30f,
    var lowThresh: Float = 0.10f,
    var newTrackThresh: Float = 0.35f,
    var matchIouHigh: Float = 0.20f,
    var matchIouLow: Float = 0.40f,
    var lostTimeoutMs: Long = 1200,
    var minHits: Int = 3,
) {
    class Track internal constructor(val id: Int, box: Box, score: Float, tMs: Long) {
        internal val kx = Kalman1D(box.cx.toDouble())
        internal val ky = Kalman1D(box.cy.toDouble())
        internal val kw = Kalman1D(box.w.toDouble())
        internal val kh = Kalman1D(box.h.toDouble())
        var score: Float = score; internal set
        var hits: Int = 1; internal set
        var lastSeenMs: Long = tMs; internal set
        internal var lastPredMs: Long = tMs
        /** true si fue asociado a una detección en el último update. */
        var matched: Boolean = true; internal set
        var confirmed: Boolean = false; internal set

        val box: Box
            get() = Box.fromCenter(kx.x.toFloat(), ky.x.toFloat(), kw.x.toFloat().coerceAtLeast(1e-4f), kh.x.toFloat().coerceAtLeast(1e-4f))

        internal fun predict(tMs: Long) {
            val dt = ((tMs - lastPredMs).coerceAtLeast(0L)) / 1000.0
            lastPredMs = tMs
            if (dt <= 0.0) return
            val h = kh.x.coerceAtLeast(0.01)
            // Ruido de proceso proporcional a la altura de la persona (invariante de escala).
            kx.predict(dt, 1.5 * h)
            ky.predict(dt, 1.5 * h)
            kw.predict(dt, 0.3 * h)
            kh.predict(dt, 0.3 * h)
        }

        internal fun update(d: Detection, tMs: Long) {
            val h = kh.x.coerceAtLeast(0.01)
            val r = 0.05 * h
            kx.update(d.box.cx.toDouble(), r)
            ky.update(d.box.cy.toDouble(), r)
            kw.update(d.box.w.toDouble(), r)
            kh.update(d.box.h.toDouble(), r)
            score = d.score
            hits++
            lastSeenMs = tMs
            matched = true
        }
    }

    private val tracks = ArrayList<Track>()
    private var nextId = 1

    val activeTracks: List<Track> get() = tracks

    fun reset() {
        tracks.clear()
    }

    /** Actualiza con las detecciones del cuadro tomado en [tMs]. Devuelve los tracks vigentes. */
    fun update(dets: List<Detection>, tMs: Long): List<Track> {
        for (t in tracks) {
            t.predict(tMs)
            t.matched = false
        }
        val high = dets.filter { it.score >= highThresh }
        val low = dets.filter { it.score >= lowThresh && it.score < highThresh }

        // Etapa 1: detecciones de alta confianza vs. todos los tracks.
        val unmatchedHigh = associate(tracks, high, matchIouHigh, tMs)
        // Etapa 2: detecciones de baja confianza vs. tracks aún no asociados y vistos recientemente.
        val remaining = tracks.filter { !it.matched && tMs - it.lastSeenMs < 400 }
        associate(remaining, low, matchIouLow, tMs)

        // Nuevos tracks desde detecciones altas no asociadas.
        for (d in unmatchedHigh) {
            if (d.score >= newTrackThresh) tracks.add(Track(nextId++, d.box, d.score, tMs))
        }

        // Confirmación y limpieza.
        val it = tracks.iterator()
        while (it.hasNext()) {
            val t = it.next()
            if (t.hits >= minHits) t.confirmed = true
            val lostFor = tMs - t.lastSeenMs
            if (!t.matched && !t.confirmed && lostFor > 0) it.remove()          // tentativo perdido
            else if (lostFor > lostTimeoutMs) it.remove()                        // perdido demasiado tiempo
        }
        return tracks
    }

    /** Asociación greedy por IoU descendente. Devuelve las detecciones no asociadas. */
    private fun associate(pool: List<Track>, dets: List<Detection>, minIou: Float, tMs: Long): List<Detection> {
        if (pool.isEmpty() || dets.isEmpty()) return dets
        data class Pair(val t: Int, val d: Int, val iou: Float)
        val pairs = ArrayList<Pair>()
        val boxes = pool.map { it.box }
        for (ti in pool.indices) for (di in dets.indices) {
            val iou = boxes[ti].iou(dets[di].box)
            if (iou >= minIou) pairs.add(Pair(ti, di, iou))
        }
        pairs.sortByDescending { it.iou }
        val usedT = BooleanArray(pool.size)
        val usedD = BooleanArray(dets.size)
        for (p in pairs) {
            if (usedT[p.t] || usedD[p.d] || pool[p.t].matched) continue
            usedT[p.t] = true
            usedD[p.d] = true
            pool[p.t].update(dets[p.d], tMs)
        }
        return dets.filterIndexed { i, _ -> !usedD[i] }
    }
}

/** Kalman 1D de velocidad constante (estado: posición y velocidad) con aceleración como ruido blanco. */
internal class Kalman1D(initial: Double) {
    var x = initial
    var v = 0.0
    private var p00 = 1e-2
    private var p01 = 0.0
    private var p11 = 1.0

    fun predict(dt: Double, sigmaAcc: Double) {
        x += v * dt
        val q = sigmaAcc * sigmaAcc
        val dt2 = dt * dt
        val n00 = p00 + dt * (2 * p01 + dt * p11) + q * dt2 * dt2 / 4
        val n01 = p01 + dt * p11 + q * dt2 * dt / 2
        val n11 = p11 + q * dt2
        p00 = n00; p01 = n01; p11 = n11
    }

    fun update(z: Double, sigmaMeas: Double) {
        val r = sigmaMeas * sigmaMeas
        val s = p00 + r
        val k0 = p00 / s
        val k1 = p01 / s
        val y = z - x
        x += k0 * y
        v += k1 * y
        val n00 = (1 - k0) * p00
        val n01 = (1 - k0) * p01
        val n11 = p11 - k1 * p01
        p00 = n00; p01 = n01; p11 = n11
    }
}

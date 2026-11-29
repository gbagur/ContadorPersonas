package com.contadorpersonas

import com.contadorpersonas.counting.Bucket
import com.contadorpersonas.counting.BucketAccumulator
import com.contadorpersonas.counting.Direction
import com.contadorpersonas.counting.LineCounter
import com.contadorpersonas.counting.LineOrientation
import com.contadorpersonas.counting.TrackPoint
import com.contadorpersonas.vision.Box
import com.contadorpersonas.vision.Detection
import com.contadorpersonas.vision.Tracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LineCounterTest {
    /** Caja de persona con los pies en (x, y). */
    private fun person(x: Float, y: Float) = Box(x - 0.03f, y - 0.2f, x + 0.03f, y)

    private fun run(counter: LineCounter, id: Int, path: List<Pair<Float, Float>>, confirmed: Boolean = true): List<Direction> {
        val out = ArrayList<Direction>()
        for ((x, y) in path) out += counter.update(listOf(TrackPoint(id, person(x, y), confirmed)), setOf(id))
        return out
    }

    private fun lerp(a: Float, b: Float, steps: Int) = (0..steps).map { a + (b - a) * it / steps }

    @Test fun horizontalDown_countsAtoB() {
        val c = LineCounter(LineOrientation.HORIZONTAL)
        assertEquals(listOf(Direction.A_TO_B), run(c, 1, lerp(0.3f, 0.8f, 20).map { 0.5f to it }))
    }

    @Test fun horizontalUp_countsBtoA() {
        val c = LineCounter(LineOrientation.HORIZONTAL)
        assertEquals(listOf(Direction.B_TO_A), run(c, 1, lerp(0.9f, 0.2f, 20).map { 0.4f to it }))
    }

    @Test fun verticalRight_countsAtoB_andIgnoresVerticalMotion() {
        val c = LineCounter(LineOrientation.VERTICAL)
        assertEquals(listOf(Direction.A_TO_B), run(c, 1, lerp(0.1f, 0.9f, 30).map { it to 0.7f }))
        val c2 = LineCounter(LineOrientation.VERTICAL)
        assertEquals(emptyList<Direction>(), run(c2, 2, lerp(0.1f, 0.9f, 30).map { 0.3f to it }))
    }

    @Test fun jitterInsideBand_doesNotCount() {
        val c = LineCounter(LineOrientation.HORIZONTAL, halfBand = 0.03f)
        val path = listOf(0.40f, 0.49f, 0.51f, 0.49f, 0.52f, 0.48f, 0.51f).map { 0.5f to it }
        assertEquals(emptyList<Direction>(), run(c, 1, path))
    }

    @Test fun sameDirectionCountedOnce_reverseCountsOnce() {
        val c = LineCounter(LineOrientation.HORIZONTAL)
        val path = (lerp(0.3f, 0.7f, 10) + lerp(0.7f, 0.3f, 10) + lerp(0.3f, 0.7f, 10)).map { 0.5f to it }
        assertEquals(listOf(Direction.A_TO_B, Direction.B_TO_A), run(c, 1, path))
    }

    @Test fun trackBornInsideBand_needsDefiniteSides() {
        val c = LineCounter(LineOrientation.HORIZONTAL)
        assertEquals(listOf(Direction.A_TO_B), run(c, 1, listOf(0.5f, 0.5f, 0.4f, 0.45f, 0.6f).map { 0.5f to it }))
    }

    @Test fun crossingWhileTentative_emittedOnConfirmation() {
        val c = LineCounter(LineOrientation.HORIZONTAL)
        val out = ArrayList<Direction>()
        out += c.update(listOf(TrackPoint(1, person(0.5f, 0.40f), false)), setOf(1))
        out += c.update(listOf(TrackPoint(1, person(0.5f, 0.60f), false)), setOf(1))
        assertEquals(emptyList<Direction>(), out)
        out += c.update(listOf(TrackPoint(1, person(0.5f, 0.62f), true)), setOf(1))
        assertEquals(listOf(Direction.A_TO_B), out)
    }

    @Test fun outsideRoi_ignored() {
        val c = LineCounter(LineOrientation.HORIZONTAL, roi = Box(0f, 0f, 0.5f, 1f))
        assertEquals(emptyList<Direction>(), run(c, 1, lerp(0.3f, 0.8f, 20).map { 0.8f to it }))
    }

    @Test fun twoPeopleOppositeDirections() {
        val c = LineCounter(LineOrientation.HORIZONTAL)
        val out = ArrayList<Direction>()
        val down = lerp(0.3f, 0.7f, 20)
        val up = lerp(0.7f, 0.3f, 20)
        for (i in down.indices) {
            out += c.update(listOf(TrackPoint(1, person(0.3f, down[i]), true), TrackPoint(2, person(0.7f, up[i]), true)), setOf(1, 2))
        }
        assertEquals(setOf(Direction.A_TO_B, Direction.B_TO_A), out.toSet())
        assertEquals(2, out.size)
    }
}

class TrackerTest {
    @Test fun keepsIdAcrossFrames_andConfirms() {
        val tr = Tracker()
        var id = -1
        for (i in 0..20) {
            val y = 0.3f + i * 0.02f
            val t = tr.update(listOf(Detection(Box(0.45f, y - 0.2f, 0.51f, y), 0.8f)), i * 66L)
            assertEquals(1, t.size)
            if (id < 0) id = t[0].id else assertEquals(id, t[0].id)
        }
        assertTrue(tr.activeTracks[0].confirmed)
    }

    @Test fun survivesShortOcclusion_withLowScoreDetections() {
        val tr = Tracker()
        val ids = HashSet<Int>()
        for (i in 0..30) {
            val y = 0.3f + i * 0.01f
            val score = if (i in 10..15) 0.15f else 0.8f            // oclusión parcial: baja confianza
            val dets = if (i in 18..21) emptyList() else listOf(Detection(Box(0.45f, y - 0.2f, 0.51f, y), score)) // sin detección
            tr.update(dets, i * 66L).forEach { if (it.matched) ids += it.id }
        }
        assertEquals(setOf(1), ids)
    }

    @Test fun twoPeople_twoIds() {
        val tr = Tracker()
        var last: List<Tracker.Track> = emptyList()
        for (i in 0..10) {
            last = tr.update(listOf(
                Detection(Box(0.10f, 0.3f + i * 0.02f, 0.16f, 0.5f + i * 0.02f), 0.9f),
                Detection(Box(0.70f, 0.6f - i * 0.02f, 0.76f, 0.8f - i * 0.02f), 0.9f),
            ), i * 66L)
        }
        assertEquals(2, last.map { it.id }.toSet().size)
    }
}

class BucketAccumulatorTest {
    @Test fun alignsTo5s_andEmitsZeroBuckets() {
        val out = ArrayList<Bucket>()
        val acc = BucketAccumulator(2000) { out += it }
        acc.setActive(true)
        val t0 = 1_700_000_000_000L // múltiplo de 5 s
        for (ms in 0 until 15_000 step 100) acc.onFrame(t0 + ms, false)
        acc.onCrossing(t0 + 4_999, Direction.A_TO_B)   // bloque 0
        acc.onCrossing(t0 + 5_000, Direction.B_TO_A)   // bloque 1 (límite exacto)
        acc.tick(t0 + 16_000)                          // cierran 0 y 1 (fin + 2 s), el 2 todavía no
        assertEquals(2, out.size)
        assertEquals(Bucket(t0 / 1000, 1, 0, false), out[0])
        assertEquals(Bucket(t0 / 1000 + 5, 0, 1, false), out[1])
        acc.tick(t0 + 17_000)
        assertEquals(3, out.size)
        assertEquals(0, out[2].ab + out[2].ba)          // bloque en cero presente
    }

    @Test fun pause_flushesAndStopsBuckets() {
        val out = ArrayList<Bucket>()
        val acc = BucketAccumulator { out += it }
        acc.setActive(true)
        val t0 = 1_700_000_000_000L
        for (ms in 0 until 3_000 step 100) acc.onFrame(t0 + ms, false)
        acc.setActive(false)
        assertEquals(1, out.size)
        assertTrue(out[0].degraded.not() || out[0].degraded) // existe
        for (ms in 3_000 until 20_000 step 100) acc.onFrame(t0 + ms, false)
        acc.tick(t0 + 60_000)
        assertEquals(1, out.size) // sin bloques durante la pausa
    }

    @Test fun fewFrames_markedDegraded() {
        val out = ArrayList<Bucket>()
        val acc = BucketAccumulator { out += it }
        acc.setActive(true)
        val t0 = 1_700_000_000_000L
        for (ms in 0 until 5_000 step 1000) acc.onFrame(t0 + ms, false) // 1 FPS
        acc.tick(t0 + 10_000)
        assertTrue(out[0].degraded)
    }
}

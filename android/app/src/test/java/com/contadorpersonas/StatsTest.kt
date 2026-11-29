package com.contadorpersonas

import com.contadorpersonas.data.AggRow
import com.contadorpersonas.data.BucketRow
import com.contadorpersonas.data.CountStore
import com.contadorpersonas.data.Granularity
import com.contadorpersonas.data.Stats
import com.contadorpersonas.data.StatsException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** Store en memoria que replica la lógica de CountDb (agg10m = suma de bloques de 5 s). */
class MemStore : CountStore {
    val buckets = sortedMapOf<Long, BucketRow>()
    val aggs = sortedMapOf<Long, AggRow>()
    fun add(ts: Long, ab: Int, ba: Int) {
        buckets[ts] = BucketRow(ts, ab, ba, false)
        val block = Math.floorDiv(ts, 600L) * 600L
        val rows = buckets.subMap(block, block + 600).values
        aggs[block] = AggRow(block, rows.sumOf { it.ab }, rows.sumOf { it.ba }, rows.size, 0)
    }
    fun purgeBefore(ts: Long) { buckets.headMap(ts).clear() }
    override fun buckets(fromSec: Long, toSec: Long) = buckets.subMap(fromSec, toSec).values.toList()
    override fun aggs(fromSec: Long, toSec: Long) = aggs.subMap(fromSec, toSec).values.toList()
    override fun oldestBucketTs() = buckets.keys.firstOrNull()
    override fun oldestAggTs() = aggs.keys.firstOrNull()
}

class StatsTest {
    private val zone = ZoneId.of("America/Argentina/Buenos_Aires")
    private fun ts(y: Int, mo: Int, d: Int, h: Int, mi: Int = 0, s: Int = 0) = LocalDateTime.of(y, mo, d, h, mi, s).atZone(zone).toEpochSecond()

    private fun fill(store: MemStore, from: Long, to: Long, ab: (Long) -> Int, ba: (Long) -> Int) {
        var t = from
        while (t < to) { store.add(t, ab(t), ba(t)); t += 5 }
    }

    @Test fun aggregationConsistent_acrossGranularities() {
        val st = MemStore()
        val from = ts(2026, 11, 23, 0)
        val to = ts(2026, 11, 30, 0)
        fill(st, from, to, { (it / 5 % 3).toInt() }, { (it / 5 % 2).toInt() })
        val now = to + 10
        val stats = Stats(st, { zone }, { now })
        val totalAB = st.buckets.values.sumOf { it.ab }
        val totalBA = st.buckets.values.sumOf { it.ba }
        for (g in listOf(Granularity.M1, Granularity.M5, Granularity.M10, Granularity.M30, Granularity.H1, Granularity.D1, Granularity.W1)) {
            val pts = stats.series(from, to, g, maxPoints = 1_000_000).points
            assertEquals("AB ${g.code}", totalAB, pts.sumOf { it.ab })
            assertEquals("BA ${g.code}", totalBA, pts.sumOf { it.ba })
            assertTrue(pts.filter { it.t >= from && it.end <= to }.all { it.coverage == 1.0 })
        }
        val days = stats.series(from, to, Granularity.D1).points
        assertEquals(7, days.size)
        assertEquals(ts(2026, 11, 23, 0), days[0].t) // alineado a medianoche local
    }

    @Test fun gaps_areNoData_notZero() {
        val st = MemStore()
        val from = ts(2026, 11, 29, 10)
        fill(st, from, from + 1800, { 1 }, { 0 })                 // 10:00–10:30 con datos
        fill(st, from + 3600, from + 5400, { 0 }, { 0 })          // 11:00–11:30 ceros
        val stats = Stats(st, { zone }, { from + 7200 })
        val pts = stats.series(from, from + 7200, Granularity.M10).points
        assertEquals(12, pts.size)
        assertTrue(pts[0].hasData)
        assertFalse(pts[3].hasData)                                // 10:30–10:40 sin datos
        assertTrue(pts[6].hasData); assertEquals(0, pts[6].ab)     // 11:00 cero real
        val hour = stats.series(from, from + 7200, Granularity.H1).points
        assertEquals(0.5, hour[0].coverage, 1e-9)
    }

    @Test fun fineGranularity_onlyWithinRetention() {
        val st = MemStore()
        val from = ts(2026, 11, 1, 0)
        fill(st, from, from + 86400 * 3, { 1 }, { 1 })
        st.purgeBefore(from + 86400 * 2)                           // retención de 1 día: se borró el detalle de los 2 primeros
        val stats = Stats(st, { zone }, { from + 86400 * 3 }, { 1 })
        try {
            stats.series(from, from + 3600, Granularity.S5); fail("debía rechazar")
        } catch (e: StatsException) { assertEquals(422, e.status) }
        // El histórico de 10 min sigue completo.
        val pts = stats.series(from, from + 86400, Granularity.H1).points
        assertEquals(24 * 720, pts.sumOf { it.ab })
        // Auto no elige fino fuera de la retención.
        assertEquals(Granularity.M10, stats.autoGranularity(from, from + 1800))
        assertEquals(Granularity.S5, stats.autoGranularity(from + 86400 * 2 + 3600, from + 86400 * 2 + 5400))
    }

    @Test fun summary_peaks_andRates() {
        val st = MemStore()
        val from = ts(2026, 11, 29, 8)
        fill(st, from, from + 7200, { t -> if (t >= from + 3600 && t < from + 3660) 3 else 0 }, { 1 })
        val stats = Stats(st, { zone }, { from + 7200 })
        val s = stats.summary(from, from + 7200, Granularity.M10)
        assertEquals(36, s.totalAB)
        assertEquals(1440, s.totalBA)
        assertEquals(from + 3600, s.peakAB!!.t)
        assertEquals(12.0, s.ratePerMinBA!!, 1e-9)
        assertEquals(1.0, s.coverage, 1e-9)
    }

    @Test fun hourlyProfile_andHeatmap() {
        val st = MemStore()
        val d0 = ts(2026, 11, 23, 0)
        for (day in 0 until 7) {
            val h9 = d0 + day * 86400L + 9 * 3600
            fill(st, h9, h9 + 3600, { 1 }, { 2 })
        }
        val stats = Stats(st, { zone }, { d0 + 7 * 86400 })
        val prof = stats.hourlyProfile(d0, d0 + 7 * 86400)
        assertEquals(720.0, prof[9].avgAB!!, 1e-9)
        assertEquals(7, prof[9].samples)
        assertNull(prof[3].avgAB)
        val hm = stats.heatmap(d0, d0 + 7 * 86400)
        assertEquals(7, hm.days)
        assertEquals(1440.0, hm.ba[0][9]!!, 1e-9) // lunes 23/11/2026, 9 h
        val days = stats.days(d0, d0 + 7 * 86400)
        assertEquals(7, days.size)
        assertEquals(9, days[0].peakHour)
    }
}

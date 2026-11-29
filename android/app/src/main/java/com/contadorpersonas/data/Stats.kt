package com.contadorpersonas.data

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Granularidades de agregación (RF-60).
 * Las finas (5 s, 1 min, 5 min) salen de los bloques de 5 s (solo dentro de la retención);
 * el resto sale del histórico permanente de 10 min.
 */
enum class Granularity(val code: String, val seconds: Long, val fine: Boolean) {
    S5("5s", 5, true),
    M1("1m", 60, true),
    M5("5m", 300, true),
    M10("10m", 600, false),
    M30("30m", 1800, false),
    H1("1h", 3600, false),
    D1("1d", 86400, false),
    W1("1w", 7 * 86400, false),
    MO1("1M", 30 * 86400, false);

    val calendar: Boolean get() = this == D1 || this == W1 || this == MO1

    companion object {
        fun parse(code: String?): Granularity? = entries.firstOrNull { it.code == code }
    }
}

class StatsException(val status: Int, message: String) : Exception(message)

/** Intervalo agregado. [present]/[expected] = bloques de 5 s con datos / bloques posibles. */
data class Point(val t: Long, val end: Long, val ab: Int, val ba: Int, val present: Int, val expected: Int) {
    val hasData: Boolean get() = present > 0
    val coverage: Double get() = if (expected <= 0) 0.0 else (present.toDouble() / expected).coerceAtMost(1.0)
    val total: Int get() = ab + ba
}

data class SeriesResult(val from: Long, val to: Long, val g: Granularity, val auto: Boolean, val points: List<Point>)

data class Peak(val t: Long, val value: Int)

data class Summary(
    val from: Long, val to: Long, val g: Granularity,
    val totalAB: Int, val totalBA: Int,
    val coverage: Double, val coveredSeconds: Long,
    val ratePerMinAB: Double?, val ratePerMinBA: Double?,
    val avgPerIntervalAB: Double?, val avgPerIntervalBA: Double?,
    val intervalsWithData: Int, val intervals: Int,
    val peakAB: Peak?, val peakBA: Peak?, val peakTotal: Peak?,
    val peakHour: Peak?,
)

data class HourProfile(val hour: Int, val avgAB: Double?, val avgBA: Double?, val samples: Int)
data class Heatmap(val ab: Array<Array<Double?>>, val ba: Array<Array<Double?>>, val days: Int)
data class WeekdayAvg(val dow: Int, val avgAB: Double?, val avgBA: Double?, val days: Int)
data class DayRow(val date: LocalDate, val start: Long, val ab: Int, val ba: Int, val peakHour: Int?, val peakHourTotal: Int, val coverage: Double)

data class Rate(val perMinAB: Double?, val perMinBA: Double?)
data class Live(
    val todayStart: Long, val todayAB: Int, val todayBA: Int,
    val rateNow: Rate, val ratePrev: Rate,
    val recent: List<BucketRow>,
)

class Stats(
    private val store: CountStore,
    private val zoneProvider: () -> ZoneId = { ZoneId.systemDefault() },
    private val nowProvider: () -> Long = { System.currentTimeMillis() / 1000 },
    private val retentionDaysProvider: () -> Int = { 7 },
) {
    companion object {
        const val MAX_POINTS = 20_000
        const val BUCKET = 5L
    }

    val zone: ZoneId get() = zoneProvider()

    /**
     * Instante desde el cual el detalle de 5 s es confiable: el corte de retención (antes de eso los
     * bloques fueron purgados). Si todavía quedan bloques más viejos que el corte, desde el más viejo.
     * Entre el corte y el primer bloque grabado no hubo conteo: se informa como "sin datos".
     */
    fun fineAvailableFrom(): Long {
        val cutoff = floorStart(nowProvider() - retentionDaysProvider() * 86400L, Granularity.M10)
        val oldest = store.oldestBucketTs() ?: return cutoff
        return minOf(floorStart(oldest, Granularity.M10), cutoff)
    }

    // ---------- Alineación de intervalos al reloj local ----------

    fun floorStart(ts: Long, g: Granularity): Long {
        val z = zone
        if (!g.calendar) {
            val off = z.rules.getOffset(Instant.ofEpochSecond(ts)).totalSeconds
            return Math.floorDiv(ts + off, g.seconds) * g.seconds - off
        }
        val date = Instant.ofEpochSecond(ts).atZone(z).toLocalDate()
        val d = when (g) {
            Granularity.D1 -> date
            Granularity.W1 -> date.minusDays((date.dayOfWeek.value - 1).toLong())
            else -> date.withDayOfMonth(1)
        }
        return d.atStartOfDay(z).toEpochSecond()
    }

    fun nextStart(start: Long, g: Granularity): Long {
        if (!g.calendar) return start + g.seconds
        val zdt = Instant.ofEpochSecond(start).atZone(zone)
        val n: ZonedDateTime = when (g) {
            Granularity.D1 -> zdt.plusDays(1)
            Granularity.W1 -> zdt.plusWeeks(1)
            else -> zdt.plusMonths(1)
        }
        return n.toLocalDate().atStartOfDay(zone).toEpochSecond()
    }

    // ---------- Granularidad automática (RF-61 / RF-61b) ----------

    fun autoGranularity(from: Long, to: Long): Granularity {
        val span = to - from
        val g = when {
            span <= 3600 -> Granularity.S5
            span <= 6 * 3600 -> Granularity.M1
            span <= 86400 + 3600 -> Granularity.M10
            span <= 3 * 86400 -> Granularity.M30
            span <= 8 * 86400 -> Granularity.H1
            span <= 92 * 86400 -> Granularity.D1
            span <= 2 * 366 * 86400 -> Granularity.W1
            else -> Granularity.MO1
        }
        return if (g.fine && !fineAvailable(from)) Granularity.M10 else g
    }

    fun fineAvailable(from: Long): Boolean = from >= fineAvailableFrom()

    // ---------- Series ----------

    fun series(from: Long, to: Long, requested: Granularity?, maxPoints: Int = MAX_POINTS): SeriesResult {
        if (to <= from) throw StatsException(400, "El rango es vacío (to <= from)")
        val g = requested ?: autoGranularity(from, to)
        if (g.fine && !fineAvailable(from)) {
            throw StatsException(422, "El detalle fino (${g.code}) solo está disponible para los últimos ${retentionDaysProvider()} días")
        }
        return SeriesResult(from, to, g, requested == null, aggregate(from, to, g, maxPoints))
    }

    private fun intervals(from: Long, to: Long, g: Granularity, maxPoints: Int): Pair<LongArray, LongArray> {
        val now = nowProvider()
        val limit = minOf(to, now + 1)
        val starts = ArrayList<Long>()
        val ends = ArrayList<Long>()
        var s = floorStart(from, g)
        while (s < limit) {
            val e = nextStart(s, g)
            starts.add(s); ends.add(e)
            if (starts.size > maxPoints) throw StatsException(400, "Demasiados puntos (> $maxPoints): elija una granularidad mayor")
            s = e
        }
        return starts.toLongArray() to ends.toLongArray()
    }

    fun aggregate(from: Long, to: Long, g: Granularity, maxPoints: Int = MAX_POINTS): List<Point> {
        val (starts, ends) = intervals(from, to, g, maxPoints)
        if (starts.isEmpty()) return emptyList()
        val n = starts.size
        val ab = IntArray(n); val ba = IntArray(n); val present = IntArray(n)
        val qFrom = starts.first(); val qTo = ends.last()
        fun idx(ts: Long): Int {
            var lo = 0; var hi = n - 1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                when {
                    ts < starts[mid] -> hi = mid - 1
                    ts >= ends[mid] -> lo = mid + 1
                    else -> return mid
                }
            }
            return -1
        }
        if (g.fine) {
            for (r in store.buckets(qFrom, qTo)) {
                val i = idx(r.ts); if (i < 0) continue
                ab[i] += r.ab; ba[i] += r.ba; present[i]++
            }
        } else {
            for (r in store.aggs(qFrom, qTo)) {
                val i = idx(r.ts); if (i < 0) continue
                ab[i] += r.ab; ba[i] += r.ba; present[i] += r.buckets
            }
        }
        val now = nowProvider()
        val nowEdge = Math.floorDiv(now, BUCKET) * BUCKET  // los bloques cierran al terminar
        return List(n) { i ->
            val effEnd = minOf(ends[i], maxOf(nowEdge, starts[i]))
            val expected = ((effEnd - starts[i]) / BUCKET).toInt().coerceAtLeast(if (present[i] > 0) present[i] else 0)
            Point(starts[i], ends[i], ab[i], ba[i], present[i], expected)
        }
    }

    // ---------- Resumen (RF-77) ----------

    fun summary(from: Long, to: Long, requested: Granularity?): Summary {
        val s = series(from, to, requested)
        val pts = s.points
        val withData = pts.filter { it.hasData }
        val totalAB = pts.sumOf { it.ab }
        val totalBA = pts.sumOf { it.ba }
        val present = pts.sumOf { it.present.toLong() }
        val expected = pts.sumOf { it.expected.toLong() }
        val coveredSec = present * BUCKET
        val minutes = coveredSec / 60.0
        val peakAB = withData.maxByOrNull { it.ab }?.takeIf { it.ab > 0 }?.let { Peak(it.t, it.ab) }
        val peakBA = withData.maxByOrNull { it.ba }?.takeIf { it.ba > 0 }?.let { Peak(it.t, it.ba) }
        val peakTot = withData.maxByOrNull { it.total }?.takeIf { it.total > 0 }?.let { Peak(it.t, it.total) }
        val hourly = if (s.g.seconds == 3600L) pts else aggregate(from, to, Granularity.H1)
        val peakHour = hourly.filter { it.hasData }.maxByOrNull { it.total }?.takeIf { it.total > 0 }?.let { Peak(it.t, it.total) }
        return Summary(
            from, to, s.g, totalAB, totalBA,
            if (expected == 0L) 0.0 else present.toDouble() / expected, coveredSec,
            if (minutes > 0) totalAB / minutes else null,
            if (minutes > 0) totalBA / minutes else null,
            if (withData.isNotEmpty()) totalAB.toDouble() / withData.size else null,
            if (withData.isNotEmpty()) totalBA.toDouble() / withData.size else null,
            withData.size, pts.size, peakAB, peakBA, peakTot, peakHour,
        )
    }

    // ---------- Patrones (RF-79..RF-83) ----------

    private data class HourCell(val date: LocalDate, val hour: Int, var ab: Int = 0, var ba: Int = 0, var present: Int = 0)

    private fun hourCells(from: Long, to: Long): Collection<HourCell> {
        val z = zone
        val cells = LinkedHashMap<Long, HourCell>()
        for (r in store.aggs(floorStart(from, Granularity.H1), to)) {
            val zdt = Instant.ofEpochSecond(r.ts).atZone(z)
            val key = floorStart(r.ts, Granularity.H1)
            val c = cells.getOrPut(key) { HourCell(zdt.toLocalDate(), zdt.hour) }
            c.ab += r.ab; c.ba += r.ba; c.present += r.buckets
        }
        return cells.values.filter { it.present > 0 }
    }

    fun hourlyProfile(from: Long, to: Long): List<HourProfile> {
        val byHour = hourCells(from, to).groupBy { it.hour }
        return (0..23).map { h ->
            val l = byHour[h].orEmpty()
            HourProfile(h, l.takeIf { it.isNotEmpty() }?.map { it.ab }?.average(), l.takeIf { it.isNotEmpty() }?.map { it.ba }?.average(), l.size)
        }
    }

    fun heatmap(from: Long, to: Long): Heatmap {
        val cells = hourCells(from, to)
        val ab = Array(7) { arrayOfNulls<Double>(24) }
        val ba = Array(7) { arrayOfNulls<Double>(24) }
        cells.groupBy { (it.date.dayOfWeek.value - 1) to it.hour }.forEach { (k, l) ->
            ab[k.first][k.second] = l.map { it.ab }.average()
            ba[k.first][k.second] = l.map { it.ba }.average()
        }
        return Heatmap(ab, ba, cells.map { it.date }.distinct().size)
    }

    fun days(from: Long, to: Long): List<DayRow> {
        val z = zone
        val cells = hourCells(from, to).groupBy { it.date }
        val now = nowProvider()
        return cells.toSortedMap().map { (date, l) ->
            val start = date.atStartOfDay(z).toEpochSecond()
            val end = date.plusDays(1).atStartOfDay(z).toEpochSecond()
            val expected = ((minOf(end, now) - start) / BUCKET).coerceAtLeast(1)
            val peak = l.maxByOrNull { it.ab + it.ba }
            DayRow(date, start, l.sumOf { it.ab }, l.sumOf { it.ba }, peak?.hour, peak?.let { it.ab + it.ba } ?: 0,
                (l.sumOf { it.present }.toDouble() / expected).coerceAtMost(1.0))
        }
    }

    fun weekdays(from: Long, to: Long): List<WeekdayAvg> {
        val byDow = days(from, to).groupBy { it.date.dayOfWeek }
        return DayOfWeek.entries.map { d ->
            val l = byDow[d].orEmpty()
            WeekdayAvg(d.value, l.takeIf { it.isNotEmpty() }?.map { it.ab }?.average(), l.takeIf { it.isNotEmpty() }?.map { it.ba }?.average(), l.size)
        }
    }

    // ---------- En vivo (RF-66..RF-69) ----------

    fun live(recentSeconds: Long = 900): Live {
        val now = nowProvider()
        val todayStart = floorStart(now, Granularity.D1)
        val aggs = store.aggs(todayStart, now + 1)
        val recent = store.buckets(now - recentSeconds, now + 1)
        fun rate(rows: List<BucketRow>): Rate {
            if (rows.isEmpty()) return Rate(null, null)
            val min = rows.size * BUCKET / 60.0
            return Rate(rows.sumOf { it.ab } / min, rows.sumOf { it.ba } / min)
        }
        val last5 = recent.filter { it.ts >= now - 300 }
        val prev5 = recent.filter { it.ts >= now - 600 && it.ts < now - 300 }
        return Live(todayStart, aggs.sumOf { it.ab }, aggs.sumOf { it.ba }, rate(last5), rate(prev5), recent)
    }
}

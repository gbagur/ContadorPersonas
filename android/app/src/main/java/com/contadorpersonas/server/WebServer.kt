package com.contadorpersonas.server

import android.content.Context
import android.util.Log
import com.contadorpersonas.AppSettings
import com.contadorpersonas.BuildConfig
import com.contadorpersonas.data.CountDb
import com.contadorpersonas.data.Granularity
import com.contadorpersonas.data.Point
import com.contadorpersonas.data.Stats
import com.contadorpersonas.data.StatsException
import com.contadorpersonas.service.CounterState
import com.contadorpersonas.service.Status
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.compression.Compression
import io.ktor.server.plugins.compression.excludeContentType
import io.ktor.server.plugins.compression.gzip
import io.ktor.server.plugins.compression.minimumSize
import io.ktor.server.request.httpMethod
import io.ktor.server.response.header
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.response.respondTextWriter
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Servidor HTTP embebido (Ktor CIO). Sirve el panel web (assets/web) y la API de solo lectura.
 * Solo acepta conexiones desde direcciones de red local y solo métodos GET/HEAD.
 */
class WebServer(
    private val context: Context,
    private val settings: AppSettings,
    private val db: CountDb,
    private val stats: Stats,
) {
    private var server: EmbeddedServer<*, *>? = null
    private val isoFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX")
    private val assetCache = HashMap<String, ByteArray>()

    val running: Boolean get() = server != null

    fun start(port: Int) {
        if (server != null) return
        server = embeddedServer(CIO, port = port, host = "0.0.0.0") {
            install(Compression) {
                gzip {
                    minimumSize(1024)
                    excludeContentType(ContentType.Text.EventStream)
                }
            }

            // Guardia: solo red local y solo lectura (RF-52, RF-55).
            intercept(ApplicationCallPipeline.Plugins) {
                val ip = call.request.local.remoteAddress
                if (!NetUtil.isPrivate(ip)) {
                    call.respondText("Acceso permitido solo desde la red local", status = HttpStatusCode.Forbidden)
                    finish()
                    return@intercept
                }
                val m = call.request.httpMethod
                if (m != HttpMethod.Get && m != HttpMethod.Head) {
                    call.response.header(HttpHeaders.Allow, "GET, HEAD")
                    call.respondText("Solo lectura", status = HttpStatusCode.MethodNotAllowed)
                    finish()
                }
            }

            routing {
                get("/api/status") { json(call) { statusJson() } }
                get("/api/config") { json(call) { configJson() } }
                get("/api/live") { json(call) { liveJson() } }
                get("/api/series") { json(call) { seriesJson(call) } }
                get("/api/summary") { json(call) { summaryJson(call) } }
                get("/api/profile/hourly") { json(call) { hourlyJson(call) } }
                get("/api/heatmap") { json(call) { heatmapJson(call) } }
                get("/api/weekdays") { json(call) { weekdaysJson(call) } }
                get("/api/days") { json(call) { daysJson(call) } }
                get("/api/events") { json(call) { eventsJson(call) } }
                get("/api/export.csv") { exportCsv(call) }
                get("/api/stream") { stream(call) }
                get("/") { asset(call, "index.html") }
                get("/{path...}") {
                    val p = call.parameters.getAll("path")?.joinToString("/") ?: ""
                    asset(call, p)
                }
            }
        }.also {
            try {
                it.start(wait = false)
                Log.i("WebServer", "Escuchando en :$port")
            } catch (e: Exception) {
                Log.e("WebServer", "No se pudo iniciar el servidor: ${e.message}")
                throw e
            }
        }
    }

    fun stop() {
        try { server?.stop(300, 1000) } catch (_: Exception) {}
        server = null
    }

    // ------------------------------------------------------------------ helpers

    private val zone: ZoneId get() = stats.zone

    private fun iso(sec: Long): String = Instant.ofEpochSecond(sec).atZone(zone).format(isoFmt)

    private suspend fun json(call: ApplicationCall, block: suspend () -> Any) {
        try {
            val body = withContext(Dispatchers.IO) { block() }
            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.respondText(body.toString(), ContentType.Application.Json.withParameter("charset", "utf-8"))
        } catch (e: StatsException) {
            call.respondText(JSONObject().put("error", e.message).put("oldestFine", iso(stats.fineAvailableFrom())).toString(),
                ContentType.Application.Json, HttpStatusCode.fromValue(e.status))
        } catch (e: IllegalArgumentException) {
            call.respondText(JSONObject().put("error", e.message).toString(), ContentType.Application.Json, HttpStatusCode.BadRequest)
        } catch (e: Exception) {
            Log.e("WebServer", "Error en ${call.request.local.uri}", e)
            call.respondText(JSONObject().put("error", e.toString()).toString(), ContentType.Application.Json, HttpStatusCode.InternalServerError)
        }
    }

    /** Acepta epoch en ms, ISO con offset, ISO local (zona del equipo) o fecha (inicio del día). */
    private fun parseTime(v: String?, default: Long): Long {
        if (v.isNullOrBlank()) return default
        val s = v.trim()
        s.toLongOrNull()?.let { return if (it > 100_000_000_000L) it / 1000 else it }
        runCatching { return OffsetDateTime.parse(s).toEpochSecond() }
        runCatching { return Instant.parse(s).epochSecond }
        runCatching { return LocalDateTime.parse(s).atZone(zone).toEpochSecond() }
        runCatching { return LocalDate.parse(s).atStartOfDay(zone).toEpochSecond() }
        throw IllegalArgumentException("Fecha inválida: $v")
    }

    private fun range(call: ApplicationCall, defaultSpan: Long = 3600): Pair<Long, Long> {
        val now = System.currentTimeMillis() / 1000
        val to = parseTime(call.request.queryParameters["to"], now)
        val from = parseTime(call.request.queryParameters["from"], to - defaultSpan)
        require(to > from) { "'to' debe ser posterior a 'from'" }
        return from to to
    }

    private fun granularity(call: ApplicationCall): Granularity? {
        val g = call.request.queryParameters["g"] ?: return null
        if (g == "auto" || g.isBlank()) return null
        return Granularity.parse(g) ?: throw IllegalArgumentException("Granularidad inválida: $g")
    }

    private fun nOrNull(v: Double?): Any = v?.let { Math.round(it * 100) / 100.0 } ?: JSONObject.NULL

    private fun pointJson(p: Point): JSONObject = JSONObject()
        .put("t", iso(p.t))
        .put("ab", if (p.hasData) p.ab else JSONObject.NULL)
        .put("ba", if (p.hasData) p.ba else JSONObject.NULL)
        .put("cov", Math.round(p.coverage * 1000) / 1000.0)

    // ------------------------------------------------------------------ endpoints

    private fun statusJson(): JSONObject {
        val s: Status = CounterState.status.value
        val cfg = settings.current
        return JSONObject()
            .put("running", s.running)
            .put("paused", s.paused)
            .put("counting", s.running && !s.paused)
            .put("startedAt", if (s.startedAt > 0) iso(s.startedAt / 1000) else JSONObject.NULL)
            .put("uptimeSec", if (s.startedAt > 0) (System.currentTimeMillis() - s.startedAt) / 1000 else 0)
            .put("fps", Math.round(s.fps * 10) / 10.0)
            .put("inferenceMs", s.inferenceMs)
            .put("preMs", s.preMs)
            .put("frameMs", s.frameMs)
            .put("backend", s.backend)
            .put("inputSize", s.inputSize)
            .put("night", s.night)
            .put("brightness", Math.round(s.brightness * 100) / 100.0)
            .put("thermalStatus", s.thermalStatus)
            .put("throttled", s.throttled)
            .put("battery", s.batteryPct)
            .put("batteryTempC", s.batteryTempC)
            .put("charging", s.charging)
            .put("quality", if (s.degraded) "DEGRADADO" else "OK")
            .put("activeTracks", s.activeTracks)
            .put("todayAB", s.todayAB)
            .put("todayBA", s.todayBA)
            .put("lastBucket", if (s.lastBucketTs > 0) iso(s.lastBucketTs) else JSONObject.NULL)
            .put("lastFrameAgoMs", if (s.lastFrameMs > 0) System.currentTimeMillis() - s.lastFrameMs else JSONObject.NULL)
            .put("clients", CounterState.sseClients.get())
            .put("orientation", cfg.orientation.name)
            .put("serverTime", iso(System.currentTimeMillis() / 1000))
            .put("version", BuildConfig.VERSION_NAME)
    }

    private fun configJson(): JSONObject {
        val cfg = settings.current
        return JSONObject()
            .put("names", JSONObject().put("ab", cfg.nameAB).put("ba", cfg.nameBA))
            .put("labels", JSONObject().put("ab", cfg.labelAB()).put("ba", cfg.labelBA()))
            .put("orientation", cfg.orientation.name)
            .put("colors", JSONObject().put("ab", "#2563eb").put("ba", "#ea7317").put("total", "#6b7280"))
            .put("timezone", zone.id)
            .put("utcOffset", zone.rules.getOffset(Instant.now()).id)
            .put("retentionDays", cfg.retentionDays)
            .put("oldestFine", iso(stats.fineAvailableFrom()))
            .put("oldestHistory", db.oldestAggTs()?.let { iso(it) } ?: JSONObject.NULL)
            .put("granularities", JSONArray(Granularity.entries.map { JSONObject().put("code", it.code).put("fine", it.fine) }))
    }

    private fun liveJson(): JSONObject {
        val live = stats.live()
        val s = CounterState.status.value
        // Los totales del día en memoria incluyen el bloque en curso; si el contador no corre, se usa la base.
        val ab = if (s.running) s.todayAB else live.todayAB
        val ba = if (s.running) s.todayBA else live.todayBA
        fun rateJson(r: com.contadorpersonas.data.Rate) = JSONObject().put("ab", nOrNull(r.perMinAB)).put("ba", nOrNull(r.perMinBA))
        val recent = JSONArray()
        for (b in live.recent) recent.put(JSONObject().put("t", iso(b.ts)).put("ab", b.ab).put("ba", b.ba).put("q", if (b.degraded) 1 else 0))
        return JSONObject()
            .put("todayStart", iso(live.todayStart))
            .put("today", JSONObject().put("ab", ab).put("ba", ba).put("total", ab + ba))
            .put("rate5m", rateJson(live.rateNow))
            .put("ratePrev5m", rateJson(live.ratePrev))
            .put("recent", recent)
            .put("status", statusJson())
    }

    private fun seriesJson(call: ApplicationCall): JSONObject {
        val (from, to) = range(call)
        val r = stats.series(from, to, granularity(call))
        val cfg = settings.current
        val pts = JSONArray()
        for (p in r.points) pts.put(pointJson(p))
        return JSONObject()
            .put("from", iso(from)).put("to", iso(to))
            .put("g", r.g.code).put("auto", r.auto)
            .put("names", JSONObject().put("ab", cfg.nameAB).put("ba", cfg.nameBA))
            .put("points", pts)
    }

    private fun summaryJson(call: ApplicationCall): JSONObject {
        val (from, to) = range(call)
        val s = stats.summary(from, to, granularity(call))
        fun peak(p: com.contadorpersonas.data.Peak?) = p?.let { JSONObject().put("t", iso(it.t)).put("value", it.value) } ?: JSONObject.NULL
        return JSONObject()
            .put("from", iso(from)).put("to", iso(to)).put("g", s.g.code)
            .put("total", JSONObject().put("ab", s.totalAB).put("ba", s.totalBA).put("all", s.totalAB + s.totalBA))
            .put("share", JSONObject()
                .put("ab", if (s.totalAB + s.totalBA > 0) s.totalAB.toDouble() / (s.totalAB + s.totalBA) else JSONObject.NULL)
                .put("ba", if (s.totalAB + s.totalBA > 0) s.totalBA.toDouble() / (s.totalAB + s.totalBA) else JSONObject.NULL))
            .put("coverage", Math.round(s.coverage * 1000) / 1000.0)
            .put("coveredSeconds", s.coveredSeconds)
            .put("ratePerMin", JSONObject().put("ab", nOrNull(s.ratePerMinAB)).put("ba", nOrNull(s.ratePerMinBA)))
            .put("ratePerHour", JSONObject().put("ab", nOrNull(s.ratePerMinAB?.times(60))).put("ba", nOrNull(s.ratePerMinBA?.times(60))))
            .put("avgPerInterval", JSONObject().put("ab", nOrNull(s.avgPerIntervalAB)).put("ba", nOrNull(s.avgPerIntervalBA)))
            .put("intervals", s.intervals).put("intervalsWithData", s.intervalsWithData)
            .put("peak", JSONObject().put("ab", peak(s.peakAB)).put("ba", peak(s.peakBA)).put("total", peak(s.peakTotal)))
            .put("peakHour", peak(s.peakHour))
    }

    private fun hourlyJson(call: ApplicationCall): JSONObject {
        val (from, to) = range(call, 7 * 86400)
        val arr = JSONArray()
        for (h in stats.hourlyProfile(from, to)) arr.put(JSONObject().put("hour", h.hour).put("ab", nOrNull(h.avgAB)).put("ba", nOrNull(h.avgBA)).put("samples", h.samples))
        return JSONObject().put("from", iso(from)).put("to", iso(to)).put("hours", arr)
    }

    private fun heatmapJson(call: ApplicationCall): JSONObject {
        val (from, to) = range(call, 28 * 86400)
        val hm = stats.heatmap(from, to)
        fun m(a: Array<Array<Double?>>) = JSONArray(a.map { row -> JSONArray(row.map { nOrNull(it) }) })
        return JSONObject().put("from", iso(from)).put("to", iso(to)).put("days", hm.days)
            .put("ab", m(hm.ab)).put("ba", m(hm.ba))
            .put("rows", "lunes..domingo").put("cols", "0..23 h")
    }

    private fun weekdaysJson(call: ApplicationCall): JSONObject {
        val (from, to) = range(call, 28 * 86400)
        val arr = JSONArray()
        for (w in stats.weekdays(from, to)) arr.put(JSONObject().put("dow", w.dow).put("ab", nOrNull(w.avgAB)).put("ba", nOrNull(w.avgBA)).put("days", w.days))
        return JSONObject().put("from", iso(from)).put("to", iso(to)).put("weekdays", arr)
    }

    private fun daysJson(call: ApplicationCall): JSONObject {
        val (from, to) = range(call, 31 * 86400)
        val arr = JSONArray()
        for (d in stats.days(from, to)) arr.put(
            JSONObject().put("date", d.date.toString()).put("ab", d.ab).put("ba", d.ba).put("total", d.ab + d.ba)
                .put("peakHour", d.peakHour ?: JSONObject.NULL).put("peakHourTotal", d.peakHourTotal)
                .put("coverage", Math.round(d.coverage * 1000) / 1000.0)
        )
        return JSONObject().put("from", iso(from)).put("to", iso(to)).put("days", arr)
    }

    private fun eventsJson(call: ApplicationCall): JSONObject {
        val (from, to) = range(call, 7 * 86400)
        val arr = JSONArray()
        for (e in db.events(from, to)) arr.put(JSONObject().put("t", iso(e.ts)).put("type", e.type).put("detail", e.detail ?: JSONObject.NULL))
        return JSONObject().put("events", arr)
    }

    private suspend fun exportCsv(call: ApplicationCall) {
        try {
            val (from, to) = range(call, 86400)
            val g = granularity(call)
            val (text, gUsed) = withContext(Dispatchers.IO) {
                val r = stats.series(from, to, g, maxPoints = 2_000_000)
                val sb = StringBuilder("﻿")
                sb.append("interval_start,granularity,a_to_b,b_to_a,total,coverage\n")
                for (p in r.points) {
                    if (!p.hasData) {
                        sb.append(iso(p.t)).append(',').append(r.g.code).append(",,,,0\n")
                    } else {
                        sb.append(iso(p.t)).append(',').append(r.g.code).append(',').append(p.ab).append(',').append(p.ba)
                            .append(',').append(p.total).append(',').append(String.format(java.util.Locale.US, "%.3f", p.coverage)).append('\n')
                    }
                }
                sb.toString() to r.g.code
            }
            val name = "contador_${LocalDate.ofInstant(Instant.ofEpochSecond(from), zone)}_${gUsed}.csv"
            call.response.header(HttpHeaders.ContentDisposition, "attachment; filename=\"$name\"")
            call.respondText(text, ContentType.Text.CSV.withParameter("charset", "utf-8"))
        } catch (e: StatsException) {
            call.respondText(e.message ?: "", status = HttpStatusCode.fromValue(e.status))
        } catch (e: IllegalArgumentException) {
            call.respondText(e.message ?: "", status = HttpStatusCode.BadRequest)
        }
    }

    private suspend fun stream(call: ApplicationCall) {
        call.response.header(HttpHeaders.CacheControl, "no-cache")
        call.response.header("X-Accel-Buffering", "no")
        CounterState.sseClients.incrementAndGet()
        try {
            call.respondTextWriter(contentType = ContentType.Text.EventStream) {
                write("retry: 3000\n")
                write("event: hello\ndata: ${statusJson()}\n\n")
                flush()
                CounterState.sse.collect { ev ->
                    write(ev)
                    flush()
                }
            }
        } finally {
            CounterState.sseClients.decrementAndGet()
        }
    }

    private suspend fun asset(call: ApplicationCall, path: String) {
        if (path.contains("..") || path.startsWith("api/")) {
            call.respondText("No encontrado", status = HttpStatusCode.NotFound); return
        }
        val p = path.ifEmpty { "index.html" }
        val bytes = withContext(Dispatchers.IO) {
            synchronized(assetCache) {
                assetCache[p] ?: runCatching { context.assets.open("web/$p").use { it.readBytes() } }.getOrNull()?.also {
                    if (!BuildConfig.DEBUG || p.endsWith(".min.js")) assetCache[p] = it
                }
            }
        }
        if (bytes == null) {
            call.respondText("No encontrado", status = HttpStatusCode.NotFound); return
        }
        val type = when (p.substringAfterLast('.', "").lowercase()) {
            "html" -> ContentType.Text.Html.withParameter("charset", "utf-8")
            "js" -> ContentType.Application.JavaScript.withParameter("charset", "utf-8")
            "css" -> ContentType.Text.CSS.withParameter("charset", "utf-8")
            "svg" -> ContentType.Image.SVG
            "png" -> ContentType.Image.PNG
            "ico" -> ContentType("image", "x-icon")
            "json" -> ContentType.Application.Json
            else -> ContentType.Application.OctetStream
        }
        call.response.header(HttpHeaders.CacheControl, if (p.endsWith(".min.js")) "max-age=604800" else "no-cache")
        call.respondBytes(bytes, type)
    }
}

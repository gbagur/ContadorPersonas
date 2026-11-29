package com.contadorpersonas.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Matrix
import android.hardware.camera2.CaptureRequest
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.util.Log
import android.util.Range
import android.util.Size
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.contadorpersonas.App
import com.contadorpersonas.Config
import com.contadorpersonas.ModelSize
import com.contadorpersonas.NightMode
import com.contadorpersonas.R
import com.contadorpersonas.counting.Bucket
import com.contadorpersonas.counting.BucketAccumulator
import com.contadorpersonas.counting.Direction
import com.contadorpersonas.counting.LineCounter
import com.contadorpersonas.counting.TrackPoint
import com.contadorpersonas.data.Granularity
import com.contadorpersonas.server.MdnsAdvertiser
import com.contadorpersonas.server.NetUtil
import com.contadorpersonas.server.WebServer
import com.contadorpersonas.ui.MainActivity
import com.contadorpersonas.vision.Tracker
import com.contadorpersonas.vision.YoloDetector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Servicio en primer plano que:
 *  1. Captura la cámara (CameraX ImageAnalysis) y corre detector → tracker → contador de línea.
 *  2. Acumula cruces en bloques de 5 s y los guarda en SQLite (más el histórico de 10 min).
 *  3. Sirve el panel web y la API en la red local, y se anuncia por mDNS.
 */
class CounterService : LifecycleService() {

    companion object {
        private const val TAG = "CounterService"
        private const val NOTIF_ID = 1
        const val ACTION_START = "com.contadorpersonas.START"
        const val ACTION_PAUSE = "com.contadorpersonas.PAUSE"
        const val ACTION_RESUME = "com.contadorpersonas.RESUME"
        const val ACTION_STOP = "com.contadorpersonas.STOP"

        fun send(context: Context, action: String) {
            val i = Intent(context, CounterService::class.java).setAction(action)
            if (action == ACTION_START) ContextCompat.startForegroundService(context, i) else context.startService(i)
        }
    }

    private val app get() = App.instance
    private val cfg: Config get() = app.settings.current

    private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor()

    private var detector: YoloDetector? = null
    private var detectorAsset: String? = null
    private var detectorGpu: Boolean? = null
    private var detectorThreads = -1
    private var gpuFailed = false
    private val tracker = Tracker()
    private val counter = LineCounter()
    private lateinit var accumulator: BucketAccumulator

    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var analysis: ImageAnalysis? = null
    private var appliedRotation = -1

    private var web: WebServer? = null
    private var mdns: MdnsAdvertiser? = null
    private var currentIp: String? = null

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    // Estado de procesamiento (solo se toca desde el hilo de análisis salvo indicación).
    private var lastProcessedMs = 0L
    private var lastPreviewMs = 0L
    private val frameTimes = ArrayDeque<Long>()
    private var reusable: Bitmap? = null
    private var brightnessEma = 0.5f
    @Volatile private var night = false
    @Volatile private var thermalStatus = 0
    @Volatile private var throttled = false
    @Volatile private var severe = false
    private var throttleSince = 0L

    // Totales del día: base leída de la base de datos + cruces de esta sesión.
    @Volatile private var dayStart = 0L
    @Volatile private var baseAB = 0
    @Volatile private var baseBA = 0
    @Volatile private var sessionAB = 0
    @Volatile private var sessionBA = 0
    @Volatile private var lastBucketTs = 0L
    @Volatile private var lastFrameMs = 0L

    private var startedAt = 0L
    private var paused = false
    private var lastPurgeMs = 0L

    // ------------------------------------------------------------------ ciclo de vida

    override fun onCreate() {
        super.onCreate()
        try {
            ServiceCompat.startForeground(
                this, NOTIF_ID, buildNotification(),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA else 0
            )
        } catch (e: Exception) {
            // Android no permite iniciar la cámara en segundo plano (p. ej. reinicio del sistema).
            Log.e(TAG, "No se pudo pasar a primer plano: ${e.message}")
            ResumeNotifier.notifyNeedsResume(this)
            stopSelf()
            return
        }
        startedAt = System.currentTimeMillis()
        accumulator = BucketAccumulator { b -> ioExecutor.execute { persistBucket(b) } }

        acquireLocks()
        ioExecutor.execute { initFromDb() }
        startWeb()
        startCamera()
        startTicker()
        app.settings.update { it.copy(wasRunning = true) }
        app.db.logEvent("INICIO", "v=${com.contadorpersonas.BuildConfig.VERSION_NAME}")
        accumulator.setActive(true)
        publishStatus()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_PAUSE -> if (!paused) {
                paused = true
                accumulator.setActive(false)
                app.db.logEvent("PAUSA")
            }
            ACTION_RESUME -> if (paused) {
                paused = false
                tracker.reset(); counter.reset()
                accumulator.setActive(true)
                app.db.logEvent("REANUDA")
            }
            ACTION_STOP -> {
                app.settings.update { it.copy(wasRunning = false) }
                stopSelf()
            }
        }
        publishStatus()
        updateNotification()
        return START_STICKY
    }

    override fun onDestroy() {
        if (::accumulator.isInitialized) accumulator.setActive(false) // vuelca bloques abiertos
        app.db.logEvent("DETENIDO")
        try { cameraProvider?.unbindAll() } catch (_: Exception) {}
        analysisExecutor.shutdown()
        try { analysisExecutor.awaitTermination(2, TimeUnit.SECONDS) } catch (_: Exception) {}
        ioExecutor.shutdown()
        try { ioExecutor.awaitTermination(3, TimeUnit.SECONDS) } catch (_: Exception) {}
        web?.stop()
        Thread { mdns?.stop() }.start()
        try { detector?.close() } catch (_: Exception) {}
        releaseLocks()
        CounterState.preview.value = null
        CounterState.status.value = CounterState.status.value.copy(running = false, paused = false, webRunning = false, fps = 0f, clients = 0)
        super.onDestroy()
    }

    // ------------------------------------------------------------------ datos

    private fun initFromDb() {
        val live = app.stats.live()
        dayStart = live.todayStart
        baseAB = live.todayAB
        baseBA = live.todayBA
        app.db.oldestBucketTs() // calienta la conexión
        val last = app.db.buckets(System.currentTimeMillis() / 1000 - 86400, Long.MAX_VALUE).lastOrNull()
        if (last != null) {
            val gap = System.currentTimeMillis() / 1000 - last.ts
            if (gap > 60) app.db.logEvent("HUECO", "sin datos durante ${gap}s")
        }
        purgeIfNeeded(force = true)
    }

    private fun persistBucket(b: Bucket) {
        try {
            app.db.insertBucket(b)
            lastBucketTs = b.ts
            CounterState.sse.tryEmit(
                "event: bucket\ndata: " + JSONObject().put("t", b.ts * 1000).put("ab", b.ab).put("ba", b.ba)
                    .put("q", if (b.degraded) 1 else 0).toString() + "\n\n"
            )
        } catch (e: Exception) {
            Log.e(TAG, "Error guardando bloque", e)
        }
    }

    private fun purgeIfNeeded(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastPurgeMs < 6 * 3600_000L) return
        lastPurgeMs = now
        val n = app.db.purgeBuckets(cfg.retentionDays)
        if (n > 0) Log.i(TAG, "Purgados $n bloques de 5 s")
    }

    private fun onCrossing(tMs: Long, d: Direction) {
        accumulator.onCrossing(tMs, d)
        when (d) {
            Direction.A_TO_B -> sessionAB++
            Direction.B_TO_A -> sessionBA++
        }
    }

    // ------------------------------------------------------------------ cámara y visión

    @OptIn(ExperimentalCamera2Interop::class)
    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                cameraProvider = provider
                val rs = ResolutionSelector.Builder()
                    .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                    .build()
                val rotation = CounterState.targetRotation.get()
                val builder = ImageAnalysis.Builder()
                    .setResolutionSelector(rs)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .setTargetRotation(rotation)
                Camera2Interop.Extender(builder).setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(15, 30))
                val a = builder.build()
                a.setAnalyzer(analysisExecutor, ::analyze)
                provider.unbindAll()
                camera = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, a)
                analysis = a
                appliedRotation = rotation
                applyExposureForNight(night)
            } catch (e: Exception) {
                Log.e(TAG, "Error iniciando cámara", e)
                setError("Error de cámara: ${e.message}")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun applyExposureForNight(isNight: Boolean) {
        val cam = camera ?: return
        try {
            // De noche se permite exposición más larga (menos ruido) bajando los FPS del sensor.
            val range = if (isNight) Range(10, 15) else Range(15, 30)
            Camera2CameraControl.from(cam.cameraControl).setCaptureRequestOptions(
                CaptureRequestOptions.Builder().setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, range).build()
            )
        } catch (e: Exception) {
            Log.w(TAG, "No se pudo ajustar la exposición: ${e.message}")
        }
    }

    private fun effectiveMaxFps(): Int = when {
        severe -> 5
        throttled -> minOf(cfg.maxFps, 10)
        else -> cfg.maxFps
    }.coerceIn(1, 30)

    private fun ensureDetector() {
        val c = cfg
        val size = when (c.modelSize) {
            ModelSize.S640 -> 640
            ModelSize.S416 -> 416
            ModelSize.AUTO -> if (throttled) 416 else 640
        }
        val asset = "yolo11n_$size.tflite"
        val gpu = c.preferGpu && !gpuFailed
        if (detector != null && asset == detectorAsset && gpu == detectorGpu && c.cpuThreads == detectorThreads) return
        try { detector?.close() } catch (_: Exception) {}
        detector = null
        detector = YoloDetector(this, asset, gpu, c.cpuThreads)
        detectorAsset = asset
        detectorGpu = gpu
        detectorThreads = c.cpuThreads
        app.db.logEvent("MODELO", "$asset ${detector!!.backend}")
    }

    private fun analyze(image: ImageProxy) {
        val now = System.currentTimeMillis()
        if (now - lastProcessedMs < 1000L / effectiveMaxFps() - 5) {
            image.close(); return
        }
        lastProcessedMs = now
        val frame: Bitmap
        try {
            frame = toBitmap(image)
        } catch (e: Exception) {
            Log.w(TAG, "Cuadro inválido: ${e.message}")
            image.close(); return
        }
        image.close()
        lastFrameMs = now

        try {
            ensureDetector()
            val c = cfg
            val det = detector!!
            val conf = if (night) c.confNight else c.confDay
            tracker.highThresh = conf
            tracker.newTrackThresh = conf + 0.05f
            tracker.lowThresh = minOf(0.10f, conf - 0.05f)
            val dets = try {
                det.detect(frame, tracker.lowThresh)
            } catch (e: Exception) {
                if (detectorGpu == true) {
                    Log.w(TAG, "Falla en GPU, se pasa a CPU: ${e.message}")
                    gpuFailed = true
                    return
                } else throw e
            }
            val tracks = tracker.update(dets, now)
            counter.orientation = c.orientation
            counter.halfBand = c.halfBand
            counter.roi = c.roi
            val points = tracks.filter { it.matched }.map { TrackPoint(it.id, it.box, it.confirmed) }
            if (!paused) {
                for (d in counter.update(points, tracks.mapTo(HashSet()) { it.id })) onCrossing(now, d)
            }
            accumulator.onFrame(now, severe)

            // FPS medido en ventana de 3 s.
            frameTimes.addLast(now)
            while (frameTimes.isNotEmpty() && now - frameTimes.first() > 3000) frameTimes.removeFirst()

            updateNight(det.lastBrightness, c)

            if (CounterState.previewSubscribers.get() > 0 && now - lastPreviewMs >= 100) {
                lastPreviewMs = now
                val w = 960
                val h = (frame.height * w.toFloat() / frame.width).toInt()
                val copy = Bitmap.createScaledBitmap(frame, w, h, true)
                CounterState.preview.value = PreviewFrame(copy, if (c.showBoxes) points else emptyList(), now)
            }
            CounterState.status.value = CounterState.status.value.copy(
                inferenceMs = det.lastInferenceMs, preMs = det.lastPreMs, frameMs = System.currentTimeMillis() - now,
                backend = det.backend, inputSize = det.inputSize,
                activeTracks = points.size, todayAB = baseAB + sessionAB, todayBA = baseBA + sessionBA,
                brightness = brightnessEma, night = night, lastFrameMs = now,
                fps = if (frameTimes.size > 1) (frameTimes.size - 1) * 1000f / (frameTimes.last() - frameTimes.first()).coerceAtLeast(1) else 0f,
            )
        } catch (e: Throwable) {
            Log.e(TAG, "Error procesando cuadro", e)
            setError("Error de procesamiento: ${e.message}")
        }
    }

    /** RGBA_8888 → Bitmap reutilizable (rotado si hace falta). */
    private fun toBitmap(image: ImageProxy): Bitmap {
        val plane = image.planes[0]
        val w = image.width
        val h = image.height
        val bmp: Bitmap = if (plane.rowStride == w * 4 && plane.pixelStride == 4) {
            val r = reusable?.takeIf { it.width == w && it.height == h } ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { reusable = it }
            plane.buffer.rewind()
            r.copyPixelsFromBuffer(plane.buffer)
            r
        } else {
            image.toBitmap()
        }
        val rot = image.imageInfo.rotationDegrees
        if (rot == 0) return bmp
        val m = Matrix().apply { postRotate(rot.toFloat()) }
        return Bitmap.createBitmap(bmp, 0, 0, w, h, m, true)
    }

    private fun updateNight(brightness: Float, c: Config) {
        brightnessEma = brightnessEma * 0.98f + brightness * 0.02f
        val newNight = when (c.nightMode) {
            NightMode.ALWAYS_DAY -> false
            NightMode.ALWAYS_NIGHT -> true
            NightMode.AUTO -> if (night) brightnessEma < 0.30f else brightnessEma < 0.22f
        }
        if (newNight != night) {
            night = newNight
            app.db.logEvent(if (night) "MODO_NOCHE" else "MODO_DIA", "brillo=%.2f".format(brightnessEma))
            ContextCompat.getMainExecutor(this).execute { applyExposureForNight(newNight) }
        }
    }

    // ------------------------------------------------------------------ servidor web

    private fun startWeb() {
        val port = cfg.port
        web = WebServer(applicationContext, app.settings, app.db, app.stats)
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                web!!.start(port)
            } catch (e: Exception) {
                setError("No se pudo iniciar la web en el puerto $port: ${e.message}")
            }
            refreshNetwork(force = true)
        }
    }

    private fun refreshNetwork(force: Boolean = false) {
        val addr = NetUtil.localIpv4()
        val ip = addr?.hostAddress
        if (!force && ip == currentIp) return
        currentIp = ip
        if (addr != null) {
            if (mdns == null) mdns = MdnsAdvertiser(this)
            mdns!!.start(cfg.mdnsName, cfg.port, addr)
        } else {
            mdns?.stop()
        }
        publishStatus()
        updateNotification()
    }

    // ------------------------------------------------------------------ tareas periódicas

    private fun startTicker() {
        lifecycleScope.launch(Dispatchers.Default) {
            var tick = 0L
            while (isActive) {
                val now = System.currentTimeMillis()
                accumulator.tick(now)
                checkDayRollover(now)
                if (tick % 5 == 0L) {
                    checkThermal(now)
                    publishStatus()
                    emitStatusEvent()
                    updateNotification()
                    checkRotation()
                }
                if (tick % 15 == 0L) launch(Dispatchers.IO) { refreshNetwork() }
                if (tick % 600 == 0L) ioExecutor.execute { purgeIfNeeded() }
                tick++
                delay(1000)
            }
        }
    }

    private fun checkDayRollover(nowMs: Long) {
        if (dayStart == 0L) return
        val ds = app.stats.floorStart(nowMs / 1000, Granularity.D1)
        if (ds != dayStart) {
            dayStart = ds
            baseAB = 0; baseBA = 0; sessionAB = 0; sessionBA = 0
        }
    }

    private fun checkRotation() {
        val r = CounterState.targetRotation.get()
        if (r != appliedRotation) {
            ContextCompat.getMainExecutor(this).execute {
                analysis?.targetRotation = r
                appliedRotation = r
                tracker.reset(); counter.reset()
            }
        }
    }

    private fun checkThermal(nowMs: Long) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val pm = getSystemService(PowerManager::class.java)
        val st = pm.currentThermalStatus
        thermalStatus = st
        val wantThrottle = st >= PowerManager.THERMAL_STATUS_MODERATE
        if (wantThrottle && !throttled) {
            throttled = true
            throttleSince = nowMs
            app.db.logEvent("TERMICO", "estado=$st, se reduce carga")
        } else if (!wantThrottle && throttled && st <= PowerManager.THERMAL_STATUS_LIGHT && nowMs - throttleSince > 120_000) {
            throttled = false
            app.db.logEvent("TERMICO_OK", "estado=$st")
        }
        severe = st >= PowerManager.THERMAL_STATUS_SEVERE
    }

    private fun publishStatus() {
        val batt = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batt?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batt?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val temp = (batt?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f
        val plugged = (batt?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val stale = lastFrameMs > 0 && System.currentTimeMillis() - lastFrameMs > 5000
        CounterState.status.value = CounterState.status.value.copy(
            running = true, paused = paused, startedAt = startedAt,
            thermalStatus = thermalStatus, throttled = throttled,
            batteryPct = if (level >= 0) level * 100 / scale else -1, batteryTempC = temp, charging = plugged,
            todayAB = baseAB + sessionAB, todayBA = baseBA + sessionBA,
            ip = currentIp, port = cfg.port, mdnsHost = mdns?.hostName, webRunning = web?.running == true,
            clients = CounterState.sseClients.get(), lastBucketTs = lastBucketTs,
            degraded = severe || stale || (CounterState.status.value.fps in 0.1f..2f),
            fps = if (stale) 0f else CounterState.status.value.fps,
        )
    }

    private fun emitStatusEvent() {
        val s = CounterState.status.value
        val j = JSONObject()
            .put("counting", s.running && !s.paused).put("paused", s.paused)
            .put("fps", Math.round(s.fps * 10) / 10.0).put("inferenceMs", s.inferenceMs).put("backend", s.backend)
            .put("night", s.night).put("throttled", s.throttled).put("thermalStatus", s.thermalStatus)
            .put("battery", s.batteryPct).put("batteryTempC", s.batteryTempC).put("charging", s.charging)
            .put("todayAB", s.todayAB).put("todayBA", s.todayBA).put("quality", if (s.degraded) "DEGRADADO" else "OK")
            .put("clients", s.clients).put("t", System.currentTimeMillis())
        CounterState.sse.tryEmit("event: status\ndata: $j\n\n")
    }

    private fun setError(msg: String) {
        CounterState.status.value = CounterState.status.value.copy(error = msg)
    }

    // ------------------------------------------------------------------ notificación y locks

    private fun buildNotification(): Notification {
        val s = CounterState.status.value
        val c = cfg
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        fun action(a: String, req: Int) = PendingIntent.getService(this, req, Intent(this, CounterService::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE)
        val title = if (paused) "Contador en pausa" else "Contando peatones"
        val text = "${c.labelAB()}: ${s.todayAB} · ${c.labelBA()}: ${s.todayBA}" + (s.url?.let { "  ·  $it" } ?: "")
        return NotificationCompat.Builder(this, App.CHANNEL_RUN)
            .setSmallIcon(R.drawable.ic_stat_counter)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, if (paused) "Reanudar" else "Pausar", action(if (paused) ACTION_RESUME else ACTION_PAUSE, 1))
            .addAction(0, "Detener", action(ACTION_STOP, 2))
            .build()
    }

    @SuppressLint("MissingPermission")
    private fun updateNotification() {
        try {
            androidx.core.app.NotificationManagerCompat.from(this).notify(NOTIF_ID, buildNotification())
        } catch (_: Exception) {}
    }

    @Suppress("DEPRECATION")
    private fun acquireLocks() {
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "contador:run").apply { setReferenceCounted(false); acquire() }
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        // HIGH_PERF mantiene el Wi-Fi activo con la pantalla apagada; LOW_LATENCY mejora la latencia con pantalla encendida.
        wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "contador:wifi").apply { setReferenceCounted(false); acquire() }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            wifiLockLowLatency = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "contador:wifi-ll").apply { setReferenceCounted(false); acquire() }
        }
    }

    private var wifiLockLowLatency: WifiManager.WifiLock? = null

    private fun releaseLocks() {
        try { wakeLock?.release() } catch (_: Exception) {}
        try { wifiLock?.release() } catch (_: Exception) {}
        try { wifiLockLowLatency?.release() } catch (_: Exception) {}
    }
}

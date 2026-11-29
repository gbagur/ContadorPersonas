package com.contadorpersonas.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.os.SystemClock
import android.util.Log
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.CompatibilityList
import org.tensorflow.lite.gpu.GpuDelegate
import java.io.Closeable
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import kotlin.math.max
import kotlin.math.min

/**
 * Detector de personas YOLO11n (Ultralytics, exportado a LiteRT/TFLite).
 *
 * Soporta las dos salidas típicas de la exportación:
 *  - Cruda: [1, 84, N] o [1, N, 84] → (cx, cy, w, h, 80 scores de clase). Se aplica NMS aquí.
 *  - Con NMS integrado: [1, K, 6] → (x1, y1, x2, y2, score, clase).
 * Las coordenadas pueden venir normalizadas (0..1) o en píxeles del input; se detecta solo.
 */
class YoloDetector(
    context: Context,
    val assetName: String,
    preferGpu: Boolean = true,
    cpuThreads: Int = 0,
) : Closeable {

    companion object {
        private const val TAG = "YoloDetector"
        private const val PERSON_CLASS = 0
    }

    private val interpreter: Interpreter
    private var gpuDelegate: GpuDelegate? = null
    val backend: String
    val inputSize: Int

    private val inputBuffer: ByteBuffer
    private val outShape: IntArray
    private val outputBuffer: ByteBuffer
    private val outArray: FloatArray
    private val pixels: IntArray
    private val letterbox: Bitmap
    private val lbCanvas: Canvas
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val matrix = Matrix()

    /** Luminancia media (0..1) del último cuadro procesado; se usa para el modo noche. */
    @Volatile
    var lastBrightness: Float = 0.5f
        private set

    @Volatile
    var lastInferenceMs: Long = 0
        private set

    /** Tiempo de preprocesamiento (letterbox + conversión a tensor) del último cuadro. */
    @Volatile
    var lastPreMs: Long = 0
        private set

    private lateinit var inputFloats: FloatArray

    init {
        val model = loadAsset(context, assetName)
        var interp: Interpreter? = null
        var be = "CPU"
        if (preferGpu) {
            try {
                val compat = CompatibilityList()
                if (compat.isDelegateSupportedOnThisDevice) {
                    val opts = compat.bestOptionsForThisDevice
                    val delegate = GpuDelegate(opts)
                    val i = Interpreter(model, Interpreter.Options().addDelegate(delegate))
                    gpuDelegate = delegate
                    interp = i
                    be = "GPU"
                }
            } catch (t: Throwable) {
                Log.w(TAG, "GPU no disponible, se usa CPU: ${t.message}")
                gpuDelegate?.close()
                gpuDelegate = null
                interp = null
            }
        }
        if (interp == null) {
            val threads = if (cpuThreads > 0) cpuThreads else min(4, Runtime.getRuntime().availableProcessors())
            interp = Interpreter(model, Interpreter.Options().setNumThreads(threads).setUseXNNPACK(true))
            be = "CPU×$threads"
        }
        interpreter = interp
        backend = be

        val inShape = interpreter.getInputTensor(0).shape() // [1, S, S, 3]
        inputSize = inShape[1]
        inputBuffer = ByteBuffer.allocateDirect(4 * inputSize * inputSize * 3).order(ByteOrder.nativeOrder())
        outShape = interpreter.getOutputTensor(0).shape()
        val outCount = outShape.fold(1) { a, b -> a * b }
        outputBuffer = ByteBuffer.allocateDirect(4 * outCount).order(ByteOrder.nativeOrder())
        outArray = FloatArray(outCount)
        pixels = IntArray(inputSize * inputSize)
        inputFloats = FloatArray(inputSize * inputSize * 3)
        letterbox = Bitmap.createBitmap(inputSize, inputSize, Bitmap.Config.ARGB_8888)
        lbCanvas = Canvas(letterbox)
        Log.i(TAG, "Modelo $assetName backend=$backend input=${inShape.contentToString()} output=${outShape.contentToString()}")
    }

    /** Detecta personas en [frame] (ya orientado). Coordenadas normalizadas al cuadro. */
    fun detect(frame: Bitmap, minScore: Float, nmsIou: Float = 0.5f): List<Detection> {
        val fw = frame.width.toFloat()
        val fh = frame.height.toFloat()
        val s = inputSize.toFloat()
        val r = min(s / fw, s / fh)
        val nw = fw * r
        val nh = fh * r
        val padX = (s - nw) / 2f
        val padY = (s - nh) / 2f
        val tPre = SystemClock.elapsedRealtime()

        // Letterbox: escala manteniendo proporción y rellena con gris 114 (igual que en el entrenamiento).
        lbCanvas.drawColor(Color.rgb(114, 114, 114))
        matrix.reset()
        matrix.postScale(r, r)
        matrix.postTranslate(padX, padY)
        lbCanvas.drawBitmap(frame, matrix, paint)
        letterbox.getPixels(pixels, 0, inputSize, 0, 0, inputSize, inputSize)

        // Conversión a tensor float NHWC en un FloatArray y copia en bloque (mucho más rápido que put() por valor).
        val f = inputFloats
        var lumSum = 0L
        val inv = 1f / 255f
        var j = 0
        for (i in pixels.indices) {
            val p = pixels[i]
            val rr = (p shr 16) and 0xFF
            val gg = (p shr 8) and 0xFF
            val bb = p and 0xFF
            f[j] = rr * inv; f[j + 1] = gg * inv; f[j + 2] = bb * inv
            j += 3
            if (i and 15 == 0) lumSum += (rr * 299 + gg * 587 + bb * 114) / 1000
        }
        inputBuffer.rewind()
        inputBuffer.asFloatBuffer().put(f)
        lastBrightness = lumSum.toFloat() / ((pixels.size / 16) * 255f)
        lastPreMs = SystemClock.elapsedRealtime() - tPre

        outputBuffer.rewind()
        val t0 = SystemClock.elapsedRealtime()
        interpreter.run(inputBuffer, outputBuffer)
        lastInferenceMs = SystemClock.elapsedRealtime() - t0
        outputBuffer.rewind()
        outputBuffer.asFloatBuffer().get(outArray)

        val raw = parse(minScore)
        // Pasa de coordenadas del letterbox (píxeles del input) a coordenadas normalizadas del cuadro.
        val out = ArrayList<Detection>(raw.size)
        for (d in raw) {
            val b = d.box
            val x1 = ((b.x1 - padX) / nw).coerceIn(0f, 1f)
            val y1 = ((b.y1 - padY) / nh).coerceIn(0f, 1f)
            val x2 = ((b.x2 - padX) / nw).coerceIn(0f, 1f)
            val y2 = ((b.y2 - padY) / nh).coerceIn(0f, 1f)
            if (x2 - x1 > 0.002f && y2 - y1 > 0.004f) out.add(Detection(Box(x1, y1, x2, y2), d.score))
        }
        return nms(out, nmsIou)
    }

    /** Devuelve detecciones de persona en píxeles del input (letterbox). */
    private fun parse(minScore: Float): List<Detection> {
        val s = inputSize.toFloat()
        val res = ArrayList<Detection>()
        val d1 = outShape.getOrElse(1) { 0 }
        val d2 = outShape.getOrElse(2) { 0 }

        if (d2 == 6) {
            // [1, K, 6]: x1, y1, x2, y2, score, clase
            val k = d1
            var maxCoord = 0f
            for (i in 0 until k) maxCoord = max(maxCoord, outArray[i * 6 + 2])
            val scale = if (maxCoord <= 2f) s else 1f
            for (i in 0 until k) {
                val o = i * 6
                val score = outArray[o + 4]
                val cls = outArray[o + 5].toInt()
                if (score < minScore || cls != PERSON_CLASS) continue
                res.add(Detection(Box(outArray[o] * scale, outArray[o + 1] * scale, outArray[o + 2] * scale, outArray[o + 3] * scale), score))
            }
            return res
        }

        // Formato crudo: atributos × anclas.
        val channelsFirst = d1 < d2          // [1, 84, N]
        val n = if (channelsFirst) d2 else d1
        val c = if (channelsFirst) d1 else d2
        fun at(attr: Int, i: Int): Float = if (channelsFirst) outArray[attr * n + i] else outArray[i * c + attr]

        // ¿Coordenadas normalizadas? Se revisa una muestra de anclas.
        var maxCoord = 0f
        var i = 0
        while (i < n) { maxCoord = max(maxCoord, at(0, i)); i += 37 }
        val scale = if (maxCoord <= 2f) s else 1f

        for (a in 0 until n) {
            val score = at(4 + PERSON_CLASS, a)
            if (score < minScore) continue
            val cx = at(0, a) * scale
            val cy = at(1, a) * scale
            val w = at(2, a) * scale
            val h = at(3, a) * scale
            res.add(Detection(Box(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2), score))
        }
        return res
    }

    override fun close() {
        try { interpreter.close() } catch (_: Throwable) {}
        try { gpuDelegate?.close() } catch (_: Throwable) {}
    }

    private fun loadAsset(context: Context, name: String): MappedByteBuffer {
        context.assets.openFd(name).use { fd ->
            FileInputStream(fd.fileDescriptor).use { fis ->
                return fis.channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
            }
        }
    }
}

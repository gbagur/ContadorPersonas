package com.contadorpersonas

import android.content.Context
import android.content.SharedPreferences
import com.contadorpersonas.counting.LineOrientation
import com.contadorpersonas.vision.Box
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Tamaño de entrada del modelo. AUTO = 640 y baja a 416 si el equipo se calienta. */
enum class ModelSize { AUTO, S640, S416 }

data class Config(
    val orientation: LineOrientation = LineOrientation.HORIZONTAL,
    val nameAB: String = "Hacia abajo",
    val nameBA: String = "Hacia arriba",
    val halfBand: Float = 0.03f,
    val confDay: Float = 0.30f,
    val confNight: Float = 0.22f,
    val nightMode: NightMode = NightMode.AUTO,
    val maxFps: Int = 15,
    val modelSize: ModelSize = ModelSize.AUTO,
    val preferGpu: Boolean = true,
    /** Hilos de CPU para la inferencia (0 = automático). */
    val cpuThreads: Int = 0,
    val roiLeft: Float = 0f,
    val roiTop: Float = 0f,
    val roiRight: Float = 1f,
    val roiBottom: Float = 1f,
    val retentionDays: Int = 7,
    val port: Int = 8080,
    val mdnsName: String = "contador",
    val showBoxes: Boolean = true,
    val keepScreenOn: Boolean = true,
    val wasRunning: Boolean = false,
) {
    val roi: Box get() = Box(roiLeft, roiTop, roiRight, roiBottom)

    /** Etiqueta con flecha según la orientación de la línea. */
    fun labelAB(): String = (if (orientation == LineOrientation.HORIZONTAL) "↓ " else "→ ") + nameAB
    fun labelBA(): String = (if (orientation == LineOrientation.HORIZONTAL) "↑ " else "← ") + nameBA
}

enum class NightMode { AUTO, ALWAYS_DAY, ALWAYS_NIGHT }

/** Configuración persistente (SharedPreferences) expuesta como StateFlow. */
class AppSettings(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("config", Context.MODE_PRIVATE)
    private val _config = MutableStateFlow(load())
    val config: StateFlow<Config> = _config
    val current: Config get() = _config.value

    fun update(transform: (Config) -> Config) {
        val c = transform(_config.value)
        save(c)
        _config.value = c
    }

    private fun load(): Config {
        val d = Config()
        return Config(
            orientation = runCatching { LineOrientation.valueOf(prefs.getString("orientation", d.orientation.name)!!) }.getOrDefault(d.orientation),
            nameAB = prefs.getString("nameAB", d.nameAB)!!,
            nameBA = prefs.getString("nameBA", d.nameBA)!!,
            halfBand = prefs.getFloat("halfBand", d.halfBand),
            confDay = prefs.getFloat("confDay", d.confDay),
            confNight = prefs.getFloat("confNight", d.confNight),
            nightMode = runCatching { NightMode.valueOf(prefs.getString("nightMode", d.nightMode.name)!!) }.getOrDefault(d.nightMode),
            maxFps = prefs.getInt("maxFps", d.maxFps),
            modelSize = runCatching { ModelSize.valueOf(prefs.getString("modelSize", d.modelSize.name)!!) }.getOrDefault(d.modelSize),
            preferGpu = prefs.getBoolean("preferGpu", d.preferGpu),
            cpuThreads = prefs.getInt("cpuThreads", d.cpuThreads),
            roiLeft = prefs.getFloat("roiLeft", d.roiLeft),
            roiTop = prefs.getFloat("roiTop", d.roiTop),
            roiRight = prefs.getFloat("roiRight", d.roiRight),
            roiBottom = prefs.getFloat("roiBottom", d.roiBottom),
            retentionDays = prefs.getInt("retentionDays", d.retentionDays),
            port = prefs.getInt("port", d.port),
            mdnsName = prefs.getString("mdnsName", d.mdnsName)!!,
            showBoxes = prefs.getBoolean("showBoxes", d.showBoxes),
            keepScreenOn = prefs.getBoolean("keepScreenOn", d.keepScreenOn),
            wasRunning = prefs.getBoolean("wasRunning", d.wasRunning),
        )
    }

    private fun save(c: Config) {
        prefs.edit()
            .putString("orientation", c.orientation.name)
            .putString("nameAB", c.nameAB)
            .putString("nameBA", c.nameBA)
            .putFloat("halfBand", c.halfBand)
            .putFloat("confDay", c.confDay)
            .putFloat("confNight", c.confNight)
            .putString("nightMode", c.nightMode.name)
            .putInt("maxFps", c.maxFps)
            .putString("modelSize", c.modelSize.name)
            .putBoolean("preferGpu", c.preferGpu)
            .putInt("cpuThreads", c.cpuThreads)
            .putFloat("roiLeft", c.roiLeft)
            .putFloat("roiTop", c.roiTop)
            .putFloat("roiRight", c.roiRight)
            .putFloat("roiBottom", c.roiBottom)
            .putInt("retentionDays", c.retentionDays)
            .putInt("port", c.port)
            .putString("mdnsName", c.mdnsName)
            .putBoolean("showBoxes", c.showBoxes)
            .putBoolean("keepScreenOn", c.keepScreenOn)
            .putBoolean("wasRunning", c.wasRunning)
            .apply()
    }
}

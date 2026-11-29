package com.contadorpersonas.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Surface
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.contadorpersonas.App
import com.contadorpersonas.service.CounterService
import com.contadorpersonas.service.CounterState
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    companion object {
        const val EXTRA_AUTOSTART = "autostart"
    }

    private val app get() = App.instance
    private var pendingStart = false
    var lowPower by mutableStateOf(false)
        private set
    var hasCameraPermission by mutableStateOf(false)
        private set

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        hasCameraPermission = checkCamera()
        if (pendingStart && hasCameraPermission) startCounter()
        pendingStart = false
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) = updateRotation()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Se muestra sobre la pantalla de bloqueo: así sigue en primer plano (top-app) y el sistema
        // no limita la CPU, que es lo que ocurre cuando la pantalla se apaga.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        hasCameraPermission = checkCamera()
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFF60A5FA), secondary = Color(0xFFF59E0B))) {
                AppRoot(this)
            }
        }
        lifecycleScope.launch {
            app.settings.config.collect { c ->
                if (c.keepScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
        val auto = intent?.getBooleanExtra(EXTRA_AUTOSTART, false) == true || app.settings.current.wasRunning
        if (auto && !CounterState.status.value.running) requestStart()
    }

    override fun onResume() {
        super.onResume()
        hasCameraPermission = checkCamera()
        updateRotation()
        getSystemService(DisplayManager::class.java).registerDisplayListener(displayListener, null)
    }

    override fun onPause() {
        getSystemService(DisplayManager::class.java).unregisterDisplayListener(displayListener)
        super.onPause()
    }

    @Suppress("DEPRECATION")
    private fun updateRotation() {
        val rot = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display?.rotation ?: Surface.ROTATION_90
        else windowManager.defaultDisplay.rotation
        // Solo se aceptan rotaciones horizontales (la actividad está fija en landscape).
        if (rot == Surface.ROTATION_90 || rot == Surface.ROTATION_270) CounterState.targetRotation.set(rot)
    }

    private fun checkCamera() = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    fun requestStart() {
        val perms = mutableListOf(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) perms += Manifest.permission.POST_NOTIFICATIONS
        val missing = perms.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) startCounter()
        else {
            pendingStart = true
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    private fun startCounter() {
        updateRotation()
        CounterService.send(this, CounterService.ACTION_START)
    }

    fun pause() = CounterService.send(this, CounterService.ACTION_PAUSE)
    fun resume() = CounterService.send(this, CounterService.ACTION_RESUME)
    fun stop() = CounterService.send(this, CounterService.ACTION_STOP)

    /** Modo bajo consumo: pantalla al mínimo y sin vista previa (el conteo y la web siguen). */
    fun setLowPowerMode(on: Boolean) {
        lowPower = on
        val lp = window.attributes
        lp.screenBrightness = if (on) 0.01f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        window.attributes = lp
    }

    fun isIgnoringBatteryOptimizations(): Boolean =
        getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

    @Suppress("BatteryLife")
    fun requestIgnoreBatteryOptimizations() {
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(this)

    fun requestOverlay() {
        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
    }
}

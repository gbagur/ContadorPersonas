package com.contadorpersonas.ui

import android.graphics.Bitmap
import android.graphics.Paint
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.contadorpersonas.App
import com.contadorpersonas.Config
import com.contadorpersonas.counting.LineOrientation
import com.contadorpersonas.service.CounterState
import com.contadorpersonas.service.Status
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter

val ColorAB = Color(0xFF3B82F6)
val ColorBA = Color(0xFFF97316)

private enum class Screen { MAIN, SETTINGS, VALIDATION }

@Composable
fun AppRoot(activity: MainActivity) {
    var screen by rememberSaveable { mutableStateOf(Screen.MAIN) }
    val status by CounterState.status.collectAsState()
    val config by App.instance.settings.config.collectAsState()

    if (activity.lowPower) {
        Box(
            Modifier.fillMaxSize().background(Color.Black).clickable { activity.setLowPowerMode(false) },
            contentAlignment = Alignment.Center
        ) {
            Text(
                "Bajo consumo · ${config.labelAB()}: ${status.todayAB} · ${config.labelBA()}: ${status.todayBA}\nTocá para volver",
                color = Color(0xFF555555), fontSize = 14.sp
            )
        }
        return
    }

    Surface(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding(), color = MaterialTheme.colorScheme.background) {
        when (screen) {
            Screen.MAIN -> MainScreen(activity, status, config, onSettings = { screen = Screen.SETTINGS }, onValidation = { screen = Screen.VALIDATION })
            Screen.SETTINGS -> {
                BackHandler { screen = Screen.MAIN }
                SettingsScreen(activity, config, onBack = { screen = Screen.MAIN })
            }
            Screen.VALIDATION -> {
                BackHandler { screen = Screen.MAIN }
                ValidationScreen(status, config, onBack = { screen = Screen.MAIN })
            }
        }
    }
}

@Composable
private fun MainScreen(activity: MainActivity, s: Status, c: Config, onSettings: () -> Unit, onValidation: () -> Unit) {
    var showQr by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxSize()) {
        Box(Modifier.weight(0.63f).fillMaxHeight().background(Color.Black), contentAlignment = Alignment.Center) {
            if (s.running) CameraPreview(c) else Text(
                if (activity.hasCameraPermission) "Contador detenido\nTocá «Iniciar»" else "Se necesita permiso de cámara",
                color = Color.Gray, fontSize = 18.sp
            )
        }
        Column(
            Modifier.weight(0.37f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            StatusLine(s)
            CounterCard(c.labelAB(), s.todayAB, ColorAB)
            CounterCard(c.labelBA(), s.todayBA, ColorBA)
            Text("Total hoy: ${s.todayAB + s.todayBA}", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)

            if (!s.running) {
                Button(onClick = { activity.requestStart() }, Modifier.fillMaxWidth()) { Text("Iniciar") }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (s.paused) Button(onClick = { activity.resume() }, Modifier.weight(1f)) { Text("Reanudar") }
                    else Button(onClick = { activity.pause() }, Modifier.weight(1f)) { Text("Pausar") }
                    Button(
                        onClick = { activity.stop() }, Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB91C1C), contentColor = Color.White)
                    ) { Text("Detener") }
                }
                OutlinedButton(onClick = { activity.setLowPowerMode(true) }, Modifier.fillMaxWidth()) { Text("Bajo consumo (pantalla negra)") }
            }

            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF1F2937))) {
                Column(Modifier.padding(10.dp).fillMaxWidth()) {
                    Text("Panel web (red local)", fontWeight = FontWeight.SemiBold)
                    if (s.running && s.url != null) {
                        Text(s.url!!, color = MaterialTheme.colorScheme.primary, fontSize = 16.sp)
                        s.mdnsUrl?.let { Text(it, color = Color.LightGray, fontSize = 13.sp) }
                        Text("Clientes conectados: ${s.clients}", fontSize = 12.sp, color = Color.Gray)
                        TextButton(onClick = { showQr = true }) { Text("Mostrar QR") }
                    } else if (s.running) {
                        Text("Sin conexión Wi-Fi", color = Color(0xFFF87171))
                    } else {
                        Text("Disponible mientras el contador está en marcha", fontSize = 12.sp, color = Color.Gray)
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onValidation, Modifier.weight(1f)) { Text("Validación") }
                OutlinedButton(onClick = onSettings, Modifier.weight(1f)) { Text("Ajustes") }
            }
            if (s.running) TechInfo(s)
            s.error?.let { Text(it, color = Color(0xFFF87171), fontSize = 12.sp) }
            if (!activity.isIgnoringBatteryOptimizations()) {
                TextButton(onClick = { activity.requestIgnoreBatteryOptimizations() }) {
                    Text("⚠ Desactivar optimización de batería (recomendado)", fontSize = 12.sp)
                }
            }
        }
    }
    if (showQr && s.url != null) QrDialog(s.url!!) { showQr = false }
}

@Composable
private fun StatusLine(s: Status) {
    val (txt, col) = when {
        !s.running -> "● Detenido" to Color.Gray
        s.paused -> "● En pausa" to Color(0xFFFBBF24)
        s.degraded -> "● Contando (calidad degradada)" to Color(0xFFF97316)
        else -> "● Contando" to Color(0xFF22C55E)
    }
    Column {
        Text(txt, color = col, fontWeight = FontWeight.Bold, fontSize = 15.sp, lineHeight = 18.sp)
        if (s.running) Text(
            (if (s.night) "🌙 modo noche" else "☀ modo día") + "  ·  %.1f FPS".format(s.fps),
            fontSize = 12.sp, color = Color.LightGray
        )
    }
}

@Composable
private fun CounterCard(label: String, value: Int, color: Color) {
    Card(colors = CardDefaults.cardColors(containerColor = color.copy(alpha = 0.18f)), shape = RoundedCornerShape(12.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(12.dp).background(color, RoundedCornerShape(6.dp)))
            Spacer(Modifier.width(8.dp))
            Text(label, Modifier.weight(1f), fontSize = 14.sp, maxLines = 1)
            Text("%,d".format(value).replace(',', '.'), fontSize = 26.sp, fontWeight = FontWeight.Bold, color = color)
        }
    }
}

@Composable
private fun TechInfo(s: Status) {
    val thermal = listOf("normal", "leve", "moderado", "severo", "crítico", "emergencia", "apagado").getOrElse(s.thermalStatus) { "?" }
    Text(
        "FPS %.1f · inferencia %d ms · pre %d ms · cuadro %d ms\n%s · %d px · personas en escena: %d · brillo %.2f\nTérmico: %s%s · Batería %d%% %s %.1f °C".format(
            s.fps, s.inferenceMs, s.preMs, s.frameMs, s.backend, s.inputSize, s.activeTracks, s.brightness,
            thermal, if (s.throttled) " (carga reducida)" else "", s.batteryPct, if (s.charging) "⚡" else "", s.batteryTempC
        ),
        fontSize = 11.sp, color = Color.Gray, lineHeight = 15.sp
    )
}

@Composable
private fun CameraPreview(c: Config) {
    DisposableEffect(Unit) {
        CounterState.previewSubscribers.incrementAndGet()
        onDispose { CounterState.previewSubscribers.decrementAndGet() }
    }
    val frame by CounterState.preview.collectAsState()
    val f = frame
    if (f == null) {
        Text("Iniciando cámara…", color = Color.Gray)
        return
    }
    val bmp: Bitmap = f.bitmap
    val textPaint = remember { Paint().apply { color = android.graphics.Color.WHITE; textSize = 28f; isAntiAlias = true; setShadowLayer(3f, 0f, 0f, android.graphics.Color.BLACK) } }
    Box(Modifier.aspectRatio(bmp.width.toFloat() / bmp.height)) {
        Image(bmp.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
        androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            // ROI
            val roi = c.roi
            if (roi.x1 > 0f || roi.y1 > 0f || roi.x2 < 1f || roi.y2 < 1f) {
                drawRect(
                    Color.White, Offset(roi.x1 * w, roi.y1 * h), Size(roi.w * w, roi.h * h),
                    style = Stroke(2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f)))
                )
            }
            // Banda y línea central
            val band = c.halfBand
            val yellow = Color(0xFFFACC15)
            if (c.orientation == LineOrientation.HORIZONTAL) {
                drawRect(yellow.copy(alpha = 0.15f), Offset(0f, (0.5f - band) * h), Size(w, 2 * band * h))
                drawLine(yellow, Offset(0f, h / 2), Offset(w, h / 2), 4f)
                drawContext.canvas.nativeCanvas.apply {
                    drawText("A  (${c.nameAB} ↓)", 16f, h / 2 - band * h - 10f, textPaint)
                    drawText("B  (${c.nameBA} ↑)", 16f, h / 2 + band * h + 34f, textPaint)
                }
            } else {
                drawRect(yellow.copy(alpha = 0.15f), Offset((0.5f - band) * w, 0f), Size(2 * band * w, h))
                drawLine(yellow, Offset(w / 2, 0f), Offset(w / 2, h), 4f)
                drawContext.canvas.nativeCanvas.apply {
                    drawText("A", w / 2 - band * w - 40f, 36f, textPaint)
                    drawText("B", w / 2 + band * w + 16f, 36f, textPaint)
                    drawText("${c.nameAB} →", w / 2 + band * w + 16f, h - 20f, textPaint)
                }
            }
            // Personas
            for (t in f.tracks) {
                val col = if (t.confirmed) Color(0xFF22C55E) else Color(0xFF9CA3AF)
                drawRect(col, Offset(t.box.x1 * w, t.box.y1 * h), Size(t.box.w * w, t.box.h * h), style = Stroke(3f))
                drawCircle(col, 6f, Offset(t.box.footX * w, t.box.footY * h))
                drawContext.canvas.nativeCanvas.drawText("#${t.id}", t.box.x1 * w + 4f, t.box.y1 * h + 28f, textPaint)
            }
        }
    }
}

@Composable
private fun QrDialog(url: String, onDismiss: () -> Unit) {
    val bmp = remember(url) { qrBitmap(url, 560) }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cerrar") } },
        title = { Text("Abrir el panel web") },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Image(bmp.asImageBitmap(), null, Modifier.size(220.dp))
                Spacer(Modifier.height(8.dp))
                Text(url)
                Text("Escaneá desde un dispositivo conectado al mismo Wi-Fi.", fontSize = 12.sp, color = Color.Gray)
            }
        }
    )
}

fun qrBitmap(text: String, size: Int): Bitmap {
    val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
    val px = IntArray(size * size)
    for (y in 0 until size) for (x in 0 until size) px[y * size + x] = if (m[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
    return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
}

@Composable
private fun ValidationScreen(s: Status, c: Config, onBack: () -> Unit) {
    // Conteo manual en paralelo para medir el error del conteo automático (RF-40).
    var startAB by rememberSaveable { mutableIntStateOf(s.todayAB) }
    var startBA by rememberSaveable { mutableIntStateOf(s.todayBA) }
    var manAB by rememberSaveable { mutableIntStateOf(0) }
    var manBA by rememberSaveable { mutableIntStateOf(0) }
    val autoAB = s.todayAB - startAB
    val autoBA = s.todayBA - startBA
    fun err(auto: Int, man: Int) = if (man == 0) "—" else "%+.1f %%".format((auto - man) * 100.0 / man)
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("← Volver") }
            Text("Validación: conteo manual de referencia", fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            listOf(Triple(c.labelAB(), ColorAB, 0), Triple(c.labelBA(), ColorBA, 1)).forEach { (label, color, i) ->
                Button(
                    onClick = { if (i == 0) manAB++ else manBA++ },
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    colors = ButtonDefaults.buttonColors(containerColor = color.copy(alpha = 0.85f)),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(label, fontSize = 18.sp, color = Color.White)
                        Text("${if (i == 0) manAB else manBA}", fontSize = 56.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        Text("automático: ${if (i == 0) autoAB else autoBA}   error: ${if (i == 0) err(autoAB, manAB) else err(autoBA, manBA)}", color = Color.White)
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = { if (manAB > 0) manAB-- }) { Text("−1 A→B") }
            OutlinedButton(onClick = { if (manBA > 0) manBA-- }) { Text("−1 B→A") }
            Spacer(Modifier.weight(1f))
            Button(onClick = { startAB = s.todayAB; startBA = s.todayBA; manAB = 0; manBA = 0 }) { Text("Reiniciar medición") }
        }
    }
}

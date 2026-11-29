package com.contadorpersonas.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.contadorpersonas.App
import com.contadorpersonas.Config
import com.contadorpersonas.ModelSize
import com.contadorpersonas.NightMode
import com.contadorpersonas.counting.LineOrientation

@Composable
fun SettingsScreen(activity: MainActivity, c: Config, onBack: () -> Unit) {
    val s = App.instance.settings
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("← Volver") }
            Text("Ajustes", fontSize = 20.sp, fontWeight = FontWeight.Bold)
        }

        Section("Línea de conteo (fija en el centro de la imagen)")
        Row(verticalAlignment = Alignment.CenterVertically) {
            RadioButton(c.orientation == LineOrientation.HORIZONTAL, { s.update { it.copy(orientation = LineOrientation.HORIZONTAL) } })
            Text("Horizontal (la vereda corre de arriba a abajo)")
            Spacer(Modifier.width(16.dp))
            RadioButton(c.orientation == LineOrientation.VERTICAL, { s.update { it.copy(orientation = LineOrientation.VERTICAL) } })
            Text("Vertical (la vereda corre de izquierda a derecha)")
        }
        Text(
            if (c.orientation == LineOrientation.HORIZONTAL) "A = mitad superior, B = mitad inferior. A→B = hacia abajo."
            else "A = mitad izquierda, B = mitad derecha. A→B = hacia la derecha.",
            fontSize = 12.sp, color = Color.Gray
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TextSetting("Nombre sentido A→B", c.nameAB, Modifier.weight(1f)) { v -> s.update { it.copy(nameAB = v) } }
            TextSetting("Nombre sentido B→A", c.nameBA, Modifier.weight(1f)) { v -> s.update { it.copy(nameBA = v) } }
        }
        SliderSetting("Ancho de la banda de histéresis: ±%.1f %%".format(c.halfBand * 100), c.halfBand, 0.01f..0.10f) { v -> s.update { it.copy(halfBand = v) } }

        Section("Zona de interés (se ignoran personas fuera del rectángulo)")
        SliderSetting("Izquierda: %.0f %%".format(c.roiLeft * 100), c.roiLeft, 0f..0.45f) { v -> s.update { it.copy(roiLeft = v) } }
        SliderSetting("Derecha: %.0f %%".format(c.roiRight * 100), c.roiRight, 0.55f..1f) { v -> s.update { it.copy(roiRight = v) } }
        SliderSetting("Arriba: %.0f %%".format(c.roiTop * 100), c.roiTop, 0f..0.45f) { v -> s.update { it.copy(roiTop = v) } }
        SliderSetting("Abajo: %.0f %%".format(c.roiBottom * 100), c.roiBottom, 0.55f..1f) { v -> s.update { it.copy(roiBottom = v) } }

        Section("Detección")
        SliderSetting("Confianza mínima de día: %.2f".format(c.confDay), c.confDay, 0.15f..0.70f) { v -> s.update { it.copy(confDay = v) } }
        SliderSetting("Confianza mínima de noche: %.2f".format(c.confNight), c.confNight, 0.10f..0.60f) { v -> s.update { it.copy(confNight = v) } }
        Text("Modo día/noche")
        Row(verticalAlignment = Alignment.CenterVertically) {
            listOf(NightMode.AUTO to "Automático", NightMode.ALWAYS_DAY to "Siempre día", NightMode.ALWAYS_NIGHT to "Siempre noche").forEach { (m, l) ->
                RadioButton(c.nightMode == m, { s.update { it.copy(nightMode = m) } }); Text(l); Spacer(Modifier.width(12.dp))
            }
        }
        SliderSetting("Cuadros por segundo máximos: ${c.maxFps}", c.maxFps.toFloat(), 5f..30f, steps = 4) { v -> s.update { it.copy(maxFps = (Math.round(v / 5f) * 5).coerceIn(5, 30)) } }
        Text("Tamaño del modelo")
        Row(verticalAlignment = Alignment.CenterVertically) {
            listOf(ModelSize.AUTO to "Auto (640, baja a 416 si calienta)", ModelSize.S640 to "640", ModelSize.S416 to "416").forEach { (m, l) ->
                RadioButton(c.modelSize == m, { s.update { it.copy(modelSize = m) } }); Text(l); Spacer(Modifier.width(12.dp))
            }
        }
        SwitchSetting("Usar GPU si está disponible", c.preferGpu) { v -> s.update { it.copy(preferGpu = v) } }
        SwitchSetting("Dibujar personas detectadas en la vista previa", c.showBoxes) { v -> s.update { it.copy(showBoxes = v) } }

        Section("Datos")
        SliderSetting("Conservar detalle de 5 s: ${c.retentionDays} días (el histórico de 10 min se conserva siempre)", c.retentionDays.toFloat(), 1f..30f, steps = 28) { v ->
            s.update { it.copy(retentionDays = Math.round(v).coerceIn(1, 30)) }
        }

        Section("Panel web (se aplica al reiniciar el contador)")
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TextSetting("Puerto", c.port.toString(), Modifier.weight(1f), KeyboardType.Number) { v -> v.toIntOrNull()?.takeIf { it in 1024..65535 }?.let { p -> s.update { it.copy(port = p) } } }
            TextSetting("Nombre en la red (.local)", c.mdnsName, Modifier.weight(1f)) { v -> if (v.isNotBlank()) s.update { it.copy(mdnsName = v.trim()) } }
        }
        Text("Recomendado: reservar la IP de este celular en el router (DHCP estático) para que la dirección no cambie.", fontSize = 12.sp, color = Color.Gray)

        Section("Funcionamiento continuo")
        SwitchSetting("Mantener la pantalla encendida con la app abierta", c.keepScreenOn) { v -> s.update { it.copy(keepScreenOn = v) } }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = { activity.requestIgnoreBatteryOptimizations() }) {
                Text(if (activity.isIgnoringBatteryOptimizations()) "Optimización de batería: desactivada ✓" else "Desactivar optimización de batería")
            }
            OutlinedButton(onClick = { activity.requestOverlay() }) {
                Text(if (activity.canDrawOverlays()) "Reanudar tras reinicio: habilitado ✓" else "Permitir reanudar tras reinicio")
            }
        }
        Text(
            "En Samsung: Ajustes → Batería → Límites de uso en segundo plano → agregar esta app a «Apps que nunca se suspenden».",
            fontSize = 12.sp, color = Color.Gray
        )
    }
}

@Composable
private fun Section(title: String) {
    HorizontalDivider(Modifier.padding(top = 6.dp))
    Text(title, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
}

@Composable
private fun SliderSetting(label: String, value: Float, range: ClosedFloatingPointRange<Float>, steps: Int = 0, onChange: (Float) -> Unit) {
    var local by remember(value) { mutableStateOf(value) }
    Column {
        Text(label, fontSize = 14.sp)
        Slider(local, { local = it }, valueRange = range, steps = steps, onValueChangeFinished = { onChange(local) })
    }
}

@Composable
private fun SwitchSetting(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(value, onChange)
    }
}

@Composable
private fun TextSetting(label: String, value: String, modifier: Modifier = Modifier, keyboard: KeyboardType = KeyboardType.Text, onDone: (String) -> Unit) {
    var text by remember(value) { mutableStateOf(value) }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it; onDone(it) },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        modifier = modifier
    )
}

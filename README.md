# Contador de peatones

App Android que cuenta personas que cruzan una vereda **en ambos sentidos** usando la cámara de un celular ubicado en altura (primer piso, ~30° hacia abajo). Todo el procesamiento ocurre en el teléfono. Los conteos se guardan en bloques de 5 s y se consultan desde cualquier navegador de la **red local**.

Requisitos completos en [`SRD.md`](SRD.md).

## Cómo funciona

```
Cámara (CameraX) → YOLO11n (LiteRT, FP16) → tracker tipo ByteTrack → línea fija en el centro
     → bloques de 5 s (SQLite, temporal) + histórico de 10 min (permanente)
     → servidor web Ktor :8080 (panel + API, solo red local, solo lectura) · mDNS contador.local
```

- **Línea de conteo:** fija en el centro de la imagen, **horizontal** (la vereda corre de arriba a abajo) o **vertical** (corre de izquierda a derecha). Se cuenta cuando los pies de una persona pasan de un lado al otro atravesando la banda de histéresis.
- **Sentidos:** A→B = hacia abajo / hacia la derecha; B→A = el opuesto. Los nombres se configuran.
- **Día y noche:** detección automática por brillo; de noche baja el umbral de confianza y alarga la exposición.
- **Térmico:** si el equipo se calienta, pasa al modelo de 416 px y reduce los FPS (10, o 5 en estado severo).

## Instalación en el celular

1. Compilar (requiere Android SDK; el JDK de Android Studio sirve):
   ```bash
   cd android
   ./gradlew assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
   ./gradlew testDebugUnitTest    # tests unitarios
   ```
2. Instalar: `adb install -r app/build/outputs/apk/debug/app-debug.apk`
3. Abrir la app, conceder permiso de cámara y notificaciones, tocar **Iniciar**.
4. En **Ajustes**: elegir la orientación de la línea, los nombres de los sentidos y, si hace falta, la zona de interés.
5. Recomendado para funcionamiento continuo:
   - Desactivar la optimización de batería para la app (botón en Ajustes) y, en Samsung, agregarla a *Apps que nunca se suspenden*.
   - Permitir *mostrar sobre otras apps* para que se reanude sola tras un reinicio.
   - Dejar la app en primer plano con el botón **Bajo consumo** (pantalla negra). Con la pantalla apagada Android limita la CPU y baja el rendimiento.
   - Usar **cargador por cable** y ubicar el equipo a la sombra: la carga inalámbrica calienta y provoca reducción de FPS.
   - Reservar la IP del celular en el router.

## Panel web

Desde un dispositivo en el mismo Wi-Fi: `http://<ip-del-celular>:8080` o `http://contador.local:8080` (la app muestra la URL y un QR).

- **En vivo:** totales del día, tasa actual, gráfico de los últimos 15 min (bloques de 5 s, tiempo real por SSE), acumulado del día y estado del equipo.
- **Histórico:** rango y granularidad (5 s · 1 min · 5 min · 10 min · 30 min · 1 h · día · semana · mes), gráficos en líneas, espejo o apilado; un gráfico por sentido; flujo neto; zoom; comparación con el período anterior; resumen con picos y cobertura.
- **Patrones:** perfil horario, mapa de calor día × hora, promedio por día de la semana, tabla de días.
- **Datos:** tabla, descargas CSV y eventos del sistema.

El detalle de 5 s se conserva 7 días (configurable de 1 a 30). El histórico de 10 min se conserva siempre.

### API (GET, JSON)

`/api/status` · `/api/config` · `/api/live` · `/api/series?from&to&g` · `/api/summary?from&to&g` · `/api/profile/hourly` · `/api/heatmap` · `/api/weekdays` · `/api/days` · `/api/events` · `/api/export.csv?from&to&g` · `/api/stream` (SSE).
`from`/`to`: ISO-8601, fecha o epoch en ms. `g`: `5s 1m 5m 10m 30m 1h 1d 1w 1M` u omitido (automático).

## Prueba con video (Fase 0)

```bash
cd poc
python -m venv .venv && .venv/Scripts/pip install ultralytics   # (Windows)
.venv/Scripts/python count_video.py ../videos/prueba.mp4 --orientation horizontal --save-video
```
Genera `poc/output/<video>/` con los cruces, los bloques de 5 s y un video anotado. Contar a mano un tramo y comparar.

## Regenerar los modelos

```bash
cd poc
.venv/Scripts/yolo export model=yolo11n.pt format=onnx imgsz=416 simplify=True opset=17
mv yolo11n.onnx yolo11n_416.onnx
.venv/Scripts/pip install tensorflow tf_keras onnx2tf onnx_graphsurgeon sng4onnx psutil
.venv/Scripts/onnx2tf -i yolo11n_416.onnx -o sm_416 -tb tf_converter -osd -nuo
.venv/Scripts/python convert_tflite.py sm_416 m416_fp16acc.tflite fp16acc
.venv/Scripts/python verify_tflite.py m416_fp16acc.tflite      # debe detectar 4 personas en bus.jpg
cp m416_fp16acc.tflite ../android/app/src/main/assets/yolo11n_416.tflite
```

## Licencias

YOLO11n (Ultralytics) es AGPL-3.0: uso personal sin obligaciones. Si se distribuye la app, hay que publicar el código bajo AGPL-3.0. ECharts, Ktor, LiteRT, CameraX, JmDNS y ZXing son Apache-2.0.

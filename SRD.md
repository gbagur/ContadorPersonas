# SRD — Contador de Peatones Bidireccional para Android

| Campo | Valor |
|---|---|
| Documento | Software Requirements Document (SRD) |
| Producto | ContadorPersonas (nombre provisorio) |
| Versión | 0.4 (borrador · implementación inicial) |
| Fecha | 2026-11-29 |
| Estado | En revisión |

---

## 1. Introducción

### 1.1 Propósito
Este documento define los requisitos de una aplicación Android que usa la cámara de un celular fijo en altura para **contar peatones que circulan por una vereda en ambos sentidos**, procesando el video **en el dispositivo** y en tiempo real.

### 1.2 Alcance
La app:
- Captura video con la cámara trasera del celular, ubicado en un primer piso (≈ 3,5–5 m de altura) y apuntando a la vereda con un ángulo de depresión de ≈ 30°.
- Detecta personas, las sigue entre cuadros y cuenta cuándo cruzan una **línea virtual de conteo horizontal, fija y prefijada en el centro de la imagen** (50 % de la altura del cuadro), separando los cruces por sentido (hacia arriba / hacia abajo).
- Guarda los conteos agregados por intervalos de tiempo y permite consultarlos y exportarlos.
- No guarda ni transmite imágenes de personas (privacidad desde el diseño).

### 1.3 Definiciones y acrónimos
| Término | Definición |
|---|---|
| Detección | Rectángulo (bounding box) con la clase "persona" y un nivel de confianza en un cuadro de video. |
| Tracking / seguimiento | Asociación de las detecciones entre cuadros sucesivos para asignar un ID estable a cada persona. |
| Track | Trayectoria de una misma persona identificada por un ID. |
| Línea de conteo | Línea virtual **horizontal fija** que atraviesa todo el ancho de la imagen a la mitad de su altura (y = 0,5). No es editable por el usuario. Cruzarla genera un conteo. |
| Sentido A→B / B→A | Las dos direcciones de cruce de la línea. **A = mitad superior** de la imagen y **B = mitad inferior**: A→B es "hacia abajo" (la persona se acerca a la cámara) y B→A es "hacia arriba" (se aleja). Los nombres visibles son configurables (por ej. "hacia la esquina" / "hacia la plaza"). |
| Banda de histéresis | Franja alrededor de la línea que una persona debe atravesar por completo para que el cruce se cuente. |
| FPS | Cuadros por segundo procesados. |
| ROI | Región de interés. Zona de la imagen donde se aplica la detección. |
| LiteRT | Runtime de inferencia on-device de Google (ex TensorFlow Lite). |

### 1.4 Referencias
- Android CameraX — `ImageAnalysis` use case.
- LiteRT / TensorFlow Lite (delegados GPU y NNAPI).
- ByteTrack (Zhang et al., 2022) — algoritmo de tracking multi-objeto.
- Ley 25.326 de Protección de Datos Personales (Argentina), o la normativa local que corresponda.

---

## 2. Análisis de factibilidad

### 2.1 Geometría de la escena
- Altura de la cámara: h ≈ 4 m. Ángulo de depresión: 30°. El eje óptico toca el suelo a una distancia horizontal de ≈ h / tan(30°) ≈ **7 m**.
- Con una cámara típica (FOV vertical ≈ 50–60° en horizontal/landscape), una persona de 1,70 m a 7–10 m ocupa **≈ 150–250 px de alto en 1080p** y ≈ 80–130 px con la entrada del modelo reducida a 640 px. Ese tamaño alcanza para que un detector liviano la detecte de forma confiable.
- La vista oblicua (no cenital) muestra a la persona casi entera. Eso favorece a los detectores entrenados con datasets generales como COCO. A cambio, hay más oclusión entre personas que con una vista cenital.

### 2.2 Viabilidad computacional
- Un peatón camina a ≈ 1,2–1,5 m/s. Con **10–15 FPS** la persona aparece en decenas de cuadros mientras atraviesa la escena, así que el tracking es robusto. No hace falta procesar a 30 FPS.
- Un detector nano o lite (~2–5 M parámetros, entrada 320–640 px) corre a 15–30 FPS en celulares de gama media con el delegado GPU.

### 2.3 Precisión esperada (estimada, a validar en el piloto)
| Condición | Error de conteo esperado |
|---|---|
| Flujo bajo/moderado, de día | ≤ 3–5 % |
| Flujo denso (grupos, personas lado a lado) | 5–15 % (subconteo por oclusión) |
| Noche con iluminación pública | 5–15 % según la cámara |
| Lluvia (paraguas), contraluz fuerte | Degradación variable |

### 2.4 Conclusión
**Factible** con tecnología disponible, 100 % on-device y sin hardware adicional, salvo un soporte fijo y alimentación eléctrica permanente.

---

## 3. Descripción general

### 3.1 Perspectiva del producto
App Android autónoma (standalone) que cumple tres funciones a la vez:
1. **Contador:** detecta y cuenta peatones con la cámara.
2. **Base de datos local:** registra los conteos en bloques de 5 segundos.
3. **Servidor web embebido:** sirve un panel de estadísticas y una API accesibles desde cualquier navegador de la **red local** (PC, tablet u otro celular).

No requiere internet, backend externo ni servicios en la nube.

```
┌──────────────── Celular (en la ventana) ────────────────┐
│ Cámara → YOLO11n → ByteTrack → Conteo → Bloques de 5 s  │
│                                            │ (SQLite)   │
│                         Servidor HTTP embebido :8080    │
└──────────────────────────────┬──────────────────────────┘
                               │ Wi-Fi (LAN)
          ┌────────────────────┼───────────────────┐
       PC / navegador     Tablet / navegador    Otro celular
```

### 3.2 Usuarios
| Perfil | Necesidad |
|---|---|
| Operador | Instala el celular, calibra la línea, inicia y detiene la sesión. |
| Analista / observador | Consulta las estadísticas y los gráficos desde un navegador de la red local y exporta los datos. No necesita tocar el celular. |

### 3.3 Entorno operativo
- Android 10 (API 29) o superior. Mínimo soportado: API 26.
- Hardware recomendado: SoC de gama media de 2021 en adelante, 4 GB de RAM o más, cámara trasera de 1080p o más.
- **Equipo del proyecto:** Samsung Galaxy S22 (SM-S901B, Exynos 2200, 8 GB, Android 16). Su GPU Xclipse no es compatible con el delegado GPU de LiteRT ni con NNAPI: la inferencia corre en CPU (XNNPACK, FP16).
- Operación **de día y de noche** (24 h).
- Celular fijo (trípode o soporte de ventana), conectado al cargador, en orientación horizontal.
- Celular conectado a la **red Wi-Fi del router** de la casa u oficina, con los clientes en la misma subred. Se recomienda **reservar la IP del celular en el router** (DHCP estático) para que la URL no cambie.
- Clientes web: navegadores modernos (Chrome, Edge, Firefox, Safari, versiones de los últimos 2 años), de escritorio y móviles.

### 3.4 Restricciones
- Todo el procesamiento de visión ocurre en el dispositivo.
- No se persisten imágenes ni video por defecto.
- Proyecto **no comercial**. El modelo YOLO11n (AGPL-3.0) es aceptable; si se distribuye la app hay que publicar el código fuente (ver §6.3 y R7).

### 3.5 Supuestos
- La cámara permanece inmóvil durante la sesión.
- La línea fija del centro puede ser **horizontal** (la vereda recorre la imagen de arriba hacia abajo: cámara apuntando a lo largo de la vereda) o **vertical** (la vereda recorre la imagen de izquierda a derecha: cámara mirando la vereda de frente). El operador elige la orientación según el encuadre posible.
- El operador es responsable de encuadrar de modo que la línea central atraviese la vereda de borde a borde.

---

## 4. Requisitos funcionales

### 4.1 Captura y configuración
| ID | Requisito | Prioridad |
|---|---|---|
| RF-01 | La app debe mostrar la vista previa de la cámara trasera en tiempo real. | Alta |
| RF-02 | La **línea de conteo es fija y prefijada en el centro de la imagen** y la atraviesa por completo. Su **orientación es configurable: horizontal** (y = 0,5) **o vertical** (x = 0,5). Se dibuja siempre sobre la vista previa como guía de encuadre; su posición no es editable. | Alta |
| RF-03 | Línea horizontal: A = mitad superior, B = mitad inferior (A→B = hacia abajo). Línea vertical: A = mitad izquierda, B = mitad derecha (A→B = hacia la derecha). El usuario solo asigna un nombre visible a cada sentido. | Alta |
| RF-04 | El usuario debe poder definir una **ROI** rectangular opcional (márgenes izquierdo, derecho, superior e inferior) para ignorar zonas como la calzada, vidrieras o reflejos. | Media |
| RF-08 | **Modo día/noche** automático según el brillo medio de la escena (con histéresis), o forzado. De noche se usa un umbral de confianza menor (configurable) y se permite mayor tiempo de exposición del sensor (10–15 FPS de sensor). | Alta |
| RF-05 | El usuario debe poder ajustar el ancho de la banda de histéresis y el umbral de confianza del detector (modo avanzado). | Media |
| RF-06 | La configuración (ROI, nombres de sentidos, parámetros) debe guardarse como "perfil de ubicación" y poder reutilizarse. | Media |
| RF-07 | La app debe permitir bloquear la exposición y el foco para evitar cambios bruscos de imagen. | Media |

### 4.2 Detección, seguimiento y conteo
| ID | Requisito | Prioridad |
|---|---|---|
| RF-10 | El sistema debe detectar personas en cada cuadro procesado usando un modelo de detección on-device. | Alta |
| RF-11 | El sistema debe asignar un ID persistente a cada persona mediante un algoritmo de tracking multi-objeto (por ej. ByteTrack). | Alta |
| RF-12 | El sistema debe registrar un cruce cuando el punto de referencia de un track (centro inferior del bounding box, es decir los pies) pasa de un lado a otro de la línea **atravesando por completo la banda de histéresis**. | Alta |
| RF-13 | Cada track debe contarse **como máximo una vez por sentido**. Si el mismo track vuelve a cruzar en sentido contrario, se registra el nuevo cruce en ese sentido (configurable). | Alta |
| RF-14 | El sistema debe mantener contadores separados para A→B, B→A y el total. | Alta |
| RF-15 | El sistema debe tolerar pérdidas breves de detección (≤ 1 s, configurable) sin perder el ID del track. | Alta |
| RF-16 | El sistema debe descartar tracks demasiado cortos o con un tamaño incoherente con una persona, para reducir falsos positivos. | Media |

### 4.3 Sesiones y registro en bloques de 5 segundos
| ID | Requisito | Prioridad |
|---|---|---|
| RF-20 | El usuario debe poder iniciar, pausar y detener una **sesión de conteo**. | Alta |
| RF-21 | El sistema debe registrar localmente, **cada 5 segundos**, un bloque con la cantidad de cruces **A→B** y **B→A** ocurridos en ese intervalo. | Alta |
| RF-22 | Los bloques deben estar **alineados al reloj** (inicio en segundos múltiplos de 5: hh:mm:00, :05, :10…). Cada cruce se asigna al bloque que contiene el instante del cruce: `inicio ≤ t < inicio + 5 s`. | Alta |
| RF-23 | Mientras la sesión está activa, se debe grabar un bloque **por cada intervalo, aunque los conteos sean 0**. Así se distingue "no pasó nadie" (0) de "no se estaba contando" (sin bloque). | Alta |
| RF-24 | Cada bloque debe incluir un **indicador de calidad**: `OK` o `DEGRADADO` (FPS por debajo del mínimo, throttling térmico o pérdida de cuadros mayor al 20 % en el bloque). Pausas y huecos quedan como ausencia de bloques. | Media |
| RF-25 | Un bloque se cierra y se persiste a los **≤ 2 s** de terminado su intervalo. Ese margen permite asignar cruces que el tracker confirma con algo de demora. La escritura debe ser atómica. | Alta |
| RF-26 | Los datos deben persistir en SQLite (Room) y sobrevivir a cierres de la app, reinicios del dispositivo y cortes de energía. Se tolera perder como máximo el bloque en curso. | Alta |
| RF-27 | Si la app o el sistema se reinicia durante una sesión, la sesión debe reanudarse automáticamente y quedar registrado el hueco de tiempo (`SystemEvent`). | Media |
| RF-28 | El sistema debe mantener una tabla **permanente de bloques de 10 minutos** (alineados a hh:00, :10, :20…), actualizada de forma incremental al cerrar cada bloque de 5 s. Es el **registro histórico definitivo**: nunca se purga. | Alta |
| RF-29 | **Retención:** los bloques de 5 s son datos **temporales**. Se conservan **7 días** por defecto (configurable de 1 a 30) y luego se borran. Una purga diaria elimina solo los bloques de 5 s cuyo bloque de 10 min ya esté consolidado. Los bloques de 10 min **se conservan indefinidamente**. | Alta |
| RF-29b | Al reanudar tras un reinicio, el sistema debe **reconstruir** cualquier bloque de 10 min incompleto a partir de los bloques de 5 s todavía disponibles, para que el histórico quede consistente. | Media |

*Volumen estimado:* bloques de 5 s: 17.280 por día, ≈ 1 MB/día (≈ 7 MB con la retención de 7 días). Bloques de 10 min: 144 por día, ≈ 52.600 por año, menos de 3 MB por año.

### 4.4 Visualización en la app y exportación
| ID | Requisito | Prioridad |
|---|---|---|
| RF-30 | Durante la sesión la pantalla debe mostrar los contadores A→B, B→A y total del día, la línea de conteo y, opcionalmente, los bounding boxes con su ID. | Alta |
| RF-31 | Debe existir un **modo de bajo consumo** que apague la vista previa o atenúe la pantalla mientras se sigue contando y sirviendo la web. | Alta |
| RF-32 | La app debe mostrar el estado del servidor web: activo/inactivo, **URL de acceso** (IP:puerto y nombre mDNS), **código QR** con la URL y cantidad de clientes conectados. | Alta |
| RF-33 | La app debe exportar los datos a **CSV** (bloques de 5 s o agregados) y compartirlos por el menú de compartir de Android. | Media |
| RF-34 | Las estadísticas y gráficos completos se consultan **en la web** (§4.7). La app no duplica esos gráficos. | — |

### 4.5 Validación en campo
| ID | Requisito | Prioridad |
|---|---|---|
| RF-40 | Modo "**conteo manual de referencia**": el operador toca botones A/B para contar a mano en paralelo, y la app calcula el error contra el conteo automático. | Media |
| RF-41 | Modo debug opcional que graba clips cortos con overlay, solo con consentimiento explícito y aviso visible, para calibrar y ajustar. | Baja |

### 4.6 Servidor web en la red local
| ID | Requisito | Prioridad |
|---|---|---|
| RF-50 | La app debe incluir un **servidor HTTP embebido** que corra dentro del Foreground Service, para que siga activo con la pantalla apagada o con la app en segundo plano. | Alta |
| RF-51 | El servidor escucha en el puerto **8080** (configurable) en la interfaz Wi-Fi. | Alta |
| RF-52 | El servidor debe **rechazar conexiones cuyo origen no sea una dirección privada** (RFC 1918: 10/8, 172.16/12, 192.168/16; link-local; loopback). | Alta |
| RF-53 | El servidor debe anunciarse por **mDNS/DNS-SD** como `contador.local` (nombre configurable) mediante `NsdManager`, para acceder sin conocer la IP. | Media |
| RF-54 | **Acceso libre, sin autenticación**: cualquier dispositivo de la red local puede ver el panel y usar la API. | Alta |
| RF-55 | La web y la API son **de solo lectura**: no exponen operaciones de control (iniciar, pausar o configurar el contador) ni de borrado de datos. El control se hace solo desde la app. | Alta |
| RF-56 | Todo el contenido web (HTML, JS, CSS, librería de gráficos y tipografías) se sirve **desde la app**, sin CDNs ni dependencias de internet. | Alta |
| RF-57 | El servidor debe soportar **≥ 5 clientes simultáneos** sin afectar el FPS del conteo más de un 10 %. | Alta |
| RF-58 | La app debe mantener un **Wi-Fi lock** y pedir la exención de optimización de batería, para que el servidor no quede inaccesible en modo Doze. | Alta |
| RF-59 | Si cambia la IP (por DHCP), la app actualiza la URL, el QR y el anuncio mDNS de forma automática. | Media |

### 4.7 Estadísticas y gráficos en la web

#### 4.7.1 Conceptos generales
| ID | Requisito | Prioridad |
|---|---|---|
| RF-60 | **Granularidades de agregación** disponibles, en dos niveles. **Detalle fino** (desde los bloques de 5 s, solo dentro de la retención de RF-29): **5 s, 1 min, 5 min**. **Histórico** (desde los bloques de 10 min, siempre disponible): **10 min, 30 min, 1 h, 1 día, 1 semana, 1 mes**. Toda agregación es la **suma** de los bloques del intervalo. | Alta |
| RF-61 | **Selección automática de granularidad** según el rango, para mostrar entre ≈ 60 y 2.000 puntos: ≤ 1 h → 5 s; ≤ 6 h → 1 min; ≤ 1 día → 10 min; ≤ 7 días → 30 min o 1 h; ≤ 90 días → 1 día; mayor → 1 semana o 1 mes. El usuario puede elegir otra granularidad si el resultado tiene ≤ 20.000 puntos. | Alta |
| RF-61b | Las granularidades finas (5 s, 1 min, 5 min) solo se habilitan si **todo el rango** está dentro de la retención de 5 s. Si no, aparecen deshabilitadas con el aviso "detalle fino disponible solo para los últimos N días" y la selección automática usa 10 min o más. | Alta |
| RF-62 | Los intervalos agregados se **alinean al reloj local** (10 min → :00/:10/:20…; 30 min → :00/:30; día → 00:00–24:00; semana → lunes a domingo; mes calendario, en la zona horaria del celular). Los timestamps se guardan en UTC y se muestran en hora local. | Alta |
| RF-63 | **Cobertura:** cada intervalo agregado informa qué porcentaje de sus bloques de 5 s existe. Los gráficos deben distinguir **sin datos** (hueco, con zona sombreada) de **cero** (valor 0). Los intervalos con cobertura menor al 100 % se marcan como parciales. | Alta |
| RF-64 | **Tasa de flujo:** además de los conteos absolutos, se puede ver la tasa en **personas/minuto** o **personas/hora**, calculada sobre el tiempo efectivamente cubierto. | Media |
| RF-65 | Cada sentido tiene un **color fijo**, el mismo en todos los gráficos, distinguible para daltónicos (por ejemplo, A→B azul y B→A naranja; total en gris). Las etiquetas usan los nombres configurados de cada sentido (RF-03). | Alta |

#### 4.7.2 Panel en vivo (pantalla de inicio de la web)
| ID | Requisito | Prioridad |
|---|---|---|
| RF-66 | **Tarjetas KPI** de A→B, B→A y total para el **día de hoy**, con el porcentaje de reparto entre sentidos. | Alta |
| RF-67 | **Tasa actual** por sentido (personas/min, promedio móvil de los últimos 5 min) e indicador de tendencia respecto de los 5 min previos (↑ / ↓ / =). | Alta |
| RF-68 | **Gráfico en vivo de circulación**: últimos 15 min en barras de 5 s, una serie por sentido. Se actualiza en tiempo real con cada bloque nuevo, por push mediante Server-Sent Events, sin recargar la página. | Alta |
| RF-69 | **Gráfico del día** acumulado por sentido (curvas crecientes de 00:00 a ahora) y circulación por 10 min. | Alta |
| RF-70 | **Estado del dispositivo**: sesión activa/pausada, tiempo en marcha, FPS, temperatura, batería y carga, calidad (RF-24), última actualización. Si no llegan datos por más de 15 s se muestra una alerta visible de "sin conexión" o "contador detenido". | Alta |

#### 4.7.3 Vista histórica de circulación
| ID | Requisito | Prioridad |
|---|---|---|
| RF-71 | **Selector de rango** con presets (última hora, hoy, ayer, últimos 7 días, últimos 30 días, este mes) y rango personalizado (fecha y hora de inicio y fin). Botones ◀ ▶ para mover el rango al período anterior o siguiente. | Alta |
| RF-72 | **Selector de granularidad** (RF-60/61) que muestra la granularidad elegida automáticamente y permite cambiarla. | Alta |
| RF-73 | **Gráfico de circulación por sentido (series temporales)** con tres modos de visualización: (a) **líneas o áreas superpuestas**, A→B y B→A en el mismo eje; (b) **barras espejadas**, A→B hacia arriba y B→A hacia abajo del eje cero, para comparar sentidos; (c) **barras apiladas**, con el total como altura. Un selector permite activar u ocultar la serie "total". | Alta |
| RF-74 | **Un gráfico independiente para cada sentido** (*small multiples*), con la misma escala Y y alineados en el tiempo, para analizar cada flujo por separado. | Alta |
| RF-75 | **Gráfico de flujo neto** (A→B − B→A) por intervalo, para ver el desbalance direccional a lo largo del tiempo (por ejemplo, entrada a la mañana y salida a la tarde). | Media |
| RF-76 | **Interacción**: tooltip con hora exacta del intervalo, valores por sentido, total y cobertura; zoom arrastrando sobre el gráfico y con la rueda del mouse; desplazamiento lateral; doble clic para volver al rango. Al hacer zoom se recalcula la granularidad automática y se piden los datos más finos. | Alta |
| RF-77 | **Resumen del rango** sobre los gráficos: total por sentido y total general; % de reparto; promedio por intervalo y tasa media (pers/min, pers/h); **intervalo pico** por sentido (valor y hora) a la granularidad elegida; **hora pico** del rango; cobertura del rango (% de tiempo con datos). | Alta |
| RF-78 | Si el rango incluye el momento actual, la vista se **refresca automáticamente** (cada 5 s para granularidad de 5 s y cada 60 s para las demás). | Media |

#### 4.7.4 Patrones y comparaciones
| ID | Requisito | Prioridad |
|---|---|---|
| RF-79 | **Perfil horario**: promedio de personas por hora del día (0–23 h) para cada sentido, calculado sobre los días del rango que tengan datos en esa hora. Gráfico de barras agrupadas por sentido. | Alta |
| RF-80 | **Mapa de calor día de la semana × hora** (7 × 24), uno por sentido, con el promedio por celda. Se requieren ≥ 7 días de datos para que tenga sentido; si hay menos se muestra un aviso. | Media |
| RF-81 | **Comparación por día de la semana**: promedio diario por sentido de lunes a domingo. | Media |
| RF-82 | **Comparación de períodos**: superponer la serie del rango actual con un período de referencia (período anterior, mismo día de la semana anterior o fecha elegida), con la variación % por sentido. | Media |
| RF-83 | **Tabla de días**: una fila por día con total A→B, total B→A, total, hora pico y cobertura. Se puede ordenar por columna. | Media |

#### 4.7.5 Datos y exportación desde la web
| ID | Requisito | Prioridad |
|---|---|---|
| RF-84 | **Vista de tabla** de los datos agregados del gráfico actual (intervalo, A→B, B→A, total, cobertura), paginada. | Media |
| RF-85 | **Descarga CSV** de la vista actual (rango y granularidad elegidos) y de los bloques de 5 s del rango (crudo). | Alta |
| RF-86 | **Descarga de cada gráfico como PNG**. | Baja |
| RF-87 | La URL refleja el estado de la vista (rango, granularidad, modo de gráfico) para poder **guardarla como marcador o compartirla** en la red local. | Media |

#### 4.7.6 Presentación
| ID | Requisito | Prioridad |
|---|---|---|
| RF-88 | La web debe ser **responsive**: usable en PC (≥ 1280 px) y en celulares (≥ 360 px de ancho), con los gráficos apilados verticalmente en pantallas chicas. | Alta |
| RF-89 | Debe tener tema claro y oscuro (sigue la preferencia del sistema operativo y permite cambiarlo manualmente). | Baja |
| RF-90 | Interfaz en español, con formato numérico y de fecha local (`es-AR`: 1.234; dd/mm/aaaa; 24 h). | Alta |

---

## 5. Requisitos no funcionales

### 5.1 Rendimiento
| ID | Requisito |
|---|---|
| RNF-01 | Procesar ≥ **10 FPS** sostenidos en el hardware recomendado (objetivo: 15 FPS). |
| RNF-02 | Latencia desde la captura hasta la actualización del contador ≤ 500 ms. |
| RNF-03 | Si el dispositivo se calienta, reducir FPS o resolución de entrada de forma automática, sin detener el conteo. |

### 5.2 Precisión
| ID | Requisito |
|---|---|
| RNF-10 | Error absoluto de conteo **≤ 5 %** por sentido en condiciones diurnas y flujo ≤ 30 personas/min, medido contra conteo manual en sesiones de 15 min o más. |
| RNF-11 | Tasa de doble conteo (la misma persona contada dos veces en el mismo sentido) ≤ 1 %. |
| RNF-12 | Clasificación de sentido correcta en ≥ 98 % de los cruces detectados. |

### 5.3 Operación continua y energía
| ID | Requisito |
|---|---|
| RNF-20 | Operar de forma continua **≥ 12 h** conectado al cargador sin cierres ni pérdida de datos. |
| RNF-21 | Correr como *Foreground Service* con notificación persistente para que el sistema no lo mate. |
| RNF-22 | Monitorear temperatura y batería y registrar alertas (sobrecalentamiento, desconexión del cargador). |

### 5.4 Privacidad y seguridad
| ID | Requisito |
|---|---|
| RNF-30 | No almacenar ni transmitir imágenes o video por defecto. Solo se persisten números y timestamps. |
| RNF-31 | No realizar reconocimiento facial ni re-identificación entre sesiones. Los IDs de track son efímeros. |
| RNF-32 | Mostrar al operador un aviso sobre la normativa local de captación de imágenes en la vía pública y sobre la cartelería recomendada. |
| RNF-33 | Los datos exportados no deben contener información personal identificable. |

### 5.5 Usabilidad
| ID | Requisito |
|---|---|
| RNF-40 | La configuración inicial (encuadre, línea y arranque) debe completarse en ≤ 3 minutos por un usuario sin conocimientos técnicos. |
| RNF-41 | La interfaz debe estar en español, con soporte de i18n. |

### 5.6 Mantenibilidad
| ID | Requisito |
|---|---|
| RNF-50 | El modelo de detección debe ser intercambiable (archivo `.tflite` más un descriptor de metadatos) sin cambios de código. |
| RNF-51 | La lógica de tracking y de conteo debe estar desacoplada de Android para poder probarla de forma unitaria con trayectorias sintéticas. |

### 5.7 Servidor web y estadísticas
| ID | Requisito |
|---|---|
| RNF-60 | Carga inicial del panel en la LAN en **≤ 2 s**. Peso total de los recursos ≤ 2 MB comprimidos (gzip). |
| RNF-61 | Respuesta de la API de series en **≤ 500 ms** para cualquier consulta de ≤ 2.000 puntos, y en ≤ 2 s para el máximo de 20.000 puntos. |
| RNF-62 | Latencia desde el cierre de un bloque de 5 s hasta su aparición en el panel en vivo: **≤ 3 s**. |
| RNF-63 | El servidor y las consultas corren en hilos de baja prioridad. Nunca deben bloquear el pipeline de visión (RNF-01). |
| RNF-64 | El servidor solo expone números agregados, nunca imágenes ni video (coherente con RNF-30). La transmisión es HTTP sin TLS y sin autenticación, aceptable dentro de una LAN doméstica: los datos son conteos anónimos. |
| RNF-65 | Disponibilidad del servidor ≥ 99 % del tiempo en que la sesión está activa, medida en la prueba de 12 h (CA-05). |

---

## 6. Arquitectura propuesta

### 6.1 Pipeline

```
CameraX (ImageAnalysis, YUV, 1280x720 @ 15-30fps)
   │  (estrategia KEEP_ONLY_LATEST)
   ▼
Preprocesamiento: recorte a ROI → resize/letterbox (320–640 px) → normalización
   ▼
Detector on-device (LiteRT + delegado GPU / NNAPI, fallback CPU XNNPACK)
   │  → [bbox, score] clase persona
   ▼
Post-proceso: filtro de confianza + NMS + filtro de tamaño/ROI
   ▼
Tracker multi-objeto (ByteTrack: filtro de Kalman + asociación IoU en 2 etapas)
   │  → tracks con ID y trayectoria
   ▼
Lógica de conteo (cruce de línea con banda de histéresis, por sentido)
   │  → cruces (t, sentido)
   ▼
Acumulador de bloques de 5 s (alineados al reloj, cierre a +2 s)
   │  → Bucket5s (temporal, 7 días) + actualización incremental de Agg10m (permanente)
   ▼
Repositorio (Room / SQLite)
   ├──► UI app (Jetpack Compose): contadores en vivo, overlay, estado del servidor, QR
   └──► Servidor HTTP embebido (Ktor, :8080)
            ├── /            → panel web estático (HTML/JS + ECharts)
            ├── /api/*       → JSON / CSV
            └── /api/stream  → Server-Sent Events (un evento por bloque nuevo)
```

### 6.2 Stack tecnológico
| Componente | Tecnología propuesta |
|---|---|
| Lenguaje | Kotlin + Coroutines/Flow |
| UI | Jetpack Compose |
| Cámara | CameraX (`Preview` + `ImageAnalysis`) |
| Inferencia | LiteRT (TensorFlow Lite) con delegados GPU/NNAPI |
| Modelo de detección | **YOLO11n (Ultralytics)**, preentrenado en COCO, exportado a TFLite FP16, filtrando solo la clase `person`. Ver §6.3. |
| Tracking | ByteTrack implementado en Kotlin (sin dependencias nativas) |
| Persistencia | Room (SQLite) |
| Servicio | Foreground Service con tipos `camera` y `connectedDevice` |
| Servidor HTTP | **Ktor Server** (motor CIO, Apache-2.0), embebido en el servicio |
| Descubrimiento | `NsdManager` (mDNS/DNS-SD, `_http._tcp`) |
| Frontend web | HTML + JavaScript sin framework pesado (o Preact), empaquetado en `assets/web/` |
| Gráficos web | **Apache ECharts** (Apache-2.0): líneas, barras espejadas y apiladas, heatmap, zoom (`dataZoom`), muestreo LTTB para series grandes y exportación a PNG nativa |
| QR | ZXing (generación del QR con la URL en la app) |

### 6.3 Modelo de detección seleccionado

**Decisión: YOLO11n**, porque el proyecto es no comercial y la licencia AGPL-3.0 deja de ser un impedimento.

| Parámetro | Valor |
|---|---|
| Modelo | `yolo11n.pt` (≈ 2,6 M parámetros, ≈ 6,5 GFLOPs, mAP50-95 COCO ≈ 39,5) |
| Exportación | ONNX (`yolo export format=onnx`) → SavedModel (`onnx2tf -tb tf_converter`) → TFLite con pesos FP16 y metadato `reduced_precision_support` (`poc/convert_tflite.py fp16acc`), con lo que XNNPACK ejecuta en FP16 nativo. La exportación directa a LiteRT de Ultralytics no funciona en Windows. La cuantización INT8 se descartó: la salida combinada (cajas + scores) pierde todas las detecciones. |
| Entrada | 640×640 con letterbox. Perfil de respaldo 416×416 para equipos lentos o con calor (RNF-03). |
| Clases | Solo `person` (clase 0 de COCO). Las demás se descartan en el post-proceso. |
| Post-proceso | Umbral de confianza 0,30 por defecto; NMS con IoU 0,5. Las detecciones de 0,10–0,30 se pasan a ByteTrack para su segunda etapa de asociación. |
| Delegado | GPU si el equipo es compatible → CPU XNNPACK (fallback automático). |
| Rendimiento medido (S22, CPU 4 hilos, benchmark) | 640 px: 49 ms · 416 px: 23 ms (FP32: 93 / 43 ms). Dentro de la app, con la cámara activa y el equipo caliente: ≈ 70–100 ms a 416 px. Con estado térmico moderado o mayor la app pasa a 416 px y limita a 10 FPS (5 FPS en estado severo). |

**Por qué este modelo y no otro:**
- **Contra las alternativas Apache-2.0** (YOLOX-Nano ≈ 25,8 mAP; NanoDet-Plus-m ≈ 27–30; EfficientDet-Lite0 ≈ 26–27): YOLO11n tiene unos 10–13 puntos más de mAP con un costo similar. Esa diferencia se nota sobre todo en personas pequeñas o lejanas (mitad superior de la imagen) y en oclusiones parciales.
- **Contra YOLOv8n** (≈ 37,3 mAP): YOLO11n tiene más precisión con menos parámetros.
- **Contra los modelos "s"** (YOLO11s ≈ 47 mAP): triplican el cómputo y aumentan el calor en operación continua (R3). Quedan como opción solo si la Fase 0 muestra un error de conteo insuficiente con el nano.
- La exportación oficial a TFLite y la abundante documentación reducen el riesgo de integración.

**Mejora opcional (Fase 3):** si la Fase 0 muestra un error mayor al 5 %, hacer *fine-tuning* de YOLO11n con unos 300–500 cuadros anotados de la ubicación real (clase única `person`). Con esta vista oblicua fija suele mejorar bastante el recall en oclusiones y de noche.

**Licencia:** con AGPL-3.0, el uso personal no genera obligaciones. Si en el futuro la app se distribuye a terceros, aunque sea gratis, hay que publicar su código fuente bajo AGPL-3.0.

### 6.4 Algoritmo de conteo (detalle)
1. La línea es fija en 0,5 (coordenadas normalizadas de la imagen completa): `y = 0,5` si es horizontal o `x = 0,5` si es vertical. Se compara la coordenada `y` (o `x`) de los pies. La banda de histéresis va de `0,5 − w` a `0,5 + w`. Valor por defecto: w = 3 %.
2. Para cada track se toma la coordenada `y` del punto "pies" (centro inferior del bbox) y se clasifica su estado: `LADO_A` si y < y_linea − w (mitad superior), `BANDA` si está dentro de la banda, `LADO_B` si y > y_linea + w (mitad inferior). Basta comparar la coordenada y; no se requiere geometría vectorial.
3. Se registra un cruce **A→B (hacia abajo)** cuando el track pasa de `LADO_A` a `LADO_B`, aunque haya transitado por `BANDA`. **B→A (hacia arriba)** es el caso simétrico.
4. Como la línea ocupa todo el ancho de la imagen, cualquier cruce dentro de la ROI cuenta. Para excluir la calzada u otras zonas se usa la ROI (RF-04).
5. Se guarda por track el último sentido contado, para evitar dobles conteos por oscilación de la detección.
6. *Nota de perspectiva:* con vista oblicua, las personas en la mitad superior se ven más chicas (están más lejos). Ubicar la línea en el centro equilibra el tamaño aparente y el tiempo de seguimiento a ambos lados.

### 6.5 Modelo de datos (simplificado)
```
LocationProfile(id, nombre, anchoBanda, roi[], nombreSentidoA, nombreSentidoB, umbralConf)
Session(id, profileId, inicio, fin, estado, dispositivo, versionModelo)

Bucket5s(                       -- detalle temporal (RF-21, retención RF-29)
  ts INTEGER PRIMARY KEY,       -- epoch UTC en segundos, múltiplo de 5 (inicio del bloque)
  sessionId INTEGER,
  ab INTEGER,                   -- cruces A→B en el bloque
  ba INTEGER,                   -- cruces B→A en el bloque
  quality INTEGER               -- 0 = OK, 1 = DEGRADADO
)
Agg10m(                         -- histórico permanente (RF-28), nunca se purga
  ts INTEGER PRIMARY KEY,       -- epoch UTC, múltiplo de 600 (inicio del bloque de 10 min)
  ab INTEGER, ba INTEGER,
  buckets INTEGER,              -- bloques de 5 s presentes (0..120), para calcular la cobertura
  degraded INTEGER              -- bloques de 5 s con calidad DEGRADADO
)

SystemEvent(ts, sessionId, tipo[TERMICO|BATERIA|REINICIO|HUECO|PAUSA|REANUDA], detalle)
CrossingEvent(...)              -- opcional, solo en modo debug (no se usa en estadísticas)
```

**Regla de agregación:** para una granularidad G, `valor = Σ ab` y `Σ ba` de los bloques dentro del intervalo; `cobertura = bloques_presentes / (G / 5 s)`. Las granularidades 5 s, 1 min y 5 min se calculan desde `Bucket5s`; las de 10 min, 30 min, 1 h, día, semana y mes, desde `Agg10m`. Para el bloque de 10 min en curso, se suman en el momento los bloques de 5 s ya cerrados. Las agrupaciones por día y semana se calculan en la zona horaria local.

### 6.6 API HTTP (solo lectura)
Todas las respuestas en JSON (UTF-8) salvo que se indique otra cosa. Los parámetros `from` y `to` van en ISO-8601 o epoch en milisegundos; el intervalo es semiabierto `[from, to)`.

| Método y ruta | Descripción |
|---|---|
| `GET /api/status` | Estado del dispositivo y la sesión: activa/pausada, uptime, FPS, temperatura, batería, calidad, versión, zona horaria. |
| `GET /api/config` | Nombres de los sentidos, colores, zona horaria y fecha más antigua con detalle de 5 s disponible. |
| `GET /api/live` | Totales de hoy por sentido, tasa de los últimos 5 min, últimos 180 bloques de 5 s. |
| `GET /api/series?from&to&g=5s\|1m\|5m\|10m\|30m\|1h\|1d\|1w\|1M` | Serie agregada: `[{t, ab, ba, cov}]`. Si se omite `g`, se elige de forma automática (RF-61). Si se pide una granularidad fina fuera de la retención, responde `422` con la fecha mínima disponible. |
| `GET /api/summary?from&to&g` | KPIs del rango (RF-77). |
| `GET /api/profile/hourly?from&to` | Perfil horario de 24 valores por sentido (RF-79). |
| `GET /api/heatmap?from&to` | Matriz 7×24 por sentido (RF-80). |
| `GET /api/weekdays?from&to` | Promedio diario por día de la semana (RF-81). |
| `GET /api/days?from&to` | Tabla de días (RF-83). |
| `GET /api/export.csv?from&to&g` | CSV (RF-85). Con `g=5s` devuelve los bloques crudos (solo dentro de la retención); con `g=10m`, el histórico permanente. |
| `GET /api/stream` | Server-Sent Events: un evento `bucket` `{t, ab, ba, q}` por cada bloque cerrado y un evento `status` cada 10 s. |

Ejemplo de `/api/series`:
```json
{
  "from": "2026-11-29T08:00:00-03:00", "to": "2026-11-29T09:00:00-03:00",
  "g": "5m", "auto": true,
  "names": { "ab": "Hacia la esquina", "ba": "Hacia la plaza" },
  "points": [
    { "t": "2026-11-29T08:00:00-03:00", "ab": 41, "ba": 33, "cov": 1.0 },
    { "t": "2026-11-29T08:05:00-03:00", "ab": 0,  "ba": 0,  "cov": 0.0 }
  ]
}
```

### 6.7 Formato CSV de exportación
```
interval_start,granularity,a_to_b,b_to_a,total,coverage
2026-11-29T10:00:00-03:00,10m,58,43,101,1.00
2026-11-29T10:10:00-03:00,10m,35,31,66,0.83
```
Separador `,` y codificación UTF-8 con BOM, para que Excel lo abra correctamente.

### 6.8 Estructura del panel web
```
┌─────────────────────────────────────────────────────────────────┐
│ Contador de peatones   ● Contando · 15 FPS · 38 °C         [☾]  │
├─────────────────────────────────────────────────────────────────┤
│ [ En vivo ]  [ Histórico ]  [ Patrones ]  [ Datos ]             │
├─────────────────────────────────────────────────────────────────┤
│ EN VIVO                                                         │
│ ┌ Hacia la esquina ┐ ┌ Hacia la plaza ┐ ┌ Total hoy ┐           │
│ │ 1.284  (54 %)  ↑ │ │ 1.093  (46 %) =│ │ 2.377     │           │
│ │ 6,2 pers/min     │ │ 5,1 pers/min   │ │           │           │
│ └──────────────────┘ └────────────────┘ └───────────┘           │
│ Últimos 15 min (bloques de 5 s)                                 │
│  ▂▅▃▇▂▁▄▆▃▂▅▇▃  azul = A→B                                      │
│  ▁▃▂▄▅▂▃▁▂▄▃▂▅  naranja = B→A                                   │
│ Hoy: acumulado por sentido  |  circulación cada 10 min          │
├─────────────────────────────────────────────────────────────────┤
│ HISTÓRICO  [Últimos 7 días ▾] ◀ ▶  Agregado: [1 h ▾ auto]       │
│ Modo: (•) Líneas  ( ) Espejo  ( ) Apilado   [✓] Total           │
│ Resumen: A→B 8.912 · B→A 7.604 · Pico A→B mar 18:00 (412)…      │
│ [gráfico combinado] [gráfico A→B] [gráfico B→A] [flujo neto]    │
├─────────────────────────────────────────────────────────────────┤
│ PATRONES  perfil horario · heatmap día×hora · días de semana ·  │
│           comparación con período anterior                      │
└─────────────────────────────────────────────────────────────────┘
```

---

## 7. Interfaz de usuario (pantallas)

1. **Inicio**: lista de perfiles de ubicación y botón "Nueva sesión".
2. **Asistente de encuadre**: muestra la línea horizontal fija en el centro, con flechas ↓/↑ que indican los sentidos, y guía al operador para orientar el celular de modo que la vereda corra de arriba hacia abajo y la línea la cruce de borde a borde. Incluye una superposición que indica el tamaño mínimo de persona recomendado.
3. **Configuración de ROI y nombres**: ROI opcional, nombres de los sentidos y prueba en vivo.
4. **Sesión en vivo**: vista previa con overlay, contadores grandes A→B / B→A / total, cronómetro, indicadores de FPS, temperatura y batería, y botones Pausa/Detener/Modo bajo consumo.
5. **Acceso web**: estado del servidor, URL (`http://192.168.x.x:8080` y `http://contador.local:8080`), código QR, clientes conectados y recordatorio de reservar la IP en el router.
6. **Validación**: conteo manual en paralelo y cálculo del error.
7. **Ajustes**: parámetros avanzados, modelo, puerto, nombre mDNS, retención del detalle de 5 s, exportación CSV, privacidad.

Las estadísticas y los gráficos se consultan en el **panel web** (§4.7, §6.8).

---

## 8. Plan de verificación y criterios de aceptación

| ID | Prueba | Criterio |
|---|---|---|
| CA-01 | Pruebas unitarias del contador con trayectorias sintéticas (cruces limpios hacia arriba y hacia abajo, oscilaciones sobre la línea, ida y vuelta, tracks que nacen o mueren dentro de la banda, cruces fuera de la ROI). | 100 % de casos correctos |
| CA-02 | Validación de YOLO11n + ByteTrack sobre ≥ 30 min de video grabado en la ubicación real, con conteo manual de referencia. | Error ≤ 5 % a ≥ 10 FPS; si no se cumple, aplicar fine-tuning (§6.3) o evaluar YOLO11s |
| CA-03 | Piloto de campo diurno: 4 sesiones de 15 min con conteo manual en paralelo. | Error ≤ 5 % por sentido (RNF-10) |
| CA-04 | Piloto nocturno y en hora pico. | Reportar el error obtenido. Se acepta la degradación documentada. |
| CA-05 | Prueba de resistencia de 12 h conectado al cargador. | Sin crash, sin pérdida de datos, FPS ≥ 8 |
| CA-06 | Reinicio forzado durante una sesión. | Reanudación automática y hueco registrado |
| CA-07 | Auditoría de privacidad. | No hay archivos de imagen o video en el almacenamiento con el modo debug apagado |
| CA-08 | Pruebas unitarias del acumulador de bloques: cruces en el límite exacto entre bloques, bloques en cero, pausa y reanudación, cambio de hora del sistema. | Cada cruce en exactamente un bloque; bloques en cero presentes; sin bloques durante las pausas |
| CA-09 | Consistencia: comparar la suma de los bloques de 5 s con los bloques de 10 min, y estos con los totales por hora y por día, en 7 días de datos. Verificar que la purga de 5 s no altera el histórico de 10 min. | Diferencia = 0; histórico intacto tras la purga |
| CA-10 | Acceso web desde una PC y un celular en la misma red, por IP y por `contador.local`, con la pantalla del contador apagada durante 1 h. | Panel accesible todo el tiempo; el gráfico en vivo se actualiza en ≤ 3 s |
| CA-11 | Carga: 5 navegadores con el panel en vivo abierto durante 30 min. | FPS del conteo con caída ≤ 10 %; sin errores de servidor |
| CA-12 | Rendimiento de consultas con 7 días de bloques de 5 s y 3 años de bloques de 10 min (datos sintéticos). | Cumple RNF-61 |
| CA-13 | Conexión desde una IP no privada (simulada) e intento de llamar métodos de escritura (POST, PUT, DELETE). | Rechazado (403 / 405) |
| CA-15 | Reinicio forzado a mitad de un bloque de 10 min. | El bloque se reconstruye desde los 5 s disponibles (RF-29b) |
| CA-14 | Huecos: detener el contador 10 min y verificar los gráficos. | El hueco se muestra como "sin datos", no como cero; la cobertura se informa correctamente |

---

## 9. Riesgos y mitigaciones

| ID | Riesgo | Impacto | Mitigación |
|---|---|---|---|
| R1 | Oclusión en grupos densos que produce subconteo. | Alto | Encuadrar con mayor ángulo de depresión si es posible, orientar la cámara para que el centro de la imagen caiga donde el flujo esté más "estirado", usar un tracker con asociación de detecciones de baja confianza (ByteTrack). |
| R2 | Baja iluminación nocturna. | Medio | Bloquear la exposición, permitir bajar el umbral de confianza de noche, evaluar un modelo afinado con imágenes nocturnas. |
| R3 | Sobrecalentamiento del celular por uso continuo (sol directo detrás del vidrio). | Alto | Bajar FPS y resolución de forma dinámica, usar el modo pantalla apagada, ubicar el equipo a la sombra, usar soporte ventilado. |
| R4 | Movimiento de la cámara (viento, golpes). | Medio | Soporte rígido. Opcional: detección de desplazamiento del encuadre con aviso al operador. |
| R5 | Falsos positivos (maniquíes, carteles, reflejos en vidrieras). | Medio | ROI que excluya esas zonas, filtro de tracks estáticos, exigir el cruce completo de la banda. |
| R6 | Ciclistas, monopatines o personas con cochecitos. | Bajo | Definir el criterio de conteo. Opcional: clase "bicicleta" del detector para excluirlos o contarlos aparte. |
| R7 | Licencia AGPL-3.0 de YOLO11n. | Bajo (uso no comercial) | Uso personal sin obligaciones. Si se distribuye, publicar el código bajo AGPL-3.0. Si alguna vez pasa a ser comercial: licencia Enterprise de Ultralytics o cambio a YOLOX-Nano (Apache-2.0), que es intercambiable por RNF-50. |
| R8 | Normativa de privacidad o captación de imágenes. | Medio | Procesamiento on-device, sin almacenamiento de imágenes, consulta legal local y cartelería informativa. |
| R9 | Fragmentación del hardware Android (delegados GPU/NNAPI inestables). | Medio | Fallback automático a CPU (XNNPACK) y lista de dispositivos probados. |
| R10 | Android suspende la red o el servicio en modo Doze o por optimizaciones del fabricante, y la web queda inaccesible. | Alto | Foreground Service, Wi-Fi lock, exención de optimización de batería y guía específica por fabricante (Xiaomi, Samsung, etc.). |
| R11 | Cambio de IP por DHCP: los marcadores dejan de funcionar. | Bajo | **Reservar la IP del celular en el router** (paso del instructivo de instalación), mDNS `contador.local` y QR actualizado. |
| R12 | Cualquier usuario de la red ve los datos (sin PIN, por decisión del proyecto). | Bajo | Aceptado: solo se exponen conteos anónimos y la API es de solo lectura. |
| R16 | Pérdida del histórico de 10 min (falla o reemplazo del celular, desinstalación). | Medio | Exportación CSV del histórico completo desde la web y la app; opcional: Auto Backup de Android para la base de datos. |
| R13 | Ajustes o saltos del reloj del sistema (NTP, cambio manual) que desordenan o solapan bloques. | Medio | Medir duraciones con un reloj monotónico, registrar `SystemEvent` en saltos mayores a 2 s y usar `ts` como clave única (ignorar duplicados). |
| R14 | Las consultas web compiten por CPU con la detección. | Medio | Tablas pre-agregadas (RF-28), hilos de baja prioridad (RNF-63), límite de puntos por respuesta y caché de respuestas de rangos cerrados. |
| R15 | Algunos clientes (Android viejo, ciertas redes corporativas) no resuelven `.local`. | Bajo | Mostrar siempre también la URL con la IP y el QR. |

---

## 10. Fases de desarrollo

| Fase | Entregable | Duración estimada |
|---|---|---|
| **F0 — Prueba de concepto** | Grabar video desde la ubicación real. Correr YOLO11n + ByteTrack en PC (Python, `ultralytics`) sobre ese video para medir la precisión alcanzable y exportar el `.tflite`. | 1–2 semanas |
| **F1 — MVP** | App con cámara, detector, tracker, línea fija, contadores en vivo, **bloques de 5 s en SQLite**, servidor web con `/api/status`, `/api/live`, `/api/series` y el **panel En vivo + gráfico histórico básico**. | 4–5 semanas |
| **F2 — Robustez** | Foreground service, Wi-Fi lock, gestión térmica, reanudación, ROI, perfiles, modo bajo consumo, agregados pre-calculados, mDNS, QR. | 2–3 semanas |
| **F3 — Estadísticas completas** | Modos de gráfico (espejo, apilado, small multiples, flujo neto), resumen y picos, perfil horario, heatmap, comparación de períodos, tabla de días, exportaciones. | 2–3 semanas |
| **F4 — Validación** | Modo de conteo manual de referencia, pilotos de campo, pruebas de carga web, ajuste de parámetros. | 2 semanas |
| **F5 — Extras** | Clasificación de ciclistas, control remoto desde la web, sincronización opcional con un servidor externo. | A definir |

---

## 11. Fuera de alcance (v1)
- Reconocimiento facial, re-identificación de personas o estimación de edad o género.
- Conteo de vehículos.
- Uso de varias cámaras o varios dispositivos coordinados.
- Acceso a la web **desde internet** (fuera de la red local), HTTPS y cuentas de usuario múltiples.
- Backend o almacenamiento en la nube.

---

## 12. Preguntas abiertas
1. ¿Ancho aproximado de la vereda y distancia horizontal de la cámara a ella?
2. ¿Se cuentan ciclistas, niños en cochecito o personas con mascotas? ¿Cómo?

---

## 13. Estado de la implementación (2026-11-29)

| Componente | Estado |
|---|---|
| Detección YOLO11n (640/416, FP16) + tracker tipo ByteTrack + línea fija H/V | Implementado |
| Bloques de 5 s + histórico permanente de 10 min (SQLite) + purga por retención | Implementado |
| Servidor web Ktor (:8080), solo red local, solo lectura, mDNS `contador.local` | Implementado y verificado desde la PC |
| Panel web: En vivo (SSE), Histórico (3 modos, small multiples, flujo neto, zoom, comparación), Patrones (perfil horario, heatmap, días de semana, tabla de días), Datos (tabla, CSV, eventos) | Implementado |
| App: vista previa con overlay, contadores, QR, ajustes, validación manual, bajo consumo, modo día/noche, gestión térmica | Implementado |
| Reanudación tras reinicio del equipo | Implementado (requiere permiso «mostrar sobre otras apps»; si no, notificación) |
| Exportación CSV desde la app (RF-33) | Pendiente (disponible desde la web) |
| ROI poligonal | Simplificado a rectángulo |
| Validación con video real (Fase 0) | Pendiente: `poc/count_video.py` listo |

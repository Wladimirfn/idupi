# IDUPI — Tu PC entera, desde el celular

[![Descargar APK](https://img.shields.io/badge/Descargar-APK%20·%20GitHub%20Releases-brightgreen)](https://github.com/Wladimirfn/idupi/releases/latest)

![IDUPI Banner](docs/assets/banner.png)

IDUPI es un servidor que se ejecuta en tu PC con Windows y una app Android que se conecta a él. Desde el teléfono puedes abrir **terminales reales** en la PC —Claude Code, OpenCode, Codex, PowerShell o cualquier TUI—, compartir esas mismas terminales con la PC en vivo, recibir e instalar APKs generados en la PC, revisar la salud del equipo, gestionar procesos y ver o controlar la pantalla.

Todo corre en tu hardware. IDUPI no usa servidores en la nube propios ni relay externo: el tráfico va de tu teléfono a tu PC por tu red local o por Tailscale. Si ejecutas agentes de IA dentro de una terminal, esos agentes se comunican con sus proveedores de modelos según su propia configuración.

En resumen:

- **Terminales interactivas** con PTY real y barra de teclas extra, pensadas para agentes de código.
- **Terminales compartidas**: la misma sesión en el teléfono, en el navegador de la PC y en `idupi-term`.
- **Entregas**: `idupi-push archivo.apk` en la PC → notificación en el teléfono → instalación con un toque.
- **Dashboard y Procesos**: CPU, RAM, GPU, temperaturas, potencia, discos y todos los procesos de la PC.
- **Hogar**: descubre equipos en tu WiFi por mDNS y SSDP y los controla 100 % local: TVs y reproductores (**LG webOS**, **Google/Android TV**, **Roku**, **Samsung Tizen**), iluminación y relés (**Shelly Local**, **WLED Local**) y el puente universal **Home Assistant** (para Matter, Zigbee, Z-Wave y ESPHome), además de detectar dispositivos Hue, ESPHome, Matter y KDE Connect en tu red.
- **Xiaomi**: vincula tu cuenta una vez y controla purificadores, enchufes, ampolletas y otros equipos Xiaomi; la Pesa Xiaomi anota tu peso en Health Connect.
- **IA en el dispositivo y asistente offline (Plug & Play)**: corre **100 % local en tu teléfono** con **LiteRT-LM** (y **Gemini Nano / AICore** si tu equipo lo incluye), incluso en modo avión o sin PC. Descarga los modelos con un toque desde **Ajustes > Alertas** —sin cuentas ni tokens externos— y borra los que no uses para liberar espacio.
- **Android Auto nativo (sin Play Store)**: aparece directo en la pantalla del auto con grilla **Asistente**, pestañas de **Alertas** (resumen inteligente con IA local, filtro de ruido de manejo y anti-ráfagas) y **Grabaciones**, dictado manos libres con el micrófono del auto (botón lateral de asistente, acción en reproducción o doble toque de tecla multimedia en el volante), detectando automáticamente cuándo conectas y desconectas el cable USB.
- **Asistente personal en la burbuja (online y offline)**: responde alertas, controla el teléfono y ejecuta tareas cotidianas por voz o texto: mapas e indicaciones, alarmas (*"despiértame en 30 minutos"*), recordatorios y agenda en español, bloc de notas local, grabador de voz integrado con botón **Detener**, memoria persistente entre chats (con botón **+** para nueva conversación y compactación automática) y respuestas leídas en voz alta.
  Al tocar la burbuja, el panel de **Avisos** se despliega desde el círculo con efecto *liquid glass*. Al minimizarlo, tocar fuera o abrir **Alertas**, el panel vuelve a la burbuja. Desliza sobre los iconos centrales de la cabecera para cambiar entre **Avisos** y **Chat**, o toca el icono. Desliza una fila de **Avisos** hacia un lado para descartar esa conversación también de **Alertas**; en las tarjetas de respuesta sugerida, desliza a la derecha para descartarla o a la izquierda para pedir una respuesta reformulada. Los mensajes de un mismo contacto o grupo se apilan automáticamente para mantener el contexto al día, y los avisos de las aplicaciones seguidas aparecen aunque la PC o el agente no estén disponibles. Cuando termina el análisis (desde tu PC o con la IA local offline), se añade el resumen y se ordenan por importancia. IDUPI mantiene los canales seguidos en silencio mínimo y no publica copias en la barra de Android; si la burbuja se desactiva, permanece la notificación original.

## 📸 Capturas

<p align="center">
  <img src="docs/assets/screenshots/terminales.jpg" width="160" alt="Terminales" />
  <img src="docs/assets/screenshots/terminal.jpg" width="160" alt="Terminal interactivo" />
  <img src="docs/assets/screenshots/entregas.jpg" width="160" alt="Entregas" />
  <img src="docs/assets/screenshots/procesos.jpg" width="160" alt="Procesos" />
  <img src="docs/assets/screenshots/dashboard.jpg" width="160" alt="Dashboard" />
</p>
<p align="center">
  <img src="docs/assets/screenshots/alertas.jpg" width="160" alt="Alertas" />
  <img src="docs/assets/screenshots/agenda.jpg" width="160" alt="Agenda" />
  <img src="docs/assets/screenshots/salud.jpg" width="160" alt="Salud" />
  <img src="docs/assets/screenshots/remoto.jpg" width="160" alt="Pantalla remota" />
  <img src="docs/assets/screenshots/ajustes.jpg" width="160" alt="Ajustes" />
</p>
<p align="center">
  <img src="docs/assets/screenshots/hogar.jpg" width="160" alt="Hogar" />
  <img src="docs/assets/screenshots/control.jpg" width="160" alt="Control remoto de la tele" />
  <img src="docs/assets/screenshots/xiaomi.jpg" width="160" alt="Vincular Xiaomi" />
</p>

<sub>Capturas reales de las versiones 1.49 y 2.05. Los datos personales (rutas, nombre del equipo, IPs, peso y eventos de la agenda) están difuminados.</sub>

## Requisitos

| # | Necesitas | Para qué | ¿Obligatorio? |
|---|-----------|----------|---------------|
| 1 | Un teléfono Android 10+ (64 bits) | App IDUPI, burbuja y asistente offline (6 GB RAM para modelos pequeños; 8–12 GB para modelos Pro 4B) | Sí |
| 2 | Windows 10 u 11 | Servidor y helper de pantalla/PTY | Solo si conectas con tu PC |
| 3 | [Node.js](https://nodejs.org/) 22+ (probado con 24 y 26) | Ejecuta el servidor (sin dependencias: no hay `npm install`) | Solo con PC |
| 4 | [Go](https://go.dev/dl/) 1.21+ | Compila el helper de captura y PTY automáticamente al primer uso | Solo para terminales y pantalla |
| 5 | [Tailscale](https://tailscale.com/) (gratis) | Conecta teléfono y PC fuera de casa sin abrir puertos del router | Recomendado con PC |
| 6 | Un agente de IA en la terminal (OpenCode, Claude Code, Codex o Pi) | Análisis avanzado de Alertas y resúmenes de Salud en el PC (sin PC, la IA offline del teléfono lo cubre) | Opcional |
| 7 | Android SDK Platform-Tools (`adb`) y [scrcpy](https://github.com/Genymobile/scrcpy) | Leer Huawei/Honor Health desde la PC con el teléfono bloqueado | Solo para Huawei/Honor Health |

> Para el paso a paso completo de Alertas, IA offline, burbuja, calendario y Salud, sigue la **[Guía de configuración](docs/GUIA-CONFIGURACION.md)**.

## Inicio rápido (Plug & Play)

Puedes usar IDUPI **solo en el teléfono (100 % offline)** o **conectado a tu PC Windows**. El APK firmado en Releases ya incluye el motor nativo de IA local (LiteRT-LM), listo para usar sin compilar nada.

### Opción A — Solo teléfono con IA offline (2 minutos, sin PC)

1. **Instala el APK**: descarga **`IDUPI-ap.apk`** desde **[GitHub Releases](https://github.com/Wladimirfn/idupi/releases/latest)** (o escanea el QR de abajo).
2. **Activa permisos guiados**: dentro de la app, entra a **Ajustes > Alertas** (acceso a notificaciones) y **Ajustes > Asistente del teléfono** (burbuja y accesibilidad). Si Android restringe un permiso por instalación externa, ve a *Ajustes del teléfono > Apps > IDUPI > ⋮ > Permitir ajustes restringidos*.
3. **Descarga tu modelo de IA local**: en **Ajustes > Alertas > IA en el dispositivo (offline)**, elige el modelo acorde a tu teléfono y toca **Descargar** (con Wi-Fi). Al terminar, toca **Probar resumen offline**.

¡Listo! Desde ese momento la burbuja funciona incluso sin señal ni datos móviles.

### Modelos de IA offline descargables dentro de la app

Los pesos se descargan directo desde repositorios públicos de Hugging Face (`litert-community`), se verifican automáticamente por **SHA-256** y nunca requieren cuenta ni token:

| Modelo en la app | Arquitectura | Descarga | RAM mínima | Recomendado para |
|---|---|---|---|---|
| **Rápido · Qwen 3 0.6B** | `Qwen3-0.6B` | ~586 MB | 6 GB | Resúmenes ultrarrápidos y teléfonos de 6 GB |
| **Equilibrado · Qwen 2.5 1.5B** | `Qwen2.5-1.5B-Instruct` | ~1.2 GB | 6 GB | Buen equilibrio entre velocidad y detalle |
| **Pro · Qwen 3 4B** *(recomendado)* | `Qwen3-4B-Instruct-2507` | ~2.5 GB | 8 GB | Asistente offline diario en español, memoria y conversación fluida |
| **Pro · Gemma 4 E4B** | `Gemma-4-E4B-it` | ~3.4 GB | 10 GB | Máximo razonamiento offline en gama alta (10–12 GB+ RAM) |
| **Gemini Nano (AICore)** | Integrado (Pixel / Android) | Automático | Según equipo | Se detecta solo si tu teléfono trae AICore |

- **Gestionar espacio**: en la misma tarjeta (**Ajustes > Alertas > Modelos descargados en este teléfono**) ves cada modelo guardado con su tamaño y un botón **Borrar** (con confirmación) para eliminar cualquier modelo que no quieras conservar.
- **Acciones instantáneas sin internet** (en la burbuja, por voz o texto):
  - **Mapas e indicaciones**: *"abre el mapa"*, *"llévame a Costanera Center"*, *"dame indicaciones para ir al aeropuerto"*, *"busca farmacia en el mapa"*.
  - **Alarmas, temporizadores y cronómetro**: *"despiértame en 30 minutos"*, *"despiértame a las 7:30"*, *"pon una alarma a las 8 de la noche"*, *"pon un cronómetro"*.
  - **Recordatorios y calendario**: *"recuérdame sacar el pan en 20 minutos"*, *"recuérdame ir al médico mañana a las 10:30"*, *"agenda reunión el viernes a las 3 de la tarde"*, *"¿qué recordatorios tengo?"*.
  - **Bloc de notas local**: *"guarda en mi bloc de notas..."*, *"toma una nota..."*, *"muestra mis notas"*.
  - **Grabador de voz offline**: *"activa el grabador"*, *"corta la grabación"* o toca el banner rojo **Detener** en la burbuja (guarda `.m4a` en `Música/IDUPI-Grabaciones`).
  - **Memoria personal entre chats**: *"recuerda que mi auto es un..."* y luego en otra conversación *"¿recuerdas qué auto tengo?"*. Usa el botón **+** en el encabezado de la burbuja para abrir un chat nuevo conservando tu memoria.

### Modo en el auto (Android Auto — Plug & Play)

1. Como el APK se instala fuera de Play Store, activa **una sola vez** el permiso en Android Auto: *Ajustes del teléfono > Dispositivos conectados > Android Auto* → toca **Versión** 10 veces → abre **⋮ > Ajustes de desarrollador** y activa **Fuentes desconocidas**.
2. Conecta tu teléfono al auto (USB o inalámbrico): verás el icono de **IDUPI** en el menú de Android Auto con tres pestañas:
   - **Alertas**: escucha el resumen priorizado o cada alerta por los parlantes del auto y salta entre ellas con los botones del volante.
   - **Asistente**: lanza la tarjeta **IDUPI Asistente** para hablarle con el micrófono del volante (usa tu PC si hay señal o tu modelo local `Qwen 3 4B` / `Gemma 4 E4B` sin señal), lee notas/recordatorios, activa el grabador o escucha hora y batería.
   - **Grabaciones**: reproduce tus clips `.m4a` de `Música/IDUPI-Grabaciones` en el equipo del auto.
3. Al desconectar el cable USB, IDUPI limpia automáticamente todas las tarjetas de Android Auto. Configura los toggles en **Ajustes > Alertas > Android Auto**.

### Opción B — Conectar con tu PC Windows (modo completo)

#### 1. Inicia el servidor (en la PC)

La forma recomendada es el script, que deja el servidor corriendo desacoplado de cualquier terminal:

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File idupi-server\scripts\start-server.ps1
```

También puedes iniciarlo en primer plano con:

```bash
node idupi-server/index.mjs
```

Al arrancar:

- Genera el **token de acceso** (64 caracteres) la primera vez y lo guarda en `.idupi-token`. En cada inicio muestra solo una versión enmascarada; para verlo completo en consola: `IDUPI_SHOW_TOKEN=1`.
- Muestra el **puerto**, `8788` por defecto (`PORT=9000 node idupi-server/index.mjs` para cambiarlo).
- Compila el helper `idupi-screen.exe` la primera vez que se usa la pantalla o una terminal.

Para que el servidor arranque solo al iniciar sesión en Windows:

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File idupi-server\scripts\install-autostart.ps1
```

Los logs quedan en `idupi-server/logs/`. Para detener y relanzar el servidor, en PowerShell dentro de la carpeta IDUPI (`cd $HOME\AndroidStudioProjects\IDUPI`):

```powershell
.\idupi-server\scripts\start-server.ps1 -Restart
```

Si lo ejecutas desde una terminal compartida de IDUPI, esa terminal se cierra con el reinicio, pero el reinicio sigue por fuera y deja su salida en `idupi-server/logs/restart.log`.

> El control remoto de mouse y teclado viene activado. Si no lo quieres disponible: inicia el servidor con `IDUPI_REMOTE_INPUT=0`.

#### 2. Instala la app

Descarga el APK publicado en **[GitHub Releases](https://github.com/Wladimirfn/idupi/releases/latest)** (~125 MB; incluye el motor nativo LiteRT-LM para IA offline y soporte Android Auto) e instálalo en el teléfono. Si prefieres compilarlo, consulta [Compilar desde el código](#compilar-desde-el-código).

<!-- El QR apunta a releases/latest/download/IDUPI-ap.apk: sirve para cada release mientras el APK se publique con ese nombre. -->
<p align="center">
  <a href="https://github.com/Wladimirfn/idupi/releases/latest/download/IDUPI-ap.apk">
    <img src="docs/assets/qr-download.png" width="200" alt="QR Download APK" />
  </a>
  <br/>
  <em>Escanea para descargar IDUPI-ap.apk — com.idupi.app</em>
</p>

#### 3. Conecta

En la app:

1. Elige el modo de conexión: **Tailscale VPN** si estás fuera de casa, **Local / LAN** si teléfono y PC comparten WiFi.
2. Host: la IP Tailscale (`100.x.y.z`) o la IP local de la PC (`192.168.x.x`).
3. Puerto: `8788`.
4. Pega el token completo de `.idupi-token` y pulsa **Conectar**.

### Verificación

- [ ] En **Ajustes > Alertas > IA en el dispositivo**, el modelo elegido está descargado y **Probar resumen offline** responde.
- [ ] (Con PC) El servidor responde y el puerto `8788` está escuchando.
- [ ] (Con PC) La app muestra la pantalla **Terminales** después de conectar y abrir una terminal responde.
- [ ] (Con PC) `idupi-push <archivo.apk>` en la PC hace llegar la notificación al teléfono.
- [ ] (Con PC) El **Dashboard** muestra métricas de la PC (las que el hardware exponga).

## La app, pantalla por pantalla

La app abre en **Terminales**; el resto de las pantallas se abren desde el menú lateral. El orden del menú es: Terminales, Entregas, Procesos, Dashboard, Hogar, Proyectos, Alertas, Agenda, Salud, Escritorio Remoto y Ajustes.

| Pantalla | Qué hace |
|----------|----------|
| **Terminales** | Lista las terminales PTY vivas, crea nuevas y abre una a pantalla completa. |
| **Entregas** | Recibe cualquier archivo publicado desde la PC (APK, PDF, imágenes, video, zip): lo descarga, verifica y lo abre o instala. |
| **Procesos** | Lista todos los procesos de la PC con búsqueda, filtros y opción de finalizar. |
| **Dashboard** | Salud del PC en vivo: uso de CPU, RAM, GPU, temperaturas, potencia y discos. |
| **Hogar** | Equipos de tu WiFi por habitación: control remoto de teles, volumen, cuidado de la tele y equipos Xiaomi con controles automáticos. |
| **Proyectos** | Proyectos registrados en el servidor: activar, agregar y navegar archivos. |
| **Alertas** | Mensajes de WhatsApp, correo y otras apps, con importancia, resumen y respuesta sugerida. |
| **Agenda** | Calendario del teléfono (Google, Outlook, Samsung) en vista de lista, semana o mes, y propuestas del PC. |
| **Salud** | Datos de salud y bienestar digital del día, tendencias de 7 días, resumen con IA y la Pesa Xiaomi. |
| **Escritorio Remoto** | Vista de la pantalla de la PC, trackpad, teclado, portapapeles y monitores. |
| **Ajustes** | Conexión, tema, Alertas, asistente del teléfono, calendario, salud, Cuentas (Xiaomi) y comandos de la PC. |

### Terminales

Cada terminal es un PTY real en la PC (ConPTY), no una consola simulada. Eso permite ejecutar TUIs completos como Claude Code, OpenCode, Codex o `gentle-ai`, con colores y control de teclado.

- Barra de teclas extra: `Esc`, `Tab`, `⇧Tab`, `^C`, `Ctrl`, `Alt`, flechas, `PgUp`, `PgDn`, `Home`, `End` y símbolos frecuentes (`|`, `~`, `/`, `-`, `_`, `:`, `.`).
- Desplazamiento táctil con inercia.
- **Ancho**: fija la grilla en 80 columnas y permite desplazamiento horizontal, en lugar de reflow a las ~46 columnas que entran en vertical.
- `A-` / `A+`: tamaño de fuente de la terminal.
- Al cerrar una terminal se termina todo su árbol de procesos.

### Entregas

`idupi-push archivo` en la PC registra el archivo (APK, PDF, imagen, video, zip…), lo copia a `idupi-server/deliveries/` y lo publica para el teléfono. La app muestra una notificación; al tocarla se descarga el archivo, se verifica su SHA-256 y se guarda en `Descargas/IDUPI`. Los APK abren el instalador y el resto se abre o se comparte.

Android siempre pide confirmación para instalar apps de origen desconocido: la instalación con un toque no omite ese paso. Se conservan las 10 entregas más recientes.

### Dashboard

Métricas en vivo mientras la pantalla está visible:

- Uso de CPU y RAM; uso de GPU y VRAM mediante `nvidia-smi`.
- Temperatura y potencia de CPU y GPU cuando el hardware las expone.
- Almacenamiento por disco, con paginador para pasar de una unidad a otra.

Las lecturas que el hardware no expone se muestran como **"no disponible"**, nunca como números inventados. Para temperatura y potencia de CPU en Windows hace falta el [helper de sensores](#helper-de-sensores).

### Procesos

Lista todos los procesos del sistema, no solo los que administra el servidor. Incluye búsqueda, orden, detalle de memoria y CPU, y filtros por categoría: **Apps**, **Segundo plano**, **Windows**, **Agentes** e **IDUPI**. Finalizar un proceso pide confirmación y los procesos críticos del sistema están protegidos: el servidor responde con un error en lugar de terminarlos.

### Proyectos, Alertas, Agenda, Salud y Escritorio Remoto

- **Proyectos**: lista, activación, alta y exploración de archivos de los proyectos registrados en el servidor.
- **Alertas**: bandeja de mensajes capturados de las notificaciones. Cada uno trae importancia, resumen y respuesta sugerida cuando estén disponibles. La papelera junto a **Actualizar** descarta todos los avisos de la bandeja de este teléfono sin borrar los mensajes originales. Las solicitudes de autorización siguen pendientes en **Solicitudes**. Configuración: [Guía](docs/GUIA-CONFIGURACION.md#3-alertas-whatsapp-correo-y-otras-apps).
- **Agenda**: calendarios del teléfono, eventos desde las alertas y propuestas del PC que se guardan solo si las apruebas.
- **Salud**: Health Connect, bienestar digital y Huawei Health leído desde la PC. Ver la [Guía](docs/GUIA-CONFIGURACION.md#6-salud-y-bienestar).
- **Escritorio Remoto**: monitores, vista en vivo, trackpad, entrada de teclado, portapapeles y ajuste de calidad.

### Hogar y cuentas

- **Hogar** busca los equipos de tu WiFi (mDNS y SSDP) y los ordena por habitación, con apodos. Controla teles **LG webOS**, **Google/Android TV** (Remote v2 con PIN), **Roku** y **Samsung** (estos dos sin probar aún en equipos reales): encendido, navegación, apps, volumen exacto y silencio.
- **Cuidado de la tele**: opciones ordenadas por riesgo para quitar publicidad, desactivar Live Plus y limpiar el inicio, siempre con forma de revertir. IDUPI recomienda; tú decides.
- **Cuentas → Xiaomi**: con **"Vincular con ayuda del PC"** escribes tu usuario y clave de Xiaomi en el teléfono, la PC ejecuta el [Xiaomi Cloud Tokens Extractor](https://github.com/PiotrMachowski/Xiaomi-cloud-tokens-extractor) oficial (hash verificado) y el teléfono importa tus equipos. La clave solo vive en memoria durante el inicio de sesión; las llaves de los equipos quedan cifradas en el teléfono. También puedes pegar el resultado del extractor o una llave a mano.
- Los equipos Xiaomi WiFi se controlan **directo en tu red** (miio): los controles se arman solos desde la ficha MiOT de cada modelo (encendido, modos, ventilador, sensores, filtro). La **Pesa Xiaomi** lee Mi Scale, Body Composition, S200 y S400 por Bluetooth y guarda el peso en Health Connect cuando lo confirmas.
- Todo esto también funciona por voz desde la burbuja: *"sube el volumen de la tele del cuarto a 30"*, *"pon el purificador en modo noche"*.

### Ajustes

- Tema **Oscuro**, **Claro** o **Personalizado**.
- Presets de acento **Índigo**, **Cobalto**, **Esmeralda**, **Ámbar** y **Coral** con iconografía vectorial propia; el modo personalizado permite elegir colores propios y avisa si el contraste es bajo.
- Datos del perfil de conexión activo.

## Terminales compartidas con la PC

La misma terminal puede verse y usarse desde el teléfono y desde la PC al mismo tiempo, en ambas direcciones. Hay dos vistas en la PC:

### Vista web

Con el servidor corriendo, abre:

```
http://127.0.0.1:8788/terminal/
```

La página lista las terminales vivas, permite crear y cerrar, y transmite la salida en vivo. Solo acepta conexiones desde **loopback** (`127.0.0.1` / `::1`): desde la LAN o Tailscale responde `403`, porque la vista web es para la propia PC.

El token viaja en el fragmento de la URL (`#token=...`), que no se envía al servidor, y la página lo usa como `Authorization: Bearer` en las llamadas a la API.

### `idupi-term`

CLI para Windows Terminal que se conecta a la misma terminal que la app:

```
idupi-term                  Lista y conecta (crea una si no hay vivas)
idupi-term ls               Lista las terminales
idupi-term new [--cwd DIR]  Crea una terminal y se conecta
idupi-term attach <ref>     Conecta por id, prefijo o número
idupi-term web              Abre la vista web con el token
```

Dentro de una sesión conectada, `Ctrl+]` se desconecta sin cerrar la terminal.

Una terminal tiene un solo tamaño: el último cliente que se conecta o cambia de tamaño gana, como en tmux.

## Herramientas de PC

### `idupi-term`

Se instala con el repositorio en `idupi-server/bin/`. Requiere el servidor corriendo y lee el token de `.idupi-token` (o de `IDUPI_TOKEN`). El puerto se toma de `IDUPI_PORT`; el valor por defecto es `8788`, igual que el del servidor.

### `idupi-push`

```
idupi-push <archivo.apk>   Publica un APK para el teléfono
idupi-push ls              Lista las entregas publicadas
```

Debe apuntar a un archivo `.apk` existente y regular. El servidor calcula el SHA-256, guarda una copia en `idupi-server/deliveries/` y conserva las 10 entregas más recientes.

### Helper de sensores

La temperatura y la potencia de CPU en Windows no son accesibles para un usuario normal. El instalador registra una tarea programada elevada que escribe las lecturas cada dos segundos:

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File idupi-server\scripts\install-sensors-helper.ps1
```

El instalador descarga versiones fijadas de LibreHardwareMonitor (0.9.6) y del controlador PawnIO, verifica sus hashes y firmas, y copia el helper a `%ProgramData%\IDUPI` con permisos de administrador. Para desinstalarlo, ejecuta el mismo script con `-Uninstall`.

Detalles, hashes y proceso de actualización: [`idupi-server/docs/sensors.md`](idupi-server/docs/sensors.md).

## Seguridad

- **Token obligatorio**: todas las rutas de la API exigen `Authorization: Bearer <token>`. Sin token, el servidor responde `401`.
- **Vista web solo local**: `/terminal/` se rechaza desde direcciones que no sean loopback; no expone archivos ni terminales a la LAN.
- **Sin puertos abiertos**: usa Tailscale o la red local. No hagas port-forwarding del router hacia el servidor.
- **Token fuera de la app**: la WebView de la terminal recibe los bytes por HTTP desde Kotlin; el token nunca llega al JavaScript de la página.
- **Instalaciones verificadas**: las entregas se comprueban con SHA-256 antes de instalar; Android siempre pide confirmación para el sideload.
- **Procesos protegidos**: finalizar procesos críticos del sistema está bloqueado en el servidor.
- **Dinero siempre con aprobación**: cualquier toque o envío dentro de una app de banco o billetera espera tu aprobación por notificación, aunque se lo pidas al asistente.
- **Cuentas sin claves guardadas**: la clave de Xiaomi nunca se guarda ni se registra; solo las llaves de tus equipos, cifradas con el Keystore de Android.
- **Entrada remota opcional**: `IDUPI_REMOTE_INPUT=0` desactiva mouse y teclado remotos sin afectar la vista de pantalla.

Política de privacidad completa: [`PRIVACY.md`](PRIVACY.md).

## Compilar desde el código

### App Android

```bash
git clone https://github.com/Wladimirfn/idupi.git
cd idupi
gradlew :app:assemblePersonalDebug
```

El APK de debug queda en `app/build/outputs/apk/personal/debug/`. Para una compilación de release, copia `keystore.properties.example` a `keystore.properties`, completa las credenciales de firma y ejecuta:

```bash
gradlew :app:assemblePersonalRelease
```

Hay dos ediciones: `personal` (completa, se instala con el APK) y `play` (la única que se puede subir a Google Play; `gradlew :app:bundlePlayRelease`). Las reglas y diferencias están en [`docs/ANDROID_AUTO_RULES.md`](docs/ANDROID_AUTO_RULES.md).

### Servidor

No tiene dependencias externas:

```bash
node idupi-server/index.mjs
```

Pruebas del servidor:

```bash
node --test idupi-server/test/*.test.mjs
```

### Helper de pantalla y PTY (Go)

El servidor lo compila solo al primer uso. Para compilarlo y probarlo aparte:

```bash
cd idupi-server/screen-helper
go build -ldflags=-s -w -o idupi-screen.exe .
go test ./...
```

### Pruebas de la app

```bash
gradlew :app:testPersonalDebugUnitTest :app:testPlayDebugUnitTest
```

## Documentación

| Documento | Contenido |
|-----------|-----------|
| [`docs/GUIA-CONFIGURACION.md`](docs/GUIA-CONFIGURACION.md) | Paso a paso de Alertas, asistente del teléfono, calendario, Salud y ADB inalámbrico, con solución de problemas |
| [`idupi-server/docs/phone.md`](idupi-server/docs/phone.md) | Asistente del teléfono, calendario y salud para agentes |
| [`idupi-server/docs/README.md`](idupi-server/docs/README.md) | Rutas de la API, scripts del servidor y CLIs |
| [`idupi-server/docs/sensors.md`](idupi-server/docs/sensors.md) | Helper de sensores: instalación, hashes y actualización |
| [`docs/remote-screen-module.md`](docs/remote-screen-module.md) | Diseño del módulo de pantalla remota |
| [`PRIVACY.md`](PRIVACY.md) | Política de privacidad |

## Apoya el proyecto

IDUPI es libre y gratis. Si te sirve y quieres colaborar con el mantenimiento, puedes invitarme un café:

**[paypal.me/wladimirfn](https://paypal.me/wladimirfn)** — cualquier suma suma.

## Licencia

[Apache 2.0](LICENSE) (ver [`NOTICE`](NOTICE)) — software libre con concesión explícita de patentes y preservación de atribución. Si el proyecto te sirve, [un café se agradece](https://paypal.me/wladimirfn).

<p align="center"><img src="docs/logo.svg" width="96" alt="Agent-VScreen"></p>

# Agent-VScreen

<p align="center">
  <a href="https://github.com/kilolonion/agent-vscreen/releases/latest"><img src="https://img.shields.io/github/v/release/kilolonion/agent-vscreen" alt="última versión estable"></a>
  <a href="LICENSE"><img src="https://img.shields.io/github/license/kilolonion/agent-vscreen" alt="licencia"></a>
  <img src="https://img.shields.io/badge/Android-11%2B-3DDC84?logo=android&logoColor=white" alt="Android 11+">
  <img src="https://img.shields.io/badge/Shizuku%20or%20root-supported-blue" alt="Shizuku o root">
  <img src="https://img.shields.io/badge/MCP-supported-8A2BE2" alt="MCP">
</p>

**Una segunda pantalla en segundo plano en tu teléfono Android, para cualquier agente de IA: en el teléfono, en un ordenador o en la nube.**

[中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [English](README.md) · [日本語](README.ja.md) · [한국어](README.ko.md) · Español · [Français](README.fr.md) · [Português](README.pt-BR.md) · [Русский](README.ru.md) · [Bahasa Indonesia](README.id.md)

<sub>¿Necesitas otro idioma? [Abre un issue](https://github.com/kilolonion/agent-vscreen/issues/new?title=Translation%20request%3A%20) y podemos añadirlo en una versión futura.</sub>

<p align="center"><img src="docs/hero.en.gif" width="860" alt="Mientras lees una página web en tu pantalla, el agente abre el Reloj, escribe 10:00 e inicia el temporizador en su propia pantalla"></p>
<p align="center"><sub>Tú sigues leyendo; el agente pone el temporizador en su propia pantalla (acelerado).</sub></p>

Agent-VScreen abre y controla otras apps en una pantalla en segundo plano invisible, sin ocupar tu pantalla principal. Una pequeña ventana flotante muestra lo que hace la IA y te permite tomar el control o detenerla en cualquier momento. Independiente del modelo: funciona con la CLI `vscreen`, MCP o HTTP simple.

<!-- version:start -->
- Versión en `main`: 2.1.2-beta2 (versionCode 128) · [Último APK estable](https://github.com/kilolonion/agent-vscreen/releases/latest) · [Todas las versiones / betas](https://github.com/kilolonion/agent-vscreen/releases)
<!-- version:end -->
- Requisitos: Android 11+ (arm64, se recomienda Android 14+) · Paquete `com.kilon.agentvscreen` · Privilegios: [Shizuku](https://shizuku.rikka.app/) / bifurcaciones compatibles o Root

## Características principales

- **Ejecución real en segundo plano**: abre apps, toca, desliza, escribe, pulsa teclas y verifica cada paso en una pantalla aislada en segundo plano, sin ocupar adb ni la depuración inalámbrica.
- **Percepción clara y línea de tiempo**: combina Accesibilidad (solo lectura) con OCR en el dispositivo (PP-OCRv6 / ML Kit), informa de los cambios de pantalla y de las ventanas emergentes pasajeras entre rondas, y admite zoom, reproducción, recopilación paginada y vigilancias en segundo plano.
- **Control con intervención humana**: una ventana flotante codificada por colores muestra quién controla la pantalla; mantén pulsado 0,5 s para tomar el control o detener al agente con un toque; admite preguntas para señalar en pantalla (`ask`), rutinas grabadas (`teach`) y traspasos a la pantalla principal para contraseñas o códigos (`handoff`).
- **Permisos por agente y confirmación reforzada**: cada agente usa su propio token y su nivel de permisos con una tabla de 6 filas (Solo ver / Steady / Easy / Full); las apps se pueden marcar como Bloqueada o Solo lectura, y los pagos o las acciones de alto riesgo requieren confirmación con biometría o PIN en el teléfono.
- **Cualquier agente, cualquier modelo**: cualquier cliente compatible con CLI, MCP o HTTP puede conectarse; la app no llama a ningún modelo en su nombre.
- **Control en tiempo real** (experimental): inicia sesión con ChatGPT para que OpenAI Skydive vea la pantalla en segundo plano como vídeo y la maneje en directo, por texto o por voz; además, puedes corregirlo mientras trabaja. Requiere ChatGPT Pro (fuera del EEE, Reino Unido y Suiza) o Business Premium. Usa una interfaz no publicada que puede dejar de funcionar; la pantalla (y tu voz) solo se envía a OpenAI mientras dura la sesión. Puedes continuar una conversación anterior, y tus agentes pueden encargarle tareas completas (`vscreen live`).

<p align="center"><img src="docs/control.en.png" width="860" alt="Mantén pulsada la ventana flotante para tomar el control, toca para devolver la pantalla y decide qué puede hacer cada agente"></p>

<p align="center"><img src="docs/app.en.png" width="860" alt="Pantallas Ahora, Conectar, Registros y Ajustes de Agent-VScreen"></p>

## Inicio rápido

<details>
<summary>Vídeo de introducción de 2 minutos</summary>

<p align="center"><a href="docs/promo/tutorial.en.mp4?raw=true"><img src="docs/tutorial.en.png" width="760" alt="Vídeo de introducción: conceder acceso, conectar tu agente, darle su primera tarea, tomar el control y revisar lo que hizo"></a></p>
<p align="center"><sub>Vídeo de introducción de 2 minutos (interfaz y voz en inglés): <a href="docs/promo/tutorial.en.mp4?raw=true">Descargar MP4</a></sub></p>

</details>

### 1. Instalación y configuración

1. Descarga e instala el APK y abre Agent-VScreen.
2. En **Configuración inicial**, elige una fuente de permisos:
   - **Shizuku / bifurcaciones compatibles (predeterminado)**: inicia Shizuku (o una bifurcación compatible con `API_V23`, como Sui o AXManager) y toca **Conceder Shizuku**. Hay que reiniciar el servicio cada vez que se reinicia el teléfono.
   - **Root**: en un teléfono con root (o cuando el Shizuku oficial esté restringido en Android 17+), toca **Usar Root en su lugar (sin necesidad de Shizuku)** y aprueba la solicitud.
3. Toca **Activar automáticamente** para conceder el permiso de superposición, las notificaciones, Accesibilidad (solo lectura) y la exención de batería; en ROM de fabricante (Honor, Huawei, Xiaomi, OPPO, vivo), permite también el inicio automático y la actividad en segundo plano.

<a id="verificar-un-apk-descargado"></a>
<details>
<summary>Verificar la firma de un APK descargado</summary>

Antes de instalar, verifícalo con [`apksigner`](https://developer.android.com/tools/apksigner) de Android SDK Build Tools y comprueba que coincida con la huella SHA-256 del certificado oficial de publicación (`CN=Agent-VScreen`):

```sh
apksigner verify --print-certs downloaded.apk
```

`56:B1:48:24:54:9E:69:80:17:EB:A9:07:CB:C3:34:7E:E3:A4:BA:30:90:7E:FB:D6:06:8E:A5:1F:F4:49:57:56`

`apksigner` muestra la huella en minúsculas y sin dos puntos. Compara la huella del certificado (no el hash del archivo APK) y no lo instales si no coincide.

</details>

### 2. Conectar un agente

Abre **Conectar › Conectar un agente nuevo**, elige dónde se ejecuta el agente y cómo se conecta, y toca **Copiar mensaje de configuración** para enviarlo tal cual. Los tokens nuevos son permanentes de forma predeterminada; también puedes elegir 30, 7 o 1 día, o, para CLI, HTTP y Operit, un **código de configuración de un solo uso válido durante 10 min (`avc_...`)** que evita que el token aparezca en los registros de chat y en el historial de la shell. Las credenciales copiadas se marcan como `IS_SENSITIVE` para ocultar la vista previa del portapapeles.

<p align="center"><img src="docs/connect.en.png" width="860" alt="Los agentes del teléfono, del ordenador o de la nube se conectan a Agent-VScreen, que les da su propia pantalla junto a la tuya"></p>
<p align="center"><sub>Minis, Eta, RikkaHub y Muse se conectan con el mismo comando de instalación.</sub></p>

| Modo | Métodos de conexión | Notas |
|---|---|---|
| **Este teléfono** (predeterminado) | CLI `vscreen` / MCP / HTTP / [Operit ToolPkg](integrations/operit/) | Escucha solo en `127.0.0.1:18765`; no es accesible desde fuera del teléfono |
| **Remoto privado** | Tailscale integrado (recomendado, compatible con Headscale) / aplicación Tailscale / EasyTier / red local / SSH | Solo en tu red de Tailscale; las solicitudes remotas no integradas deben estar firmadas de forma predeterminada |
| **En la nube (MCP público)** (desactivado de forma predeterminada) | Tailscale Funnel / Cloudflare Tunnel / ngrok + OAuth 2.1 | Tarjeta de vinculación en el teléfono (muestra el código de vinculación y la dirección de origen; biometría o PIN); `system` nunca se expone; se desactiva automáticamente tras 24 h sin solicitudes autenticadas |

Para todos los detalles del protocolo, los límites de seguridad, la lista de capacidades y las limitaciones conocidas, consulta [API.md](API.md).

## Documentación

- [API.md](API.md) (en chino): referencia de CLI, MCP y HTTP, lista de capacidades, sesiones y vigilancias, modelo de seguridad, MCP remoto/público y limitaciones conocidas.
- [docs/REFERENCE.md](docs/REFERENCE.md): todas las opciones y códigos de resultado de cada comando (generado desde el código).
- [docs/CHANGELOG.md](docs/CHANGELOG.md): historial completo de versiones ([中文](docs/CHANGELOG.zh-CN.md)).
- [docs/TASKS.md](docs/TASKS.md) · [docs/RELEASE-PROCESS.md](docs/RELEASE-PROCESS.md): lista de pruebas en dispositivo antes de publicar y controles de firma de la versión.

## Compilar desde el código fuente

Requiere JDK 21 y el SDK de Android (compileSdk 37):

```bash
echo "sdk.dir=/path/to/android-sdk" > local.properties
./gradlew :app:assembleRelease
```

Para incluir los canales integrados de Tailscale/ngrok (`tsbridge/`) y Cloudflare Tunnel (`cloudflared/`), ejecuta primero `./tsbridge/build.sh` y `./cloudflared/build.sh`. Consulta [`keystore.properties.example`](keystore.properties.example) para la firma local y [docs/RELEASE-PROCESS.md](docs/RELEASE-PROCESS.md) para el proceso de publicación.

## Licencia y agradecimientos

MIT. Los modelos OCR incluidos (`app/src/main/assets/vscreen-ocr/`) son de PaddleOCR (Apache-2.0). El detector opcional de iconos sin texto (`app/src/main/assets/vscreen-detector/model.onnx` y [agent-vscreen-models](https://github.com/kilolonion/agent-vscreen-models)) es un archivo de datos independiente con licencia AGPL-3.0, que solo se habilita con el consentimiento del usuario. La detección de voz en tiempo real usa [Silero VAD](https://github.com/snakers4/silero-vad) (`app/src/main/assets/vscreen-voice/`, MIT).

El control en tiempo real usa [WebRTC](https://webrtc.org) (BSD-3-Clause), empaquetado por [webrtc-sdk](https://github.com/webrtc-sdk/android) (MIT). El protocolo de Skydive se estudió a partir de los clientes abiertos [joyride-2.0](https://github.com/xy-byt/joyride-2.0), [Skydive-Android](https://github.com/Whom001x/Skydive-Android), [skyphone](https://github.com/qybaihe/skyphone), [skydive-linux-niri-dms](https://github.com/lihaoze123/skydive-linux-niri-dms), [freefall](https://github.com/colonelpanic8/freefall) y [ripcord](https://github.com/INotSleep/ripcord) (todos MIT).

Agradecimientos: [LINUX DO](https://linux.do) · [OpenMinis](https://github.com/OpenMinis)

<p align="center"><img src="docs/logo.svg" width="96" alt="Agent-VScreen"></p>

# Agent-VScreen

<p align="center">
  <a href="https://github.com/kilolonion/agent-vscreen/releases/latest"><img src="https://img.shields.io/github/v/release/kilolonion/agent-vscreen" alt="latest stable release"></a>
  <a href="LICENSE"><img src="https://img.shields.io/github/license/kilolonion/agent-vscreen" alt="license"></a>
  <img src="https://img.shields.io/badge/Android-11%2B-3DDC84?logo=android&logoColor=white" alt="Android 11+">
  <img src="https://img.shields.io/badge/Shizuku%20or%20root-supported-blue" alt="Shizuku or root">
  <img src="https://img.shields.io/badge/MCP-supported-8A2BE2" alt="MCP">
</p>

**Un écran secondaire sur votre téléphone Android, pour tous les agents d’IA, qu’ils s’exécutent sur le téléphone, sur un ordinateur ou dans le cloud.**

[中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [English](README.md) · [日本語](README.ja.md) · [한국어](README.ko.md) · [Español](README.es.md) · Français · [Português](README.pt-BR.md) · [Русский](README.ru.md) · [Bahasa Indonesia](README.id.md)

<sub>Vous avez besoin d’une autre langue ? [Ouvrez une issue](https://github.com/kilolonion/agent-vscreen/issues/new?title=Translation%20request%3A%20) pour nous le signaler. Nous pourrons l’ajouter dans une prochaine version.</sub>

<p align="center"><img src="docs/hero.en.gif" width="860" alt="Pendant que vous lisez une page web sur l’écran principal, l’agent ouvre Horloge sur son écran secondaire, saisit 10:00 et lance le minuteur"></p>
<p align="center"><sub>Vous poursuivez votre lecture pendant que l’agent règle le minuteur sur son écran secondaire (vidéo en accéléré).</sub></p>

Agent-VScreen ouvre et utilise d’autres applications sur un écran virtuel invisible. Vous pouvez ainsi continuer à utiliser votre écran principal sans interruption. Une petite fenêtre flottante vous montre ce que fait l’IA et vous permet de reprendre la main ou de l’arrêter à tout moment. Agent-VScreen fonctionne avec tous les modèles, via l’interface en ligne de commande `vscreen`, MCP ou directement en HTTP.

<!-- version:start -->
- Version sur `main` : 2.1.2-beta2 (versionCode 128) · [Dernier APK stable](https://github.com/kilolonion/agent-vscreen/releases/latest) · [Toutes les versions / bêtas](https://github.com/kilolonion/agent-vscreen/releases)
<!-- version:end -->
- Prérequis : Android 11 ou version ultérieure (arm64, version Android 14 ou ultérieure recommandée) · Nom du package : `com.kilon.agentvscreen` · Privilèges : [Shizuku](https://shizuku.rikka.app/) ou un fork compatible, ou Root

## Principales fonctionnalités

- **Exécution entièrement en arrière-plan** : sur un écran virtuel isolé, l’agent ouvre des applications, appuie sur les éléments à l’écran, effectue des balayages, saisit du texte, appuie sur des touches et vérifie le résultat de chaque étape, sans monopoliser adb ni le débogage sans fil.
- **Lecture de l’écran et chronologie** : Agent-VScreen combine les données de l’arborescence d’accessibilité en lecture seule avec la reconnaissance optique de caractères (OCR) sur le téléphone (PP-OCRv6 / ML Kit). Il signale les changements à l’écran et les fenêtres qui apparaissent brièvement entre deux interventions de l’agent. Il permet aussi d’agrandir une zone, de revoir un enregistrement, de recueillir des données page par page et d’effectuer des surveillances en arrière-plan.
- **Reprise en main et collaboration** : la couleur de la fenêtre flottante indique qui a la main. Un appui prolongé de 0,5 s suffit pour reprendre la main et un seul appui pour arrêter l’agent. L’agent peut vous demander de lui montrer un élément à l’écran (`ask`), enregistrer les étapes que vous lui montrez pour les reproduire (`teach`) ou vous passer la main sur l’écran principal pour saisir un mot de passe ou un code (`handoff`).
- **Autorisations par agent et confirmation renforcée** : chaque agent dispose de son propre jeton et d’un tableau d’autorisations à six lignes (Observation seule / Prudent / Simple / Complet). Vous pouvez bloquer l’accès à certaines applications ou le limiter à la lecture seule. Les paiements et les actions à haut risque nécessitent une confirmation sur le téléphone par authentification biométrique ou par code PIN.
- **Tous les agents et tous les modèles** : tout agent capable d’utiliser la ligne de commande, MCP ou HTTP peut se connecter. L’application elle-même ne fait appel à aucun modèle pour le compte des agents.
- **Commande en direct** (expérimental) : connectez-vous avec ChatGPT pour qu’OpenAI Skydive surveille l’écran secondaire via un flux vidéo et le pilote en direct. Vous pouvez lui donner des instructions par écrit ou à la voix et le corriger en cours de route. Cette fonctionnalité nécessite l’offre ChatGPT Pro (hors Espace économique européen, Royaume-Uni et Suisse) ou Business Premium. Elle repose sur une interface non publique qui peut cesser de fonctionner à tout moment. Les images de l’écran secondaire et votre voix ne sont transmises à OpenAI que pendant une session. Vous pouvez reprendre une conversation antérieure et vos agents peuvent confier des tâches entières à Skydive (`vscreen live`).

<p align="center"><img src="docs/control.en.png" width="860" alt="Faites un appui prolongé sur la fenêtre flottante pour reprendre la main, appuyez une fois pour rendre la main à l’agent et définissez ce que chaque agent peut faire"></p>

<p align="center"><img src="docs/app.en.png" width="860" alt="Les pages Maintenant, Connexion, Historique et Paramètres d’Agent-VScreen"></p>

## Démarrage rapide

<details>
<summary>Vidéo de prise en main en 2 minutes</summary>

<p align="center"><a href="docs/promo/tutorial.en.mp4?raw=true"><img src="docs/tutorial.en.png" width="760" alt="Vidéo de prise en main : accordez les autorisations, connectez votre agent, confiez-lui une première tâche, reprenez la main et consultez l’historique de ses actions"></a></p>
<p align="center"><sub>Vidéo de prise en main en 2 minutes (interface et commentaires en anglais) : <a href="docs/promo/tutorial.en.mp4?raw=true">Télécharger la vidéo au format MP4</a></sub></p>

</details>

### 1. Installation et configuration

1. Téléchargez et installez l’APK, puis ouvrez Agent-VScreen.
2. Dans **Configuration initiale**, choisissez comment accorder les autorisations :
   - **Shizuku / forks compatibles (par défaut)** : démarrez Shizuku (ou un fork compatible avec `API_V23`, comme Sui ou AXManager), puis appuyez sur **Autoriser Shizuku**. Relancez le service après chaque redémarrage du téléphone.
   - **Root** : si votre téléphone est rooté (ou si l’utilisation de la version officielle de Shizuku est restreinte sous Android 17 ou version ultérieure), appuyez sur **Passer à Root (sans Shizuku)**, puis approuvez la demande.
3. Appuyez sur **Activer automatiquement** pour autoriser l’affichage par-dessus les autres applications, les notifications et l’accès en lecture seule aux données d’accessibilité, et pour exclure l’application de l’optimisation de la batterie. Si votre téléphone utilise une ROM constructeur (Honor, Huawei, Xiaomi, OPPO, vivo), autorisez également le démarrage automatique et l’activité en arrière-plan.

<a id="verify-a-downloaded-apk"></a>
<details>
<summary>Vérification de la signature d’un APK téléchargé</summary>

Avant l’installation, vérifiez la signature avec [`apksigner`](https://developer.android.com/tools/apksigner), fourni avec Android SDK Build Tools, puis comparez l’empreinte SHA-256 du certificat à celle du certificat de publication officiel (`CN=Agent-VScreen`) :

```sh
apksigner verify --print-certs downloaded.apk
```

`56:B1:48:24:54:9E:69:80:17:EB:A9:07:CB:C3:34:7E:E3:A4:BA:30:90:7E:FB:D6:06:8E:A5:1F:F4:49:57:56`

`apksigner` affiche l’empreinte en minuscules, sans deux-points. Comparez bien l’empreinte du certificat, et non la somme de contrôle du fichier APK. Si les empreintes diffèrent, n’installez pas l’APK.

</details>

### 2. Connexion d’un agent

Ouvrez **Connexion › Connecter un nouvel agent**, indiquez où s’exécute l’agent et choisissez son mode de connexion. Appuyez ensuite sur **Copier le message de configuration** et envoyez-le tel quel à l’agent. Par défaut, les nouveaux jetons n’expirent pas. Vous pouvez limiter leur durée de validité à 30 jours, 7 jours ou 1 jour. Pour la ligne de commande, HTTP et Operit, vous pouvez aussi choisir un **code de configuration à usage unique valable 10 minutes (`avc_...`)**. Le jeton ne figure alors ni dans l’historique des conversations ni dans celui des commandes. Les identifiants copiés sont marqués `IS_SENSITIVE` pour masquer leur aperçu dans le presse-papiers.

<p align="center"><img src="docs/connect.en.png" width="860" alt="Les agents qui s’exécutent sur le téléphone, sur un ordinateur ou dans le cloud se connectent à Agent-VScreen et disposent ainsi de leur propre écran secondaire, distinct de votre écran principal"></p>
<p align="center"><sub>La même commande d’installation permet de connecter Minis, Eta, RikkaHub et Muse.</sub></p>

| Mode | Modes de connexion | Notes |
|---|---|---|
| **Local** (par défaut) | Ligne de commande `vscreen` / MCP / HTTP / [Operit ToolPkg](integrations/operit/) | Écoute uniquement sur `127.0.0.1:18765`. Le service est inaccessible depuis un autre appareil. |
| **Accès distant privé** | Tailscale intégré (recommandé, compatible avec Headscale) / application Tailscale / EasyTier / réseau local / SSH | Accès limité au réseau privé tailnet. Par défaut, les requêtes à distance doivent être signées si vous n’utilisez pas Tailscale intégré. |
| **Accès public à MCP depuis le cloud** (désactivé par défaut) | Tailscale Funnel / Cloudflare Tunnel / ngrok + OAuth 2.1 | Une carte d’association affiche le code d’association et l’adresse source sur le téléphone. La confirmation se fait par authentification biométrique ou par code PIN. `system` n’est jamais accessible. L’accès se désactive automatiquement après 24 h sans requête authentifiée. |

Pour une description complète du protocole, des limites de sécurité, des fonctionnalités disponibles et des limitations connues, consultez [API.md](API.md).

## Documentation

- [API.md](API.md) (en chinois) : documentation de référence de la ligne de commande, de MCP et de HTTP, liste des fonctionnalités, sessions, surveillances, modèle de sécurité, accès distant et public à MCP et limitations connues.
- [docs/REFERENCE.md](docs/REFERENCE.md) : liste de toutes les options de commande et de tous les codes de résultat, générée à partir du code source.
- [docs/CHANGELOG.md](docs/CHANGELOG.md) : historique complet des versions ([en chinois](docs/CHANGELOG.zh-CN.md)).
- [docs/TASKS.md](docs/TASKS.md) · [docs/RELEASE-PROCESS.md](docs/RELEASE-PROCESS.md) : liste des tests à effectuer sur appareil avant publication et contrôles requis pour la signature des versions à publier.

## Compilation à partir du code source

La compilation nécessite le JDK 21 et le SDK Android (compileSdk 37) :

```bash
echo "sdk.dir=/path/to/android-sdk" > local.properties
./gradlew :app:assembleRelease
```

Pour inclure les modes de connexion intégrés Tailscale/ngrok (`tsbridge/`) et Cloudflare Tunnel (`cloudflared/`), exécutez d’abord `./tsbridge/build.sh` et `./cloudflared/build.sh`. Consultez [`keystore.properties.example`](keystore.properties.example) pour configurer la signature locale et [docs/RELEASE-PROCESS.md](docs/RELEASE-PROCESS.md) pour connaître le processus de publication.

## Licence et remerciements

Licence MIT. Les modèles OCR intégrés (`app/src/main/assets/vscreen-ocr/`) proviennent de PaddleOCR (Apache-2.0). Le modèle facultatif de détection des icônes sans texte (`app/src/main/assets/vscreen-detector/model.onnx` et [agent-vscreen-models](https://github.com/kilolonion/agent-vscreen-models)) est un fichier de données distinct sous licence AGPL-3.0. Il n’est activé qu’avec le consentement de l’utilisateur. La détection de la parole en temps réel utilise [Silero VAD](https://github.com/snakers4/silero-vad) (`app/src/main/assets/vscreen-voice/`, MIT).

La commande en direct utilise [WebRTC](https://webrtc.org) (BSD-3-Clause) dans la version distribuée par [webrtc-sdk](https://github.com/webrtc-sdk/android) (MIT). Le fonctionnement du protocole Skydive a été étudié à partir des clients open source [joyride-2.0](https://github.com/xy-byt/joyride-2.0), [Skydive-Android](https://github.com/Whom001x/Skydive-Android), [skyphone](https://github.com/qybaihe/skyphone), [skydive-linux-niri-dms](https://github.com/lihaoze123/skydive-linux-niri-dms), [freefall](https://github.com/colonelpanic8/freefall) et [ripcord](https://github.com/INotSleep/ripcord) (tous sous licence MIT).

Remerciements : [LINUX DO](https://linux.do) · [OpenMinis](https://github.com/OpenMinis)

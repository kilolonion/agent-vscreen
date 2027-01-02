<p align="center"><img src="docs/logo.svg" width="96" alt="Agent-VScreen"></p>

# Agent-VScreen

<p align="center">
  <a href="https://github.com/kilolonion/agent-vscreen/releases/latest"><img src="https://img.shields.io/github/v/release/kilolonion/agent-vscreen" alt="latest stable release"></a>
  <a href="LICENSE"><img src="https://img.shields.io/github/license/kilolonion/agent-vscreen" alt="license"></a>
  <img src="https://img.shields.io/badge/Android-11%2B-3DDC84?logo=android&logoColor=white" alt="Android 11+">
  <img src="https://img.shields.io/badge/Shizuku%20or%20root-supported-blue" alt="Shizuku or root">
  <img src="https://img.shields.io/badge/MCP-supported-8A2BE2" alt="MCP">
</p>

**Android 手機上的副螢幕，手機、電腦或雲端的 AI agent 都能用。**

[中文](README.zh-CN.md) · 繁體中文 · [English](README.md) · [日本語](README.ja.md) · [한국어](README.ko.md) · [Español](README.es.md) · [Français](README.fr.md) · [Português](README.pt-BR.md) · [Русский](README.ru.md) · [Bahasa Indonesia](README.id.md)

<sub>需要其他語言嗎？[開個 issue](https://github.com/kilolonion/agent-vscreen/issues/new?title=Translation%20request%3A%20) 告訴我們，我們可以在後續版本加入。</sub>

<p align="center"><img src="docs/hero.gif" width="860" alt="你在主螢幕上瀏覽網頁的同時，agent 在自己的副螢幕上開啟時鐘、輸入 10:00 並啟動計時器"></p>
<p align="center"><sub>你繼續瀏覽網頁，agent 在副螢幕上設定計時器（畫面已加速）。</sub></p>

Agent-VScreen 在看不見的虛擬螢幕上開啟並操作其他應用程式，不影響你使用主螢幕。透過小型浮動視窗，你可以看到 AI 正在做什麼，隨時接管或讓它停止。不限模型，支援 `vscreen` CLI、MCP，也能直接透過 HTTP 操作。

<!-- version:start -->
- `main` 分支版本：2.1.2-beta2（versionCode 128） · [最新正式版 APK](https://github.com/kilolonion/agent-vscreen/releases/latest) · [所有版本 / 測試版](https://github.com/kilolonion/agent-vscreen/releases)
<!-- version:end -->
- 系統需求：Android 11 以上（arm64，建議使用 Android 14 以上版本） · 套件名稱 `com.kilon.agentvscreen` · 權限來源：[Shizuku](https://shizuku.rikka.app/) / 相容分支或 Root

## 主要功能

- **在背景獨立操作**：在隔離的虛擬螢幕上開啟應用程式、點按、滑動、輸入文字、按下按鍵，並逐步核對結果，不佔用 adb 或無線偵錯。
- **畫面辨識與時間軸**：結合唯讀無障礙服務與裝置端 OCR（PP-OCRv6 / ML Kit），回報兩次操作之間的畫面變化和短暫出現的彈出視窗，支援區域放大、重播、逐頁擷取及背景監看。
- **隨時接管與協作**：浮動視窗以顏色標示目前由誰掌控螢幕，長按 0.5 秒即可接管，點按一下即可停止。agent 可以請你指出操作位置（`ask`）、錄下你的示範（`teach`），或將輸入密碼、驗證碼等步驟交給你在主螢幕上完成（`handoff`）。
- **個別設定 agent 權限與身分驗證**：每個 agent 都有專屬的 token 和 6 列權限表（僅檢視 / 謹慎 / 輕鬆 / 完全）。各應用程式可設為禁止存取或唯讀，付款或執行高風險操作時，須在手機上透過生物辨識或 PIN 碼確認。
- **不限 agent 或模型**：任何支援 CLI、MCP 或 HTTP 的 agent 都能連線，應用程式本身不會代為呼叫模型。
- **即時操控**（實驗性功能）：使用 ChatGPT 登入，讓 OpenAI Skydive 透過即時影像觀看並操作副螢幕。你可以用文字或語音下達指示，也能在操作過程中隨時更正。需要 ChatGPT Pro（歐洲經濟區、英國及瑞士除外）或 Business Premium。這項功能使用未公開的介面，隨時可能失效。只有在 Skydive 對話進行期間，副螢幕畫面和你的語音才會傳送至 OpenAI。你可以接續先前的對話，agent 也能將整項工作交給 Skydive（`vscreen live`）。

<p align="center"><img src="docs/control.png" width="860" alt="長按浮動視窗即可接管副螢幕，點按一下即可交還給 agent，也能設定每個 agent 可以執行的操作"></p>

<p align="center"><img src="docs/app.png" width="860" alt="Agent-VScreen 的「現在」、「連線」、「紀錄」和「設定」頁面"></p>

## 快速入門

<details>
<summary>2 分鐘入門教學影片</summary>

<p align="center"><a href="docs/promo/tutorial.zh.mp4?raw=true"><img src="docs/tutorial.zh.png" width="760" alt="入門教學影片：授權、連線 agent、交給它第一項工作、接管副螢幕、回顧操作紀錄"></a></p>
<p align="center"><sub>2 分鐘入門教學影片（中文配音）：<a href="docs/promo/tutorial.zh.mp4?raw=true">下載 MP4</a></sub></p>

</details>

### 1. 安裝與首次設定

1. 下載並安裝 APK，然後開啟 Agent-VScreen。
2. 在 **首次設定** 中選擇一種權限來源：
   - **Shizuku / 相容分支（預設）**：先啟動 Shizuku（或 Sui、AXManager 等相容於 `API_V23` 的分支），再點按 **授權 Shizuku**。每次手機重新開機後，都要重新啟動提供權限的服務。
   - **Root**：如果手機已取得 Root 權限（或在 Android 17 以上版本使用官方版 Shizuku 時受到限制），請點按 **改用 Root（不需 Shizuku）**，並在提示出現時核准授權要求。
3. 點按 **自動開啟**，授予在其他應用程式上層顯示、傳送通知及唯讀無障礙服務所需的權限，並設定為不受電池最佳化限制。若使用廠商自訂的 ROM（Honor、Huawei、Xiaomi、OPPO、vivo），還需允許自動啟動及背景活動。

<a id="verify-a-downloaded-apk"></a>
<details>
<summary>驗證下載的 APK 簽章</summary>

安裝前，請使用 Android SDK Build Tools 隨附的 [`apksigner`](https://developer.android.com/tools/apksigner) 驗證簽章，並核對官方發行憑證（`CN=Agent-VScreen`）的 SHA-256 指紋：

```sh
apksigner verify --print-certs downloaded.apk
```

`56:B1:48:24:54:9E:69:80:17:EB:A9:07:CB:C3:34:7E:E3:A4:BA:30:90:7E:FB:D6:06:8E:A5:1F:F4:49:57:56`

`apksigner` 輸出的指紋以小寫顯示，不含冒號。請核對憑證指紋，而非 APK 檔案的總和檢查碼。若指紋不符，請勿安裝。

</details>

### 2. 連線 agent

開啟 **連線 › 連線新的 agent**，選擇 agent 的執行位置和連線方式，再點按 **複製連線訊息**，將訊息原樣傳給 agent。新的 token 預設永久有效，也可將有效期設為 30 天、7 天或 1 天。使用 CLI、HTTP 或 Operit 時，還可選用 **10 分鐘內有效的一次性配對碼（`avc_...`）**，避免 token 留在聊天紀錄或 shell 指令歷史紀錄中。複製的憑證會標記為 `IS_SENSITIVE`，以隱藏剪貼簿預覽。

<p align="center"><img src="docs/connect.png" width="860" alt="手機、電腦或雲端的 agent 連線至 Agent-VScreen 後，就能在你的主螢幕之外使用專屬的副螢幕"></p>
<p align="center"><sub>Minis、Eta、RikkaHub 和 Muse 都能使用同一個安裝指令連線。</sub></p>

| 模式 | 連線方式 | 說明 |
|---|---|---|
| **本機**（預設） | `vscreen` CLI / MCP / HTTP / [Operit ToolPkg](integrations/operit/) | 僅在 `127.0.0.1:18765` 監聽，其他裝置無法連線 |
| **私人遠端連線** | 內建 Tailscale（建議使用，支援 Headscale）/ Tailscale 應用程式 / EasyTier / 區域網路 / SSH | 僅限私人 tailnet 內的裝置連線。若未使用內建 Tailscale，遠端要求預設須附簽章 |
| **雲端公開 MCP**（預設關閉） | Tailscale Funnel / Cloudflare Tunnel / ngrok + OAuth 2.1 | 手機會顯示配對卡片（列出配對碼與來源位址，須透過生物辨識或 PIN 碼確認）。一律不開放 `system`。若連續 24 小時未收到通過驗證的要求，就會自動關閉 |

完整的通訊協定、安全界線、功能清單與已知限制，請參閱 [API.md](API.md)。

## 文件

- [API.md](API.md)（中文）：CLI、MCP 和 HTTP 參考資料、功能清單、工作階段、監看、安全模型、遠端與公開 MCP，以及已知限制。
- [docs/REFERENCE.md](docs/REFERENCE.md)：所有指令選項與結果代碼（由原始碼自動產生）。
- [docs/CHANGELOG.md](docs/CHANGELOG.md)：完整的版本更新紀錄（[中文](docs/CHANGELOG.zh-CN.md)）。
- [docs/TASKS.md](docs/TASKS.md) · [docs/RELEASE-PROCESS.md](docs/RELEASE-PROCESS.md)：發行前的實機測試檢查清單與發行簽章的必要檢查項目。

## 從原始碼建置

需要 JDK 21 和 Android SDK（compileSdk 37）：

```bash
echo "sdk.dir=/path/to/android-sdk" > local.properties
./gradlew :app:assembleRelease
```

如需一併封裝內建的 Tailscale/ngrok（`tsbridge/`）和 Cloudflare Tunnel（`cloudflared/`）通道，請先執行 `./tsbridge/build.sh` 和 `./cloudflared/build.sh`。本機簽章設定請參閱 [`keystore.properties.example`](keystore.properties.example)，發行流程請參閱 [docs/RELEASE-PROCESS.md](docs/RELEASE-PROCESS.md)。

## 授權條款與致謝

採用 MIT 授權條款。內建 OCR 模型（`app/src/main/assets/vscreen-ocr/`）來自 PaddleOCR（Apache-2.0）。可選用的無文字圖示偵測模型（`app/src/main/assets/vscreen-detector/model.onnx` 和 [agent-vscreen-models](https://github.com/kilolonion/agent-vscreen-models)）是獨立的資料檔，採用 AGPL-3.0 授權條款，僅在使用者同意後才會啟用。即時語音的人聲偵測使用 [Silero VAD](https://github.com/snakers4/silero-vad)（`app/src/main/assets/vscreen-voice/`，MIT）。

即時操控使用由 [webrtc-sdk](https://github.com/webrtc-sdk/android)（MIT）封裝的 [WebRTC](https://webrtc.org)（BSD-3-Clause）。Skydive 通訊協定的實作參考了以下開放原始碼用戶端：[joyride-2.0](https://github.com/xy-byt/joyride-2.0)、[Skydive-Android](https://github.com/Whom001x/Skydive-Android)、[skyphone](https://github.com/qybaihe/skyphone)、[skydive-linux-niri-dms](https://github.com/lihaoze123/skydive-linux-niri-dms)、[freefall](https://github.com/colonelpanic8/freefall) 和 [ripcord](https://github.com/INotSleep/ripcord)（皆採用 MIT 授權條款）。

致謝：[LINUX DO](https://linux.do) · [OpenMinis](https://github.com/OpenMinis)

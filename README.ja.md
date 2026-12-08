<p align="center"><img src="docs/logo.svg" width="96" alt="Agent-VScreen"></p>

# Agent-VScreen

<p align="center">
  <a href="https://github.com/kilolonion/agent-vscreen/releases/latest"><img src="https://img.shields.io/github/v/release/kilolonion/agent-vscreen" alt="最新の正式版"></a>
  <a href="LICENSE"><img src="https://img.shields.io/github/license/kilolonion/agent-vscreen" alt="license"></a>
  <img src="https://img.shields.io/badge/Android-11%2B-3DDC84?logo=android&logoColor=white" alt="Android 11+">
  <img src="https://img.shields.io/badge/Shizuku%20or%20root-supported-blue" alt="Shizuku or root">
  <img src="https://img.shields.io/badge/MCP-supported-8A2BE2" alt="MCP">
</p>

**Android 端末の「バックグラウンド画面」を、端末上・パソコン・クラウドのどこにある AI エージェントからも使えるようにします。**

[中文](README.zh-CN.md) · [English](README.md) · 日本語

Agent-VScreen は見えない仮想ディスプレイ上でほかのアプリを開いて操作するため、メイン画面はそのまま使い続けられます。画面に表示されるのは小さなフローティングウィンドウだけで、AI が何をしているかを確認でき、いつでも操作を引き継いだり止めたりできます。特定のモデルやクライアントに依存せず、コマンドライン `vscreen`、MCP、HTTP に対応しています。

<!-- version:start -->
- `main` ブランチのバージョン：2.0.4-beta1（versionCode 87） · [最新の正式版 APK](https://github.com/kilolonion/agent-vscreen/releases/latest) · [すべてのリリース / ベータ版](https://github.com/kilolonion/agent-vscreen/releases)
<!-- version:end -->
- 動作環境：Android 11+（arm64、Android 14+ 推奨） · パッケージ名 `com.kilon.agentvscreen` · 特権：[Shizuku](https://shizuku.rikka.app/) / 互換フォーク、または Root

<p align="center"><img src="docs/demo.gif" width="760" alt="ユーザーがメイン画面でウェブページをスクロールしている間に、エージェントがバックグラウンド画面で時計アプリを開いて10分のタイマーを開始し、フローティングウィンドウにその様子がリアルタイムで表示される"></p>
<p align="center"><sub>Chrome でページを読み続けている間に、エージェントがバックグラウンド画面で時計アプリを開いて10分のタイマーを開始します（待ち時間は6倍速）。</sub></p>

<p align="center"><img src="docs/app.en.png" width="760" alt="Agent-VScreen の現在・接続・記録・設定の各画面"></p>

<details>
<summary>そのほかのデモ、複数エージェントの接続例、2分のスタートガイド動画</summary>

<p align="center"><a href="docs/promo/tutorial.en.mp4?raw=true"><img src="docs/tutorial.en.png" width="760" alt="スタートガイド動画：権限の付与、エージェントの接続、最初の作業の依頼、操作の引き継ぎ、記録の確認"></a></p>
<p align="center"><sub>2分のスタートガイド動画（英語の画面とナレーション）：<a href="docs/promo/tutorial.en.mp4?raw=true">MP4 をダウンロード</a></sub></p>

<p align="center"><img src="docs/takeover.gif" width="760" alt="ユーザーがフローティングウィンドウを長押ししてバックグラウンド画面の操作を引き継ぎ、スクロールやタップをしたあとエージェントに戻すと、エージェントが作業を続ける"></p>
<p align="center"><sub>いつでも引き継げます。フローティングウィンドウを長押しするとバックグラウンド画面を自分で操作でき、終わったらエージェントに戻せます。<a href="docs/promo/takeover.mp4?raw=true">MP4 をダウンロード</a></sub></p>

<p align="center"><img src="docs/agents.png" width="860" alt="Minis、Eta、RikkaHub、Muse の4つのエージェントが vscreen を通じてバックグラウンド画面でフォーラムアプリを操作している"></p>
<p align="center"><sub>同じインストールコマンド1つで、Minis、Eta、RikkaHub、Muse の4つの Android エージェントがバックグラウンド画面に接続して操作できます。</sub></p>

<p align="center"><img src="docs/tour.gif" width="760" alt="アプリの現在・接続・記録・設定タブを順に表示"></p>
<p align="center"><sub>アプリの画面紹介（<a href="docs/promo/tour.mp4?raw=true">MP4 をダウンロード</a> · <a href="docs/promo/background.mp4?raw=true">バックグラウンド動作デモ MP4</a> · <a href="docs/promo/mix.mp4?raw=true">34秒のダイジェスト版</a>）。音楽：“Wallpaper” Kevin MacLeod（incompetech.com）、<a href="https://creativecommons.org/licenses/by/4.0/">CC BY 4.0</a>。</sub></p>

</details>

## 主な特長

- **本当のバックグラウンド操作**：独立した仮想ディスプレイ上でアプリを開き、タップ、スワイプ、文字入力、キー操作、画面変化の待機を行い、各ステップの結果を確認します。adb やワイヤレスデバッグは使いません。
- **画面をしっかり把握**：読み取り専用のユーザー補助とオフライン OCR（PP-OCRv6 / ML Kit）を組み合わせ、操作の合間に起きた画面の変化や一瞬だけ出たポップアップを時系列で報告します。部分拡大、録画の再生、ページ送りでの収集、条件付きの監視にも対応しています。
- **人がいつでも介入できる**：フローティングウィンドウの枠の色で今だれが画面を操作しているかがわかり、0.5秒の長押しで引き継ぎ、ワンタップで停止できます。ユーザーへの質問（`ask`）、手本を記録して再現できる手順にする機能（`teach`）、パスワードや認証コードの入力をメイン画面に任せる機能（`handoff`）もあります。
- **エージェントごとの権限と厳格な確認**：エージェントごとに専用のトークンと6行の権限表（見るだけ / 安定 / かんたん / フル）を持ち、アプリごとに操作禁止や読み取り専用を設定できます。支払いやリスクの高い操作は端末上の生体認証 / PIN で承認しないと実行されません。
- **どのエージェント・モデルでも**：端末側では AI モデルを一切動かしません。CLI、MCP、HTTP のいずれかに対応していれば、どのエージェントでも接続できます。

## はじめかた

### 1. インストールと初期設定

1. APK をダウンロードしてインストールし、Agent-VScreen を開きます。
2. **初期設定** で権限の取得方法を1つ選びます。
   - **Shizuku / 互換フォーク（既定）**：Shizuku（または Sui、AXManager などの `API_V23` 互換フォーク）を起動してから **許可** をタップします。端末を再起動するたびにサービスを起動し直してください。
   - **Root**：root 化した端末（または Android 17+ で公式 Shizuku が制限されている場合）では **代わりに Root を使う（Shizuku 不要）** をタップして許可します。Shizuku のインストールは不要です。
3. **オンにする** をタップして、フローティングウィンドウ、通知、読み取り専用のユーザー補助、バッテリー最適化の除外を設定します。メーカー独自の ROM（Honor、Huawei、Xiaomi、OPPO、vivo など）では、自動起動とバックグラウンド動作も許可してください。

<a id="ダウンロードした-apk-の検証"></a>
<details>
<summary>ダウンロードした APK の署名を検証する</summary>

インストール前に、Android SDK Build Tools に含まれる [`apksigner`](https://developer.android.com/tools/apksigner) で検証し、公式リリース証明書（`CN=Agent-VScreen`）の SHA-256 フィンガープリントと照合できます。

```sh
apksigner verify --print-certs downloaded.apk
```

`56:B1:48:24:54:9E:69:80:17:EB:A9:07:CB:C3:34:7E:E3:A4:BA:30:90:7E:FB:D6:06:8E:A5:1F:F4:49:57:56`

`apksigner` はフィンガープリントを小文字・コロンなしで表示します。APK ファイルのハッシュではなく証明書のフィンガープリントを照合し、一致しない場合はインストールしないでください。

</details>

### 2. エージェントを接続する

**接続 › 新しいエージェントを接続** を開き、ウィザードに沿ってエージェントの実行場所と接続方法を選んだら、**接続メッセージをコピー** をタップしてそのままエージェントに送ります。新しいトークンは既定で無期限ですが、30日・7日・1日も選べます。CLI、HTTP、Operit では **10分間有効な1回限りの接続コード（`avc_...`）** も選べ、トークンがチャット履歴やシェル履歴に残りません。コピーした認証情報には `IS_SENSITIVE` が付き、クリップボードのプレビューに表示されません。

| 接続先 | 接続方法 | 説明 |
|---|---|---|
| **この端末**（既定） | `vscreen` CLI / MCP / HTTP / [Operit ToolPkg](integrations/operit/) | `127.0.0.1:18765` でのみ待ち受け、端末の外からは接続できません |
| **プライベートなリモート** | 内蔵 Tailscale（推奨、Headscale 対応）/ Tailscale アプリ / SSH | 自分の tailnet 内の端末のみ。内蔵以外の方法では、既定でリクエストの署名が必要です |
| **クラウド（公開 MCP）**（試験的、既定でオフ） | Tailscale Funnel / Cloudflare Tunnel / ngrok + OAuth 2.1 | 端末にペアリング確認カード（ペアリングコードと接続元アドレスを表示、生体認証 / PIN で承認）が出ます。`system` は公開されません。認証済みのリクエストが24時間ないと自動で閉じます |

接続プロトコルの詳細、セキュリティの境界、機能一覧、既知の制限は [API.md](API.md) を参照してください。

## ドキュメント

- [API.md](API.md)（中国語）：CLI、MCP、HTTP のリファレンス、機能一覧、セッションと監視、セキュリティモデル、リモート / 公開 MCP、既知の制限。
- [docs/REFERENCE.md](docs/REFERENCE.md)：すべてのコマンドオプションと結果コード（ソースから生成）。
- [docs/CHANGELOG.md](docs/CHANGELOG.md)：リリース履歴（英語、[中文](docs/CHANGELOG.zh-CN.md)）。
- [docs/TASKS.md](docs/TASKS.md) · [docs/RELEASE-PROCESS.md](docs/RELEASE-PROCESS.md)：リリース前の実機テスト項目とリリース署名のチェック。

## ソースからビルドする

JDK 21 と Android SDK（compileSdk 37）が必要です。

```bash
echo "sdk.dir=/path/to/android-sdk" > local.properties
./gradlew :app:assembleRelease
```

内蔵の Tailscale/ngrok（`tsbridge/`）と Cloudflare Tunnel（`cloudflared/`）の接続方法を同梱するには、先に `./tsbridge/build.sh` と `./cloudflared/build.sh` を実行してください。ローカルでの署名設定は [`keystore.properties.example`](keystore.properties.example)、リリースの流れは [docs/RELEASE-PROCESS.md](docs/RELEASE-PROCESS.md) を参照してください。

## ライセンスと謝辞

MIT。同梱の OCR モデル（`app/src/main/assets/vscreen-ocr/`）は PaddleOCR（Apache-2.0）のものです。オプションのアイコン検出モデル（`app/src/main/assets/vscreen-detector/model.onnx` と [agent-vscreen-models](https://github.com/kilolonion/agent-vscreen-models)）は独立した AGPL-3.0 のデータファイルで、ユーザーが同意した場合にのみ有効になります。

謝辞：[LINUX DO](https://linux.do) · [OpenMinis](https://github.com/OpenMinis)

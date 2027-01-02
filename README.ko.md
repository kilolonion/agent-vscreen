<p align="center"><img src="docs/logo.svg" width="96" alt="Agent-VScreen"></p>

# Agent-VScreen

<p align="center">
  <a href="https://github.com/kilolonion/agent-vscreen/releases/latest"><img src="https://img.shields.io/github/v/release/kilolonion/agent-vscreen" alt="latest stable release"></a>
  <a href="LICENSE"><img src="https://img.shields.io/github/license/kilolonion/agent-vscreen" alt="license"></a>
  <img src="https://img.shields.io/badge/Android-11%2B-3DDC84?logo=android&logoColor=white" alt="Android 11+">
  <img src="https://img.shields.io/badge/Shizuku%20or%20root-supported-blue" alt="Shizuku or root">
  <img src="https://img.shields.io/badge/MCP-supported-8A2BE2" alt="MCP">
</p>

**휴대전화, 컴퓨터, 클라우드에서 실행되는 모든 AI 에이전트가 사용할 수 있는 Android 휴대전화의 백그라운드 화면입니다.**

[中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [English](README.md) · [日本語](README.ja.md) · 한국어 · [Español](README.es.md) · [Français](README.fr.md) · [Português](README.pt-BR.md) · [Русский](README.ru.md) · [Bahasa Indonesia](README.id.md)

<sub>다른 언어가 필요하십니까? [이슈를 등록](https://github.com/kilolonion/agent-vscreen/issues/new?title=Translation%20request%3A%20)해 주시면 이후 버전에서 추가할 수 있습니다.</sub>

<p align="center"><img src="docs/hero.en.gif" width="860" alt="사용자가 메인 화면에서 웹페이지를 읽는 동안 에이전트가 백그라운드 화면에서 시계 앱을 열고 10:00을 입력한 뒤 타이머를 시작하는 모습"></p>
<p align="center"><sub>사용자가 웹페이지를 계속 읽는 동안 에이전트는 백그라운드 화면에서 타이머를 설정합니다(배속 재생).</sub></p>

Agent-VScreen은 보이지 않는 가상 화면에서 다른 앱을 열고 조작하므로 메인 화면을 그대로 사용할 수 있습니다. 작은 플로팅 창에서 AI가 하는 일을 확인하고 언제든지 제어권을 가져오거나 작업을 중지할 수 있습니다. AI 모델에 관계없이 `vscreen` CLI, MCP 또는 일반 HTTP로 사용할 수 있습니다.

<!-- version:start -->
- `main` 브랜치 버전: 2.1.2-beta2 (versionCode 128) · [최신 정식 버전 APK](https://github.com/kilolonion/agent-vscreen/releases/latest) · [모든 릴리스 / 베타](https://github.com/kilolonion/agent-vscreen/releases)
<!-- version:end -->
- 요구 사항: Android 11 이상(arm64, Android 14 이상 권장) · 패키지 이름: `com.kilon.agentvscreen` · 필요 권한: [Shizuku](https://shizuku.rikka.app/) / 호환 포크 또는 Root

## 주요 기능

- **독립적인 백그라운드 실행**: 별도의 가상 화면에서 앱 열기, 탭, 스와이프, 텍스트 입력, 키 누르기 등을 수행하고 단계마다 결과를 확인합니다. adb나 무선 디버깅을 독점하지 않습니다.
- **화면 인식 및 변경 내역**: 읽기 전용 접근성 트리와 기기 내 OCR(PP-OCRv6 / ML Kit)을 함께 사용해 에이전트가 작업하는 사이에 일어난 화면 변화와 잠깐 나타났다 사라진 팝업을 시간순으로 알려 줍니다. 화면 일부 확대, 녹화 영상 다시 보기, 페이지별 데이터 수집, 백그라운드 모니터링을 지원합니다.
- **사용자 제어 및 협업**: 플로팅 창의 색으로 현재 누가 화면을 제어하는지 알 수 있습니다. 0.5초간 길게 누르면 제어권을 가져오고 한 번 탭하면 작업을 중지할 수 있습니다. 에이전트가 사용자에게 화면에서 위치를 짚어 달라고 요청하거나(`ask`), 사용자가 직접 조작하는 과정을 녹화해 에이전트에게 가르치거나(`teach`), 비밀번호나 코드를 입력할 때 메인 화면으로 전환할 수 있습니다(`handoff`).
- **에이전트별 권한 및 본인 확인**: 에이전트마다 별도의 토큰과 6개 항목으로 구성된 권한표(보기 전용 / 신중 / 간편 / 전체)가 있습니다. 앱별로 접근을 차단하거나 읽기 전용으로 설정할 수 있습니다. 결제나 위험도가 높은 작업은 휴대전화에서 생체 인식 또는 PIN으로 본인 확인을 거쳐야 합니다.
- **에이전트 및 모델 제한 없음**: CLI, MCP 또는 HTTP를 지원하는 에이전트라면 모두 연결할 수 있습니다. 앱이 에이전트를 대신해 AI 모델을 호출하지 않습니다.
- **실시간 제어**(실험실 기능): ChatGPT로 로그인하면 OpenAI Skydive가 백그라운드 화면을 영상으로 보면서 실시간으로 조작합니다. 텍스트나 음성으로 지시하고 작업 중에도 바로잡을 수 있습니다. ChatGPT Pro(유럽 경제 지역, 영국, 스위스 제외) 또는 Business Premium이 필요합니다. 비공개 인터페이스를 사용하므로 언제든지 작동이 중지될 수 있습니다. 백그라운드 화면과 사용자 음성은 세션이 진행되는 동안에만 OpenAI로 전송됩니다. 이전 대화를 이어 가거나 에이전트가 Skydive에 작업 전체를 맡길 수도 있습니다(`vscreen live`).

<p align="center"><img src="docs/control.en.png" width="860" alt="플로팅 창을 길게 눌러 제어권을 가져오고 한 번 탭해 에이전트에게 돌려주는 방법과 에이전트별 작업 권한 설정"></p>

<p align="center"><img src="docs/app.en.png" width="860" alt="Agent-VScreen의 지금, 연결, 기록, 설정 페이지"></p>

## 빠른 시작

<details>
<summary>2분 만에 익히는 기본 사용법 동영상</summary>

<p align="center"><a href="docs/promo/tutorial.en.mp4?raw=true"><img src="docs/tutorial.en.png" width="760" alt="기본 사용법 동영상: 권한 허용, 에이전트 연결, 첫 작업 맡기기, 제어권 가져오기, 작업 기록 확인"></a></p>
<p align="center"><sub>2분 만에 익히는 기본 사용법 동영상(영어 UI 및 음성 해설) · <a href="docs/promo/tutorial.en.mp4?raw=true">MP4 다운로드</a></sub></p>

</details>

### 1. 설치 및 초기 설정

1. APK를 다운로드해 설치한 후 Agent-VScreen을 여세요.
2. **초기 설정**에서 권한을 얻을 방법을 하나 선택하세요.
   - **Shizuku / 호환 포크(기본값)**: Shizuku 또는 Sui, AXManager 등 `API_V23` 호환 포크를 실행한 후 **Shizuku 권한 허용**을 탭하세요. 휴대전화를 재부팅할 때마다 해당 서비스를 다시 시작해야 합니다.
   - **Root**: 휴대전화가 루팅되어 있거나 Android 17 이상에서 공식 Shizuku 사용이 제한되는 경우 **Root로 전환(Shizuku 불필요)**을 탭하고 권한 요청을 승인하세요.
3. **자동으로 켜기**를 탭해 다른 앱 위에 표시, 알림, 읽기 전용 접근성 권한을 허용하고 앱을 배터리 최적화 대상에서 제외하세요. 제조사별 ROM(Honor, Huawei, Xiaomi, OPPO, vivo)에서는 자동 시작과 백그라운드 활동도 허용하세요.

<a id="verify-a-downloaded-apk"></a>
<details>
<summary>다운로드한 APK의 서명 확인</summary>

설치하기 전에 Android SDK Build Tools에 포함된 [`apksigner`](https://developer.android.com/tools/apksigner)로 APK 서명을 검증하고 인증서의 SHA-256 지문이 공식 릴리스 인증서(`CN=Agent-VScreen`)의 다음 지문과 일치하는지 확인하세요.

```sh
apksigner verify --print-certs downloaded.apk
```

`56:B1:48:24:54:9E:69:80:17:EB:A9:07:CB:C3:34:7E:E3:A4:BA:30:90:7E:FB:D6:06:8E:A5:1F:F4:49:57:56`

`apksigner`는 지문을 콜론 없이 소문자로 출력합니다. APK 파일의 체크섬이 아닌 인증서 지문을 비교하세요. 지문이 일치하지 않으면 설치하지 마세요.

</details>

### 2. 에이전트 연결

**연결 › 새 에이전트 연결**을 열고 에이전트 실행 위치와 연결 방법을 선택한 후 **연결 메시지 복사**를 탭해 복사한 내용을 그대로 에이전트에게 보내세요. 새 토큰은 기본적으로 만료되지 않으며 유효 기간을 30일, 7일 또는 1일로 설정할 수도 있습니다. CLI, HTTP, Operit에서는 **10분간 유효한 일회용 연결 코드(`avc_...`)**를 선택해 채팅 기록과 셸 명령 기록에 토큰이 남지 않도록 할 수 있습니다. 복사된 인증 정보는 클립보드 미리 보기에 표시되지 않도록 `IS_SENSITIVE`로 표시됩니다.

<p align="center"><img src="docs/connect.en.png" width="860" alt="휴대전화, 컴퓨터 또는 클라우드에서 실행되는 에이전트가 Agent-VScreen에 연결해 사용자의 메인 화면과 별도로 백그라운드 화면을 사용하는 모습"></p>
<p align="center"><sub>Minis, Eta, RikkaHub, Muse 모두 같은 설치 명령으로 연결할 수 있습니다.</sub></p>

| 모드 | 연결 방법 | 설명 |
|---|---|---|
| **로컬**(기본값) | `vscreen` CLI / MCP / HTTP / [Operit ToolPkg](integrations/operit/) | `127.0.0.1:18765`에서만 연결을 수신하므로 다른 기기에서는 접속할 수 없습니다. |
| **사설 원격 연결** | 내장 Tailscale(권장, Headscale 지원) / Tailscale 앱 / EasyTier / 로컬 네트워크 / SSH | 사설 tailnet 내에서만 접속할 수 있습니다. 내장 Tailscale 이외의 방식으로 원격 호출할 때는 기본적으로 요청에 서명해야 합니다. |
| **클라우드 공개 MCP**(기본적으로 꺼짐) | Tailscale Funnel / Cloudflare Tunnel / ngrok + OAuth 2.1 | 휴대전화에 페어링 코드와 요청 출처 주소가 표시된 페어링 카드가 나타나면 생체 인식 또는 PIN으로 승인합니다. `system`은 절대 공개되지 않습니다. 24시간 동안 인증된 요청이 없으면 자동으로 꺼집니다. |

프로토콜 세부 사항, 보안 경계, 지원 기능 목록 및 알려진 제한 사항은 [API.md](API.md)를 참고하세요.

## 문서

- [API.md](API.md)(중국어): CLI, MCP, HTTP 참조 문서, 지원 기능 목록, 세션, 모니터링, 보안 모델, 원격 및 공개 MCP, 알려진 제한 사항
- [docs/REFERENCE.md](docs/REFERENCE.md): 전체 명령 옵션 및 결과 코드(소스 코드에서 자동 생성)
- [docs/CHANGELOG.md](docs/CHANGELOG.md): 전체 릴리스 변경 내역([중국어](docs/CHANGELOG.zh-CN.md))
- [docs/TASKS.md](docs/TASKS.md) · [docs/RELEASE-PROCESS.md](docs/RELEASE-PROCESS.md): 릴리스 전 실제 기기 테스트 체크리스트 및 릴리스 서명 필수 조건

## 소스 코드에서 빌드

JDK 21과 Android SDK(compileSdk 37)가 필요합니다.

```bash
echo "sdk.dir=/path/to/android-sdk" > local.properties
./gradlew :app:assembleRelease
```

내장 Tailscale/ngrok(`tsbridge/`) 및 Cloudflare Tunnel(`cloudflared/`) 연결 기능을 빌드에 포함하려면 먼저 `./tsbridge/build.sh`와 `./cloudflared/build.sh`를 실행하세요. 로컬 서명 설정은 [`keystore.properties.example`](keystore.properties.example)을, 릴리스 파이프라인은 [docs/RELEASE-PROCESS.md](docs/RELEASE-PROCESS.md)를 참고하세요.

## 라이선스 및 감사의 글

MIT 라이선스를 따릅니다. 내장 OCR 모델(`app/src/main/assets/vscreen-ocr/`)은 PaddleOCR(Apache-2.0)에서 가져왔습니다. 선택적으로 사용할 수 있는 텍스트 없는 아이콘 감지 모델(`app/src/main/assets/vscreen-detector/model.onnx` 및 [agent-vscreen-models](https://github.com/kilolonion/agent-vscreen-models))은 AGPL-3.0 라이선스가 적용되는 별도의 데이터 파일이며 사용자가 동의한 후에만 켜집니다. 실시간 음성의 발화 감지에는 [Silero VAD](https://github.com/snakers4/silero-vad)(`app/src/main/assets/vscreen-voice/`, MIT)를 사용합니다.

실시간 제어에는 [webrtc-sdk](https://github.com/webrtc-sdk/android)(MIT)에서 패키징한 [WebRTC](https://webrtc.org)(BSD-3-Clause)를 사용합니다. Skydive 프로토콜은 오픈 소스 클라이언트 [joyride-2.0](https://github.com/xy-byt/joyride-2.0), [Skydive-Android](https://github.com/Whom001x/Skydive-Android), [skyphone](https://github.com/qybaihe/skyphone), [skydive-linux-niri-dms](https://github.com/lihaoze123/skydive-linux-niri-dms), [freefall](https://github.com/colonelpanic8/freefall), [ripcord](https://github.com/INotSleep/ripcord)(모두 MIT)를 참고해 파악했습니다.

감사드립니다: [LINUX DO](https://linux.do) · [OpenMinis](https://github.com/OpenMinis)

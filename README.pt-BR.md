<p align="center"><img src="docs/logo.svg" width="96" alt="Agent-VScreen"></p>

# Agent-VScreen

<p align="center">
  <a href="https://github.com/kilolonion/agent-vscreen/releases/latest"><img src="https://img.shields.io/github/v/release/kilolonion/agent-vscreen" alt="latest stable release"></a>
  <a href="LICENSE"><img src="https://img.shields.io/github/license/kilolonion/agent-vscreen" alt="license"></a>
  <img src="https://img.shields.io/badge/Android-11%2B-3DDC84?logo=android&logoColor=white" alt="Android 11+">
  <img src="https://img.shields.io/badge/Shizuku%20or%20root-supported-blue" alt="Shizuku or root">
  <img src="https://img.shields.io/badge/MCP-supported-8A2BE2" alt="MCP">
</p>

**Uma tela em segundo plano no seu celular Android para qualquer agente de IA, seja no celular, no computador ou na nuvem.**

[中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [English](README.md) · [日本語](README.ja.md) · [한국어](README.ko.md) · [Español](README.es.md) · [Français](README.fr.md) · Português · [Русский](README.ru.md) · [Bahasa Indonesia](README.id.md)

<sub>Precisa de outro idioma? [Abra uma issue](https://github.com/kilolonion/agent-vscreen/issues/new?title=Translation%20request%3A%20) para que possamos incluí-lo em uma versão futura.</sub>

<p align="center"><img src="docs/hero.en.gif" width="860" alt="Enquanto você lê uma página da web na tela principal, o agente abre o Relógio, digita 10:00 e inicia o temporizador na tela em segundo plano"></p>
<p align="center"><sub>Você continua lendo enquanto o agente configura o temporizador na tela em segundo plano (vídeo acelerado).</sub></p>

O Agent-VScreen abre e opera outros apps em uma tela virtual invisível, sem interferir no uso da tela principal. Uma pequena janela flutuante mostra o que a IA está fazendo e permite assumir o controle ou parar o agente a qualquer momento. Funciona com qualquer modelo e aceita comandos pela CLI `vscreen`, via MCP ou diretamente por HTTP.

<!-- version:start -->
- Versão na `main`: 2.1.2-beta2 (versionCode 128) · [APK estável mais recente](https://github.com/kilolonion/agent-vscreen/releases/latest) · [Todas as versões / betas](https://github.com/kilolonion/agent-vscreen/releases)
<!-- version:end -->
- Requisitos: Android 11 ou superior (arm64, recomenda-se Android 14 ou superior) · Pacote `com.kilon.agentvscreen` · Privilégios: [Shizuku](https://shizuku.rikka.app/) / forks compatíveis ou Root

## Principais recursos

- **Execução totalmente em segundo plano** — O agente abre apps, toca na tela, desliza, digita, pressiona teclas e verifica o resultado de cada passo em uma tela virtual isolada, sem ocupar o adb nem a depuração por Wi-Fi.
- **Leitura da tela e histórico de alterações** — O app combina a acessibilidade apenas para leitura com o OCR local (PP-OCRv6 / ML Kit). Informa, em ordem cronológica, as mudanças na tela e os avisos que aparecem por instantes entre uma interação e outra. Permite ampliar áreas da tela, rever gravações, coletar dados página por página e configurar monitoramentos em segundo plano.
- **Controle e intervenção manual** — A cor da janela flutuante indica quem controla a tela. Toque e mantenha pressionado por 0,5 segundo para assumir o controle ou pare o agente com um toque. O agente pode pedir que você indique algo na tela (`ask`). Você também pode ensinar uma rotina ao gravar seus passos (`teach`) e passar etapas que exigem senhas ou códigos para a tela principal (`handoff`).
- **Permissões por agente e confirmação reforçada** — Cada agente tem um token próprio e uma tabela de permissões com seis linhas (Só visualizar / Cuidadoso / Prático / Completo). É possível bloquear o acesso a determinados apps ou permitir apenas a leitura. Pagamentos e ações de alto risco exigem confirmação por biometria ou PIN no celular.
- **Qualquer agente, qualquer modelo** — Qualquer agente compatível com CLI, MCP ou HTTP pode se conectar. O app não faz chamadas a modelos em nome dos agentes.
- **Controle em tempo real** (experimental) — Entre com sua conta do ChatGPT para que o OpenAI Skydive veja a tela em segundo plano por vídeo e a controle ao vivo. Dê instruções por texto ou voz e faça correções durante a execução. É preciso ter o plano ChatGPT Pro (fora do Espaço Econômico Europeu, do Reino Unido e da Suíça) ou Business Premium. O recurso usa uma interface não publicada que pode parar de funcionar a qualquer momento. A imagem da tela em segundo plano e sua voz só são enviadas à OpenAI enquanto a sessão estiver ativa. É possível continuar uma conversa anterior, e seus agentes podem passar tarefas inteiras para o Skydive (`vscreen live`).

<p align="center"><img src="docs/control.en.png" width="860" alt="Toque na janela flutuante e mantenha pressionado para assumir o controle, toque uma vez para devolver a tela ao agente e defina o que cada agente pode fazer"></p>

<p align="center"><img src="docs/app.en.png" width="860" alt="As páginas Agora, Conectar, Registros e Configurações do Agent-VScreen"></p>

## Primeiros passos

<details>
<summary>Vídeo de introdução de 2 minutos</summary>

<p align="center"><a href="docs/promo/tutorial.en.mp4?raw=true"><img src="docs/tutorial.en.png" width="760" alt="Vídeo de introdução sobre como conceder permissões, conectar o agente, passar a primeira tarefa para ele, assumir o controle e rever o que ele fez"></a></p>
<p align="center"><sub>Vídeo de introdução de 2 minutos (interface e narração em inglês) · <a href="docs/promo/tutorial.en.mp4?raw=true">Baixar MP4</a></sub></p>

</details>

### 1. Instalação e configuração inicial

1. Baixe e instale o APK e abra o Agent-VScreen.
2. Em **Configuração inicial**, escolha uma das fontes de permissão abaixo:
   - **Shizuku / forks compatíveis (padrão)** — Inicie o Shizuku (ou um fork compatível com `API_V23`, como Sui ou AXManager) e toque em **Conceder Shizuku**. Inicie o serviço novamente sempre que reiniciar o celular.
   - **Root** — Se o celular tiver acesso root ou se o uso do Shizuku oficial estiver restrito no Android 17 ou superior, toque em **Usar Root (dispensa o Shizuku)** e aprove a solicitação.
3. Toque em **Ativar automaticamente** para conceder as permissões de sobreposição de tela, notificações e acessibilidade apenas para leitura e isentar o app da otimização de bateria. Nas ROMs de fabricantes como Honor, Huawei, Xiaomi, OPPO e vivo, permita também a inicialização automática e a atividade em segundo plano.

<a id="verify-a-downloaded-apk"></a>
<details>
<summary>Verificar a assinatura do APK baixado</summary>

Antes de instalar, verifique a assinatura com o [`apksigner`](https://developer.android.com/tools/apksigner) do Android SDK Build Tools e compare a impressão digital SHA-256 do certificado com a do certificado oficial de distribuição (`CN=Agent-VScreen`), indicada abaixo:

```sh
apksigner verify --print-certs downloaded.apk
```

`56:B1:48:24:54:9E:69:80:17:EB:A9:07:CB:C3:34:7E:E3:A4:BA:30:90:7E:FB:D6:06:8E:A5:1F:F4:49:57:56`

O `apksigner` exibe a impressão digital em letras minúsculas e sem dois-pontos. Compare a impressão digital do certificado, não a soma de verificação do arquivo APK. Se as impressões digitais forem diferentes, não instale o APK.

</details>

### 2. Conectar um agente

Abra **Conectar › Conectar um novo agente**, escolha onde o agente é executado e como ele se conecta, toque em **Copiar mensagem de conexão** e envie a mensagem ao agente sem alterações. Por padrão, os novos tokens não expiram. Também é possível escolher uma validade de 30 dias, 7 dias ou 1 dia. Para CLI, HTTP e Operit, há ainda a opção de usar um **código de conexão de uso único válido por 10 minutos (`avc_...`)**, que evita que o token fique registrado no histórico de conversas ou de comandos do shell. Ao copiar credenciais, o app aplica a marca `IS_SENSITIVE` para ocultar a prévia na área de transferência.

<p align="center"><img src="docs/connect.en.png" width="860" alt="Agentes no celular, no computador ou na nuvem se conectam ao Agent-VScreen e ganham uma tela em segundo plano própria, separada da tela principal"></p>
<p align="center"><sub>Minis, Eta, RikkaHub e Muse usam o mesmo comando de instalação para se conectar.</sub></p>

| Modo | Formas de conexão | Notas |
|---|---|---|
| **Local** (padrão) | CLI `vscreen` / MCP / HTTP / [Operit ToolPkg](integrations/operit/) | Escuta apenas em `127.0.0.1:18765`. Não aceita conexões de fora do celular. |
| **Acesso remoto privado** | Tailscale integrado (recomendado, compatível com Headscale) / app Tailscale / EasyTier / rede local / SSH | Acesso limitado à tailnet privada. Por padrão, as chamadas remotas que não usam o Tailscale integrado exigem solicitações assinadas. |
| **MCP público na nuvem** (desativado por padrão) | Tailscale Funnel / Cloudflare Tunnel / ngrok + OAuth 2.1 | O cartão de pareamento no celular mostra o código de pareamento e o endereço de origem e exige confirmação por biometria ou PIN. O recurso `system` nunca fica exposto. O acesso é desativado automaticamente após 24 horas sem solicitações autenticadas. |

Consulte [API.md](API.md) para ver a descrição completa do protocolo, os limites de segurança, a lista de recursos e as limitações conhecidas.

## Documentação

- [API.md](API.md) (em chinês) — Referência de CLI, MCP e HTTP, lista de recursos, sessões, monitoramentos, modelo de segurança, MCP remoto/público e limitações conhecidas.
- [docs/REFERENCE.md](docs/REFERENCE.md) — Todas as opções dos comandos e todos os códigos de resultado (documentação gerada a partir do código-fonte).
- [docs/CHANGELOG.md](docs/CHANGELOG.md) — Histórico completo de versões ([em chinês](docs/CHANGELOG.zh-CN.md)).
- [docs/TASKS.md](docs/TASKS.md) · [docs/RELEASE-PROCESS.md](docs/RELEASE-PROCESS.md) — Lista de verificação dos testes em dispositivos reais antes de cada lançamento e requisitos para assinar a versão.

## Compilar a partir do código-fonte

É preciso ter o JDK 21 e o Android SDK (compileSdk 37):

```bash
echo "sdk.dir=/path/to/android-sdk" > local.properties
./gradlew :app:assembleRelease
```

Para incluir as integrações com Tailscale/ngrok (`tsbridge/`) e Cloudflare Tunnel (`cloudflared/`), execute `./tsbridge/build.sh` e `./cloudflared/build.sh` antes de compilar. Consulte [`keystore.properties.example`](keystore.properties.example) para configurar a assinatura local e [docs/RELEASE-PROCESS.md](docs/RELEASE-PROCESS.md) para conhecer o processo de publicação.

## Licença e agradecimentos

MIT. Os modelos de OCR incluídos no app (`app/src/main/assets/vscreen-ocr/`) vêm do PaddleOCR (Apache-2.0). O detector opcional de ícones sem texto (`app/src/main/assets/vscreen-detector/model.onnx` e [agent-vscreen-models](https://github.com/kilolonion/agent-vscreen-models)) é um arquivo de dados separado, sob a licença AGPL-3.0, e só é ativado com o consentimento do usuário. A detecção de fala em tempo real usa o [Silero VAD](https://github.com/snakers4/silero-vad) (`app/src/main/assets/vscreen-voice/`, MIT).

O controle em tempo real usa o [WebRTC](https://webrtc.org) (BSD-3-Clause) empacotado pelo [webrtc-sdk](https://github.com/webrtc-sdk/android) (MIT). Para entender o protocolo do Skydive, consultamos o código dos clientes de código aberto [joyride-2.0](https://github.com/xy-byt/joyride-2.0), [Skydive-Android](https://github.com/Whom001x/Skydive-Android), [skyphone](https://github.com/qybaihe/skyphone), [skydive-linux-niri-dms](https://github.com/lihaoze123/skydive-linux-niri-dms), [freefall](https://github.com/colonelpanic8/freefall) e [ripcord](https://github.com/INotSleep/ripcord) (todos sob a licença MIT).

Agradecimentos: [LINUX DO](https://linux.do) · [OpenMinis](https://github.com/OpenMinis)

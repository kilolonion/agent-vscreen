# Agent-VScreen ToolPkg for Operit

[中文](#中文) · [English](#english)

## 中文

给 Operit 用的 ToolPkg：装好后 Operit 的 AI 多了一个 `vscreen` 工具，可以在一块看不见的副屏上打开、查看和操作手机上的任何应用，不占用你正在用的主屏。它通过 HTTP 调用本机的 Agent-VScreen，和 MCP、命令行接入用的是同一套命令。

**前提**：手机上装好 Agent-VScreen，并按 App 首页完成配置（Shizuku / 兼容分支或 Root 授权）。

**安装和使用**

1. 在 Operit 里导入 `agent-vscreen.toolpkg`（或从工具市场安装）。
2. 在 Agent-VScreen 的 **接入** 页点 **接入新的 agent**，名字填 Operit，选 **这台手机上**（或 **其它设备上** 经 Tailscale）和 **HTTP**，复制“给 agent 的话”（里面有地址和 10 分钟一次性接入码 `avc_...`；也可在 **设置 › 令牌** 手动创建长期令牌）。该接入码仅单次有效，不会把长期密钥留在聊天记录里，兑换后的令牌在接入页随时可作废。
3. 把整条消息发给 Operit 的 AI，并说“用 vscreen_configure 配置并检测连接”。AI 会把接入码（`code`）和同一条消息里的地址（`base_url`）一起传入，经本机/Tailnet 的 `POST /v2/pair/exchange` 兑换长期令牌，先用 `status` 验证，成功后才把令牌和地址保存到 Operit 环境变量。你也可以直接传入长期令牌或在环境变量里填 `VSCREEN_TOKEN`。
4. 试一句：“用 vscreen 在虚拟屏打开设置，告诉我系统版本。”

**工具**

| 工具 | 作用 |
|---|---|
| `vscreen` | 执行一条 vscreen 命令（`launch 设置`、`act "tap 搜索; type 耳机"`、`act`、`status`、`help all` 等），返回文字和最多 8 张截图；没做成时末尾附 `code` 和 `next`，告诉 AI 下一步该看一眼、改命令、问用户还是稍后再试 |
| `vscreen_configure` | 兑换一次性接入码，或使用已有令牌。先验证，成功后再保存 `VSCREEN_TOKEN` 和 `VSCREEN_URL` |
| `usage_advice` | 告诉 AI 什么时候用 vscreen、怎么开始、哪些操作要先问用户 |

- `code` 或 `token` 传入 `avc_` 接入码时，本次必须同时给出 `base_url`（`http(s)://主机:端口`），不沿用已保存的地址，不猜端口或跟随重定向。默认地址 `http://127.0.0.1:18765` 只用于非兑换调用。
- 若已兑换但验证或保存失败，令牌暂存在当前插件内存。解决问题后用相同地址和接入码再次调用，直接验证，不再兑换。若插件已重载，先在手机上作废这次接入，再生成新接入码。
- 默认会话名是 `operit`。同一块副屏同一时间只属于一个会话，别的 agent 正在用时会返回 `BUSY`。
- 包版本见 `manifest.json`，需要 Operit 1.10.0 或更新、Agent-VScreen 1.2.0 或更新（示教、指给我看、步骤里的通配和流程要 1.3.0；端口自动查找要 1.4.0；10 分钟一次性接入码兑换要 2.0.1-beta1+）：走 `/v2` 接口。命令和图片请求都签名，令牌本身从不发送，本机和其它设备都一样。
- 付款等高风险步骤由用户在手机上确认，AI 收到 `CONFIRM_PENDING` 会请你去手机上点确认。
- 令牌等于这台手机的操作权限，不要贴进公开的角色卡、分享的配置或截图。这个包里不含任何令牌。

**打包**：`./build.sh` 生成 `agent-vscreen.toolpkg`（zip：`manifest.json`、`dist/`、`resources/`）。

## English

A ToolPkg for Operit: once installed, Operit's AI gets a `vscreen` tool that opens, reads and operates any app on the phone on an invisible background screen, without taking the screen you are using. It calls the local Agent-VScreen over HTTP, with the same commands as the MCP and command-line integrations.

**Requires** Agent-VScreen on the phone, set up as its home page says (Shizuku / compatible fork or Root permission).

**Install and use**

1. Import `agent-vscreen.toolpkg` in Operit (or install it from the tool market).
2. On the **Connect** tab of Agent-VScreen, tap **Connect a new agent**, name it Operit, choose **On this phone** (or **Another device** over Tailscale) and **HTTP**, and copy the message for your agent (it holds the address and a 10-minute one-time onboarding code, `avc_...`; manual permanent tokens under **Settings › Tokens** also work). The code is single-use so no permanent secret stays in chat history, and the redeemed token can be revoked on the Connect tab at any time.
3. Send the whole message to Operit's AI and add "configure it with vscreen_configure and test the connection". It passes the code (`code`) together with the address from the same message (`base_url`), exchanges the code once via local/Tailnet `POST /v2/pair/exchange`, verifies the connection with `status`, then saves the permanent token and address in Operit's environment variables. You can also pass a static token or set `VSCREEN_TOKEN` manually.
4. Try: "Use vscreen to open Settings on the virtual screen and tell me the system version."

**Tools**

| Tool | What it does |
|---|---|
| `vscreen` | runs one vscreen command (`launch Settings`, `act "tap Search; type headphones"`, `act`, `status`, `help all`, …) and returns text and up to 8 screenshots; when it did not succeed it ends with `code` and `next`, telling the AI whether to look, fix the command, ask the user or retry later |
| `vscreen_configure` | exchanges a one-time code or uses an existing token, verifies the connection, then saves `VSCREEN_TOKEN` and `VSCREEN_URL` |
| `usage_advice` | tells the AI when to use vscreen, how to start, and what to ask the user first |

- An `avc_` code in either `code` or `token` requires `base_url` (`http(s)://host:port`) in the same call. Exchange never uses saved addresses, guesses ports or follows redirects. The default `http://127.0.0.1:18765` is only for calls without a code.
- If verification or saving fails after exchange, the current plugin keeps the token in memory. Fix the problem and call again with the same address and code to verify without another exchange. If the plugin reloaded, revoke the pairing on the phone and get a new code.
- See `manifest.json` for the package version. Requires Operit 1.10.0 or later and Agent-VScreen 1.2.0 or later (lessons, ask-the-user, wildcards and flow in steps need 1.3.0; finding a moved port needs 1.4.0; 10-minute onboarding code exchange needs 2.0.1-beta1+): it uses the `/v2` API. It signs command and image requests, on the same phone and from another device alike, so the token itself is never sent.
- High-risk steps such as paying are confirmed by you on the phone; on `CONFIRM_PENDING` the AI asks you to confirm there.
- The default session is `operit`. A screen belongs to one session at a time; when another agent is using it you get `BUSY`.
- The token equals control of this phone: don't paste it into public character cards, shared configs or screenshots. This package contains no token.

**Pack**: `./build.sh` writes `agent-vscreen.toolpkg` (a zip of `manifest.json`, `dist/` and `resources/`).

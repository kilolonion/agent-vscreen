package com.kilon.agentvscreen

import android.content.Context
import com.kilon.agentvscreen.ui.Route

/**
 * 2.0.0-beta8 (H): single source of truth for version changelog entries shared by:
 * 1. The in-app post-upgrade bottom sheet ([Audience.USER] / [Audience.BOTH]) with clickable [Route] navigation.
 * 2. Agent update notices via [com.kilon.agentvscreen.api.AgentNews] ([Audience.AGENT] / [Audience.BOTH]).
 * 3. Release note formatting (grouped into New / Improved).
 */
object Changes {
    enum class Audience { USER, AGENT, BOTH }
    enum class Kind { NEW, IMPROVED }

    data class Item(
        val kind: Kind,
        val audience: Audience,
        val zhTitle: String,
        val zhDetail: String,
        val enTitle: String,
        val enDetail: String,
        val route: Route? = null,
    ) {
        val title: String get() = trPair(zhTitle, enTitle)
        val detail: String get() = trPair(zhDetail, enDetail)
    }

    data class Release(
        val versionCode: Int,
        val versionName: String,
        val items: List<Item>,
    )

    const val PREFS_NAME = "agent_vscreen_changes"
    const val KEY_LAST_SEEN = "last_seen_changes_code"

    /** Releases ordered newest first. Add a new [Release] entry whenever versionCode bumps. */
    val releases: List<Release> = listOf(
        Release(
            versionCode = 117,
            versionName = "2.1.1-beta3",
            items = listOf(
                Item(Kind.NEW, Audience.USER, "实时操控（实验性）：Skydive",
                    "底栏新增 Skydive 页。用 ChatGPT 登录后，OpenAI Skydive 看着副屏实时操作，可以打字，也可以边说边改口。需要能用 Skydive 的套餐（Pro 或 Business Premium）。不需要时可在 设置 › 实验性功能 里关掉。",
                    "Realtime control (experimental): Skydive",
                    "A Skydive page in the bottom bar. Sign in with ChatGPT and OpenAI Skydive watches the background screen and works on it live, by text or by voice, and you can correct it while it works. It needs a plan that includes Skydive (Pro or Business Premium). Settings > Experimental turns it off."),
                Item(Kind.IMPROVED, Audience.BOTH, "付款确认和应用规则也管按键与滑动",
                    "在付款按钮上按 Enter、沿滑块拖动，现在都要先在手机上确认；“只读”和“每次确认”的应用不能再用按键绕过。",
                    "Payment confirmation and app rules cover keys and swipes",
                    "Enter or Space on a pay button, Enter in a checkout text box and a drag along a slide-to-pay slider ask the user first, as a tap does. In apps set to read-only or to confirm every time, keys other than arrows, paging and Tab count as input. key takes only keys an app receives, also by number."),
                Item(Kind.IMPROVED, Audience.USER, "更快",
                    "打开应用不再固定等待，没变的文字不重复识别，命令行每条命令的自身开销减少一半以上。",
                    "Faster",
                    "No fixed waits when an app opens, text that did not change is not read again, and the overhead of each command line call is less than half of what it was."),
                Item(Kind.IMPROVED, Audience.USER, "隐私与安全加固",
                    "你接管期间不再录像和读字；诊断不再带上其它应用弹出的提示，并遮住 IP、域名和邮箱；撤销令牌立即生效。",
                    "Privacy and security",
                    "Nothing is recorded or read while you have the screen. Diagnostics leave out what other apps popped up and mask IP addresses, host names and mail addresses. Revoking a token takes effect at once.",
                    Route.Diag),
            ),
        ),
        Release(
            versionCode = 116,
            versionName = "2.1.1-beta2",
            items = listOf(
                Item(Kind.IMPROVED, Audience.BOTH, "接入码和令牌不再交给冒充 Agent-VScreen 的应用",
                    "复制的接入消息写明服务当前真正监听的地址，一次性接入码只发到那里；端口变动后，Operit 插件和 agent 先让对方证明持有令牌再发送令牌。接入 Operit 时请把整条消息发给它，只发接入码不够。",
                    "Onboarding codes and tokens no longer go to an app posing as Agent-VScreen",
                    "The setup message names the address the service is really on, and a one-time code goes only there. If your note says to try later ports until one answers as agent-vscreen, drop that: send your token only to a port that proves it holds it (GET /v2/ping?me=<id>&n=<random> returns \"you\"), or ask the user for the setup message again. The vscreen command already does this.",
                    Route.Connect),
            ),
        ),
        Release(
            versionCode = 115,
            versionName = "2.1.1-beta1",
            items = listOf(
                Item(Kind.IMPROVED, Audience.BOTH, "HyperOS 上 Shizuku UserService 超时后改走 shell 进程（#146 / #149 / #150 / #151）",
                    "同一用户的 ADB Shizuku 在 UserService 绑定超时或空回调时，改为启动短生命周期 shell 进程并直接回传显示服务 Binder；健康设备仍只走 UserService。这是测试版，HyperOS 真机结果待验证。",
                    "Shell-process fallback when Shizuku UserService times out on HyperOS (#146 / #149 / #150 / #151)",
                    "On same-user ADB Shizuku, a UserService bind timeout or null callback starts a short-lived shell process and returns the display-service Binder directly. Healthy devices still use UserService only. This is a beta; HyperOS device results are still pending.",
                    Route.Lifecycle),
            ),
        ),
        Release(
            versionCode = 114,
            versionName = "2.1.0",
            items = listOf(
                Item(Kind.IMPROVED, Audience.USER, "全站视觉与排版定版对齐",
                    "全部单选行统一为固定缩进高亮动效的 SelectRow；配置页统一补齐淡紫图标徽章，声音与应用规则页接入真实应用图标；修复公网检查行、双重边距与长域名换行间距，清理冗余说明文字。",
                    "Final UI and icon alignment across config pages",
                    "Replaced indented radio rows with fixed-inset animated SelectRow, added uniform lavender icon badges across config pages and real app icons in Sound & App Rules, fixed Public Access check-card layout, padding, and URL wrapping, and trimmed redundant labels.",
                    Route.Main),
                Item(Kind.IMPROVED, Audience.BOTH, "断线取消、交接防冲突与特权绑定加固（#146 / #149）",
                    "特权 Gate 完整转发客户端断线 EOF 并随版本号升至 114 自动重绑；长等待期间结束占用后不再残留 BUSY；加固 Shizuku UserService 绑定生命周期、Gate 回退与任务列表不可读提示。",
                    "Disconnect cancellation, handover isolation, and display-binding hardening (#146 / #149)",
                    "Gate forwards client disconnect EOF (fresh daemon bound at code 114); releasing an owner mid-wait no longer leaves stale BUSY; hardened UserService binding, Gate fallback, and unreadable task-list handling.",
                    Route.Lifecycle),
                Item(Kind.IMPROVED, Audience.AGENT, "非阻断示教起点提示、原尺寸拼图交付与精细披露",
                    "示教起点或输入状态不同时改为非阻断 NOT_AT_START 提醒并附原尺寸拼图（ImagePolicy 不丢弃、不压缩），照常播放便于相似页面复用；补齐 help 参数/结果码查询、行为触发式提示、三端图片交付说明、短差分与区域 zoom 的 <screen-data> 隔离、AMBIGUOUS 坐标、熄屏阻断优先级与启动清遮罩。",
                    "Non-blocking lesson start warnings, uncompacted storyboards, and finer disclosure",
                    "Start/state mismatch now warns NOT_AT_START with the full uncompacted storyboard instead of blocking playback; added help option/code lookup, behavior-triggered hints, picture-delivery lines per channel, <screen-data> fencing on short diffs and zooms, AMBIGUOUS coordinates, INPUT_BLOCKED_SCREEN_OFF priority, and motion-mask reset on launch.",
                    Route.Lessons),
            ),
        ),
        Release(
            versionCode = 113,
            versionName = "2.1.0-beta4",
            items = listOf(
                Item(Kind.NEW, Audience.BOTH, "按需模式支持特权 Gate 托管内置 Tailscale 与公网 MCP 唤醒（#145）",
                    "「设置 › 通用 › 运行与关闭行为」新增两项按需远程唤醒开关：允许内置 Tailscale（tsbridge）与公网 MCP（Funnel / Cloudflare Tunnel / ngrok）在按需休眠期间由特权 Gate 托管在线并按需拉起 App，单所有者原子切换，重启或切回常驻无残留。",
                    "On-Demand remote wake for Built-in Tailscale & Public MCP via Gate (#145)",
                    "Added two On-Demand wake toggles under Settings › General › Running & close behavior so the privileged Gate keeps Built-in Tailscale and Public MCP reachable while the app sleeps and wakes it on demand with single-owner handoff.",
                    Route.Lifecycle),
                Item(Kind.NEW, Audience.USER, "手动结束上一个 Agent 占用、状态栏复位与视觉对齐",
                    "首页与权限列表新增手动结束/让出当前 agent 占用入口，不必干等上一轮命令超时释放；关闭服务再切回常驻后悬浮状态栏彻底复位，不再残留「agent 待机」；修复胶囊状态点与文字垂直错位。",
                    "Manual agent-turn release, clean idle reset, and pill alignment",
                    "Added manual release/handover controls on Home and agent screens so you never have to wait out a stuck agent; stopping and returning to Always On cleanly resets standby state and overlay; fixed status-pill optical vertical alignment.",
                    Route.Main),
                Item(Kind.IMPROVED, Audience.USER, "公网 OAuth 延迟建档与 MCP 图片块线缆诊断",
                    "公网 OAuth 授权仅在客户端真正完成 /oauth/token PKCE 换票后才创建接入记录与内部令牌，避免回调失败残留孤儿记录；诊断报告新增 MCP 握手与 content 块类型/字节统计，便于快速区分客户端截断与手机端出图。",
                    "Deferred Public OAuth grant creation and MCP wire diagnostics",
                    "Public OAuth now creates token/grant records only after a verified /oauth/token PKCE exchange (preventing orphan pairings when a client callback fails); diagnostics now record MCP handshakes and content-block types/byte sizes.",
                    Route.PublicAccess),
                Item(Kind.IMPROVED, Audience.USER, "帮助页分层改版与设置页精简",
                    "重做帮助页为 3 项快捷操作 + 4 组分类清单与原生底部抽屉，更新 7 条过时帮助文案并直达对应设置页；同步精简运行与关闭行为、诊断页的冗余副标题。",
                    "Redesigned Help page and decluttered Settings",
                    "Replaced the long Help wall with 3 quick-action tiles, 4 grouped topics, and native Miuix bottom sheets with direct setting jumps; updated stale help copy and trimmed redundant secondary labels across Settings.",
                    Route.Help),
                Item(Kind.IMPROVED, Audience.BOTH, "Agent 提示词英文单一真源与三端渐进式披露瘦身",
                    "移除设置中的「给 agent 的回复语言」开关并统一全部 Agent 提示词与协议文档为英文单一真源，避免双语分叉；按 CLI / MCP / HTTP 三端差异重构渐进式披露：MCP 为高频重工具提供紧凑执行契约并免重复调 guide，示教回执去重并补齐不可逆操作安全边界，刷新旧版 Agent 记忆触达 2.1.0 新能力。",
                    "Canonical English agent prompts and transport-aware progressive disclosure",
                    "Unified all agent prompts, guides, command specs, and API replies to canonical English and removed the agent-reply-language setting; introduced compact MCP tool descriptions for heavy commands, conditional MCP guide loading, deduplicated teach replies with safe-repeat bounds, and refreshed L0 memory notices for 2.1.0 abilities."),
            ),
        ),
        Release(
            versionCode = 112,
            versionName = "2.1.0-beta3",
            items = listOf(
                Item(Kind.NEW, Audience.USER, "从最近任务中隐藏与各入口关闭行为自定义（#145）",
                    "「设置 › 通用 › 运行与关闭行为」新增「从最近任务中隐藏」开关，防止日常误划清理；统一管理划掉卡片、通知栏关闭、副屏窗口 × 的行为策略，按需模式下结束运行不再误关唤醒与预约，并修复隐藏开关下手动开副屏上滑最近任务退出的问题。",
                    "Hide from Recents and customizable per-entry close behavior (#145)",
                    "Added Hide from Recents under Settings › General › Running & close behavior to prevent accidental swipes; unified Recents swipe, notification close, and background-screen × actions so On-Demand runs end cleanly without breaking wake or schedules.",
                    Route.Lifecycle),
                Item(Kind.NEW, Audience.BOTH, "引导式问题反馈、本地自动初诊与崩溃堆栈记录",
                    "「诊断与反馈 › 去 GitHub 反馈」升级为原生引导页：提交前自动排查 Shizuku 超时退回无触摸虚拟屏、权限未就绪、后台冻结与近期闪退等常见根因并给出修复提示；致命崩溃同步落盘脱敏堆栈，内部报错日志不再被脱敏成占位符。",
                    "Guided issue reporting, local auto-diagnosis, and crash trace persistence",
                    "Upgraded GitHub feedback into a native guided page with passive local triage (catching Shizuku timeouts, missing permissions, OS freezes, and recent crashes before filing), synchronous scrubbed crash persistence, and readable internal error logs.",
                    Route.Diag),
                Item(Kind.NEW, Audience.BOTH, "按应用视觉图标库、智能示教拼图与通用结果圈选",
                    "支持为无字按钮和游戏图标保存裁剪模板（tap/until/if icon:<名>），在「记录 › 示教」二级详情页带缩略图管理；示教录制自动保留起始与阶段对比拼图供 agent 核对初始状态与进度；ask --field / look --field 支持一键智能选区、底部标题与无标签数值区。",
                    "Per-app visual icon library, smart teach storyboards, and wider field selection",
                    "Save cropped templates for icon-only or game buttons (tap/until/if icon:<name>) with thumbnails in Records › Routines; routine recording captures start & progress storyboards for state verification; ask --field / look --field adds one-tap selection, bottom titles, and region values.",
                    Route.Lessons),
                Item(Kind.IMPROVED, Audience.USER, "全面统一原生白紫 Miuix 设计语言与「记录 › 示教」改版",
                    "全屏副屏、示教保存、提问、强确认与悬浮窗全面统一为原生白紫 Miuix 视觉语言；设置页新增淡紫图标徽章并精简文案；「记录 › 示教」改为按应用分组的二级详情页与底部抽屉，待处理胶囊单项直达。",
                    "Unified native light-purple Miuix design and redesigned Records › Routines",
                    "Unified Fullscreen, Teach Review, Ask, Strong Confirm, and Floating Window into native light-purple Miuix; added soft icon badges across Settings; reorganized Records › Routines into per-app pages with bottom sheets.",
                    Route.Lessons),
                Item(Kind.IMPROVED, Audience.BOTH, "系统 Tailscale 按需唤醒与同 IP VPN 自动重绑（PR #144）",
                    "合入并加固 PR #144：按需模式下由特权 Gate 通过原子配置（op 7）托管系统 Tailscale 监听与唤醒，重建同 IP 的 tun0 时按 ifIndex / NetworkHandle 自动重绑，明确单一监听所有者与前置行超时淘汰保护。",
                    "On-Demand wake and same-IP VPN rebind for system Tailscale (PR #144)",
                    "Integrated and hardened PR #144: the privileged Gate atomically hosts system Tailscale listening and On-Demand wake (GATE op 7), rebinds automatically on same-IP tun0 recreation, and enforces single-owner switching and preface timeouts.",
                    Route.Remote),
                Item(Kind.IMPROVED, Audience.BOTH, "过热停止改为暂停盯守，并解除多类系统误拦",
                    "触发过热保护时暂停未到期盯守而非删除，降温后自动续跑；按需模式下支持从首页手动直接启动副屏；修复主屏防截屏串读、宽标题框选与测试版通道版本号排序。",
                    "Thermal stops pause watches and fixes for false blocks",
                    "Thermal stops now pause active watches and resume them after cooldown; manual background-screen launch wakes On-Demand mode automatically; fixed main-screen FLAG_SECURE bleed, wide-header selection, and beta update ordering."),
            ),
        ),
        Release(
            versionCode = 95,
            versionName = "2.0.4",
            items = listOf(
                Item(Kind.IMPROVED, Audience.USER, "按需模式下远程入口随服务在线",
                    "按需模式下，内置 Tailscale 和公网改为随服务在线，开着公网也不会让服务一直运行；打开接入状态、远程或公网页会唤醒服务，便于自检和配对；关闭服务不再关掉公网开关；公网页新增“在线时间”，可改为常驻运行或预约在线时段。",
                    "Remote access follows the service in On demand",
                    "In On demand, built-in Tailscale and public access are online while the service runs, and public access no longer keeps the service running; opening the access, remote or public pages wakes the service for checks and pairing; stopping the service no longer turns public access off; the public page shows when it is online and can switch to Always running or a schedule.",
                    null),
                Item(Kind.IMPROVED, Audience.BOTH, "按需休眠时本机端口仍可用",
                    "按需模式休眠时，副屏助手不再退出，只释放副屏、交还冻结的应用并恢复静音，继续守住本机端口；任何本机 MCP 或 HTTP 请求都会唤醒应用，不再连接被拒。",
                    "The local port stays up while On demand sleeps",
                    "When On demand sleeps, the screen helper no longer exits: it releases the screens, gives back frozen apps and restores muted sound, and keeps the local port, so any local MCP or HTTP request wakes the app instead of being refused.",
                    null),
            ),
        ),
        Release(
            versionCode = 94,
            versionName = "2.0.4-beta8",
            items = listOf(
                Item(Kind.IMPROVED, Audience.BOTH, "静音后核实是否真的安静",
                    "静音后按系统正在播放的音轨核实：应用声音页新增“正在出声的应用”，已静音但正在放的声音系统还没停的会说明要在应用里暂停再播放一次；由其它包（例如游戏运行时）发出的声音也会列出，可直接静音。sound list 增加 heard。",
                    "Muting is checked against what is actually heard",
                    "After muting, the system's playing tracks are read back: App sound has a new Heard now list; an app that is muted but whose playing track the system has not stopped is marked, with a note to pause and play again in the app; sound from another package (such as a game runtime) is listed too and can be muted there. sound list adds heard.",
                    null),
            ),
        ),
        Release(
            versionCode = 93,
            versionName = "2.0.4-beta7",
            items = listOf(
                Item(Kind.NEW, Audience.USER, "界面支持西班牙语",
                    "设置里的“语言 / Language”可以选西班牙语。",
                    "Spanish interface",
                    "Language in Settings can now be set to Spanish.",
                    null),
                Item(Kind.IMPROVED, Audience.BOTH, "禁止截屏的页面不再被断开重连",
                    "支付、密码等禁止截屏的页面在副屏截图里是黑的，以前会被当成画面断开而反复重连，让应用暂停；现在识别出这类页面后不做处理，look 会说明画面为何是黑的。自动重连只做应用无感的一步，断开重连只在 fix picture_stuck 时执行。",
                    "Pages that forbid screenshots are left alone",
                    "Pages that forbid screenshots, such as payments or passwords, are black in captures and used to be taken for a lost picture and reconnected, pausing the app; such pages are now recognized and left alone, and look says why the picture is black. Reconnecting by itself only takes the step the app does not notice; detaching the picture runs only as fix picture_stuck.",
                    null),
                Item(Kind.IMPROVED, Audience.USER, "读屏模型不用时释放内存",
                    "读屏用的识别模型 5 分钟没有使用就释放内存，常驻运行时也一样；副屏助手只保留一个，端口不会再被旧助手占住。",
                    "Reading models free their memory when idle",
                    "The recognition models used to read the screen release their memory after 5 minutes without use, also when Always running; only one screen helper is kept, so an old one no longer holds the port.",
                    null),
                Item(Kind.IMPROVED, Audience.AGENT, "闭环判断从当前画面开始",
                    "命令之间被节流挂起的最新一帧不再丢弃，每条命令和每个 until 判断先取到当前画面；画面刚变过时 press … hold until color: 不会刚按下就松手。",
                    "Closed loops start from the current picture",
                    "The newest frame held back between commands is no longer dropped: each command and each until check takes the current picture first, so press … hold until color: right after the screen changed no longer lets go at once.",
                    null),
                Item(Kind.IMPROVED, Audience.AGENT, "命令行连不上手机时说明命令没有发出",
                    "5 秒内连不上手机时 vscreen 报 NOT_READY 并说明命令没有发出，可以直接重试；RESULT_UNKNOWN 只用于命令已发出却没收到结果的情况。",
                    "The CLI says when a command was not sent",
                    "When the phone cannot be reached within 5 s, vscreen reports NOT_READY and says the command was not sent, so it can simply be retried; RESULT_UNKNOWN is kept for a command that was sent but got no result.",
                    null),
            ),
        ),
        Release(
            versionCode = 92,
            versionName = "2.0.4-beta6",
            items = listOf(
                Item(Kind.IMPROVED, Audience.USER, "副屏画面断开后自动接回",
                    "副屏画面长时间是一整片纯色、无障碍却还能读到页面时，会自动重新接上画面，不重建副屏，应用停在原来的页面；status 会报 picture_stuck，fix picture_stuck 可立即重连。",
                    "The background screen's picture reconnects by itself",
                    "When the picture of the background screen stays one flat color while accessibility still reads the page, the picture is reconnected without rebuilding the screen, so the app stays on its page; status reports picture_stuck and fix picture_stuck reconnects at once.",
                    null),
                Item(Kind.IMPROVED, Audience.USER, "三星手机推荐“需要时点亮”",
                    "三星手机上“任务中保持亮屏”可能在主屏亮着时让副屏黑屏，设置里改为推荐“需要时点亮”并给出提示；诊断显示 One UI 版本。",
                    "Samsung phones recommend Wake when needed",
                    "On Samsung phones Keep on during tasks can turn the background screen black while the main screen is on, so Settings recommends Wake when needed and says why; the diagnostic shows the One UI version.",
                    null),
            ),
        ),
        Release(
            versionCode = 91,
            versionName = "2.0.4-beta5",
            items = listOf(
                Item(Kind.IMPROVED, Audience.USER, "副屏画面一直在动时不再拖慢手机",
                    "游戏等持续变化的画面在命令之间约每秒取一帧，执行命令、接管和示教时照常；读屏少复制一张整屏图，服务停止时释放识别模型的内存。",
                    "A constantly moving background screen no longer slows the phone",
                    "Between commands a screen that keeps changing, such as a game, is captured about once a second, as before during commands, takeover and lessons; reading the screen copies one full-size frame fewer, and the recognition models' memory is released when the service stops.",
                    null),
                Item(Kind.IMPROVED, Audience.USER, "公网和 tailnet 回复压缩传输",
                    "客户端支持 gzip 时，离开手机的回复会压缩后发送；诊断里按本机、tailnet、公网列出实际发送的字节数。",
                    "Replies over the tailnet and public channels are compressed",
                    "Replies that leave the phone are sent gzip-compressed when the client accepts it; the diagnostic lists the bytes actually sent per local, tailnet and public callers.",
                    null),
            ),
        ),
        Release(
            versionCode = 90,
            versionName = "2.0.4-beta4",
            items = listOf(
                Item(Kind.IMPROVED, Audience.USER, "公网 MCP 授权更容易成功",
                    "Claude、ChatGPT 等客户端改用动态注册接入，手机不必再去访问客户端网站，授权不再因网络跳转失败；配对卡先显示“授权返回到”的地址，授权码只会发到那里。",
                    "Public MCP sign-in succeeds more often",
                    "Clients such as Claude and ChatGPT now register dynamically, so the phone no longer has to reach the client's website and sign-in no longer fails on a network redirect; the pairing card leads with Returns to, the only place the code is sent.",
                    null),
                Item(Kind.IMPROVED, Audience.AGENT, "主动提示已保存的笔记和示教",
                    "进入应用时列出该应用的笔记和示教及其调用方式；到了示教的起始页会提示可直接使用；操作不顺时指出已保存的内容或建议 teach；成功前失败过时在 done 后提醒记笔记。",
                    "Saved notes and lessons come up when useful",
                    "Entering an app lists its notes and lessons with how to call them; a lesson's start page says it can be used; when steps go wrong the saved know-how or teach is pointed out; after a step that only worked on a retry, done suggests a note.",
                    null),
            ),
        ),
        Release(
            versionCode = 89,
            versionName = "2.0.4-beta3",
            items = listOf(
                Item(Kind.IMPROVED, Audience.USER, "接入页更简洁",
                    "接入状态收成一行：正常时只显示“正常”，有问题才列出需要处理的项；全部检查和手动验证在点进去的“接入状态”页。",
                    "A cleaner Connect page",
                    "Connection status is now one row: it says Normal when all is well and lists only what needs attention otherwise; every check and the manual checks are on the Connection status page behind it.",
                    null),
                Item(Kind.IMPROVED, Audience.USER, "记录页筛选与标题对齐",
                    "“所有 agent”筛选和“记录”标题在同一行，滚动后移到顶栏。",
                    "Records filter sits beside the title",
                    "The agent filter is on the same line as the Records title and moves into the top bar when you scroll.",
                    null),
            ),
        ),
        Release(
            versionCode = 88,
            versionName = "2.0.4-beta2",
            items = listOf(
                Item(Kind.NEW, Audience.USER, "接入页显示连接状态",
                    "接入页多了一组连接状态：服务、端口、权限、配对和副屏各自是否就绪，没就绪的一项可以点进去处理。",
                    "Connection status on the Connect page",
                    "The Connect page now lists whether the service, port, permission, pairing and background screen are ready; tap an item that is not to fix it.",
                    null),
                Item(Kind.IMPROVED, Audience.USER, "页面随数据变化刷新",
                    "首页、记录页和预约页在任务、盯守或预约变化时立即更新，不再每隔几秒重读；不在前台的页面不做刷新。",
                    "Pages update when their data changes",
                    "Overview, Records and Schedules update as soon as a task, watch or booking changes instead of re-reading every few seconds; pages not on screen do no refresh work.",
                    null),
                Item(Kind.IMPROVED, Audience.BOTH, "改手机时间不影响等待和超时",
                    "排队、确认倒计时、异步任务保留等都按开机后的真实经过时间计算，手机自动校时或手动改时间不再让它们提前结束或拖长。",
                    "Changing the phone's clock no longer bends waits",
                    "Queue waits, confirmation countdowns and task retention count real elapsed time, so automatic time sync or a manual clock change no longer cuts them short or stretches them.",
                    null),
                Item(Kind.IMPROVED, Audience.AGENT, "多会话与确认后续跑更稳",
                    "截图按会话分开保存，done/release 只清本会话的图；手机上批准后由批准本身触发续跑，不必再轮询；停止、接管等控制命令始终有连接可用；task runs 列出本会话近期命令及其状态。",
                    "Steadier multi-session use and continuation",
                    "Pictures are kept per session and done/release clears only this session's; an approval on the phone starts the continuation itself, no polling needed; stop and takeover always get a connection; task runs lists this session's recent commands and their state.",
                    null),
                Item(Kind.IMPROVED, Audience.AGENT, "事件存储更可靠",
                    "事件改为追加写日志，写到一半断电不会丢已交出的事件；存储损坏时自动隔离并重建，事件功能不会一直不可用。",
                    "More reliable event storage",
                    "Events are written to an append-only journal, so power loss mid-write does not lose handed-out events; a damaged store is set aside and rebuilt instead of leaving events unavailable.",
                    null),
            ),
        ),
        Release(
            versionCode = 87,
            versionName = "2.0.4-beta1",
            items = listOf(
                Item(Kind.NEW, Audience.USER, "在 App 里改接入端口",
                    "接入 › 本机可以改 agent 连接的端口（1024–65526，不能和内部端口重叠）；保存后立即换到新端口，内置 Tailscale 也随之更新。已接入的 agent 需要重新复制接入信息。",
                    "Change the agent port in the app",
                    "Connect › On this phone can change the port agents connect to (1024–65526, not overlapping the internal ports); saving moves to it at once, built-in Tailscale included. Agents already connected need the connect message copied again.",
                    null),
                Item(Kind.IMPROVED, Audience.USER, "反馈时先选问题类型",
                    "“去 GitHub 反馈”先选问题类型并写一句话，附上的诊断只包含这类问题相关、且不正常的部分；耗电问题会列出占用 CPU 的进程及其来源。命令参数、屏幕文字和其他应用的名字不会出现在报告里。",
                    "Pick the kind of problem when reporting",
                    "Report on GitHub first asks what kind of problem it is and one line on what happened; the diagnostics attached are only the unusual parts that matter for that kind. Battery reports list which processes use the CPU and where they came from. Command arguments, words on the screen and other apps' names stay out of the report.",
                    null),
            ),
        ),
        Release(
            versionCode = 86,
            versionName = "2.0.3",
            items = listOf(
                Item(Kind.IMPROVED, Audience.USER, "确认按钮没反应时说明原因",
                    "强确认按钮被其他应用的窗口（悬浮窗、护眼或屏幕滤镜、录屏）遮挡，或不是手指直接按触摸屏时，按钮和页面会提示原因，不再像坏了一样没反应。",
                    "Confirm button says why a touch was ignored",
                    "When another app's window (floating window, eye-comfort or screen filter, screen recorder) covers the confirm button, or the touch does not come from a finger on the touchscreen, the button and page now say why instead of doing nothing.",
                    null),
            ),
        ),
        Release(
            versionCode = 85,
            versionName = "2.0.3-beta4",
            items = listOf(
                Item(Kind.IMPROVED, Audience.BOTH, "锁屏时副屏保持唤醒",
                    "手机锁屏时，系统会让副屏每 10 秒熄灭一次。现在有任务时每 5 秒只刷新副屏自己的电源组，主屏保持熄灭，不再出现黑屏和“唤醒过于频繁”。",
                    "Background screen stays awake while locked",
                    "With the phone locked, the system put the background screen to sleep every 10 s. While work is pending it now refreshes only the background screen's own power group every 5 s, so the main screen stays off and the screen no longer goes black or hits \"wake suppressed\".",
                    null),
            ),
        ),
        Release(
            versionCode = 84,
            versionName = "2.0.3-beta3",
            items = listOf(
                Item(Kind.IMPROVED, Audience.USER, "Root 模式按需待机后自动恢复",
                    "按需模式下 Root 服务空闲停止后进入待机，agent 下次使用或切回常驻时自动用 Root 重新启动，不再显示“Root 尚未就绪”。",
                    "Root mode resumes after on-demand standby",
                    "In on-demand mode, the Root service goes to standby when idle and starts again with Root on the next agent request or when switched back to always running, instead of showing \"Not started with root yet\".",
                    null),
                Item(Kind.IMPROVED, Audience.BOTH, "熄屏触摸判断更准确",
                    "熄屏时判断触摸是否送达，不再把轮播图、倒计时等自动动画当成点击生效；切换应用后重新判断；系统明确丢弃触摸，或锁屏时点击没有任何反应，会改用无障碍节点重试一次（via=a11y）。",
                    "More accurate screen-off touch checks",
                    "With the phone screen off, auto-playing banners and countdowns no longer count as a tap taking effect; the check starts over after switching apps; when the system reports a touch dropped, or a tap shows no reaction while the phone is locked, it is retried once through accessibility (via=a11y).",
                    null),
            ),
        ),
        Release(
            versionCode = 83,
            versionName = "2.0.3-beta2",
            items = listOf(
                Item(Kind.IMPROVED, Audience.BOTH, "熄屏时单独唤醒副屏",
                    "“需要时点亮”模式下，手机熄屏且系统拦截副屏触摸时，先只唤醒副屏所在的显示组，主屏保持熄灭；系统不支持时才短暂点亮主屏。步骤回执标注 via=wake_display。",
                    "Wake only the background screen while the phone is off",
                    "In Wake when needed mode, when the phone screen is off and the system blocks touch on the background screen, only the background screen's display group is woken and the main screen stays off; the main screen is lit briefly only where the system does not support this. Steps are marked via=wake_display.",
                    null),
                Item(Kind.IMPROVED, Audience.USER, "动画和游戏画面发热更少",
                    "画面持续变化且没有命令在执行时，后台文字识别逐步放慢（最长 8 秒一次）；后台录屏关闭时，命令之间每秒最多保存一帧；等待画面变化时只在开头 1.5 秒逐帧检查。",
                    "Less heat on animated and game screens",
                    "When the picture keeps changing and no command is running, background text recognition slows down step by step (at most once every 8 s); with background recording off, at most one frame a second is kept between commands; waits check every frame only for their first 1.5 s.",
                    Route.Thermal),
            ),
        ),
        Release(
            versionCode = 82,
            versionName = "2.0.3-beta1",
            items = listOf(
                Item(Kind.IMPROVED, Audience.BOTH, "过热保护不再一发热就停",
                    "过热保护改为以系统自己的热状态和热余量为主，电池温度只作兜底，而且都要持续一段时间才生效，手机只是发热不会再被判过热。默认（宽松）只在系统报“紧急”或电池持续 55°C 以上时才停止任务，冷却后自动恢复，不用手动操作；旧版本留下的过热锁定在冷却后打开即解除。设置 › 过热保护可选宽松（默认）、标准或关闭。",
                    "Thermal protection no longer stops on ordinary warmth",
                    "Thermal protection now follows the system's own thermal status and headroom, with battery temperature only as a safety net, and every condition has to last a while, so a phone that is just warm is no longer treated as overheating. By default (Relaxed) work stops only at emergency system status or a battery held at 55°C or above, and resumes by itself after cooling; a lock left by an older version clears on open once the phone is cool. Settings › Thermal protection offers Relaxed (default), Standard or Off.",
                    Route.Thermal),
            ),
        ),
        Release(
            versionCode = 81,
            versionName = "2.0.2",
            items = emptyList(),
        ),
        Release(
            versionCode = 80,
            versionName = "2.0.2-beta3",
            items = listOf(
                Item(Kind.IMPROVED, Audience.BOTH, "熄屏时触摸是否送达改为实测判断",
                    "有些系统在主屏熄屏后会丢掉副屏上的所有触摸，却仍报告副屏可交互。现在只有系统输入分发自己的列表才算可送达；无法确认时，熄屏后的第一次触摸会检查系统是否丢弃、画面是否有变化，被丢弃就改走无障碍或“需要时点亮”，之后的操作直接按这个结果走。点亮主屏后最多等 5 秒让副屏恢复可交互。",
                    "Screen-off touch delivery is checked, not assumed",
                    "Some systems drop every touch on the background screen once the phone screen is off while still reporting it interactive. Only the input dispatcher's own list now counts as reachable; when nothing can tell, the first touch after the screen goes off checks whether the system dropped it and whether anything changed, and a dropped touch switches to accessibility or Wake when needed, and later actions follow that result. After waking the phone screen, the background screen gets up to 5 seconds to become interactive.",
                    null),
                Item(Kind.IMPROVED, Audience.AGENT, "不带步骤的 act 不再开始回合",
                    "`act` 不带步骤时只重新读屏，和 look 一样不开始回合、不保持亮屏。status 新增 `screen_off.input_via`，说明输入判断的依据；last_wake 和日志按读取者语言显示。",
                    "act without steps no longer starts a turn",
                    "`act` with no steps only reads the screen again and, like look, starts no turn and keeps no screen on. status adds `screen_off.input_via`, saying what the input verdict rests on; last_wake is worded in the reader's language and logs are in English.",
                    null),
            ),
        ),
        Release(
            versionCode = 79,
            versionName = "2.0.2-beta2",
            items = listOf(
                Item(Kind.NEW, Audience.USER, "示教与笔记的导入导出",
                    "示教、agent 存的脚本、笔记和习惯可以分享给其他设备、保存为文件，或从文件和其他应用分享导入；导入前显示内容和同名冲突，可选保留两份、替换或跳过。导出不含令牌、配对信息和截图。",
                    "Import and export routines",
                    "Share routines, agent-saved scripts, notes and habits to another device, save them to a file, or import them from a file or another app's share. Contents and name clashes are shown before importing, with keep both, replace or skip. Exports never include tokens, pairing data or screenshots.",
                    Route.KeptShare),
                Item(Kind.IMPROVED, Audience.BOTH, "过热保护阈值上调",
                    "过热保护各档整体上调 2°C：电池 45°C（系统热状态为中度时 42°C）起才降负载，46°C 暂停文字识别，47°C 自动停止；日常发热不再过早降级。",
                    "Higher overheat thresholds",
                    "Every overheat tier moved up 2°C: load throttling starts at 45°C battery (42°C at moderate thermal status), OCR pauses at 46°C and auto-stop trips at 47°C, so normal warmth no longer throttles early.",
                    null),
                Item(Kind.IMPROVED, Audience.BOTH, "副屏输入中文更可靠",
                    "中文等文字改由屏幕服务以系统 shell 身份写入剪贴板再粘贴，不再要求 Agent-VScreen 或 agent 客户端在前台；粘贴后恢复原来的剪贴板，不弹系统剪贴板预览。网页里读不到焦点的输入框也能输入中文；熄屏时改用输入框自己的粘贴。没有独立焦点的副屏（Android 14 以下）在按键和粘贴时临时获得焦点。",
                    "More reliable text input on the screen",
                    "Chinese and other text is put on the clipboard by the screen service as the system shell and pasted, so neither Agent-VScreen nor the agent's app needs to be in front; the original clipboard is restored afterwards and the system clipboard preview is not shown. Web boxes that hide their focus now take Chinese too, and with the phone screen off the box's own paste is used. A screen without its own focus (before Android 14) gets the focus for keys and pastes.",
                    null),
                Item(Kind.NEW, Audience.AGENT, "type 可指定输入方式",
                    "`type \"文字\" paste|keys|a11y` 指定走粘贴、按键或无障碍；框里显示了字但应用没收到时用 paste。type 现在在按键和粘贴时也会替换框里原有的字（type+ 追加）。输入失败时回复里给出下一步怎么做。",
                    "type can name its way in",
                    "`type \"text\" paste|keys|a11y` uses the paste, key events or accessibility; use paste when the box shows the text but the app did not take it. type now also replaces what the box holds when it goes in by keys or a paste (type+ appends). A failed input says what to try next.",
                    null),
                Item(Kind.IMPROVED, Audience.BOTH, "按需模式用完自动关闭",
                    "服务为按需启动时，agent 用完后约 20 秒关闭副屏和上面的应用，随后停止服务；本机 agent 发出命令或预约时间到时仍会自动启动。你接管或查看副屏时不会关闭，首页和通知会写明保持运行的原因。",
                    "On demand shuts down when finished",
                    "When the service runs on demand, the background screen and its apps close about 20 seconds after the agent is finished, then the service stops; a local agent's command or a booked time still starts it. Nothing closes while you control or view the screen, and the home page and notification say what keeps it running.",
                    null),
            ),
        ),
        Release(
            versionCode = 78,
            versionName = "2.0.2-beta1",
            items = listOf(
                Item(Kind.IMPROVED, Audience.BOTH, "交还的应用恢复全屏",
                    "接管或交给你期间应用被开成小窗、分屏或画中画后，交还时会自动恢复为全屏，副屏不再残留缩小的窗口和阴影；从分屏交还只移走这一个应用，另一半留在主屏。",
                    "Handed-back apps return full screen",
                    "An app you used as a floating window, in split screen or picture-in-picture is made full screen again when it comes back to the background screen, with no small window or shadow left behind. Handing back from split screen moves only that app; the other half stays on the main screen.",
                    null),
                Item(Kind.IMPROVED, Audience.USER, "移到主屏后可直接交还",
                    "在全屏页点“移到主屏”后，应用记为在你手上，可从悬浮窗、首页或通知交还；不再被误记为 AI 的操作。",
                    "Hand back after Move to main screen",
                    "After Move to main screen on the full-screen page the app is marked as yours and can be handed back from the floating window, home or the notification; it is no longer filed as the AI's own move.",
                    null),
            ),
        ),
        // 2.0.1: the stable build of 2.0.1-beta1 and -beta2 (same code); upgraders from 2.0.0 see those two entries.
        Release(
            versionCode = 77,
            versionName = "2.0.1",
            items = emptyList(),
        ),
        Release(
            versionCode = 76,
            versionName = "2.0.1-beta2",
            items = listOf(
                Item(Kind.NEW, Audience.USER, "日语界面，语言默认跟随系统",
                    "新增日语界面。语言默认跟随系统：日语系统显示日语，中文系统显示中文，其它显示英文；可在设置 > 通用里改。",
                    "Japanese UI, language follows the system",
                    "Added a Japanese UI. The language follows the system by default: Japanese, Chinese, or English otherwise; change it in Settings > General.",
                    null),
                Item(Kind.IMPROVED, Audience.USER, "界面用语更规范",
                    "状态、设置项和说明改用系统设置的标准说法：服务模式叫常驻运行、按需启动、关闭，状态统一为运行中、待机、已连接等；示教、监视、接入消息、接入码等名称全局统一，不再用拟人和口语说法。中文、英文、日语含义一致。",
                    "Clearer, standard wording",
                    "Statuses, settings and descriptions use standard system wording: the service modes are Always running, On demand and Off, and states read Running, Standby, Connected and so on. Routines, watches, setup messages and setup codes are named the same everywhere. Chinese, English and Japanese match.",
                    null),
                Item(Kind.IMPROVED, Audience.USER, "设置更简洁，页面对齐统一",
                    "接入功能只在接入页，设置里不再重复；通用排在识别与录制前面。各页标题、边距和分组标题对齐一致；首页滑动后状态胶囊收成小圆点，不再挤掉标题；“全部记录”等入口带箭头；输入框字号统一；任务详情只显示真实截图。",
                    "Cleaner settings and consistent layout",
                    "Connection features live only on the Connect tab; General now comes before Recognition. Page titles, edges and section headers line up across tabs; the home status pill shrinks to a dot when scrolled so the title stays readable; entries like \"All records\" show an arrow; input fields use one text size; task details show only real frames.",
                    null),
            ),
        ),
        Release(
            versionCode = 75,
            versionName = "2.0.1-beta1",
            items = listOf(
                Item(Kind.IMPROVED, Audience.USER, "过长的列表自动折叠",
                    "接入页的 agent、设置里的令牌、agent 页的临时许可和预约、盯守，太长时只显示前几项，点“还有 N 个”展开。接入页按最近使用排在前面。",
                    "Long lists fold",
                    "Connected agents, tokens, temporary allowances, bookings and watches show their first few rows when long; tap \"N more\" to see the rest. Connected agents are listed most recently used first.",
                    Route.Connect),
                Item(Kind.NEW, Audience.USER, "关于项目和快捷反馈",
                    "设置里新增“关于项目”，直达 GitHub 仓库。诊断页可以一键去 GitHub 提问题：诊断信息会先去掉 IP、域名、邮箱和令牌样的字符串，再填进 issue，完整版复制到剪贴板。",
                    "About and quick feedback",
                    "Settings has a new About row that opens the GitHub repository. The diagnostics page can open a GitHub issue in one tap: IPs, host names, emails and token-like strings are removed first, and the full report is copied to the clipboard.",
                    null),
                Item(Kind.NEW, Audience.BOTH, "令牌有效期可选与敏感剪贴板",
                    "新令牌默认长期有效，接入向导里可改为 30 天、7 天或 1 天；命令行、HTTP 和 Operit 还可选 10 分钟单次接入码（avc_），让令牌不进聊天记录和命令历史；复制令牌、接入码和登录链接时自动标记 Android IS_SENSITIVE 隐藏剪贴板预览。",
                    "Selectable token lifetime and sensitive clipboard",
                    "New tokens are permanent by default; the wizard can set 30, 7 or 1 day instead. CLI, HTTP and Operit can also use a 10-minute single-use code (avc_) so the token stays out of chat logs and shell history; copied tokens, codes and login URLs are marked IS_SENSITIVE to hide clipboard previews.",
                    Route.Connect),
                Item(Kind.IMPROVED, Audience.USER, "公网 MCP 配对、OAuth CIMD、空闲关闭与配对隔离",
                    "配对确认卡显示来源地址，同时打开的卡片满额后新请求排队并可用配对码找回；新增可选 3 分钟严格配对窗口，24 小时空闲关闭仅计已认证流量；支持 OAuth 2.1 CIMD（固定已校验 IP + 原主机名 TLS 防 DNS 重绑定，确认卡绿标显示已验证元数据文档来源域名）、同 CIMD URL 独立配对授权与任务隔离、仅设备码重启持久化、RFC 9207 iss 与 30 秒刷新宽限。",
                    "Public MCP pairing, OAuth CIMD, idle close and per-pairing isolation",
                    "Pairing cards show the source address, and requests beyond the open-card limit queue and can be found by code; added an optional 3-minute strict pairing window and authenticated-only 24h idle close; added OAuth 2.1 CIMD (pinned validated-IP TLS with original hostname verification and a verified metadata document domain badge), per-pairing grant and task isolation under shared CIMD URLs, device-only persistence across restarts, RFC 9207 iss, and a 30s refresh retry grace window.",
                    Route.PublicAccess),
                Item(Kind.NEW, Audience.BOTH, "MCP 2026-07-28 双栈、Tasks 扩展与幂等加固",
                    "同时支持无状态 MCP 2026-07-28（server/discover、扁平 ext-tasks 创建/内联结果/原子取消与多步 act 安全续跑）及旧版 initialize 客户端；HTTP 分块 SSE、幂等先查后淘汰、特权服务（协议 19）全事务 UID 强校验与 EXEC 白名单（运行时零 sh -c）。",
                    "Dual-stack MCP 2026-07-28, Tasks extension and idempotency hardening",
                    "Supports both stateless MCP 2026-07-28 (server/discover, flat ext-tasks descriptors with inline terminal results, atomic cancellation, and safe multi-step act continuation) and legacy initialize clients, alongside chunked SSE, lookup-before-evict idempotency, privileged service (protocol 19) UID verification on all transactions, and EXEC allowlisting with zero runtime sh -c.",
                    null),
                Item(Kind.NEW, Audience.BOTH, "付款确认与屏幕文字防注入隔离",
                    "在付款页点确认按钮时按当前同页实时观测自动升为付款强确认；所有第三方屏幕文本、Toast 与回读均经 ScreenText 清洗隔离，与系统说明字段（system_text）严格分离。",
                    "Payment confirmation and screen-text isolation",
                    "Apps automatically escalate confirmation taps to MONEY confirmation using live same-page payment context; third-party screen text, toasts, and readbacks are sanitized via ScreenText and strictly separated from platform system_text.",
                    null),
                Item(Kind.IMPROVED, Audience.BOTH, "熄屏输入路由、保活与两段式过热保护",
                    "新增熄屏三档策略（保持亮屏 / 需要时点亮 / 不亮屏优先无障碍路由），唤醒后直测目标副屏可交互再输入且隔离普通保亮锁与唤醒锁；只读命令不重开回合；过热保护改为两段式温控迟滞与可关闭自动停止开关，并由 LoopWatchdog 托管后台循环防静默失活。",
                    "Screen-off input routing, keep-awake and two-stage thermal protection",
                    "Added three screen-off modes (keep screen on, wake when needed, stay off with accessibility routing), direct virtual-display readiness checks after wake with separate keep-on and wake locks, passive read-only commands that do not reopen turns, two-stage thermal hysteresis with an optional hard-stop toggle, and LoopWatchdog supervision for background loops.",
                    Route.Thermal),
                Item(Kind.NEW, Audience.BOTH, "Shizuku 兼容分支与 Root 回退",
                    "三层动态发现官方 Shizuku、Sui、AXManager、Nightzuku、Shevery 等兼容分支，并加固 API 36/37 Root 回退体验。",
                    "Shizuku fork compatibility and Root fallback",
                    "Three-tier dynamic discovery for Shizuku, Sui, AXManager, Nightzuku, Shevery, and compatible forks alongside hardened API 36/37 Root fallback.",
                    Route.Setup),
            ),
        ),
        Release(
            versionCode = 74,
            versionName = "2.0.0",
            items = listOf(
                Item(Kind.NEW, Audience.BOTH, "任务中保持亮屏",
                    "有些手机上副屏会随主屏一起休眠，手机自动熄屏后 agent 的任务就停住了。设置里新增“任务中保持亮屏”（默认关）：只在 agent 任务进行时让屏幕不自动熄灭（可以变暗），任务结束立刻恢复；按电源键熄屏仍然有效。",
                    "Keep screen on during tasks",
                    "On some phones the background screen sleeps with the main one, so an agent's task stops when the phone times out. New setting (off by default): the phone screen does not time out (it may dim) only while an agent task runs, and is let go when it ends; the power button still turns it off.",
                    null),
                Item(Kind.IMPROVED, Audience.BOTH, "更多手机能熄屏运行",
                    "建副屏时，系统不给“锁屏时也可用”这项权限，就不再连带丢掉“副屏单独供电”，熄屏后副屏仍能单独保持唤醒。诊断和状态里会列出被系统拒绝的副屏选项和原因。",
                    "Screen-off running on more phones",
                    "When the system refuses the always-unlocked option for the background screen, it no longer also loses its own power group, so it can still stay awake with the phone screen off. Diagnostics and status list the display options the system refused, and why.",
                    null),
            ),
        ),
        Release(
            versionCode = 73,
            versionName = "2.0.0-beta16",
            items = listOf(
                Item(Kind.IMPROVED, Audience.AGENT, "输入后等待文字、MCP 工具表与短回复更精简准确",
                    "type 后写 until text:同内容超时时会明确说明输入已成功且条件写错；MCP tools/list 去掉重复描述并隐藏旧写法（zoom/frames）；短回复和差异回复的 structuredContent 只带展示出的元素，meter 增加 structured 体积统计；launch 只列最近用过的 5 个段名。",
                    "Cleaner replies, MCP tool list and type-wait diagnostics",
                    "until text: matching only the box just typed into now states that typing succeeded and why the wait missed; MCP tools/list removes duplicated descriptions and hides old forms (zoom/frames); short and diff replies carry only shown elements in structuredContent with structured size in meter; launch lists only the 5 most recently used segment names.",
                    null),
                Item(Kind.IMPROVED, Audience.AGENT, "元素融合、录像回看、色块与路径回顾修复",
                    "列表行左侧图标被 OCR 误读成 1–2 个字符时归并到行内，不再污染元素表和 collect；look --last 复用与【这段时间】相同的明显变化阈值，静止页不再被闪烁光标填满；spots 过滤无障碍文字并按屏幕比例设定大小范围；task recap 对控制流容器使用简短标记且不切在括号中间；修正英文模式标点与跨 agent 共享说明。",
                    "Cleaner element fusion, replay dedup, spots, recap and English text",
                    "1–2 char OCR icon noise inside clickable list rows is absorbed so it no longer pollutes [Now] or collect; look --last shares [Meanwhile]'s clear-change filter so blinking cursors no longer fill still stretches; spots skips accessibility text and scales size bounds to the screen; task recap records compact control-flow markers without cutting inside brackets; English outputs remove stray fullwidth punctuation and clarify shared notes/segments.",
                    null),
            ),
        ),
        Release(
            versionCode = 72,
            versionName = "2.0.0-beta15",
            items = listOf(
                Item(Kind.IMPROVED, Audience.USER, "待处理的倒计时会走了",
                    "首页和提问页上“还剩几分钟”之前一直停在打开时的数字，现在每秒更新。",
                    "The waiting countdown runs",
                    "The time left on the home page and the question page stayed at the number shown when it opened; it now updates every second.",
                    null),
                Item(Kind.IMPROVED, Audience.USER, "“关闭”服务后 App 真正退出",
                    "首页电源按钮选“关闭”并离开 App 后，进程会结束、从最近任务里消失。开着无障碍时，系统会马上为它单独拉起一个空闲进程，不运行任何服务。",
                    "Turning the service off really ends the app",
                    "After Off and leaving the app, its process ends and it leaves the recents list. With accessibility on, Android starts an idle process for that alone; no service runs.",
                    null),
                Item(Kind.IMPROVED, Audience.USER, "权限说明更准确",
                    "说清了支付和“临时免确认支付”的关系、“每次确认”的应用也能选本轮或今天内，以及经公网接入的 agent 任何档位都不能做系统操作。",
                    "Clearer permission notes",
                    "Says how payments relate to Payments without confirmation, that confirm-every-time apps also take This turn / Today, and that agents over the public internet never get system actions.",
                    Route.Security),
                Item(Kind.IMPROVED, Audience.AGENT, "esc、输入和等待时限的回复更准",
                    "key esc 在不处理 Esc 的页面上会接着按 back 并说明；输入后读不到输入框但画面变了时，回复“未确认”而不是 TYPE_FAILED；等用户时写的有效期和请求本身一致（演示 15 分钟）；swipe/drag 末尾的裸数字当作毫秒时长。",
                    "Truer replies for esc, typing and waiting times",
                    "key esc on a page that ignores Esc goes on to press back and says so; when no input box can be read after typing but the picture changed, the reply says unconfirmed instead of TYPE_FAILED; the waiting block gives the request's own expiry (a demonstration waits 15 minutes); a last bare number in swipe/drag is the duration in ms.",
                    null),
            ),
        ),
        Release(
            versionCode = 71,
            versionName = "2.0.0-beta14",
            items = listOf(
                Item(Kind.IMPROVED, Audience.USER, "agent 的名字不再被截断",
                    "agent 自己报的名字现在完整保存（之前公网接入的超过 16 个字会被截掉，已自动补回）；地方不够时单行滚动显示。",
                    "Agent names are no longer cut",
                    "The name an agent gives itself is now kept in full (public ones were cut at 16 characters before and have been restored); where space is short it scrolls on one line.",
                    Route.Connect),
                Item(Kind.IMPROVED, Audience.USER, "Cloudflare 第 4 步配上了截图",
                    "添加公网域名这一步配了三张标注截图：隧道里的“路由”标签和“添加路由”、选“已发布的应用程序”、表单每一格填什么。",
                    "Screenshots for Cloudflare step 4",
                    "The add-hostname step now has three annotated screenshots: the tunnel's Routes tab and Add route, picking Published application, and what goes in each field.",
                    Route.PublicAccess),
            ),
        ),
        Release(
            versionCode = 70,
            versionName = "2.0.0-beta13",
            items = listOf(
                Item(Kind.IMPROVED, Audience.USER, "公网设置步骤直接显示在页面上",
                    "选好公网通道后，开通步骤直接列在页面上，令牌和域名就在对应步骤里填。每步都有直达后台页面的按钮和官方文档链接；Cloudflare 步骤配了标注截图（点开可放大），并说明了不要进“网络 › 路由”、安装页一直转圈是正常的。",
                    "Public setup steps right on the page",
                    "Once a public channel is picked, its setup steps are listed on the page with the token and domain fields inside their steps. Every step has a button straight to the dashboard page and a link to the official docs; the Cloudflare steps have annotated screenshots (tap to enlarge) and say not to use Networking › Routes and that the spinning install page is expected.",
                    Route.PublicAccess),
                Item(Kind.NEW, Audience.USER, "Agent 在等你时，屏幕顶部会提示",
                    "Agent 发来确认、提问或示教请求时，除了通知，手机屏幕顶部还会出现一个紫色提示条“Agent 在等你处理”，通知静音时也看得到；点它打开首页的“待处理”。",
                    "A bar at the top when an agent waits for you",
                    "When an agent sends a confirmation, question or lesson request, besides the notification a purple bar \"An agent is waiting for you\" shows at the top of the screen, visible even with silent notifications; tap it to open Waiting for you on the home page."),
                Item(Kind.IMPROVED, Audience.USER, "云端 agent 的接入说明更清楚",
                    "给云端 agent 的接入的话改写了：先讲清令牌只能在手机上批准配对后拿到、不能自己编，401 只是还没配对；再按 agent 能做什么分成四种接法（网页添加连接器 / 自己改配置 / 设备码配对，带完整地址和示例请求 / 做不到就直说）。",
                    "Clearer connect message for cloud agents",
                    "The message for cloud agents is rewritten: first that a token only comes from approving the pairing on the phone and must never be made up, and that a 401 just means not paired yet; then four ways by what the agent can do (connector added in web settings / own config / device pairing with every URL and a sample request / say it can't)."),
                Item(Kind.IMPROVED, Audience.AGENT, "请求在手机上等用户时，回复会直接说明",
                    "需要用户在手机上确认、回答或演示时，回复的 next 是 user_on_phone，并带【等用户】一段和 user_action：说明请求已发到手机、用户可能没看到通知，给出一句可直接发给用户的话（告诉他点哪里），然后等用户说好了再原样重发，不要绕。guide 新增“什么时候找用户”。",
                    "Replies say when a request waits for the user on the phone",
                    "When the user must confirm, answer or demonstrate on the phone, next is user_on_phone and the reply carries a [Waiting for the user] block and user_action: the request is on the phone, the user may not have seen the notification, here is a line to send them (saying where to tap); wait until they say it's done, then resend unchanged instead of going around it. The guide has a new When to turn to the user section."),
            ),
        ),
        Release(
            versionCode = 69,
            versionName = "2.0.0-beta12",
            items = listOf(
                Item(Kind.IMPROVED, Audience.USER, "公网设置指南里直接填写",
                    "Cloudflare 和 ngrok 指南的每一步里就能粘贴令牌和域名，复制后回来点“粘贴并保存”，不用退出指南。",
                    "Fill in right in the public setup guide",
                    "In the Cloudflare and ngrok guides, paste the token and domain in the step that asks for them: copy, come back and press Paste and save, without leaving the guide.",
                    Route.PublicAccess),
                Item(Kind.IMPROVED, Audience.USER, "关闭就是彻底关闭",
                    "服务选“关闭”后，公网、远程、定时和副屏服务都停掉，离开应用后进程也退出，后台什么都不留；再打开时之前开着的公网自动恢复。",
                    "Off means off",
                    "Choosing Off stops public and remote access, schedules and the screen service, and the app's process ends once you leave it; public access that was on comes back when you turn the service on again.",
                    null),
                Item(Kind.IMPROVED, Audience.USER, "过热保护",
                    "手机过热时自动停止工作，发热时暂停读屏和后台识别；降温后在首页电源菜单恢复。agent 会被告知是降温暂停，不是故障。",
                    "Heat protection",
                    "When the phone overheats, work stops; while it is hot, screen reading and background recognition pause. Resume from the power menu on Home once it cools. Agents are told it is a cool-down pause, not a fault.",
                    null),
                Item(Kind.IMPROVED, Audience.USER, "返回键和读屏更可靠",
                    "副屏上的返回键按系统导航的方式发出；读屏不再因“忙”频繁换用备用引擎；被上层页面盖住的字不再算作在屏上；小的界面变化（按钮文字、菜单）也算“有变化”；拖动结果按元素判断；正在播放视频的应用冻不住时说明原因。",
                    "Back key and screen reading more reliable",
                    "Back on the screen is sent the way system navigation sends it; screen reading no longer falls back to the spare engine when busy; words covered by a page on top no longer count as shown; small changes (a button label, a menu) count as a change; drag results are judged by the elements; an app playing video that cannot be paused says why.",
                    null),
                Item(Kind.IMPROVED, Audience.AGENT, "步骤写法",
                    "repeat N: 一步 可以不加花括号；文字偏移的第二个数可以不带正负号（tap 热门 +186,0）；type 在没有焦点的输入框时不再动用户剪贴板，直接报 TYPE_FAILED。",
                    "Step forms",
                    "repeat N: <one step> works without braces; the second number of a word offset may go without a sign (tap Hot +186,0); type with no focused input box no longer touches the user's clipboard and reports TYPE_FAILED.",
                    null),
            ),
        ),
        Release(
            versionCode = 68,
            versionName = "2.0.0-beta11",
            items = listOf(
                Item(Kind.NEW, Audience.USER, "agent 申请提权",
                    "agent 可以说明原因，申请临时或永久的更高许可；手机上指纹确认，可选本轮任务内、今天内或永久。命令遇到“不允许”的类别时也用同一张确认卡，不再直接永久放开。",
                    "Agents ask for permission",
                    "An agent can ask, with a reason, for temporary or permanent extra permission; you confirm by fingerprint and pick this turn, today or permanently. A command that meets a Not allowed class uses the same card instead of widening permanently.",
                    null),
                Item(Kind.NEW, Audience.USER, "公网 MCP 新增 Cloudflare 和 ngrok",
                    "除 Tailscale Funnel 外，可选用自己域名的 Cloudflare Tunnel，或免费账号自带固定域名的 ngrok。每种通道都有分步设置指南、连接状态和公网自检。",
                    "Public MCP over Cloudflare and ngrok",
                    "Besides Tailscale Funnel, use Cloudflare Tunnel with your own domain, or ngrok with the free static domain. Each channel has a step-by-step guide, live connection status and a public self-test.",
                    null),
                Item(Kind.IMPROVED, Audience.USER, "过期的请求自动消失",
                    "等你处理里过期的确认和提问会按时自动移除。",
                    "Expired requests leave on their own",
                    "Expired confirmations and questions now leave 等你处理 on time.",
                    null),
                Item(Kind.IMPROVED, Audience.USER, "接入向导显示连接状态",
                    "最后一步显示等待连接、待批准配对或已连上，并有“完成”按钮；接入页列出等待批准的云端配对。",
                    "Connect wizard shows status",
                    "The last step shows waiting, pairing to approve or connected, with a Done button; the Connect page lists cloud pairings waiting for approval.",
                    null),
                Item(Kind.NEW, Audience.USER, "云端 agent 无需浏览器配对",
                    "支持标准设备码配对：没有浏览器的云端或命令行 agent 告诉你配对码，你在手机弹出的卡片上核对批准即可。浏览器授权页批准后会保留可复制的回调地址。",
                    "Cloud agents pair without a browser",
                    "Standard device-code pairing: an agent without a browser gives you a code and you approve it on the card the phone shows. The browser page now keeps a copyable callback address after approval.",
                    null),
                Item(Kind.IMPROVED, Audience.USER, "给 agent 的回复默认英文",
                    "agent 收到的回复、错误和诊断默认用英文，更省 token 也更好解析；屏幕原文不翻译。可在 设置 › 通用 改回跟随界面语言。",
                    "Replies to agents in English by default",
                    "Replies, errors and diagnostics for agents are in English by default; screen text is never translated. Settings › General can switch back to the app language.",
                    null),
                Item(Kind.IMPROVED, Audience.USER, "权限执行更严",
                    "坐标点击也会识别付款按钮；强行停止应用需要确认，清空搜索不再多问；高频操作在一段操作中途也会拦下；你调低权限时同时收回临时许可；公网 agent 的权限取配对时和当前设置中较小的一方。",
                    "Permissions enforced more strictly",
                    "Coordinate taps are checked for payment buttons; force stop asks while clearing a search no longer does; the action-rate limit also stops a stretch midway; lowering permissions also ends temporary allows; a public agent gets the smaller of what it was paired with and what is set now.",
                    Route.Security),
                Item(Kind.IMPROVED, Audience.USER, "拖动和暂停的判断",
                    "关掉一排相似标签中的一个时，结果不再误报为“留在落点/移到别处”；在荣耀等机型上能核实应用是否已暂停。",
                    "Drag and pause results",
                    "Closing one of a row of similar tabs is no longer reported as stayed or moved; pausing an app can be verified on HONOR and similar phones.",
                    null),
            ),
        ),
        Release(
            versionCode = 67,
            versionName = "2.0.0-beta10",
            items = listOf(
                Item(Kind.IMPROVED, Audience.USER, "设置重新分组",
                    "设置按 接入、权限、副屏、识别与录制、通用、更新、记录与诊断 分组；agent 页的分项权限默认收起。",
                    "Settings regrouped",
                    "Settings are grouped into Connections, Permissions, Background screen, Recognition and recording, General, Updates, Records and diagnostics; the per-action table on an agent page is folded by default.",
                    null),
                Item(Kind.IMPROVED, Audience.USER, "用语更规范",
                    "权限类别改为 应用操作、敏感操作、不可撤销操作、支付、系统操作、高频操作；帮助、确认页和通知的说明同步改写。",
                    "Clearer wording",
                    "Permission rows are now App actions, Sensitive, Irreversible, Payments, System and High action rate; help, confirmation and notification texts rewritten to match.",
                    Route.Security),
            ),
        ),
        Release(
            versionCode = 66,
            versionName = "2.0.0-beta9",
            items = listOf(
                Item(Kind.NEW, Audience.USER, "每个 agent 一张权限表",
                    "档位改为 只看 / 稳妥 / 省心 / 全权 / 自定义；每一类操作都能单独设为 允许、问我 或 不允许，改过的行有标记，可一键恢复。",
                    "One permission table per agent",
                    "Levels are now Look only / Steady / Easy / Full / Custom; each kind of action can be set to Allowed, Ask me or Not allowed, changed rows are marked and can be restored.",
                    Route.Connect),
                Item(Kind.IMPROVED, Audience.USER, "确认更轻",
                    "放宽权限和付钱用指纹，其它确认轻点“允许”即可，并可选“这一轮任务内”或“今天”不再问。",
                    "Lighter confirmations",
                    "A fingerprint only to widen what an agent may do or to pay; everything else is one tap on Allow, optionally for this run or today.",
                    Route.Security),
                Item(Kind.IMPROVED, Audience.USER, "接入页不再卡",
                    "修复接入新 agent 时不停生成令牌的问题，并自动清理之前多出来的；令牌和记录列表改为按需加载。",
                    "Connect page no longer lags",
                    "Fixed new-agent setup creating tokens in a loop and removed the extra ones; token and record lists load on demand.",
                    Route.Tokens),
                Item(Kind.IMPROVED, Audience.BOTH, "公网接入更顺",
                    "云端第 4 步也给出“给 agent 的话”；授权码 10 分钟内有效；配对默认档位不再是只看；锁定提醒不重复；诊断里能看到来源地址。",
                    "Smoother public access",
                    "Cloud step 4 gives a message for the agent too; auth codes last 10 minutes; pairing no longer defaults to look-only; lockout alerts don't repeat; diag shows the source address.",
                    Route.PublicAccess),
                Item(Kind.IMPROVED, Audience.AGENT, "被拒时说清原因",
                    "某类操作被设为“不允许”时，回复写明是哪一类、去哪里改，不再提示公网接入去调系统权限。",
                    "Clear refusals",
                    "When a kind of action is not allowed, the reply names it and where the user changes it; public clients are no longer told to adjust system scope."),
            ),
        ),
        Release(
            versionCode = 65,
            versionName = "2.0.0-beta8",
            items = listOf(
                Item(
                    kind = Kind.NEW,
                    audience = Audience.USER,
                    zhTitle = "公网接入前提清单",
                    zhDetail = "开启前一次查全 5 项条件，每项一键处理，回到 App 自动重查；风险同意只需确认一次。",
                    enTitle = "Public access checklist",
                    enDetail = "Checks all 5 prerequisites at once with one-tap fixes, auto-recheck on return, and once-only risk consent.",
                    route = Route.PublicAccess,
                ),
                Item(
                    kind = Kind.NEW,
                    audience = Audience.USER,
                    zhTitle = "安全级别与一次授权",
                    zhDetail = "新增「标准 / 严格」安全级别；接入新 agent 时可直接选权限并用一次确认完成授权，详情页可随时调整。",
                    enTitle = "Security levels & one-shot grant",
                    enDetail = "Choose Standard or Strict security level, pick agent scope during onboarding in one confirmation, and edit scope anytime.",
                    route = Route.Security,
                ),
                Item(
                    kind = Kind.NEW,
                    audience = Audience.USER,
                    zhTitle = "版本更新日志",
                    zhDetail = "每次更新后首次打开显示本版变化，点击条目可直达对应功能；设置里可随时重看。",
                    enTitle = "In-app changelog",
                    enDetail = "Shows what changed on first launch after an update with clickable links to each feature; replayable in Settings.",
                    route = null,
                ),
                Item(
                    kind = Kind.NEW,
                    audience = Audience.USER,
                    zhTitle = "悬浮窗小窗开关",
                    zhDetail = "设置 › 悬浮窗新增「小窗显示按钮」和「点小窗自动放大」开关。",
                    enTitle = "Mini floating window toggles",
                    enDetail = "New Settings › Floating window switches for mini-window buttons and tap-to-expand.",
                    route = Route.FloatingWindow,
                ),
                Item(
                    kind = Kind.IMPROVED,
                    audience = Audience.BOTH,
                    zhTitle = "公网 HTTPS 证书与按来源限流",
                    zhDetail = "修复内置 Tailscale 在 Android 上无法签发 Funnel 证书的问题，开启以拿到证书为准；公网限额按客户端来源分桶，互不影响。",
                    enTitle = "Public HTTPS cert & per-source limits",
                    enDetail = "Fixed built-in Tailscale Funnel certificate issuance on Android and isolated public rate limits per client source.",
                    route = Route.PublicAccess,
                ),
                Item(
                    kind = Kind.IMPROVED,
                    audience = Audience.USER,
                    zhTitle = "接入页三种连接方式平级",
                    zhDetail = "本机、Tailscale、云端（公网 MCP）平级展示；新建 agent 选云端直接走清单，不发令牌。",
                    enTitle = "Peer connection methods",
                    enDetail = "This phone, Tailscale, and Cloud (Public MCP) sit at the same level; cloud onboarding uses the checklist without tokens.",
                    route = Route.Connect,
                ),
                Item(
                    kind = Kind.IMPROVED,
                    audience = Audience.AGENT,
                    zhTitle = "精确滑块搜索与观察后回复",
                    zhDetail = "seek 改为闭环搜索；--hold 先核实冻结再回复并事前拒绝系统进程；until 超时区分未出现、动作前已存在与 OCR 忙；系统 Toast 进入事件流；guide <主题> 等同 help <主题>。",
                    enTitle = "Closed-loop seek & observation-backed replies",
                    enDetail = "seek uses closed-loop search; --hold verifies freeze before replying and refuses system processes upfront; until separates absent / pre-existing / OCR busy; system Toasts feed into events; guide <topic> aliases help <topic>.",
                    route = null,
                ),
                Item(
                    kind = Kind.IMPROVED,
                    audience = Audience.USER,
                    zhTitle = "横屏悬浮窗几何与全屏切回",
                    zhDetail = "统一挖孔屏坐标系修复横屏偏移与边缘球丢失；全屏切回悬浮窗无任务动画，收小窗不盖灰。",
                    enTitle = "Landscape floating window & seamless return",
                    enDetail = "Unified display-cutout coordinates fix landscape offset and edge handle; returning from fullscreen drops task animation and keeps preview clear.",
                    route = Route.FloatingWindow,
                ),
            ),
        ),
        Release(
            versionCode = 64,
            versionName = "2.0.0-beta7",
            items = listOf(
                Item(
                    kind = Kind.NEW,
                    audience = Audience.BOTH,
                    zhTitle = "公网 MCP 接入",
                    zhDetail = "支持通过 Tailscale Funnel 让云端 MCP 客户端连接手机副屏，所有客户端需在手机上配对确认。",
                    enTitle = "Public MCP access",
                    enDetail = "Connect cloud MCP clients through Tailscale Funnel with on-phone pairing confirmation.",
                    route = Route.PublicAccess,
                ),
            ),
        ),
    )

    /** Releases newer than [lastSeenCode] (up to [currentCode]) filtered to user-visible items. */
    fun userReleasesSince(lastSeenCode: Int, currentCode: Int = BuildConfig.VERSION_CODE): List<Release> {
        if (lastSeenCode <= 0 || currentCode <= lastSeenCode) return emptyList()
        return releases
            .filter { it.versionCode in (lastSeenCode + 1)..currentCode }
            .mapNotNull { rel ->
                val kept = rel.items.filter { it.audience == Audience.USER || it.audience == Audience.BOTH }
                if (kept.isEmpty()) null else rel.copy(items = kept)
            }
            .sortedByDescending { it.versionCode }
    }

    /** Latest user-visible release (used for Settings › About › What's new replay). */
    fun allUserReleases(currentCode: Int = BuildConfig.VERSION_CODE): List<Release> =
        releases
            .filter { it.versionCode <= currentCode }
            .mapNotNull { rel ->
                val kept = rel.items.filter { it.audience == Audience.USER || it.audience == Audience.BOTH }
                if (kept.isEmpty()) null else rel.copy(items = kept)
            }
            .sortedByDescending { it.versionCode }

    /** Agent-facing changelog items added after [sinceCode] up to [currentCode]. */
    fun agentItemsSince(sinceCode: Int, currentCode: Int = BuildConfig.VERSION_CODE): List<Pair<Release, Item>> {
        if (currentCode <= sinceCode) return emptyList()
        return releases
            .filter { it.versionCode in (sinceCode + 1)..currentCode }
            .sortedBy { it.versionCode }
            .flatMap { rel ->
                rel.items
                    .filter { it.audience == Audience.AGENT || it.audience == Audience.BOTH }
                    .map { rel to it }
            }
    }

    /**
     * Pure selection logic for automatic post-upgrade display:
     * - Fresh install (`savedCode < 0 && !isExistingInstall`): returns empty (never pops on first install).
     * - Upgrade from a pre-changelog version (`savedCode == 0` or `savedCode < 0 && isExistingInstall`): shows releases at [currentCode].
     * - Upgrade between versions (`savedCode in 1 until currentCode`): shows all releases in `(savedCode..currentCode]`.
     * - Same or older version: returns empty.
     */
    fun selectAutoShow(savedCode: Int, isExistingInstall: Boolean, currentCode: Int): List<Release> = when {
        savedCode < 0 && !isExistingInstall -> emptyList()
        savedCode == 0 || (savedCode < 0 && isExistingInstall) -> userReleasesSince(currentCode - 1, currentCode)
        savedCode in 1 until currentCode -> userReleasesSince(savedCode, currentCode)
        else -> emptyList()
    }

    /**
     * Must run early in [com.kilon.agentvscreen.host.VScreenApp.onCreate] BEFORE [com.kilon.agentvscreen.api.ApiConfig.init],
     * so an empty `agent_vscreen_api` prefs file distinguishes a genuine fresh install from an upgrade over a
     * pre-changelog release (like beta7) that already populated its API token.
     */
    fun init(ctx: Context, currentCode: Int = BuildConfig.VERSION_CODE) {
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.contains(KEY_LAST_SEEN)) return
        val existing = isExistingInstall(ctx)
        prefs.edit().putInt(KEY_LAST_SEEN, if (existing) 0 else currentCode).apply()
    }

    /** Inspect prefs on home launch; records fresh install without showing, or returns releases to display after upgrade. */
    fun consumeLaunchAutoShow(ctx: Context, currentCode: Int = BuildConfig.VERSION_CODE): List<Release> {
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = prefs.getInt(KEY_LAST_SEEN, -1)
        val existing = if (saved < 0) isExistingInstall(ctx) else true
        val toShow = selectAutoShow(saved, existing, currentCode)
        if (saved < 0 && !existing) {
            // Fresh install: record current version silently so the next upgrade triggers the sheet.
            prefs.edit().putInt(KEY_LAST_SEEN, currentCode).apply()
        }
        return toShow
    }

    fun markSeen(ctx: Context, versionCode: Int = BuildConfig.VERSION_CODE) {
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_LAST_SEEN, versionCode)
            .apply()
    }

    private fun isExistingInstall(ctx: Context): Boolean {
        val pi = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0) }.getOrNull()
        if (pi != null && pi.lastUpdateTime > pi.firstInstallTime) return true
        val apiPrefs = ctx.getSharedPreferences("agent_vscreen_api", Context.MODE_PRIVATE)
        return apiPrefs.all.isNotEmpty()
    }

    fun versionNameOf(code: Int): String? =
        releases.firstOrNull { it.versionCode == code }?.versionName
}

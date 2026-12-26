package com.kilon.agentvscreen.ui

import com.kilon.agentvscreen.live.Live
import com.kilon.agentvscreen.live.LiveBoard
import com.kilon.agentvscreen.live.LiveLog
import com.kilon.agentvscreen.live.LiveMark
import com.kilon.agentvscreen.live.LivePainter
import com.kilon.agentvscreen.live.Shape
import com.kilon.agentvscreen.live.Spot
import android.graphics.Bitmap
import android.graphics.Canvas
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.io.FileOutputStream
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Renders the home page to a PNG (only when AVS_SHOTS is set) so the layout can be looked at without a phone. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = android.app.Application::class, qualifiers = "w411dp-h891dp-xxhdpi")
class ShotTest {
    @Test fun home() {
        val out = System.getenv("AVS_SHOTS") ?: return
        animateLook = false; Glass.blurOk = false
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        com.kilon.agentvscreen.host.AppLogger.init(app)
        com.kilon.agentvscreen.api.ApiConfig.init(app)
        com.kilon.agentvscreen.Changes.markSeen(app)
        runCatching { com.kilon.agentvscreen.core.BackgroundOperation.init(app) }.onFailure { println("BO init: $it") }
        // 1.4.0-beta3: two finished tasks, so 首页 shows 刚才 and 记录 shows the timeline.
        com.kilon.agentvscreen.core.TaskLog.init(app)
        val now = System.currentTimeMillis()
        File(app.filesDir, "tasks/log.jsonl").writeText(listOf(
            com.kilon.agentvscreen.core.TaskLog.Task(1, "s1", "claude", now - 3_600_000, now - 3_400_000, "查明天上海的天气", "com.android.settings", 9),
            com.kilon.agentvscreen.core.TaskLog.Task(2, "s2", "claude", now - 900_000, now - 600_000, null, "com.android.settings", 14, "STEP_MISSED", 1),
        ).joinToString("\n") { it.json().toString() } + "\n")
        // 1.3 beta3: the home page with a question waiting, and each second-level page.
        com.kilon.agentvscreen.host.UserAsk.create(app, com.kilon.agentvscreen.host.UserAsk.Kind.CHOOSE, "shot", "这周末你想先动哪块？", "",
            options = listOf("考研单词", "大创器件", "先歇着"))
        for (page in listOf("RECORDS", "LIVE", "SETTINGS", "LIFECYCLE", "CONNECT", "REMOTE", "PUBLIC", "TOKENS", "RULES", "SCHEDULES", "LESSONS", "LOG", "SETUP", "DIAG", "FEEDBACK", "HELP")) {
            val a = Robolectric.buildActivity(MainActivity::class.java, android.content.Intent().putExtra(MainActivity.EXTRA_PAGE, page)).setup().get()
            repeat(60) { ShadowLooper.idleMainLooper(); Thread.sleep(50) }
            val v = a.window.decorView
            val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
            v.draw(Canvas(b))
            FileOutputStream(File(out, "page-${page.lowercase()}.png")).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        run {
            val ask = com.kilon.agentvscreen.host.UserAsk.open.value.first { it.kind == com.kilon.agentvscreen.host.UserAsk.Kind.CHOOSE }
            val a = Robolectric.buildActivity(AskActivity::class.java, android.content.Intent().putExtra("id", ask.id)).setup().get()
            repeat(60) { ShadowLooper.idleMainLooper(); Thread.sleep(50) }
            val v = a.window.decorView
            val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
            v.draw(Canvas(b))
            FileOutputStream(File(out, "ask-choose.png")).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        run {
            val textAsk = com.kilon.agentvscreen.host.UserAsk.create(app, com.kilon.agentvscreen.host.UserAsk.Kind.TEXT, "shot", "这次要填什么收件地址？", "只用于这一步表单填写")
            val a = Robolectric.buildActivity(AskActivity::class.java, android.content.Intent().putExtra("id", textAsk.id)).setup().get()
            repeat(60) { ShadowLooper.idleMainLooper(); Thread.sleep(50) }
            val v = a.window.decorView
            val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
            v.draw(Canvas(b))
            FileOutputStream(File(out, "ask-text.png")).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            com.kilon.agentvscreen.host.UserAsk.answer(app, textAsk.id, false)
        }
        // 1.3 beta4: the hero when hidden (wakeable) and when agents are blocked.
        for ((name, blocked) in listOf("home-hidden" to false, "home-blocked" to true)) {
            com.kilon.agentvscreen.host.Prefs.setServiceOn(app, false)
            com.kilon.agentvscreen.host.Prefs.setBlocked(app, blocked)
            val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
            repeat(60) { ShadowLooper.idleMainLooper(); Thread.sleep(50) }
            val v = a.window.decorView
            val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
            v.draw(Canvas(b))
            FileOutputStream(File(out, "$name.png")).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        com.kilon.agentvscreen.host.Prefs.setBlocked(app, false)
        com.kilon.agentvscreen.host.Prefs.setServiceOn(app, true)
        for (night in listOf(false, true)) {
            if (night) org.robolectric.RuntimeEnvironment.setQualifiers("+night")
            val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
            repeat(60) { ShadowLooper.idleMainLooper(); Thread.sleep(50) }
            val v = a.window.decorView
            val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
            v.draw(Canvas(b))
            FileOutputStream(File(out, if (night) "home-dark.png" else "home.png")).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        // 1.4.0-beta4: the phone turned: stage and the rest side by side.
        org.robolectric.RuntimeEnvironment.setQualifiers("w840dp-h400dp-notnight")
        run {
            val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
            repeat(60) { ShadowLooper.idleMainLooper(); Thread.sleep(50) }
            val v = a.window.decorView
            val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
            v.draw(Canvas(b))
            FileOutputStream(File(out, "home-wide.png")).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}

/** The realtime page signed out, signing in, signed in, at work and after a fault, and the background screen's app list (only when AVS_SHOTS is set). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = android.app.Application::class, qualifiers = "w411dp-h891dp-xxhdpi")
class LiveShotTest {
    private fun shoot(name: String, a: android.app.Activity) {
        repeat(40) { ShadowLooper.idleMainLooper(); Thread.sleep(30) }
        val v = a.window.decorView
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        FileOutputStream(File(System.getenv("AVS_SHOTS")!!, "$name.png")).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> flow(of: Any, field: String) = of.javaClass.getDeclaredField(field).apply { isAccessible = true }.get(of) as kotlinx.coroutines.flow.MutableStateFlow<T>

    private val host = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(AppHost::class.java)) { _, _, _ -> null } as AppHost

    /** One page by itself, with what the app gives every page. */
    @androidx.compose.runtime.Composable
    private fun Hosted(page: @androidx.compose.runtime.Composable () -> Unit) = AvsTheme {
        val stack = top.yukonga.miuix.kmp.nav.core.rememberNavBackStack<Route>(Route.Main)
        androidx.compose.runtime.CompositionLocalProvider(LocalHost provides host, LocalNav provides Nav(stack) {}, LocalApp provides androidx.compose.runtime.remember { AppState() }) {
            top.yukonga.miuix.kmp.basic.Scaffold { _ -> page() }
        }
    }

    @androidx.compose.runtime.Composable
    private fun FakePage() = androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color(0xFFF1F2F6)).padding(top = 24.dp, start = 12.dp, end = 12.dp)) {
        androidx.compose.material3.Text("存储", fontSize = 12.sp, color = androidx.compose.ui.graphics.Color.Black)
        repeat(8) { i ->
            androidx.compose.foundation.layout.Spacer(androidx.compose.ui.Modifier.height(9.dp))
            androidx.compose.material3.Text(listOf("357.77 GB", "应用　　236.86 GB", "图片　　26.19 GB", "视频　　25.33 GB", "音频　　2.78 GB", "文档　　2.61 GB", "系统　　18.35 GB", "其他　　45.01 GB")[i], fontSize = if (i == 0) 20.sp else 10.sp, color = androidx.compose.ui.graphics.Color.DarkGray)
        }
    }

    @Test fun live() {
        System.getenv("AVS_SHOTS") ?: return
        animateLook = false; Glass.blurOk = false
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        com.kilon.agentvscreen.host.AppLogger.init(app)
        com.kilon.agentvscreen.api.ApiConfig.init(app)
        com.kilon.agentvscreen.Changes.markSeen(app)
        runCatching { com.kilon.agentvscreen.core.BackgroundOperation.init(app) }
        val account = flow<com.kilon.agentvscreen.live.LiveAccount.State>(com.kilon.agentvscreen.live.LiveProviders.all.first().account, "_state")
        val session = flow<com.kilon.agentvscreen.live.Live.State>(com.kilon.agentvscreen.live.Live, "_state")
        fun page() = Robolectric.buildActivity(MainActivity::class.java, android.content.Intent().putExtra(MainActivity.EXTRA_PAGE, "LIVE")).setup().get()
        val signedIn = com.kilon.agentvscreen.live.LiveAccount.State.In("someone@example.com", "pro", "Pro 200")
        val lines = listOf(
            com.kilon.agentvscreen.live.Live.Line(com.kilon.agentvscreen.live.Live.Who.USER, "打开系统设置，看看还剩多少存储空间"),
            com.kilon.agentvscreen.live.Live.Line(com.kilon.agentvscreen.live.Live.Who.MODEL, "正在打开设置里的存储页面"),
        )
        try {
            shoot("live-signed-out", page())
            account.value = com.kilon.agentvscreen.live.LiveAccount.State.Waiting
            shoot("live-signing-in", page())
            val net = flow<com.kilon.agentvscreen.live.LiveNet.State>(com.kilon.agentvscreen.live.LiveNet, "_state")
            net.value = com.kilon.agentvscreen.live.LiveNet.State.Good(com.kilon.agentvscreen.live.LiveWay.SHELL, com.kilon.agentvscreen.live.LiveNet.Vpn.OUT)
            shoot("live-signing-in-2", page())
            account.value = com.kilon.agentvscreen.live.LiveAccount.State.Out
            net.value = com.kilon.agentvscreen.live.LiveNet.State.Checking
            shoot("live-checking", page())
            net.value = com.kilon.agentvscreen.live.LiveNet.State.Bad(com.kilon.agentvscreen.live.LiveFault(com.kilon.agentvscreen.live.LiveFault.Kind.EXIT, "HTTP 403 unsupported_country_region_territory"), com.kilon.agentvscreen.live.LiveNet.Vpn.OUT)
            shoot("live-bad-exit", page())
            net.value = com.kilon.agentvscreen.live.LiveNet.State.Good(com.kilon.agentvscreen.live.LiveWay.SHELL, com.kilon.agentvscreen.live.LiveNet.Vpn.OUT)
            account.value = signedIn
            val log = flow<List<LiveLog.Entry>?>(LiveLog, "_entries")
            val say = { t: String -> Live.Line(Live.Who.USER, t) }; val hear = { t: String -> Live.Line(Live.Who.MODEL, t) }
            val day = 1_798_100_000_000L
            log.value = listOf(
                LiveLog.Entry(day, "skydive", 48, false, listOf(say("打开系统设置，看看还剩多少存储空间"), hear("还剩 154.23 GB，一共 512 GB。应用占得最多，236.86 GB。"))),
                LiveLog.Entry(day - 3_600_000, "skydive", 12, true, listOf(say("在地图里找附近评分最高的咖啡馆")), "用量已到上限，或已在别处使用"),
                LiveLog.Entry(day - 90_000_000, "skydive", 96, false, listOf(say("把明天 7:30 的闹钟打开"), hear("已打开明天 7:30 的闹钟"))),
            )
            val lang0 = com.kilon.agentvscreen.I18n.choice
            com.kilon.agentvscreen.I18n.choice = com.kilon.agentvscreen.I18n.Lang.ZH
            // The page makes the way out ready as it is shown; no test goes to the network.
            com.kilon.agentvscreen.live.LiveNet.javaClass.getDeclaredField("checkedAt").apply { isAccessible = true }.setLong(null, com.kilon.agentvscreen.core.Clock.monoMs() + 3_600_000L)
            shoot("live-ready", page())
            LiveDesk.text.value = "看看电池健康度，用了多久了"; LiveDesk.app.value = com.kilon.agentvscreen.core.AppCatalog.App("设置", "app.n0", true)
            shoot("live-ready-task", page())
            LiveDesk.text.value = ""; LiveDesk.app.value = null
            shoot("live-history", Robolectric.buildActivity(androidx.activity.ComponentActivity::class.java).setup().get().also { h -> h.setContent { Hosted { LiveHistoryPage() } } })
            // A running session on a drawn page: no test has a background screen.
            val marks = listOf(LiveMark("ring", Shape.Box(Spot(0.05f, 0.155f), Spot(0.95f, 0.27f)), LivePainter.colorOf("violet")),
                LiveMark("line", Shape.Line(listOf(Spot(0.2f, 0.62f), Spot(0.35f, 0.60f), Spot(0.5f, 0.63f), Spot(0.7f, 0.60f))), LivePainter.colorOf("red"), width = 0.01f),
                LiveMark("words", Shape.Words("应用占得最多，可以从这里清理", Spot(0.12f, 0.31f))), LiveMark(LiveBoard.SUBTITLE, Shape.Words("还剩 154.23 GB")))
            fun session(st: Live.State) = Robolectric.buildActivity(androidx.activity.ComponentActivity::class.java).setup().get().also { h ->
                Live.board.clear(); marks.forEach(Live.board::put)
                h.setContent { Hosted { SessionView(st, 100.dp, {}) { FakePage(); LiveLayer(marks, st.pointer, subtitles = false) } } }
            }
            val phone = flow<com.kilon.agentvscreen.core.BackgroundOperation.State>(com.kilon.agentvscreen.core.BackgroundOperation, "_state")
            phone.value = phone.value.copy(screenWidth = 1264, screenHeight = 2800)
            val working = Live.State(Live.Phase.WORKING, voice = true, mic = true, pointer = Live.Pointer(0.62f, 0.44f, false), since = 0L,
                lines = listOf(say("打开系统设置，看看还剩多少存储空间"), hear("正在打开设置里的存储页面"), Live.Line(Live.Who.MODEL, "还剩 154.23 GB，应用占得最", "c1", open = true)))
            shoot("live-session", session(working))
            // Spoken to: what shows the user that they are heard, that it thinks, and that it answers.
            val spoken = Live.Line(Live.Who.USER, "", "voice-1", clip = Live.Clip(3_400, listOf(18, 42, 77, 60, 35, 52, 88, 95, 70, 31, 20, 12, 40, 66, 84, 58, 39, 71, 90, 63, 44, 25, 48, 36, 22, 14)))
            session.value = Live.State(Live.Phase.STARTING, voice = true, mic = true, talk = Live.Talk.USER, since = 0L, lines = listOf(spoken))
            Live.sound.user = 0.75f
            shoot("live-voice-starting", page())
            shoot("live-voice-corrects", session(working.copy(talk = Live.Talk.USER, lines = listOf(spoken, hear("正在打开 Telegram"), spoken.copy(id = "voice-2", clip = Live.Clip(1_100, spoken.clip!!.bars.take(11)))))))
            Live.sound.user = 0f
            shoot("live-voice-thinking", session(working.copy(phase = Live.Phase.READY, talk = Live.Talk.PENDING, lines = listOf(spoken))))
            Live.sound.model = 0.8f
            shoot("live-voice-answers", session(working.copy(phase = Live.Phase.READY, talk = Live.Talk.MODEL, lines = listOf(spoken, hear("还剩 154.23 GB")))))
            Live.sound.model = 0f
            shoot("live-voice-ready", session(working.copy(phase = Live.Phase.READY, lines = emptyList())))
            session.value = Live.State()
            // Several things said at nearly the same place: none may cover another.
            val chatter = marks + listOf("先看应用占用" to 0.32f, "图片 26.19 GB" to 0.33f, "视频和音频加起来不到 30 GB，不用管" to 0.30f, "最后看系统" to 0.34f)
                .mapIndexed { i, (t, y) -> LiveMark("more$i", Shape.Words(t, Spot(0.15f + 0.05f * i, y))) }
            shoot("live-session-labels", Robolectric.buildActivity(androidx.activity.ComponentActivity::class.java).setup().get().also { h ->
                h.setContent { Hosted { SessionView(working, 100.dp, {}) { FakePage(); LiveLayer(chatter, working.pointer, subtitles = true) } } } })
            org.robolectric.RuntimeEnvironment.setQualifiers("+night")
            shoot("live-session-dark", session(working.copy(phase = Live.Phase.RETURNING)))
            org.robolectric.RuntimeEnvironment.setQualifiers("w891dp-h500dp-notnight-xhdpi")
            shoot("live-session-wide", session(working.copy(phase = Live.Phase.READY)))
            org.robolectric.RuntimeEnvironment.setQualifiers("w411dp-h891dp-notnight-xhdpi")
            com.kilon.agentvscreen.cmd.Call.with(com.kilon.agentvscreen.cmd.Call(Live.SESSION, "live:skydive", "Skydive")) {
                com.kilon.agentvscreen.host.UserAsk.create(app, com.kilon.agentvscreen.host.UserAsk.Kind.CONFIRM, "live-shot", "把这条消息发给妈妈吗？", "") }
            shoot("live-session-asks", session(working.copy(phase = Live.Phase.ASKING, voice = false, mic = false)))
            com.kilon.agentvscreen.host.UserAsk.reset()
            com.kilon.agentvscreen.I18n.choice = lang0
            session.value = Live.State(Live.Phase.STARTING, lines = listOf(say("打开系统设置")), since = 0L)
            shoot("live-starting", page())
            session.value = Live.State(lines = lines, fault = com.kilon.agentvscreen.live.LiveFault(com.kilon.agentvscreen.live.LiveFault.Kind.NO_ACCESS, "HTTP 403"))
            shoot("live-fault", page())
            val apps = listOf("设置", "日历", "地图", "相机", "音乐", "时钟", "天气", "浏览器", "Google Play 商店", "文件管理", "计算器").mapIndexed { i, n -> com.kilon.agentvscreen.core.AppCatalog.App(n, "app.n$i", true) }
            val catalog = com.kilon.agentvscreen.core.AppCatalog
            catalog.javaClass.getDeclaredField("cache").apply { isAccessible = true }.set(catalog, apps)
            @Suppress("UNCHECKED_CAST") val icons = catalog.javaClass.getDeclaredField("icons").apply { isAccessible = true }.get(catalog) as android.util.LruCache<String, Bitmap>
            apps.forEachIndexed { i, x -> icons.put(x.pkg, Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.HSVToColor(floatArrayOf(i * 32f, 0.5f, 0.85f))) }) }
            val home = Robolectric.buildActivity(androidx.activity.ComponentActivity::class.java).setup().get()
            home.setContent { AvsTheme { LiveHome {} } }
            shoot("live-home", home)
            home.window.decorView.let { v ->
                for (act in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) v.dispatchTouchEvent(android.view.MotionEvent.obtain(0L, 10L, act, 200f, 90f, 0))
            }
            shoot("live-home-touched", home)
            // The guidance itself: on the page it shows only with the privileged service there, which no test has.
            val was = com.kilon.agentvscreen.I18n.choice
            for (lang in listOf(com.kilon.agentvscreen.I18n.Lang.ZH, com.kilon.agentvscreen.I18n.Lang.EN, com.kilon.agentvscreen.I18n.Lang.ES)) {
                com.kilon.agentvscreen.I18n.choice = lang
                val help = Robolectric.buildActivity(androidx.activity.ComponentActivity::class.java).setup().get()
                help.setContent { AvsTheme { androidx.compose.runtime.CompositionLocalProvider(LocalHost provides host) {
                    androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.fillMaxSize().background(top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme.background).padding(24.dp),
                        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(28.dp)) {
                        StepRow(1, com.kilon.agentvscreen.tr(com.kilon.agentvscreen.S.live_step_background_screen), StepState.DONE)
                        for ((k, d) in listOf(com.kilon.agentvscreen.live.LiveFault.Kind.EXIT to "HTTP 403 unsupported_country_region_territory", com.kilon.agentvscreen.live.LiveFault.Kind.MEDIA to "WebRTC timeout"))
                            Trouble(com.kilon.agentvscreen.live.LiveFault(k, d), com.kilon.agentvscreen.live.LiveNet.Vpn.OUT, "Skydive", com.kilon.agentvscreen.tr(com.kilon.agentvscreen.S.live_help_try_again) to {})
                    }
                } } }
                shoot("live-help-${lang.name.lowercase()}", help)
            }
            com.kilon.agentvscreen.I18n.choice = com.kilon.agentvscreen.I18n.Lang.ZH
            // Long pages last: the app takes the size of the screen it finds.
            session.value = Live.State()
            org.robolectric.RuntimeEnvironment.setQualifiers("w411dp-h1300dp-xhdpi")
            shoot("live-ready-whole", page())
            // Only this plan has a choice of speed.
            account.value = com.kilon.agentvscreen.live.LiveAccount.State.In("someone@example.com", com.kilon.agentvscreen.live.skydive.SkydiveAccount.PRO_500, "Pro 500")
            com.kilon.agentvscreen.live.LivePrefs.setOption(app, com.kilon.agentvscreen.live.LiveProviders.all.first(), com.kilon.agentvscreen.live.LiveProviders.all.first().options.first(), "sd-ultrafast")
            shoot("live-ready-pro500", page())
            account.value = signedIn
            org.robolectric.RuntimeEnvironment.setQualifiers("+night")
            shoot("live-ready-whole-dark", page())
            org.robolectric.RuntimeEnvironment.setQualifiers("+notnight")
            com.kilon.agentvscreen.I18n.choice = was
            org.robolectric.RuntimeEnvironment.setQualifiers("w411dp-h2400dp-xhdpi")
            shoot("settings-whole", Robolectric.buildActivity(MainActivity::class.java, android.content.Intent().putExtra(MainActivity.EXTRA_PAGE, "SETTINGS")).setup().get())
        } finally {
            account.value = com.kilon.agentvscreen.live.LiveAccount.State.Out
            session.value = com.kilon.agentvscreen.live.Live.State()
            Live.board.clear()
        }
    }
}

/** The floating window in each state, on a fake page (only when AVS_SHOTS is set). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = android.app.Application::class, qualifiers = "w880dp-h420dp-xhdpi")
class OverlayShotTest {
    @Test fun states() {
        val out = System.getenv("AVS_SHOTS") ?: return
        animateLook = false; Glass.blurOk = false
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        com.kilon.agentvscreen.host.AppLogger.init(app)
        com.kilon.agentvscreen.api.ApiConfig.init(app)
        com.kilon.agentvscreen.Changes.markSeen(app)
        val base = com.kilon.agentvscreen.core.BackgroundOperation.State(ownerSessionId = "default", displayId = 5, screenWidth = 1080, screenHeight = 2340)
        val states = listOf(
            "acting" to base.copy(operating = true, titleText = "在比价蓝牙耳机", titleSession = "default"),
            "standby" to base,
            "takeover" to base.copy(takeoverSessionId = "default"),
            "stopped" to base.copy(userStopped = true),
            "live" to base.copy(ownerSessionId = Live.SESSION, operating = true, titleText = "看看还剩多少存储空间", titleSession = Live.SESSION),
        )
        Live.board.put(LiveMark("say", Shape.Words("还剩 154.23 GB，应用占得最多")))
        @Suppress("UNCHECKED_CAST") val live = Live.javaClass.getDeclaredField("_state").apply { isAccessible = true }.get(Live) as kotlinx.coroutines.flow.MutableStateFlow<Live.State>
        live.value = Live.State(Live.Phase.WORKING, voice = true, mic = true, talk = Live.Talk.MODEL)
        Live.sound.model = 0.8f
        com.kilon.agentvscreen.host.UserAsk.create(app, com.kilon.agentvscreen.host.UserAsk.Kind.CONFIRM, "shot", "副屏已经起来了，这次能正常看到这个提问框吗？", "")
        val a = Robolectric.buildActivity(androidx.activity.ComponentActivity::class.java).setup().get()
        val density = a.resources.displayMetrics.density
        Overlay.widthPx.floatValue = 150 * density
        a.setContent {
            AvsTheme {
            androidx.compose.foundation.layout.Row(androidx.compose.ui.Modifier.background(androidx.compose.ui.graphics.Color(0xFFE9EBF2)).padding(12.dp)) {
                states.forEach { (_, st) ->
                    OverlayContent(st) {
                        androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.White).padding(top = 48.dp, start = 10.dp, end = 10.dp)) {
                            repeat(9) { i ->
                                androidx.compose.material3.Text("搜索结果第 ${i + 1} 条：降噪耳机", fontSize = 9.sp, color = androidx.compose.ui.graphics.Color.DarkGray)
                                androidx.compose.foundation.layout.Spacer(androidx.compose.ui.Modifier.height(10.dp))
                            }
                        }
                    }
                }
                androidx.compose.foundation.layout.Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp)) {
                    DockTab(Mode.STANDBY, true, 0)
                    DockTab(Mode.STANDBY, true, 1)
                    DockTab(Mode.STANDBY, true, 2)
                }
            }
            }
        }
        repeat(20) { ShadowLooper.idleMainLooper(); Thread.sleep(30) }
        val v = a.window.decorView
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        FileOutputStream(File(out, "overlay.png")).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        Live.board.clear(); Live.sound.model = 0f; live.value = Live.State()
    }
}

/** 1.4.0-beta4: the request card of the one screen page, in each moment (only when AVS_SHOTS is set). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = android.app.Application::class, qualifiers = "w1200dp-h900dp-mdpi")
class RequestCardShotTest {
    @Test fun moments() {
        val out = System.getenv("AVS_SHOTS") ?: return
        animateLook = false; Glass.blurOk = false
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        com.kilon.agentvscreen.host.AppLogger.init(app)
        com.kilon.agentvscreen.api.ApiConfig.init(app)
        com.kilon.agentvscreen.Changes.markSeen(app)
        val teach = com.kilon.agentvscreen.host.UserAsk.create(app, com.kilon.agentvscreen.host.UserAsk.Kind.TEACH, "t", "新建一个 07:30 的闹钟", "")
        val point = com.kilon.agentvscreen.host.UserAsk.create(app, com.kilon.agentvscreen.host.UserAsk.Kind.POINT, "p", "你说的是哪一条闹钟？", "")
        val field = com.kilon.agentvscreen.host.UserAsk.create(app, com.kilon.agentvscreen.host.UserAsk.Kind.FIELD, "f", "请圈出预计充电时间下的电池电量。", "", fieldGeneration = 1L)
        val choose = com.kilon.agentvscreen.host.UserAsk.create(app, com.kilon.agentvscreen.host.UserAsk.Kind.CHOOSE, "c", "这周末你想先动哪块？", "", options = listOf("考研单词", "大创器件", "先歇着"))
        val a = Robolectric.buildActivity(androidx.activity.ComponentActivity::class.java).setup().get()
        a.setContent {
            AvsTheme {
                val matchedField = FieldMarkState().apply {
                    val title = com.kilon.agentvscreen.cmd.El(0, "设置", android.graphics.Rect(40, 40, 200, 90), true, toolbarTitle = true)
                    val lbl = com.kilon.agentvscreen.cmd.El(0, "WLAN", android.graphics.Rect(40, 180, 180, 220), true)
                    val v = com.kilon.agentvscreen.cmd.El(0, "已关闭", android.graphics.Rect(420, 180, 540, 220), true)
                    val cap = com.kilon.agentvscreen.cmd.FieldCapture(
                        Bitmap.createBitmap(600, 300, Bitmap.Config.ARGB_8888),
                        com.kilon.agentvscreen.cmd.FieldPage("settings/.Main", listOf(title, lbl, v), 1, 1),
                        1L,
                    )
                    reset(1)
                    accept(checkNotNull(pending), cap, null) {}
                    onBounds(v.box)
                }
                androidx.compose.foundation.layout.Column(
                    androidx.compose.ui.Modifier.background(top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme.surface).padding(12.dp),
                    verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp),
                ) {
                    val w = androidx.compose.ui.Modifier.width(280.dp)
                    androidx.compose.foundation.layout.Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp)) {
                        RequestCard(teach, "s", recording = false, prep = false, steps = 0, paused = false, takenOver = false, mark = MarkState(), send = { null }, modifier = w)
                        RequestCard(teach, "s", recording = false, prep = true, steps = 0, paused = false, takenOver = true, mark = MarkState(), send = { null }, modifier = w)
                        RequestCard(teach, "s", recording = true, prep = false, steps = 5, paused = false, takenOver = true, mark = MarkState(), send = { null }, modifier = w)
                    }
                    androidx.compose.foundation.layout.Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp)) {
                        RequestCard(point, "s", recording = false, prep = false, steps = 0, paused = false, takenOver = false, mark = MarkState(), send = { null }, modifier = w)
                        RequestCard(field, "s", recording = false, prep = false, steps = 0, paused = false, takenOver = false, mark = MarkState(), send = { null }, modifier = w, fieldMark = FieldMarkState())
                        RequestCard(field, "s", recording = false, prep = false, steps = 0, paused = false, takenOver = false, mark = MarkState(), send = { null }, modifier = w, fieldMark = matchedField)
                    }
                }
            }
        }
        repeat(20) { ShadowLooper.idleMainLooper(); Thread.sleep(30) }
        val v = a.window.decorView
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        FileOutputStream(File(out, "request-cards.png")).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        @Suppress("UNUSED_VARIABLE") val unused = choose
    }
}

/** Pure native Miuix TeachReview visual audit screenshot (only when AVS_SHOTS is set). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = android.app.Application::class, qualifiers = "w411dp-h891dp-xxhdpi")
class TeachReviewShotTest {
    @Test fun render() {
        val out = System.getenv("AVS_SHOTS") ?: return
        animateLook = false; Glass.blurOk = false
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        com.kilon.agentvscreen.host.AppLogger.init(app)
        com.kilon.agentvscreen.api.ApiConfig.init(app)
        com.kilon.agentvscreen.Changes.markSeen(app)

        val a = Robolectric.buildActivity(androidx.activity.ComponentActivity::class.java).setup().get()
        a.setContent {
            AvsTheme {
                val cs = top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
                val res = com.kilon.agentvscreen.cmd.Teach.Result(
                    session = "default",
                    purpose = null,
                    askId = null,
                    name = "连接WiFi",
                    app = "com.android.settings",
                    lines = listOf(
                        com.kilon.agentvscreen.cmd.TeachLine(head = "tap \"WLAN\"", until = null, why = "点「WLAN」", kind = "tap"),
                        com.kilon.agentvscreen.cmd.TeachLine(head = "tap icon:浇水", until = null, why = "点 icon:浇水", kind = "tap"),
                        com.kilon.agentvscreen.cmd.TeachLine(head = "type", until = null, why = "输入 Wi-Fi 名称", kind = "type", typed = "HomeWiFi"),
                    ),
                )
                androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.fillMaxSize().background(cs.surface)) {
                    PureTopBar(title = "完成录制", subtitle = "设置 · 3 步", onClose = {})
                    RoutineReviewBody(
                        r = res,
                        ask = null,
                        name = "连接WiFi",
                        onNameChange = {},
                        keep = setOf(0, 1, 2),
                        onToggleKeep = {},
                        literal = emptySet(),
                        onToggleLiteral = {},
                        checks = emptyMap(),
                        onChangeCheck = { _, _ -> },
                        params = 1,
                        screenGone = false,
                        canSave = true,
                        onSave = {},
                        onAgain = {},
                        modifier = androidx.compose.ui.Modifier.weight(1f),
                    )
                }
            }
        }
        repeat(30) { ShadowLooper.idleMainLooper(); Thread.sleep(30) }
        val v = a.window.decorView
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        FileOutputStream(File(out, "teach-review-routine.png")).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}

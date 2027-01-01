package com.kilon.agentvscreen.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.compose.setContent
import com.kilon.agentvscreen.host.A11y
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.io.FileOutputStream

/** Settings pages from top to bottom, for AVS_SHOTS: the accessibility choice, and how the floating window opens. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class A11yModeShotTest {
    private val host = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(AppHost::class.java)) { _, _, _ -> null } as AppHost

    private fun shot(name: String, page: (@androidx.compose.runtime.Composable () -> Unit)? = null) {
        val out = System.getenv("AVS_SHOTS") ?: return
        animateLook = false; Glass.blurOk = false
        val app = RuntimeEnvironment.getApplication()
        com.kilon.agentvscreen.host.AppLogger.init(app)
        com.kilon.agentvscreen.api.ApiConfig.init(app)
        com.kilon.agentvscreen.Changes.markSeen(app)
        runCatching { com.kilon.agentvscreen.core.BackgroundOperation.init(app) }
        app.getSharedPreferences("agent_vscreen", 0).edit().putString("a11y_mode", "IN_USE").commit()
        try {
            val a: androidx.activity.ComponentActivity = if (page == null)
                Robolectric.buildActivity(MainActivity::class.java, android.content.Intent().putExtra(MainActivity.EXTRA_PAGE, "SETTINGS")).setup().get()
            else Robolectric.buildActivity(androidx.activity.ComponentActivity::class.java).setup().get().apply { setContent { AvsTheme {
                val stack = top.yukonga.miuix.kmp.nav.core.rememberNavBackStack<Route>(Route.Main)
                androidx.compose.runtime.CompositionLocalProvider(LocalHost provides host, LocalNav provides Nav(stack) {}, LocalApp provides androidx.compose.runtime.remember { AppState() }) {
                    top.yukonga.miuix.kmp.basic.Scaffold { _ -> page() }
                }
            } } }
            repeat(40) { ShadowLooper.idleMainLooper(); Thread.sleep(50) }
            val v = a.window.decorView
            val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
            v.draw(Canvas(b))
            FileOutputStream(File(out, "settings-$name.png")).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally { A11y.resetForTest() }
    }
    @Config(application = android.app.Application::class, qualifiers = "zh-rCN-w411dp-h1500dp-xhdpi") @Test fun chinese() = shot("zh")
    @Config(application = android.app.Application::class, qualifiers = "es-w360dp-h1600dp-xhdpi") @Test fun spanish() = shot("es")
    @Config(application = android.app.Application::class, qualifiers = "zh-rCN-w411dp-h700dp-xhdpi") @Test fun windowChinese() = shot("window-zh") { FloatingWindowPage() }
    @Config(application = android.app.Application::class, qualifiers = "ru-w360dp-h700dp-xhdpi") @Test fun windowRussian() = shot("window-ru") { FloatingWindowPage() }
    @Config(application = android.app.Application::class, qualifiers = "en-rUS-w360dp-h1600dp-xhdpi") @Test fun settingsEnglish() = shot("en")
    @Config(application = android.app.Application::class, qualifiers = "ja-w360dp-h1600dp-xhdpi") @Test fun settingsJapanese() = shot("ja")
    @Config(application = android.app.Application::class, qualifiers = "fr-w360dp-h1600dp-xhdpi") @Test fun settingsFrench() = shot("fr")
}

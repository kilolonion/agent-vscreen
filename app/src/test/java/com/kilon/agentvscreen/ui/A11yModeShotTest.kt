package com.kilon.agentvscreen.ui

import android.graphics.Bitmap
import android.graphics.Canvas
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

/** The settings page from top to bottom, for AVS_SHOTS: the accessibility choice in two languages. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class A11yModeShotTest {
    private fun shot(name: String) {
        val out = System.getenv("AVS_SHOTS") ?: return
        animateLook = false; Glass.blurOk = false
        val app = RuntimeEnvironment.getApplication()
        com.kilon.agentvscreen.host.AppLogger.init(app)
        com.kilon.agentvscreen.api.ApiConfig.init(app)
        com.kilon.agentvscreen.Changes.markSeen(app)
        runCatching { com.kilon.agentvscreen.core.BackgroundOperation.init(app) }
        app.getSharedPreferences("agent_vscreen", 0).edit().putString("a11y_mode", "IN_USE").commit()
        try {
            val a = Robolectric.buildActivity(MainActivity::class.java, android.content.Intent().putExtra(MainActivity.EXTRA_PAGE, "SETTINGS")).setup().get()
            repeat(40) { ShadowLooper.idleMainLooper(); Thread.sleep(50) }
            val v = a.window.decorView
            val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
            v.draw(Canvas(b))
            FileOutputStream(File(out, "settings-$name.png")).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally { A11y.resetForTest() }
    }
    @Config(application = android.app.Application::class, qualifiers = "zh-rCN-w411dp-h1500dp-xhdpi") @Test fun chinese() = shot("zh")
    @Config(application = android.app.Application::class, qualifiers = "es-w360dp-h1600dp-xhdpi") @Test fun spanish() = shot("es")
}

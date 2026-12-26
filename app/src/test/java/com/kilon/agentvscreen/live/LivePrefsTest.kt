package com.kilon.agentvscreen.live

import com.kilon.agentvscreen.live.skydive.SkydiveAccount
import com.kilon.agentvscreen.live.skydive.SkydiveProvider
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** What the user chose counts only as long as their account may use it. */
@RunWith(RobolectricTestRunner::class)
class LivePrefsTest {
    private val ctx get() = RuntimeEnvironment.getApplication()
    @Suppress("UNCHECKED_CAST")
    private val account = SkydiveAccount.javaClass.getDeclaredField("_state").apply { isAccessible = true }.get(SkydiveAccount) as MutableStateFlow<LiveAccount.State>
    private val before = account.value
    @After fun restore() { account.value = before }

    @Test fun aSpeedTheAccountMayNoLongerUseIsNotAskedFor() {
        val speed = SkydiveProvider.options.first { it.key == "model" }
        LivePrefs.setOption(ctx, SkydiveProvider, speed, "sd-ultrafast")
        account.value = LiveAccount.State.In("a", SkydiveAccount.PRO_500)
        assertEquals("sd-ultrafast", LivePrefs.options(ctx, SkydiveProvider)["model"])
        account.value = LiveAccount.State.In("b", "pro")
        assertEquals("sd-fast", LivePrefs.options(ctx, SkydiveProvider)["model"])
        account.value = LiveAccount.State.In("a", SkydiveAccount.PRO_500)
        assertEquals("the choice itself is kept", "sd-ultrafast", LivePrefs.options(ctx, SkydiveProvider)["model"])
    }
}

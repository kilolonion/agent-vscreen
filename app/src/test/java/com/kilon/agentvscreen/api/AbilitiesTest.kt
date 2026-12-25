package com.kilon.agentvscreen.api

import com.kilon.agentvscreen.BuildConfig
import com.kilon.agentvscreen.I18n
import com.kilon.agentvscreen.cmd.CommandSpec
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File

/**
 * Single-source ability disclosure gate ([Abilities]).
 *
 * Agent prompts and advice are canonical English regardless of the app's UI language. Generated files
 * (`API.md` ability block and Operit `usage_advice`) are rewritten only when `AVS_REGEN=1`.
 */
@RunWith(RobolectricTestRunner::class)
class AbilitiesTest {
    @Before fun init() { ApiConfig.init(RuntimeEnvironment.getApplication()) }
    @After fun lang() { I18n.choice = I18n.Lang.ZH }

    @Test fun everyCommandIsDisclosedExactlyOnce() {
        assertEquals("commands no ability tells agents about", emptyList<String>(), Abilities.undisclosed())
        val names = CommandSpec.commands.map { it.name }.toSet()
        val owned = Abilities.all.flatMap { it.commands }
        assertEquals("a command in two abilities", owned.size, owned.toSet().size)
        for (c in owned) assertTrue("ability names a command that does not exist: $c", c in names)
        assertEquals(Abilities.all.size, Abilities.all.map { it.id }.toSet().size)
        for (a in Abilities.all) {
            assertTrue(a.id, a.since <= a.changed && a.changed <= BuildConfig.VERSION_CODE)
            assertTrue(a.id, a.whenText.isNotBlank() && a.can.isNotBlank() && a.how.isNotBlank())
            assertTrue("${a.id}: can must name a command", a.commands.any { c -> a.can.contains(c) } || a.can.contains("act"))
        }
    }

    @Test fun everyTextAnAgentReadsCarriesEveryAbility() {
        for (l in listOf(I18n.Lang.ZH, I18n.Lang.EN, I18n.Lang.JA, I18n.Lang.ES)) {
            I18n.choice = l
            val texts = mapOf(
                "memory" to AgentGuide.memory(),
                "memoryMcp" to AgentGuide.memoryMcp(),
                "memoryHttp" to AgentGuide.memoryHttp(),
                "guide" to AgentGuide.guide(),
                "guideMcp" to AgentGuide.guide(Abilities.Via.MCP),
                "guideHttp" to AgentGuide.guide(Abilities.Via.HTTP),
                "skill" to AgentGuide.skill(),
                "advice" to AgentGuide.advice(),
            )
            for ((name, text) in texts) {
                for (a in Abilities.all) assertTrue("$name ($l) lacks ${a.id}", text.contains(a.whenText))
            }
            assertTrue(AgentGuide.memory().contains("daily"))
            assertTrue(AgentGuide.memory().contains("schedule"))
            assertFalse(AgentGuide.memoryMcp().contains("`vscreen schedule"))
            assertFalse(AgentGuide.memoryHttp().contains("`vscreen schedule"))
        }
    }

    @Test fun theUpdateNoticeCarriesTheNewNote() {
        val old = Abilities.changedSince(13)
        assertTrue(old.any { it.id == "schedule" })
        assertTrue(Abilities.changedSince(BuildConfig.VERSION_CODE).isEmpty())
    }

    // ── generated files ──────────────────────────────────────────────

    private fun block(): String =
        Abilities.all.joinToString("\n") { "- **${it.whenText}**: ${it.can}" }

    private fun replaceBetween(text: String, start: String, end: String, body: String): String {
        val a = text.indexOf(start); val b = text.indexOf(end)
        require(a >= 0 && b > a) { "markers $start / $end missing" }
        return text.substring(0, a + start.length) + "\n" + body + "\n" + text.substring(b)
    }

    @Test fun generatedFilesMatch() {
        val root = File("..")
        if (!File(root, "API.md").isFile) return
        val abilitiesBlock = block()
        val regen = System.getenv("AVS_REGEN") == "1"
        val changed = ArrayList<String>()
        fun sync(f: File, start: String, end: String, body: String) {
            val now = f.readText()
            val want = replaceBetween(now, start, end, body)
            if (want != now) { if (regen) f.writeText(want); changed += f.path }
        }
        sync(File(root, "API.md"), "<!-- abilities:start -->", "<!-- abilities:end -->", abilitiesBlock)
        val js = File(root, "integrations/operit/dist/packages/agent_vscreen.js")
        if (js.isFile) {
            fun q(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""
            I18n.choice = I18n.Lang.EN
            val advice = AgentGuide.advice()
            val lines = js.readLines().toMutableList()
            val i = lines.indexOfFirst { it.trimStart().startsWith("\"en\": \"Agent-VScreen advice") }
            require(i > 0 && lines[i - 1].trimStart().startsWith("\"zh\": \"Agent-VScreen 使用建议")) { "Operit advice lines not found" }
            val want = lines[i].takeWhile { it == ' ' } + "\"en\": ${q(advice)}"
            if (lines[i] != want) {
                lines[i] = want
                if (regen) js.writeText(lines.joinToString("\n") + "\n")
                changed += js.path
            }
            // The Chinese line is written by hand (the tool market shows it to people): line by line it names the same commands.
            fun commands(s: String) = s.split("\\n").map { l -> Regex("`([a-z_]+)").findAll(l).map { it.groupValues[1] }.toList() }
            assertEquals("Operit's Chinese usage_advice no longer matches the English one: update it by hand", commands(want), commands(lines[i - 1]))
        }
        assertTrue("out of date, generated from Abilities (./build.sh regen rewrites them): $changed", regen || changed.isEmpty())
    }
}

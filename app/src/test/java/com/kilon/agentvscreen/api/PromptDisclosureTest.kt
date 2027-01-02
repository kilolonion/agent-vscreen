package com.kilon.agentvscreen.api

import com.kilon.agentvscreen.BuildConfig
import com.kilon.agentvscreen.I18n
import com.kilon.agentvscreen.cmd.Codes
import com.kilon.agentvscreen.cmd.CommandSpec
import com.kilon.agentvscreen.cmd.NativeOffloadRequest
import com.kilon.agentvscreen.cmd.VScreenOffloadHandler
import com.kilon.agentvscreen.core.Meter
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * Verifies canonical English-only agent prompts, transport-specific progressive disclosure (CLI / MCP / HTTP),
 * compact MCP tool contracts, 2.1.0 ability discoverability, and AgentNews cross-version reach.
 */
@RunWith(RobolectricTestRunner::class)
class PromptDisclosureTest {
    private val cjk = Regex("[\\u4e00-\\u9fff]")

    @Before fun setUp() {
        val app = RuntimeEnvironment.getApplication()
        ApiConfig.init(app)
        AgentLedger.init(app)
    }

    @After fun tearDown() {
        I18n.choice = I18n.Lang.ZH
    }

    @Test fun agentPromptsStayCanonicalEnglishUnderEveryUiLanguage() {
        for (lang in I18n.Lang.entries - I18n.Lang.AUTO) {
            I18n.choice = lang
            val surfaces = mapOf(
                "memoryCli" to AgentGuide.memory(),
                "memoryMcp" to AgentGuide.memoryMcp(),
                "memoryHttp" to AgentGuide.memoryHttp(),
                "guideCli" to AgentGuide.guide(Abilities.Via.CLI),
                "guideMcp" to AgentGuide.guide(Abilities.Via.MCP),
                "guideHttp" to AgentGuide.guide(Abilities.Via.HTTP),
                "serverInstructions" to McpProtocol.serverInstructions(),
                "skill" to AgentGuide.skill(),
                "advice" to AgentGuide.advice(),
                "onboard" to AgentGuide.onboard("http://127.0.0.1:18765", "avs_a_secret"),
                "onboardMcp" to AgentGuide.onboardMcp("http://127.0.0.1:18765", "avs_a_secret"),
                "onboardPublic" to AgentGuide.onboardPublic("https://phone.example.com/mcp"),
                "quickHelp" to CommandSpec.quickHelp(),
                "fullHelp" to CommandSpec.fullHelp(),
                "codesHelp" to Codes.help(),
                "toolsList" to Mcp.toolsList().toString(),
            )
            for ((name, text) in surfaces) {
                assertFalse("($lang) $name leaked CJK characters", cjk.containsMatchIn(text))
            }
        }
    }

    @Test fun transportSpecificProgressiveDisclosureMatchesCliMcpAndHttp() {
        I18n.choice = I18n.Lang.ZH

        // CLI: keeps `vscreen ` syntax and starts with `vscreen guide`.
        val cliMem = AgentGuide.memory()
        val cliGuide = AgentGuide.guide(Abilities.Via.CLI)
        assertTrue(cliMem.contains("`vscreen guide`"))
        assertTrue(cliGuide.contains("`vscreen help <topic>`"))
        assertTrue("local picture path" in cliGuide)
        assertTrue(Meter.of(cliGuide, emptyList()).estTokens <= AgentGuide.CORE_GUIDE_MAX_TOKENS)

        // MCP: B2 conditional guide loading, explicit `vscreen` tool help pointer, no shell `vscreen ` prefix.
        val mcpMem = AgentGuide.memoryMcp()
        val mcpGuide = AgentGuide.guide(Abilities.Via.MCP)
        val instr = McpProtocol.serverInstructions()
        assertTrue(mcpMem.contains("follow this server's instructions directly"))
        assertTrue(mcpMem.contains("only call `vscreen` with `command=\"guide\"` if"))
        assertFalse(mcpGuide.contains("`vscreen help"))
        assertTrue("inline" in mcpGuide && "type: \"image\"" in mcpGuide)
        assertTrue(mcpGuide.contains("command=\"help <topic>\""))
        assertTrue(instr.contains("command=\"help act\""))
        assertTrue(Meter.of(mcpGuide, emptyList()).estTokens <= AgentGuide.CORE_GUIDE_MAX_TOKENS)

        // HTTP: JSON command syntax and remote signing preserved even when base is unknown (AgentNews remote refresh).
        val httpLocalMem = AgentGuide.memoryHttp("http://127.0.0.1:18765")
        val httpRemoteMem = AgentGuide.memoryFor(Abilities.Via.HTTP, base = null, remote = true)
        val httpGuide = AgentGuide.guide(Abilities.Via.HTTP)
        assertTrue(httpLocalMem.contains("127.0.0.1:18765") && httpLocalMem.contains("Authorization: Bearer"))
        assertTrue(httpRemoteMem.contains("<your saved server URL>") && httpRemoteMem.contains("X-VScreen-Sign"))
        assertFalse("remote HTTP memory must not fall back to localhost", httpRemoteMem.contains("127.0.0.1"))
        assertFalse("remote HTTP memory must not fall back to Bearer auth", httpRemoteMem.contains("Authorization: Bearer"))
        assertTrue(httpGuide.contains("{\"cmd\": \"help <topic>\"}"))
        assertTrue("picture URL" in httpGuide)
        assertTrue(Mcp.toolsList().toString().length <= 29_200)
        assertTrue(Meter.of(httpGuide, emptyList()).estTokens <= AgentGuide.CORE_GUIDE_MAX_TOKENS)
    }

    @Test fun mcpCompactToolDescriptionsShrinkHeavyCommandsWhileKeepingContractsAndSchemas() {
        val tools = Mcp.toolsList()
        val byName = (0 until tools.length()).associate { i ->
            val o = tools.getJSONObject(i)
            o.getString("name") to o
        }

        // B1: act / note / teach / ask use compact toolDescription substantially shorter than full CommandSpec.description.
        for (cmdName in listOf("act", "note", "teach", "ask")) {
            val spec = CommandSpec.of(cmdName)!!
            val tool = byName["vscreen_$cmdName"]!!
            val desc = tool.getString("description")
            assertTrue("vscreen_$cmdName should use compact MCP contract", desc.length < spec.description.length)
        }

        for ((cmd, first) in mapOf("note" to "[text]", "task" to "[task id]", "sound" to "[list]", "schedule" to "[when]")) {
            val args = byName.getValue("vscreen_$cmd").getJSONObject("inputSchema").getJSONObject("properties")
                .getJSONObject("args").getString("description")
            assertTrue(args, args.contains("$first |"))
        }

        val actDesc = byName["vscreen_act"]!!.getString("description")
        for (needle in listOf("tap", "until", "icon:<name>", "command=\"help act\"", "confirmation")) {
            assertTrue("vscreen_act compact description missing '$needle': $actDesc", actDesc.contains(needle))
        }
        val actSchema = byName["vscreen_act"]!!.getJSONObject("inputSchema").getJSONObject("properties")
        assertTrue(actSchema.getJSONObject("args").getString("description").contains("ONE string"))

        val teachDesc = byName["vscreen_teach"]!!.getString("description")
        for (needle in listOf("starting state", "storyboard", "NOT_AT_START", "command=\"help teach\"")) {
            assertTrue("vscreen_teach compact description missing '$needle': $teachDesc", teachDesc.contains(needle))
        }

        val askFieldType = byName["vscreen_ask"]!!.getJSONObject("inputSchema")
            .getJSONObject("properties").getJSONObject("field").getString("type")
        val lookFieldType = byName["vscreen_look"]!!.getJSONObject("inputSchema")
            .getJSONObject("properties").getJSONObject("field").getString("type")
        assertTrue(askFieldType == "boolean")
        assertTrue(lookFieldType == "string")
    }

    @Test fun helpLooksUpExactlyOneOptionOrCodeWithoutFallingBackToAChapter() {
        I18n.choice = I18n.Lang.EN
        val handler = VScreenOffloadHandler(RuntimeEnvironment.getApplication())
        fun help(query: String) = handler.handle(NativeOffloadRequest(listOf("vscreen", "help") + query.split(' '), "s"))
        for ((query, usage) in listOf(
            "act --hold" to "--hold", "act hold" to "--hold", "act --async" to "--async", "teach --again" to "--again",
            "act --watch" to "--watch <duration>", "act --save" to "--save <name>",
        )) {
            val cmd = query.substringBefore(' ')
            val opt = CommandSpec.of(cmd)!!.allOpts.single { it.name == usage.substringBefore(' ').removePrefix("--") }
            val result = help(query)
            assertEquals(0, result.exitCode)
            assertEquals("$cmd $usage: ${opt.text}\n", result.output)
        }
        val code = Codes.of("STEP_MISSED")!!
        assertEquals("STEP_MISSED (look)  ${code.text}\n", help("codes STEP_MISSED").output)
        assertEquals(AgentGuide.topic("teach") + "\n", help("teach").output)
        for ((query, expected) in mapOf(
            "act --bogus" to "UNKNOWN_OPTION", "codes NO_SUCH_CODE" to "INVALID_ARGS", "no_such_cmd --x" to "UNKNOWN_COMMAND",
        )) {
            val result = help(query)
            assertEquals(2, result.exitCode)
            assertEquals(expected, result.code)
            assertEquals(result.output, 1, result.output.trim().lines().size)
        }
    }

    @Test fun v21AbilitiesAreDiscoverableAcrossAllLayersAndReachOlderAgentsViaNews() {
        val mem = AgentGuide.memory()
        for (needle in listOf("ask --field", "look --field", "note icon", "tap icon:")) {
            assertTrue("L0 memory missing '$needle'", mem.contains(needle))
        }

        val guide = AgentGuide.guide()
        for (needle in listOf("tap icon:<name>", "ask --field", "note icon")) {
            assertTrue("L1 guide missing '$needle'", guide.contains(needle))
        }

        val helpAct = CommandSpec.helpFor("act")!!
        for (needle in listOf("icon:<name>", "gone:icon:<name>", "check \"<what to look at>\"")) {
            assertTrue("L2 help act missing '$needle'", helpAct.contains(needle))
        }

        val helpNote = CommandSpec.helpFor("note")!!
        for (needle in listOf("icon <name> #N|x1,y1,x2,y2", "icon <new name> icon:<old>", "delete icon:<name>")) {
            assertTrue("L2 help note missing '$needle'", helpNote.contains(needle))
        }

        val helpTeach = AgentGuide.topic("teach")!!
        for (needle in listOf("storyboard", "NOT_AT_START")) {
            assertTrue("L2 help teach missing '$needle'", helpTeach.contains(needle))
        }

        // Cross-version AgentNews reach: both 2.0.4 (95) and 2.1.0-beta3 (112) receive ask/teach/notes refresh.
        for (oldAck in listOf(95, 112)) {
            val ids = AgentNews.since(oldAck).map { it.id }.toSet()
            assertTrue("ack=$oldAck must include ask, teach, notes; got $ids", setOf("ask", "teach", "notes").all { it in ids })
        }
        assertTrue(AgentNews.since(BuildConfig.VERSION_CODE).isEmpty())

        // Remote HTTP AgentNews preserves signing rules and never injects localhost URL.
        val remoteTok = "tok-remote-http-news"
        val notice = AgentNews.notice(remoteTok, freshStretch = true, via = Abilities.Via.HTTP, local = false)
        assertNotNull(notice)
        assertTrue(notice!!.contains("<your saved server URL>"))
        assertTrue(notice.contains("X-VScreen-Sign"))
        assertFalse(notice.contains("127.0.0.1"))
        assertFalse(cjk.containsMatchIn(notice))

        AgentLedger.ack(remoteTok)
        assertNull(AgentNews.notice(remoteTok, freshStretch = true, via = Abilities.Via.HTTP, local = false))
    }
}

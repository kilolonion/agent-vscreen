package com.kilon.agentvscreen.cmd

import com.kilon.agentvscreen.core.Clock
import com.kilon.agentvscreen.S
import android.content.Context
import com.kilon.agentvscreen.core.BackgroundOperation
import com.kilon.agentvscreen.core.BackgroundOperation.ActionError
import com.kilon.agentvscreen.core.VScreenDisplay
import com.kilon.agentvscreen.core.VScreenStore
import com.kilon.agentvscreen.host.AppLogger
import com.kilon.agentvscreen.host.Audit
import com.kilon.agentvscreen.tr
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

/**
 * `vscreen` — the agent's background-screen tool.
 *
 * One verb does the work: `act` runs a stretch of steps on the caller's background screen and returns four fixed
 * blocks (what was done / what happened meanwhile / the screen now / notes). The phone reports facts only: no
 * verdicts on progress, success or meaning. Everything runs on the virtual display owned by the calling session;
 * there is no main-screen fallback.
 *
 * 1.2: every command goes through one gate ([handle]): the command table ([CommandSpec]) decides its options, the
 * permission it needs and whether it waits in the screen queue; the result is typed ([NativeOffloadResult.code],
 * [NativeOffloadResult.data]); every call is written to the audit log.
 *
 * Files: VScreenAct (act, launch), VScreenSteps (the step language), VScreenReport (the four blocks),
 * VScreenOpenCommands (launch internals, handoff, stop, release), VScreenNotes (note, keep),
 * VScreenHelpers (spots, zoom, collect), VScreenScreenCommands (status, apps, fix), Tasks (--async, task), VScreenDiag.
 */
class VScreenOffloadHandler(internal val context: Context) : NativeOffloadHandler {

    companion object {
        internal const val TAG = "VScreenOffload"
        const val DEFAULT_SESSION = "default"
        internal const val SHOT_DIR = "vscreen"

        val QUICK_HELP: String get() = CommandSpec.quickHelp()
        val HELP: String get() = CommandSpec.fullHelp()

        /** Last activity observed per display (status shows it). */
        internal val lastActivity: HashMap<Int, String> = recent()
        /** Per session: when its last four-block return was made (epoch ms) — the start of the next "meanwhile". */
        internal val lastReturn: HashMap<String, Long> = recent()
        /** Per session: the element list of its last "now" block (what #N means). */
        internal val lastElements: HashMap<String, ElSet> = recent()

        /**
         * 1.4.2-beta6: per-session (and per-display) memory keeps only the [RECENT] keys used last. Before, every caller
         * ever seen kept its entry (an element list each) for the life of the app. A session older than that simply
         * starts over: its next return covers no "meanwhile" and numbers its elements afresh, as after a restart.
         */
        internal const val RECENT = 32
        internal fun <K, V> recent(): HashMap<K, V> = object : LinkedHashMap<K, V>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean = size > RECENT
        }

        /** What a look-only agent does with the screen that exists ([sessionFor]). */
        private val LOOKS_AT_SCREEN = setOf("look", "zoom", "frames", "spots", "act", "tasks", "status")

        /** Commands that do not read the app on the screen themselves (act and launch check app rules directly). */
        internal val RULE_FREE = setOf("status", "apps", "sound", "release", "stop", "fix", "help", "handoff", "note", "keep", "schedule", "ask", "teach", "launch", "act", "events", "done", "title", "task", "tasks", "diag", "elevate", "permissions", "live")

        /**
         * 1.2: the screen queue. There is one background screen; commands that work on it run one at a time, in the
         * order they arrived (fair lock). Before 1.2 a second caller got BUSY at once and had to guess when to retry.
         */
        private val screenQueue = ReentrantLock(true)
        internal const val QUEUE_WAIT_MS = 60_000L

        internal fun awaitScreenLock(queue: ReentrantLock, waitMs: Long, cancelled: () -> Boolean) {
            val wait = Clock.Wait(waitMs)
            while (true) {
                if (cancelled()) throw ActionError("CANCELLED", tr(S.vscreen_offload_handler_the_caller_went_away_while))
                val remaining = wait.remainingMs(200L)
                if (remaining == 0L) throw ActionError("QUEUE_TIMEOUT",
                    tr(S.vscreen_offload_handler_the_screen_is_in_use, queueHolder ?: "?", waitMs / 1000))
                if (queue.tryLock(remaining, TimeUnit.MILLISECONDS)) {
                    // The JVM lock timer does not count device suspend. Recheck after waking, before using the screen.
                    if (wait.remainingMs() > 0L && !cancelled()) return
                    queue.unlock()
                }
            }
        }
        @Volatile internal var queueHolder: String? = null

        /** Drop everything remembered about [displayId] (called when BackgroundOperation releases it). */
        internal fun forgetDisplay(displayId: Int) {
            ActHold.unholdNow("display_released")
            synchronized(lastActivity) { lastActivity.remove(displayId) }
            com.kilon.agentvscreen.core.VScreenPerception.stop(displayId)
            com.kilon.agentvscreen.core.VScreenRecorder.stop(displayId)
            BackgroundOperation.appContextOrNull()?.let { ShotStore.clearLater(it) }
        }

        init { BackgroundOperation.onScreenReleased { forgetDisplay(it) } }
    }

    /** `help [command|topic|all|codes]`. */
    internal fun helpFor(cmd: String?): String = when (cmd) {
        null -> CommandSpec.quickHelp()
        "all" -> CommandSpec.fullHelp()
        "codes" -> Codes.help()
        else -> com.kilon.agentvscreen.api.AgentGuide.topic(cmd, Call.current()?.via ?: com.kilon.agentvscreen.api.Abilities.Via.CLI)
            ?: CommandSpec.helpFor(cmd)
            ?: (tr(S.vscreen_offload_handler_there_is_no_command_called, cmd) + "\n\n" + CommandSpec.quickHelp())
    }

    /** With a third argument even a topic name such as `teach` selects the command. */
    private fun helpFor(cmd: String, key: String): NativeOffloadResult {
        val line = if (cmd == "codes") {
            Codes.helpFor(key) ?: return err("INVALID_ARGS", "Unknown code \"$key\". Use `help codes` to list all codes.")
        } else {
            if (CommandSpec.of(cmd) == null) return err("UNKNOWN_COMMAND", "Unknown command \"$cmd\".")
            CommandSpec.helpFor(cmd, key) ?: return err("UNKNOWN_OPTION", "Unknown option \"$key\" for \"$cmd\". Use `help $cmd`.")
        }
        return text(line)
    }

    /** Async workers pass an explicit detached caller; install the context only at the command boundary. */
    internal fun handleAs(request: NativeOffloadRequest, caller: Call): NativeOffloadResult = Call.with(caller) {
        caller.deferredCheck?.invoke()?.let { return@with err(it, it) }
        handle(request)
    }

    /** Nothing a command does may take the app down: any throwable becomes an error result. Every call is audited. */
    override fun handle(request: NativeOffloadRequest): NativeOffloadResult {
        val t0 = android.os.SystemClock.elapsedRealtime()
        val call = Call.current()
        val argv = request.argv.drop(1)
        val r = try {
            // 2.0.0-beta13: a reply that leaves a request waiting on the phone says so and gives the line for the user.
            UserWait.attach(handleCommand(request), argv.firstOrNull(), call?.tokenId)
        } catch (t: Throwable) {
            AppLogger.error(TAG, "vscreen command crashed", t)
            if (call?.source == Call.Source.PUBLIC) {
                err("INTERNAL_ERROR", tr(S.vscreen_offload_handler_internal_tool_error_the_command))
            } else {
                err("INTERNAL_ERROR", run { val why = "${t.javaClass.simpleName}: ${(t.cause?.message ?: t.message ?: "").take(300)}"; tr(S.vscreen_offload_handler_internal_tool_error_the_command_2, why) })
            }
        }
        val sid = request.sessionId?.takeIf { it.isNotBlank() } ?: DEFAULT_SESSION
        if (argv.firstOrNull() != "release" && (!CommandSpec.isPassiveReadOnly(argv) || com.kilon.agentvscreen.api.Turns.isActive(sid))) {
            com.kilon.agentvscreen.api.Turns.bumpTurn(sid)
        }
        if (argv.firstOrNull() !in setOf(null, "help", "--help", "-h"))
            com.kilon.agentvscreen.host.quiet("audit") { Audit.command(call?.tokenName ?: "main", call?.peer, sid, argv, r.codeOrDefault, r.exitCode, android.os.SystemClock.elapsedRealtime() - t0, call?.requestId, call?.source?.key, call?.srcAddr) }
        if (argv.firstOrNull() !in setOf(null, "help", "--help", "-h"))
            com.kilon.agentvscreen.host.quiet("tasklog") { com.kilon.agentvscreen.core.TaskLog.onCommand(sid, call?.tokenName ?: "main", argv, r.codeOrDefault, r.exitCode, android.os.SystemClock.elapsedRealtime() - t0, r.output, r) }
        return r
    }

    private fun handleCommand(request: NativeOffloadRequest): NativeOffloadResult {
        val argv = request.argv.drop(1)
        val sub = argv.firstOrNull()
        if (sub == null || sub == "--help" || sub == "-h") return NativeOffloadResult(0, helpFor(null) + "\n")
        if (sub == "help") {
            val key = argv.getOrNull(2)
            return if (key != null) helpFor(argv[1], key) else NativeOffloadResult(0, helpFor(argv.getOrNull(1)) + "\n")
        }
        if (argv.drop(1).contains("--help")) return NativeOffloadResult(0, helpFor(sub) + "\n")
        // 2.0.0-beta5 (5.1 & 5.6): unfreeze any held app BEFORE any command logic (including `look` and `status`).
        val resumed = ActHold.unholdBeforeCommand()
        val own = request.sessionId?.takeIf { it.isNotBlank() } ?: DEFAULT_SESSION
        val sid = sessionFor(sub, own)
        fun attachResumed(res: NativeOffloadResult): NativeOffloadResult {
            if (resumed == null) return res
            val data = (res.data ?: org.json.JSONObject()).put("resumed_after_ms", resumed.pausedMs)
            val text = if (resumed.sid == sid && !res.output.trimStart().startsWith("{")) {
                resumed.line() + "\n" + res.output
            } else {
                res.output
            }
            return res.copy(output = text, data = data)
        }
        takeAdjusted()
        return attachResumed(try {
            val spec = CommandSpec.of(sub) ?: return attachResumed(unknown(sub))
            val rest = VScreenOptions.normalize(sub, argv.drop(1))
            checkOptions(sub, rest)
            val args = VScreenOptions.args(sub, rest)
            allowed(spec, spec.scopeFor(args))
            com.kilon.agentvscreen.host.Risk.check(context, Call.current(), spec, args)
            if (spec.long && args.hasFlag("async")) return attachResumed(Tasks.start(this, own, sub, argv.filter { it != "--async" }, Call.current()))
            queued(spec, sid) {
                BackgroundOperation.refreshStatus()
                if (sub == "look") BackgroundOperation.requireNotParked(sid)
                enforceRules(sub)
                Call.current()?.deferredCheck?.invoke()?.let { throw ActionError(it, it) }
                dispatch(sub, args, sid)
            }.let { r ->
                // 1.3 beta2: an option that was clamped is said by every command (collect, zoom … said nothing).
                val left = takeAdjusted()
                if (left.isEmpty()) r else r.copy(output = r.output.trimEnd() + "\n" + left.joinToString("\n") { tr(S.vscreen_act_options_adjusted, it) } + "\n",
                    data = r.data?.also { d -> d.put("adjusted", org.json.JSONArray(left)) })
            }
        } catch (e: ActionError) {
            // A failure after a cut limit (a wait that timed out at the cap) says the cut too.
            val left = takeAdjusted()
            err(e.code, (e.message ?: e.code) + left.joinToString("") { tr(S.vscreen_offload_handler_options_adjusted, it) }, data = e.data)
        } catch (e: OffloadArgs.BadOption) {
            err("INVALID_ARGS", e.message ?: tr(S.vscreen_offload_handler_bad_arguments), 2)
        } catch (t: Exception) {
            AppLogger.error(TAG, "$sub failed", t)
            if (Call.current()?.source == Call.Source.PUBLIC) {
                err("OPERATION_FAILED", tr(S.vscreen_offload_handler_operation_failed_please_retry_shortly))
            } else {
                err("OPERATION_FAILED", "${t.javaClass.simpleName}: ${t.message}")
            }
        })
    }

    /**
     * The caller may do what the command does (look ⊂ operate ⊂ system). 2.0.0-beta8 (feedback 2): for a local or
     * tailnet agent the rows "operate apps" / "system actions" of its own table decide: allowed runs; "ask me" is one
     * tap on the phone (for this once, this run or today); "not allowed" asks the user once to allow that row
     * (fingerprint) and runs if they do. A public client is bound by its OAuth grant: beyond it, SCOPE_DENIED.
     */
    private fun allowed(spec: CommandSpec.Cmd, need: CommandSpec.Scope) {
        val call = Call.current() ?: return
        if (need.key == "look") return
        val tok = com.kilon.agentvscreen.api.Tokens.byId(call.tokenId)
        if (call.source == Call.Source.PUBLIC || tok == null || tok.publicOnly) {
            if (need.key in call.scopes && (tok == null || com.kilon.agentvscreen.host.StrongConfirm.effectiveAct(tok, need.key) != com.kilon.agentvscreen.api.Policy.Act.ASK)) return
            if (need.key in call.scopes && tok != null) return askRow(call, spec, need.key)
            if (need.key == "system") throw ActionError("SCOPE_DENIED", tr(S.vscreen_offload_handler_system_actions_are_never_available, spec.name))
            if (tok != null && tok.scope == "operate") throw ActionError("SCOPE_DENIED", tr(S.vscreen_offload_handler_this_public_client_was_paired, call.tokenName, spec.name))
            throw ActionError("SCOPE_DENIED", tr(S.vscreen_offload_handler_this_public_client_may_only, call.tokenName, spec.name))
        }
        when (com.kilon.agentvscreen.host.StrongConfirm.effectiveAct(tok, need.key)) {
            com.kilon.agentvscreen.api.Policy.Act.ALLOW -> return
            com.kilon.agentvscreen.api.Policy.Act.ASK -> askRow(call, spec, need.key)
            com.kilon.agentvscreen.api.Policy.Act.DENY -> {
                val risks = buildList {
                    if (!com.kilon.agentvscreen.host.StrongConfirm.hasAgentApproval(call.tokenId, com.kilon.agentvscreen.host.Risk.clientOf(call))) add(com.kilon.agentvscreen.host.Risk.NEW_CLIENT)
                    add(com.kilon.agentvscreen.host.Risk.LEVEL_UP)
                }
                com.kilon.agentvscreen.host.StrongConfirm.requireForRisks(context, call, risks, spec.name, targetLevel = "row:${need.key}")
            }
        }
    }

    /**
     * 1.2.0-beta2: a look-only token cannot open a screen of its own, so its commands look at the screen that exists
     * (whoever owns it) instead of meeting NO_SCREEN / BUSY for ever. Only those about the screen: the owner's events and
     * record of steps are not the screen, and stay the owner's.
     */
    internal fun sessionFor(sub: String, own: String): String =
        if (sub in LOOKS_AT_SCREEN && Call.current()?.scopes == setOf("look")) BackgroundOperation.state.value.ownerSessionId ?: own else own

    /** Whether the caller may operate apps as it is, without the user being asked ([allowed] would let it through at once). */
    private fun mayOperate(): Boolean {
        val call = Call.current() ?: return true
        val tok = com.kilon.agentvscreen.api.Tokens.byId(call.tokenId)
        if ((call.source == Call.Source.PUBLIC || tok == null || tok.publicOnly) && "operate" !in call.scopes) return false
        return tok == null || com.kilon.agentvscreen.host.StrongConfirm.effectiveAct(tok, "operate", touch = false) == com.kilon.agentvscreen.api.Policy.Act.ALLOW
    }

    /**
     * An act that only waits is let through as a look. What it would bring along by itself (the steps kept for the app,
     * the pause between turns) is not looking, so a caller that may only look goes without.
     */
    internal fun onlyLooks(args: OffloadArgs): Boolean = CommandSpec.of("act")!!.scopeFor(args) == CommandSpec.Scope.LOOK && !mayOperate()

    /** A row set to "ask me": one tap on the phone, which can cover this run or today. */
    private fun askRow(call: Call, spec: CommandSpec.Cmd, key: String) {
        val row = com.kilon.agentvscreen.api.Policy.row(key)?.title ?: key
        com.kilon.agentvscreen.host.StrongConfirm.requireForConsent(context, call, "row:$key:${spec.name}", tr(S.connect_name_value, row, spec.name),
            tr(S.vscreen_offload_handler_wants_to_run, call.tokenName, spec.name), key, "*",
            com.kilon.agentvscreen.host.Consent.WAIT_MS, com.kilon.agentvscreen.host.Consent.VALID_MS)
    }

    /** Run [block] in the screen queue when the command works on the screen. */
    private fun queued(spec: CommandSpec.Cmd, sid: String, block: () -> NativeOffloadResult): NativeOffloadResult {
        if (!spec.screen || screenQueue.isHeldByCurrentThread) return block()
        val call = Call.current()
        awaitScreenLock(screenQueue, QUEUE_WAIT_MS) { call?.cancelled == true }
        queueHolder = "${call?.tokenName ?: "main"}/$sid ${spec.name}"
        try { return block() } finally { queueHolder = null; screenQueue.unlock() }
    }

    /**
     * An option this command does not have is refused (with the nearest right one), a switch given a value and an
     * option missing its value are refused: nothing runs, so a typo is never mistaken for "it worked".
     */
    internal fun checkOptions(sub: String, rest: List<String>) {
        val allowed = optionsOf(sub) ?: emptySet()
        val given = rest.filter { it.startsWith("--") && it.length > 2 }.map { it.substring(2).substringBefore('=') }
        val foreign = given.filter { it !in allowed && it !in CommandSpec.GLOBAL_OPTIONS }.distinct()
        if (foreign.isNotEmpty()) throw ActionError("UNKNOWN_OPTION", run {
            val bad = foreign.joinToString(" ") { "--$it" }; val hint = suggestFor(sub, foreign.first())
            val ok = CommandSpec.of(sub)?.allOpts?.filter { !it.deprecated }?.joinToString(" ") { "--${it.name}" }.orEmpty().ifEmpty { tr(S.vscreen_diag_none) }
            tr(S.vscreen_offload_handler_has_no_option_the_command, sub, bad, hint, ok)
        })
        for ((i, t) in rest.withIndex()) {
            if (!t.startsWith("--") || t.length <= 2) continue
            val key = t.substring(2).substringBefore('=')
            val kind = VScreenOptions.kindOf(sub, key)
            if ('=' in t && kind == VScreenOptions.Kind.SWITCH) throw ActionError("INVALID_ARGS", tr(S.vscreen_offload_handler_is_a_switch_and_takes, key, t))
            val next = rest.getOrNull(i + 1)
            if ('=' !in t && kind == VScreenOptions.Kind.VALUE && (next == null || next.startsWith("--")))
                throw ActionError("INVALID_ARGS", run { val got = next ?: tr(S.vscreen_offload_handler_the_end); tr(S.vscreen_offload_handler_needs_a_value_after_it, key, got) })
        }
        // A malformed field request must not open a screenshot path or prompt for a new permission.
        if (sub == "look" && "field" in given) fieldKey(VScreenOptions.args(sub, rest))
    }

    /** Options of [sub], from the command table (null: no such command or no options). */
    internal fun optionsOf(sub: String): Set<String>? = CommandSpec.optionNames(sub)?.takeIf { it.isNotEmpty() }

    private fun suggestFor(sub: String, bad: String): String {
        val pool = (optionsOf(sub) ?: emptySet())
        val best = pool.minByOrNull { editDistance(it, bad) } ?: return ""
        return if (editDistance(best, bad) <= maxOf(2, bad.length / 3)) tr(S.vscreen_offload_handler_did_you_mean, best) else ""
    }

    private fun editDistance(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1); cur[0] = i
            for (j in 1..b.length) cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            prev = cur
        }
        return prev[b.length]
    }

    /**
     * The user's per-app rules for the helpers that read the screen (act and launch check them per step / per app).
     * block: nothing is read. readonly: reading works; collect (it scrolls) works too.
     */
    internal fun enforceRules(sub: String) {
        if (VScreenStore.rules.value.isEmpty() || sub in RULE_FREE) return
        val id = BackgroundOperation.state.value.displayId ?: return
        com.kilon.agentvscreen.core.Guard.require(com.kilon.agentvscreen.core.Guard.Act.READ, com.kilon.agentvscreen.core.VScreenShell.topPackage(id))
    }

    internal fun dispatch(sub: String, args: OffloadArgs, sid: String?): NativeOffloadResult {
        val s = sid ?: DEFAULT_SESSION
        val isRefetch = when (sub) {
            "act" -> args.hasFlag("full") || args.positional.joinToString(" ").trim().isEmpty()
            "look", "zoom", "frames" -> true
            else -> false
        }
        Loud.onCommand(s, sub, isRefetch)
        KeptRecall.onCommand(s, sub, args)
        return when (sub) {
            "launch" -> launchCmd(sid, args)
            "act" -> act(sid, args)
            "note" -> noteCmd(sid, args)
            "keep" -> keepCmd(sid, args)
            "schedule" -> scheduleCmd(sid, args)
            "ask" -> askCmd(sid, args)
            "teach" -> teachCmd(sid, args)
            "live" -> liveCmd(sid, args)
            "stop" -> stopCmd(sid, args)
            "release" -> releaseCmd(sid)
            "handoff" -> handoffCmd(sid, args)
            "tasks" -> tasksCmd(sid)
            "status" -> status(sid, args)
            "apps" -> apps(args)
            "sound" -> soundCmd(args)
            "events" -> eventsCmd(sid, args)
            "task" -> Tasks.command(s, args)
            "done" -> doneCmd(sid)
            "title" -> titleCmd(sid, args)
            "elevate" -> elevateCmd(args)
            "permissions" -> NativeOffloadResult(0, com.kilon.agentvscreen.host.Permissions.text(Call.current()), data = com.kilon.agentvscreen.host.Permissions.json(Call.current()))
            "spots" -> spotsCmd(sid, args)
            "look" -> lookCmd(sid, args)
            "zoom" -> lookCmd(sid, args, "zoom")
            "frames" -> lookCmd(sid, args, "frames")
            "collect" -> collectCmd(sid, args)
            "video" -> videoCmd(sid, args)
            "fix" -> fix(sid, args)
            "diag" -> diagCmd(sid)
            else -> unknown(sub)
        }
    }

    private fun unknown(sub: String): NativeOffloadResult = if (sub in setOf("resume", "continue", "screenshot", "tap", "type", "swipe", "key", "wait", "scroll"))
        NativeOffloadResult(2, tr(S.vscreen_offload_handler_vscreen_there_is_no_command, sub), "UNKNOWN_COMMAND")
    else NativeOffloadResult(2, tr(S.vscreen_offload_handler_vscreen_no_command, sub) + "\n\n" + CommandSpec.quickHelp() + "\n", "UNKNOWN_COMMAND")

    /** Facts about the display, for status. */
    internal fun base(d: VScreenDisplay) = JSONObject()
        .put("display_id", d.displayId).put("generation", d.generation)
        .put("width", d.width).put("height", d.height).put("display_rotation", d.rotation * 90)

    /** A JSON reply (status, apps, fix): the object is the text and the data. */
    internal fun ok(args: OffloadArgs, data: Any): NativeOffloadResult {
        val body = JSONObject().put("ok", true).put("data", data).toString(2)
        return NativeOffloadResult(0, OffloadOutput.formatBody(body, args) + "\n", "OK", (data as? JSONObject)?.let { JSONObject().put("result", it) })
    }

    /** An error reply: the code, what happened, and what to do next (from the code table). */
    internal fun err(code: String, message: String, exit: Int = if (code in setOf("INVALID_ARGS", "UNKNOWN_OPTION", "INVALID_STEP", "UNKNOWN_COMMAND")) 2 else 1, data: JSONObject? = null): NativeOffloadResult =
        NativeOffloadResult(exit, "${Blocks.error}$code${tr(S.agent_guide_colon)}$message\n", code,
            JSONObject().put("message", message).put("next", Codes.next(code)).also { o -> data?.keys()?.forEach { k -> o.put(k, data.get(k)) } })
}

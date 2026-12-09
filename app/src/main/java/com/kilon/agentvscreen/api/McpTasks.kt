package com.kilon.agentvscreen.api

import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.cmd.RunBook
import com.kilon.agentvscreen.cmd.Call
import com.kilon.agentvscreen.cmd.CommandSpec
import com.kilon.agentvscreen.cmd.NativeOffloadResult
import com.kilon.agentvscreen.cmd.OffloadOutput
import com.kilon.agentvscreen.cmd.Tasks
import com.kilon.agentvscreen.core.Control
import com.kilon.agentvscreen.core.BackgroundOperation
import com.kilon.agentvscreen.core.VScreenRules
import com.kilon.agentvscreen.core.VScreenShell
import com.kilon.agentvscreen.host.AppLogger
import com.kilon.agentvscreen.host.StrongConfirm
import com.kilon.agentvscreen.host.UserAsk
import com.kilon.agentvscreen.tr
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * `io.modelcontextprotocol/tasks` (`2026-07-28`) bridge.
 *
 * Bridges four internal long-running / user-wait mechanisms under strict `(ownerKey, tokenId, taskId)` isolation
 * (where `ownerKey = publicGrantId ?: tokenId`, so independent CIMD pairings never share task visibility):
 *  - `bg_<id>`: `--async` background tasks ([Tasks])
 *  - `ask_<id>`: phone user questions ([UserAsk]) — ALWAYS reported as `working` (never `input_required`)
 *  - `cfm_<id>`: strong confirmation ([StrongConfirm]) — ALWAYS reported as `working`; NEVER approves over MCP;
 *    after on-phone approval, continues ONLY from the recorded safe continuation point (or stops cleanly with
 *    completed steps if safe continuation is unavailable), at most once, under a unified atomic state machine
 *  - `keep_<name>`: background watch rules ([VScreenRules], `pollIntervalMs = 5000`)
 */
internal object McpTasks {
    const val PREFIX_BG = "bg_"
    const val PREFIX_ASK = "ask_"
    const val PREFIX_CFM = "cfm_"
    const val PREFIX_KEEP = "keep_"

    private const val MAX_BRIDGED = 64
    private const val TTL_MS = 30 * 60_000L
    private const val POLL_FAST_MS = 2_000L
    private const val POLL_KEEP_MS = 5_000L

    internal enum class Phase {
        WAITING_PHONE,
        REPLAYING,
        COMPLETED,
        FAILED,
        CANCELLED,
    }

    internal data class ContinuationPlan(
        val priorDoneCount: Int,
        val safeResume: Boolean,
        val resumeArgv: List<String>?,
        val expectedGeneration: Long?,
        val expectedActivity: String?,
    )

    private class BridgedTask(
        val taskId: String,
        val kind: String, // "ask" | "cfm"
        val askId: Int,
        val confirmId: String?,
        val ownerKey: String,
        val tokenId: String,
        val session: String,
        val initialResult: NativeOffloadResult,
        val continuation: ContinuationPlan,
        val createdAt: Long,
        val waitStatusMessage: String,
        val server: ApiServer,
        val caller: DeferredCaller,
        val epoch: Long,
        val generation: Int,
        override val run: RunBook.Run,
    ) : RunBook.Handle {
        val lock = Object()
        var phase: Phase = Phase.WAITING_PHONE
            set(value) {
                field = value
                when (value) {
                    Phase.REPLAYING -> run.begin()
                    Phase.CANCELLED -> run.stop("cancelled")
                    Phase.FAILED -> run.finish("INTERNAL_ERROR", false, null)
                    Phase.COMPLETED, Phase.WAITING_PHONE -> Unit
                }
            }
        var cancelRequested: Boolean = false
        var activeCall: Call? = null
        var statusMessage: String = waitStatusMessage
        var lastUpdatedAt: Long = createdAt
        var finalResult: NativeOffloadResult? = null
            set(value) {
                if (value != null && value.runReceipt !== run) {
                    run.stop(if (value.exitCode == 0) "completed" else "failed")
                }
                field = value
            }
        var protocolError: JSONObject? = null
        var completedAt: Long = 0L

        fun isTerminalLocked(): Boolean =
            phase == Phase.COMPLETED || phase == Phase.FAILED || phase == Phase.CANCELLED

        fun wireStatusLocked(): String = when (phase) {
            Phase.WAITING_PHONE, Phase.REPLAYING -> "working"
            Phase.COMPLETED -> "completed"
            Phase.FAILED -> "failed"
            Phase.CANCELLED -> "cancelled"
        }
    }

    private data class Snapshot(
        val phase: Phase,
        val wireStatus: String,
        val statusMessage: String?,
        val createdAt: Long,
        val lastUpdatedAt: Long,
        val finalResult: NativeOffloadResult?,
        val protocolError: JSONObject?,
    )

    private val lock = Object()
    private val bridged = RunBook.Space<BridgedTask>()
    private val cancelledKeeps = HashSet<String>()

    /**
     * Testable page/session binding verifier run right before continuing a multi-step `act` after confirmation.
     * Returns `null` when the session display & foreground activity still match, or a short mismatch description.
     */
    @Volatile
    internal var continuationPageVerifier: (session: String, expectedGen: Long?, expectedAct: String?) -> String? =
        ::defaultVerifyContinuationPage

    internal fun resetForTest() = synchronized(lock) {
        bridged.clear()
        cancelledKeeps.clear()
        continuationPageVerifier = ::defaultVerifyContinuationPage
    }

    private fun defaultVerifyContinuationPage(session: String, expectedGen: Long?, expectedAct: String?): String? {
        if (expectedGen == null && expectedAct == null) return null
        val st = BackgroundOperation.state.value
        val d = BackgroundOperation.currentDisplay()
        if (d == null || st.ownerSessionId != session) {
            return tr(S.mcp_tasks_session_display_is_no_longer)
        }
        if (expectedGen != null && d.generation != expectedGen) {
            return tr(S.mcp_tasks_virtual_display_was_rebuilt)
        }
        if (expectedAct != null) {
            val actNow = runCatching { VScreenShell.topActivity(d.displayId) }.getOrNull()
            if (actNow != expectedAct) {
                return tr(S.mcp_tasks_foreground_page_changed_from_to, expectedAct, actNow ?: "?")
            }
        }
        return null
    }

    private fun ownerKeyOf(r: ApiServer.Req): String? =
        r.publicGrantId?.takeIf { it.isNotBlank() } ?: r.auth?.token?.id

    private fun pruneLocked(now: Long) {
        bridged.removeIf { t ->
            synchronized(t.lock) {
                val refTime = if (t.completedAt > 0L) t.completedAt else t.createdAt
                t.phase != Phase.REPLAYING && now - refTime > TTL_MS
            }
        }
    }

    /** No live handle may be silently evicted while able to execute later. If all are live, return the
     * original synchronous pending result rather than promising a task which cannot be retained. */
    private fun canRegisterLocked(): Boolean {
        if (bridged.size < MAX_BRIDGED) return true
        val done = bridged.firstKey { synchronized(it.lock) { it.isTerminalLocked() } } ?: return false
        bridged.remove(done)
        return true
    }

    /** The user stopped this listener. Already admitted work cancels cooperatively; no new tail may start. */
    internal fun serverStopped(server: ApiServer) {
        val entries = synchronized(lock) { bridged.values.filter { it.server === server } }
        for (e in entries) synchronized(e.lock) {
            if (e.isTerminalLocked()) return@synchronized
            e.cancelRequested = true
            e.activeCall?.cancelled = true
            if (e.phase == Phase.WAITING_PHONE) {
                e.phase = Phase.CANCELLED
                e.completedAt = System.currentTimeMillis()
                e.lastUpdatedAt = e.completedAt
                e.statusMessage = tr(S.mcp_tasks_task_cancelled)
            }
            e.lock.notifyAll()
        }
    }

    private fun isoTime(ms: Long): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return fmt.format(Date(ms))
    }

    private fun taskDescriptor(
        taskId: String,
        status: String,
        statusMessage: String?,
        createdAt: Long,
        lastUpdatedAt: Long,
        pollIntervalMs: Long = POLL_FAST_MS,
    ): JSONObject = JSONObject()
        .put("taskId", taskId)
        .put("status", status)
        .put("createdAt", isoTime(createdAt))
        .put("lastUpdatedAt", isoTime(lastUpdatedAt))
        .put("ttlMs", TTL_MS)
        .put("pollIntervalMs", pollIntervalMs)
        .also { o -> if (!statusMessage.isNullOrBlank()) o.put("statusMessage", statusMessage) }

    /**
     * Rewrite an `act` argv so continuation executes ONLY [resumeSteps] instead of replaying earlier completed steps.
     * Drops `--save` when [priorDoneCount] > 0 so a partial tail is never saved as the full segment, and injects
     * `--bare` when [addBare] is true so app-level `before` steps do not run a second time.
     */
    internal fun rewriteActArgvForContinuation(
        originalArgv: List<String>,
        resumeSteps: String,
        addBare: Boolean,
        priorDoneCount: Int,
    ): List<String> {
        if (originalArgv.firstOrNull() != "act") return originalArgv.toList()
        val actSpec = CommandSpec.of("act")
        val switchNames = buildSet<String> {
            addAll(OffloadOutput.OUTPUT_FLAGS)
            actSpec?.allOpts?.filter { it.kind == CommandSpec.Kind.SWITCH }?.forEach { opt ->
                add(opt.name)
            }
        }
        val valueNames = buildSet<String> {
            actSpec?.allOpts?.filter { it.kind != CommandSpec.Kind.SWITCH }?.forEach { opt ->
                add(opt.name)
            }
        }
        val out = ArrayList<String>(originalArgv.size + 2)
        out += "act"
        var hasBare = false
        var i = 1
        while (i < originalArgv.size) {
            val tok = originalArgv[i]
            if (tok == "--") break
            if (tok.startsWith("--") && tok.length > 2) {
                val eq = tok.indexOf('=')
                val name = if (eq > 0) tok.substring(2, eq) else tok.substring(2)
                if (name == "bare" || name == "paused") hasBare = true
                if (name == "save" && priorDoneCount > 0) {
                    if (eq < 0 && i + 1 < originalArgv.size) i++
                    i++
                    continue
                }
                if (name in switchNames) {
                    out += tok
                    i++
                    continue
                }
                if (name in valueNames) {
                    out += tok
                    if (eq < 0 && i + 1 < originalArgv.size) {
                        i++
                        out += originalArgv[i]
                    }
                    i++
                    continue
                }
            }
            // Positional step arguments are replaced by resumeSteps.
            i++
        }
        if (addBare && !hasBare) out += "--bare"
        out += resumeSteps
        return out
    }

    private fun parseContinuationPlan(argv: List<String>, session: String, res: NativeOffloadResult): ContinuationPlan {
        val c = res.data?.optJSONObject("continuation")
        val prior = c?.optInt("prior_steps_done", -1) ?: -1
        val stop = ContinuationPlan(prior, false, null, null, null)
        if (c == null || prior < 0 || !c.optBoolean("safe_resume") ||
            argv.firstOrNull() != "act" || c.optString("kind") != "act" || c.optString("session") != session) return stop
        val tail = c.optString("resume_steps").takeIf { !c.isNull("resume_steps") && it.isNotBlank() } ?: return stop
        val gen = c.optLong("display_generation", -1).takeIf { it >= 0 } ?: return stop
        val activity = c.optString("activity").takeIf { !c.isNull("activity") && it.isNotBlank() } ?: return stop
        return ContinuationPlan(prior, true,
            rewriteActArgvForContinuation(argv, tail, c.optBoolean("add_bare"), prior), gen, activity)
    }

    /**
     * When a modern `tools/call` opted into `io.modelcontextprotocol/tasks` produces an async/pending/watch result,
     * wrap it into a flat `CreateTaskResult` (`resultType: "task"`). Returns `null` for immediate synchronous results.
     *
     * Never overwrites an already-registered bridged task for the same `taskId` (prevents retries from resetting
     * the one-shot continuation state machine).
     */
    fun maybeWrap(
        server: ApiServer,
        r: ApiServer.Req,
        argv: List<String>,
        session: String,
        res: NativeOffloadResult,
        epoch: Long = Control.epoch,
        replayed: Boolean = false,
        generation: Int = server.continuationGeneration,
    ): JSONObject? {
        val tokenId = r.auth?.token?.id ?: return null
        val ownerKey = ownerKeyOf(r) ?: return null
        val now = System.currentTimeMillis()
        val code = res.codeOrDefault
        val data = res.data
        val tellUser = data?.optJSONObject("user_action")?.optString("tell_user")?.takeIf { it.isNotBlank() }

        if (code == "TASK_STARTED") {
            val bgId = data?.optString("task")?.takeIf { it.isNotBlank() } ?: return null
            val tid = PREFIX_BG + bgId
            val msg = tr(S.mcp_tasks_background_task_started)
            return taskDescriptor(tid, "working", msg, now, now, POLL_FAST_MS).put("resultType", "task")
        }

        if (code == "ASK_PENDING") {
            val askId = data?.optJSONObject("ask")?.optInt("id", -1)?.takeIf { it > 0 } ?: return null
            val tid = PREFIX_ASK + askId
            val msg = tellUser ?: tr(S.mcp_tasks_waiting_for_the_user_to)
            val entry = synchronized(lock) {
                pruneLocked(now)
                val existing = bridged[tid]
                if (existing != null && (existing.ownerKey != ownerKey || existing.tokenId != tokenId)) return null
                if (existing != null) {
                    existing
                } else {
                    if (replayed || generation != server.continuationGeneration || !canRegisterLocked()) return null
                    BridgedTask(
                        taskId = tid,
                        kind = "ask",
                        askId = askId,
                        confirmId = null,
                        ownerKey = ownerKey,
                        tokenId = tokenId,
                        session = session,
                        initialResult = res,
                        continuation = ContinuationPlan(0, safeResume = true, resumeArgv = argv.toList(), null, null),
                        createdAt = now,
                        waitStatusMessage = msg,
                        server = server, caller = DeferredCaller(r), epoch = epoch, generation = generation,
                        run = res.runReceipt ?: RunBook.Run(tokenId, ownerKey, session, argv.firstOrNull()?.takeIf { CommandSpec.of(it) != null } ?: "unknown", false)
                            .also { it.finish(res.codeOrDefault, false, res.data) },
                    ).also {
                        bridged[tid] = it
                        pruneLocked(now)
                    }
                }
            }
            val snap = refreshDecision(entry, fromDecision = true) // the phone may have answered before registration
            return taskDescriptor(tid, snap.wireStatus, snap.statusMessage, snap.createdAt, snap.lastUpdatedAt, POLL_FAST_MS)
                .put("resultType", "task").withRun(entry.run)
        }

        if (code == "CONFIRM_PENDING" || code == "NEEDS_CONFIRM") {
            val cfmId = data?.optJSONObject("confirm")?.optString("id")?.takeIf { it.isNotBlank() } ?: return null
            val tid = PREFIX_CFM + cfmId
            val msg = tellUser ?: tr(S.mcp_tasks_waiting_for_the_user_to_2)
            val entry = synchronized(lock) {
                pruneLocked(now)
                val existing = bridged[tid]
                if (existing != null && (existing.ownerKey != ownerKey || existing.tokenId != tokenId)) return null
                if (existing != null) {
                    existing
                } else {
                    val plan = parseContinuationPlan(argv, session, res)
                    if (replayed || generation != server.continuationGeneration || !canRegisterLocked()) return null
                    BridgedTask(
                        taskId = tid,
                        kind = "cfm",
                        askId = -1,
                        confirmId = cfmId,
                        ownerKey = ownerKey,
                        tokenId = tokenId,
                        session = session,
                        initialResult = res,
                        continuation = plan,
                        createdAt = now,
                        waitStatusMessage = msg,
                        server = server, caller = DeferredCaller(r), epoch = epoch, generation = generation,
                        run = res.runReceipt ?: RunBook.Run(tokenId, ownerKey, session, argv.firstOrNull()?.takeIf { CommandSpec.of(it) != null } ?: "unknown", false)
                            .also { it.finish(res.codeOrDefault, false, res.data) },
                    ).also {
                        bridged[tid] = it
                        pruneLocked(now)
                    }
                }
            }
            val snap = refreshDecision(entry, fromDecision = true) // the phone may have answered before registration
            return taskDescriptor(tid, snap.wireStatus, snap.statusMessage, snap.createdAt, snap.lastUpdatedAt, POLL_FAST_MS)
                .put("resultType", "task").withRun(entry.run)
        }

        if (res.exitCode == 0) {
            val keepName = data?.optString("keep")?.takeIf { it.isNotBlank() }
            if (keepName != null) {
                val tid = PREFIX_KEEP + keepName
                synchronized(lock) { cancelledKeeps.remove("$ownerKey:$keepName") }
                val msg = tr(S.mcp_tasks_background_watch_started, keepName)
                return taskDescriptor(tid, "working", msg, now, now, POLL_KEEP_MS).put("resultType", "task")
            }
        }
        return null
    }

    /**
     * Standard `tasks/get` (`GetTaskResult`): returns flat `DetailedTask` with `resultType: "complete"`,
     * inlining `"result"` (`CallToolResult`, including `isError: true`) when `status == "completed"`,
     * and inlining `"error"` when `status == "failed"`.
     */
    fun handleGet(
        server: ApiServer,
        r: ApiServer.Req,
        id: Any,
        params: JSONObject,
        toToolResult: (ApiServer, NativeOffloadResult, Boolean, String?) -> JSONObject,
    ): JSONObject {
        val tokenId = r.auth?.token?.id ?: return McpProtocol.jsonRpcError(id, -32602, "missing auth")
        val ownerKey = ownerKeyOf(r) ?: return McpProtocol.jsonRpcError(id, -32602, "missing auth")
        val taskId = params.optString("taskId").trim()
        if (taskId.isEmpty()) return McpProtocol.jsonRpcError(id, -32602, "missing taskId")
        // Active status is small; a terminal tasks/get may instead render full-size media.
        // Only make that transition after ownership and the current task state are known.
        var busy = false
        val detailed = describeTask(server, r, ownerKey, tokenId, taskId, includePayload = true) { srv, result, replayed, session ->
            if (r.allowLargeResult()) toToolResult(srv, result, replayed, session)
            else { busy = true; JSONObject() }
        } ?: return McpProtocol.jsonRpcError(id, -32602, "TASK_NOT_FOUND: $taskId")
        if (busy) return McpProtocol.jsonRpcError(id, -32000, "SERVER_BUSY: retry tasks/get shortly")
        return McpProtocol.jsonRpcResult(id, detailed.put("resultType", "complete"))
    }

    fun handleResult(
        server: ApiServer,
        r: ApiServer.Req,
        id: Any,
        params: JSONObject,
        toToolResult: (ApiServer, NativeOffloadResult, Boolean, String?) -> JSONObject,
    ): JSONObject {
        val tokenId = r.auth?.token?.id ?: return McpProtocol.jsonRpcError(id, -32602, "missing auth")
        val ownerKey = ownerKeyOf(r) ?: return McpProtocol.jsonRpcError(id, -32602, "missing auth")
        val taskId = params.optString("taskId").trim()
        if (taskId.isEmpty()) return McpProtocol.jsonRpcError(id, -32602, "missing taskId")

        return when {
            taskId.startsWith(PREFIX_BG) -> {
                val t = Tasks.findForToken(tokenId, taskId.removePrefix(PREFIX_BG))
                    ?: return McpProtocol.jsonRpcError(id, -32602, "TASK_NOT_FOUND: $taskId")
                if (t.state == "cancelled") {
                    return McpProtocol.jsonRpcError(id, -32602, "task $taskId was cancelled")
                }
                val res = t.result
                    ?: return McpProtocol.jsonRpcError(id, -32602, "task $taskId is still working")
                val out = toToolResult(server, res, false, t.session).put("resultType", "complete")
                McpProtocol.jsonRpcResult(id, out)
            }
            taskId.startsWith(PREFIX_ASK) || taskId.startsWith(PREFIX_CFM) -> {
                val entry = findBridged(ownerKey, tokenId, taskId)
                    ?: return McpProtocol.jsonRpcError(id, -32602, "TASK_NOT_FOUND: $taskId")
                refreshDecision(entry)
                synchronized(entry.lock) {
                    // The task owner was checked above: charge its session, not a header supplied by the poller.
                    if (entry.phase == Phase.REPLAYING && !r.allowWait(entry.session))
                        return McpProtocol.jsonRpcError(id, -32000, "SERVER_BUSY: retry tasks/result shortly")
                    val deadline = System.currentTimeMillis() + 5_000L
                    while (entry.phase == Phase.REPLAYING && System.currentTimeMillis() < deadline) {
                        val rem = (deadline - System.currentTimeMillis()).coerceAtMost(200L)
                        if (rem > 0L) entry.lock.wait(rem)
                    }
                }
                val snap = snapshotBridged(entry)
                when (snap.phase) {
                    Phase.COMPLETED -> {
                        val res = snap.finalResult
                            ?: return McpProtocol.jsonRpcError(id, -32603, "missing task result")
                        McpProtocol.jsonRpcResult(id, toToolResult(server, res, false, entry.session).put("resultType", "complete"))
                    }
                    Phase.FAILED -> {
                        val err = snap.protocolError
                        McpProtocol.jsonRpcError(
                            id,
                            err?.optInt("code", -32603) ?: -32603,
                            err?.optString("message")?.takeIf { it.isNotBlank() } ?: "task execution failed",
                        )
                    }
                    Phase.CANCELLED -> McpProtocol.jsonRpcError(id, -32602, "task $taskId was cancelled")
                    Phase.WAITING_PHONE, Phase.REPLAYING -> McpProtocol.jsonRpcError(id, -32602, "task $taskId is still working")
                }
            }
            taskId.startsWith(PREFIX_KEEP) -> {
                val name = taskId.removePrefix(PREFIX_KEEP)
                val live = VScreenRules.list().firstOrNull { it.spec.agentId == tokenId && it.spec.name == name }
                    ?: return McpProtocol.jsonRpcError(id, -32602, "TASK_NOT_FOUND: $taskId")
                if (!live.stopped) return McpProtocol.jsonRpcError(id, -32602, "task $taskId is still working")
                if (synchronized(lock) { "$ownerKey:$name" in cancelledKeeps }) {
                    return McpProtocol.jsonRpcError(id, -32602, "task $taskId was cancelled")
                }
                val keepRes = keepResultOf(live)
                val out = toToolResult(server, keepRes, false, live.spec.sid).put("resultType", "complete")
                McpProtocol.jsonRpcResult(id, out)
            }
            else -> McpProtocol.jsonRpcError(id, -32602, "TASK_NOT_FOUND: $taskId")
        }
    }

    /**
     * Cooperative atomic `tasks/cancel`:
     * - Never overwrites an already-terminal task (`completed` / `failed` / `cancelled`).
     * - When `WAITING_PHONE`, atomically transitions to `CANCELLED` (and withdraws `UserAsk` if applicable).
     * - When `REPLAYING`, marks cooperative cancellation (`cancelRequested = true`, `activeCall.cancelled = true`)
     *   and accurately reports current status (`working`) until the replay thread settles into a single terminal state.
     */
    fun handleCancel(server: ApiServer, r: ApiServer.Req, id: Any, params: JSONObject): JSONObject {
        val tokenId = r.auth?.token?.id ?: return McpProtocol.jsonRpcError(id, -32602, "missing auth")
        val ownerKey = ownerKeyOf(r) ?: return McpProtocol.jsonRpcError(id, -32602, "missing auth")
        val taskId = params.optString("taskId").trim()
        if (taskId.isEmpty()) return McpProtocol.jsonRpcError(id, -32602, "missing taskId")
        val now = System.currentTimeMillis()

        return when {
            taskId.startsWith(PREFIX_BG) -> {
                val t = Tasks.cancelForToken(tokenId, taskId.removePrefix(PREFIX_BG))
                    ?: return McpProtocol.jsonRpcError(id, -32602, "TASK_NOT_FOUND: $taskId")
                val status = when {
                    t.state == "cancelled" -> "cancelled"
                    t.result != null -> "completed"
                    else -> "working"
                }
                val msg = when (status) {
                    "cancelled" -> tr(S.mcp_tasks_task_cancelled)
                    "completed" -> tr(S.mcp_tasks_task_already_completed)
                    else -> tr(S.mcp_tasks_cancellation_requested)
                }
                val desc = taskDescriptor(taskId, status, msg, t.startedAt, if (t.endedAt > 0L) t.endedAt else now, POLL_FAST_MS).withRun(t.run)
                McpProtocol.jsonRpcResult(id, desc.put("resultType", "complete"))
            }
            taskId.startsWith(PREFIX_ASK) || taskId.startsWith(PREFIX_CFM) -> {
                val entry = findBridged(ownerKey, tokenId, taskId)
                    ?: return McpProtocol.jsonRpcError(id, -32602, "TASK_NOT_FOUND: $taskId")
                var withdrawAsk = false
                val snap = synchronized(entry.lock) {
                    when (entry.phase) {
                        Phase.WAITING_PHONE -> {
                            entry.cancelRequested = true
                            entry.phase = Phase.CANCELLED
                            entry.statusMessage = if (entry.kind == "ask") {
                                tr(S.mcp_tasks_ask_task_cancelled)
                            } else {
                                tr(S.mcp_tasks_confirmation_wait_handle_cancelled)
                            }
                            entry.completedAt = now
                            entry.lastUpdatedAt = now
                            entry.lock.notifyAll()
                            withdrawAsk = entry.kind == "ask"
                        }
                        Phase.REPLAYING -> {
                            // Do NOT lie and mark cancelled while replay is still executing; signal cooperative cancel
                            // so the single replay completion transition picks either CANCELLED or COMPLETED.
                            entry.cancelRequested = true
                            entry.activeCall?.cancelled = true
                            entry.statusMessage = tr(S.mcp_tasks_cancellation_requested_waiting_for_execu)
                            entry.lastUpdatedAt = now
                        }
                        Phase.COMPLETED, Phase.FAILED, Phase.CANCELLED -> {
                            // Terminal state is strictly immutable.
                        }
                    }
                    snapshotBridgedLocked(entry)
                }
                if (withdrawAsk) {
                    val ask = UserAsk.byId(entry.askId)
                    if (ask != null && ask.token == tokenId && ask.answer == null && !UserAsk.taken(ask)) {
                        UserAsk.withdraw(server.ctxFiles(), ask)
                    }
                }
                val desc = taskDescriptor(taskId, snap.wireStatus, snap.statusMessage, snap.createdAt, snap.lastUpdatedAt, POLL_FAST_MS).withRun(entry.run)
                McpProtocol.jsonRpcResult(id, desc.put("resultType", "complete"))
            }
            taskId.startsWith(PREFIX_KEEP) -> {
                val name = taskId.removePrefix(PREFIX_KEEP)
                val live = VScreenRules.list().firstOrNull { it.spec.agentId == tokenId && it.spec.name == name }
                    ?: return McpProtocol.jsonRpcError(id, -32602, "TASK_NOT_FOUND: $taskId")
                val status: String
                val msg: String
                if (!live.stopped) {
                    synchronized(lock) { cancelledKeeps += "$ownerKey:$name" }
                    VScreenRules.stop(tokenId, name)
                    status = "cancelled"
                    msg = tr(S.mcp_tasks_watch_stopped)
                } else {
                    val wasCancelled = synchronized(lock) { "$ownerKey:$name" in cancelledKeeps }
                    status = if (wasCancelled) "cancelled" else "completed"
                    msg = if (wasCancelled) tr(S.mcp_tasks_watch_stopped) else tr(S.mcp_tasks_watch_already_completed)
                }
                val desc = taskDescriptor(taskId, status, msg, live.startedAt, if (live.endedAt > 0L) live.endedAt else now, POLL_KEEP_MS)
                McpProtocol.jsonRpcResult(id, desc.put("resultType", "complete"))
            }
            else -> McpProtocol.jsonRpcError(id, -32602, "TASK_NOT_FOUND: $taskId")
        }
    }

    fun handleList(server: ApiServer, r: ApiServer.Req, id: Any): JSONObject {
        val tokenId = r.auth?.token?.id ?: return McpProtocol.jsonRpcError(id, -32602, "missing auth")
        val ownerKey = ownerKeyOf(r) ?: return McpProtocol.jsonRpcError(id, -32602, "missing auth")
        val arr = JSONArray()
        for (t in Tasks.listForToken(tokenId)) {
            arr.put(describeBg(server, t, includePayload = false, toToolResult = null))
        }
        val entries = synchronized(lock) {
            pruneLocked(System.currentTimeMillis())
            bridged.values.filter { it.ownerKey == ownerKey && it.tokenId == tokenId }.toList()
        }
        for (e in entries) {
            val snap = refreshDecision(e)
            arr.put(taskDescriptor(e.taskId, snap.wireStatus, snap.statusMessage, snap.createdAt, snap.lastUpdatedAt, POLL_FAST_MS).withRun(e.run))
        }
        for (live in VScreenRules.list().filter { it.spec.agentId == tokenId }) {
            arr.put(describeKeep(server, ownerKey, live, includePayload = false, toToolResult = null))
        }
        return McpProtocol.jsonRpcResult(
            id,
            JSONObject()
                .put("tasks", arr)
                .put("resultType", "complete"),
        )
    }

    private fun findBridged(ownerKey: String, tokenId: String, taskId: String): BridgedTask? = synchronized(lock) {
        pruneLocked(System.currentTimeMillis())
        bridged[taskId]?.takeIf { it.ownerKey == ownerKey && it.tokenId == tokenId }
    }

    private fun describeTask(
        server: ApiServer,
        r: ApiServer.Req,
        ownerKey: String,
        tokenId: String,
        taskId: String,
        includePayload: Boolean,
        toToolResult: ((ApiServer, NativeOffloadResult, Boolean, String?) -> JSONObject)?,
    ): JSONObject? = when {
        taskId.startsWith(PREFIX_BG) ->
            Tasks.findForToken(tokenId, taskId.removePrefix(PREFIX_BG))?.let {
                describeBg(server, it, includePayload, toToolResult)
            }
        taskId.startsWith(PREFIX_ASK) || taskId.startsWith(PREFIX_CFM) ->
            findBridged(ownerKey, tokenId, taskId)?.let { entry ->
                val snap = refreshDecision(entry)
                val out = taskDescriptor(entry.taskId, snap.wireStatus, snap.statusMessage, snap.createdAt, snap.lastUpdatedAt, POLL_FAST_MS).withRun(entry.run)
                if (includePayload) {
                    when (snap.phase) {
                        Phase.COMPLETED -> snap.finalResult?.let { res ->
                            toToolResult?.let { render -> out.put("result", render(server, res, false, entry.session)) }
                        }
                        Phase.FAILED -> snap.protocolError?.let { err -> out.put("error", err) }
                        else -> Unit
                    }
                }
                out
            }
        taskId.startsWith(PREFIX_KEEP) ->
            VScreenRules.list().firstOrNull { it.spec.agentId == tokenId && it.spec.name == taskId.removePrefix(PREFIX_KEEP) }
                ?.let { describeKeep(server, ownerKey, it, includePayload, toToolResult) }
        else -> null
    }

    private fun describeBg(
        server: ApiServer,
        t: Tasks.Task,
        includePayload: Boolean,
        toToolResult: ((ApiServer, NativeOffloadResult, Boolean, String?) -> JSONObject)?,
    ): JSONObject {
        val tid = PREFIX_BG + t.id
        val res = t.result
        val updated = if (t.endedAt > 0L) t.endedAt else System.currentTimeMillis()
        val (status, msg) = when {
            t.state == "cancelled" -> "cancelled" to tr(S.mcp_tasks_task_cancelled)
            res == null -> "working" to (t.call.lastProgress ?: tr(S.mcp_tasks_background_task_running))
            res.exitCode == 0 -> "completed" to tr(S.mcp_tasks_task_completed)
            // Per ext-tasks 2026-07-28: tool results with isError=true still complete with status="completed" + inline result.
            else -> "completed" to res.codeOrDefault
        }
        val out = taskDescriptor(tid, status, msg, t.startedAt, updated, POLL_FAST_MS).withRun(t.run)
        if (includePayload && status == "completed" && res != null && toToolResult != null) {
            out.put("result", toToolResult(server, res, false, t.session))
        }
        return out
    }

    private fun keepResultOf(live: VScreenRules.Live): NativeOffloadResult {
        val summary = live.lastFire ?: live.endReason ?: live.status
        return NativeOffloadResult(
            exitCode = 0,
            output = summary + "\n",
            code = "OK",
            data = live.json(),
        )
    }

    private fun describeKeep(
        server: ApiServer,
        ownerKey: String,
        live: VScreenRules.Live,
        includePayload: Boolean,
        toToolResult: ((ApiServer, NativeOffloadResult, Boolean, String?) -> JSONObject)?,
    ): JSONObject {
        val tid = PREFIX_KEEP + live.spec.name
        val updated = if (live.endedAt > 0L) live.endedAt else System.currentTimeMillis()
        val wasCancelled = synchronized(lock) { "$ownerKey:${live.spec.name}" in cancelledKeeps }
        val status = when {
            !live.stopped -> "working"
            wasCancelled -> "cancelled"
            else -> "completed"
        }
        val msg = if (!live.stopped) live.status else (live.lastFire ?: live.endReason ?: live.status)
        val out = taskDescriptor(tid, status, msg, live.startedAt, updated, POLL_KEEP_MS)
        if (includePayload && status == "completed" && toToolResult != null) {
            out.put("result", toToolResult(server, keepResultOf(live), false, live.spec.sid))
        }
        return out
    }

    private fun snapshotBridged(entry: BridgedTask): Snapshot = synchronized(entry.lock) {
        snapshotBridgedLocked(entry)
    }

    private fun snapshotBridgedLocked(entry: BridgedTask): Snapshot = Snapshot(
        phase = entry.phase,
        wireStatus = entry.wireStatusLocked(),
        statusMessage = entry.statusMessage,
        createdAt = entry.createdAt,
        lastUpdatedAt = entry.lastUpdatedAt,
        finalResult = entry.finalResult,
        protocolError = entry.protocolError,
    )

    private fun buildSafeStopAfterConfirmResult(entry: BridgedTask): NativeOffloadResult {
        val priorData = entry.initialResult.data?.let { JSONObject(it.toString()) } ?: JSONObject()
        priorData.put("confirmed", true)
        priorData.put("continuation_skipped", true)
        if (entry.continuation.priorDoneCount >= 0) priorData.put("prior_steps_done", entry.continuation.priorDoneCount)
        priorData.put("fresh_request_required", true)
        val msg = if (entry.continuation.priorDoneCount >= 0) tr(S.mcp_tasks_user_approved_confirmation_on_the, entry.continuation.priorDoneCount) else tr(S.mcp_tasks_approved_stopped_safely_without_replayin)
        return NativeOffloadResult(
            exitCode = 1,
            output = msg,
            code = "CONTINUATION_SKIPPED",
            data = priorData,
        )
    }

    private fun buildDriftStopResult(entry: BridgedTask, driftReason: String): NativeOffloadResult {
        val priorData = entry.initialResult.data?.let { JSONObject(it.toString()) } ?: JSONObject()
        priorData.put("confirmed", true)
        priorData.put("continuation_skipped", true)
        priorData.put("drift_reason", driftReason)
        val msg = tr(S.mcp_tasks_user_approved_confirmation_but_the, driftReason)
        return NativeOffloadResult(
            exitCode = 1,
            output = msg,
            code = "STALE_ELEMENT",
            data = priorData,
        )
    }

    internal fun phoneDecision(taskId: String) {
        val entry = synchronized(lock) { bridged[taskId] } ?: return
        refreshDecision(entry, fromDecision = true)
    }

    /** Readers may discover expiry or denial. Only phone delivery (including registration after delivery) can dispatch. */
    private fun refreshDecision(entry: BridgedTask, fromDecision: Boolean = false): Snapshot {
        val now = System.currentTimeMillis()
        var launchReplay: List<String>? = null
        val snap = synchronized(entry.lock) {
            if (entry.isTerminalLocked() || entry.phase == Phase.REPLAYING) {
                return@synchronized snapshotBridgedLocked(entry)
            }
            if (entry.kind == "ask") {
                val ask = UserAsk.byId(entry.askId)?.takeIf { it.token == entry.tokenId }
                when {
                    ask == null -> {
                        entry.phase = Phase.COMPLETED
                        entry.finalResult = NativeOffloadResult(1, tr(S.mcp_tasks_question_expired), "ASK_PENDING")
                        entry.statusMessage = tr(S.mcp_tasks_question_expired_2)
                        entry.completedAt = now
                        entry.lastUpdatedAt = now
                        entry.lock.notifyAll()
                    }
                    ask.answer == null -> Unit
                    ask.answer == false -> {
                        entry.phase = Phase.COMPLETED
                        entry.finalResult = NativeOffloadResult(1, tr(S.mcp_tasks_the_user_declined_to_answer), "ASK_DECLINED")
                        entry.statusMessage = tr(S.mcp_tasks_user_declined)
                        entry.completedAt = now
                        entry.lastUpdatedAt = now
                        entry.lock.notifyAll()
                    }
                    ask.answer == true && ask.decisionDelivered && fromDecision -> {
                        // Collect the recorded answer, never re-invoke the original tool (e.g. teach --again).
                        val res = if (ask.session != entry.session || entry.caller.liveToken() == null)
                            NativeOffloadResult(1, "BAD_TOKEN", "BAD_TOKEN")
                        else entry.server.collectPhoneAnswer(ask, entry.continuation.resumeArgv.orEmpty())
                        entry.finalResult = res
                        entry.phase = Phase.COMPLETED
                        entry.statusMessage = if (res.exitCode == 0) tr(S.mcp_tasks_user_answered_collected_result) else res.codeOrDefault
                        entry.lastUpdatedAt = now
                        entry.completedAt = now
                        entry.lock.notifyAll()
                    }
                }
                return@synchronized snapshotBridgedLocked(entry)
            }

            // cfm_<id>
            val req = StrongConfirm.byId(entry.confirmId)?.takeIf { it.tokenId == entry.tokenId }
            when {
                req == null -> {
                    entry.phase = Phase.COMPLETED
                    entry.finalResult = NativeOffloadResult(1, tr(S.mcp_tasks_confirmation_expired), "CONFIRM_PENDING")
                    entry.statusMessage = tr(S.mcp_tasks_confirmation_expired_2)
                    entry.completedAt = now
                    entry.lastUpdatedAt = now
                    entry.lock.notifyAll()
                }
                req.answer == null -> Unit
                req.answer == false -> {
                    entry.phase = Phase.COMPLETED
                    entry.finalResult = NativeOffloadResult(1, tr(S.mcp_tasks_the_user_denied_confirmation_on), "USER_DENIED")
                    entry.statusMessage = tr(S.mcp_tasks_user_denied_confirmation)
                    entry.completedAt = now
                    entry.lastUpdatedAt = now
                    entry.lock.notifyAll()
                }
                req.answer == true && req.decisionDelivered && fromDecision -> {
                    if (!req.bridgeClaim.compareAndSet(false, true) || !entry.continuation.safeResume || entry.continuation.resumeArgv == null || req.used || req.screenLabel != null) {
                        entry.phase = Phase.COMPLETED
                        entry.finalResult = buildSafeStopAfterConfirmResult(entry)
                        entry.statusMessage = tr(S.mcp_tasks_approved_stopped_safely_without_replayin)
                        entry.completedAt = now
                        entry.lastUpdatedAt = now
                        entry.lock.notifyAll()
                    } else {
                        entry.phase = Phase.REPLAYING
                        entry.statusMessage = tr(S.mcp_tasks_user_approved_continuing_remaining_steps)
                        entry.lastUpdatedAt = now
                        launchReplay = entry.continuation.resumeArgv
                    }
                }
            }
            snapshotBridgedLocked(entry)
        }

        launchReplay?.let { resumeArgv ->
            launchContinuationThread(entry, resumeArgv)
        }
        return snap
    }

    private fun launchContinuationThread(
        entry: BridgedTask,
        resumeArgv: List<String>,
    ) {
        Thread({
            // Abort before side effects if cancelled before thread even started.
            val cancelledEarly = synchronized(entry.lock) {
                if (entry.phase != Phase.REPLAYING) return@Thread
                if (entry.cancelRequested) {
                    val t = System.currentTimeMillis()
                    entry.phase = Phase.CANCELLED
                    entry.statusMessage = tr(S.mcp_tasks_task_cancelled)
                    entry.completedAt = t
                    entry.lastUpdatedAt = t
                    entry.lock.notifyAll()
                    true
                } else false
            }
            if (cancelledEarly) return@Thread

            val detached = entry.caller.request()
            if (detached == null || Control.epoch != entry.epoch || entry.server.continuationGeneration != entry.generation) {
                synchronized(entry.lock) {
                    if (entry.phase == Phase.REPLAYING) {
                        entry.phase = Phase.COMPLETED
                        val code = if (detached == null) "BAD_TOKEN" else "CONTROL_CHANGED"
                        entry.finalResult = NativeOffloadResult(1, code, code, JSONObject().put("continuation_skipped", true))
                        entry.statusMessage = code
                        entry.completedAt = System.currentTimeMillis()
                        entry.lastUpdatedAt = entry.completedAt
                        entry.lock.notifyAll()
                    }
                }
                return@Thread
            }
            if (entry.kind == "cfm") {
                val drift = runCatching { continuationPageVerifier(
                    entry.session,
                    entry.continuation.expectedGeneration,
                    entry.continuation.expectedActivity,
                ) }.getOrElse { "STALE_ELEMENT" }
                if (drift != null) {
                    val driftRes = buildDriftStopResult(entry, drift)
                    synchronized(entry.lock) {
                        if (entry.phase == Phase.REPLAYING) {
                            val t = System.currentTimeMillis()
                            entry.phase = Phase.COMPLETED
                            entry.finalResult = driftRes
                            entry.statusMessage = tr(S.mcp_tasks_screen_changed_stopped_safely)
                            entry.completedAt = t
                            entry.lastUpdatedAt = t
                            entry.activeCall = null
                            entry.lock.notifyAll()
                        }
                    }
                    return@Thread
                }
            }

            var runResult: NativeOffloadResult? = null
            var runException: Throwable? = null
            try {
                val (res, _) = entry.server.runFor(
                    detached,
                    resumeArgv,
                    entry.session,
                    requestId = "mcptask:${entry.taskId}",
                    onStep = null,
                    onCallCreated = { call ->
                        synchronized(entry.lock) {
                            call.runReceipt = entry.run
                            call.epoch = entry.epoch
                            call.deferredCheck = {
                                when {
                                    call.cancelled -> "CANCELLED"
                                    Control.epoch != entry.epoch || entry.server.continuationGeneration != entry.generation -> "CONTROL_CHANGED"
                                    entry.caller.liveToken() == null -> "BAD_TOKEN"
                                    StrongConfirm.byId(entry.confirmId)?.let { it.answer == true && !it.used } != true -> "CONFIRM_PENDING"
                                    continuationPageVerifier(entry.session, entry.continuation.expectedGeneration, entry.continuation.expectedActivity) != null -> "STALE_ELEMENT"
                                    else -> null
                                }
                            }
                            entry.activeCall = call
                            if (entry.cancelRequested) call.cancelled = true
                        }
                    },
                )
                runResult = res
            } catch (t: Throwable) {
                AppLogger.warning("McpTasks", "continuation failed for ${entry.taskId}: ${t.message}")
                runException = t
            }

            synchronized(entry.lock) {
                entry.activeCall = null
                if (entry.phase != Phase.REPLAYING) return@synchronized
                val doneAt = System.currentTimeMillis()
                when {
                    runException != null -> {
                        if (entry.cancelRequested) {
                            entry.phase = Phase.CANCELLED
                            entry.statusMessage = tr(S.mcp_tasks_task_cancelled)
                        } else {
                            entry.phase = Phase.FAILED
                            entry.protocolError = JSONObject()
                                .put("code", -32603)
                                .put("message", tr(S.mcp_tasks_internal_error_during_task_continuation))
                            entry.statusMessage = tr(S.mcp_tasks_continuation_failed)
                        }
                    }
                    entry.cancelRequested && runResult?.codeOrDefault == "CANCELLED" -> {
                        entry.phase = Phase.CANCELLED
                        entry.statusMessage = tr(S.mcp_tasks_task_cancelled)
                    }
                    else -> {
                        val returned = runResult!!
                        val res = if (returned.codeOrDefault in setOf("CONFIRM_PENDING", "NEEDS_CONFIRM", "ASK_PENDING")) {
                            // This was a different prompt inside the approved tail. Don't chain another command or
                            // advertise a live continuation which no longer has a bridge.
                            val data = returned.data?.let { JSONObject(it.toString()) } ?: JSONObject()
                            returned.copy(data = data.put("continuation_skipped", true).put("fresh_request_required", true))
                        } else returned
                        entry.phase = Phase.COMPLETED
                        entry.finalResult = res
                        entry.statusMessage = if (res.exitCode == 0) tr(S.mcp_tasks_completed) else res.codeOrDefault
                    }
                }
                entry.completedAt = doneAt
                entry.lastUpdatedAt = doneAt
                entry.lock.notifyAll()
            }
        }, "vscreen-mcp-task").apply { isDaemon = true; start() }
    }

}

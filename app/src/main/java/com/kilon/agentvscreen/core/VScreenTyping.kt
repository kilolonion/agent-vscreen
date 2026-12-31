package com.kilon.agentvscreen.core

import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.trPair
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
import com.kilon.agentvscreen.core.BackgroundOperation.ActionError
import com.kilon.agentvscreen.tr
import com.kilon.agentvscreen.host.VScreenAccessibilityService
import java.util.concurrent.TimeUnit

/**
 * 1.2: typing, taken out of BackgroundOperation (which owns the screen's life, not what is written on it).
 * Three ways, in this order: write into the focused field through accessibility (any language), inject key events
 * through the display service (ASCII), clipboard + paste (the rest). What the field reads afterwards is returned as a
 * fact; a password field gives its length only. The typed text is never logged.
 *
 * 2.0.2-beta2 (field report: an agent stuck pasting Chinese, telling the user to bring itself to the front and keep the
 * screen on): the paste no longer depends on who is in front.
 * - The clip is written by the screen service as the shell user ([VScreenRemoteDisplay.clipPut]), which the system
 *   lets write (and read back, to restore the user's clip) from the background; this app's own clipboard is the
 *   fallback only when the service is not there.
 * - The app on the screen can read the clip only while it has input focus. A screen without a focus of its own
 *   (before Android 14, or when the system refused it) is given the focus for the key or paste ([ensureInputFocus]);
 *   the action's focus guard hands it back to the main screen afterwards. Before, a `type` in a later act than the tap
 *   went nowhere: the guard had already given the focus back.
 * - Where keys cannot reach the screen (phone screen off), the field's own paste action (accessibility) is used.
 * - Replacing (`type`, not `type+`) selects what the box holds before keys or a paste, so they replace it as the
 *   accessibility write does.
 */
object VScreenTyping {
    /** 1.3.0-beta14: the focused field, for the full screen page's box that mirrors it. [key] tells fields apart. */
    class FieldNow(val text: String, val password: Boolean, val key: String)

    fun fieldNow(displayId: Int): FieldNow? = runCatching {
        focusedEditable(displayId)?.let { n ->
            val b = Rect().also { n.getBoundsInScreen(it) }
            FieldNow(if (n.isPassword) "" else fieldText(n), n.isPassword, "${n.viewIdResourceName}@${b.left},${b.top},${b.right},${b.bottom}")
        }
    }.getOrNull()

    /**
     * 1.3.0-beta14: make the focused field read [value] (the user's box mirrors it: typing, deleting, the keyboard's
     * own keys). Accessibility writes the whole value; without it, the difference from [was] goes as delete keys and
     * then the added text (keys, or paste for non-ASCII). Replaces the old one-shot "append what was sent", which read
     * the field's hint as its content ("搜索设置项" + "蓝牙") and could not delete.
     */
    fun setField(displayId: Int, value: String, was: String) {
        val svc = VScreenAccessibilityService.getInstance()
        val node = if (svc != null) runCatching { focusedEditable(displayId) }.getOrNull() else null
        Control.admitInput()
        // It writes the whole value, so an answer that got lost does no harm: the next change writes it again.
        if (node != null && !node.isPassword && svc!!.setNodeText(node, value) != Delivery.NOT_SENT) return
        val common = was.commonPrefixWith(value).length
        repeat(was.length - common) { VScreenShell.key(displayId, "del") }
        val add = value.substring(common)
        if (add.isEmpty()) return
        if (add.all { it.code in 32..126 }) { val r = VScreenShell.typeKeys(displayId, add); if (!r.ok) throw ActionError(r.code, r.message) }
        else pasteText(displayId, add)
    }

    /**
     * The field typing goes into. findFocus(FOCUS_INPUT) first; Flutter and some WebViews do not report input focus,
     * so then a focused editable node, then the only visible editable node on the screen.
     */
    /**
     * The field typing goes to: the editable that has input focus. v0.5: an editable that merely exists (a browser's
     * address bar while the page's own field is invisible to accessibility) is NOT it — writing there typed into the
     * address bar while the tool said "typed". When the caller tapped at [at], an editable under that point counts too
     * (some toolkits report focus late or never).
     */
    private fun focusedEditable(displayId: Int, at: Pair<Int, Int>? = null): AccessibilityNodeInfo? {
        // 2.0.0-beta6 (6.10 #3): never call global `findFocus(FOCUS_INPUT)` — on Android it can escape to display 0
        // and return the user's main-screen input box. Search only inside the display-scoped, own-package-filtered tree.
        if (displayId <= android.view.Display.DEFAULT_DISPLAY) return null
        val snap = A11yTree.snapshot(displayId)
        val edits = snap.editables()
        edits.firstOrNull { it.focused }?.let { return it.info }
        snap.nodes.firstOrNull { it.editable && it.focused }?.let { return it.info }
        // 1.4.0-beta13: [at] is a frame point; the bounds are input space (see VScreenDisplay.toFrame).
        val d = BackgroundOperation.displayById(displayId)
        if (at != null) return edits.filter { (d?.toFrame(it.box) ?: it.box).contains(at.first, at.second) }.minByOrNull { it.box.width().toLong() * it.box.height() }?.info
        return null
    }

    /** What the field holds: never its hint (some apps report the hint as text without saying so). */
    private fun fieldText(n: AccessibilityNodeInfo): String {
        if (n.isShowingHintText) return ""
        val t = n.text?.toString().orEmpty()
        val hint = n.hintText?.toString()
        return if (!hint.isNullOrEmpty() && t == hint) "" else t
    }

    /**
     * v49: type [text] into the field that has input focus and say what happened, without a verdict: the method used
     * and what the field reads afterwards (null when no field could be read; a password field gives its length only).
     * The typed text is never logged.
     */
    /** What typing did: the method, the field it went to (bounds, id) and what that field reads afterwards. */
    /** [checked] false = accessibility could not look at the screen, so [field] null says nothing about focus. */
    class TypeFact(
        val method: String,
        val field: String?,
        val bounds: Rect?,
        val fieldId: String?,
        val checked: Boolean = true,
        val password: Boolean = false,
        /** 1.3.0-beta16: keys or paste went out, but the field reads exactly what it read before (a web page or a
         *  self-drawn box whose accessibility text is its placeholder): its content cannot be read back. */
        val unreadable: Boolean = false,
        /** True when `ACTION_SET_TEXT` wrote the field via accessibility without injecting key events. */
        val viaA11y: Boolean = false,
        /** True when `a11yOnly = true` was requested but no writable node accepted `ACTION_SET_TEXT`. */
        val a11yFailed: Boolean = false,
        /** 2.0.2-beta2: what to do when the box does not show the text (set by [typeFact] for the method used). */
        val hint: String? = null,
    )

    /** 2.0.2-beta2: how `type` puts text in: chosen by the phone (AUTO), or the one the agent asked for. */
    enum class Via(val key: String) { AUTO("auto"), A11Y("a11y"), KEYS("keys"), PASTE("paste") }

    /**
     * 2.0.2-beta2: make sure key events and the clipboard reach the app on [displayId]. A screen with its own focus has
     * it already; otherwise the system's focus may be on the main screen (the focus guard gave it back after the last
     * action), and then keys go nowhere and the app cannot read the clipboard. Gives the screen's front task the focus;
     * the focus guard of the running action gives it back afterwards. Returns true when it moved the focus.
     */
    fun ensureInputFocus(displayId: Int): Boolean = runCatching {
        val d = BackgroundOperation.displayById(displayId) ?: return false
        if (d.ownFocus || !d.shellOwned || !VScreenRemoteDisplay.isConnected()) return false
        val now = VScreenRemoteDisplay.focused().getOrNull() ?: return false
        if (now.first == displayId) return false
        val top = VScreenShell.taskSource(displayId)?.let { VScreenShell.front(it) } ?: return false
        if (VScreenRemoteDisplay.focusTask(top.taskId, displayId).getOrNull() != true) return false
        // The focus change reaches the input system a moment later.
        Thread.sleep(120)
        true
    }.getOrDefault(false)

    /** Whether the app on [displayId] holds the input focus now (own focus, or the system's focus is there). */
    private fun hasInputFocus(displayId: Int): Boolean? = runCatching {
        val d = BackgroundOperation.displayById(displayId) ?: return null
        if (d.ownFocus) return true
        VScreenRemoteDisplay.focused().getOrNull()?.first?.let { it == displayId }
    }.getOrNull()

    /** True when the accessibility service is connected and can see a focused/tapped editable node on [displayId]. */
    fun hasWritableNode(displayId: Int, tappedAt: Pair<Int, Int>? = null): Boolean {
        val svc = VScreenAccessibilityService.getInstance() ?: return false
        if (BackgroundOperation.nodeRoots(displayId).isEmpty()) return false
        return runCatching { focusedEditable(displayId, tappedAt) != null }.getOrDefault(false)
    }

    /** The field that has input focus now, as "id@l,t,r,b" (null: none / not visible to accessibility). */
    fun focusedFieldKey(displayId: Int): String? = runCatching {
        focusedEditable(displayId)?.let { n -> val b = Rect().also { n.getBoundsInScreen(it) }; "${n.viewIdResourceName}@${b.left},${b.top},${b.right},${b.bottom}" }
    }.getOrNull()

    /**
     * Type into the focused field. [tappedAt] / [focusBefore]: where the agent just tapped and which field had focus
     * before that tap. When the focused field is still the one from before the tap and is not where the tap went, the
     * tap did not move focus (it hit something that is not a field): nothing is typed and the error says where focus is.
     * A tap that opened another page whose field is elsewhere (a search bar that opens a search page) moved focus, so it
     * types normally.
     */
    /**
     * Type into the focused field. [tappedAt] / [focusBefore]: where the agent just tapped and which field had focus
     * before that tap. When the focused field is still the one from before the tap and is not where the tap went, the
     * tap did not move focus (it hit something that is not a field): nothing is typed and the error says where focus is.
     * A tap that opened another page whose field is elsewhere (a search bar that opens a search page) moved focus, so it
     * types normally.
     *
     * [a11yOnly]: key events cannot reach the screen now (phone screen off): only accessibility (write, or the field's
     * own paste). [via]: the way the agent asked for; AUTO lets the phone choose.
     */
    @Throws(ActionError::class)
    fun typeFact(
        displayId: Int,
        text: String,
        append: Boolean,
        tappedAt: Pair<Int, Int>? = null,
        focusBefore: String? = null,
        a11yOnly: Boolean = false,
        via: Via = Via.AUTO,
    ): TypeFact {
        // 1.4.2-beta6: asked for every piece typed (slow and paced typing call this per character / piece), so typing
        // stops the moment the user takes over or stops, instead of going on into whatever box they are using.
        Control.admitInput()
        val svc = VScreenAccessibilityService.getInstance()
        val roots = if (svc != null) BackgroundOperation.nodeRoots(displayId) else emptyList()
        val a11y = svc != null && roots.isNotEmpty()
        val d = BackgroundOperation.displayById(displayId)
        // Focus can land a moment after the tap (Flutter): look twice.
        val node = if (a11y) focusedEditable(displayId, tappedAt) ?: run { Thread.sleep(300); focusedEditable(displayId, tappedAt) } else null
        val nbRaw = node?.let { n -> Rect().also { n.getBoundsInScreen(it) } }
        val nb = nbRaw?.let { d?.toFrame(it) ?: it }
        val nid = node?.viewIdResourceName?.substringAfterLast('/')
        // v0.5: the field with focus is not where the agent just tapped (a page's own box that accessibility cannot
        // see, while the address bar keeps focus): typing would land in the wrong place. Do not type; say where focus is.
        if (tappedAt != null && nbRaw != null && nb != null && focusBefore != null && focusBefore == "${node.viewIdResourceName}@${nbRaw.left},${nbRaw.top},${nbRaw.right},${nbRaw.bottom}") {
            val slack = Rect(nb).apply { inset(-24, -24) }
            if (!slack.contains(tappedAt.first, tappedAt.second)) throw ActionError("FOCUS_ELSEWHERE",
                trPair("没有输入：有焦点的输入框在 [${nb.left},${nb.top},${nb.right},${nb.bottom}]" + (nid?.let { "（$it）" } ?: "") +
                    "，不是你刚点的 (${tappedAt.first},${tappedAt.second})。你点的地方可能不是输入框（网页格子、画布），或者它没拿到焦点：" +
                    "看【现在】里哪个元素是“可输入”，或换一种操作（如点屏幕上的数字键）",
                    "Nothing typed: the focused input box is at [${nb.left},${nb.top},${nb.right},${nb.bottom}]" + (nid?.let { " ($it)" } ?: "") +
                    ", not where you just tapped (${tappedAt.first},${tappedAt.second}). What you tapped may not be an input box (web grid, canvas), or it did not get focus: " +
                    "check which element in [Now] is \"input\", or act differently (e.g. tap number keys on the screen)"))
        }
        val before = node?.let { fieldText(it) }.orEmpty()
        val rawBefore = node?.text?.toString()
        var wrote = false
        var pasted: Paste? = null
        val keys = !a11yOnly
        val ascii = text.all { it.code in 32..126 }
        // Replacing with keys or a paste: select what the box holds first (the accessibility write replaces by itself).
        fun selectOld() {
            if (append || node == null) return
            val has = if (node.isPassword) !rawBefore.isNullOrEmpty() else before.isNotEmpty()
            if (!has) return
            if (svc!!.selectInNode(node, rawBefore?.length ?: before.length) == Delivery.NOT_SENT && keys) VScreenShell.key(displayId, "ctrl+a").let {
                if (it.delivery == Delivery.UNKNOWN) throw ActionError(it.code, it.message)
            }
        }
        // Keys that may have gone in only in part: what the box reads afterwards decides, and nothing is typed again.
        var doubt: ActionError? = null
        fun typeKeys() {
            ensureInputFocus(displayId)
            selectOld()
            val r = VScreenShell.typeKeys(displayId, text)
            if (r.delivery == Delivery.UNKNOWN) doubt = ActionError(r.code, r.message) else if (!r.ok) throw ActionError(r.code, r.message)
        }
        fun a11yMiss() = TypeFact(method = tr(S.vscreen_typing_accessibility_write), field = null, bounds = nb, fieldId = nid,
            checked = a11y, viaA11y = false, a11yFailed = true)
        // Reading the box took time (up to 300 ms more): ask again right before writing into it.
        Control.admitInput()
        val method = when {
            via != Via.KEYS && via != Via.PASTE && node != null && svc!!.setNodeText(node, if (append) before + text else text)
                .also { if (it == Delivery.UNKNOWN) doubt = notConfirmed(tr(S.vscreen_typing_accessibility_write)) } != Delivery.NOT_SENT -> { wrote = true; tr(S.vscreen_typing_accessibility_write) }
            via == Via.A11Y -> throw ActionError("TYPE_FAILED", tr(S.vscreen_typing_a11y_cannot_write_this_box))
            via == Via.KEYS -> {
                if (!keys) return a11yMiss()
                typeKeys()
                tr(S.vscreen_typing_key_injection)
            }
            // Keys cannot reach the screen and no box is there for the field's own paste: the caller wakes the screen.
            a11yOnly && node == null -> return a11yMiss()
            via == Via.AUTO && keys && ascii && !InputReach.keysSlow(displayId) -> {
                typeKeys()
                tr(S.vscreen_typing_key_injection)
            }
            // 2.0.0-beta12 (test F3: `type 蓝牙` with no box focused wrote the user's clipboard, which the background
            // cannot read back): when the screen can be read and no box has focus, the user's clipboard is not touched.
            // 2.0.2-beta2 (field report: Chinese always failed in a WebView box while ASCII keys went in): many web
            // views never report their box's focus to accessibility, so "no focused box" is no proof that nothing
            // takes the text. With the shell's clipboard the user's clip is put back, so the paste goes ahead like the
            // keys do; the act then judges by the picture (unconfirmed when it changed). Only this app's own clipboard,
            // which cannot be put back from the background, still refuses.
            a11y && node == null && !VScreenRemoteDisplay.isConnected() -> throw ActionError("TYPE_FAILED", tr(S.vscreen_typing_nothing_typed_no_input_box))
            else -> {
                selectOld()
                val p = pasteText(displayId, text, node, keys = keys, agent = true)
                if (!p.sent) return a11yMiss()
                pasted = p
                doubt = p.doubt
                p.method
            }
        }
        if (!a11y) doubt?.let { throw it }
        if (!a11y) return TypeFact(method, null, null, null, checked = false, viaA11y = wrote)
        // 1.2.0-beta2: wait until the field shows the text (at most 2 s) instead of reading it once after a fixed
        // 250 ms: a web page reports its box's new value late, and the single early read called a typed text missing.
        var after = focusedEditable(displayId, tappedAt) ?: node
        val until = android.os.SystemClock.elapsedRealtime() + 2_000L
        while (true) {
            Thread.sleep(150)
            after = focusedEditable(displayId, tappedAt) ?: node
            com.kilon.agentvscreen.host.quiet("VScreenTyping:137") { after?.refresh() }
            val seen = after?.let { if (it.isPassword) fieldText(it).length != before.length || text.isEmpty() else fieldText(it).contains(text) } ?: true
            if (seen || android.os.SystemClock.elapsedRealtime() >= until || com.kilon.agentvscreen.cmd.Call.current()?.cancelled == true) break
        }
        // A password box gives its length only: what is in it never leaves the phone.
        val nowRaw = after?.let { if (it.isPassword) "•".repeat(fieldText(it).length) else fieldText(it) }
        val ab = after?.let { n -> Rect().also { n.getBoundsInScreen(it) } }?.let { d?.toFrame(it) ?: it }
        val unreadable = !wrote && after != null && !after.isPassword && nowRaw?.contains(text) != true && after.text?.toString() == rawBefore
        val now = nowRaw?.let { if (after?.isPassword == true) it else com.kilon.agentvscreen.cmd.ScreenText.clean(it, maxLen = 120) }
        val missing = after != null && !after.isPassword && nowRaw?.contains(text) != true
        // The words may have been in the box before: only the whole of what it should hold settles the doubt.
        doubt?.let { if (after == null || after.isPassword || nowRaw != (if (append) before + text else text)) throw it }
        val hint = if (!missing) null else when {
            wrote -> tr(S.vscreen_typing_hint_a11y_write_not_shown)
            pasted != null && hasInputFocus(displayId) == false -> tr(S.vscreen_typing_hint_paste_no_focus)
            pasted != null -> tr(S.vscreen_typing_hint_paste_not_taken)
            else -> tr(S.vscreen_typing_hint_keys_not_taken)
        }
        return TypeFact(
            method = method,
            field = now,
            bounds = ab,
            fieldId = after?.viewIdResourceName?.substringAfterLast('/')?.let { com.kilon.agentvscreen.cmd.ScreenText.clean(it, maxLen = 64) },
            password = after?.isPassword == true,
            unreadable = unreadable,
            viaA11y = wrote,
            hint = hint,
        )
    }

    /**
     * For someone who watches the screen as it is (a realtime model): put [text] in at the cursor, over what is selected,
     * and return. Nothing is read back; they see by themselves what came of it.
     */
    @Throws(ActionError::class)
    fun typeNow(displayId: Int, text: String) {
        Control.admitInput()
        val svc = VScreenAccessibilityService.getInstance()
        var node: AccessibilityNodeInfo? = null
        if (svc != null && BackgroundOperation.nodeRoots(displayId).isNotEmpty()) {
            // The box just tapped gets its focus a moment later.
            val w = Clock.Wait(FOCUS_WAIT_MS)
            while (true) {
                node = focusedEditable(displayId)
                if (node != null) break
                val left = w.remainingMs(40)
                if (left == 0L) break
                Thread.sleep(left)
            }
        }
        Control.admitInput()
        if (node != null && !node.isPassword) {
            val had = fieldText(node)
            when (svc!!.setNodeText(node, spliced(had, text, node.textSelectionStart, node.textSelectionEnd))) {
                Delivery.SENT -> return
                Delivery.UNKNOWN -> throw notConfirmed(tr(S.vscreen_typing_accessibility_write)) // no Enter on what may be the old text
                Delivery.NOT_SENT -> {}
            }
        }
        if (text.all { it.code in 32..126 } && !InputReach.keysSlow(displayId)) {
            ensureInputFocus(displayId)
            val r = VScreenShell.typeKeys(displayId, text)
            if (!r.ok) throw ActionError(r.code, r.message)
        } else pasteText(displayId, text, node, agent = true).doubt?.let { throw it }
    }
    private const val FOCUS_WAIT_MS = 350L
    private fun notConfirmed(what: String) = ActionError("INPUT_UNKNOWN", tr(S.vscreen_shell_input_not_confirmed, what))

    /** [had] with [text] in place of what is selected ([from] to [to]), or at its end when the selection is not known. */
    internal fun spliced(had: String, text: String, from: Int, to: Int): String {
        val a = minOf(from, to); val b = maxOf(from, to)
        return if (a < 0 || b > had.length) had + text else had.replaceRange(a, b, text)
    }

    /** The focused box when it takes Enter as an action of its own (search, send, next line), without a key event. */
    fun enterNode(displayId: Int): AccessibilityNodeInfo? = if (Build.VERSION.SDK_INT < 30) null else runCatching {
        focusedEditable(displayId)?.takeIf { n -> n.actionList.any { it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id } }
    }.getOrNull()

    @androidx.annotation.RequiresApi(30)
    internal fun enter(node: AccessibilityNodeInfo): Delivery =
        A11yTree.perform(node, AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id, "ACTION_IME_ENTER")

    /** What a paste did: [sent] false = nothing could press paste (no key route and no field for its own paste); [doubt]: it may have. */
    class Paste(val sent: Boolean, val method: String, val doubt: ActionError? = null)

    /** Who wrote the clip: the screen service as the shell user (it can put the user's clip back), or this app. */
    private class Clip(val shell: Boolean, val prev: ClipData?, val cm: ClipboardManager?)

    private fun putClip(text: String): Clip {
        if (VScreenRemoteDisplay.isConnected()) {
            val r = VScreenRemoteDisplay.clipPut(text)
            if (r.isSuccess) return Clip(true, null, null)
            com.kilon.agentvscreen.host.AppLogger.warning("VScreenTyping", "shell clipboard: ${r.exceptionOrNull()?.message?.take(160)}")
            // Asked and not answered: it may hold the text by now, or in a moment. Only the service knows whose clip is there.
            if ((r.exceptionOrNull() as? ServiceFault)?.sent == true) {
                VScreenRemoteDisplay.clipRestore()
                throw ActionError("TYPE_FAILED", tr(S.vscreen_typing_cannot_write_the_clipboard))
            }
        }
        // This app's own clipboard: writing is allowed from the background on most systems; reading the user's clip
        // usually is not (Android 10+), so it can be put back only when it could be read.
        val cm = (BackgroundOperation.appContextOrNull() ?: error("not initialized")).getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val ours = onMain {
            val previous = runCatching { cm.primaryClip }.getOrNull()
            val clip = ClipData.newPlainText(CLIP_LABEL, text).apply {
                description.extras = android.os.PersistableBundle().apply {
                    putBoolean("android.content.extra.IS_SENSITIVE", true)
                }
            }
            if (runCatching { cm.setPrimaryClip(clip) }.isSuccess) Clip(false, previous, cm) else null
        }
        return ours ?: throw ActionError("TYPE_FAILED", tr(S.vscreen_typing_cannot_write_the_clipboard))
    }
    private const val CLIP_LABEL = "agent-vscreen"

    /** Run [block] on the main thread; null when it did not get its turn within 2 s, and then it never runs. */
    private fun <T : Any> onMain(block: () -> T?): T? {
        val begun = java.util.concurrent.atomic.AtomicBoolean(false)
        val task = java.util.concurrent.FutureTask { if (begun.getAndSet(true)) null else block() }
        Handler(Looper.getMainLooper()).post(task)
        return try { task.get(2, TimeUnit.SECONDS) } catch (_: java.util.concurrent.TimeoutException) {
            // Begun: it is about to end, and what it did has to be known.
            if (begun.getAndSet(true)) runCatching { task.get(5, TimeUnit.SECONDS) }.getOrNull() else null
        } catch (_: java.util.concurrent.ExecutionException) { null }
    }

    /** Put the user's clip back (or clear ours): "restored" | "cleared" | "kept" | "unchanged". */
    private fun restoreClip(c: Clip): String {
        if (c.shell) return VScreenRemoteDisplay.clipRestore().getOrDefault("unchanged")
        val cm = c.cm ?: return "unchanged"
        return onMain {
            runCatching {
                val now = cm.primaryClipDescription?.label
                when {
                    now != null && now != CLIP_LABEL -> "kept"
                    c.prev != null -> { cm.setPrimaryClip(c.prev); "restored" }
                    else -> { cm.clearPrimaryClip(); "cleared" }
                }
            }.getOrDefault("unchanged")
        } ?: "unchanged"
    }

    /**
     * Put [text] on the clipboard and paste it into [displayId]'s focused field, then put the user's clip back.
     * [keys]: key events reach the screen (ctrl+v, then the paste key); otherwise, and when no key went in, the field's
     * own paste ([node], accessibility). [agent]: the agent's typing, which may give the screen the input focus first
     * ([ensureInputFocus]); the user's typing on the full screen page never moves the focus.
     */
    @Throws(ActionError::class)
    fun pasteText(displayId: Int, text: String, node: AccessibilityNodeInfo? = null, keys: Boolean = true, agent: Boolean = false): Paste {
        Control.admitInput()
        val clip = putClip(text)
        // 1.4.2-beta6: the clipboard is put back whatever happens to the paste (it is refused once the user takes over).
        var put = true
        fun back(): String { put = false; return restoreClip(clip) }
        var doubt: ActionError? = null
        val how = try {
            if (agent) ensureInputFocus(displayId)
            // 1.4.0-beta14 (test K6: the paste key did nothing in a web page, while ctrl+v there worked): ctrl+v, the
            // shortcut every text box handles (native boxes too); the paste key only when that cannot be sent.
            // Another way only after a certain "not sent": twice pasted is twice in the box. Where every key event takes
            // seconds, the box's own paste comes first, and then the paste key, which is a single one.
            val slow = InputReach.keysSlow(displayId)
            fun byNode() = node?.let { VScreenAccessibilityService.getInstance()?.pasteIntoNode(it) } ?: Delivery.NOT_SENT
            var viaNode = if (slow || !keys) byNode() else Delivery.NOT_SENT
            var r: VScreenShell.Outcome? = null
            if (viaNode == Delivery.NOT_SENT && keys) {
                if (!slow) r = VScreenShell.key(displayId, "ctrl+v")
                if (r == null || r.delivery == Delivery.NOT_SENT) r = VScreenShell.key(displayId, "paste")
                if (r.delivery == Delivery.NOT_SENT && !slow) viaNode = byNode()
            }
            if (viaNode == Delivery.NOT_SENT) {
                if (r == null) { back(); return Paste(false, tr(S.vscreen_typing_clipboard_paste)) }
                if (r.delivery == Delivery.NOT_SENT) throw ActionError(r.code, r.message)
            }
            if (viaNode == Delivery.UNKNOWN) doubt = notConfirmed(tr(S.vscreen_typing_clipboard_paste))
            else if (r?.delivery == Delivery.UNKNOWN) doubt = ActionError(r.code, r.message)
            // Give the app a moment to read the clip, then do not leave our text on the clipboard.
            Thread.sleep(400)
            back()
        } finally { if (put) runCatching { restoreClip(clip) } }
        val state = when (how) {
            "restored" -> tr(S.vscreen_typing_clip_restored)
            "cleared" -> if (clip.shell) tr(S.vscreen_typing_clip_cleared_was_empty) else tr(S.vscreen_typing_clip_cleared_unreadable)
            "kept" -> tr(S.vscreen_typing_clip_kept)
            else -> tr(S.vscreen_typing_clip_not_cleaned)
        }
        return Paste(true, tr(S.vscreen_typing_clipboard_paste_clipboard, state), doubt)
    }
}

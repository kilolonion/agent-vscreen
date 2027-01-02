package com.kilon.agentvscreen.core

import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.tr

import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Binder
import android.os.Build
import android.os.Looper
import android.os.Parcel
import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface

/**
 * [vscreen] Shizuku UserService: runs as the Shizuku shell user (uid 2000),
 * started by `Shizuku.bindUserService` from [VScreenRemoteDisplay].
 *
 * Why: a virtual display created by the app itself is an untrusted display
 * owned by the app's uid. Android only lets the display owner (or system)
 * put activities on such a display, so `am start --display N` run as the
 * shell user is refused and the system quietly opens the app on the main
 * screen. A display created here is owned by the shell uid (the same uid
 * that runs `am start` / `input`) and, on Android 13+, can be TRUSTED,
 * which is what scrcpy's `--new-display` does.
 *
 * The app keeps its ImageReader: its Surface travels here through binder,
 * so the frames still land in the app for the preview and screenshots.
 *
 * Raw binder protocol (no AIDL), interface [DESCRIPTOR]:
 *   CREATE   in: name, width, height, dpi, flags, Surface  out: status, displayId | message
 *   RELEASE  in: displayId                                 out: status
 *   PING     out: status, uid
 *   INJECT_KEY   in: displayId, keyCode, longPress(0/1), epoch, until   out: status, report
 *                (protocol 35: every INJECT_* ends with its epoch and the elapsed realtime after which no
 *                new event goes down, and answers with an [InputReport]: delivery, sent, of, slowest event in ms, dropped(0/1))
 *   INJECT_DRAG  in: displayId, x1, y1, x2, y2, durationMs, holdMs  out: status, report
 *                (2.0.2-beta3: dropped = the system answered the final event with "not delivered")
 *                (x1,y1)==(x2,y2) is a tap / long press of holdMs)
 *   REMOVE_TASK  in: taskId, expectedDisplayId                    out: status, removed(0/1)
 *                (v27: refused unless the system says the task is on expectedDisplayId)
 *   LIST_TASKS   in: displayId                                    out: status, n, n × (taskId, component, visible, activityType, rootTop, windowingMode, userId)
 *   FOCUSED      in: -                                            out: status, displayId, taskId (-1 = unknown)
 *   FOCUS_TASK   in: taskId, [expected display]                                       out: status, ok(0/1)
 *   MOVE_TASK    in: taskId, displayId, [expected source display]                   out: status, moved(0/1), detail
 *   CREATE_PARKING in: activeDisplayId, width, height, dpi           out: status, displayId
 *   LIST         out: status, n, n x (displayId, w, h, dpi, flags)
 *   SET_SURFACE  in: displayId, Surface                            out: status
 *   PARK         in: displayId (surface -> null: display off, v21)  out: status
 *   TOUCH        in: displayId                                     out: status
 *   ROTATION     in: displayId                         out: status, rotation, logicalW, logicalH
 *   POINTER      in: displayId, op(0 down,1 move,2 up,3 cancel own side), pointerId, x, y, epoch
 *                out: status, injected(0/1), activePointers
 *                (fingers stay down between calls: joystick, hold-and-look, two-finger play)
 *   FENCE        in: displayId, epoch, agentAllowed                out: status, agent fingers cancelled, epoch in force
 *                (1.4.2-beta6: every INJECT_* / POINTER ends with its epoch; see InputFence)
 *   APS          in: op, pkg, ...   Honor/Huawei per-app resolution (aps_service, IHwApsManager)
 *                op 0 GET     out: status, available, [resolution, dynamicRatio, hasEntry, entryBytes] | reason
 *                op 1 SET     in: ratio                      out: status, returnCode, readBack
 *                op 2 RESTORE in: hadEntry, entryBytes, ratio out: status, readBack, hasEntryNow, detail
 *
 * The service runs as a Shizuku daemon: when the app process dies (killed
 * in the background, or restarted) its displays survive with the apps on
 * them, and the next app process adopts them (LIST + SET_SURFACE with a
 * fresh ImageReader). Displays nobody touched for [ORPHAN_MS] are released.
 * Input is injected with the target display id set on every event, from
 * the shell uid (INJECT_EVENTS), the way scrcpy does it.
 * status 0 = ok, 1 = error (followed by a message string).
 * Kept by proguard (class is instantiated by name in another process).
 */
class VScreenDisplayService : Binder {
    private val constructedAt = SystemClock.elapsedRealtime()
    private val base: Context?
    private val displays = HashMap<Int, VirtualDisplay>()
    private val meta = HashMap<Int, IntArray>()
    private val touched = HashMap<Int, Long>()
    // A parking display is never advertised for adoption. Its contents must finish on removal, never hop to the main screen.
    private var parking: Pair<Int, Int>? = null // active display -> hidden display; protected by displays

    private fun releaseLocked(id: Int) {
        parking?.let { (active, hidden) ->
            if (id == active || id == hidden) {
                parking = null
                if (id == active) releaseLocked(hidden)
            }
        }
        meta.remove(id)
        touched.remove(id)
        fence.forget(id)
        synchronized(injectable) { injectable.remove(id) }
        displays.remove(id)?.release()
    }
    @Volatile private var reaperHandle: LoopWatchdog.Handle? = null

    private fun startReaper() {
        if (reaperHandle?.alive == true) return
        reaperHandle = LoopWatchdog.process.startLoop("vscreen-reaper", critical = true) { ctx ->
            while (ctx.active) {
                Thread.sleep(60_000)
                ctx.beat()
                val now = SystemClock.elapsedRealtime()
                val stale = synchronized(displays) { touched.filter { now - it.value > ORPHAN_MS }.keys.toList() }
                for (id in stale) {
                    synchronized(displays) { if (now - (touched[id] ?: now) > ORPHAN_MS) runCatching { releaseLocked(id) } }
                }
                if (stale.isNotEmpty()) sound.check()
            }
        }
    }

    constructor() : super() { base = null; initialized() }
    constructor(context: Context) : super() { base = context; initialized() }

    private fun initialized() {
        guardThreads()
        System.err.println("vscreen-service: constructed in ${SystemClock.elapsedRealtime() - constructedAt}ms")
        gate.startCleanup()
    }

    /** Target Android user id this service belongs to (set by RootMain when started for a specific user). */
    @Volatile internal var targetUserId: Int = 0
    /** APK sourceDir hint (set by RootMain) used to verify app_process CLASSPATH in EXEC. */
    @Volatile internal var ownSourceDirHint: String? = null
    /** Test seams for caller UID and own app UID resolution. */
    @Volatile internal var callingUidFn: () -> Int = { Binder.getCallingUid() }
    @Volatile internal var ownAppUidFn: (() -> Int?)? = null
    @Volatile private var cachedAppUid: Int = -1
    @Volatile private var cachedSourceDir: String? = null

    /** 1.4.2: in the Shizuku process too, a helper thread's exception must not take the screens down with it. */
    private fun guardThreads() {
        ThreadGuard.install({ System.err.println("vscreen-service: $it") })
        LoopWatchdog.process.attachLogger { name, msg, err ->
            val tail = err?.let { " (${it.javaClass.simpleName}: ${it.message?.take(160)})" } ?: ""
            System.err.println("vscreen-watchdog[$name]: $msg$tail")
        }
    }

    private fun resolveOwnAppUid(): Int? {
        ownAppUidFn?.let { return it() }
        val pkg = com.kilon.agentvscreen.BuildConfig.APPLICATION_ID
        val user = targetUserId.coerceAtLeast(0)
        if (user == 0) {
            runCatching { base?.packageManager?.getPackageUid(pkg, 0) }.getOrNull()?.takeIf { it >= 0 }?.let { return it }
        }
        runCatching {
            val sm = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
                .invoke(null, "package") as? android.os.IBinder ?: return@runCatching null
            val ipm = Class.forName("android.content.pm.IPackageManager\$Stub")
                .getMethod("asInterface", android.os.IBinder::class.java).invoke(null, sm) ?: return@runCatching null
            val mLong = runCatching {
                ipm.javaClass.getMethod("getPackageUid", String::class.java, Long::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            }.getOrNull()
            val uid = if (mLong != null) {
                (mLong.invoke(ipm, pkg, 0L, user) as? Number)?.toInt()
            } else {
                val mInt = ipm.javaClass.getMethod("getPackageUid", String::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                (mInt.invoke(ipm, pkg, 0, user) as? Number)?.toInt()
            }
            uid?.takeIf { it >= 0 }
        }.getOrNull()?.let { return it }
        val cmdQueries = buildList {
            add(arrayOf("cmd", "package", "list", "packages", "--user", user.toString(), "-U", pkg))
            if (user == 0) add(arrayOf("cmd", "package", "list", "packages", "-U", pkg))
        }
        for (argv in cmdQueries) {
            val out = runCatching { runDirectProcess(argv, 3_000L) }.getOrNull() ?: continue
            val uid = PlayAudio.parsePackages(out).firstOrNull { it.first == pkg }?.second
            if (uid != null && uid >= 0) return uid
        }
        return null
    }

    private fun resolveOwnSourceDir(): String? {
        ownSourceDirHint?.takeIf { it.isNotBlank() }?.let { return it }
        cachedSourceDir?.let { return it }
        val pkg = com.kilon.agentvscreen.BuildConfig.APPLICATION_ID
        val fromPm = runCatching { base?.packageManager?.getApplicationInfo(pkg, 0)?.sourceDir }.getOrNull()?.takeIf { it.isNotBlank() }
        if (fromPm != null) { cachedSourceDir = fromPm; return fromPm }
        val fromCmd = runCatching {
            runDirectProcess(arrayOf("cmd", "package", "path", pkg), 3_000L).lineSequence()
                .map { it.trim() }.firstOrNull { it.startsWith("package:") }?.removePrefix("package:")?.trim()
        }.getOrNull()?.takeIf { it.isNotBlank() }
        if (fromCmd != null) cachedSourceDir = fromCmd
        return fromCmd
    }

    private fun checkOwnAppUid(caller: Int): Boolean {
        val cached = cachedAppUid
        if (cached >= 0 && caller == cached) return true
        val fresh = resolveOwnAppUid()
        if (fresh != null && fresh >= 0) cachedAppUid = fresh
        return fresh != null && fresh >= 0 && caller == fresh
    }

    private fun isDestroyAuthorized(caller: Int): Boolean {
        if (caller == android.os.Process.myUid() || caller == 2000 || caller == 0) return true
        return checkOwnAppUid(caller)
    }

    private fun runDirectProcess(cmd: Array<String>, timeoutMs: Long = 4_000L): String {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        val out = StringBuilder()
        val reader = Thread { runCatching { p.inputStream.bufferedReader().use { out.append(it.readText()) } } }.apply { isDaemon = true; start() }
        if (!p.waitFor(timeoutMs.coerceAtLeast(1L), java.util.concurrent.TimeUnit.MILLISECONDS)) {
            p.destroyForcibly()
            error("timeout: ${cmd.joinToString(" ")}")
        }
        reader.join(1_000)
        return synchronized(out) { out.toString() }
    }

    /**
     * 1.4.0-beta11: the sound of apps on the background screen is owned HERE, not by the app (rainbow 2026-11-17: after
     * an uninstall or an abnormal exit, apps used on the background screen stayed silent and needed a command).
     *
     * Muting is a system setting (PLAY_AUDIO app-op) that outlives whoever set it. When the app owned it, giving the
     * sound back needed the app to run again: an uninstall, a kill, or a reboot left apps silent for good. This service
     * runs as the shell beside the screens themselves, survives the app, and gives an app its sound back the moment it
     * is no longer on one of our screens or comes to the front of the main screen: screen released or reaped, the app
     * moved away, the app process gone, the app uninstalled ([DESTROY_CODE] from Shizuku, and a package check), and on
     * the next service start for anything a killed service left behind ([Sound.FILE]).
     */
    private val sound = Sound()
    /** What silences an app where the system keeps no PLAY_AUDIO app-op (#154). */
    private val silentRoute = SilentRoute { ShellContext(base ?: systemContext(), recorder = true) }
    private val playerSession = PlayerSession { ShellContext(base ?: systemContext()) }
    /** 2.0.0-beta2: byte-level TCP forwarder holding the public loopback port (survives app freeze/kill). */
    private val gate = Gate(this)
    private val egress = Egress()
    private val gateTunnels by lazy {
        GateTunnels(
            ownPkg = com.kilon.agentvscreen.BuildConfig.APPLICATION_ID,
            versionCode = com.kilon.agentvscreen.BuildConfig.VERSION_CODE,
        )
    }

    /** Apps go by [AppId] here: what is silenced for being on our screen is that copy, and the user's other one keeps its sound. */
    private inner class Sound {
        private val muted = LinkedHashMap<String, String>()
        /** Silenced before the app was opened ([ahead]): until when it may be missing from our screens. */
        private val expected = HashMap<String, Long>()
        /** This system took the app-op once and kept nothing: do not lose time asking again. */
        @Volatile private var dropsOps = false
        @Volatile private var watchHandle: LoopWatchdog.Handle? = null
        private var checks = 0

        init {
            // Whatever a killed service left silent: no screen exists in a fresh process, so all of it goes back.
            // Reject symlinks and filter keys strictly by AppId so /data/local/tmp cannot inject arguments.
            runCatching {
                val f = java.io.File(FILE)
                if (f.isFile && !isSymlink(f)) f.readText() else null
            }.getOrNull()?.let { t ->
                runCatching {
                    org.json.JSONObject(t).let { o ->
                        o.keys().forEach { k ->
                            if (AppId.isValid(k)) muted[k] = o.optString(k, "default")
                        }
                    }
                }
            }
            if (muted.isNotEmpty()) Thread { giveAll(); if (list().isNotEmpty()) watch() }.apply { isDaemon = true; name = "vscreen-sound-leftover" }.start()
        }

        private fun save() {
            runCatching {
                val f = java.io.File(FILE)
                if (muted.isEmpty()) f.delete()
                else ShellFile.write(f, org.json.JSONObject().apply { muted.forEach { (k, v) -> put(k, v) } }.toString())
            }
        }

        /**
         * 1 = silenced now, 2 = already ours, 3 = silenced but a player of it is still heard (the system re-checks only
         * when the app plays again), 0 = left alone (unreadable, refused, or silent by someone else's choice).
         *
         * 1.4.0-beta13 (rainbow: on vivo a package-level ignore did not silence): where an app has a UID record the
         * system checks THAT one and the package's ignore does nothing. So both records are set to ignore (the UID's
         * only when the uid is the app's alone, never a shared one), read back, and given back together as allow.
         */
        fun mute(pkg: String): Int = synchronized(muted) {
            if (!AppId.isValid(pkg)) return 0
            val done = if (pkg !in muted) take(pkg) else {
                // Asked for ahead and there now: whether it can be heard is still to be seen.
                expected.remove(pkg) ?: return 2
                muted[pkg].orEmpty().split(',').mapNotNull { it.toIntOrNull() }
            }
            if (done.isEmpty()) return 0
            runCatching {
                Thread.sleep(300)
                val dump = sh("dumpsys", "audio")
                val routed = silentRoute.state()
                if (done.mapNotNull { uidOf(AppId.pkg(pkg), it) }.any { routed[it] ?: (PlayAudio.audible(dump, it) == true) }) return 3
            }
            1
        }

        /**
         * [pkg] is about to be opened on one of our screens. Silencing it when it is there lets its first sound out, so it
         * is done while the app starts. True when it is silent because of this call.
         */
        fun ahead(pkg: String): Boolean = synchronized(muted) {
            if (!AppId.isValid(pkg) || pkg in muted) return false
            expected[pkg] = android.os.SystemClock.elapsedRealtime() + EXPECTED_MS
            take(pkg).isNotEmpty().also { if (!it) expected.remove(pkg) }
        }

        /** The user whose copy [id] is, when it is silenced now. #154: a cloned app is the same package under another user, with records and players of its own. */
        private fun take(id: String): List<Int> = listOf(AppId.user(id) ?: AppId.ownUser).filter { u -> uidOf(AppId.pkg(id), u)?.let { silence(u, AppId.pkg(id), it) } == true }
            .also { if (it.isNotEmpty()) { muted[id] = it.joinToString(","); save(); watch() } }

        /** Silenced for good by the user's hand, where the app-op does not hold: [on] false gives it back. True when it is as asked. */
        fun hand(uid: Int, on: Boolean): Boolean {
            if (!on) { silentRoute.give(uid, SilentRoute.Why.HAND); return true }
            return alone(uid / 100_000, uid) && silentRoute.take(uid, SilentRoute.Why.HAND)
        }

        /** [uid] is an app's, and no other package shares it. */
        private fun alone(user: Int, uid: Int): Boolean = uid % 100_000 >= 10_000 &&
            runCatching { sh("cmd", "package", "list", "packages", "--user", "$user", "--uid", "$uid").lines().count { l -> l.startsWith("package:") } == 1 }.getOrDefault(false)

        /** Silence one user's copy; false when it was silent already, or the system refused (then nothing of ours stays). */
        private fun silence(user: Int, pkg: String, uid: Int): Boolean {
            fun read() = runCatching { PlayAudio.parse(sh(*PlayAudio.readArgv(user, pkg).toTypedArray())) }.getOrNull()
            if (PlayAudio.silent(read() ?: return false)) return false
            val own = uid.takeIf { alone(user, it) }
            if (dropsOps && own != null && silentRoute.take(own, SilentRoute.Why.SCREEN)) return true
            runCatching { PlayAudio.silenceArgvs(user, pkg, own).forEach { argv -> sh(*argv.toTypedArray()) } }
            if (read()?.let(PlayAudio::took) == true) return true
            runCatching { PlayAudio.giveBackArgvs(user, pkg, own).forEach { argv -> sh(*argv.toTypedArray()) } }
            return own != null && silentRoute.take(own, SilentRoute.Why.SCREEN).also { if (it) dropsOps = true }
        }

        /** The uid of [user]'s copy; null when that user has none. */
        private fun uidOf(pkg: String, user: Int): Int? = runCatching {
            if (!PackageNames.isValid(pkg)) return null
            sh("cmd", "package", "list", "packages", "--user", "$user", "-U", pkg).lines().firstOrNull { it.trim().startsWith("package:$pkg ") || it.trim() == "package:$pkg" }
                ?.let { Regex("uid:(\\d+)").find(it)?.groupValues?.get(1)?.toIntOrNull() }
        }.getOrNull()

        /**
         * 1.4.0-beta13 (rainbow: the sound did not come back): back to `allow` on BOTH records, then read both. Some ROMs
         * treat an explicit `default` as muted, so `default` is never written; nothing but an app that played before
         * is muted, so `allow` is what it had in effect.
         */
        fun give(id: String): Unit = synchronized(muted) {
            if (!AppId.isValid(id) || id !in muted) return
            val pkg = AppId.pkg(id)
            // The users whose copy we silenced (an older service: every copy's); one older still wrote a mode, and knew only the first user.
            val users = muted[id].orEmpty().split(',').mapNotNull { it.toIntOrNull() }.ifEmpty { listOf(0) }
            val ok = users.map { u ->
                runCatching {
                    val uid = uidOf(pkg, u)
                    uid?.let { silentRoute.give(it, SilentRoute.Why.SCREEN) }
                    PlayAudio.giveBackArgvs(u, pkg, uid).forEach { argv -> sh(*argv.toTypedArray()) }
                    !PlayAudio.silent(PlayAudio.parse(sh(*PlayAudio.readArgv(u, pkg).toTypedArray())))
                }.getOrDefault(false)
            }.all { it }
            if (ok || !installed(pkg)) { muted.remove(id); expected.remove(id) }
            save()
        }

        fun giveAll() = synchronized(muted) { muted.keys.toList().forEach { give(it) } }

        fun list(): List<String> = synchronized(muted) { muted.keys.toList() }

        /**
         * Shell-free full PLAY_AUDIO scan across all visible users/packages, outputting [PlayAudio.parseScan] format.
         * 2.0.1-beta1 (test: `sound list` and `fix` took about 55 s and clients timed out): one `cmd appops get` per
         * package, a few hundred processes, ran one after another. They are independent reads, so they run
         * [SCAN_WORKERS] at a time, in the same order in the output.
         */
        fun scanAll(): String {
            val users = PlayAudio.parseUsers(runCatching { sh("pm", "list", "users") }.getOrDefault(""))
            val jobs = ArrayList<Triple<Int, String, Int?>>()
            for (u in users) {
                val uStr = u.toString()
                val rawPkgs = runCatching { sh("pm", "list", "packages", "-U", "--user", uStr) }
                    .getOrNull()?.takeIf { it.contains("package:") }
                    ?: runCatching { sh("pm", "list", "packages", "--user", uStr) }.getOrDefault("")
                for ((pkg, uid) in PlayAudio.parsePackages(rawPkgs)) jobs += Triple(u, pkg, uid)
            }
            val pool = java.util.concurrent.Executors.newFixedThreadPool(SCAN_WORKERS)
            val outs = try {
                jobs.map { (u, pkg, _) -> pool.submit<String> { runCatching { sh(*PlayAudio.readArgv(u, pkg).toTypedArray()) }.getOrDefault("") } }
                    .map { f -> runCatching { f.get(10, java.util.concurrent.TimeUnit.SECONDS) }.getOrDefault("") }
            } finally { pool.shutdownNow() }
            val sb = StringBuilder()
            jobs.forEachIndexed { i, (u, pkg, uid) ->
                sb.append("@@ ").append(u).append(' ').append(pkg)
                if (uid != null) sb.append(' ').append(uid)
                sb.append('\n').append(outs[i]).append('\n')
            }
            return sb.toString()
        }

        /** Give back every app that is no longer on one of our screens, or is in front on the main screen. */
        fun check(): Unit = synchronized(muted) {
            if (muted.isEmpty()) return
            if (++checks % 4 == 0 && !installed(com.kilon.agentvscreen.BuildConfig.APPLICATION_ID)) { giveAll(); return }
            val ours = synchronized(displays) { displays.keys.toSet() }
            val roots = runCatching { rootTasks() }.getOrNull() ?: return
            fun pkgs(r: Root) = r.children.mapNotNull { (t, c) -> AppId.mark(c, r.users[t] ?: 0) } + listOfNotNull(r.topApp())
            val here = roots.filter { it.displayId in ours }.flatMap { pkgs(it) }.toSet()
            val front = roots.firstOrNull { it.displayId == 0 && it.visible && it.type == 1 }?.topApp()
            val now = android.os.SystemClock.elapsedRealtime()
            muted.keys.filter { (it !in here && (expected[it] ?: 0L) < now) || it == front }.forEach { give(it) }
        }

        private fun watch() {
            if (watchHandle?.alive == true) return
            watchHandle = LoopWatchdog.process.startLoop("vscreen-sound", critical = true) { ctx ->
                while (ctx.active) {
                    Thread.sleep(3_000)
                    ctx.beat()
                    check()
                }
            }
        }

        fun stopWatch() {
            watchHandle?.stop()
            watchHandle = null
        }

        private fun installed(pkg: String): Boolean =
            PackageNames.isValid(pkg) && runCatching { sh("cmd", "package", "path", pkg).contains("package:") }.getOrDefault(true)

        private fun sh(vararg cmd: String): String = runDirectProcess(arrayOf(*cmd), 4_000L)
    }

    /** End this helper process: screens released, every app's sound and every held app given back. */
    private fun endService(): Nothing {
        ownerHandle?.stop(); ownerHandle = null
        reaperHandle?.stop(); reaperHandle = null
        fingerHandle?.stop(); fingerHandle = null
        sound.stopWatch()
        runCatching { gateTunnels.stopAll() }
        runCatching { gate.stop() }
        egress.closeAll()
        synchronized(displays) { displays.values.forEach { runCatching { it.release() } }; displays.clear() }
        sound.giveAll() // no app is left silent
        ownedUser.takeIf { it >= 0 }?.let { u -> runCatching { owner.drop(u) } }
        System.exit(0)
        throw IllegalStateException("exit returned")
    }

    /**
     * 2.0.4 (rainbow: on demand, keep the helper guarding the port): the app's on-demand service went to sleep. Before,
     * this process ended too ([endService]) and its Gate with it, so while the app slept only the CLI's wake broadcast
     * could bring it back; any other local client met a refused connection. Now only what costs something goes: the
     * screens (parking included), apps held frozen, muted sound. The Gate keeps the port and wakes the app on the next
     * request. Off, uninstall, update and a newer helper still end the process.
     */
    private fun sleepKeepingGate(): Int {
        val n = synchronized(displays) { displays.keys.toList().also { ids -> ids.forEach { runCatching { releaseLocked(it) } } }.size }
        runCatching { gate.unhold() }
        egress.closeAll()
        sound.giveAll()
        return n
    }

    // 2.0.4 (issue #124): one helper per Android user, see [HelperOwner].
    private val owner by lazy { HelperOwner() }
    @Volatile private var ownedUser = -1
    @Volatile private var ownerHandle: LoopWatchdog.Handle? = null
    /** False in unit tests and anything else that is not a real helper process: no record, no watch, no exit. */
    private val isHelperProcess: Boolean by lazy { HelperOwner.isHelper(HelperOwner.cmdline(android.os.Process.myPid())) }

    /**
     * Before the Gate binds [port] for [user]: claim the user, and if an older helper of this app still listens on the
     * port, let it go first (a replaced one ends itself; one left by a build without the record is ended), waiting at
     * most [HANDOVER_MS]. A helper of another user keeps its port; the Gate then moves on as before.
     */
    private fun takeOverPort(user: Int, port: Int) {
        if (!isHelperProcess) return
        // Who holds the port is judged before claiming: the claim overwrites the replaced helper's record.
        val holder = if (gate.boundPort == port) null else HelperOwner.helperOnPort(port)
        val verdict = holder?.let { owner.verdict(it, user) }
        if (owner.claim(user)) ownedUser = user
        startOwnerWatch()
        if (holder == null) return
        when (verdict) {
            null, HelperOwner.Verdict.MINE, HelperOwner.Verdict.OTHER_USER -> return
            HelperOwner.Verdict.WAIT_REPLACED -> System.err.println("vscreen-service: port $port held by replaced helper $holder, waiting")
            HelperOwner.Verdict.END_LEFTOVER -> {
                System.err.println("vscreen-service: port $port held by leftover helper $holder, ending it")
                runCatching { android.os.Process.killProcess(holder) }
            }
        }
        val until = SystemClock.elapsedRealtime() + HANDOVER_MS
        while (SystemClock.elapsedRealtime() < until && HelperOwner.helperOnPort(port) == holder) Thread.sleep(200)
    }

    private fun startOwnerWatch() {
        if (ownerHandle?.alive == true) return
        ownerHandle = LoopWatchdog.process.startLoop("vscreen-owner", critical = false) { ctx ->
            while (ctx.active) {
                Thread.sleep(OWNER_CHECK_MS)
                ctx.beat()
                val u = ownedUser
                val replaced = try { u >= 0 && owner.replaced(u) } catch (t: Throwable) { false }
                if (replaced) {
                    System.err.println("vscreen-service: a newer helper took over user $u, ending")
                    endService()
                }
            }
        }
    }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code == DESTROY_CODE) {
            val caller = callingUidFn()
            if (!isDestroyAuthorized(caller)) {
                System.err.println("vscreen-service: DESTROY refused for unauthorized uid=$caller")
                throw SecurityException("unauthorized uid=$caller")
            }
            endService() // uninstall, update, Shizuku stopping the service
            return true
        }
        // Every call code up to LAST_CALL: a range that stopped short of a newer code made the service refuse it (FENCE did).
        if (code !in CREATE..LAST_CALL) return super.onTransact(code, data, reply, flags)
        data.enforceInterface(DESCRIPTOR)
        val caller = callingUidFn()
        if (!checkOwnAppUid(caller)) {
            System.err.println("vscreen-service: tx=$code refused for unauthorized uid=$caller")
            throw SecurityException("unauthorized uid=$caller")
        }
        val out = reply ?: return true
        try {
            when (code) {
                CREATE -> {
                    val name = data.readString() ?: "agent-vscreen"
                    val w = data.readInt(); val h = data.readInt(); val dpi = data.readInt()
                    val requested = data.readInt()
                    val surface = Surface.CREATOR.createFromParcel(data)
                    val vd = create(name, w, h, dpi, requested, surface)
                    val id = vd.display.displayId
                    // From the later releases of Android 16 the system may put every virtual display into the phone's own
                    // power group, whatever was asked for: it sleeps with the phone, and who asks has to know that (#161).
                    val given = grantedFlags(lastFlags, powerGroupOf(vd.display))
                    if (given != lastFlags) lastRejected = (listOf(lastRejected).filter { it.isNotEmpty() } + "OWN_DISPLAY_GROUP -> put into the phone's power group").joinToString("\n")
                    lastFlags = given
                    synchronized(displays) {
                        displays[id] = vd
                        meta[id] = intArrayOf(w, h, dpi, lastFlags)
                        touched[id] = SystemClock.elapsedRealtime()
                    }
                    startReaper()
                    out.writeInt(0); out.writeInt(id); out.writeInt(lastFlags); out.writeString(lastRejected)
                }
                CREATE_PARKING -> {
                    val active = data.readInt()
                    val w = data.readInt(); val h = data.readInt(); val dpi = data.readInt()
                    val id = synchronized(displays) {
                        check(active in meta) { "active display $active not found" }
                        check(parking == null) { "previous parking display is still being cleaned up" }
                        // Private, own content only, display OFF (no Surface). Don't fall back to flags that
                        // might transfer its tasks to display 0 when torn down.
                        val vd = create("agent-vscreen-parking", w, h, dpi,
                            OWN_CONTENT_ONLY or DESTROY_CONTENT_ON_REMOVAL or TRUSTED, null)
                        vd.display.displayId.also {
                            displays[it] = vd
                            touched[it] = SystemClock.elapsedRealtime()
                            parking = active to it
                        }
                    }
                    out.writeInt(0); out.writeInt(id)
                }
                RELEASE -> {
                    val id = data.readInt()
                    synchronized(displays) { releaseLocked(id) }
                    sound.check()
                    out.writeInt(0)
                }
                SOUND -> {
                    when (data.readInt()) {
                        0 -> { val p = data.readString().orEmpty(); val rc = sound.mute(p); out.writeInt(0); out.writeInt(rc) }
                        1 -> { sound.give(data.readString().orEmpty()); out.writeInt(0) }
                        3 -> { sound.giveAll(); out.writeInt(0) }
                        4 -> { val scan = sound.scanAll(); out.writeInt(0); out.writeString(scan) }
                        5 -> { val uid = data.readInt(); val on = data.readInt() == 1; val ok = sound.hand(uid, on); out.writeInt(0); out.writeInt(if (ok) 1 else 0) }
                        7 -> { val ok = sound.ahead(data.readString().orEmpty()); out.writeInt(0); out.writeInt(if (ok) 1 else 0) }
                        6 -> { val s = silentRoute.state(); out.writeInt(0); out.writeInt(s.size); s.forEach { (uid, heard) -> out.writeInt(uid); out.writeInt(if (heard) 1 else 0) } }
                        else -> { val l = sound.list(); out.writeInt(0); out.writeInt(l.size); l.forEach { out.writeString(it) } }
                    }
                }
                PLAYER -> {
                    val what = data.readInt(); val pkg = PackageNames.requireValid(data.readString().orEmpty()); val user = data.readInt()
                    if (what == 0) { val p = playerSession.read(pkg, user); out.writeInt(0); out.writeInt(if (p == null) 0 else 1); p?.write(out) }
                    else { val ok = playerSession.tell(pkg, user, what, data.readLong()); out.writeInt(0); out.writeInt(if (ok) 1 else 0) }
                }
                // 1.4.2-beta3: the protocol follows the uid, so a launcher that adopts a running service (root) can tell
                // whether it is this build's. Older readers read the uid only.
                PING -> { out.writeInt(0); out.writeInt(android.os.Process.myUid()); out.writeInt(PROTOCOL) }
                EXEC -> {
                    val argv = data.createStringArray() ?: error("missing argv")
                    val env = data.createStringArray()
                    val cwd = data.readString()
                    val timeoutMs = data.readLong()
                    val o = android.os.ParcelFileDescriptor.CREATOR.createFromParcel(data)
                    val e = android.os.ParcelFileDescriptor.CREATOR.createFromParcel(data)
                    val rc = exec(argv, env, cwd, timeoutMs, o, e)
                    out.writeInt(0); out.writeInt(rc)
                }
                INJECT_KEY -> {
                    val id = data.readInt(); val key = data.readInt(); val longPress = data.readInt() != 0
                    val epoch = epochOf(data); val until = data.readLong()
                    val r = injectKey(id, key, longPress, epoch, until)
                    out.writeInt(0); r.write(out)
                }
                INJECT_COMBO -> {
                    val id = data.readInt(); val key = data.readInt(); val n = data.readInt()
                    val mods = IntArray(n) { data.readInt() }
                    val epoch = epochOf(data); val until = data.readLong()
                    val r = injectCombo(id, key, mods, epoch, until)
                    out.writeInt(0); r.write(out)
                }
                INJECT_TEXT -> {
                    val id = data.readInt(); val text = data.readString().orEmpty()
                    val epoch = epochOf(data); val until = data.readLong()
                    val r = injectText(id, text, epoch, until)
                    out.writeInt(0); r.write(out)
                }
                INJECT_DRAG -> {
                    val id = data.readInt()
                    val x1 = data.readInt(); val y1 = data.readInt(); val x2 = data.readInt(); val y2 = data.readInt()
                    val dur = data.readInt(); val hold = data.readInt()
                    val epoch = epochOf(data); val until = data.readLong()
                    val r = injectDrag(id, x1, y1, x2, y2, dur, hold, epoch, until)
                    out.writeInt(0); r.write(out)
                }
                FENCE -> {
                    // 1.4.2-beta6 (protocol 15): a change of control. Returns once the agent's input in flight has ended.
                    val id = data.readInt(); val epoch = data.readLong(); val allowed = data.readInt() != 0
                    val inForce = fence.set(id, epoch, allowed)
                    val cancelled = synchronized(fence.lock(id)) { synchronized(fingers) { cancelFingers(id, epoch.coerceAtLeast(0L)) } }
                    out.writeInt(0); out.writeInt(cancelled); out.writeLong(inForce)
                }
                LIST -> {
                    val snap = synchronized(displays) {
                        // Host restart: keep the active screen, but never adopt an old session's parked apps.
                        parking?.second?.let { releaseLocked(it) }
                        meta.map { it.key to it.value.copyOf() }
                    }
                    out.writeInt(0); out.writeInt(snap.size)
                    for ((id, m) in snap) { out.writeInt(id); m.forEach { out.writeInt(it) } }
                }
                SET_SURFACE -> {
                    val id = data.readInt()
                    val surface = Surface.CREATOR.createFromParcel(data)
                    val vd = synchronized(displays) { touched[id] = SystemClock.elapsedRealtime(); displays[id] }
                        ?: throw IllegalStateException("display $id not found")
                    vd.surface = surface
                    out.writeInt(0)
                }
                TOUCH -> {
                    val id = data.readInt()
                    synchronized(displays) {
                        val now = SystemClock.elapsedRealtime()
                        if (displays.containsKey(id)) touched[id] = now
                        parking?.takeIf { it.first == id }?.let { touched[it.second] = now }
                    }
                    out.writeInt(0)
                }
                PARK -> {
                    // v21 idle power saving: no surface = display off, the apps on it stop (pages kept).
                    val id = data.readInt()
                    val vd = synchronized(displays) { touched[id] = SystemClock.elapsedRealtime(); displays[id] }
                        ?: throw IllegalStateException("display $id not found")
                    vd.surface = null
                    out.writeInt(0)
                }
                ROTATION -> {
                    val id = data.readInt()
                    val disp = displayManager().getDisplay(id) ?: throw IllegalStateException("display $id not found")
                    val pt = android.graphics.Point()
                    @Suppress("DEPRECATION") disp.getRealSize(pt)
                    out.writeInt(0); out.writeInt(disp.rotation); out.writeInt(pt.x); out.writeInt(pt.y)
                }
                POINTER -> {
                    val id = data.readInt(); val op = data.readInt(); val pid = data.readInt()
                    val x = data.readFloat(); val y = data.readFloat()
                    val epoch = epochOf(data)
                    synchronized(displays) { if (displays.containsKey(id)) touched[id] = SystemClock.elapsedRealtime() }
                    val okp = pointer(id, op, pid, x, y, epoch)
                    out.writeInt(0); out.writeInt(if (okp) 1 else 0); out.writeInt(synchronized(fingers) { fingers[id]?.list?.size ?: 0 })
                }
                REMOVE_TASK -> {
                    val taskId = data.readInt(); val expected = data.readInt()
                    // 2.0.0-beta6 (6.10 #3): never remove a task on the user's main screen (display 0).
                    val on = runCatching { rootTasks().firstOrNull { taskId in it.children.map { c -> c.first } }?.displayId }.getOrNull()
                    val okRemove = expected > android.view.Display.DEFAULT_DISPLAY &&
                        on != null && on > android.view.Display.DEFAULT_DISPLAY &&
                        on == expected && removeTask(taskId)
                    if (!okRemove && expected <= android.view.Display.DEFAULT_DISPLAY) {
                        System.err.println("vscreen-service: REMOVE_TASK refused for display $expected (task=$taskId)")
                    }
                    out.writeInt(0); out.writeInt(if (okRemove) 1 else 0)
                }
                LIST_TASKS -> {
                    val id = data.readInt()
                    val all = rootTasks()
                    if (all.isNotEmpty() && all.all { it.displayId < 0 }) error(tr(S.vscreen_display_service_the_system_task_list_has))
                    val roots = all.filter { it.displayId == id }
                    val rows = roots.flatMap { r ->
                        // AOSP reports leaf IDs bottom first within each root. Report only the top leaf visible.
                        r.children.asReversed().mapIndexed { i, c -> listOf(c.first, c.second, if (i == 0 && r.visible) 1 else 0, r.type, if (i == 0) r.top else null, r.mode, r.users[c.first] ?: -1) }
                    }
                    out.writeInt(0); out.writeInt(rows.size)
                    rows.forEach { row ->
                        out.writeInt(row[0] as Int); out.writeString(row[1] as String?); out.writeInt(row[2] as Int)
                        out.writeInt(row[3] as Int); out.writeString(row[4] as String?)
                        out.writeInt(row[5] as Int) // protocol 20: the root's window mode
                        out.writeInt(row[6] as Int) // protocol 35: the user it runs as, -1 when the system does not say
                    }
                }
                FOCUSED -> {
                    val f = runCatching { focusedRoot() }.getOrNull()
                    out.writeInt(0); out.writeInt(f?.first ?: -1); out.writeInt(f?.second ?: -1)
                }
                FOCUS_TASK -> {
                    val taskId = data.readInt()
                    val expected = if (data.dataAvail() >= 4) data.readInt() else null
                    // 2.0.0-beta6 (6.10 #3): refuse display 0 and refuse when expected display is omitted.
                    val r = if (expected == null || expected <= android.view.Display.DEFAULT_DISPLAY) {
                        System.err.println("vscreen-service: FOCUS_TASK refused for display $expected (task=$taskId)")
                        false
                    } else runCatching {
                        check(rootTasks().any { rt -> rt.displayId == expected && rt.children.any { it.first == taskId } })
                        val a = atmService()
                        a.javaClass.getMethod("setFocusedTask", Int::class.javaPrimitiveType).invoke(a, taskId); true
                    }.getOrDefault(false)
                    out.writeInt(0); out.writeInt(if (r) 1 else 0)
                }
                MOVE_TASK -> {
                    val taskId = data.readInt(); val target = data.readInt()
                    val source = if (data.dataAvail() >= 4) data.readInt() else null
                    val r = runCatching {
                        // 2.0.0-beta6 (6.1 L3 / 6.10 #3): regardless of whether source is specified, refuse moving
                        // our own package's task onto any non-default display.
                        val allRoots = rootTasks()
                        val matching = allRoots.filter { rt -> rt.children.any { it.first == taskId } }
                        val pkgs = buildList {
                            matching.forEach { rt ->
                                rt.top?.substringBefore('/')?.let { add(it) }
                                rt.children.forEach { c -> c.second?.substringBefore('/')?.let { add(it) } }
                            }
                        }
                        if (shouldRefuseMoveTask(target, pkgs, com.kilon.agentvscreen.BuildConfig.APPLICATION_ID)) {
                            System.err.println("vscreen-service: MOVE_TASK refused protected own package (task=$taskId -> display $target)")
                            throw SecurityException("PROTECTED_APP: own package cannot move to display $target")
                        }
                        if (source == null) moveTask(taskId, target)
                        else synchronized(displays) {
                            check(parking == (source to target) || parking == (target to source)) { "parking display pair no longer exists" }
                            val root = matching.firstOrNull { rt -> rt.displayId == source }
                            check(root != null && root.children.size == 1) { "task moved away or shares a root with other tasks" }
                            moveTask(taskId, target)
                        }
                    }
                    val e = r.exceptionOrNull()?.let { (it as? java.lang.reflect.InvocationTargetException)?.targetException ?: it }
                    out.writeInt(0); out.writeInt(if (r.isSuccess) 1 else 0)
                    out.writeString(e?.let { "${it.javaClass.simpleName}: ${it.message}" } ?: "")
                }
                APS -> {
                    val op = data.readInt()
                    val pkg = data.readString() ?: throw IllegalArgumentException(tr(S.vscreen_display_service_missing_package_name))
                    when (op) {
                        0 -> {
                            val s = runCatching { aps() }
                            if (s.isFailure) { out.writeInt(0); out.writeInt(0); out.writeString(s.exceptionOrNull()?.message ?: "no aps_service") }
                            else {
                                val res = apsResolution(pkg)
                                val dyn = runCatching { (apsCall("getDynamicResolutionRatio", pkg) as Number).toFloat() }.getOrDefault(1f)
                                val info = runCatching { apsCall("getPackageApsInfo", pkg) }.getOrNull()
                                out.writeInt(0); out.writeInt(1); out.writeFloat(res); out.writeFloat(dyn)
                                out.writeInt(if (info != null) 1 else 0)
                                out.writeByteArray((info as? android.os.Parcelable)?.let { marshal(it) })
                            }
                        }
                        1 -> {
                            val ratio = data.readFloat()
                            val rc = apsCall("setResolution", pkg, ratio, false)
                            val code = if (rc is Number) rc.toInt() else if (rc == true) 0 else -1
                            out.writeInt(0); out.writeInt(code)
                            out.writeFloat(apsResolution(pkg))
                        }
                        2 -> {
                            val had = data.readInt() != 0
                            val blob = data.createByteArray()
                            val orig = data.readFloat()
                            val entry = if (had && blob != null) runCatching { unmarshal(blob) }.getOrNull() else null
                            val steps = ArrayList<String>()
                            fun hasNow() = runCatching { apsCall("getPackageApsInfo", pkg) != null }.getOrDefault(false)
                            when {
                                entry != null -> steps += "setPackageApsInfo=" + runCatching { apsCall("setPackageApsInfo", pkg, entry) }.fold({ "$it" }, { it.javaClass.simpleName })
                                had -> steps += tr(S.vscreen_display_service_the_original_cannot_be_restored)
                                hasNow() -> steps += "deletePackageApsInfo=" + runCatching { apsCall("deletePackageApsInfo", pkg) }.fold({ "$it" }, { it.javaClass.simpleName })
                                else -> steps += tr(S.vscreen_display_service_no_separate_setting_nothing_to)
                            }
                            var rb = apsResolution(pkg)
                            // Last resort only when it cannot create an entry that was not there before.
                            if (kotlin.math.abs(rb - orig) > 0.002f && (had || hasNow())) {
                                steps += "setResolution=" + runCatching { apsCall("setResolution", pkg, orig, true) }.fold({ "$it" }, { it.javaClass.simpleName })
                                rb = apsResolution(pkg)
                            }
                            out.writeInt(0); out.writeFloat(rb); out.writeInt(if (hasNow()) 1 else 0); out.writeString(steps.joinToString("，"))
                        }
                        else -> throw IllegalArgumentException("unknown aps op $op")
                    }
                }
                GATE -> {
                    when (val op = data.readInt()) {
                        0 -> {
                            val wantPort = data.readInt()
                            val internalPort = data.readInt()
                            val pkg = data.readString().orEmpty()
                            val processName = data.readString().orEmpty()
                            val sdk = data.readInt()
                            val seal = data.createByteArray() ?: ByteArray(0)
                            val ownPkg = com.kilon.agentvscreen.BuildConfig.APPLICATION_ID
                            if (pkg != ownPkg || processName != ownPkg) {
                                System.err.println("vscreen-service: GATE start refused for pkg=$pkg proc=$processName")
                                throw SecurityException("GATE start restricted to own package")
                            }
                            runCatching { takeOverPort(caller / 100_000, wantPort) }
                                .onFailure { System.err.println("vscreen-service: port takeover: ${it.javaClass.simpleName}: ${it.message}") }
                            val bound = gate.start(wantPort, internalPort, pkg, processName, sdk, seal)
                            out.writeInt(0)
                            out.writeInt(bound)
                        }
                        1 -> {
                            gate.beat()
                            out.writeInt(0); out.writeInt(gate.boundPort); out.writeInt(gate.internalPort)
                        }
                        2 -> {
                            runCatching { gateTunnels.stopAll() }
                            gate.stop()
                            out.writeInt(0)
                        }
                        3 -> {
                            val json = gate.statusJson().put("tunnels", gateTunnels.summaryJson()).toString()
                            out.writeInt(0)
                            out.writeString(json)
                        }
                        4 -> {
                            val n = data.readInt().coerceIn(0, Gate.HOLD_MAX_PROCS)
                            val procs = List(n) { data.readString().orEmpty() }
                            val maxMs = data.readLong()
                            val frozen = gate.hold(procs, maxMs)
                            out.writeInt(0)
                            out.writeInt(frozen)
                        }
                        5 -> {
                            val thawed = gate.unhold()
                            out.writeInt(0)
                            out.writeInt(thawed)
                        }
                        6 -> {
                            val enabled = data.readInt() != 0
                            val secret = data.readString().orEmpty()
                            val addr = gate.setTailnet(enabled, secret)
                            out.writeInt(0)
                            out.writeString(addr.orEmpty())
                        }
                        7 -> {
                            val wantPort = data.readInt()
                            val internalPort = data.readInt()
                            val pkg = data.readString().orEmpty()
                            val processName = data.readString().orEmpty()
                            val sdk = data.readInt()
                            val tailEnabled = data.readInt() != 0
                            val tailSecret = data.readString().orEmpty()
                            val seal = data.createByteArray() ?: ByteArray(0)
                            val ownPkg = com.kilon.agentvscreen.BuildConfig.APPLICATION_ID
                            if (pkg != ownPkg || processName != ownPkg) {
                                System.err.println("vscreen-service: GATE configure refused for pkg=$pkg proc=$processName")
                                throw SecurityException("GATE start restricted to own package")
                            }
                            runCatching { takeOverPort(caller / 100_000, wantPort) }
                                .onFailure { System.err.println("vscreen-service: port takeover: ${it.javaClass.simpleName}: ${it.message}") }
                            val (bound, tailAddr) = gate.configure(wantPort, internalPort, pkg, processName, sdk, tailEnabled, tailSecret, seal)
                            out.writeInt(0)
                            out.writeInt(bound)
                            out.writeString(tailAddr.orEmpty())
                        }
                        8 -> {
                            val listenPort = data.readInt()
                            val internalPort = data.readInt()
                            val bound = gate.configurePublic(listenPort, internalPort, data.createByteArray() ?: ByteArray(0))
                            out.writeInt(0)
                            out.writeInt(bound)
                        }
                        9 -> {
                            gate.stopPublic()
                            out.writeInt(0)
                        }
                        10 -> {
                            val slot = data.readString().orEmpty()
                            val binPath = data.readString().orEmpty()
                            val appFilesDir = data.readString().orEmpty()
                            val stateKey = data.readString().orEmpty()
                            val argsJson = data.readString().orEmpty()
                            val envJson = data.readString().orEmpty()
                            val metricsPort = data.readInt()
                            val (ok, err) = gateTunnels.start(slot, binPath, appFilesDir, stateKey, argsJson, envJson, metricsPort, caller / 100_000)
                            out.writeInt(0)
                            out.writeInt(if (ok) 1 else 0)
                            out.writeString(err.orEmpty())
                        }
                        11 -> {
                            val slot = data.readString().orEmpty()
                            val cmd = data.readString().orEmpty()
                            val ok = gateTunnels.command(slot, cmd)
                            out.writeInt(0)
                            out.writeInt(if (ok) 1 else 0)
                        }
                        12 -> {
                            val slot = data.readString().orEmpty()
                            out.writeInt(0)
                            out.writeString(gateTunnels.statusJson(slot).toString())
                        }
                        13 -> {
                            val action = data.readInt()
                            val appFilesDir = data.readString().orEmpty()
                            val stateKey = data.readString().orEmpty()
                            val payload = data.readString().orEmpty()
                            val uid = caller / 100_000
                            when (action) {
                                0 -> {
                                    val ok = gateTunnels.pushState(appFilesDir, stateKey, payload, uid)
                                    out.writeInt(0); out.writeInt(if (ok) 1 else 0)
                                }
                                1 -> {
                                    val pulled = gateTunnels.pullState(appFilesDir, stateKey, uid)
                                    out.writeInt(0); out.writeString(pulled)
                                }
                                2 -> {
                                    val ok = gateTunnels.wipeState(appFilesDir, stateKey, uid)
                                    out.writeInt(0); out.writeInt(if (ok) 1 else 0)
                                }
                                else -> throw IllegalArgumentException("unknown tunnel state action $action")
                            }
                        }
                        else -> throw IllegalArgumentException("unknown gate op $op")
                    }
                }
                HIDE_IME -> {
                    val id = data.readInt()
                    val ok = if (mayInject(id)) hideIme(id) else false
                    out.writeInt(0); out.writeInt(if (ok) 1 else 0)
                }
                RESTORE_MAIN_FOCUS -> {
                    val fromDisplay = data.readInt()
                    val mainTaskId = data.readInt()
                    val ok = restoreMainFocus(fromDisplay, mainTaskId)
                    out.writeInt(0); out.writeInt(if (ok) 1 else 0)
                }
                IS_DISPLAY_INTERACTIVE -> {
                    val id = data.readInt()
                    val res = isDisplayInteractive(id)
                    out.writeInt(0); out.writeInt(res)
                }
                WAKE_DISPLAY -> {
                    val why = wakeDisplay(data.readInt())
                    out.writeInt(0); out.writeString(why)
                }
                EGRESS -> when (val op = data.readInt()) {
                    0 -> { val p = egress.proxy(data.createStringArray().orEmpty().toSet()); out.writeInt(0); out.writeInt(p) }
                    1 -> { val p = egress.forward(data.readInt() != 0, data.readString().orEmpty(), data.readInt()); out.writeInt(0); out.writeInt(p) }
                    2 -> { egress.closeAll(); out.writeInt(0) }
                    else -> throw IllegalArgumentException("unknown egress op $op")
                }
                SLEEP -> { val n = sleepKeepingGate(); out.writeInt(0); out.writeInt(n) }
                KEEP_DISPLAY_AWAKE -> {
                    val why = keepDisplayAwake(data.readInt())
                    out.writeInt(0); out.writeString(why)
                }
                NORMALIZE_WINDOWS -> {
                    val id = data.readInt()
                    val (done, failed) = normalizeWindows(id)
                    out.writeInt(0); out.writeInt(done.size); done.forEach(out::writeString)
                    out.writeInt(failed.size); failed.forEach { (t, c, why) -> out.writeInt(t); out.writeString(c); out.writeString(why) }
                }
                CLIP -> when (data.readInt()) {
                    0 -> { val text = data.readString().orEmpty(); val label = data.readString() ?: "agent-vscreen"
                        val prev = shellClip.put(text, label); out.writeInt(0); out.writeInt(if (prev) 1 else 0) }
                    else -> { val how = shellClip.restore(); out.writeInt(0); out.writeString(how) }
                }
            }
        } catch (t: Throwable) {
            val cause = (t as? java.lang.reflect.InvocationTargetException)?.targetException ?: t
            out.writeInt(1); out.writeString("${cause.javaClass.simpleName}: ${cause.message}")
        }
        return true
    }

    @Volatile private var lastFlags = 0
    /** 2.0.0: the flag sets [create] tried before [lastFlags] and why each was refused (one per line). */
    @Volatile private var lastRejected = ""

    private val shellClip = ShellClip { targetUserId.coerceAtLeast(0) }

    /**
     * 2.0.2-beta2: IClipboard as the shell user. The hidden interface changed its arguments over the versions
     * (callingPackage, [attributionTag], userId, [deviceId]), so every argument is filled by its type, the way the
     * shell's own tools do. Only one paste is in flight at a time (the screen queue), so one saved clip is enough.
     */
    internal class ShellClip(private val userId: () -> Int) {
        private var saved: android.content.ClipData? = null
        private var savedRead = false
        private var ours: String? = null

        private fun service(): Any {
            val b = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
                .invoke(null, "clipboard") as? android.os.IBinder ?: throw IllegalStateException("clipboard service not found")
            return Class.forName("android.content.IClipboard\$Stub").getMethod("asInterface", android.os.IBinder::class.java)
                .invoke(null, b) ?: throw IllegalStateException("clipboard interface unavailable")
        }

        /** Call [name] on IClipboard with [clip] where a ClipData goes, the calling package, the user and device 0. */
        private fun call(name: String, clip: android.content.ClipData? = null): Any? {
            val svc = service()
            val methods = svc.javaClass.methods.filter { it.name == name }.sortedByDescending { it.parameterTypes.size }
            if (methods.isEmpty()) throw IllegalStateException("IClipboard.$name not found")
            var last: Throwable? = null
            // The shell's package for the shell user; root's own name when this service runs as root.
            for (pkg in listOf(SHELL_PKG, "root")) for (m in methods) {
                var strings = 0; var ints = 0
                val args = m.parameterTypes.map { t ->
                    when (t) {
                        android.content.ClipData::class.java -> clip
                        String::class.java -> if (strings++ == 0) pkg else null
                        Int::class.javaPrimitiveType -> if (ints++ == 0) userId() else 0
                        Boolean::class.javaPrimitiveType -> false
                        else -> null
                    }
                }.toTypedArray()
                try { return m.invoke(svc, *args) } catch (t: Throwable) {
                    last = (t as? java.lang.reflect.InvocationTargetException)?.targetException ?: t
                }
            }
            throw last ?: IllegalStateException("IClipboard.$name failed")
        }

        private fun text(c: android.content.ClipData?): String? =
            c?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()

        /** Save the user's clip (when it can be read), then put [text]. True when the user's clip could be read. */
        @Synchronized fun put(text: String, label: String): Boolean {
            val prev = runCatching { call("getPrimaryClip") as android.content.ClipData? }
            // Our own text left by an earlier paste is not the user's clip.
            if (ours == null || text(prev.getOrNull()) != ours) { saved = prev.getOrNull(); savedRead = prev.isSuccess }
            val clip = android.content.ClipData.newPlainText(label, text).apply {
                description.extras = android.os.PersistableBundle().apply {
                    putBoolean("android.content.extra.IS_SENSITIVE", true)
                    // SystemUI hides its clipboard preview for a clip the shell marks so (ClipboardListener).
                    putBoolean("com.android.systemui.SUPPRESS_CLIPBOARD_OVERLAY", true)
                }
            }
            call("setPrimaryClip", clip)
            ours = text
            return savedRead
        }

        /** Put the user's clip back, or clear ours; leave it when the clip is no longer ours (the user copied since). */
        @Synchronized fun restore(): String {
            val mine = ours ?: return "kept"
            val now = runCatching { text(call("getPrimaryClip") as android.content.ClipData?) }
            if (now.isSuccess && now.getOrNull() != mine) { ours = null; saved = null; return "kept" }
            val prev = saved
            val how = if (savedRead && prev != null) { call("setPrimaryClip", prev); "restored" }
                else { runCatching { call("clearPrimaryClip") }.getOrElse { call("setPrimaryClip", android.content.ClipData.newPlainText("", "")) }; "cleared" }
            ours = null; saved = null; savedRead = false
            return how
        }
    }

    private fun hideIme(displayId: Int): Boolean {
        if (Build.VERSION.SDK_INT < 31) throw IllegalStateException("needs Android 12+")
        val sm = Class.forName("android.os.ServiceManager")
        val binder = sm.getMethod("getService", String::class.java).invoke(null, "window")
            ?: throw IllegalStateException("window service not found")
        val wm = Class.forName("android.view.IWindowManager\$Stub")
            .getMethod("asInterface", android.os.IBinder::class.java).invoke(null, binder)
            ?: throw IllegalStateException("window interface unavailable")
        wm.javaClass.getMethod("setDisplayImePolicy", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            .invoke(wm, displayId, DISPLAY_IME_POLICY_HIDE)
        return true
    }

    /**
     * Probe per-display interactive state in the privileged process via hidden PowerManager / IPowerManager APIs.
     * Returns 1 (interactive), 0 (non-interactive), or -1 when unavailable on this Android build. Never throws.
     */
    private fun isDisplayInteractive(displayId: Int): Int {
        if (displayId <= android.view.Display.DEFAULT_DISPLAY) return -1
        runCatching {
            val pm = (base ?: systemContext()).getSystemService(Context.POWER_SERVICE)
            if (pm != null) {
                val m = pm.javaClass.getMethod("isInteractive", Int::class.javaPrimitiveType)
                val v = m.invoke(pm, displayId) as? Boolean
                if (v != null) return if (v) 1 else 0
            }
        }
        runCatching {
            val sm = Class.forName("android.os.ServiceManager")
            val binder = sm.getMethod("getService", String::class.java).invoke(null, "power") ?: return@runCatching
            val ipm = Class.forName("android.os.IPowerManager\$Stub")
                .getMethod("asInterface", android.os.IBinder::class.java).invoke(null, binder) ?: return@runCatching
            for (name in listOf("isDisplayInteractive", "isInteractiveForDisplay")) {
                val m = runCatching { ipm.javaClass.getMethod(name, Int::class.javaPrimitiveType) }.getOrNull() ?: continue
                val v = m.invoke(ipm, displayId) as? Boolean
                if (v != null) return if (v) 1 else 0
            }
        }
        return -1
    }

    /** The power group the system put [display] in (0 = the phone's own); null when it cannot be read. */
    private fun powerGroupOf(display: android.view.Display): Int? = runCatching {
        val type = Class.forName("android.view.DisplayInfo")
        val info = type.getDeclaredConstructor().newInstance()
        if (android.view.Display::class.java.getMethod("getDisplayInfo", type).invoke(display, info) != true) null
        else type.getField("displayGroupId").getInt(info)
    }.getOrNull()

    /** What went wrong, in one line, for the log on the other side. */
    private fun reason(t: Throwable): String = (if (t is java.lang.reflect.InvocationTargetException) t.cause ?: t else t)
        .let { "${it.javaClass.simpleName}: ${it.message.orEmpty()}".take(400) }

    /** Run [block] under cleared calling identity only for a live display we own in a separate group. Null when done, else why not. */
    private fun withOwnedGroupDisplay(displayId: Int, block: () -> Unit): String? = synchronized(displays) {
        if (displayId <= android.view.Display.DEFAULT_DISPLAY || parking?.second == displayId) return@synchronized "not a screen of ours in use"
        val display = displays[displayId]?.display?.takeIf { it.isValid } ?: return@synchronized "no such live screen"
        val identity = Binder.clearCallingIdentity()
        try {
            runCatching {
                val ownGroupFlag = android.view.Display::class.java.getField("FLAG_OWN_DISPLAY_GROUP").getInt(null)
                val group = powerGroupOf(display)
                if (display.flags and ownGroupFlag == 0 || group == null || group <= 0) "no power group of its own (flags=${display.flags}, group=$group)"
                else { block(); null }
            }.getOrElse(::reason)
        } finally {
            Binder.restoreCallingIdentity(identity)
        }
    }

    /** Only wake a live display we own in a separate group. Hold the registry lock through the power call. */
    private fun wakeDisplay(displayId: Int): String? = withOwnedGroupDisplay(displayId) { wakePowerGroup(displayId) }

    /** Reset the inactivity timeout of a live display we own in a separate group without touching display 0. */
    private fun keepDisplayAwake(displayId: Int): String? = withOwnedGroupDisplay(displayId) { pokePowerGroup(displayId) }

    private fun powerService(): Any = Class.forName("android.os.IPowerManager\$Stub").getMethod("asInterface", android.os.IBinder::class.java)
        .invoke(null, Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, Context.POWER_SERVICE))
        ?: error("no power service")

    private fun pokePowerGroup(displayId: Int) {
        val intType = Int::class.javaPrimitiveType!!
        val longType = Long::class.javaPrimitiveType!!
        // Four-arg IPowerManager.userActivity always targets displayId; never invoke global 3-arg userActivity.
        Class.forName("android.os.IPowerManager").getMethod("userActivity", intType, longType, intType, intType)
            .invoke(powerService(), displayId, SystemClock.uptimeMillis(), USER_ACTIVITY_EVENT_OTHER, 0)
    }

    private fun wakePowerGroup(displayId: Int) {
        val time = SystemClock.uptimeMillis()
        val longType = Long::class.javaPrimitiveType!!
        val intType = Int::class.javaPrimitiveType!!
        val stringType = String::class.java
        val details = "agentvscreen:wake-display"
        val first = runCatching {
            val power = powerService()
            Class.forName("android.os.IPowerManager").getMethod("wakeUpWithDisplayId", longType, intType, stringType, stringType, intType)
                .invoke(power, time, WAKE_REASON_APPLICATION, details, attributionPackageForUid(android.os.Process.myUid()), displayId)
        }.exceptionOrNull() ?: return
        // Only later releases of Android 15 have a wake call that takes a display. A screen wake lock does since 13; letting go of it at once is fine:
        // [pokePowerGroup] keeps the group awake from here on.
        try {
            val pm = ShellContext(base ?: systemContext()).getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
            displayWakeLock(pm, displayId, details).run { acquire(); release() }
        } catch (t: Throwable) { error("${reason(first)}; ${reason(t)}") }
    }

    /**
     * Restore focus back to [mainTaskId] on display 0 ONLY when one of OUR virtual displays ([fromDisplay]) currently
     * holds focus AND [mainTaskId] is already the visible top app root task on display 0.
     */
    private fun restoreMainFocus(fromDisplay: Int, mainTaskId: Int): Boolean {
        if (fromDisplay <= android.view.Display.DEFAULT_DISPLAY || mainTaskId < 0) return false
        val ours = synchronized(displays) { displays.containsKey(fromDisplay) }
        if (!ours) return false
        return runCatching {
            val cur = focusedRoot() ?: return@runCatching false
            if (cur.first != fromDisplay) return@runCatching false
            val topMain = rootTasks().firstOrNull { it.displayId == android.view.Display.DEFAULT_DISPLAY && it.visible && it.type == 1 }
                ?: return@runCatching false
            if (topMain.children.none { it.first == mainTaskId }) return@runCatching false
            val a = atmService()
            a.javaClass.getMethod("setFocusedTask", Int::class.javaPrimitiveType).invoke(a, mainTaskId)
            true
        }.getOrDefault(false)
    }

    // ── Honor/Huawei APS (per-app render resolution) ─────────────────────

    private var apsSvc: Any? = null

    /** android.aps.IHwApsManager proxy for the "aps_service" binder (not "aps"). */
    private fun aps(): Any = synchronized(this) {
        apsSvc?.let { return it }
        val b = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
            .invoke(null, "aps_service") as? android.os.IBinder ?: throw IllegalStateException(tr(S.vscreen_display_service_this_phone_has_no_aps))
        val s = Class.forName("android.aps.IHwApsManager\$Stub").getMethod("asInterface", android.os.IBinder::class.java).invoke(null, b)
            ?: throw IllegalStateException(tr(S.vscreen_display_service_aps_service_interface_unavailable))
        apsSvc = s
        s
    }

    private fun apsCall(name: String, vararg a: Any?): Any? {
        val s = aps()
        val m = s.javaClass.methods.firstOrNull { it.name == name && it.parameterTypes.size == a.size }
            ?: throw NoSuchMethodException("IHwApsManager.$name/${a.size}")
        return m.invoke(s, *a)
    }

    private fun apsResolution(pkg: String): Float = (apsCall("getResolution", pkg) as Number).toFloat()

    private fun marshal(p: android.os.Parcelable): ByteArray? = runCatching {
        val pc = Parcel.obtain()
        try { pc.writeParcelable(p, 0); pc.marshall() } finally { pc.recycle() }
    }.getOrNull()

    private fun unmarshal(b: ByteArray): Any? {
        val pc = Parcel.obtain()
        try {
            pc.unmarshall(b, 0, b.size); pc.setDataPosition(0)
            @Suppress("DEPRECATION")
            return pc.readParcelable<android.os.Parcelable>(Class.forName("android.aps.IHwApsManager").classLoader)
        } finally { pc.recycle() }
    }

    // ── commands (root way in) ────────────────────────────────────────────

    internal fun exec(
        argv: Array<String>, env: Array<String>?, cwd: String?, timeoutMs: Long,
        stdout: android.os.ParcelFileDescriptor, stderr: android.os.ParcelFileDescriptor,
    ): Int {
        val denied = ExecAllowlist.check(
            argv = argv,
            env = env,
            cwd = cwd,
            ownPkg = com.kilon.agentvscreen.BuildConfig.APPLICATION_ID,
            ownSourceDir = resolveOwnSourceDir(),
        )
        if (denied != null) {
            System.err.println("vscreen-service: EXEC denied (${argv.firstOrNull()}): $denied")
            runCatching {
                android.os.ParcelFileDescriptor.AutoCloseOutputStream(stderr).use {
                    it.write("EXEC_DENIED: $denied\n".toByteArray())
                }
            }
            runCatching { stdout.close() }
            runCatching { stderr.close() }
            return 126
        }
        val o = android.os.ParcelFileDescriptor.AutoCloseOutputStream(stdout)
        val e = android.os.ParcelFileDescriptor.AutoCloseOutputStream(stderr)
        val p = try {
            val pb = ProcessBuilder(*argv)
            if (cwd != null) pb.directory(java.io.File(cwd))
            if (env != null) pb.environment().apply { clear(); env.forEach { kv -> val i = kv.indexOf('='); if (i > 0) put(kv.substring(0, i), kv.substring(i + 1)) } }
            pb.start()
        } catch (t: Throwable) {
            runCatching { e.write("${t.javaClass.simpleName}: ${t.message}\n".toByteArray()) }
            runCatching { o.close() }; runCatching { e.close() }
            return 127
        }
        fun pump(from: java.io.InputStream, to: java.io.OutputStream, name: String) = Thread {
            runCatching { from.use { i -> to.use { i.copyTo(it) } } }
        }.apply { isDaemon = true; this.name = name; start() }
        val t1 = pump(p.inputStream, o, "vscreen-exec-out")
        val t2 = pump(p.errorStream, e, "vscreen-exec-err")
        runCatching { p.outputStream.close() }
        val done = runCatching { p.waitFor(timeoutMs.coerceAtLeast(1L), java.util.concurrent.TimeUnit.MILLISECONDS) }.getOrDefault(false)
        if (!done) runCatching { p.destroyForcibly() }
        t1.join(2_000); t2.join(2_000)
        runCatching { o.close() }; runCatching { e.close() }
        return if (done) p.exitValue() else 124
    }

    // ── input injection ───────────────────────────────────────────────────

    /** (InputManager[Global] instance, injectInputEvent(InputEvent, int)). */
    private val injector: Pair<Any, java.lang.reflect.Method> by lazy {
        val im = runCatching {
            Class.forName("android.hardware.input.InputManagerGlobal").getMethod("getInstance").invoke(null)
        }.getOrNull() ?: android.hardware.input.InputManager::class.java.getMethod("getInstance").invoke(null)
        val m = im!!.javaClass.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
        im to m
    }
    private val setDisplayId: java.lang.reflect.Method by lazy {
        InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
    }

    /** 1.4.2-beta6: who may put input on each display (see [InputFence]). */
    private val fence = InputFence()

    /** The control epoch an injection call carries (protocol 15); a caller without one is from before the fence. */
    private fun epochOf(data: Parcel): Long = if (data.dataAvail() >= 8) data.readLong() else InputFence.UNSET

    /**
     * The one way keys go out ([KeyRun]). [until] (elapsed realtime): no new key goes down after it. The last event waits
     * until it is queued, so the caller's read-back sees all of it.
     */
    private fun sendKeys(displayId: Int, epoch: Long, until: Long, confirmLast: Boolean, keys: List<KeyRun.Key<KeyEvent>>): InputReport = synchronized(fence.lock(displayId)) {
        KeyRun<KeyEvent>(SystemClock::elapsedRealtime, until, { fence.admits(displayId, epoch) },
            send = { e, confirm -> inject(e, displayId, if (confirm) 1 else 0) },
            // The app drops a key that comes up cancelled instead of acting on it.
            cancel = { d -> runCatching {
                inject(KeyEvent(d.downTime, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, d.keyCode, 0, d.metaState,
                    KeyCharacterMap.VIRTUAL_KEYBOARD, d.scanCode, d.flags or KeyEvent.FLAG_CANCELED, InputDevice.SOURCE_KEYBOARD), displayId)
            } },
        ).run(keys, confirmLast)
    }

    /** Displays input may go to, decided once per display (ids are not reused while the service lives). */
    private val injectable = HashMap<Int, Boolean>()

    /**
     * 1.4.2-beta6: input goes only to a screen of ours: one this service created, or a virtual display the app owns
     * (its own fallback screen). Never the main screen or another app's display, whatever display id a caller sends.
     */
    private fun mayInject(displayId: Int): Boolean {
        synchronized(injectable) { injectable[displayId]?.let { return it } }
        val created = synchronized(displays) { displays.containsKey(displayId) }
        val owner = if (created || displayId == android.view.Display.DEFAULT_DISPLAY) null else runCatching {
            displayManager().getDisplay(displayId)?.let { d -> android.view.Display::class.java.getMethod("getOwnerPackageName").invoke(d) as String? }
        }.getOrNull()
        val ok = injectableDisplay(displayId, created, owner, com.kilon.agentvscreen.BuildConfig.APPLICATION_ID)
        if (!ok) System.err.println("vscreen-service: input to display $displayId refused: not a screen of ours (owner=$owner)")
        if (ok || owner != null || displayId == android.view.Display.DEFAULT_DISPLAY) synchronized(injectable) { injectable[displayId] = ok }
        return ok
    }

    private fun inject(event: InputEvent, displayId: Int, mode: Int = 0): Boolean {
        if (!mayInject(displayId)) return false
        setDisplayId.invoke(event, displayId)
        // 0 = INJECT_INPUT_EVENT_MODE_ASYNC: never block on a busy app.
        // 1 = WAIT_FOR_RESULT: used for the final UP so it is known to be queued.
        return injector.second.invoke(injector.first, event, mode) as Boolean
    }

    private fun injectKey(displayId: Int, code: Int, longPress: Boolean, epoch: Long, until: Long): InputReport {
        val flags = keyFlags(code)
        val downAt = SystemClock.uptimeMillis()
        fun key(action: Int, repeat: Int = 0, more: Int = 0, waitMs: Long = 0L) = KeyRun.Key(code, action == KeyEvent.ACTION_DOWN, {
            KeyEvent(downAt, SystemClock.uptimeMillis(), action, code, repeat, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, flags or more, InputDevice.SOURCE_KEYBOARD)
        }, waitMs)
        return sendKeys(displayId, epoch, until, confirmLast = false, listOfNotNull(
            key(KeyEvent.ACTION_DOWN),
            if (longPress) key(KeyEvent.ACTION_DOWN, repeat = 1, more = KeyEvent.FLAG_LONG_PRESS, waitMs = 600L) else null,
            key(KeyEvent.ACTION_UP)))
    }

    /**
     * 1.4.0-beta13 (rainbow: agents use keyboard shortcuts): a key with modifiers, the way a hardware keyboard sends it:
     * each modifier goes down (the meta state growing with it), the key goes down and up with the full meta state,
     * then the modifiers come up in reverse. Apps that read the meta state of the key and apps that track the
     * modifier keys themselves both see Ctrl+A.
     */
    private fun injectCombo(displayId: Int, code: Int, mods: IntArray, epoch: Long, until: Long): InputReport {
        fun metaOf(m: Int) = when (m) {
            KeyEvent.KEYCODE_CTRL_LEFT -> KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
            KeyEvent.KEYCODE_SHIFT_LEFT -> KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
            KeyEvent.KEYCODE_ALT_LEFT -> KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON
            else -> 0
        }
        val downAt = SystemClock.uptimeMillis()
        fun key(action: Int, k: Int, meta: Int) = KeyRun.Key(k, action == KeyEvent.ACTION_DOWN, {
            KeyEvent(downAt, SystemClock.uptimeMillis(), action, k, 0, meta, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD)
        })
        var meta = 0
        return sendKeys(displayId, epoch, until, confirmLast = true, buildList {
            for (m in mods) { meta = meta or metaOf(m); add(key(KeyEvent.ACTION_DOWN, m, meta)) }
            add(key(KeyEvent.ACTION_DOWN, code, meta)); add(key(KeyEvent.ACTION_UP, code, meta))
            for (m in mods.reversed()) { meta = meta and metaOf(m).inv(); add(key(KeyEvent.ACTION_UP, m, meta)) }
        })
    }

    /**
     * 1.2: characters as key events on [displayId], the way the system's own `input text` makes them (the virtual
     * keyboard's character map), but sent from here with the display id set. False when a character has no key.
     */
    private fun injectText(displayId: Int, text: String, epoch: Long, until: Long): InputReport {
        if (text.isEmpty()) return InputReport(Delivery.SENT)
        val events = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(text.toCharArray()) ?: return InputReport(Delivery.NOT_SENT)
        return sendKeys(displayId, epoch, until, confirmLast = true, events.map { e ->
            KeyRun.Key(e.keyCode, e.action == KeyEvent.ACTION_DOWN, {
                KeyEvent(e.downTime, SystemClock.uptimeMillis(), e.action, e.keyCode, e.repeatCount, e.metaState,
                    KeyCharacterMap.VIRTUAL_KEYBOARD, e.scanCode, e.flags, InputDevice.SOURCE_KEYBOARD)
            })
        })
    }

    private fun motion(downTime: Long, action: Int, x: Float, y: Float, flags: Int = 0): MotionEvent {
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 1f; size = 1f })
        return MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, 1, props, coords, 0, 0, 1f, 1f,
            0, 0, InputDevice.SOURCE_TOUCHSCREEN, flags)
    }

    /**
     * A finger drag from (x1,y1) to (x2,y2) over [durationMs], then held
     * still for [holdMs] before lifting. The hold brings the velocity to
     * zero, so lists move by exactly the dragged distance instead of
     * flinging on. Same start and end = tap (or long press with a long hold).
     * 1.2: [holdMs] < 0 = a swipe: even speed, no hold, the finger lifts while moving (lists fling).
     */
    private fun injectDrag(displayId: Int, x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int, holdMs: Int, epoch: Long, until: Long): InputReport = synchronized(fence.lock(displayId)) {
        if (!fence.admits(displayId, epoch) || !mayInject(displayId) || SystemClock.elapsedRealtime() >= until) return@synchronized InputReport(Delivery.NOT_SENT)
        var dropped = false
        val downTime = SystemClock.uptimeMillis()
        var sent = 0; var of = 0; var slow = 0L
        fun counted(send: () -> Boolean): Boolean {
            val t0 = SystemClock.elapsedRealtime()
            of++
            return send().also { if (it) sent++; slow = maxOf(slow, SystemClock.elapsedRealtime() - t0) }
        }
        // 1.4.2-beta6: fenced out mid-gesture (takeover, Stop): no more events, and the finger is cancelled, not lifted.
        var fenced = false
        fun live(): Boolean { if (!fenced && !fence.admits(displayId, epoch)) fenced = true; return !fenced }
        fun send(action: Int, x: Float, y: Float): Boolean {
            val e = motion(downTime, action, x, y)
            return try { counted { inject(e, displayId) } } finally { e.recycle() }
        }
        // Refused at once: nothing is down, and nothing is there to be ended.
        if (!send(MotionEvent.ACTION_DOWN, x1.toFloat(), y1.toFloat())) return@synchronized InputReport(Delivery.NOT_SENT)
        var lastX = x1.toFloat(); var lastY = y1.toFloat()
        try {
        if (x1 != x2 || y1 != y2) {
            val steps = (durationMs / 12).coerceIn(4, 400)
            for (i in 1..steps) {
                Thread.sleep((durationMs / steps).toLong().coerceAtLeast(1))
                if (!live()) break
                // Ease in-out so the start does not look like a flick.
                val t = i.toFloat() / steps
                val e = if (holdMs < 0) t else if (t < 0.5f) 2 * t * t else 1 - (-2 * t + 2) * (-2 * t + 2) / 2
                lastX = x1 + (x2 - x1) * e; lastY = y1 + (y2 - y1) * e
                send(MotionEvent.ACTION_MOVE, lastX, lastY)
            }
        }
        var held = 0
        while (held < holdMs && live()) {
            val step = minOf(16, holdMs - held)
            Thread.sleep(step.toLong()); held += step
            if (!live()) break
            if (x1 != x2 || y1 != y2) send(MotionEvent.ACTION_MOVE, x2.toFloat(), y2.toFloat())
        }
        if (!fenced) { lastX = x2.toFloat(); lastY = y2.toFloat() }
        } catch (t: Throwable) {
            fenced = true
            throw t
        } finally {
            // The finger must ALWAYS end: a lost end leaves the app mid-gesture (a half-pulled drawer, a list stuck in
            // overscroll) until the next touch. A gesture that did not finish ends with CANCEL: an UP would be a tap
            // (or a long press, a drop) the agent is no longer allowed to make.
            if (!fenced) live()
            val end = motion(downTime, if (fenced) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, lastX, lastY,
                if (fenced) MOTION_FLAG_CANCELED else 0)
            // WAIT_FOR_RESULT answers false when InputDispatcher dropped the event (2.0.2-beta3, #48: on some ROMs the
            // screen-off policy drops every injected touch on every display), or could not say in time: it may have got there,
            // and an UP sent twice may be two taps. A CANCEL then ends the finger where the UP did not.
            val ended = runCatching { inject(end, displayId, if (fenced) 0 else 1) }.getOrDefault(false)
            counted { ended }
            if (!ended && !fenced) {
                dropped = true
                val cancel = motion(downTime, MotionEvent.ACTION_CANCEL, lastX, lastY, MOTION_FLAG_CANCELED)
                runCatching { inject(cancel, displayId, 0) }
                cancel.recycle()
            }
            end.recycle()
        }
        // Cut short by the user: part of it reached the app, however many events that were.
        if (fenced) InputReport(Delivery.UNKNOWN, sent, of, slow) else InputReport.counted(sent, of, slow, dropped)
    }

    // ── held fingers (multi-touch across calls) ──────────────────────────────

    private class Finger(val id: Int, var x: Float, var y: Float)
    private class Gesture(val downTime: Long) { val list = ArrayList<Finger>(); var lastMs = SystemClock.uptimeMillis() }
    /** displayId -> fingers currently down, in down order. */
    private val fingers = HashMap<Int, Gesture>()
    @Volatile private var fingerHandle: LoopWatchdog.Handle? = null

    private fun multi(g: Gesture, action: Int, flags: Int = 0): MotionEvent {
        val n = g.list.size
        val props = Array(n) { i -> MotionEvent.PointerProperties().apply { id = g.list[i].id; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val coords = Array(n) { i -> MotionEvent.PointerCoords().apply { x = g.list[i].x; y = g.list[i].y; pressure = 1f; size = 1f } }
        return MotionEvent.obtain(g.downTime, SystemClock.uptimeMillis(), action, n, props, coords, 0, 0, 1f, 1f,
            0, 0, InputDevice.SOURCE_TOUCHSCREEN, flags)
    }

    /**
     * One finger change on [displayId]; every event carries all fingers that are down. 1.4.2-beta6: down / move / up
     * need [epoch] to be admitted by the fence; op 3 cancels the caller's own side ([InputFence.cancels]).
     */
    private fun pointer(displayId: Int, op: Int, pid: Int, x: Float, y: Float, epoch: Long): Boolean = synchronized(fence.lock(displayId)) {
        if (op in 0..2 && !fence.admits(displayId, epoch)) return@synchronized false
        synchronized(fingers) {
            fun send(g: Gesture, action: Int, mode: Int = 0): Boolean {
                val e = multi(g, action); g.lastMs = SystemClock.uptimeMillis()
                return try { inject(e, displayId, mode) } finally { e.recycle() }
            }
            when (op) {
                0 -> {
                    val g = fingers[displayId]
                    if (g == null) {
                        val ng = Gesture(SystemClock.uptimeMillis()).also { it.list += Finger(pid, x, y) }
                        fingers[displayId] = ng
                        startFingerWatch()
                        send(ng, MotionEvent.ACTION_DOWN)
                    } else {
                        g.list.firstOrNull { it.id == pid }?.let { it.x = x; it.y = y; return@synchronized send(g, MotionEvent.ACTION_MOVE) }
                        g.list += Finger(pid, x, y)
                        val idx = g.list.size - 1
                        send(g, MotionEvent.ACTION_POINTER_DOWN or (idx shl MotionEvent.ACTION_POINTER_INDEX_SHIFT))
                    }
                }
                1 -> {
                    val g = fingers[displayId] ?: return@synchronized false
                    val f = g.list.firstOrNull { it.id == pid } ?: return@synchronized false
                    f.x = x; f.y = y
                    send(g, MotionEvent.ACTION_MOVE)
                }
                2 -> {
                    val g = fingers[displayId] ?: return@synchronized false
                    val idx = g.list.indexOfFirst { it.id == pid }
                    if (idx < 0) return@synchronized false
                    if (x >= 0 && y >= 0) { g.list[idx].x = x; g.list[idx].y = y }
                    val r = if (g.list.size == 1) {
                        send(g, MotionEvent.ACTION_UP, 1).also { fingers.remove(displayId) }
                    } else {
                        send(g, MotionEvent.ACTION_POINTER_UP or (idx shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)).also { g.list.removeAt(idx) }
                    }
                    r
                }
                else -> { cancelFingers(displayId, epoch); true }
            }
        }
    }

    /**
     * Cancel the held fingers on [displayId] that a cancel from [epoch] may take away ([InputFence.cancels]); returns
     * how many. 1.4.2-beta6: never a lift. Before, a cancel sent ACTION_UP at the finger's last point, which apps take
     * as a tap: hiding the window with a pinch tapped the background screen under the user's finger, and a Stop could
     * complete the agent's press. When every finger down is cancelled the whole gesture gets ACTION_CANCEL; otherwise
     * each cancelled finger leaves with a POINTER_UP marked canceled and the others stay down. Caller holds [fingers].
     */
    private fun cancelFingers(displayId: Int, epoch: Long): Int {
        val g = fingers[displayId] ?: return 0
        val gone = g.list.filter { InputFence.cancels(epoch, it.id) }
        if (gone.isEmpty()) return 0
        if (gone.size == g.list.size) {
            val e = multi(g, MotionEvent.ACTION_CANCEL, MOTION_FLAG_CANCELED)
            runCatching { inject(e, displayId, 1) }; e.recycle()
            fingers.remove(displayId)
            return gone.size
        }
        for (f in gone) {
            val idx = g.list.indexOf(f)
            val e = multi(g, MotionEvent.ACTION_POINTER_UP or (idx shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), MOTION_FLAG_CANCELED)
            runCatching { inject(e, displayId) }; e.recycle()
            g.list.removeAt(idx)
        }
        g.lastMs = SystemClock.uptimeMillis()
        return gone.size
    }

    /** Cancel every finger on [displayId] (the safety timeout). Caller holds [fingers]. */
    private fun cancelAll(displayId: Int) {
        val g = fingers.remove(displayId) ?: return
        if (g.list.isEmpty()) return
        val e = multi(g, MotionEvent.ACTION_CANCEL, MOTION_FLAG_CANCELED)
        runCatching { inject(e, displayId, 1) }; e.recycle()
    }

    /** 2.0.0-beta2: cancel held agent fingers on every display this service created (same path as pointer op 3). */
    internal fun cancelAgentFingersOnAllDisplays(): Int {
        val ids = synchronized(displays) { displays.keys.toList() }
        var total = 0
        for (id in ids) {
            total += synchronized(fence.lock(id)) {
                synchronized(fingers) { cancelFingers(id, 0L) }
            }
        }
        return total
    }

    /** A finger nobody moved for [FINGER_MAX_IDLE_MS] is cancelled, so a dead app never leaves a finger down. */
    private fun startFingerWatch() {
        if (fingerHandle?.alive == true) return
        fingerHandle = LoopWatchdog.process.startLoop("vscreen-fingers", critical = true) { ctx ->
            while (ctx.active) {
                Thread.sleep(1_000)
                ctx.beat()
                synchronized(fingers) {
                    val now = SystemClock.uptimeMillis()
                    fingers.entries.filter { now - it.value.lastMs > FINGER_MAX_IDLE_MS }.map { it.key }.forEach { cancelAll(it) }
                }
            }
        }
    }

    private fun atmService(): Any = runCatching {
        Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)
    }.getOrNull() ?: Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null)!!

    /** One root task as the system reports it: its display, child tasks (id, component), visibility, activity type, top activity. */
    private class Root(val displayId: Int, val children: List<Pair<Int, String?>>, val visible: Boolean, val type: Int, val top: String?,
                       val rootId: Int = -1, val mode: Int = TaskWindows.UNDEFINED, val raw: Any? = null,
                       /** Task id to the user it runs as. */
                       val users: Map<Int, Int> = emptyMap()) {
        /** The app on top, down to the copy: the front task is the last child. */
        fun topApp(): String? = top?.let { AppId.of(it.substringBefore('/'), children.lastOrNull()?.let { (t, _) -> users[t] } ?: 0) }
        fun view() = TaskWindows.RootView(rootId, mode, type, children.map { it.first })
    }

    private fun pub(o: Any, name: String): Any? = runCatching { o.javaClass.getField(name).get(o) }.getOrNull()

    private fun rootOf(o: Any): Root {
        val disp = (pub(o, "displayId") as? Int) ?: -1
        val ids = (pub(o, "childTaskIds") ?: pub(o, "taskIds")) as? IntArray ?: IntArray(0)
        @Suppress("UNCHECKED_CAST")
        val names = (pub(o, "childTaskNames") ?: pub(o, "taskNames")) as? Array<String?> ?: emptyArray()
        val ownId = pub(o, "taskId") as? Int
        val kids = if (ids.isNotEmpty()) ids.mapIndexed { i, t -> t to names.getOrNull(i) }
            else listOfNotNull(ownId?.let { it to (pub(o, "baseActivity") as? android.content.ComponentName)?.flattenToShortString() })
        val type = runCatching { o.javaClass.getMethod("getActivityType").invoke(o) as Int }.getOrElse {
            runCatching {
                val cfg = pub(o, "configuration") as android.content.res.Configuration
                val wc = cfg.javaClass.getField("windowConfiguration").get(cfg)
                wc.javaClass.getMethod("getActivityType").invoke(wc) as Int
            }.getOrDefault(0)
        }
        val top = (pub(o, "topActivity") as? android.content.ComponentName)?.flattenToShortString()
        val rootId = (ownId ?: pub(o, "stackId") as? Int) ?: -1
        val userIds = (pub(o, "childTaskUserIds") ?: pub(o, "taskUserIds")) as? IntArray
        val user = pub(o, "userId") as? Int
        val users = kids.mapIndexedNotNull { i, (task, _) -> (userIds?.getOrNull(i) ?: user)?.let { task to it } }.toMap()
        return Root(disp, kids, (pub(o, "visible") as? Boolean) ?: false, type, top, rootId, modeOf(o), o, users)
    }

    /** The window mode of a task / root task info (TaskInfo.getWindowingMode, or its configuration's). */
    private fun modeOf(o: Any): Int = runCatching { o.javaClass.getMethod("getWindowingMode").invoke(o) as Int }.getOrElse {
        runCatching {
            val cfg = pub(o, "configuration") as android.content.res.Configuration
            val wc = cfg.javaClass.getField("windowConfiguration").get(cfg)
            wc.javaClass.getMethod("getWindowingMode").invoke(wc) as Int
        }.getOrDefault(TaskWindows.UNDEFINED)
    }

    // ── 2.0.2-beta1: window modes on our screens ([TaskWindows]) ─────────────────────────────────────

    /** (task, mode) pairs the system refused to make full screen: not tried again every second. */
    private val windowGivenUp = HashSet<Pair<Int, Int>>()

    /** Running leaf tasks (TaskInfo with their own window token), every display. */
    private fun runningTasks(): List<Any> {
        val a = atmService()
        for (m in a.javaClass.methods.filter { it.name == "getTasks" }.sortedByDescending { it.parameterTypes.size }) {
            val p = m.parameterTypes
            val args: Array<Any?> = when {
                p.size == 4 && p[3] == Int::class.javaPrimitiveType -> arrayOf(200, false, false, -1)
                p.size == 3 -> arrayOf(200, false, false)
                p.size == 1 -> arrayOf(200)
                else -> continue
            }
            val r = runCatching { m.invoke(a, *args) as? List<*> }.getOrNull() ?: continue
            return r.filterNotNull()
        }
        return emptyList()
    }

    /** The task's window token: its root task info when it is a root, else the running task list's entry. */
    private fun tokenOf(taskId: Int, roots: List<Root>): Any? {
        roots.firstOrNull { it.rootId == taskId }?.raw?.let { o -> pub(o, "token")?.let { return it } }
        return runningTasks().firstOrNull { pub(it, "taskId") == taskId }?.let { pub(it, "token") }
    }

    private fun applyWct(build: (wct: Any, tokenClass: Class<*>) -> Unit) {
        val wctClass = Class.forName("android.window.WindowContainerTransaction")
        val tokenClass = Class.forName("android.window.WindowContainerToken")
        val wct = wctClass.getConstructor().newInstance()
        build(wct, tokenClass)
        val a = atmService()
        val org = a.javaClass.getMethod("getWindowOrganizerController").invoke(a)!!
        org.javaClass.getMethod("applyTransaction", wctClass).invoke(org, wct)
    }

    /**
     * Make one task full screen ([TaskWindows.Fix]). Through a window container transaction (Android 11+, the system's
     * own way, MANAGE_ACTIVITY_TASKS), else the older setTaskWindowingMode. Returns how, or throws.
     */
    private fun makeFullscreen(fix: TaskWindows.Fix): String {
        val notes = ArrayList<String>()
        val wct = runCatching {
            val roots = rootTasks()
            val token = tokenOf(fix.taskId, roots) ?: error("no window token for task ${fix.taskId}")
            if (fix.detach) applyWct { w, tc ->
                // A null parent is the display's own task area: the task leaves its split parent, alone, as a root.
                w.javaClass.getMethod("reparent", tc, tc, Boolean::class.javaPrimitiveType).invoke(w, token, null, true)
            }
            applyWct { w, tc ->
                w.javaClass.getMethod("setWindowingMode", tc, Int::class.javaPrimitiveType).invoke(w, token, TaskWindows.FULLSCREEN)
                if (fix.toBack) w.javaClass.getMethod("reorder", tc, Boolean::class.javaPrimitiveType).invoke(w, token, false)
            }
        }
        if (wct.isSuccess && settled(fix.taskId)) return "transaction"
        wct.exceptionOrNull()?.let { notes += "transaction: " + causeText(it) }
        val legacy = runCatching {
            val a = atmService()
            a.javaClass.getMethod("setTaskWindowingMode", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
                .invoke(a, fix.taskId, TaskWindows.FULLSCREEN, !fix.toBack)
        }
        if (legacy.isSuccess && settled(fix.taskId)) return "setTaskWindowingMode"
        legacy.exceptionOrNull()?.let { notes += "setTaskWindowingMode: " + causeText(it) }
        error(notes.ifEmpty { listOf("still ${TaskWindows.name(fix.fromMode)}") }.joinToString("; "))
    }

    private fun causeText(t: Throwable): String {
        val e = (t as? java.lang.reflect.InvocationTargetException)?.targetException ?: t
        return "${e.javaClass.simpleName}: ${e.message}".take(160)
    }

    /** The task's root is full screen now (the system applies a transaction at once; one short wait for slower ROMs). */
    private fun settled(taskId: Int): Boolean {
        repeat(3) { i ->
            if (i > 0) Thread.sleep(80)
            val r = runCatching { rootTasks().firstOrNull { rt -> rt.children.any { it.first == taskId } || rt.rootId == taskId } }.getOrNull()
            if (r != null && TaskWindows.isFullscreen(r.mode)) return true
        }
        return false
    }

    /**
     * Every app task on [displayId] full screen ([TaskWindows.fixes]). Returns (fixed, failed rows (task, component,
     * why)). Only on a screen of ours, never the main screen.
     */
    private fun normalizeWindows(displayId: Int): Pair<List<String>, List<Triple<Int, String?, String>>> {
        if (displayId <= android.view.Display.DEFAULT_DISPLAY || !mayInject(displayId)) return emptyList<String>() to emptyList()
        val roots = rootTasks().filter { it.displayId == displayId }
        val fixes = synchronized(windowGivenUp) { TaskWindows.fixes(roots.map { it.view() }, windowGivenUp) }
        val done = ArrayList<String>(); val failed = ArrayList<Triple<Int, String?, String>>()
        for (f in fixes) {
            val comp = roots.firstNotNullOfOrNull { r -> r.children.firstOrNull { it.first == f.taskId }?.second }
            runCatching { makeFullscreen(f) }
                .onSuccess { done += "task ${f.taskId} ${TaskWindows.name(f.fromMode)} -> fullscreen ($it)" }
                .onFailure {
                    synchronized(windowGivenUp) { windowGivenUp += f.taskId to f.fromMode }
                    failed += Triple(f.taskId, comp, it.message ?: it.javaClass.simpleName)
                }
        }
        if (done.isNotEmpty() || failed.isNotEmpty()) System.err.println("vscreen-service: windows on $displayId: $done failed=$failed")
        return done to failed
    }

    /** Every root task on every display, top first per display (ActivityTaskManager, display-scoped by the system itself). */
    private fun rootTasks(): List<Root> {
        val a = atmService()
        val list = runCatching { a.javaClass.getMethod("getAllRootTaskInfos").invoke(a) }
            .getOrElse { a.javaClass.getMethod("getAllStackInfos").invoke(a) } as List<*>
        return list.filterNotNull().map { rootOf(it) }
    }

    /** (displayId, taskId) of the root task that has the system's input focus. */
    private fun focusedRoot(): Pair<Int, Int>? {
        val a = atmService()
        val o = runCatching { a.javaClass.getMethod("getFocusedRootTaskInfo").invoke(a) }
            .getOrElse { a.javaClass.getMethod("getFocusedStackInfo").invoke(a) } ?: return null
        val r = rootOf(o)
        return r.displayId to (r.children.lastOrNull()?.first ?: -1)
    }

    /** Remove one task (the background screen's own copy of an app) without killing the app. */
    private fun removeTask(taskId: Int): Boolean {
        val atm = atmService()
        val m = atm.javaClass.getMethod("removeTask", Int::class.javaPrimitiveType)
        return m.invoke(atm, taskId) as Boolean
    }

    /** v22: move a whole task (its root task) to another display, as it is. */
    private fun moveTask(taskId: Int, displayId: Int) {
        val atm = atmService()
        val ip = Int::class.javaPrimitiveType
        val m = runCatching { atm.javaClass.getMethod("moveRootTaskToDisplay", ip, ip) }.getOrNull()
            ?: atm.javaClass.getMethod("moveStackToDisplay", ip, ip)
        // On some ROMs (vivo) an app task sits inside another root task: the system only knows the root's id.
        // 2.0.2-beta1: only a root that holds this task alone. A split-screen parent is never moved (the user's other
        // app went along): the task is taken out of it first, alone ([TaskWindows]).
        val findRoot = { runCatching { rootTasks().firstOrNull { r -> r.rootId == taskId || r.children.any { it.first == taskId } } }.getOrNull() }
        var root = findRoot()
        if (TaskWindows.detachBeforeMove(root?.view(), taskId)) {
            makeFullscreen(TaskWindows.Fix(taskId, root!!.mode, detach = true, toBack = false))
            root = findRoot()
        }
        val ids = TaskWindows.moveIds(root?.view(), taskId)
        var last: Throwable? = null
        for (id in ids) {
            try { m.invoke(atm, id, displayId); return } catch (t: Throwable) { last = t }
        }
        val e = (last as? java.lang.reflect.InvocationTargetException)?.targetException ?: last
        throw IllegalStateException("tried root ${ids.joinToString("/")}: ${e?.javaClass?.simpleName}: ${e?.message}")
    }

    private fun create(name: String, w: Int, h: Int, dpi: Int, requested: Int, surface: Surface?): VirtualDisplay {
        val dm = displayManager()
        val candidates = if (requested != 0) listOf(requested) else defaultFlagLadder()
        var last: Throwable? = null
        val rejected = ArrayList<String>()
        for (f in candidates) {
            try {
                val vd = dm.createVirtualDisplay(name, w, h, dpi, surface, f)
                    ?: throw IllegalStateException("createVirtualDisplay returned null")
                lastFlags = f
                lastRejected = rejected.joinToString("\n")
                return vd
            } catch (t: Throwable) {
                last = t
                // 2.0.0: why each richer rung was refused, for status / diag (which permission a ROM withholds).
                rejected += flagNames(f).joinToString("|") + " -> " + "${t.javaClass.simpleName}: ${t.message.orEmpty()}".take(200)
            }
        }
        lastRejected = rejected.joinToString("\n")
        throw last ?: IllegalStateException("no flags tried")
    }

    private fun displayManager(): DisplayManager {
        val ctx = ShellContext(base ?: systemContext())
        val ctor = DisplayManager::class.java.getDeclaredConstructor(Context::class.java)
        ctor.isAccessible = true
        return ctor.newInstance(ctx)
    }

    private fun systemContext(): Context {
        if (Looper.getMainLooper() == null) runCatching { Looper.prepareMainLooper() }
        val at = Class.forName("android.app.ActivityThread")
        val current = runCatching { at.getMethod("currentActivityThread").invoke(null) }.getOrNull()
            ?: at.getMethod("systemMain").invoke(null)
        return at.getMethod("getSystemContext").invoke(current) as Context
    }

    /** Presents itself as com.android.shell so DisplayManagerService's package/uid check passes. */
    private class ShellContext(base: Context, private val recorder: Boolean = false) : ContextWrapper(base) {
        override fun getPackageName(): String = SHELL_PKG
        override fun getOpPackageName(): String = SHELL_PKG
        override fun getApplicationContext(): Context = this
        override fun getAttributionSource(): AttributionSource =
            if (Build.VERSION.SDK_INT >= 31) {
                // Who records is looked up by its permissions, and root has none by name; root may speak for the shell.
                val uid = android.os.Process.myUid().let { if (recorder && it == 0) android.os.Process.SHELL_UID else it }
                val builder = AttributionSource.Builder(uid)
                attributionPackageForUid(uid)?.let { builder.setPackageName(it) }
                builder.build()
            } else super.getAttributionSource()
    }

    companion object {
        /** Parallel `cmd appops get` reads in a full sound scan ([Sound.scanAll]). */
        private const val SCAN_WORKERS = 8 // private: public Int constants here are binder call codes (V142Beta6Test)
        /** Taking it wakes the power group [displayId] is in and no other (Android 13+). */
        internal fun displayWakeLock(pm: android.os.PowerManager, displayId: Int, tag: String): android.os.PowerManager.WakeLock {
            val int = Int::class.javaPrimitiveType!!
            @Suppress("DEPRECATION")
            val flags = android.os.PowerManager.SCREEN_DIM_WAKE_LOCK or android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP
            val lock = android.os.PowerManager::class.java.getMethod("newWakeLock", int, String::class.java, int)
                .invoke(pm, flags, tag, displayId) as android.os.PowerManager.WakeLock
            // The system looks up who asks by user and package together: name a pair that belongs together, as root too.
            lock.setWorkSource(android.os.WorkSource::class.java.getConstructor(int, String::class.java)
                .newInstance(android.os.Process.SHELL_UID, SHELL_PKG))
            return lock
        }
        internal fun attributionPackageForUid(uid: Int): String? = if (uid == 0) null else SHELL_PKG
        const val DESCRIPTOR = "com.kilon.agentvscreen.core.VScreenDisplayService"
        const val CREATE = FIRST_CALL_TRANSACTION
        const val RELEASE = FIRST_CALL_TRANSACTION + 1
        const val PING = FIRST_CALL_TRANSACTION + 2
        const val INJECT_KEY = FIRST_CALL_TRANSACTION + 3
        const val INJECT_DRAG = FIRST_CALL_TRANSACTION + 4
        const val REMOVE_TASK = FIRST_CALL_TRANSACTION + 5
        const val LIST = FIRST_CALL_TRANSACTION + 6
        const val SET_SURFACE = FIRST_CALL_TRANSACTION + 7
        const val TOUCH = FIRST_CALL_TRANSACTION + 8
        const val ROTATION = FIRST_CALL_TRANSACTION + 9
        const val POINTER = FIRST_CALL_TRANSACTION + 10
        const val APS = FIRST_CALL_TRANSACTION + 11
        const val PARK = FIRST_CALL_TRANSACTION + 12
        const val MOVE_TASK = FIRST_CALL_TRANSACTION + 13
        const val LIST_TASKS = FIRST_CALL_TRANSACTION + 14
        const val FOCUSED = FIRST_CALL_TRANSACTION + 15
        const val FOCUS_TASK = FIRST_CALL_TRANSACTION + 16
        /** 1.2 (protocol 10). */
        const val INJECT_TEXT = FIRST_CALL_TRANSACTION + 17
        /** 1.4.0-beta11 (protocol 11): op 0 MUTE pkg -> 0/1/2, op 1 GIVE pkg, op 2 LIST -> n, n x pkg, op 3 GIVE_ALL. */
        const val SOUND = FIRST_CALL_TRANSACTION + 18
        /** 1.4.0-beta13 (protocol 12): in displayId, keyCode, n, n x modifier keyCode  out: status, injected(0/1). */
        const val INJECT_COMBO = FIRST_CALL_TRANSACTION + 19
        /**
         * 1.4.2-beta3 (protocol 13): run a command as this service's user (shell, or root's shell), for the root way
         * in, which has no Shizuku to spawn processes. in argv[], env[]|null, cwd|null, timeoutMs, stdout fd, stderr fd
         * (write ends of the caller's pipes; the output streams there, so its size has no binder limit)
         * out: status, exit code (124 = timed out, the coreutils convention).
         */
        const val EXEC = FIRST_CALL_TRANSACTION + 20
        const val CREATE_PARKING = FIRST_CALL_TRANSACTION + 21
        /**
         * 1.4.2-beta6 (protocol 15): a change of control. in displayId, epoch(long), agentAllowed(0/1)  out: status,
         * agent fingers cancelled. Every INJECT_* and POINTER call now ends with the epoch (long) it was planned under
         * ([InputFence.USER] for the user's own input); see [InputFence].
         */
        const val FENCE = FIRST_CALL_TRANSACTION + 22
        /**
         * 2.0.0-beta2 (protocol 16) & 2.0.0-beta5 (protocol 17): TCP forwarder (Gate) in the privileged service process.
         * op 0 START (wantPort, internalPort, pkg, processName, sdk, seal) -> boundPort (-1 = failed)
         * op 1 BEAT -> ok
         * op 2 STOP -> ok
         * op 3 STATUS -> json string
         * op 4 HOLD (n, n x proc, maxMs) -> frozen count
         * op 5 UNHOLD -> unheld count
         */
        const val GATE = FIRST_CALL_TRANSACTION + 23
        /** Protocol 19: set DISPLAY_IME_POLICY_HIDE directly inside the privileged service (no sh -c / app_process). */
        const val HIDE_IME = FIRST_CALL_TRANSACTION + 24
        /** Protocol 19: restore focus from our virtual display back to the already-visible top app task on display 0. */
        const val RESTORE_MAIN_FOCUS = FIRST_CALL_TRANSACTION + 25
        /** Optional read-only probe for per-display interactive state (PROTOCOL remains 19). */
        const val IS_DISPLAY_INTERACTIVE = FIRST_CALL_TRANSACTION + 26
        /**
         * 2.0.2-beta1 (protocol 20): every app task on a screen of ours full screen ([TaskWindows]). in displayId
         * out: status, n, n x line (what changed), m, m x (taskId, component|null, why) the system refused.
         * LIST_TASKS rows end with the root's window mode; MOVE_TASK takes a task out of a split parent alone.
         */
        const val NORMALIZE_WINDOWS = FIRST_CALL_TRANSACTION + 27
        /**
         * 2.0.2-beta2 (protocol 21): the clipboard, written and read as this service's user (shell), so pasting text
         * does not depend on the app being in front (some systems refuse background apps the clipboard) and the
         * user's own clip can be put back (the shell may read it; a background app may not).
         * op 0 PUT in text, label  out: status, previousRead(0/1)   (saves the user's clip, then puts ours, marked
         *      sensitive and with the system's clipboard preview suppressed)
         * op 1 RESTORE              out: status, how ("restored" | "cleared" | "kept": the clip is no longer ours)
         */
        const val CLIP = FIRST_CALL_TRANSACTION + 28
        /** Protocol 33 (before: 0/1): in displayId; out status, null when the targeted wake was issued, else why not. */
        const val WAKE_DISPLAY = FIRST_CALL_TRANSACTION + 29
        /** Protocol 33 (before: 0/1): in displayId; out status, null when the heartbeat was issued, else why not. */
        const val KEEP_DISPLAY_AWAKE = FIRST_CALL_TRANSACTION + 30
        /**
         * Protocol 25: on-demand sleep. Out status, screens released. Screens, held apps and muted sound are given
         * back; the process and its Gate stay, so any local request still wakes the app ([sleepKeepingGate]).
         */
        const val SLEEP = FIRST_CALL_TRANSACTION + 31
        /**
         * Protocol 27: a way out as this service's user, for a realtime vendor the app itself cannot reach ([Egress]).
         * op 0 PROXY in hosts[] out: status, loopback port of a CONNECT proxy to these hosts
         * op 1 FORWARD in udp(0/1), literal public ip, port  out: status, loopback port that stands for it
         * op 2 CLOSE
         */
        const val EGRESS = FIRST_CALL_TRANSACTION + 32
        /**
         * Protocol 37: the player of one app, through its media session ([PlayerSession]). in op, package, user
         * op 0 READ out: status, found(0/1), [Playing]
         * op 1 SEEK in ms, 2 PLAY, 3 PAUSE, 4 SPEED in thousandths (each with one long)  out: status, taken(0/1)
         */
        const val PLAYER = FIRST_CALL_TRANSACTION + 33
        private const val WAKE_REASON_APPLICATION = 2 // PowerManager.WAKE_REASON_APPLICATION (@hide).
        private const val USER_ACTIVITY_EVENT_OTHER = 0 // PowerManager.USER_ACTIVITY_EVENT_OTHER (@hide).
        /** The rule of [mayInject]: never the main screen; a display this service created, or one the app owns. */
        /**
         * 2.0.0-beta12 (test on HONOR: `key back`, `esc` did nothing on the screen while enter/del worked): BACK went in
         * as a plain keyboard key, and that ROM's window policy drops a BACK that does not come from the system. The
         * system's own back (the navigation bar and the back gesture, for every display) is a key marked
         * FROM_SYSTEM | VIRTUAL_HARD_KEY; navigation keys are sent the same way. Typing keys stay plain.
         */
        internal fun keyFlags(code: Int): Int =
            if (code in SYSTEM_NAV_KEYS) KeyEvent.FLAG_FROM_SYSTEM or KeyEvent.FLAG_VIRTUAL_HARD_KEY else 0
        internal val SYSTEM_NAV_KEYS = setOf(KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE)

        internal fun injectableDisplay(displayId: Int, created: Boolean, owner: String?, appPkg: String): Boolean = when {
            displayId == android.view.Display.DEFAULT_DISPLAY -> false
            created -> true
            else -> owner == appPkg
        }
        /** 2.0.0-beta6 (6.1 L3 / 6.10 #3): service-side gate refusing own-package tasks from moving to non-0 displays. */
        internal fun shouldRefuseMoveTask(targetDisplayId: Int, taskPackages: Collection<String>, ownPkg: String): Boolean =
            targetDisplayId != android.view.Display.DEFAULT_DISPLAY &&
                ownPkg.isNotBlank() &&
                taskPackages.any { it == ownPkg }
        /** True if [file] is a symbolic link (uses NIO lstat on API 26+/JVM and Os.lstat as fallback). */
        internal fun isSymlink(file: java.io.File): Boolean {
            if (runCatching { java.nio.file.Files.isSymbolicLink(file.toPath()) }.getOrDefault(false)) return true
            return runCatching {
                val st = android.system.Os.lstat(file.path)
                st.st_mode != 0 && android.system.OsConstants.S_ISLNK(st.st_mode)
            }.getOrDefault(false)
        }
        /** The newest call code; onTransact serves CREATE..LAST_CALL. A new code moves this. */
        const val LAST_CALL = PLAYER
        /** Apps the service silenced, so a service that was killed gives them back on its next start. Shell-owned. */
        const val FILE = "/data/local/tmp/agent-vscreen-muted.json"
        /** How long a new helper waits for an old one to leave the port before its Gate moves on. */
        const val HANDOVER_MS = 6_000L
        /** How often a helper checks it has not been replaced. */
        const val OWNER_CHECK_MS = 2_000L
        /** "allow" / "ignore" / "default" … as `appops get` says it, or null when it cannot be read. */
        /** The package's own PLAY_AUDIO record ("default" when it has none); null when the output says nothing. */
        fun parsePlayAudio(out: String): String? =
            PlayAudio.parse(out).pkg ?: if (out.contains("No operations", true) || out.contains("PLAY_AUDIO")) "default" else null
        /** MotionEvent.FLAG_CANCELED (public from API 33; older input stacks ignore the bit, the CANCEL action carries it). */
        private const val MOTION_FLAG_CANCELED = 0x20
        /** android.view.WindowManager.DISPLAY_IME_POLICY_HIDE (API 31). */
        private const val DISPLAY_IME_POLICY_HIDE = 2
        /** A held finger with no update for this long is cancelled by the service. */
        const val FINGER_MAX_IDLE_MS = 30_000L
        /** A display nobody touched for this long (app gone) is released. */
        const val ORPHAN_MS = 20 * 60_000L
        /** Bump when the protocol changes, so Shizuku restarts an old service process. */
        const val PROTOCOL = 37
        /** How long an app silenced ahead of its start may take to appear on the screen. */
        const val EXPECTED_MS = 20_000L
        /** Shizuku's reserved "destroy user service" transaction. */
        const val DESTROY_CODE = 16777115
        private const val SHELL_PKG = "com.android.shell"

        // DisplayManager.VIRTUAL_DISPLAY_FLAG_* (some are @hide).
        private const val PUBLIC = 1 shl 0
        private const val OWN_CONTENT_ONLY = 1 shl 3
        private const val SUPPORTS_TOUCH = 1 shl 6
        private const val ROTATES_WITH_CONTENT = 1 shl 7
        private const val DESTROY_CONTENT_ON_REMOVAL = 1 shl 8
        private const val TRUSTED = 1 shl 10
        private const val OWN_DISPLAY_GROUP = 1 shl 11
        private const val ALWAYS_UNLOCKED = 1 shl 12
        private const val TOUCH_FEEDBACK_DISABLED = 1 shl 13
        private const val OWN_FOCUS = 1 shl 14
        private const val DEVICE_DISPLAY_GROUP = 1 shl 15
        /** VIRTUAL_DISPLAY_FLAG_STEAL_TOP_FOCUS_DISABLED (API 34): needs OWN_FOCUS + TRUSTED. */
        private const val STEAL_TOP_FOCUS_DISABLED = 1 shl 16

        /** Richest first (scrcpy --new-display set), then progressively plainer for strict ROMs. */
        fun defaultFlagLadder(): List<Int> {
            val basic = PUBLIC or OWN_CONTENT_ONLY or SUPPORTS_TOUCH or ROTATES_WITH_CONTENT or DESTROY_CONTENT_ON_REMOVAL
            val out = ArrayList<Int>()
            if (Build.VERSION.SDK_INT >= 34) {
                // v27: first try a screen that never takes the main screen's focus (keyboard stays with the user).
                out += basic or TRUSTED or OWN_DISPLAY_GROUP or ALWAYS_UNLOCKED or TOUCH_FEEDBACK_DISABLED or OWN_FOCUS or DEVICE_DISPLAY_GROUP or STEAL_TOP_FOCUS_DISABLED
                out += basic or TRUSTED or OWN_DISPLAY_GROUP or ALWAYS_UNLOCKED or TOUCH_FEEDBACK_DISABLED or OWN_FOCUS or DEVICE_DISPLAY_GROUP
            }
            if (Build.VERSION.SDK_INT >= 33) {
                out += basic or TRUSTED or OWN_DISPLAY_GROUP or ALWAYS_UNLOCKED or TOUCH_FEEDBACK_DISABLED
                // 2.0.0 (issue #48, HyperOS): its own display group is what lets the screen stay awake while the phone
                // sleeps. ALWAYS_UNLOCKED needs its own permission (ADD_ALWAYS_UNLOCKED_DISPLAY) that some ROMs withhold
                // from the shell; before, losing it also dropped the own group. Keep the group as long as possible.
                out += basic or TRUSTED or OWN_DISPLAY_GROUP or TOUCH_FEEDBACK_DISABLED
                out += basic or TRUSTED or OWN_DISPLAY_GROUP
                out += basic or TRUSTED
            }
            out += basic
            out += PUBLIC or OWN_CONTENT_ONLY
            return out
        }

        /** The flags as they came out: a group of its own only counts when the system did give one. */
        internal fun grantedFlags(asked: Int, group: Int?): Int = if (group == 0) asked and OWN_DISPLAY_GROUP.inv() else asked

        fun isTrusted(flags: Int) = flags and TRUSTED != 0
        fun keepsMainFocus(flags: Int) = flags and STEAL_TOP_FOCUS_DISABLED != 0

        /** Human-readable flag names for status output. */
        fun flagNames(flags: Int): List<String> = listOf(
            PUBLIC to "PUBLIC", OWN_CONTENT_ONLY to "OWN_CONTENT_ONLY", SUPPORTS_TOUCH to "SUPPORTS_TOUCH",
            ROTATES_WITH_CONTENT to "ROTATES_WITH_CONTENT", DESTROY_CONTENT_ON_REMOVAL to "DESTROY_CONTENT_ON_REMOVAL",
            TRUSTED to "TRUSTED", OWN_DISPLAY_GROUP to "OWN_DISPLAY_GROUP", ALWAYS_UNLOCKED to "ALWAYS_UNLOCKED",
            TOUCH_FEEDBACK_DISABLED to "TOUCH_FEEDBACK_DISABLED", OWN_FOCUS to "OWN_FOCUS",
            DEVICE_DISPLAY_GROUP to "DEVICE_DISPLAY_GROUP", STEAL_TOP_FOCUS_DISABLED to "STEAL_TOP_FOCUS_DISABLED",
        ).filter { flags and it.first != 0 }.map { it.second }
    }
}

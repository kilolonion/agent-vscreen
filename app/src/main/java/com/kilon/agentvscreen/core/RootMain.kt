package com.kilon.agentvscreen.core

import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.Process
import android.system.Os
import android.system.OsConstants
import com.kilon.agentvscreen.BuildConfig
import com.kilon.agentvscreen.host.ShizukuBackend
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.exitProcess

/**
 * Standalone [VScreenDisplayService]. [ShellLauncher] uses the same system context and provider handoff as root,
 * adding a request ID and the app UID after the four root arguments. Neither needs the app's Application.
 *
 * Started by [com.kilon.agentvscreen.host.RootBackend] through `su`, as the shell user (`su 2000`) when the root
 * manager supports it, so the service has exactly the identity it has under Shizuku in ADB mode (Android 13 and older
 * refuse a virtual display to uid 0, which has no package); as root itself otherwise.
 *
 *   CLASSPATH=<apk> app_process /system/bin --nice-name=agent-vscreen:root com.kilon.agentvscreen.core.RootMain
 *       <package> <versionCode> <apk path> <android user>
 *
 * It hands its binder to the app through the app's [com.kilon.agentvscreen.host.RootLink] provider, which accepts it
 * from the shell or root only. It stays up when the app process dies (as the Shizuku daemon does), so the next app
 * process adopts its screens: that process asks for the binder again by writing [REQ] (watched here). It exits when
 * the app sends [VScreenDisplayService.DESTROY_CODE] (user switched to Shizuku, newer build) or the app is uninstalled.
 */
class RootMain {
    companion object {
        const val DIR = "/data/local/tmp"
        /** "<pid> <versionCode> <uid>", written at start: the launcher adopts this process when the version matches. */
        const val PID = "$DIR/agent-vscreen-root.pid"
        /** Any write here makes the service hand its binder to the app again (a new app process). */
        const val REQ = "$DIR/agent-vscreen-root.req"
        const val NICE_NAME = "agent-vscreen:root"
        const val METHOD = "binder"
        const val KEY_BINDER = "binder"
        const val KEY_UID = "uid"
        const val KEY_PROTOCOL = "protocol"

        const val KEY_LAUNCH = "launch"
        const val KEY_REQUEST = "request"
        const val KEY_APP_UID = "appUid"
        const val KEY_VERSION = "version"
        const val KEY_ACCEPTED = "accepted"
        const val KEY_SERVER = "server"
        const val KEY_CLIENT = "client"
        const val SHELL = "shizuku-shell"

        @Volatile private var keep: Any? = null

        internal fun isRootOrShell(uid: Int): Boolean {
            val appId = uid % 100_000
            return appId == 0 || appId == 2000
        }

        @JvmStatic
        fun main(args: Array<String>) {
            val pkg = args.getOrNull(0) ?: return fail("missing package")
            val version = args.getOrNull(1) ?: "0"
            val apk = args.getOrNull(2).orEmpty()
            val user = args.getOrNull(3)?.toIntOrNull() ?: 0
            val request = args.getOrNull(4)
            val shell = request?.let {
                check(pkg == BuildConfig.APPLICATION_ID)
                ShellLauncher(args[5].toInt(), apk).also {
                    check(it.user == user && ShellLauncher.isSameUserShell(Process.myUid(), it.appUid))
                }
            }
            runCatching { if (Looper.getMainLooper() == null) Looper.prepareMainLooper() }
            // The system context is made here, on the main thread (ActivityThread needs a looper), as Shizuku's own
            // service starter does; the service builds its DisplayManager on it.
            val ctx = runCatching { systemContext() }.onFailure { log("system context: ${it.message}") }.getOrNull()
            val service = (if (ctx != null) VScreenDisplayService(ctx) else VScreenDisplayService()).apply {
                targetUserId = user
                ownSourceDirHint = apk.takeIf { it.isNotBlank() }
            }
            val stopping = AtomicBoolean()
            fun stopWorker() {
                if (!stopping.compareAndSet(false, true)) return
                // Binder death and the watchdog can race. Cleanup may itself block on a system service.
                Thread({
                    Thread.sleep(5_000L)
                    Process.killProcess(Process.myPid())
                }, "vscreen-shell-exit").start()
                Thread({ end(service) }, "vscreen-shell-cleanup").start()
            }
            fun send(id: String?) {
                Thread({
                    runCatching {
                        val reply = deliver(pkg, user, service, id, shell?.appUid)
                        if (shell != null) shell.accept(reply, ::stopWorker)
                        log("binder to $pkg: " + if (shell == null) "sent" else "accepted")
                    }.onFailure { log("binder to $pkg: ${it.javaClass.simpleName}: ${it.message}") }
                }, "vscreen-root-send").apply { isDaemon = true }.start()
            }
            val req = shell?.req ?: File(REQ)
            val watcher = object : android.os.FileObserver(File(DIR), CLOSE_WRITE or MOVED_TO) {
                override fun onEvent(event: Int, path: String?) {
                    if (path != req.name) return
                    if (shell == null) return send(null)
                    val id = runCatching { shell.request() }.getOrNull() ?: return
                    if (id == ShellLauncher.STOP) stopWorker() else send(id)
                }
            }
            // A published PID promises that an immediate redelivery request will be seen.
            watcher.startWatching()
            keep = watcher
            if (shell != null) shell.publish() else runCatching {
                File(PID).writeText("${Process.myPid()} $version ${Process.myUid()}\n")
                File(PID).setReadable(true, false)
            }.onFailure { log("pid file: ${it.message}") }
            send(request)
            LoopWatchdog.process.startLoop("vscreen-root-watch", critical = true) { watch ->
                // Allow the app's 10s delivery wait plus launcher and provider reply time.
                var delay = if (shell == null) 30_000L else 15_000L
                while (watch.active) {
                    Thread.sleep(delay)
                    if (shell != null) delay = 5_000L
                    watch.beat()
                    val stop = if (shell != null) !shell.authorized(ctx)
                        else apk.isNotEmpty() && !File(apk).exists() && !installed(pkg)
                    if (stop) {
                        log("$pkg gone or no longer authorized: stopping")
                        watch.stopCleanly()
                        if (shell != null) stopWorker() else end(service)
                    }
                }
            }
            log("up: uid=${android.os.Process.myUid()} sdk=${Build.VERSION.SDK_INT} pkg=$pkg v$version")
            Looper.loop()
        }

        private fun end(service: IBinder) {
            val d = Parcel.obtain(); val r = Parcel.obtain()
            runCatching { service.transact(VScreenDisplayService.DESTROY_CODE, d, r, 0) }
            exitProcess(0)
        }

        private fun systemContext(): android.content.Context {
            val at = Class.forName("android.app.ActivityThread")
            val thread = at.getMethod("systemMain").invoke(null)
            return at.getMethod("getSystemContext").invoke(thread) as android.content.Context
        }

        private fun installed(pkg: String): Boolean = runCatching {
            val p = ProcessBuilder("cmd", "package", "path", pkg).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            p.waitFor()
            out.contains("package:")
        }.getOrDefault(true)

        private fun fail(msg: String) { log(msg); System.exit(1) }

        private fun log(msg: String) {
            System.err.println("agent-vscreen-root: $msg")
            android.util.Log.i("RootMain", msg)
        }

        /**
         * Hands [service] to the app: a call on its RootLink provider, the way Shizuku's own server hands its binder to
         * apps (the system's external provider access, which the shell and root hold). The call's signature changed in
         * Android 11 and 12; both are covered by [callArgs].
         */
        internal fun deliver(pkg: String, user: Int, service: IBinder, request: String? = null, appUid: Int? = null): Bundle? {
            val am = activityManager()
            val authority = "$pkg.root"
            val token = Binder()
            val get = am.javaClass.methods.first { it.name == "getContentProviderExternal" }
            val holder = when (get.parameterTypes.size) {
                4 -> get.invoke(am, authority, user, token, "agent-vscreen")
                else -> get.invoke(am, authority, user, token)
            } ?: error("provider $authority not found (app not installed for user $user?)")
            try {
                val provider = holder.javaClass.getField("provider").get(holder) ?: error("provider $authority has no binder")
                val extras = Bundle().apply {
                    putBinder(KEY_BINDER, service)
                    putInt(KEY_UID, android.os.Process.myUid())
                    putInt(KEY_PROTOCOL, VScreenDisplayService.PROTOCOL)
                    if (request != null) {
                        putString(KEY_LAUNCH, SHELL)
                        putString(KEY_REQUEST, request)
                        putInt(KEY_APP_UID, checkNotNull(appUid))
                        putInt(KEY_VERSION, BuildConfig.VERSION_CODE)
                    }
                }
                val call = provider.javaClass.methods.filter { it.name == "call" }
                    .firstNotNullOfOrNull { m -> callArgs(m.parameterTypes, authority, extras)?.let { m to it } }
                    ?: error("no known IContentProvider.call signature")
                return call.first.invoke(provider, *call.second) as? Bundle
            } finally {
                runCatching {
                    val rm = am.javaClass.methods.firstOrNull { it.name == "removeContentProviderExternalAsUser" }
                    if (rm != null) rm.invoke(am, authority, token, user)
                    else am.javaClass.methods.first { it.name == "removeContentProviderExternal" }.invoke(am, authority, token)
                }
            }
        }

        /** Arguments for one IContentProvider.call overload, or null when it is not one we know. */
        internal fun callArgs(types: Array<Class<*>>, authority: String, extras: Bundle): Array<Any?>? {
            val uid = android.os.Process.myUid()
            val caller = if (uid == 0) "root" else "com.android.shell"
            val s = String::class.java
            val b = Bundle::class.java
            if (types.size >= 5 && types[0].name == "android.content.AttributionSource") {
                val bundleIdx = types.indexOfFirst { it == b }
                // Android 12+ standard: call(AttributionSource, authority, method, arg, extras[, ...optional trailing])
                if (bundleIdx == 4 && types[1] == s && types[2] == s && types[3] == s) {
                    return Array<Any?>(types.size) { i ->
                        when (i) {
                            0 -> attribution(if (uid == 0) null else caller)
                            1 -> authority
                            2 -> METHOD
                            3 -> null
                            4 -> extras
                            else -> defaultArg(types[i])
                        }
                    }
                }
                // Forward-compatible: call(AttributionSource, feature/tag, authority, method, arg, extras[, ...])
                if (bundleIdx == 5 && types[1] == s && types[2] == s && types[3] == s && types[4] == s) {
                    return Array<Any?>(types.size) { i ->
                        when (i) {
                            0 -> attribution(if (uid == 0) null else caller)
                            1 -> null
                            2 -> authority
                            3 -> METHOD
                            4 -> null
                            5 -> extras
                            else -> defaultArg(types[i])
                        }
                    }
                }
            }
            return when {
                // Android 11: call(callingPkg, featureId, authority, method, arg, extras)
                types.size == 6 && types.take(5).all { it == s } && types[5] == b ->
                    arrayOf(caller, null, authority, METHOD, null, extras)
                // Android 10: call(callingPkg, authority, method, arg, extras)
                types.size == 5 && types.take(4).all { it == s } && types[4] == b ->
                    arrayOf(caller, authority, METHOD, null, extras)
                else -> null
            }
        }

        private fun defaultArg(t: Class<*>): Any? = when (t) {
            Boolean::class.javaPrimitiveType -> false
            Int::class.javaPrimitiveType -> 0
            Long::class.javaPrimitiveType -> 0L
            else -> null
        }

        private fun attribution(pkg: String?): Any {
            val b = Class.forName("android.content.AttributionSource\$Builder")
                .getConstructor(Int::class.javaPrimitiveType).newInstance(android.os.Process.myUid())
            if (pkg != null) {
                b.javaClass.getMethod("setPackageName", String::class.java).invoke(b, pkg)
            }
            return b.javaClass.getMethod("build").invoke(b)!!
        }

        private fun activityManager(): Any {
            val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
                .invoke(null, "activity") as IBinder
            return Class.forName("android.app.IActivityManager\$Stub").getMethod("asInterface", IBinder::class.java)
                .invoke(null, binder)!!
        }
    }
}

/** Only this short-lived parent belongs to Shizuku's RemoteProcessHolder. The worker owns its streams and Gate. */
internal class ShellLauncher(val appUid: Int, private val apk: String) {
    val user = appUid / 100_000
    private val base = "${RootMain.DIR}/${BuildConfig.APPLICATION_ID}-shizuku-u$user"
    private val pid = File("$base.pid")
    val req = File("$base.req")
    private val name = "${BuildConfig.APPLICATION_ID}:vscreen_shell_u$user"

    companion object {
        const val STOP = "stop"
        val version = BuildConfig.VERSION_CODE * 100 + VScreenDisplayService.PROTOCOL

        fun isSameUserShell(uid: Int, appUid: Int = Process.myUid()): Boolean =
            appUid >= 0 && uid % 100_000 == 2000 && uid / 100_000 == appUid / 100_000

        @JvmStatic fun main(args: Array<String>) {
            runCatching {
                val launcher = ShellLauncher(args[0].toInt(), checkNotNull(System.getenv("CLASSPATH")))
                check(isSameUserShell(Process.myUid(), launcher.appUid))
                launcher.launch(args[1])
            }.onFailure { System.err.println("shell launcher: $it"); exitProcess(1) }
            exitProcess(0)
        }
    }

    private fun read(file: File): String? {
        val stat = try { Os.lstat(file.path) } catch (e: android.system.ErrnoException) {
            if (e.errno == OsConstants.ENOENT) return null
            throw e
        }
        check(isSameUserShell(stat.st_uid, appUid) && OsConstants.S_ISREG(stat.st_mode) && stat.st_size in 1L..4096L) {
            "unsafe shell record ${file.name}"
        }
        return Files.newInputStream(file.toPath(), LinkOption.NOFOLLOW_LINKS).bufferedReader().use { it.readText() }
    }

    private fun publish(file: File, value: String) {
        read(file) // refuse links, foreign owners and non-regular files
        val tmp = File.createTempFile(file.name, ".tmp", file.parentFile)
        try {
            Files.write(tmp.toPath(), value.toByteArray(), LinkOption.NOFOLLOW_LINKS, java.nio.file.StandardOpenOption.WRITE)
            Os.rename(tmp.path, file.path)
        } finally { tmp.delete() }
    }

    fun publish() = publish(pid, "${Process.myPid()} $appUid $version $apk")

    fun request(): String? {
        val parts = read(req)?.split(' ') ?: return null
        if (parts.size != 2 || parts[0] != Process.myPid().toString()) return null
        return parts[1].takeIf { it == STOP || UUID.fromString(it).toString() == it }
    }

    /** A different user is never ours. For a different build, ask the verified worker to release Gate first. */
    internal fun requestFor(id: String, uid: Int, build: Int, path: String): String {
        require(uid >= 0 && uid / 100_000 == user && build > 0 && path.startsWith('/'))
        return if (uid == appUid && build == version && path == apk) id else STOP
    }

    /** A recycled PID is stale. An unreadable identity is not evidence that the worker is gone. */
    private fun isWorker(proc: File): Boolean {
        if (Files.notExists(proc.toPath())) return false
        try {
            val owner = File(proc, "status").useLines { lines -> lines.first { it.startsWith("Uid:") } }
            val uids = owner.trim().split(Regex("\\s+")).drop(1).map { it.toInt() }
            check(uids.size == 4)
            if (!uids.all { isSameUserShell(it, appUid) }) return false
            return File(proc, "cmdline").readText().substringBefore('\u0000') == name
        } catch (e: java.io.IOException) {
            if (Files.notExists(proc.toPath())) return false
            throw e
        }
    }

    private fun launch(id: String) {
        require(id == STOP || UUID.fromString(id).toString() == id)
        val record = read(pid)
        if (record != null) {
            val fields = record.split(' ')
            check(fields.size == 4)
            val old = fields[0].toInt()
            check(old > 1)
            val request = requestFor(id, fields[1].toInt(), fields[2].toInt(), fields[3])
            val proc = File("/proc/$old")
            if (isWorker(proc)) {
                // Ask the verified worker to release its resources itself. Never signal a possibly recycled PID.
                publish(req, "$old $request")
                if (request != STOP) return
                val until = android.os.SystemClock.elapsedRealtime() + 2_000
                while (proc.exists() && android.os.SystemClock.elapsedRealtime() < until) Thread.sleep(40)
                check(!isWorker(proc)) { "old shell worker did not exit" }
            }
        }
        if (id == STOP) return
        val devNull = File("/dev/null")
        ProcessBuilder("/system/bin/app_process", "/system/bin", "--nice-name=$name", RootMain::class.java.name,
            BuildConfig.APPLICATION_ID, BuildConfig.VERSION_CODE.toString(), apk, user.toString(), id, appUid.toString())
            .apply { environment()["CLASSPATH"] = apk }
            .redirectInput(devNull).redirectOutput(devNull).redirectError(devNull).start()
    }

    @Volatile private var server: IBinder? = null
    @Volatile private var client: IBinder? = null

    @Synchronized fun accept(reply: Bundle?, stop: () -> Unit) {
        check(reply != null && reply.getBoolean(RootMain.KEY_ACCEPTED)) { "provider rejected shell binder" }
        val current = checkNotNull(reply.getBinder(RootMain.KEY_SERVER))
        if (server != null && server !== current) return stop()
        try {
            if (server == null) current.linkToDeath({ stop() }, 0)
            // A one-time or unverifiable grant can never outlive the app, including on redelivery.
            if (client == null) client = reply.getBinder(RootMain.KEY_CLIENT)?.also { it.linkToDeath({ stop() }, 0) }
            server = current
        } catch (_: android.os.RemoteException) {
            stop() // Already dead when registering the recipient.
        }
    }

    /** No accepted startup by the handoff deadline also covers cancellation and hung provider calls. */
    fun authorized(context: android.content.Context?): Boolean = runCatching {
        if (server?.isBinderAlive != true || !File(apk).exists()) return false
        client?.let { return it.isBinderAlive }
        // A persistent grant can outlive the app process, so there may be no PID to check.
        val pm = context?.packageManager ?: return false
        val pkg = BuildConfig.APPLICATION_ID
        pm.getPackageUid(pkg, 0) == appUid &&
            pm.checkPermission(ShizukuBackend.PERMISSION_API_V23, pkg) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)
}

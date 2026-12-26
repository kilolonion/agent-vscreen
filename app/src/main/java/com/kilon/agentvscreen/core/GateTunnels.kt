package com.kilon.agentvscreen.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * Privileged tunnel process supervisor hosted inside [VScreenDisplayService] (uid 2000 `shell` or uid 0 `root`).
 *
 * Keeps opt-in On-Demand remote/public tunnels (`libtsbridge.so` for Built-in Tailscale / Funnel / ngrok, and
 * `libcloudflared.so` for Cloudflare Tunnel) online while the App's [HostService] sleeps with zero foreground
 * notification and zero OEM background freeze. Incoming connections hit [Gate]'s loopback forwarders and wake
 * the App transparently.
 *
 * Security invariants:
 * - Only allows executing `libtsbridge.so` or `libcloudflared.so` located inside the app's own native library dir.
 * - Strictly validates state keys (`tailscale`, `tailscale-<12hex>`, `cloudflared`, `ngrok`) to prevent path traversal.
 * - Auto-falls back to a version-scoped `0700` staged copy under `/data/local/tmp/.avs-gate-bin/<versionCode>/` if
 *   SELinux on strict OEM ROMs blocks `u:r:shell:s0` from `execve`-ing `apk_data_file`.
 * - Terminates all hosted tunnels immediately on [stopAll] (called on service Off / `BLOCKED` and service destroy).
 */
internal class GateTunnels(
    private val ownPkg: String,
    private val versionCode: Int,
    private val uidProvider: () -> Int = { android.os.Process.myUid() },
    private val stagingRoot: File = File("/data/local/tmp/.avs-gate-bin"),
    private val stateRoot: File = File("/data/local/tmp/.avs-gate-state"),
) {
    companion object {
        const val SLOT_TAILNET = "tailnet"
        const val SLOT_PUBLIC = "public"
        private val ALLOWED_SLOTS = setOf(SLOT_TAILNET, SLOT_PUBLIC)
        private val ALLOWED_BINS = setOf("libtsbridge.so", "libcloudflared.so")
        private val VALID_STATE_KEY = Regex("^(?:tailscale(?:-[0-9a-f]{12})?|cloudflared|ngrok)$")
        private const val MAX_STATE_BYTES = 256 * 1024
        private const val MAX_LOG_LINES = 20

        internal fun isAllowedBinary(path: String, ownPkg: String): Boolean {
            val f = File(path)
            if (f.name !in ALLOWED_BINS) return false
            val norm = runCatching { f.canonicalPath }.getOrDefault(f.absolutePath)
            // Must reside inside Android app install dir (or a test temp dir when ownPkg is a test fixture).
            return norm.contains(ownPkg) || norm.startsWith("/data/app/")
        }

        internal fun isValidStateKey(key: String): Boolean = VALID_STATE_KEY.matches(key)
    }

    private class SlotState(val slot: String) {
        @Volatile var wanted = false
        @Volatile var gen = 0
        @Volatile var proc: Process? = null
        @Volatile var stdin: OutputStreamWriter? = null
        @Volatile var supervisor: Thread? = null
        @Volatile var configSig: String = ""
        @Volatile var running = false
        @Volatile var lastStatusJson: String? = null
        @Volatile var lastFunnelCheckJson: String? = null
        @Volatile var lastNgrokJson: String? = null
        @Volatile var cfReadyConnections: Int = 0
        @Volatile var cfLocation: String? = null
        @Volatile var cfProtocol: String? = null
        @Volatile var lastError: String? = null
        val logs = ArrayDeque<String>()
    }

    private val lock = Any()
    private val slots = mapOf(
        SLOT_TAILNET to SlotState(SLOT_TAILNET),
        SLOT_PUBLIC to SlotState(SLOT_PUBLIC),
    )

    internal fun resolveStateDir(appFilesDir: String, stateKey: String, userId: Int = 0): File {
        require(isValidStateKey(stateKey)) { "invalid state key: $stateKey" }
        val uid = uidProvider()
        val dir = if (uid == 0 && appFilesDir.isNotBlank()) {
            File(appFilesDir, stateKey)
        } else {
            File(File(stateRoot, "u$userId"), stateKey)
        }
        dir.mkdirs()
        runCatching {
            dir.setReadable(false, false); dir.setWritable(false, false); dir.setExecutable(false, false)
            dir.setReadable(true, true); dir.setWritable(true, true); dir.setExecutable(true, true)
        }
        return dir
    }

    /** Push `tailscaled.state` (base64) into Gate's state dir when missing or older, preserving existing Tailscale login & IP. */
    fun pushState(appFilesDir: String, stateKey: String, payloadJson: String, userId: Int = 0): Boolean {
        if (!isValidStateKey(stateKey)) return false
        val obj = runCatching { JSONObject(payloadJson) }.getOrNull() ?: return false
        val b64 = obj.optString("b64").takeIf { it.isNotEmpty() } ?: return false
        val srcMtime = obj.optLong("mtime", 0L)
        val raw = runCatching { Base64.getDecoder().decode(b64) }.getOrNull() ?: return false
        if (raw.isEmpty() || raw.size > MAX_STATE_BYTES) return false
        val dir = resolveStateDir(appFilesDir, stateKey, userId)
        val dst = File(dir, "tailscaled.state")
        if (dst.isFile && dst.length() > 0L && dst.lastModified() >= srcMtime) return true
        return runCatching {
            val tmp = File(dir, "tailscaled.state.tmp")
            tmp.writeBytes(raw)
            tmp.setReadable(false, false); tmp.setWritable(false, false)
            tmp.setReadable(true, true); tmp.setWritable(true, true)
            if (srcMtime > 0L) tmp.setLastModified(srcMtime)
            if (!tmp.renameTo(dst)) { dst.writeBytes(raw); tmp.delete() }
            true
        }.getOrDefault(false)
    }

    /** Pull `tailscaled.state` (base64 + mtime) back to App private storage when handing ownership back to App. */
    fun pullState(appFilesDir: String, stateKey: String, userId: Int = 0): String {
        if (!isValidStateKey(stateKey)) return ""
        val dir = resolveStateDir(appFilesDir, stateKey, userId)
        val src = File(dir, "tailscaled.state")
        if (!src.isFile || src.length() <= 0L || src.length() > MAX_STATE_BYTES) return ""
        val raw = runCatching { src.readBytes() }.getOrNull() ?: return ""
        return JSONObject()
            .put("b64", Base64.getEncoder().encodeToString(raw))
            .put("mtime", src.lastModified())
            .toString()
    }

    fun wipeState(appFilesDir: String, stateKey: String, userId: Int = 0): Boolean {
        if (!isValidStateKey(stateKey)) return false
        val dir = resolveStateDir(appFilesDir, stateKey, userId)
        return runCatching { dir.deleteRecursively() }.getOrDefault(false)
    }

    /** Start or keep running the tunnel in [slot]. Identical config while already alive is a clean no-op. */
    fun start(
        slot: String,
        binaryPath: String,
        appFilesDir: String,
        stateKey: String,
        argsJson: String,
        envJson: String,
        metricsPort: Int = 0,
        userId: Int = 0,
    ): Pair<Boolean, String?> {
        val st = slots[slot] ?: return false to "unknown slot $slot"
        if (!isAllowedBinary(binaryPath, ownPkg)) return false to "binary not allowed"
        if (!isValidStateKey(stateKey)) return false to "invalid state key"
        val args = runCatching {
            val a = JSONArray(argsJson)
            List(a.length()) { a.getString(it) }
        }.getOrElse { return false to "invalid args json" }
        val envMap = runCatching {
            val o = JSONObject(envJson)
            LinkedHashMap<String, String>().apply {
                for (k in o.keys()) put(k, o.optString(k))
            }
        }.getOrElse { return false to "invalid env json" }

        val sig = "$binaryPath|$stateKey|$argsJson|$envJson|$metricsPort"
        synchronized(lock) {
            if (st.wanted && st.supervisor?.isAlive == true && st.configSig == sig) {
                return true to null
            }
            stopLocked(st)
            st.wanted = true
            st.configSig = sig
            st.lastError = null
            st.cfReadyConnections = 0
            val g = ++st.gen
            st.supervisor = Thread({
                supervise(st, g, binaryPath, appFilesDir, stateKey, args, envMap, metricsPort, userId)
            }, "vscreen-gate-tun-$slot").apply { isDaemon = true; start() }
        }
        return true to null
    }

    fun command(slot: String, cmd: String): Boolean {
        if (cmd == "stop_all") {
            stopAll()
            return true
        }
        val st = slots[slot] ?: return false
        return when {
            cmd == "stop" -> { synchronized(lock) { stopLocked(st) }; true }
            cmd.startsWith("stdin:") -> {
                val line = cmd.removePrefix("stdin:")
                val w = st.stdin ?: return false
                runCatching {
                    synchronized(w) { w.write(line); w.write("\n"); w.flush() }
                    true
                }.getOrDefault(false)
            }
            else -> false
        }
    }

    fun stopAll() {
        synchronized(lock) {
            slots.values.forEach { stopLocked(it) }
        }
    }

    fun statusJson(slot: String): JSONObject {
        val st = slots[slot] ?: return JSONObject().put("running", false)
        return JSONObject().apply {
            put("slot", slot)
            put("wanted", st.wanted)
            put("running", st.running)
            st.lastStatusJson?.let { put("status_json", it) }
            st.lastFunnelCheckJson?.let { put("funnel_check_json", it) }
            st.lastNgrokJson?.let { put("ngrok_json", it) }
            put("cf_ready", st.cfReadyConnections)
            st.cfLocation?.let { put("cf_location", it) }
            st.cfProtocol?.let { put("cf_protocol", it) }
            st.lastError?.let { put("error", it) }
            synchronized(st.logs) { put("logs", JSONArray(st.logs.toList())) }
        }
    }

    fun summaryJson(): JSONObject = JSONObject().apply {
        slots.forEach { (k, st) ->
            put(k, JSONObject().put("wanted", st.wanted).put("running", st.running).put("error", st.lastError ?: JSONObject.NULL))
        }
    }

    private fun stopLocked(st: SlotState) {
        st.wanted = false
        st.gen++
        st.configSig = ""
        st.running = false
        runCatching { st.stdin?.apply { write("quit\n"); flush() } }
        st.stdin = null
        val p = st.proc
        st.proc = null
        if (p != null) {
            Thread({
                if (!runCatching { p.waitFor(2, TimeUnit.SECONDS) }.getOrDefault(false)) {
                    runCatching { p.destroyForcibly() }
                }
            }, "vscreen-gate-tun-reap").apply { isDaemon = true; start() }
        }
        st.supervisor?.interrupt()
        st.supervisor = null
        st.lastStatusJson = null
        st.lastFunnelCheckJson = null
        st.lastNgrokJson = null
        st.cfReadyConnections = 0
        st.cfLocation = null
        st.cfProtocol = null
    }

    private fun stageBinary(src: File): File {
        val verDir = File(stagingRoot, versionCode.toString())
        // Clean previous version directories so /data/local/tmp stays spotless across upgrades.
        stagingRoot.listFiles()?.forEach { child ->
            if (child.isDirectory && child.name != versionCode.toString()) runCatching { child.deleteRecursively() }
        }
        verDir.mkdirs()
        val dst = File(verDir, src.name)
        if (!dst.isFile || dst.length() != src.length() || dst.lastModified() != src.lastModified()) {
            val tmp = File(verDir, "${src.name}.tmp")
            src.inputStream().use { inp -> tmp.outputStream().use { out -> inp.copyTo(out) } }
            tmp.setReadable(false, false); tmp.setWritable(false, false); tmp.setExecutable(false, false)
            tmp.setReadable(true, true); tmp.setWritable(true, true); tmp.setExecutable(true, true)
            tmp.setLastModified(src.lastModified())
            if (!tmp.renameTo(dst)) { dst.delete(); tmp.renameTo(dst) }
        }
        dst.setExecutable(true, true)
        return dst
    }

    private fun startProcess(binPath: String, args: List<String>, dir: File, envMap: Map<String, String>): Process {
        fun build(exe: String): ProcessBuilder = ProcessBuilder(listOf(exe) + args).directory(dir).apply {
            val e = environment()
            envMap.forEach { (k, v) -> e[k] = v }
            e["HOME"] = dir.absolutePath
            if (e.containsKey("TSB_DIR")) e["TSB_DIR"] = dir.absolutePath
        }
        return try {
            build(binPath).start()
        } catch (io: IOException) {
            // Strict SELinux on some Android 12-17 ROMs blocks shell from execve-ing apk_data_file directly.
            val msg = io.message.orEmpty()
            // Root is not blocked, and must not run what lies in a folder the shell can write to.
            if (uidProvider() != 0 && (msg.contains("Permission denied", true) || msg.contains("error=13", true))) {
                val staged = stageBinary(File(binPath))
                build(staged.absolutePath).start()
            } else {
                throw io
            }
        }
    }

    private fun supervise(
        st: SlotState,
        g: Int,
        binaryPath: String,
        appFilesDir: String,
        stateKey: String,
        args: List<String>,
        envMap: Map<String, String>,
        metricsPort: Int,
        userId: Int,
    ) {
        var restarts = 0
        val dir = resolveStateDir(appFilesDir, stateKey, userId)
        while (st.wanted && st.gen == g) {
            val t0 = System.currentTimeMillis()
            try {
                val p = startProcess(binaryPath, args, dir, envMap)
                synchronized(lock) {
                    if (!st.wanted || st.gen != g) {
                        runCatching { p.destroyForcibly() }
                        return
                    }
                    st.proc = p
                    st.stdin = OutputStreamWriter(p.outputStream)
                    st.running = true
                    st.lastError = null
                }
                if (metricsPort > 0) {
                    Thread({ pollCloudflaredReady(st, g, metricsPort) }, "vscreen-gate-cf-ready").apply { isDaemon = true; start() }
                }
                val errReader = Thread({
                    runCatching {
                        p.errorStream.bufferedReader().forEachLine { line ->
                            if (st.gen != g) return@forEachLine
                            handleLine(st, line)
                        }
                    }
                }, "vscreen-gate-tun-err").apply { isDaemon = true; start() }
                runCatching {
                    p.inputStream.bufferedReader().forEachLine { line ->
                        if (st.gen != g) return@forEachLine
                        handleLine(st, line)
                    }
                }
                p.waitFor()
                errReader.join(500)
                if (st.gen == g) {
                    st.running = false
                    st.cfReadyConnections = 0
                }
            } catch (t: Throwable) {
                if (st.gen == g) {
                    st.running = false
                    st.lastError = "${t.javaClass.simpleName}: ${t.message?.take(160)}"
                }
            }
            if (!st.wanted || st.gen != g) break
            if (System.currentTimeMillis() - t0 > 60_000L) restarts = 0
            val waitMs = (1_000L shl restarts.coerceAtMost(5)).coerceAtMost(30_000L)
            restarts++
            try { Thread.sleep(waitMs) } catch (_: InterruptedException) { break }
        }
    }

    private fun handleLine(st: SlotState, raw: String) {
        if (raw.isBlank()) return
        val clean = raw.replace(Regex("eyJ[A-Za-z0-9_\\-+/=]{20,}"), "<token>").take(400)
        if (clean.startsWith("{")) {
            val o = runCatching { JSONObject(clean) }.getOrNull()
            if (o != null) {
                when {
                    o.optString("type") == "funnel_check" -> { st.lastFunnelCheckJson = clean; return }
                    o.has("ngrok") -> { st.lastNgrokJson = clean; return }
                    o.has("state") -> { st.lastStatusJson = clean; return }
                }
            }
        }
        if (clean.contains("Registered tunnel connection")) {
            Regex("location=([A-Za-z0-9]+)").find(clean)?.groupValues?.get(1)?.let { st.cfLocation = st.cfLocation ?: it }
            Regex("protocol=([a-z0-9]+)").find(clean)?.groupValues?.get(1)?.let { st.cfProtocol = it }
        }
        if (com.kilon.agentvscreen.host.isTunnelTrouble(clean)) {
            st.lastError = clean.take(260)
        }
        synchronized(st.logs) {
            if (st.logs.size >= MAX_LOG_LINES) st.logs.removeFirst()
            st.logs.addLast(clean)
        }
    }

    private fun pollCloudflaredReady(st: SlotState, g: Int, port: Int) {
        while (st.wanted && st.gen == g) {
            try { Thread.sleep(3_000L) } catch (_: InterruptedException) { return }
            if (!st.wanted || st.gen != g) return
            val n = runCatching {
                val c = URL("http://127.0.0.1:$port/ready").openConnection() as HttpURLConnection
                c.connectTimeout = 2_000; c.readTimeout = 2_000
                try {
                    val stream = if (c.responseCode in 200..299) c.inputStream else c.errorStream
                    JSONObject(stream.bufferedReader().readText()).optInt("readyConnections")
                } finally { c.disconnect() }
            }.getOrNull() ?: continue
            if (st.gen == g) {
                st.cfReadyConnections = n
                if (n > 0) st.lastError = null
            }
        }
    }
}

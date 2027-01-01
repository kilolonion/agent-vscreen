package com.kilon.agentvscreen.core

import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.tr

/**
 * Which app is meant, down to the copy. A phone's dual-app feature installs the same package once more for a user of its
 * own (#165: 999 on Xiaomi), with its own data, tasks and account. Everywhere in this app an app is named by one string:
 * the package, and for such a copy `package@user`. The two are different apps wherever it matters who has the screen, what
 * is open and what is taken over; what belongs to the program itself (notes, orientation, the user's rule) goes by [pkg].
 *
 * The system knows packages and users, not this string: it is made where the task list is read, and taken apart where a
 * command is built.
 */
object AppId {
    /** The user this app runs as: its apps carry no mark. */
    val ownUser: Int = runCatching { android.os.Process.myUid() / 100_000 }.getOrDefault(0)

    fun of(pkg: String, user: Int): String = if (user < 0 || user == ownUser) pkg else "$pkg@$user"
    fun pkg(id: String): String = id.substringBefore('@')
    /** Null: the user's own copy. */
    fun user(id: String): Int? = id.substringAfter('@', "").toIntOrNull()
    fun isValid(id: String): Boolean = PackageNames.isValid(pkg(id)) && ('@' !in id || user(id).let { it != null && it > 0 && id == "${pkg(id)}@$it" })

    /** `pkg/.Page` of a task, with the copy it belongs to. */
    fun mark(component: String?, user: Int): String? = component?.let { of(it.substringBefore('/'), user) + if ('/' in it) "/" + it.substringAfter('/') else "" }
    /** The same as the system names it. */
    fun component(marked: String): String = pkg(marked.substringBefore('/')) + if ('/' in marked) "/" + marked.substringAfter('/') else ""

    /** Arguments that make `am` mean this copy. */
    fun userArgs(id: String): Array<String> = user(id)?.let { arrayOf("--user", it.toString()) } ?: emptyArray()

    /** [name] of the program, told apart for a copy. */
    fun named(name: String, id: String): String = if (user(id) == null) name else tr(S.app_id_dual, name)

    /**
     * The users that hold dual apps and are running, from `cmd user list -v` (or `pm list users`, which has no types). A work
     * profile, a second space, a secure folder and a private space are users too, and nobody's business. The system says what
     * a user is in up to three ways, and they are asked from the clearest to the vaguest:
     *  1. by name: Android's clone profile, or a maker's flag for it;
     *  2. by number: a maker that keeps one for its dual apps takes it far above those Android hands out (10, 11, …). A full
     *     user has to carry a maker's mark as well (Honor, ColorOS), or it is somebody's own space;
     *  3. by Huawei's mark alone, on a user that is neither a profile nor a full one (EMUI on Android 7 used number 10).
     * The bits alone prove nothing: the same one is a dual app at Huawei and OPPO, and a container's encryption at Samsung.
     */
    internal fun dualUsers(out: String): List<Int> = out.lineSequence().mapNotNull { l ->
        // The name between the number and the rest is free text: what follows it is read from the end.
        val brief = Regex("UserInfo\\{(\\d+):.*:([0-9a-fA-F]+)\\}( running)?").find(l)?.groupValues
        val id = (brief?.get(1) ?: Regex("\\bid=(\\d+)").find(l)?.groupValues?.get(1))?.toIntOrNull() ?: return@mapNotNull null
        fun last(re: String) = Regex(re).findAll(l).lastOrNull()?.groupValues?.get(1)
        val type = if (brief == null) last("\\btype=([\\w.]+)").orEmpty().removePrefix("android.os.usertype.") else ""
        val flags = if (brief == null) last("\\bflags=([0-9A-Za-z_|]+)").orEmpty().split('|') else listOf(brief[2])
        val bits = flags.fold(0L) { b, n -> b or (BITS[n] ?: n.toLongOrNull(16) ?: 0L) }
        val running = if (brief != null) brief[3].isNotEmpty() else "(running)" in l.substringAfterLast("flags=")
        val othersOwn = last("\\(parentId=(\\d+)\\)")?.toIntOrNull()?.let { it != ownUser } == true || "(profile-owner)" in l
        val other = othersOwn || bits and (GUEST or ASIDE) != 0L || type.substringAfter('.') in NOT_DUAL
        id.takeIf {
            it != ownUser && running && !other && (type == "profile.CLONE" || flags.any(DUAL_FLAGS::contains) ||
                it in MAKER_USERS && (bits and FULL == 0L && !type.startsWith("full.") || bits and MARKS != 0L) ||
                bits and CLONED != 0L && bits and (FULL or PROFILE or MANAGED) == 0L)
        }
    }.distinct().toList()

    /** Kept for dual apps by: Samsung 95–99 and LG 97; Huawei, Honor; Motorola (one user for each further copy); Xiaomi, OPPO, OnePlus, vivo, Meizu and others; Asus. */
    private val MAKER_USERS = (95..99) + 128 + (900..904) + 999 + 2357
    private val DUAL_FLAGS = setOf("CLONED_PROFILE", "DUALAPP_PROFILE", "XSPACE_PROFILE", "MULTI_APP")
    private val NOT_DUAL = setOf("PRIVATE", "GUEST", "DEMO", "SYSTEM", "HEADLESS")

    // UserInfo's flags; the last three are the makers'.
    private const val GUEST = 0x4L
    private const val MANAGED = 0x20L
    /** Disabled or paused: nothing in it starts. */
    private const val ASIDE = 0x40L or 0x80L
    private const val FULL = 0x400L
    private const val PROFILE = 0x1000L
    private const val CLONED = 0x4000000L
    private const val MARKS = CLONED or 0x800000L or 0x20000000L
    private val BITS = mapOf("GUEST" to GUEST, "MANAGED_PROFILE" to MANAGED, "DISABLED" to 0x40L, "QUIET_MODE" to 0x80L, "FULL" to FULL, "PROFILE" to PROFILE)

    /**
     * Whether [id] is the user's own copy or a dual app there is. Another user's app is not to be started or stopped by its
     * name. Wider than [copies]: an app that came with the phone can have a copy too, but so does what the copies need to run.
     */
    fun known(id: String): Boolean = user(id) == null || id in read().all

    /** [whole]: every question was answered. */
    internal class Found(val shown: List<String>, val all: Set<String>, val whole: Boolean, val at: Long = Clock.monoMs())
    @Volatile private var found: Found? = null

    /** Every dual app to be listed. */
    fun copies(): List<String> = read().shown

    /** Asks the system, at most once a minute; nothing without the privileged connection. Off the main thread. */
    private fun read(): Found = found?.takeIf { Clock.monoMs() - it.at < 60_000L }
        ?: if (com.kilon.agentvscreen.host.Privileged.isReady()) ask().also { if (it.whole) found = it } else Found(emptyList(), emptySet(), false)

    /** A user that may not be looked at just has nothing to show. */
    internal fun ask(): Found {
        var whole = true
        fun sh(vararg argv: String) = runCatching { VScreenShell.run(arrayOf(*argv), 6_000L) }.getOrElse { whole = false; null }
        val users = sh("cmd", "user", "list", "-v")?.takeIf { it.exitCode == 0 && "id=" in it.stdout }
            ?: sh("pm", "list", "users")?.also { if (it.exitCode != 0) whole = false }
        fun packages(user: Int, vararg only: String) = PlayAudio.parsePackages(sh("pm", "list", "packages", *only, "--user", user.toString())?.stdout.orEmpty()).map { of(it.first, user) }
        val dual = dualUsers(users?.stdout.orEmpty())
        return Found(dual.flatMap { packages(it, "-3") }, dual.flatMap { packages(it) }.toSet(), whole)
    }

    internal fun resetForTest() { found = null }
    internal fun copiesForTest(vararg ids: String) { found = Found(ids.toList(), ids.toSet(), true) }
}

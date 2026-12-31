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
    /** The users of dual apps by maker: Xiaomi, OPPO, OnePlus, vivo; Huawei and Honor; Samsung. */
    private val DUAL_USERS = setOf(999, 128, 95)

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
     * The users that hold dual apps, from `cmd user list -v` (or `pm list users`). A work profile, a second space, a secure
     * folder and Android's private space are users too, and nobody's business: only what is known to be a dual-app user counts,
     * and a number a maker uses for that says nothing where the system calls the user something else.
     */
    internal fun dualUsers(out: String): List<Int> = out.lineSequence().mapNotNull { l ->
        val id = (Regex("\\bid=(\\d+)").find(l) ?: Regex("UserInfo\\{(\\d+):").find(l))?.groupValues?.get(1)?.toIntOrNull() ?: return@mapNotNull null
        val type = Regex("\\btype=([\\w.]+)").find(l)?.groupValues?.get(1)
        val full = Regex("UserInfo\\{.*:([0-9a-fA-F]+)\\}").find(l)?.groupValues?.get(1)?.toLongOrNull(16)?.let { it and FLAG_FULL != 0L } == true
        val dual = if (type != null) type.endsWith("profile.CLONE") || id in DUAL_USERS && "profile." in type && !type.endsWith("PRIVATE") else id in DUAL_USERS && !full
        id.takeIf { it != ownUser && "running" in l && dual }
    }.distinct().toList()

    /** UserInfo.FLAG_FULL: somebody's own space, not a profile beside it. */
    private const val FLAG_FULL = 0x400L

    /** Whether [id] is the user's own copy or a dual app there is. Another user's app is not to be started or stopped by its name. */
    fun known(id: String): Boolean = user(id) == null || id in copies()

    @Volatile private var read: Pair<Long, List<String>>? = null

    /** Every dual app there is. Asks the system, at most once a minute; nothing without the privileged connection. Off the main thread. */
    fun copies(): List<String> {
        read?.takeIf { Clock.monoMs() - it.first < 60_000L }?.let { return it.second }
        if (!com.kilon.agentvscreen.host.Privileged.isReady()) return emptyList()
        val list = runCatching {
            val users = VScreenShell.run(arrayOf("cmd", "user", "list", "-v"), 4_000L).takeIf { it.exitCode == 0 && "id=" in it.stdout }
                ?: VScreenShell.run(arrayOf("pm", "list", "users"), 4_000L)
            dualUsers(users.stdout).flatMap { u ->
                PlayAudio.parsePackages(VScreenShell.run(arrayOf("pm", "list", "packages", "-3", "--user", u.toString()), 6_000L).stdout).map { of(it.first, u) }
            }
        }.getOrElse { return emptyList() }
        read = Clock.monoMs() to list
        return list
    }

    internal fun resetForTest() { read = null }
    internal fun copiesForTest(vararg ids: String) { read = Clock.monoMs() to ids.toList() }
}

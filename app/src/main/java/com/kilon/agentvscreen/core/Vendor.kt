package com.kilon.agentvscreen.core

import android.content.Context
import com.kilon.agentvscreen.S
import com.kilon.agentvscreen.tr

/**
 * 1.2: everything that depends on who made the phone sits behind this one interface (before, `when (vendor)` blocks
 * were spread over the shell, the power and the downscale code). A new maker is one more object here; the rest of the
 * app asks [Vendor.current] and never looks at the brand itself.
 */
internal interface Vendor {
    /** Where the user turns off the system's resolution downscaling. */
    fun downscaleHint(): String = tr(S.vendor_in_settings_display_set_the)
    /** Things that commonly break background operation on this maker's system, for status. */
    fun hints(): List<String> = emptyList()
    /**
     * What turns off this maker's limit on adb when Shizuku says "adb permission limited" (Shizuku's own setup guide:
     * shizuku.rikka.app/guide/setup). Under that limit Shizuku cannot grant any app, so its "Allow" never shows.
     */
    fun adbLimitedFix(): String = tr(S.vendor_in_developer_options_find_the)
    /** The system property that names this maker's OS version. */
    fun osName(prop: (String) -> String): String = ""
    /**
     * 2.0.4: under "Keep on during tasks" the background screen can show black while the main screen is lit (reported
     * on a Samsung phone; "Wake when needed" fixed it). Settings then recommends "Wake when needed" instead.
     */
    val keepOnMayBlank: Boolean get() = false
    /**
     * 2.1.1-beta8 (#160): whether [pkg] may open another page while the phone's own screen is off; null on systems
     * without such a rule. See [DarkPages].
     */
    fun darkPages(ctx: Context, pkg: String): DarkPages? = null

    /**
     * vivo's own activity firewall (FuntouchOS / OriginOS; seen on a V2352A with OriginOS 6) refuses every page an app
     * opens while the phone is not interactive, unless the user allowed that app "后台弹出界面" (show pages from the background). It does not ask
     * whether the app is in use on another display, and the app is not told: the touch arrives, lists scroll, and only
     * what should open a page does nothing. Apps started by the shell are not covered by it, so `launch` works.
     */
    enum class DarkPages(val key: String) { ALLOWED("allowed"), REFUSED("refused"), UNKNOWN("unknown") }

    /** Phone maker and system. */
    data class Device(val vendor: String, val brand: String, val model: String, val os: String, val sdk: Int)

    private object Generic : Vendor

    private object Vivo : Vendor {
        override fun osName(prop: (String) -> String) = prop("ro.vivo.os.build.display.id").ifEmpty { "OriginOS/FuntouchOS " + prop("ro.vivo.os.version") }
        override fun downscaleHint() = tr(S.vendor_vivo_iqoo_settings_display_and)
        override fun hints() = listOf(
            tr(S.vendor_if_taps_do_nothing_or),
            tr(S.vendor_i_manager_app_manager_permissions),
            tr(S.vendor_after_a_long_lock_originos),
            tr(S.vendor_iqoo_e_sports_mode_game),
        )

        /**
         * One row per app the system decided about, `currentstate` 0 = allowed. No row, or no answer: not known. On
         * OriginOS 6 this app gets no answer about others and the shell does (V2352A), so it is asked again as the shell.
         */
        override fun darkPages(ctx: Context, pkg: String): DarkPages {
            state(runCatching {
                ctx.contentResolver.query(VIVO_BACKGROUND_PAGES, arrayOf("currentstate"), "pkgname = ?", arrayOf(pkg), null)?.use { c ->
                    val col = c.getColumnIndex("currentstate")
                    if (col < 0 || !c.moveToFirst()) null else c.getInt(col)
                }
            }.getOrNull())?.let { return it }
            // A command takes a good part of a second, and a stretch of steps asks at each of them.
            val now = android.os.SystemClock.elapsedRealtime()
            synchronized(shellSaid) { shellSaid[pkg]?.takeIf { now - it.first < SHELL_SAID_MS }?.let { return it.second } }
            val said = if (!PackageNames.isValid(pkg)) "" else runCatching { VScreenShell.run(vivoBackgroundPagesArgv(pkg), 4_000L).combined }.getOrDefault("")
            val v = state(Regex("currentstate=(\\d+)").find(said)?.groupValues?.get(1)?.toIntOrNull()) ?: DarkPages.UNKNOWN
            if (v == DarkPages.UNKNOWN) com.kilon.agentvscreen.host.AppLogger.info("Vendor", "background pages of $pkg: ${said.trim().take(160)}")
            synchronized(shellSaid) { shellSaid[pkg] = now to v }
            return v
        }

        private fun state(v: Int?): DarkPages? = when (v) { null -> null; 0 -> DarkPages.ALLOWED; else -> DarkPages.REFUSED }
        private val shellSaid = HashMap<String, Pair<Long, DarkPages>>()
        private const val SHELL_SAID_MS = 15_000L
    }

    private object Honor : Vendor {
        override fun osName(prop: (String) -> String) = prop("ro.build.version.magic").ifEmpty { prop("ro.build.version.emui") }
        override fun downscaleHint() = tr(S.vendor_honor_huawei_settings_display_and)
        override fun hints() = listOf(tr(S.vendor_settings_apps_services_app_launch))
    }

    private object Xiaomi : Vendor {
        override fun osName(prop: (String) -> String) = prop("ro.mi.os.version.name").ifEmpty { "MIUI " + prop("ro.miui.ui.version.name") }
        override fun adbLimitedFix() = tr(S.vendor_xiaomi_poco_in_developer_options)
        override fun downscaleHint() = tr(S.vendor_xiaomi_settings_display_screen_resolutio)
        override fun hints() = listOf(tr(S.vendor_turn_on_usb_debugging_security))
    }

    private object Oppo : Vendor {
        override fun osName(prop: (String) -> String) = prop("ro.build.version.oplusrom").ifEmpty { prop("ro.build.version.opporom") }
        override fun downscaleHint() = tr(S.vendor_oppo_oneplus_settings_display_and)
        override fun adbLimitedFix() = tr(S.vendor_oppo_oneplus_realme_coloros_switch)
        override fun hints() = listOf(
            tr(S.vendor_if_shizuku_says_adb_permission),
            tr(S.vendor_settings_battery_app_battery_management),
        )
    }

    /**
     * 2.0.4: Samsung had no layer of its own, so a report from a Galaxy phone (black background screen) carried no
     * One UI version. Adds the version, and the "Keep on during tasks" black-screen hint ([keepOnMayBlank]).
     */
    private object Samsung : Vendor {
        override fun osName(prop: (String) -> String) = oneUiName(prop("ro.build.version.oneui"))
        override fun hints() = listOf(tr(S.vendor_samsung_keep_on_may_black))
        override val keepOnMayBlank: Boolean get() = true
    }

    companion object {
        private const val VIVO_TABLE = "content://com.vivo.permissionmanager.provider.permission/start_bg_activity"
        internal val VIVO_BACKGROUND_PAGES: android.net.Uri by lazy { android.net.Uri.parse(VIVO_TABLE) }
        internal fun vivoBackgroundPagesArgv(pkg: String): Array<String> {
            PackageNames.requireValid(pkg)
            return arrayOf("content", "query", "--uri", VIVO_TABLE, "--projection", "currentstate", "--where", "pkgname='$pkg'")
        }

        /**
         * `ro.build.version.oneui` as a name (pure, unit-tested): "60101" -> "One UI 6.1.1", "70000" -> "One UI 7.0".
         * Anything that is not that five-digit code is shown as it is; empty stays empty.
         */
        fun oneUiName(raw: String?): String {
            val v = (raw ?: "").trim()
            if (v.isEmpty()) return ""
            val n = v.toIntOrNull()
            if (n == null || v.length != 5) return "One UI $v"
            val major = n / 10000; val minor = n / 100 % 100; val patch = n % 100
            return "One UI $major.$minor" + if (patch != 0) ".$patch" else ""
        }

        /** Maker key from the build fields (pure, unit-tested). */
        fun keyOf(manufacturer: String?, brand: String?): String {
            val m = (manufacturer ?: "").lowercase(); val b = (brand ?: "").lowercase()
            return when {
                m.contains("vivo") || b.contains("vivo") || b.contains("iqoo") -> "vivo"
                m.contains("honor") || b.contains("honor") -> "honor"
                m.contains("huawei") -> "huawei"
                m.contains("xiaomi") || b.contains("redmi") || b.contains("poco") -> "xiaomi"
                m.contains("oppo") || b.contains("oneplus") || b.contains("realme") -> "oppo"
                m.contains("samsung") || b.contains("samsung") -> "samsung"
                else -> m.ifEmpty { "unknown" }
            }
        }

        fun of(key: String): Vendor = when (key) { "vivo" -> Vivo; "honor", "huawei" -> Honor; "xiaomi" -> Xiaomi; "oppo" -> Oppo; "samsung" -> Samsung; else -> Generic }

        @Volatile private var cached: Device? = null

        val device: Device get() = cached ?: run {
            fun prop(k: String) = runCatching { VScreenShell.run(arrayOf("getprop", k), 3_000L).combined.trim() }.getOrDefault("")
            val key = keyOf(android.os.Build.MANUFACTURER, android.os.Build.BRAND)
            Device(key, android.os.Build.BRAND ?: "", android.os.Build.MODEL ?: "", of(key).osName(::prop).trim(), android.os.Build.VERSION.SDK_INT).also { cached = it }
        }

        val current: Vendor get() = of(device.vendor)

        /** [darkPages] on this phone, from the build fields only. */
        fun darkPagesHere(ctx: Context, pkg: String): DarkPages? =
            of(keyOf(android.os.Build.MANUFACTURER, android.os.Build.BRAND)).darkPages(ctx, AppId.pkg(pkg))

        /** [keepOnMayBlank] for this phone from the build fields only (no shell call, safe on the main thread). */
        fun keepOnMayBlankHere(): Boolean = of(keyOf(android.os.Build.MANUFACTURER, android.os.Build.BRAND)).keepOnMayBlank
    }
}

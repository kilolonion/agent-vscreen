package com.kilon.agentvscreen.host

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import com.kilon.agentvscreen.BuildConfig
import com.kilon.agentvscreen.core.RootMain
import com.kilon.agentvscreen.core.ShellLauncher
import com.kilon.agentvscreen.core.VScreenDisplayService
import com.kilon.agentvscreen.core.VScreenRemoteDisplay

/**
 * 1.4.2-beta3 [root way in]: where the root-started screen service ([RootMain]) hands its binder to the app.
 *
 * Exported because the shell / root reach it through the system's external provider access, which only sees exported
 * providers. Legacy delivery accepts root and shell app IDs from any user. The fallback requires this user's shell.
 */
class RootLink : ContentProvider() {
    private val client = Binder()

    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val caller = Binder.getCallingUid()
        if (!RootMain.isRootOrShell(caller)) throw SecurityException("uid $caller may not call this")
        if (method != RootMain.METHOD || extras == null) return null
        val b = extras.getBinder(RootMain.KEY_BINDER) ?: return null
        val protocol = extras.getInt(RootMain.KEY_PROTOCOL, 0)
        if (!extras.containsKey(RootMain.KEY_LAUNCH) && !extras.containsKey(RootMain.KEY_REQUEST)) {
            RootBackend.onBinder(b, caller, protocol)
            return Bundle()
        }
        val reply = Bundle().apply { putBoolean(RootMain.KEY_ACCEPTED, false) }
        if (extras.getString(RootMain.KEY_LAUNCH) != RootMain.SHELL || !ShellLauncher.isSameUserShell(caller) ||
            extras.getInt(RootMain.KEY_APP_UID, -1) != android.os.Process.myUid() ||
            extras.getInt(RootMain.KEY_VERSION, -1) != BuildConfig.VERSION_CODE ||
            protocol != VScreenDisplayService.PROTOCOL) return reply
        val request = extras.getString(RootMain.KEY_REQUEST) ?: return reply
        val token = Binder.clearCallingIdentity()
        try {
            val persistent = context?.checkSelfPermission(ShizukuBackend.PERMISSION_API_V23) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
            val server = VScreenRemoteDisplay.acceptShell(caller, request, b) ?: return reply
            reply.putBinder(RootMain.KEY_SERVER, server)
            if (!persistent) reply.putBinder(RootMain.KEY_CLIENT, client)
            reply.putBoolean(RootMain.KEY_ACCEPTED, true)
            return reply
        } finally { Binder.restoreCallingIdentity(token) }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}

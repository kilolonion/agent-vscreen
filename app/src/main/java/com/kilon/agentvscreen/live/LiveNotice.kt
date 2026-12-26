package com.kilon.agentvscreen.live

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.kilon.agentvscreen.R
import com.kilon.agentvscreen.host.quiet
import com.kilon.agentvscreen.ui.MainActivity

/** The answer to a task the user gave and walked away from. */
internal object LiveNotice {
    private const val CHANNEL = "agent_vscreen_live"
    private const val ID = 7390

    fun answer(ctx: Context, title: String, task: String, text: String) = quiet("live-notice") {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return@quiet
        if (nm.getNotificationChannel(CHANNEL) == null) nm.createNotificationChannel(NotificationChannel(CHANNEL, title, NotificationManager.IMPORTANCE_DEFAULT))
        val open = Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_PAGE, "LIVE").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        nm.notify(ID, NotificationCompat.Builder(ctx, CHANNEL).setSmallIcon(R.drawable.ic_stat).setAutoCancel(true).setOnlyAlertOnce(false)
            .setContentTitle(task.take(60)).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text)).setSubText(title)
            .setContentIntent(PendingIntent.getActivity(ctx, ID, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build())
    }

    fun cancel(ctx: Context) = quiet("live-notice") { ctx.getSystemService(NotificationManager::class.java)?.cancel(ID) }
}

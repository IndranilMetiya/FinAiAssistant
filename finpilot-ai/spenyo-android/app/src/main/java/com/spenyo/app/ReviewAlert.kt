package com.spenyo.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit

/** Tells the user that bank SMS brought payments to review. It says only how many, because others may see the screen. */
object ReviewAlert {
    /** Opens the app on the Review page. */
    const val REVIEW = "com.spenyo.app.REVIEW"
    private const val CHANNEL = "review"
    private const val ID = 1
    /** What the switch in Settings shows. */
    var on by mutableStateOf(false)
        private set
    /** Nobody needs a notification about what is already on the screen. */
    @Volatile var appOpen = false

    private fun settings(context: Context) = context.getSharedPreferences("sms", Context.MODE_PRIVATE)
    private fun manager(context: Context) = context.getSystemService(NotificationManager::class.java)
    /** The user can block notifications in the phone's settings at any time. */
    fun allowed(context: Context) = manager(context).let { it.areNotificationsEnabled() && it.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE }
    private fun wanted(context: Context) = settings(context).getBoolean("notify", true) && allowed(context)

    fun refresh(context: Context) { on = wanted(context) }

    fun turn(context: Context, to: Boolean) {
        settings(context).edit(commit = true) { putBoolean("notify", to) }
        if (!to) clear(context)
        refresh(context)
    }

    fun clear(context: Context) = manager(context).cancel(ID)

    fun show(context: Context, waiting: Int) {
        if (appOpen || waiting <= 0 || !wanted(context)) return
        manager(context).createNotificationChannel(NotificationChannel(CHANNEL, "Payments to review", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java).setAction(REVIEW), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        manager(context).notify(
            ID,
            Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_review_alert).setColor(context.getColor(R.color.brand))
                .setContentTitle("${plural(waiting, "payment")} to review").setContentText("Found in your bank SMS. Tap to check.")
                .setContentIntent(open).setAutoCancel(true).setOnlyAlertOnce(true).setVisibility(Notification.VISIBILITY_PUBLIC).build(),
        )
    }
}

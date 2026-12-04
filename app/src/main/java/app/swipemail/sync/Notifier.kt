package app.swipemail.sync

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.swipemail.MainActivity
import app.swipemail.R
import app.swipemail.data.Account
import app.swipemail.data.AccountColors
import app.swipemail.mail.MailSummary

object Notifier {
    const val CHANNEL = "new_mail"
    const val EXTRA_KEY = "open_message_key"

    fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "New mail", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "A notification for each new email in your inboxes"
                }
            )
        }
    }

    fun canNotify(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    fun notify(ctx: Context, a: Account, msgs: List<MailSummary>) {
        if (msgs.isEmpty() || !canNotify(ctx)) return
        ensureChannel(ctx)
        val nm = NotificationManagerCompat.from(ctx)
        val color = AccountColors[a.colorIndex.mod(AccountColors.size)].toInt()
        val group = "mail_${a.id}"
        msgs.sortedBy { it.date }.takeLast(6).forEach { m ->
            val intent = Intent(ctx, MainActivity::class.java).apply {
                action = "app.swipemail.OPEN_" + m.key.hashCode()
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(EXTRA_KEY, m.key)
            }
            val pi = PendingIntent.getActivity(
                ctx, m.key.hashCode(), intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val n = NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_mail)
                .setColor(color)
                .setContentTitle(m.fromName)
                .setContentText(m.subject)
                .setStyle(NotificationCompat.BigTextStyle().bigText(m.subject))
                .setSubText(a.displayName)
                .setWhen(m.date?.time ?: System.currentTimeMillis())
                .setShowWhen(true)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .setGroup(group)
                .setCategory(NotificationCompat.CATEGORY_EMAIL)
                .build()
            nm.notify(m.key.hashCode(), n)
        }
        if (msgs.size > 1) {
            val summary = NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_mail)
                .setColor(color)
                .setContentTitle("${msgs.size} new emails")
                .setSubText(a.displayName)
                .setGroup(group)
                .setGroupSummary(true)
                .setAutoCancel(true)
                .build()
            nm.notify(group.hashCode(), summary)
        }
    }
}

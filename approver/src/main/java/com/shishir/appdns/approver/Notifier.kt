package com.shishir.appdns.approver

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput

/** Unlock-request notification with Approve / Custom minutes / Reject, answerable without opening the app. */
object Notifier {
    private const val CHANNEL = "requests"
    private const val CHANNEL_ALERTS = "phone_alerts"
    const val ACTION_DECIDE = "com.shishir.appdns.approver.DECIDE"
    const val EXTRA_ID = "id"
    const val EXTRA_SEC = "sec"
    const val SEC_CUSTOM = -2L
    const val SEC_RELEASE = -3L
    const val RI_KEY = "minutes"

    private fun ensureChannel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Unlock requests", NotificationManager.IMPORTANCE_HIGH)
                    .apply { description = "Someone asked you to approve an unlock" }
            )
        }
    }

    private fun ensureAlertChannel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ALERTS) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ALERTS, "Alerts about their phone", NotificationManager.IMPORTANCE_HIGH)
                    .apply { description = "Tampering or silence on the locked phone" }
            )
        }
    }

    private fun alertText(kind: String) = when (kind) {
        "silent" -> "AppDNS on their phone hasn't checked in for over 2 hours. The phone may be off or offline, or the app was stopped."
        "app_removed" -> "AppDNS on their phone appears to be uninstalled, or its data was cleared."
        "back_online" -> "AppDNS on their phone is checking in again."
        "accessibility_off" -> "AppDNS's accessibility access was turned off on their phone and could not be restored."
        "accessibility_restored" -> "They turned off AppDNS's accessibility access. It was switched back on automatically."
        "permission_revoked" -> "AppDNS's secure-settings permission was removed on their phone. Protection cannot work until it is granted again."
        "private_dns_changed" -> "They changed Private DNS by hand. AppDNS put it back."
        "adb_on" -> "USB or wireless debugging is on on their phone."
        "bad_codes" -> "Several wrong emergency codes were entered on their phone."
        "invalid_answer" -> "An invalid or forged approval was rejected on their phone."
        else -> "AppDNS reported something unusual on their phone."
    }

    /** Heads-up for a tamper / silence report. The text comes from a fixed list, never from the push itself. */
    @SuppressLint("MissingPermission")
    fun alert(ctx: Context, kind: String) {
        if (!canPost(ctx)) return
        ensureAlertChannel(ctx)
        val text = alertText(kind)
        val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(ctx, CHANNEL_ALERTS)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle("AppDNS alert")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(ctx).notify("alert:$kind".hashCode(), n)
    }

    private fun canPost(ctx: Context) =
        Build.VERSION.SDK_INT < 33 ||
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun decideIntent(ctx: Context, id: String, sec: Long, mutable: Boolean): PendingIntent {
        val i = Intent(ctx, DecisionReceiver::class.java)
            .setAction(ACTION_DECIDE)
            .setData(Uri.parse("decide://$id/$sec"))       // distinct data keeps the three PendingIntents apart
            .putExtra(EXTRA_ID, id)
            .putExtra(EXTRA_SEC, sec)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (mutable && Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else PendingIntent.FLAG_IMMUTABLE)
        return PendingIntent.getBroadcast(ctx, 0, i, flags)
    }

    @SuppressLint("MissingPermission")
    suspend fun showRequest(ctx: Context, id: String, hint: String? = null) {
        if (!canPost(ctx)) return
        val req = Approvals.fetch(ctx, id) ?: return
        ensureChannel(ctx)
        val who = when {
            req.isRelease -> "They asked you to REMOVE the lock completely. This ends your role as their partner."
            req.reason.isBlank() -> "Your partner asked to unlock AppDNS."
            else -> "Your partner asked to unlock AppDNS: ${req.reason}"
        }
        val text = if (hint == null) who else "$hint\n$who"
        val custom = NotificationCompat.Action.Builder(0, "Custom…", decideIntent(ctx, id, SEC_CUSTOM, true))
            .addRemoteInput(RemoteInput.Builder(RI_KEY).setLabel("Minutes (1–720)").build())
            .build()
        val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle(if (req.isRelease) "Request to remove the lock" else "Unlock request")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(open)
            .setTimeoutAfter(Approvals.VALID_MS)
        if (req.isRelease) {
            b.addAction(0, "Approve removal", decideIntent(ctx, id, SEC_RELEASE, false))
        } else {
            b.addAction(0, "Approve 30 min", decideIntent(ctx, id, 1800L, false))
            b.addAction(custom)
        }
        b.addAction(0, "Reject", decideIntent(ctx, id, 0L, false))
        val n = b.build()
        NotificationManagerCompat.from(ctx).notify(id.hashCode(), n)
    }

    /** Replaces the request notification with a short result line (also stops the reply spinner). */
    @SuppressLint("MissingPermission")
    fun done(ctx: Context, id: String, text: String) {
        if (!canPost(ctx)) return
        ensureChannel(ctx)
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle("Unlock request")
            .setContentText(text)
            .setTimeoutAfter(30_000L)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(ctx).notify(id.hashCode(), n)
    }
}

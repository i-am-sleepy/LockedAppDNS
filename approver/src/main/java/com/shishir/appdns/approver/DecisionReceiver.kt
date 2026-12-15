package com.shishir.appdns.approver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/** Handles the notification buttons. Nothing here opens the app. */
class DecisionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(Notifier.EXTRA_ID) ?: return
        var sec = intent.getLongExtra(Notifier.EXTRA_SEC, -1L)
        val app = context.applicationContext
        val pending = goAsync()

        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (sec == Notifier.SEC_CUSTOM) {
                    val minutes = RemoteInput.getResultsFromIntent(intent)
                        ?.getCharSequence(Notifier.RI_KEY)?.toString()?.trim()?.toLongOrNull()
                    if (minutes == null || minutes !in 1L..720L) {
                        Notifier.showRequest(app, id, hint = "Enter minutes from 1 to 720.")
                        return@launch
                    }
                    sec = minutes * 60L
                }
                if (sec == Notifier.SEC_RELEASE) {
                    withTimeout(15_000) { Approvals.release(app) }
                    Notifier.done(app, id, "Lock removed. You are no longer their partner.")
                    return@launch
                }
                if (sec < 0L) return@launch
                withTimeout(9_000) { Approvals.decide(app, id, sec) }
                Notifier.done(app, id, if (sec == 0L) "Rejected." else "Approved for ${sec / 60} min.")
            } catch (e: Exception) {
                Notifier.done(app, id, "Not sent: ${e.message ?: "unknown error"}")
            } finally {
                pending.finish()
            }
        }
    }
}

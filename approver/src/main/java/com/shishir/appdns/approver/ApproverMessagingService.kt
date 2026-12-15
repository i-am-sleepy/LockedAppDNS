package com.shishir.appdns.approver

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.shishir.appdns.shared.PairingStorage
import com.shishir.appdns.shared.TokenSync
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** Content-free wake-up push: the request itself is re-read from Firestore and its signature verified. */
class ApproverMessagingService : FirebaseMessagingService() {

    override fun onNewToken(token: String) {
        runBlocking {
            try {
                withTimeout(8_000) { TokenSync.upload(applicationContext, PairingStorage(applicationContext, ApproverKeys.SEAL_ALIAS), "approverFcm") }
            } catch (_: Exception) {}
        }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        if (message.data["type"] != "request") return
        val id = message.data["ref"] ?: return
        runBlocking {
            try { withTimeout(9_000) { Notifier.showRequest(applicationContext, id) } } catch (_: Exception) {}
        }
    }
}

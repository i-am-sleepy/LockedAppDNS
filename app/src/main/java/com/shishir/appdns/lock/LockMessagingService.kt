package com.shishir.appdns.lock

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.shishir.appdns.shared.PairingStorage
import com.shishir.appdns.shared.TokenSync
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** Receives the content-free wake-up push. Real data is always re-read from Firestore and verified. */
class LockMessagingService : FirebaseMessagingService() {

    override fun onNewToken(token: String) {
        runBlocking {
            try {
                withTimeout(8_000) { TokenSync.upload(applicationContext, PairingStorage(applicationContext, "appdns_pair_seal"), "lockFcm") }
            } catch (_: Exception) {}
        }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        if (message.data["type"] != "grant") return
        runBlocking {
            try { withTimeout(9_000) { UnlockRequests.onGrantPush(applicationContext) } } catch (_: Exception) {}
        }
    }
}

package com.shishir.appdns.lock

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.shishir.appdns.core.Watchdog
import com.shishir.appdns.shared.Backend
import com.shishir.appdns.shared.PairingStorage
import com.shishir.appdns.shared.await
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.util.concurrent.TimeUnit

/** "I am alive": stamps the pairing document with Google's clock. The relay watches for silence. */
object Heartbeat {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    suspend fun beat(context: Context): Boolean {
        if (LockManager.mode() == LockManager.Mode.DISARMED) return false
        val pairing = PairingStorage(context.applicationContext, "appdns_pair_seal").load() ?: return false
        Backend.ensureSignedIn()
        FirebaseFirestore.getInstance().collection("pairs").document(pairing.pairId)
            .update("lastSeenAt", FieldValue.serverTimestamp()).await()
        return true
    }

    /** Fire-and-forget beat, e.g. at process start. */
    fun beatAsync(context: Context) {
        val app = context.applicationContext
        scope.launch { try { withTimeout(20_000) { beat(app) } } catch (_: Exception) {} }
    }
}

/** Every ~15 minutes (when online): repair, re-check, and check in. Rescheduled by WorkManager after reboot. */
class HeartbeatWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val ctx = applicationContext
        return try {
            LockManager.init(ctx)
            LockManager.tick()
            TamperGuard.check(ctx)
            Watchdog.sync(ctx)
            Heartbeat.beat(ctx)
            Result.success()
        } catch (_: Exception) {
            Result.retry()
        }
    }

    companion object {
        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<HeartbeatWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniquePeriodicWork("appdns_heartbeat", ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}

package com.shishir.appdns.lock

import android.content.Context
import android.os.SystemClock
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.shishir.appdns.shared.Backend
import com.shishir.appdns.shared.Crypto
import com.shishir.appdns.shared.DeviceKeys
import com.shishir.appdns.shared.PairingException
import com.shishir.appdns.shared.PairingRecord
import com.shishir.appdns.shared.PairingStorage
import com.shishir.appdns.shared.Protocol
import com.shishir.appdns.shared.Relay
import com.shishir.appdns.shared.TokenSync
import com.shishir.appdns.shared.await
import com.shishir.appdns.shared.docFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Asks the partner for an unlock (or for removal of the lock) and applies their signed answer.
 *
 * An answer is accepted only if: it answers THE request this phone is waiting on (id + nonce match), the
 * partner's pinned key verifies its signature, the request is still valid on the monotonic clock, and it
 * has not been used. A partner-signed release statement ends the pairing. Whatever the server or the
 * user does to documents cannot produce a valid answer.
 */
object UnlockRequests {

    sealed interface Ui {
        data object Idle : Ui
        data object Sending : Ui
        data object Waiting : Ui
        data object Declined : Ui
        data object Expired : Ui
        data class Failed(val message: String) : Ui
    }

    const val VALID_MS = 15 * 60_000L
    const val KIND_UNLOCK = "unlock"
    const val KIND_RELEASE = "release"
    private const val RELEASE_DOC = "release"
    private const val LOCK_ALIAS = "appdns_lock_device"
    private const val SEAL_ALIAS = "appdns_pair_seal"

    private val _ui = MutableStateFlow<Ui>(Ui.Idle)
    val ui: StateFlow<Ui> = _ui.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var watcher: Job? = null

    private fun db() = FirebaseFirestore.getInstance()
    private fun pairRef(p: PairingRecord) = db().collection("pairs").document(p.pairId)

    private fun msLeft(p: PendingRequest): Long =
        LeaseMath.remainingMs(VALID_MS, p.elapsedAnchor, p.boot, SystemClock.elapsedRealtime(), LockManager.bootCount())

    fun reset() { _ui.value = Ui.Idle }

    // ------------------------------------------------------------------ public entry points

    fun request(context: Context, reason: String, kind: String = KIND_UNLOCK) {
        val app = context.applicationContext
        if (kind == KIND_UNLOCK && LockManager.mode() == LockManager.Mode.UNLOCKED) return
        val cur = _ui.value
        if (cur is Ui.Sending || cur is Ui.Waiting) return
        watcher?.cancel()
        watcher = scope.launch {
            try {
                _ui.value = Ui.Sending
                val pairing = PairingStorage(app, SEAL_ALIAS).load() ?: throw PairingException("This phone is not paired.")
                Backend.net { Backend.ensureSignedIn() }
                val id = Crypto.hex(Crypto.randomBytes(16))
                val nonce = Crypto.b64(Crypto.randomBytes(16))
                val ts = System.currentTimeMillis()
                val clean = reason.replace(Regex("[\\r\\n|]"), " ").trim().take(120)
                val sig = DeviceKeys.sign(LOCK_ALIAS, Protocol.requestInput(pairing.pairId, id, nonce, ts, kind, clean))

                Backend.net {
                    pairRef(pairing).collection("requests").document(id).set(
                        mapOf(
                            "nonce" to nonce, "reason" to clean, "ts" to ts, "kind" to kind, "sig" to Crypto.b64(sig),
                            "status" to "pending", "createdAt" to FieldValue.serverTimestamp()
                        )
                    ).await()
                }
                val pending = PendingRequest(id, nonce, SystemClock.elapsedRealtime(), LockManager.bootCount(), kind)
                if (!RequestStore.save(app, pending)) throw PairingException("Could not save the request on this phone.")
                _ui.value = Ui.Waiting
                Relay.notify(pairing.pairId, "approver", "request", id)   // best effort; the partner can also open the app
                watch(app, pairing, pending)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.value = Ui.Failed(Backend.friendly(e))
            }
        }
    }

    /** Called at process start: keep waiting for a request that is still valid, and look for a release. */
    fun resume(context: Context) {
        val app = context.applicationContext
        checkRelease(app)
        val pending = RequestStore.load(app) ?: return
        val pairing = PairingStorage(app, SEAL_ALIAS).load()
        if (pairing == null || msLeft(pending) <= 0L) {
            RequestStore.clear(app)
            return
        }
        _ui.value = Ui.Waiting
        watcher?.cancel()
        watcher = scope.launch {
            try {
                Backend.net { Backend.ensureSignedIn() }
                watch(app, pairing, pending)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.value = Ui.Failed(Backend.friendly(e))
            }
        }
    }

    /** The partner may have released this phone on their own initiative: look for their signed statement. */
    fun checkRelease(context: Context) {
        val app = context.applicationContext
        if (LockManager.mode() == LockManager.Mode.DISARMED) return
        scope.launch {
            try {
                val pairing = PairingStorage(app, SEAL_ALIAS).load() ?: return@launch
                Backend.ensureSignedIn()
                val snap = pairRef(pairing).collection("grants").document(RELEASE_DOC).get().await()
                if (snap.exists()) processRelease(app, pairing, snap)
            } catch (_: Exception) {}
        }
    }

    /** A push said "your answer is ready": fetch it directly (works even if the app was not running). */
    suspend fun onGrantPush(context: Context) {
        val app = context.applicationContext
        val pairing = PairingStorage(app, SEAL_ALIAS).load() ?: return
        Backend.ensureSignedIn()
        val rel = pairRef(pairing).collection("grants").document(RELEASE_DOC).get().await()
        if (rel.exists() && processRelease(app, pairing, rel)) return
        val pending = RequestStore.load(app) ?: return
        val snap = pairRef(pairing).collection("grants").document(pending.id).get().await()
        if (snap.exists()) handleGrant(app, pairing, pending, snap)
    }

    fun syncToken(context: Context) {
        val app = context.applicationContext
        scope.launch {
            try { TokenSync.upload(app, PairingStorage(app, SEAL_ALIAS), "lockFcm") } catch (_: Exception) {}
        }
    }

    // ------------------------------------------------------------------ internals

    private suspend fun watch(app: Context, pairing: PairingRecord, pending: PendingRequest) {
        val left = msLeft(pending)
        if (left <= 0L) { expire(app); return }
        val answer = pairRef(pairing).collection("grants").document(pending.id)
        val release = pairRef(pairing).collection("grants").document(RELEASE_DOC)
        val snap = withTimeoutOrNull(left) {
            merge(answer.docFlow(), release.docFlow()).filterNotNull()
                .first { it.exists() && (it.id != RELEASE_DOC || validRelease(pairing, it)) }
        }
        when {
            snap == null -> expire(app)
            snap.id == RELEASE_DOC -> processRelease(app, pairing, snap)
            else -> handleGrant(app, pairing, pending, snap)
        }
    }

    private fun expire(app: Context) {
        RequestStore.clear(app)
        _ui.value = Ui.Expired
    }

    private fun validRelease(pairing: PairingRecord, snap: DocumentSnapshot): Boolean {
        if (snap.getString("kind") != KIND_RELEASE) return false
        val sig = snap.getString("sig") ?: return false
        return try {
            Crypto.verify(Crypto.unb64(pairing.peerPub), Protocol.releaseInput(pairing.pairId), Crypto.unb64(sig))
        } catch (_: Exception) { false }
    }

    private fun processRelease(app: Context, pairing: PairingRecord, snap: DocumentSnapshot): Boolean {
        if (!validRelease(pairing, snap)) {
            LockManager.recordTamper("invalid_release")
            return false
        }
        ReleaseManager.release(app)
        return true
    }

    @Synchronized
    private fun handleGrant(app: Context, pairing: PairingRecord, pending: PendingRequest, snap: DocumentSnapshot) {
        if (RequestStore.load(app)?.id != pending.id) return                 // already used
        val nonce = snap.getString("nonce")
        val dur = snap.getLong("durationSec")
        val sig = snap.getString("sig")
        val valid = nonce == pending.nonce && dur != null && sig != null &&
            (pending.kind == KIND_UNLOCK || dur == 0L) &&                      // a removal request can only be declined here
            try {
                Crypto.verify(
                    Crypto.unb64(pairing.peerPub),
                    Protocol.grantInput(pairing.pairId, pending.id, pending.nonce, dur),
                    Crypto.unb64(sig)
                )
            } catch (_: Exception) { false }
        if (!valid || dur == null) {
            RequestStore.clear(app)
            LockManager.recordTamper("invalid_grant")
            _ui.value = Ui.Failed("The answer could not be verified and was ignored.")
            return
        }
        if (msLeft(pending) <= 0L) { expire(app); return }
        RequestStore.clear(app)                                                // single use
        if (dur <= 0L) {
            _ui.value = Ui.Declined
        } else if (LockManager.grant(dur * 1000L, pending.id)) {
            _ui.value = Ui.Idle
        } else {
            _ui.value = Ui.Failed("Could not apply the approval on this phone.")
        }
    }
}

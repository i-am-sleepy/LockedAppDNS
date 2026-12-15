package com.shishir.appdns.lock

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.shishir.appdns.BuildConfig
import com.shishir.appdns.shared.Backend
import com.shishir.appdns.shared.Crypto
import com.shishir.appdns.shared.DeviceKeys
import com.shishir.appdns.shared.PairingException
import com.shishir.appdns.shared.PairingRecord
import com.shishir.appdns.shared.PairingStorage
import com.shishir.appdns.shared.Protocol
import com.shishir.appdns.shared.TokenSync
import com.shishir.appdns.shared.await
import com.shishir.appdns.shared.docFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Locked-phone side of pairing (see [Protocol]). Arms the lock only after the partner is verified. */
class PairingViewModel(app: Application) : AndroidViewModel(app) {

    sealed interface UiState {
        data object Idle : UiState
        data object Working : UiState
        data class Waiting(val code: String) : UiState
        data class Paired(val partnerFp: String) : UiState
        data class Failed(val message: String) : UiState
    }

    private val _state = MutableStateFlow<UiState>(UiState.Idle)
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val storage = PairingStorage(app, SEAL_ALIAS)
    private var job: Job? = null

    fun begin() {
        if (LockManager.mode() != LockManager.Mode.DISARMED) {
            _state.value = UiState.Failed("The lock is already set up.")
            return
        }
        job?.cancel()
        job = viewModelScope.launch {
            try {
                run()
            } catch (e: CancellationException) {
                throw e
            } catch (e: PairingException) {
                _state.value = UiState.Failed(e.message ?: "Pairing failed.")
            } catch (e: Exception) {
                _state.value = UiState.Failed(Backend.friendly(e))
            }
        }
    }

    private suspend fun run() {
        val ctx = getApplication<Application>()
        _state.value = UiState.Working

        val uid = Backend.net { Backend.ensureSignedIn() }
        val lockPub = Crypto.b64(DeviceKeys.publicKey(LOCK_ALIAS))
        val pairId = Crypto.hex(Crypto.randomBytes(16))
        val secret = Crypto.b64(Crypto.randomBytes(16))
        val dev = Protocol.deviceTag(Backend.androidId(ctx))
        val ref = FirebaseFirestore.getInstance().collection("pairs").document(pairId)

        Backend.net {
            ref.set(
                mapOf(
                    "lockUid" to uid,
                    "lockPub" to lockPub,
                    "state" to "open",
                    "createdAt" to FieldValue.serverTimestamp(),
                    "expiresAt" to System.currentTimeMillis() + WAIT_MS
                )
            ).await()
        }

        _state.value = UiState.Waiting(Protocol.encodeQr(Protocol.Qr(pairId, secret, lockPub, dev)))

        val claimed = withTimeoutOrNull(WAIT_MS) {
            ref.docFlow().filterNotNull().first { it.getString("state") == "claimed" }
        } ?: throw PairingException("Pairing timed out. Create a new code and try again.")

        val approverPub = claimed.getString("approverPub")
        val approverUid = claimed.getString("approverUid")
        val proof = claimed.getString("proof")
        if (approverPub == null || approverUid == null || proof == null || claimed.getString("lockPub") != lockPub) {
            throw PairingException("The partner's reply was incomplete. Create a new code and try again.")
        }
        val expected = Protocol.claimProof(secret, pairId, lockPub, approverPub, approverUid)
        val given = try { Crypto.unb64(proof) } catch (_: Exception) { ByteArray(0) }
        if (!Crypto.constantTimeEquals(expected, given)) {
            throw PairingException("The partner's proof did not match this code. Create a new code and try again.")
        }
        if (claimed.getString("approverDev") == dev && !BuildConfig.ALLOW_SAME_DEVICE) {
            throw PairingException("The partner app is on this same phone. It must be a different person's phone.")
        }

        val sig = DeviceKeys.sign(LOCK_ALIAS, Protocol.confirmInput(pairId, approverPub, lockPub))
        Backend.net { ref.update(mapOf("state" to "paired", "lockConfirm" to Crypto.b64(sig))).await() }

        if (!storage.save(PairingRecord(pairId, approverPub, approverUid, uid, System.currentTimeMillis()))) {
            throw PairingException("Could not save the pairing on this phone.")
        }
        LockManager.arm()
        try { TokenSync.upload(ctx, storage, "lockFcm") } catch (_: Exception) {}
        _state.value = UiState.Paired(Crypto.fingerprint(Crypto.unb64(approverPub)))
    }

    private companion object {
        const val LOCK_ALIAS = "appdns_lock_device"
        const val SEAL_ALIAS = "appdns_pair_seal"
        const val WAIT_MS = 10 * 60_000L
    }
}

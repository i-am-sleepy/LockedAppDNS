package com.shishir.appdns.approver

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.firebase.firestore.FirebaseFirestore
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/** Partner side of pairing (see [Protocol]). */
class ApproverViewModel(app: Application) : AndroidViewModel(app) {

    sealed interface UiState {
        data object Unpaired : UiState
        data class Working(val step: String) : UiState
        data class Paired(val ownFp: String, val lockFp: String) : UiState
        data class Failed(val message: String) : UiState
    }

    private val storage = PairingStorage(app, ApproverKeys.SEAL_ALIAS)
    private val _state = MutableStateFlow<UiState>(UiState.Unpaired)
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val _pending = MutableStateFlow<List<Approvals.Req>>(emptyList())
    val pending: StateFlow<List<Approvals.Req>> = _pending.asStateFlow()
    private val _lastSeen = MutableStateFlow<Long?>(null)
    val lastSeen: StateFlow<Long?> = _lastSeen.asStateFlow()
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    init {
        storage.load()?.let {
            _state.value = UiState.Paired(
                Crypto.fingerprint(DeviceKeys.publicKey(ApproverKeys.KEY_ALIAS)),
                Crypto.fingerprint(Crypto.unb64(it.peerPub))
            )
            syncToken()
            refresh()
        }
    }

    private fun syncToken() {
        viewModelScope.launch {
            try { withTimeout(15_000) { TokenSync.upload(getApplication<Application>(), storage, "approverFcm") } } catch (_: Exception) {}
        }
    }

    /** Pulls open requests (fallback for when a push was missed). */
    fun refresh() {
        if (_state.value is UiState.Paired && storage.load() == null) {      // released from a notification
            _state.value = UiState.Unpaired
            _pending.value = emptyList()
            _code.value = null
            return
        }
        if (_state.value !is UiState.Paired) return
        viewModelScope.launch {
            try { _lastSeen.value = withTimeout(15_000) { Approvals.lastSeen(getApplication<Application>()) } } catch (_: Exception) {}
        }
        viewModelScope.launch {
            try {
                _pending.value = withTimeout(20_000) { Approvals.loadPending(getApplication<Application>()) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _message.value = Backend.friendly(e)
            }
        }
    }

    /** [minutes] = 0 rejects. */
    fun decide(id: String, minutes: Long) {
        viewModelScope.launch {
            try {
                withTimeout(20_000) { Approvals.decide(getApplication<Application>(), id, minutes * 60L) }
                _message.value = if (minutes == 0L) "Rejected." else "Approved for $minutes min."
                refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _message.value = e.message ?: Backend.friendly(e)
            }
        }
    }

    fun clearMessage() { _message.value = null }

    /** Ends this pairing and removes the lock on the other phone (after the on-screen confirmation). */
    fun release() {
        viewModelScope.launch {
            try {
                withTimeout(25_000) { Approvals.release(getApplication<Application>()) }
                _pending.value = emptyList()
                _code.value = null
                _message.value = null
                _state.value = UiState.Unpaired
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _message.value = e.message ?: Backend.friendly(e)
            }
        }
    }

    data class IssuedCode(val code: String, val minutes: Long, val release: Boolean = false)

    private val _code = MutableStateFlow<IssuedCode?>(null)
    val code: StateFlow<IssuedCode?> = _code.asStateFlow()

    /** Makes a one-time emergency code. Shown only on screen; the server keeps just a hash. */
    fun makeCode(minutes: Long, release: Boolean = false) {
        viewModelScope.launch {
            try {
                val c = withTimeout(25_000) { CodeIssuer.create(getApplication<Application>(), minutes, release) }
                _code.value = IssuedCode(c, minutes, release)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _message.value = e.message ?: Backend.friendly(e)
            }
        }
    }

    fun pair(text: String) {
        if (_state.value is UiState.Working || _state.value is UiState.Paired) return
        viewModelScope.launch {
            try {
                run(text)
            } catch (e: CancellationException) {
                throw e
            } catch (e: PairingException) {
                _state.value = UiState.Failed(e.message ?: "Pairing failed.")
            } catch (e: Exception) {
                _state.value = UiState.Failed(Backend.friendly(e))
            }
        }
    }

    fun fail(message: String) { _state.value = UiState.Failed(message) }

    private suspend fun run(text: String) {
        val ctx = getApplication<Application>()
        val qr = Protocol.decodeQr(text) ?: throw PairingException("That is not an AppDNS pairing code.")
        val ownDev = Protocol.deviceTag(Backend.androidId(ctx))
        if (qr.dev == ownDev && !BuildConfig.ALLOW_SAME_DEVICE) {
            throw PairingException("This is the same phone as the one being locked. The partner must use their own phone.")
        }

        _state.value = UiState.Working("Contacting the server…")
        val uid = Backend.net { Backend.ensureSignedIn() }
        val ownPub = Crypto.b64(DeviceKeys.publicKey(ApproverKeys.KEY_ALIAS))
        val ref = FirebaseFirestore.getInstance().collection("pairs").document(qr.pairId)

        val snap = Backend.net { ref.get().await() }
        if (!snap.exists() || snap.getString("state") != "open") {
            throw PairingException("This pairing code is expired or was already used.")
        }
        if (snap.getString("lockPub") != qr.lockPub) {
            throw PairingException("The code does not match the server record. Ask for a new one.")
        }
        val expiresAt = snap.getLong("expiresAt") ?: 0L
        if (System.currentTimeMillis() > expiresAt) throw PairingException("This pairing code has expired. Ask for a new one.")

        _state.value = UiState.Working("Pairing…")
        val proof = Crypto.b64(Protocol.claimProof(qr.secret, qr.pairId, qr.lockPub, ownPub, uid))
        Backend.net {
            ref.update(
                mapOf(
                    "state" to "claimed",
                    "approverUid" to uid,
                    "approverPub" to ownPub,
                    "approverDev" to ownDev,
                    "proof" to proof
                )
            ).await()
        }

        _state.value = UiState.Working("Waiting for the other phone to confirm…")
        val paired = withTimeoutOrNull(120_000L) {
            ref.docFlow().filterNotNull().first { it.getString("state") == "paired" }
        } ?: throw PairingException("The other phone did not confirm in time. Ask for a new code.")

        // The locked phone signs both public keys; its own key came to us through the QR code.
        val sig = try { Crypto.unb64(paired.getString("lockConfirm") ?: "") } catch (_: Exception) { ByteArray(0) }
        if (!Crypto.verify(Crypto.unb64(qr.lockPub), Protocol.confirmInput(qr.pairId, ownPub, qr.lockPub), sig)) {
            throw PairingException("The confirmation signature is invalid. Pairing was not completed.")
        }

        val lockUid = paired.getString("lockUid") ?: throw PairingException("Server record incomplete.")
        if (!storage.save(PairingRecord(qr.pairId, qr.lockPub, lockUid, uid, System.currentTimeMillis()))) {
            throw PairingException("Could not save the pairing on this phone.")
        }
        _state.value = UiState.Paired(Crypto.fingerprint(Crypto.unb64(ownPub)), Crypto.fingerprint(Crypto.unb64(qr.lockPub)))
        syncToken()
    }
}

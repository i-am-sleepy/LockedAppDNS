package com.shishir.appdns.approver

import android.content.Context
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.shishir.appdns.shared.Backend
import com.shishir.appdns.shared.Crypto
import com.shishir.appdns.shared.DeviceKeys
import com.shishir.appdns.shared.PairingException
import com.shishir.appdns.shared.PairingRecord
import com.shishir.appdns.shared.PairingStorage
import com.shishir.appdns.shared.Protocol
import com.shishir.appdns.shared.Relay
import com.shishir.appdns.shared.await

object ApproverKeys {
    const val KEY_ALIAS = "appdns_approver_key"
    const val SEAL_ALIAS = "appdns_approver_seal"
}

/** Reads requests (verifying the locked phone's signature) and answers them with signed statements. */
object Approvals {
    const val VALID_MS = 15 * 60_000L
    const val MAX_SEC = 12 * 3600L
    const val KIND_RELEASE = "release"

    data class Req(val id: String, val reason: String, val createdAtMs: Long, val kind: String) {
        val isRelease get() = kind == KIND_RELEASE
    }

    private fun record(ctx: Context): PairingRecord =
        PairingStorage(ctx, ApproverKeys.SEAL_ALIAS).load() ?: throw PairingException("This phone is not paired yet.")

    private fun pairRef(rec: PairingRecord) = FirebaseFirestore.getInstance().collection("pairs").document(rec.pairId)

    /** Returns the request only if the locked phone's pinned key really signed it. */
    private fun parse(rec: PairingRecord, d: DocumentSnapshot): Req? {
        if (!d.exists()) return null
        val nonce = d.getString("nonce") ?: return null
        val sig = d.getString("sig") ?: return null
        val ts = d.getLong("ts") ?: return null
        val created = d.getTimestamp("createdAt")?.toDate()?.time ?: return null
        val reason = d.getString("reason") ?: ""
        val kind = d.getString("kind") ?: "unlock"
        val ok = try {
            Crypto.verify(Crypto.unb64(rec.peerPub), Protocol.requestInput(rec.pairId, d.id, nonce, ts, kind, reason), Crypto.unb64(sig))
        } catch (_: Exception) { false }
        return if (ok) Req(d.id, reason, created, kind) else null
    }

    /** When the locked phone last checked in (Google's clock), or null if it never has. */
    suspend fun lastSeen(ctx: Context): Long? {
        val rec = record(ctx)
        Backend.ensureSignedIn()
        return pairRef(rec).get().await().getTimestamp("lastSeenAt")?.toDate()?.time
    }

    private fun fresh(r: Req) = System.currentTimeMillis() - r.createdAtMs < VALID_MS

    private suspend fun decided(rec: PairingRecord, id: String): Boolean =
        pairRef(rec).collection("grants").document(id).get().await().exists()

    /** Open requests (verified, not expired, not answered), newest first. */
    suspend fun loadPending(ctx: Context): List<Req> {
        val rec = record(ctx)
        Backend.ensureSignedIn()
        val docs = pairRef(rec).collection("requests").orderBy("createdAt", Query.Direction.DESCENDING).limit(5).get().await().documents
        return docs.mapNotNull { parse(rec, it) }.filter { fresh(it) && !decided(rec, it.id) }
    }

    suspend fun fetch(ctx: Context, id: String): Req? {
        val rec = record(ctx)
        Backend.ensureSignedIn()
        val req = parse(rec, pairRef(rec).collection("requests").document(id).get().await()) ?: return null
        return if (fresh(req) && !decided(rec, id)) req else null
    }

    /** [durationSec] = 0 declines. Only for unlock requests; removal is [release]. */
    suspend fun decide(ctx: Context, id: String, durationSec: Long) {
        val rec = record(ctx)
        Backend.ensureSignedIn()
        val reqSnap = pairRef(rec).collection("requests").document(id).get().await()
        val req = parse(rec, reqSnap) ?: throw PairingException("This request could not be verified.")
        if (!fresh(req)) throw PairingException("This request has expired.")
        if (decided(rec, id)) throw PairingException("This request was already answered.")
        if (req.isRelease && durationSec != 0L) throw PairingException("A removal request can only be approved with Approve removal.")
        val sec = durationSec.coerceIn(0L, MAX_SEC)
        val nonce = reqSnap.getString("nonce") ?: throw PairingException("This request is incomplete.")
        val sig = DeviceKeys.sign(ApproverKeys.KEY_ALIAS, Protocol.grantInput(rec.pairId, id, nonce, sec))
        pairRef(rec).collection("grants").document(id).set(
            mapOf(
                "requestId" to id, "nonce" to nonce, "durationSec" to sec,
                "sig" to Crypto.b64(sig), "createdAt" to FieldValue.serverTimestamp()
            )
        ).await()
        Relay.notify(rec.pairId, "lock", "grant", id)   // best effort; the locked phone also listens directly
    }

    /**
     * Ends this pairing: signs the release statement that tells the locked phone to remove the lock, then
     * forgets the pairing and key here. Used both for "Approve removal" and for "Release this person".
     */
    suspend fun release(ctx: Context) {
        val rec = record(ctx)
        Backend.ensureSignedIn()
        val sig = DeviceKeys.sign(ApproverKeys.KEY_ALIAS, Protocol.releaseInput(rec.pairId))
        val doc = pairRef(rec).collection("grants").document("release")
        try {
            doc.set(mapOf("kind" to KIND_RELEASE, "sig" to Crypto.b64(sig), "createdAt" to FieldValue.serverTimestamp())).await()
        } catch (e: Exception) {
            val already = try { doc.get().await().exists() } catch (_: Exception) { false }
            if (!already) throw e
        }
        Relay.notify(rec.pairId, "lock", "grant", "release")
        PairingStorage(ctx, ApproverKeys.SEAL_ALIAS).clear()
        DeviceKeys.delete(ApproverKeys.KEY_ALIAS)
    }
}

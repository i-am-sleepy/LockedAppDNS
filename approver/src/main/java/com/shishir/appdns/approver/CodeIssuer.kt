package com.shishir.appdns.approver

import android.content.Context
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.shishir.appdns.shared.Backend
import com.shishir.appdns.shared.Crypto
import com.shishir.appdns.shared.DeviceKeys
import com.shishir.appdns.shared.EmergencyCode
import com.shishir.appdns.shared.PairingException
import com.shishir.appdns.shared.PairingStorage
import com.shishir.appdns.shared.await

/** Creates a one-time emergency code. The code is returned to the screen and stored nowhere. */
object CodeIssuer {
    /** [release] = true makes a code that removes the lock completely instead of unlocking for a while. */
    suspend fun create(ctx: Context, minutes: Long, release: Boolean = false): String {
        val rec = PairingStorage(ctx, ApproverKeys.SEAL_ALIAS).load() ?: throw PairingException("This phone is not paired yet.")
        Backend.ensureSignedIn()
        val kind = if (release) "release" else "unlock"
        val durationSec = if (release) 0L else (minutes * 60L).coerceIn(60L, 7200L)
        val codes = FirebaseFirestore.getInstance().collection("pairs").document(rec.pairId).collection("codes")

        repeat(3) {
            val code = EmergencyCode.generate()
            val id = EmergencyCode.id(code)
            val hash = Crypto.b64(EmergencyCode.hash(code, rec.pairId))
            val issued = System.currentTimeMillis()
            val sig = DeviceKeys.sign(
                ApproverKeys.KEY_ALIAS,
                EmergencyCode.signedInput(rec.pairId, id, hash, kind, durationSec, issued, EmergencyCode.VALID_SEC)
            )
            try {
                codes.document(id).set(
                    mapOf(
                        "hash" to hash, "kind" to kind, "durationSec" to durationSec, "issuedAt" to issued,
                        "validSec" to EmergencyCode.VALID_SEC, "sig" to Crypto.b64(sig),
                        "used" to false, "createdAt" to FieldValue.serverTimestamp()
                    )
                ).await()
                return EmergencyCode.format(code)
            } catch (_: Exception) {
                // id collision (document already exists) or a transient error: try a fresh code
            }
        }
        throw PairingException("Could not create a code. Check the connection and try again.")
    }
}

package com.shishir.appdns.lock

import android.content.Context
import android.os.SystemClock
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.shishir.appdns.shared.Backend
import com.shishir.appdns.shared.Crypto
import com.shishir.appdns.shared.DeviceKeys
import com.shishir.appdns.shared.EmergencyCode
import com.shishir.appdns.shared.PairingException
import com.shishir.appdns.shared.PairingRecord
import com.shishir.appdns.shared.PairingStorage
import com.shishir.appdns.shared.ServerTime
import com.shishir.appdns.shared.await
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Redeems a one-time emergency code. A code unlocks only if ALL of these hold:
 * the partner's pinned key signed the record, the typed code matches its slow hash, it is within its
 * signed validity measured on SERVER time (not this phone's clock), it was never used on this phone,
 * and the server record is unused. Online only. Five wrong codes start a 15-minute cooldown.
 */
object EmergencyCodes {

    sealed interface Result {
        data class Success(val minutes: Long) : Result
        data object Released : Result
        data class Error(val message: String) : Result
    }

    private const val SEAL_ALIAS = "appdns_pair_seal"
    private const val MAX_FAILS = 5
    private const val COOLDOWN_MS = 15 * 60_000L
    private const val INVALID = "That code isn't valid."

    suspend fun redeem(context: Context, input: String): Result = withContext(Dispatchers.Default) {
        val app = context.applicationContext
        try {
            val cool = cooldownLeft(app)
            if (cool > 0L) return@withContext Result.Error("Too many wrong codes. Try again in ${(cool + 59_999L) / 60_000L} min.")
            val code = EmergencyCode.normalize(input)
                ?: return@withContext Result.Error("An emergency code has 16 letters and digits, like ABCD-EFGH-JKMN-PQRS.")
            val pairing = PairingStorage(app, SEAL_ALIAS).load() ?: return@withContext Result.Error("This phone is not paired.")

            Backend.net { Backend.ensureSignedIn() }
            val trustedNow = Backend.net { ServerTime.now(pairing.pairId) }
            val id = EmergencyCode.id(code)
            val ref = FirebaseFirestore.getInstance().collection("pairs").document(pairing.pairId).collection("codes").document(id)
            val snap = Backend.net { ref.get().await() }

            val kind = verify(pairing, code, id, snap, trustedNow)
            if (kind == null || CodeBurn.has(app, id)) return@withContext fail(app)

            CodeBurn.add(app, id)                                   // single use on this phone, even if the server is edited
            val dur = snap.getLong("durationSec") ?: 0L
            resetFails(app)
            val result: Result = if (kind == "release") {
                ReleaseManager.release(app)
                Result.Released
            } else {
                if (!LockManager.grant(dur * 1000L, "code-$id")) return@withContext Result.Error("Could not unlock on this phone.")
                Result.Success(dur / 60L)
            }
            try { ref.update(mapOf("used" to true, "usedAt" to FieldValue.serverTimestamp())).await() } catch (_: Exception) {}
            result
        } catch (e: PairingException) {
            Result.Error(e.message ?: INVALID)
        } catch (e: Exception) {
            Result.Error(Backend.friendly(e))
        }
    }

    /** Returns the code's signed kind ("unlock" or "release") if it is fully valid, else null. */
    private fun verify(pairing: PairingRecord, code: String, id: String, snap: DocumentSnapshot, trustedNow: Long): String? {
        if (!snap.exists() || snap.getBoolean("used") != false) return null
        val kind = snap.getString("kind") ?: return null
        val hashB64 = snap.getString("hash") ?: return null
        val dur = snap.getLong("durationSec") ?: return null
        val issued = snap.getLong("issuedAt") ?: return null
        val validSec = snap.getLong("validSec") ?: return null
        val sig = snap.getString("sig") ?: return null
        when (kind) {
            "unlock" -> if (dur !in 1L..7200L) return null
            "release" -> if (dur != 0L) return null
            else -> return null
        }
        val signed = try {
            Crypto.verify(
                Crypto.unb64(pairing.peerPub),
                EmergencyCode.signedInput(pairing.pairId, id, hashB64, kind, dur, issued, validSec),
                Crypto.unb64(sig)
            )
        } catch (_: Exception) { false }
        if (!signed) return null
        val stored = try { Crypto.unb64(hashB64) } catch (_: Exception) { return null }
        if (!Crypto.constantTimeEquals(EmergencyCode.hash(code, pairing.pairId), stored)) return null
        return if (EmergencyCode.withinValidity(trustedNow, issued, validSec)) kind else null
    }

    // ---- wrong-guess cooldown (monotonic clock) ----

    private fun guard(ctx: Context) = ctx.getSharedPreferences("appdns_code_guard", Context.MODE_PRIVATE)

    private fun cooldownLeft(ctx: Context): Long {
        val p = guard(ctx)
        val start = p.getLong("cdStart", 0L)
        if (start <= 0L) return 0L
        return LeaseMath.remainingMs(COOLDOWN_MS, start, p.getInt("cdBoot", -1), SystemClock.elapsedRealtime(), LockManager.bootCount())
    }

    private fun resetFails(ctx: Context) {
        guard(ctx).edit().clear().commit()
    }

    private fun fail(ctx: Context): Result {
        val p = guard(ctx)
        val fails = p.getInt("fails", 0) + 1
        val e = p.edit().putInt("fails", fails)
        if (fails >= MAX_FAILS) {
            e.putInt("fails", 0).putLong("cdStart", SystemClock.elapsedRealtime()).putInt("cdBoot", LockManager.bootCount())
        }
        e.commit()
        LockManager.recordTamper("bad_code")
        if (fails >= MAX_FAILS) TamperGuard.report(ctx, "bad_codes")
        return Result.Error(if (fails >= MAX_FAILS) "Too many wrong codes. Try again in 15 min." else INVALID)
    }

    /** Codes already used on this phone (sealed), so editing the server cannot make one work twice. */
    private object CodeBurn {
        private fun prefs(ctx: Context) = ctx.getSharedPreferences("appdns_code_burn", Context.MODE_PRIVATE)

        private fun load(ctx: Context): List<String> {
            val raw = prefs(ctx).getString("ids", null) ?: return emptyList()
            val plain = try { DeviceKeys.open(SEAL_ALIAS, raw) } catch (_: Exception) { null } ?: return emptyList()
            return plain.split(",").filter { it.isNotEmpty() }
        }

        fun has(ctx: Context, id: String) = id in load(ctx)

        fun add(ctx: Context, id: String) {
            val list = (load(ctx) + id).takeLast(50)
            prefs(ctx).edit().putString("ids", DeviceKeys.seal(SEAL_ALIAS, list.joinToString(","))).commit()
        }
    }
}

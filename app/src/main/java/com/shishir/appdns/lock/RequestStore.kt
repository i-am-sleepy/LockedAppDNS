package com.shishir.appdns.lock

import android.content.Context
import com.shishir.appdns.shared.DeviceKeys

/** The one request this phone is currently waiting on ("unlock" or "release"), sealed with a Keystore key. */
data class PendingRequest(val id: String, val nonce: String, val elapsedAnchor: Long, val boot: Int, val kind: String)

object RequestStore {
    private const val SEAL = "appdns_pair_seal"

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("appdns_lock_req", Context.MODE_PRIVATE)

    fun load(ctx: Context): PendingRequest? {
        val raw = prefs(ctx).getString("req", null) ?: return null
        val plain = try { DeviceKeys.open(SEAL, raw) } catch (_: Exception) { null } ?: return null
        val p = plain.split("|")
        if (p.size != 5) return null
        return PendingRequest(p[0], p[1], p[2].toLongOrNull() ?: return null, p[3].toIntOrNull() ?: return null, p[4])
    }

    fun save(ctx: Context, r: PendingRequest): Boolean = try {
        prefs(ctx).edit().putString("req", DeviceKeys.seal(SEAL, "${r.id}|${r.nonce}|${r.elapsedAnchor}|${r.boot}|${r.kind}")).commit()
    } catch (_: Exception) {
        false
    }

    fun clear(ctx: Context) {
        prefs(ctx).edit().remove("req").commit()
    }
}

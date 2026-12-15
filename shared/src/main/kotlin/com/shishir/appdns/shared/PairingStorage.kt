package com.shishir.appdns.shared

import android.content.Context

/** What each side remembers after pairing: the other side's pinned public key (base64url X.509). */
data class PairingRecord(
    val pairId: String,
    val peerPub: String,
    val peerUid: String,
    val selfUid: String,
    val at: Long
)

class PairingStorage(context: Context, private val sealAlias: String) {
    private val prefs = context.applicationContext.getSharedPreferences("appdns_pairing", Context.MODE_PRIVATE)

    /** Null when nothing is stored or the stored record fails its Keystore seal check. */
    fun load(): PairingRecord? {
        val raw = prefs.getString("rec", null) ?: return null
        val plain = try { DeviceKeys.open(sealAlias, raw) } catch (_: Exception) { null } ?: return null
        val p = plain.split("|")
        if (p.size != 5) return null
        return PairingRecord(p[0], p[1], p[2], p[3], p[4].toLongOrNull() ?: return null)
    }

    fun clear() {
        prefs.edit().remove("rec").commit()
    }

    fun save(r: PairingRecord): Boolean = try {
        prefs.edit().putString("rec", DeviceKeys.seal(sealAlias, listOf(r.pairId, r.peerPub, r.peerUid, r.selfUid, r.at).joinToString("|"))).commit()
    } catch (_: Exception) {
        false
    }
}
package com.shishir.appdns.shared

class PairingException(message: String) : Exception(message)

/**
 * Pairing protocol v1.
 *
 * The locked phone shows a QR code carrying (pairing id, one-time secret, its public key, a device tag).
 * The partner's phone proves it saw the QR by sending HMAC(secret, ...) over its own public key; the
 * locked phone answers with an ECDSA signature over both public keys. Afterwards each side has pinned
 * the other's public key, and the server is only a mailbox: it is never trusted for approvals.
 */
object Protocol {
    private const val PREFIX = "ADNS1"

    data class Qr(val pairId: String, val secret: String, val lockPub: String, val dev: String)

    fun encodeQr(q: Qr): String = listOf(PREFIX, q.pairId, q.secret, q.lockPub, q.dev).joinToString("|")

    fun decodeQr(text: String): Qr? {
        val p = text.trim().split("|")
        if (p.size != 5 || p[0] != PREFIX || p.any { it.isEmpty() }) return null
        if (!Regex("[0-9a-f]{32}").matches(p[1])) return null
        return Qr(p[1], p[2], p[3], p[4])
    }

    /** Proof that the claimer saw the QR code (only the QR carries [secretB64]). */
    fun claimProof(secretB64: String, pairId: String, lockPub: String, approverPub: String, approverUid: String): ByteArray =
        Crypto.hmac(
            Crypto.unb64(secretB64),
            "appdns-pair-claim-v1|$pairId|$lockPub|$approverPub|$approverUid".toByteArray()
        )

    /** What the locked phone signs to confirm it pinned exactly this partner key. */
    fun confirmInput(pairId: String, approverPub: String, lockPub: String): ByteArray =
        "appdns-pair-confirm-v1|$pairId|$approverPub|$lockPub".toByteArray()

    /** What the locked phone signs when it asks for an unlock. */
    fun requestInput(pairId: String, requestId: String, nonce: String, ts: Long, kind: String, reason: String): ByteArray =
        "appdns-req-v2|$pairId|$requestId|$nonce|$ts|$kind|$reason".toByteArray()

    /** The partner's statement that ends this pairing and removes the lock (only ever valid for [pairId]). */
    fun releaseInput(pairId: String): ByteArray = "appdns-release-v1|$pairId".toByteArray()

    /** What the partner signs to approve ([durationSec] > 0) or decline (0) one specific request. */
    fun grantInput(pairId: String, requestId: String, nonce: String, durationSec: Long): ByteArray =
        "appdns-grant-v1|$pairId|$requestId|$nonce|$durationSec".toByteArray()

    /** Short per-device tag; both apps share a signing key, so the tag matches when they share a phone. */
    fun deviceTag(androidId: String): String = Crypto.b64(Crypto.sha256(androidId.toByteArray()).copyOf(9))
}

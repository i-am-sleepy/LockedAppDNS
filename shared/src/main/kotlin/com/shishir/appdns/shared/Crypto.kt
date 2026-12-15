package com.shishir.appdns.shared

import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Pure JCA helpers (no Android classes) so they can be unit-tested on the JVM. */
object Crypto {
    private val rng = SecureRandom()

    fun randomInt(bound: Int): Int = rng.nextInt(bound)

    fun randomBytes(n: Int): ByteArray = ByteArray(n).also { rng.nextBytes(it) }

    fun b64(b: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    fun unb64(s: String): ByteArray = Base64.getUrlDecoder().decode(s)
    fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }

    fun sha256(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(b)

    fun hmac(key: ByteArray, data: ByteArray): ByteArray {
        val m = Mac.getInstance("HmacSHA256")
        m.init(SecretKeySpec(key, "HmacSHA256"))
        return m.doFinal(data)
    }

    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean = MessageDigest.isEqual(a, b)

    /** ECDSA P-256 / SHA-256 verification against an X.509 (SubjectPublicKeyInfo) public key. */
    fun verify(publicX509: ByteArray, data: ByteArray, sig: ByteArray): Boolean = try {
        val pub = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(publicX509))
        val s = Signature.getInstance("SHA256withECDSA")
        s.initVerify(pub)
        s.update(data)
        s.verify(sig)
    } catch (_: Exception) {
        false
    }

    /** Short, human-comparable key id: AB12-CD34-EF56-7890. */
    fun fingerprint(publicX509: ByteArray): String =
        hex(sha256(publicX509)).take(16).uppercase().chunked(4).joinToString("-")
}

package com.shishir.appdns.shared

import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * One-time emergency codes. The partner's phone makes a 16-character code (80 bits), stores only a slow
 * PBKDF2 hash of it, and signs the record (hash, unlock length, issue time, validity). The code itself is
 * read out to the locked phone's owner and is never stored anywhere. Pure JCA, unit-tested on the JVM.
 */
object EmergencyCode {
    const val ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"   // 32 symbols, no 0/O/1/I
    const val LENGTH = 16
    const val VALID_SEC = 600L
    private const val ITERATIONS = 100_000
    private const val SKEW_MS = 120_000L

    fun generate(): String = buildString { repeat(LENGTH) { append(ALPHABET[Crypto.randomInt(ALPHABET.length)]) } }

    /** Accepts lower case, spaces and dashes. Returns null if it cannot be a code. */
    fun normalize(input: String): String? {
        val s = input.uppercase().replace(Regex("[\\s-]"), "")
        return if (s.length == LENGTH && s.all { it in ALPHABET }) s else null
    }

    /** Public document id: the first 4 characters. The other 12 (60 bits) stay secret. */
    fun id(code: String): String = code.take(4)

    fun format(code: String): String = code.chunked(4).joinToString("-")

    fun hash(code: String, pairId: String): ByteArray {
        val salt = "appdns-code-v1|$pairId|${id(code)}".toByteArray()
        val spec = PBEKeySpec(code.toCharArray(), salt, ITERATIONS, 256)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    }

    /** [kind] is "unlock" (durationSec > 0) or "release" (removes the lock, durationSec = 0). */
    fun signedInput(pairId: String, codeId: String, hashB64: String, kind: String, durationSec: Long, issuedAtMs: Long, validSec: Long): ByteArray =
        "appdns-code-v2|$pairId|$codeId|$hashB64|$kind|$durationSec|$issuedAtMs|$validSec".toByteArray()

    /** [trustedNowMs] must come from the server, never from the phone's own clock. */
    fun withinValidity(trustedNowMs: Long, issuedAtMs: Long, validSec: Long): Boolean {
        val age = trustedNowMs - issuedAtMs
        return age >= -SKEW_MS && age <= validSec * 1000L + SKEW_MS
    }
}

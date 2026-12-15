package com.shishir.appdns.shared

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey

/** Android Keystore-backed keys: the private halves never leave the secure hardware / keystore daemon. */
object DeviceKeys {
    private const val KEYSTORE = "AndroidKeyStore"

    private fun ks(): KeyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    /** Creates the EC P-256 signing key pair on first use. Returns the X.509 public key. */
    fun publicKey(alias: String): ByteArray {
        val store = ks()
        store.getCertificate(alias)?.let { return it.publicKey.encoded }
        val kpg = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, KEYSTORE)
        kpg.initialize(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .build()
        )
        return kpg.generateKeyPair().public.encoded
    }

    /** Forgets a key pair so the next pairing starts with a fresh one. */
    fun delete(alias: String) {
        try { ks().deleteEntry(alias) } catch (_: Exception) {}
    }

    fun sign(alias: String, data: ByteArray): ByteArray {
        val key = ks().getKey(alias, null) as PrivateKey
        val s = Signature.getInstance("SHA256withECDSA")
        s.initSign(key)
        s.update(data)
        return s.sign()
    }

    // ---- HMAC sealing for locally stored records ----

    private fun sealKey(alias: String): SecretKey {
        (ks().getKey(alias, null) as? SecretKey)?.let { return it }
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, KEYSTORE)
        kg.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN).build())
        return kg.generateKey()
    }

    private fun mac(alias: String, data: ByteArray): ByteArray {
        val m = Mac.getInstance("HmacSHA256")
        m.init(sealKey(alias))
        return m.doFinal(data)
    }

    fun seal(alias: String, plain: String): String {
        val body = Crypto.b64(plain.toByteArray())
        return body + "." + Crypto.b64(mac(alias, body.toByteArray()))
    }

    /** Returns the plaintext, or null if the record was altered or the key is gone. */
    fun open(alias: String, sealed: String): String? {
        val i = sealed.indexOf('.')
        if (i <= 0) return null
        val body = sealed.substring(0, i)
        val sig = try { Crypto.unb64(sealed.substring(i + 1)) } catch (_: Exception) { return null }
        if (!MessageDigest.isEqual(mac(alias, body.toByteArray()), sig)) return null
        return String(Crypto.unb64(body))
    }
}

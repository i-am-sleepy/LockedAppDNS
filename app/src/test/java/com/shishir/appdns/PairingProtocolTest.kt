package com.shishir.appdns

import com.shishir.appdns.shared.Crypto
import com.shishir.appdns.shared.Protocol
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec

class PairingProtocolTest {

    private val id = "0123456789abcdef0123456789abcdef"
    private val secret = Crypto.b64(ByteArray(16) { it.toByte() })

    @Test fun qrRoundTrip() {
        val q = Protocol.Qr(id, secret, "lockKey", "devTag")
        assertEquals(q, Protocol.decodeQr(Protocol.encodeQr(q)))
        assertEquals(q, Protocol.decodeQr("  " + Protocol.encodeQr(q) + "\n"))
    }

    @Test fun qrRejectsGarbage() {
        assertNull(Protocol.decodeQr(""))
        assertNull(Protocol.decodeQr("hello"))
        assertNull(Protocol.decodeQr("ADNS2|$id|s|k|d"))
        assertNull(Protocol.decodeQr("ADNS1|$id|s|k"))
        assertNull(Protocol.decodeQr("ADNS1|$id||k|d"))
        assertNull(Protocol.decodeQr("ADNS1|NOTHEX|s|k|d"))
        assertNull(Protocol.decodeQr("ADNS1|$id|s|k|d|extra"))
    }

    @Test fun claimProofIsDeterministicAndBindsEveryInput() {
        val base = Protocol.claimProof(secret, id, "lock", "appr", "uid")
        assertArrayEquals(base, Protocol.claimProof(secret, id, "lock", "appr", "uid"))
        val other = Crypto.b64(ByteArray(16) { (it + 1).toByte() })
        assertFalse(base.contentEquals(Protocol.claimProof(other, id, "lock", "appr", "uid")))
        assertFalse(base.contentEquals(Protocol.claimProof(secret, id.reversed(), "lock", "appr", "uid")))
        assertFalse(base.contentEquals(Protocol.claimProof(secret, id, "lock2", "appr", "uid")))
        assertFalse(base.contentEquals(Protocol.claimProof(secret, id, "lock", "appr2", "uid")))
        assertFalse(base.contentEquals(Protocol.claimProof(secret, id, "lock", "appr", "uid2")))
    }

    @Test fun confirmInputBindsBothKeys() {
        assertEquals("appdns-pair-confirm-v1|$id|A|L", String(Protocol.confirmInput(id, "A", "L")))
        assertNotEquals(String(Protocol.confirmInput(id, "A", "L")), String(Protocol.confirmInput(id, "L", "A")))
    }

    @Test fun signatureVerifiesAndRejectsTampering() {
        val kp = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val data = Protocol.confirmInput(id, "A", "L")
        val sig = Signature.getInstance("SHA256withECDSA").run { initSign(kp.private); update(data); sign() }
        val pub = kp.public.encoded
        assertTrue(Crypto.verify(pub, data, sig))
        assertFalse(Crypto.verify(pub, Protocol.confirmInput(id, "A", "X"), sig))
        assertFalse(Crypto.verify(pub, data, sig.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }))
        val other = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        assertFalse(Crypto.verify(other.public.encoded, data, sig))
        assertFalse(Crypto.verify(ByteArray(10), data, sig))
    }

    @Test fun fingerprintFormat() {
        val fp = Crypto.fingerprint(ByteArray(91) { it.toByte() })
        assertTrue(Regex("[0-9A-F]{4}(-[0-9A-F]{4}){3}").matches(fp))
    }

    @Test fun base64IsUrlSafeAndRoundTrips() {
        val b = Crypto.randomBytes(64)
        val s = Crypto.b64(b)
        assertTrue(Regex("[A-Za-z0-9_-]+").matches(s))
        assertArrayEquals(b, Crypto.unb64(s))
    }

    @Test fun deviceTagIsStableAndShort() {
        assertEquals(Protocol.deviceTag("abc"), Protocol.deviceTag("abc"))
        assertNotEquals(Protocol.deviceTag("abc"), Protocol.deviceTag("abd"))
        assertEquals(12, Protocol.deviceTag("abc").length)
    }

    @Test fun requestAndGrantInputsBindEveryField() {
        assertEquals("appdns-req-v2|$id|r1|n1|123|unlock|why", String(Protocol.requestInput(id, "r1", "n1", 123L, "unlock", "why")))
        assertNotEquals(String(Protocol.requestInput(id, "r1", "n1", 123L, "unlock", "x")), String(Protocol.requestInput(id, "r1", "n1", 123L, "release", "x")))
        assertEquals("appdns-grant-v1|$id|r1|n1|1800", String(Protocol.grantInput(id, "r1", "n1", 1800L)))
        val g = String(Protocol.grantInput(id, "r1", "n1", 1800L))
        assertNotEquals(g, String(Protocol.grantInput(id, "r2", "n1", 1800L)))   // other request
        assertNotEquals(g, String(Protocol.grantInput(id, "r1", "n2", 1800L)))   // other nonce (replay on a new request)
        assertNotEquals(g, String(Protocol.grantInput(id, "r1", "n1", 3600L)))   // longer duration
        assertNotEquals(g, String(Protocol.grantInput(id, "r1", "n1", 0L)))      // decline vs approve
    }

    @Test fun grantSignatureCannotBeReusedForAnotherRequestOrDuration() {
        val kp = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val signed = Protocol.grantInput(id, "r1", "n1", 600L)
        val sig = Signature.getInstance("SHA256withECDSA").run { initSign(kp.private); update(signed); sign() }
        val pub = kp.public.encoded
        assertTrue(Crypto.verify(pub, signed, sig))
        assertFalse(Crypto.verify(pub, Protocol.grantInput(id, "r1", "n1", 601L), sig))
        assertFalse(Crypto.verify(pub, Protocol.grantInput(id, "r9", "n1", 600L), sig))
        assertFalse(Crypto.verify(pub, Protocol.grantInput(id, "r1", "n9", 600L), sig))
    }

    @Test fun releaseStatementIsBoundToOnePairingAndDiffersFromGrants() {
        assertEquals("appdns-release-v1|$id", String(Protocol.releaseInput(id)))
        assertNotEquals(String(Protocol.releaseInput(id)), String(Protocol.releaseInput(id.reversed())))
        assertFalse(String(Protocol.releaseInput(id)).startsWith("appdns-grant"))
    }
}

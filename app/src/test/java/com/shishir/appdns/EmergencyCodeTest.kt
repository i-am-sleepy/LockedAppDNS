package com.shishir.appdns

import com.shishir.appdns.shared.EmergencyCode
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EmergencyCodeTest {

    @Test fun generatedCodesUseTheAlphabetAndDiffer() {
        val codes = (1..200).map { EmergencyCode.generate() }
        assertTrue(codes.all { it.length == EmergencyCode.LENGTH && it.all { c -> c in EmergencyCode.ALPHABET } })
        assertEquals(200, codes.toSet().size)
    }

    @Test fun normalizeAcceptsHumanFormatting() {
        val c = "ABCDEFGHJKMNPQRS"
        assertEquals(c, EmergencyCode.normalize("ABCD-EFGH-JKMN-PQRS"))
        assertEquals(c, EmergencyCode.normalize(" abcd efgh jkmn pqrs\n"))
        assertEquals(c, EmergencyCode.normalize(EmergencyCode.format(c)))
    }

    @Test fun normalizeRejectsWrongShapes() {
        assertNull(EmergencyCode.normalize(""))
        assertNull(EmergencyCode.normalize("ABCD-EFGH-JKMN"))           // too short
        assertNull(EmergencyCode.normalize("ABCD-EFGH-JKMN-PQRST"))     // too long
        assertNull(EmergencyCode.normalize("ABCD-EFGH-JKMN-PQR0"))      // 0 is not in the alphabet
        assertNull(EmergencyCode.normalize("ABCD-EFGH-JKMN-PQR!"))
    }

    @Test fun idIsFirstFourAndFormatGroupsOfFour() {
        assertEquals("ABCD", EmergencyCode.id("ABCDEFGHJKMNPQRS"))
        assertEquals("ABCD-EFGH-JKMN-PQRS", EmergencyCode.format("ABCDEFGHJKMNPQRS"))
    }

    @Test fun hashIsDeterministicAndBoundToCodeAndPair() {
        val pair = "0123456789abcdef0123456789abcdef"
        val h = EmergencyCode.hash("ABCDEFGHJKMNPQRS", pair)
        assertEquals(32, h.size)
        assertArrayEquals(h, EmergencyCode.hash("ABCDEFGHJKMNPQRS", pair))
        assertFalse(h.contentEquals(EmergencyCode.hash("ABCDEFGHJKMNPQRT", pair)))
        assertFalse(h.contentEquals(EmergencyCode.hash("ABCDEFGHJKMNPQRS", pair.reversed())))
    }

    @Test fun signedInputBindsEveryField() {
        val base = String(EmergencyCode.signedInput("p", "ID", "h", "unlock", 900L, 1000L, 600L))
        assertEquals("appdns-code-v2|p|ID|h|unlock|900|1000|600", base)
        assertNotEquals(base, String(EmergencyCode.signedInput("p", "ID", "h", "unlock", 901L, 1000L, 600L)))
        assertNotEquals(base, String(EmergencyCode.signedInput("p", "ID", "h", "unlock", 900L, 1001L, 600L)))
        assertNotEquals(base, String(EmergencyCode.signedInput("p", "ID", "h", "unlock", 900L, 1000L, 601L)))
        assertNotEquals(base, String(EmergencyCode.signedInput("p", "ID", "h2", "unlock", 900L, 1000L, 600L)))
        // an unlock code can never be turned into a removal code (or the other way round)
        assertNotEquals(base, String(EmergencyCode.signedInput("p", "ID", "h", "release", 900L, 1000L, 600L)))
    }

    @Test fun validityIsMeasuredOnTheServerClockWithSmallSkew() {
        val issued = 1_000_000L
        assertTrue(EmergencyCode.withinValidity(issued, issued, 600))
        assertTrue(EmergencyCode.withinValidity(issued + 600_000L, issued, 600))
        assertTrue(EmergencyCode.withinValidity(issued + 600_000L + 120_000L, issued, 600))      // inside skew
        assertFalse(EmergencyCode.withinValidity(issued + 600_000L + 120_001L, issued, 600))     // expired
        assertTrue(EmergencyCode.withinValidity(issued - 120_000L, issued, 600))                 // partner clock slightly ahead
        assertFalse(EmergencyCode.withinValidity(issued - 120_001L, issued, 600))                // issued "in the future"
    }
}

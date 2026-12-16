package com.shishir.appdns

import com.shishir.appdns.lock.TamperPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TamperPolicyTest {

    @Test fun rawEventsMapToRelayKinds() {
        assertEquals("private_dns_changed", TamperPolicy.canonicalKind("private_dns_changed:hostname"))
        assertEquals("private_dns_changed", TamperPolicy.canonicalKind("private_dns_changed:off"))
        assertEquals("invalid_answer", TamperPolicy.canonicalKind("invalid_grant"))
        assertEquals("invalid_answer", TamperPolicy.canonicalKind("invalid_release"))
        assertEquals("bad_codes", TamperPolicy.canonicalKind("bad_codes"))
    }

    @Test fun localOnlyNoiseIsNeverSent() {
        assertNull(TamperPolicy.canonicalKind("config_write_blocked"))
        assertNull(TamperPolicy.canonicalKind("apply_now_blocked"))
        assertNull(TamperPolicy.canonicalKind("bad_code"))       // single wrong guess; only the cooldown is reported
        assertNull(TamperPolicy.canonicalKind(""))
    }

    @Test fun firstReportIsAlwaysSent() = assertTrue(TamperPolicy.shouldSend(null, 5L, "adb_on"))

    @Test fun eventAlertsRepeatAfterThirtyMinutes() {
        val t0 = 1_000_000L
        assertFalse(TamperPolicy.shouldSend(t0, t0 + 29 * 60_000L, "private_dns_changed"))
        assertTrue(TamperPolicy.shouldSend(t0, t0 + 30 * 60_000L, "private_dns_changed"))
    }

    @Test fun stateAlertsRepeatOnlyEverySixHours() {
        val t0 = 1_000_000L
        assertFalse(TamperPolicy.shouldSend(t0, t0 + 5 * 60 * 60_000L, "adb_on"))
        assertTrue(TamperPolicy.shouldSend(t0, t0 + 6 * 60 * 60_000L, "adb_on"))
        assertFalse(TamperPolicy.shouldSend(t0, t0 + 60 * 60_000L, "permission_revoked"))
    }

    @Test fun aClockThatWentBackwardsAfterRebootAllowsASend() =
        assertTrue(TamperPolicy.shouldSend(9_000_000L, 1_000L, "adb_on"))
}

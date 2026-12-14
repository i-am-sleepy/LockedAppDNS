package com.shishir.appdns

import com.shishir.appdns.core.ExpectedDns
import com.shishir.appdns.core.PrivateDns
import com.shishir.appdns.data.AppRule
import com.shishir.appdns.data.Defaults
import com.shishir.appdns.data.DnsProfile
import com.shishir.appdns.data.ExitBehavior
import com.shishir.appdns.data.Prefs
import com.shishir.appdns.data.Snapshot
import com.shishir.appdns.lock.LeaseMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LockLogicTest {

    // ---- lease math -------------------------------------------------------------------------

    @Test fun countsDownOnSameBoot() =
        assertEquals(60_000L, LeaseMath.remainingMs(300_000, 1_000, 5, 241_000, 5))

    @Test fun expiresExactlyAtDuration() =
        assertEquals(0L, LeaseMath.remainingMs(300_000, 1_000, 5, 301_000, 5))

    @Test fun staysExpiredAfterwards() =
        assertEquals(0L, LeaseMath.remainingMs(300_000, 1_000, 5, 9_999_999, 5))

    @Test fun rebootEndsTheLeaseEvenIfClockLooksFine() =
        assertEquals(0L, LeaseMath.remainingMs(300_000, 1_000, 5, 2_000, 6))

    @Test fun elapsedGoingBackwardsFailsClosed() =
        assertEquals(0L, LeaseMath.remainingMs(300_000, 50_000, 5, 10_000, 5))

    @Test fun nonPositiveDurationIsNeverUnlocked() =
        assertEquals(0L, LeaseMath.remainingMs(0, 1_000, 5, 1_000, 5))

    @Test fun grantIsClamped() {
        assertEquals(1L, LeaseMath.clampGrant(0, 1_000))
        assertEquals(1L, LeaseMath.clampGrant(-5, 1_000))
        assertEquals(1_000L, LeaseMath.clampGrant(5_000, 1_000))
        assertEquals(500L, LeaseMath.clampGrant(500, 1_000))
    }

    // ---- expected DNS state -----------------------------------------------------------------

    private val nextdns = DnsProfile("nextdns", "NextDNS", "abc123.dns.nextdns.io")
    private fun snap(exit: Int, rules: List<AppRule> = listOf(AppRule("com.site", "nextdns")), default: String = "cloudflare") =
        Snapshot(Defaults.PROFILES + nextdns, rules, Prefs(exitBehavior = exit, defaultProfileId = default))

    @Test fun ruleAppExpectsItsProfile() =
        assertEquals(PrivateDns.MODE_HOST to "abc123.dns.nextdns.io", ExpectedDns.of(snap(ExitBehavior.OFF), "com.site"))

    @Test fun leavingRuleAppWithExitOffExpectsOff() =
        assertEquals(PrivateDns.MODE_OFF to null, ExpectedDns.of(snap(ExitBehavior.OFF), null))

    @Test fun exitDefaultExpectsDefaultProfile() =
        assertEquals(PrivateDns.MODE_HOST to "one.one.one.one", ExpectedDns.of(snap(ExitBehavior.DEFAULT), null))

    @Test fun exitDefaultWithMissingProfileFallsBackToAutomatic() =
        assertEquals(PrivateDns.MODE_AUTO to null, ExpectedDns.of(snap(ExitBehavior.DEFAULT, default = "gone"), null))

    @Test fun exitKeepIsNotEnforced() =
        assertNull(ExpectedDns.of(snap(ExitBehavior.KEEP), null))

    @Test fun disabledRuleFallsBackToExitState() =
        assertEquals(
            PrivateDns.MODE_OFF to null,
            ExpectedDns.of(snap(ExitBehavior.OFF, listOf(AppRule("com.site", "nextdns", enabled = false))), "com.site")
        )
}

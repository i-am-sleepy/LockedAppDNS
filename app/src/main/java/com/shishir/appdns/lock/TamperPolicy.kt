package com.shishir.appdns.lock

/** Which raw events become partner alerts, and how often (pure, unit-tested). */
object TamperPolicy {
    private const val HALF_HOUR = 30 * 60_000L
    private const val SIX_HOURS = 6 * 60 * 60_000L

    /** Maps an internal event name to the alert kind the relay accepts, or null if it is local-only noise. */
    fun canonicalKind(raw: String): String? = when {
        raw.startsWith("private_dns_changed") -> "private_dns_changed"
        raw == "invalid_grant" || raw == "invalid_release" -> "invalid_answer"
        raw == "bad_codes" -> "bad_codes"
        else -> null
    }

    fun cooldownMs(kind: String): Long = when (kind) {
        "adb_on", "permission_revoked" -> SIX_HOURS
        else -> HALF_HOUR
    }

    /** [lastSentAt] and [now] come from the same monotonic clock; a clock that went backwards (reboot) allows a send. */
    fun shouldSend(lastSentAt: Long?, now: Long, kind: String): Boolean =
        lastSentAt == null || now < lastSentAt || now - lastSentAt >= cooldownMs(kind)
}

package com.shishir.appdns.lock

/**
 * Pure lease arithmetic (no Android dependencies, unit-tested).
 *
 * A lease is anchored to the monotonic clock (SystemClock.elapsedRealtime) and the boot count at the
 * moment it was granted. Wall-clock time is never consulted, so changing the phone's date/time cannot
 * extend or shorten an unlock. A lease from a previous boot is always treated as expired (fail closed).
 */
object LeaseMath {

    fun remainingMs(
        durationMs: Long,
        anchorElapsed: Long,
        anchorBoot: Int,
        nowElapsed: Long,
        currentBoot: Int
    ): Long {
        if (durationMs <= 0L) return 0L
        if (anchorBoot != currentBoot) return 0L          // rebooted since the grant
        if (nowElapsed < anchorElapsed) return 0L         // impossible on one boot -> treat as reboot
        val left = durationMs - (nowElapsed - anchorElapsed)
        return if (left < 0L) 0L else left
    }

    fun clampGrant(requestedMs: Long, maxMs: Long): Long =
        if (requestedMs < 1L) 1L else if (requestedMs > maxMs) maxMs else requestedMs
}

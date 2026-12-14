package com.shishir.appdns.core

import com.shishir.appdns.data.ExitBehavior
import com.shishir.appdns.data.Snapshot

/**
 * The Private DNS state AppDNS expects right now. Used by the lock to revert manual changes.
 * Returns null when no state can be enforced (exit behavior "keep", or nothing to compare against).
 */
object ExpectedDns {

    fun of(snap: Snapshot, activeRulePkg: String?): Pair<String, String?>? {
        if (activeRulePkg != null) {
            val rule = snap.rulesByPkg[activeRulePkg]
            val profile = if (rule != null && rule.enabled) snap.profilesById[rule.profileId] else null
            if (profile != null) return PrivateDns.MODE_HOST to profile.host
        }
        return when (snap.prefs.exitBehavior) {
            ExitBehavior.OFF -> PrivateDns.MODE_OFF to null
            ExitBehavior.DEFAULT -> {
                val def = snap.profilesById[snap.prefs.defaultProfileId]
                if (def != null) PrivateDns.MODE_HOST to def.host else PrivateDns.MODE_AUTO to null
            }
            else -> null
        }
    }
}

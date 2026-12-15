package com.shishir.appdns.lock

import android.content.Context
import com.shishir.appdns.shared.DeviceKeys
import com.shishir.appdns.shared.PairingStorage

/**
 * Ends the pairing and removes the lock. Reached ONLY after a partner-signed release statement (or a
 * partner-signed release code) has been verified, so the owner cannot trigger it alone.
 */
object ReleaseManager {
    fun release(context: Context) {
        val app = context.applicationContext
        LockManager.disarmAfterRelease()                         // first: a crash later must never leave "armed without a partner"
        RequestStore.clear(app)
        PairingStorage(app, "appdns_pair_seal").clear()
        DeviceKeys.delete("appdns_lock_device")                  // the next pairing gets a fresh key
        UnlockRequests.reset()
    }
}

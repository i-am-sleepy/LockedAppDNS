package com.shishir.appdns.lock

import android.content.ComponentName
import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import com.shishir.appdns.core.AppDnsAccessibilityService
import com.shishir.appdns.core.PrivateDns
import com.shishir.appdns.core.Watchdog
import com.shishir.appdns.shared.Backend
import com.shishir.appdns.shared.PairingStorage
import com.shishir.appdns.shared.Relay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Detects what Android lets an app detect while armed, repairs what it can, and tells the partner.
 *  - accessibility switched off  -> switched back on (needs the secure-settings permission), partner told
 *  - secure-settings permission revoked -> cannot be repaired from inside the app, partner told
 *  - USB / wireless debugging on -> partner told
 *  - manual Private DNS change, bad emergency codes, forged answers -> partner told
 * Force-stop, clearing data and uninstalling cannot be detected here; the relay notices the silence.
 */
object TamperGuard {
    private lateinit var app: Context
    private var started = false
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lastSent = HashMap<String, Long>()
    private val debounced = Runnable { checkAsync(app) }

    @Synchronized
    fun start(context: Context) {
        if (started) return
        started = true
        app = context.applicationContext
        val cr = app.contentResolver
        val observer = object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean) {
                main.removeCallbacks(debounced)
                main.postDelayed(debounced, 400L)
            }
        }
        cr.registerContentObserver(Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES), false, observer)
        cr.registerContentObserver(Settings.Secure.getUriFor(Settings.Secure.ACCESSIBILITY_ENABLED), false, observer)
        for (key in listOf("adb_enabled", "adb_wifi_enabled", "development_settings_enabled")) {
            cr.registerContentObserver(Settings.Global.getUriFor(key), false, observer)
        }
    }

    fun checkAsync(context: Context) {
        val ctx = context.applicationContext
        scope.launch { try { check(ctx) } catch (_: Exception) {} }
    }

    /** Safe to call from anywhere: heartbeat worker, observers, relock. */
    fun check(context: Context) {
        val ctx = context.applicationContext
        val mode = LockManager.mode()
        if (mode == LockManager.Mode.DISARMED) return

        if (!Watchdog.isAccessibilityEnabled(ctx) && mode == LockManager.Mode.LOCKED) {
            // While unlocked the owner may change this; relocking runs this check again.
            report(ctx, if (tryEnableAccessibility(ctx)) "accessibility_restored" else "accessibility_off")
        }
        if (!PrivateDns.hasPermission(ctx)) report(ctx, "permission_revoked")
        if (debuggingOn(ctx)) report(ctx, "adb_on")
    }

    /** Raw events from LockManager.recordTamper. */
    fun onRaw(context: Context, raw: String) {
        if (LockManager.mode() == LockManager.Mode.DISARMED) return
        TamperPolicy.canonicalKind(raw)?.let { report(context, it) }
    }

    fun report(context: Context, kind: String) {
        val ctx = context.applicationContext
        val now = SystemClock.elapsedRealtime()
        synchronized(lastSent) {
            if (!TamperPolicy.shouldSend(lastSent[kind], now, kind)) return
            lastSent[kind] = now
        }
        scope.launch {
            var sent = false
            try {
                val pairing = PairingStorage(ctx, "appdns_pair_seal").load()
                if (pairing != null) {
                    Backend.ensureSignedIn()
                    sent = Relay.notify(pairing.pairId, "approver", "tamper", kind)
                }
            } catch (_: Exception) {}
            if (!sent) synchronized(lastSent) { lastSent.remove(kind) }     // try again at the next check
        }
    }

    /** Re-enables our own accessibility service. Works only while we still hold WRITE_SECURE_SETTINGS. */
    private fun tryEnableAccessibility(ctx: Context): Boolean {
        if (!PrivateDns.hasPermission(ctx)) return false
        return try {
            val cn = ComponentName(ctx, AppDnsAccessibilityService::class.java).flattenToString()
            val cr = ctx.contentResolver
            val current = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
            val parts = current.split(':').filter { it.isNotEmpty() }
            if (parts.none { it.equals(cn, ignoreCase = true) }) {
                Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, (parts + cn).joinToString(":"))
            }
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            Watchdog.isAccessibilityEnabled(ctx)
        } catch (_: Exception) {
            false
        }
    }

    private fun debuggingOn(ctx: Context): Boolean = try {
        val cr = ctx.contentResolver
        Settings.Global.getInt(cr, "adb_enabled", 0) == 1 || Settings.Global.getInt(cr, "adb_wifi_enabled", 0) == 1
    } catch (_: Exception) {
        false
    }
}

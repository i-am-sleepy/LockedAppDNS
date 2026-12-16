package com.shishir.appdns.lock

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import com.shishir.appdns.core.BootReceiver
import com.shishir.appdns.core.DnsEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey

/**
 * Local lock state machine (Phase 2).
 *
 *   DISARMED  - no lock configured; everything editable (fresh install).
 *   LOCKED    - armed, no active lease; config is read-only and manual DNS changes are reverted.
 *   UNLOCKED  - armed with a time-limited lease; expires on its own (monotonic clock).
 *
 * Fail-closed by design: "unlocked" is never stored as a flag, only computed from a lease that expires
 * by itself, so a crash, kill or reboot can never leave the app permanently unlocked. The record is
 * HMAC-sealed with a non-extractable Android Keystore key; a record that fails verification is treated
 * as armed + locked.
 *
 * [grant] is called only by UnlockRequests, after the partner's signed approval has been verified.
 * The only way out is a partner-signed release (see ReleaseManager); nothing in the UI can disarm.
 */
object LockManager {

    enum class Mode { DISARMED, LOCKED, UNLOCKED }
    data class Ui(val mode: Mode, val remainingMs: Long, val blocked: Int)

    const val ACTION_LOCK_TICK = "com.shishir.appdns.LOCK_TICK"
    const val MAX_GRANT_MS = 12L * 60 * 60 * 1000

    private const val TAG = "AppDnsLock"
    private const val PREFS = "appdns_lock"
    private const val K_REC = "rec"
    private const val K_BLOCKED = "blocked"
    private const val K_BLOCKED_LAST = "blocked_last"
    private const val KEYSTORE = "AndroidKeyStore"
    private const val ALIAS = "appdns_lock_seal"

    private data class Lease(val id: String, val durationMs: Long, val anchorElapsed: Long, val boot: Int)
    private data class Record(val armed: Boolean, val lease: Lease?)

    @Volatile private var inited = false
    @Volatile private var rec = Record(armed = false, lease = null)
    @Volatile private var blockedCount = 0
    @Volatile private var scheduledLeaseId: String? = null
    private var currentBoot = -1
    private lateinit var app: Context
    private val main = Handler(Looper.getMainLooper())
    private val tickRunnable = Runnable { tick() }

    private val _ui = MutableStateFlow(Ui(Mode.LOCKED, 0L, 0))
    val ui: StateFlow<Ui> = _ui.asStateFlow()

    // ---------------------------------------------------------------- lifecycle

    @Synchronized
    fun init(context: Context) {
        if (inited) return
        app = context.applicationContext
        currentBoot = try {
            Settings.Global.getInt(app.contentResolver, Settings.Global.BOOT_COUNT, -1)
        } catch (_: Exception) { -1 }
        blockedCount = prefs().getInt(K_BLOCKED, 0)
        val raw = prefs().getString(K_REC, null)
        rec = if (raw == null) {
            Record(armed = false, lease = null)
        } else {
            (try { decode(raw) } catch (_: Exception) { null })
                ?: Record(armed = true, lease = null).also {
                    Log.w(TAG, "lock record failed verification -> armed + locked")
                }
        }
        inited = true
        publish()
    }

    // ---------------------------------------------------------------- queries (cheap, lazy)

    fun mode(): Mode {
        if (!inited) return Mode.LOCKED                    // fail closed before init
        val r = rec
        if (!r.armed) return Mode.DISARMED
        val l = r.lease ?: return Mode.LOCKED
        return if (leaseLeft(l) > 0L) Mode.UNLOCKED else Mode.LOCKED
    }

    fun bootCount(): Int = currentBoot

    fun isLocked(): Boolean = mode() == Mode.LOCKED
    fun canModify(): Boolean = mode() != Mode.LOCKED

    fun remainingMs(): Long {
        val r = rec
        val l = r.lease ?: return 0L
        return if (r.armed) leaseLeft(l) else 0L
    }

    private fun leaseLeft(l: Lease): Long =
        LeaseMath.remainingMs(l.durationMs, l.anchorElapsed, l.boot, SystemClock.elapsedRealtime(), currentBoot)

    // ---------------------------------------------------------------- transitions

    /** DISARMED -> LOCKED. Phase 3 calls this when partner pairing completes. */
    @Synchronized
    fun arm(): Boolean {
        if (!inited || rec.armed) return false
        if (!commit(Record(armed = true, lease = null))) return false
        afterTransition()
        return true
    }

    /** LOCKED/UNLOCKED -> UNLOCKED for [durationMs]. Callers must have verified a signed approval first. */
    @Synchronized
    fun grant(durationMs: Long, grantId: String): Boolean {
        if (!inited || !rec.armed) return false
        val d = LeaseMath.clampGrant(durationMs, MAX_GRANT_MS)
        val lease = Lease(grantId, d, SystemClock.elapsedRealtime(), currentBoot)
        if (!commit(Record(armed = true, lease = lease))) return false
        scheduledLeaseId = null
        publish()
        scheduleNext()
        return true
    }

    /** UNLOCKED -> LOCKED early. */
    @Synchronized
    fun relock(): Boolean {
        if (!inited || !rec.armed || rec.lease == null) return false
        if (!commit(Record(armed = true, lease = null))) return false
        afterTransition()
        return true
    }

    /** ARMED -> DISARMED. Called only by ReleaseManager, after the partner's signed release was verified. */
    @Synchronized
    fun disarmAfterRelease(): Boolean {
        if (!inited || !rec.armed) return false
        if (!commit(Record(armed = false, lease = null))) return false
        scheduledLeaseId = null
        publish()
        scheduleNext()
        return true
    }

    /** Re-evaluates the lease. Safe to call at any time and from anywhere (UI, receiver, alarm, timer). */
    @Synchronized
    fun tick() {
        if (!inited) return
        val r = rec
        val l = r.lease
        if (l != null && leaseLeft(l) <= 0L) {
            // Expired (or stale after a reboot): clear it and restore protection.
            val cleared = r.copy(lease = null)
            if (!commit(cleared)) rec = cleared             // mode() already reports LOCKED either way
            afterTransition()
            return
        }
        publish()
        scheduleNext()
    }

    /** Counts a blocked edit / reverted DNS change. Phase 6 turns these into partner notifications. */
    @Synchronized
    fun recordTamper(kind: String) {
        if (!inited) return
        blockedCount++
        prefs().edit()
            .putInt(K_BLOCKED, blockedCount)
            .putString(K_BLOCKED_LAST, "$kind@${System.currentTimeMillis()}")
            .apply()
        Log.w(TAG, "blocked/tamper: $kind")
        publish()
        TamperGuard.onRaw(app, kind)
    }

    // ---------------------------------------------------------------- internals

    private fun afterTransition() {
        scheduledLeaseId = null
        publish()
        scheduleNext()
        try {
            DnsEngine.get(app).enforceNow()
        } catch (e: Exception) {
            Log.w(TAG, "enforceNow failed", e)
        }
    }

    private fun publish() {
        _ui.value = Ui(mode(), remainingMs(), blockedCount)
    }

    private fun scheduleNext() {
        main.removeCallbacks(tickRunnable)
        try {
            val am = app.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val pi = PendingIntent.getBroadcast(
                app, 7,
                Intent(app, BootReceiver::class.java).setAction(ACTION_LOCK_TICK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val lease = rec.lease
            if (mode() == Mode.UNLOCKED && lease != null) {
                val rem = remainingMs()
                main.postDelayed(tickRunnable, rem + 100L)               // exact while the process lives
                if (scheduledLeaseId != lease.id) {                      // backup if the process is killed
                    am.setAndAllowWhileIdle(
                        AlarmManager.ELAPSED_REALTIME_WAKEUP,
                        SystemClock.elapsedRealtime() + rem + 500L, pi
                    )
                    scheduledLeaseId = lease.id
                }
            } else {
                am.cancel(pi)
                scheduledLeaseId = null
            }
        } catch (e: Exception) {
            Log.w(TAG, "schedule failed", e)
        }
    }

    private fun prefs() = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun commit(next: Record): Boolean = try {
        val ok = prefs().edit().putString(K_REC, encode(next)).commit()
        if (ok) rec = next
        ok
    } catch (e: Exception) {
        Log.e(TAG, "persist failed", e)
        false
    }

    // ---------------------------------------------------------------- sealed record (Keystore HMAC)

    private fun encode(r: Record): String {
        val o = JSONObject().put("v", 1).put("armed", r.armed)
        r.lease?.let {
            o.put("lease", JSONObject()
                .put("id", it.id).put("dur", it.durationMs)
                .put("el", it.anchorElapsed).put("boot", it.boot))
        }
        val body = Base64.encodeToString(o.toString().toByteArray(), Base64.NO_WRAP)
        val sig = Base64.encodeToString(mac(body.toByteArray()), Base64.NO_WRAP)
        return "$body.$sig"
    }

    private fun decode(s: String): Record? {
        val i = s.indexOf('.')
        if (i <= 0) return null
        val body = s.substring(0, i)
        val sig = Base64.decode(s.substring(i + 1), Base64.NO_WRAP)
        if (!MessageDigest.isEqual(mac(body.toByteArray()), sig)) return null
        val o = JSONObject(String(Base64.decode(body, Base64.NO_WRAP)))
        if (o.optInt("v") != 1) return null
        val lease = o.optJSONObject("lease")?.let {
            Lease(it.getString("id"), it.getLong("dur"), it.getLong("el"), it.getInt("boot"))
        }
        return Record(o.getBoolean("armed"), lease)
    }

    private fun mac(data: ByteArray): ByteArray {
        val m = Mac.getInstance("HmacSHA256")
        m.init(sealKey())
        return m.doFinal(data)
    }

    private fun sealKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, KEYSTORE)
        kg.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN).build())
        return kg.generateKey()
    }
}

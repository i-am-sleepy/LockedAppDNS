package com.shishir.appdns

import android.app.Application
import com.shishir.appdns.core.BootReceiver
import com.shishir.appdns.core.DnsEngine
import com.shishir.appdns.core.Watchdog
import com.shishir.appdns.lock.Heartbeat
import com.shishir.appdns.lock.HeartbeatWorker
import com.shishir.appdns.lock.LockManager
import com.shishir.appdns.lock.TamperGuard
import com.shishir.appdns.lock.UnlockRequests

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        LockManager.init(this)
        DnsEngine.init(this)
        Watchdog.ensureChannels(this)
        BootReceiver.schedulePeriodicCheck(this)
        LockManager.tick()
        UnlockRequests.resume(this)
        UnlockRequests.syncToken(this)
        TamperGuard.start(this)
        HeartbeatWorker.schedule(this)
        Heartbeat.beatAsync(this)
    }
}
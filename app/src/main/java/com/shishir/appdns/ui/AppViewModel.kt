package com.shishir.appdns.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.shishir.appdns.core.DnsEngine
import com.shishir.appdns.core.Watchdog
import com.shishir.appdns.data.AppEntry
import com.shishir.appdns.data.AppRule
import com.shishir.appdns.data.AppsRepo
import com.shishir.appdns.data.DnsProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID

class AppViewModel(app: Application) : AndroidViewModel(app) {

    val engine = DnsEngine.get(app)
    val store = engine.store

    private val _status = MutableStateFlow(Watchdog.check(app))
    val status: StateFlow<Watchdog.Status> = _status.asStateFlow()

    private val _apps = MutableStateFlow<List<AppEntry>>(emptyList())
    val apps: StateFlow<List<AppEntry>> = _apps.asStateFlow()

    private val _loadingApps = MutableStateFlow(false)
    val loadingApps: StateFlow<Boolean> = _loadingApps.asStateFlow()

    init {
        viewModelScope.launch {
            _apps.value = AppsRepo.load(app)
        }
    }

    fun refreshStatus() {
        _status.value = Watchdog.check(getApplication())
        engine.refresh()
    }

    fun reloadApps() {
        viewModelScope.launch {
            _loadingApps.value = true
            _apps.value = AppsRepo.load(getApplication(), force = true)
            _loadingApps.value = false
        }
    }

    fun setRule(pkg: String, profileId: String?) {
        if (profileId == null) store.removeRule(pkg)
        else store.saveRule(AppRule(pkg, profileId))
        engine.reapply()
    }

    fun toggleRule(pkg: String, enabled: Boolean) {
        val rule = store.current.rulesByPkg[pkg] ?: return
        store.saveRule(rule.copy(enabled = enabled))
        engine.reapply()
    }

    fun addProfile(name: String, host: String): DnsProfile {
        val profile = DnsProfile(UUID.randomUUID().toString(), name.trim(), host.trim())
        store.upsertProfile(profile)
        return profile
    }

    fun updateProfile(profile: DnsProfile) {
        store.upsertProfile(profile)
        engine.reapply()
    }

    fun deleteProfile(id: String) {
        store.deleteProfile(id)
        engine.reapply()
    }

    fun setDefaultProfile(id: String) {
        store.setPrefs { it.copy(defaultProfileId = id) }
    }

    fun resetApp() {
        store.reset()
        engine.reapply()
    }
}

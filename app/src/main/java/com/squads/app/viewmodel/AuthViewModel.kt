package com.squads.app.viewmodel

import android.app.Activity
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil3.ImageLoader
import com.squads.app.auth.AuthManager
import com.squads.app.data.NetworkMonitor
import com.squads.app.data.TeamsApiClient
import com.squads.app.data.TeamsTenant
import com.squads.app.data.TrouterClient
import com.squads.app.data.calendar.CalendarSyncScheduler
import com.squads.app.data.db.SquadsDatabase
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class AuthViewModel
    @Inject
    constructor(
        private val authManager: AuthManager,
        private val apiClient: TeamsApiClient,
        private val imageLoader: ImageLoader,
        private val database: SquadsDatabase,
        private val networkMonitor: NetworkMonitor,
        private val calendarSync: CalendarSyncScheduler,
        private val trouterClient: TrouterClient,
    ) : ViewModel() {
        val isAuthenticated = authManager.isAuthenticated
        val userName = authManager.userName
        val deviceCodeState = authManager.deviceCodeState
        val isOnline = networkMonitor.isOnline
        val myUserId = apiClient.myUserId
        val activeTenantId = authManager.activeTenantId
        val activeTenantName = authManager.activeTenantName
        val tenantSwitchVersion = authManager.tenantSwitchVersion

        private val _isLoggingOut = MutableStateFlow(false)
        val isLoggingOut: StateFlow<Boolean> = _isLoggingOut

        private val _tenants = MutableStateFlow<List<TeamsTenant>>(emptyList())
        val tenants: StateFlow<List<TeamsTenant>> = _tenants

        private val _isSwitchingTenant = MutableStateFlow(false)
        val isSwitchingTenant: StateFlow<Boolean> = _isSwitchingTenant

        private val _tenantError = MutableStateFlow<String?>(null)
        val tenantError: StateFlow<String?> = _tenantError

        val isDemoMode: Boolean
            get() = authManager.isDemoMode

        fun requestCode() {
            viewModelScope.launch { authManager.requestDeviceCodeLogin() }
        }

        fun openBrowserAndPoll(activity: Activity) {
            viewModelScope.launch {
                apiClient.activate()
                authManager.openBrowserAndPoll(activity)
            }
        }

        fun mockLogin() {
            apiClient.activate()
            authManager.mockLogin()
        }

        init {
            // A session also ends without logout(), when the refresh token expires or is revoked.
            // Wiping here also covers a process killed before that wipe finished.
            viewModelScope.launch {
                isAuthenticated.collectLatest { authenticated ->
                    if (!authenticated && !_isLoggingOut.value) {
                        _tenants.value = emptyList()
                        clearStoredData()
                    } else if (authenticated) {
                        loadTenants()
                    }
                }
            }
        }

        fun loadTenants() {
            viewModelScope.launch {
                try {
                    val list = apiClient.listTenants()
                    _tenants.value = list
                    // Fill in home org name on first load if not yet stored
                    if (activeTenantName.value == null && activeTenantId.value == null) {
                        val home = list.firstOrNull { !it.isGuest }
                        if (home != null) {
                            authManager.updateActiveTenantName(home.name)
                        }
                    }
                } catch (e: Exception) {
                    Log.w("AuthViewModel", "Failed to load tenants: ${e.message}")
                }
            }
        }

        fun switchTenant(tenant: TeamsTenant) {
            val targetId = if (tenant.isGuest) tenant.id else null
            if (targetId == activeTenantId.value || _isSwitchingTenant.value) return
            viewModelScope.launch {
                _isSwitchingTenant.value = true
                _tenantError.value = null
                try {
                    // Verify token exchange for the target tenant before clearing current data.
                    apiClient.verifyTenantAccess(targetId)
                    trouterClient.stop()
                    apiClient.clearForTenantSwitch()
                    withContext(Dispatchers.IO) {
                        database.clearAllTables()
                    }
                    imageLoader.memoryCache?.clear()
                    authManager.setActiveTenant(targetId, tenant.name)
                } catch (e: Exception) {
                    Log.w("AuthViewModel", "Switch tenant failed: ${e.message}")
                    _tenantError.value = e.message ?: "Could not switch organization"
                } finally {
                    _isSwitchingTenant.value = false
                }
            }
        }

        fun clearTenantError() {
            _tenantError.value = null
        }

        fun logout() {
            viewModelScope.launch {
                _isLoggingOut.value = true
                try {
                    // End the session first: polling stops, so it cannot write chats after the wipe.
                    apiClient.clearAll()
                    authManager.logout()
                    clearStoredData()
                } finally {
                    _isLoggingOut.value = false
                }
            }
        }

        private suspend fun clearStoredData() {
            withContext(Dispatchers.IO) {
                coroutineScope {
                    val dbJob = async { database.clearAllTables() }
                    val cacheJob = async { imageLoader.diskCache?.clear() }
                    val calendarJob = async { calendarSync.disable() }
                    dbJob.await()
                    cacheJob.await()
                    calendarJob.await()
                }
            }
            imageLoader.memoryCache?.clear()
        }

        fun resetState() = authManager.resetState()
    }

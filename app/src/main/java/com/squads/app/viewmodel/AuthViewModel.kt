package com.squads.app.viewmodel

import android.app.Activity
import android.content.Context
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
import com.squads.app.data.push.ChatNotifier
import com.squads.app.data.push.PushSettings
import com.squads.app.data.push.TrouterPushService
import com.squads.app.ui.mail.MailAttachmentHelper
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import javax.inject.Inject

@HiltViewModel
class AuthViewModel
    @Inject
    constructor(
        @param:ApplicationContext private val appContext: Context,
        private val authManager: AuthManager,
        private val apiClient: TeamsApiClient,
        private val imageLoader: ImageLoader,
        private val database: SquadsDatabase,
        private val networkMonitor: NetworkMonitor,
        private val calendarSync: CalendarSyncScheduler,
        private val calls: com.squads.app.CallLifecycle,
        private val trouterClient: TrouterClient,
        private val chatNotifier: ChatNotifier,
        private val pushSettings: PushSettings,
    ) : ViewModel() {
        val isAuthenticated = authManager.isAuthenticated
        val userName = authManager.userName
        val deviceCodeState = authManager.deviceCodeState
        val isOnline = networkMonitor.isOnline
        val myUserId = apiClient.myUserId
        val homeUserId = apiClient.homeUserId
        val activeTenantId = authManager.activeTenantId
        val homeTenantId = authManager.homeTenantId
        val activeTenantName = authManager.activeTenantName
        val tenantSwitchVersion = authManager.tenantSwitchVersion

        private val _isLoggingOut = MutableStateFlow(false)
        val isLoggingOut: StateFlow<Boolean> = _isLoggingOut

        private val _tenants = MutableStateFlow<List<TeamsTenant>>(emptyList())
        val tenants: StateFlow<List<TeamsTenant>> = _tenants

        private val _isSwitchingTenant = MutableStateFlow(false)
        val isSwitchingTenant: StateFlow<Boolean> = _isSwitchingTenant

        private var verifyingTenant = false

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
                        TrouterPushService.stop(appContext)
                        chatNotifier.cancelAll()
                        calls.teardownOnLogout()
                        clearStoredData()
                    } else if (authenticated) {
                        loadTenants()
                    }
                }
            }
            viewModelScope.launch {
                apiClient.guestTenantRevoked.collect {
                    fallbackToHomeTenant()
                }
            }
        }

        fun loadTenants() {
            viewModelScope.launch {
                try {
                    val list = apiClient.listTenants()
                    _tenants.value = list
                    val home = resolveHomeTenant(list)
                    if (home != null && homeTenantId.value == null) {
                        authManager.setHomeTenantId(home.id)
                    }
                    if (activeTenantName.value == null && activeTenantId.value == null && home != null) {
                        authManager.updateActiveTenantName(home.name)
                    }
                } catch (e: Exception) {
                    Log.w("AuthViewModel", "Failed to load tenants: ${e.message}")
                }
            }
        }

        private fun resolveHomeTenant(list: List<TeamsTenant>): TeamsTenant? {
            val knownHomeId = homeTenantId.value
            if (knownHomeId != null) {
                list.firstOrNull { it.id.equals(knownHomeId, ignoreCase = true) }?.let { return it }
            }
            return list.firstOrNull { !it.isGuest }
        }

        fun switchTenant(tenant: TeamsTenant) {
            val homeId = homeTenantId.value ?: _tenants.value.firstOrNull { !it.isGuest }?.id
            val isHome = homeId != null && tenant.id.equals(homeId, ignoreCase = true)
            val targetId = if (isHome) null else tenant.id
            if (targetId == activeTenantId.value || _isSwitchingTenant.value || verifyingTenant) return

            viewModelScope.launch {
                verifyingTenant = true
                _tenantError.value = null
                try {
                    // Verify access before unmounting MainApp or wiping local state.
                    apiClient.verifyTenantAccess(targetId)
                } catch (e: Exception) {
                    Log.w("AuthViewModel", "Tenant access verification failed: ${e.javaClass.simpleName}")
                    _tenantError.value = "Could not switch to this organization."
                    verifyingTenant = false
                    return@launch
                }

                _isSwitchingTenant.value = true
                try {
                    applyTenantSwitch(targetId, tenant.name, tenant.userId)
                } catch (e: Exception) {
                    Log.w("AuthViewModel", "Switch tenant failed: ${e.javaClass.simpleName}")
                    apiClient.activate()
                    _tenantError.value = "Could not switch to this organization."
                } finally {
                    verifyingTenant = false
                    _isSwitchingTenant.value = false
                }
            }
        }

        private suspend fun fallbackToHomeTenant() {
            if (activeTenantId.value == null || _isSwitchingTenant.value) return
            _isSwitchingTenant.value = true
            try {
                val homeName = resolveHomeTenant(_tenants.value)?.name
                applyTenantSwitch(targetId = null, tenantName = homeName, userId = null)
                _tenantError.value = "Lost access to that organization. Returned to your home organization."
            } catch (e: Exception) {
                Log.w("AuthViewModel", "Fallback to home tenant failed: ${e.javaClass.simpleName}")
                apiClient.activate()
            } finally {
                _isSwitchingTenant.value = false
            }
        }

        private suspend fun applyTenantSwitch(
            targetId: String?,
            tenantName: String?,
            userId: String?,
        ) {
            // Cancel in-flight ViewModel polls and Trouter before wiping Room/caches.
            calls.teardownOnLogout()
            authManager.notifyTenantSwitchStarting()
            yield()
            trouterClient.stop()
            chatNotifier.cancelAll()
            apiClient.clearForTenantSwitch()
            withContext(Dispatchers.IO) {
                MailAttachmentHelper.clearCache(appContext.cacheDir)
                database.clearAllTables()
            }
            imageLoader.memoryCache?.clear()
            apiClient.activate()
            authManager.setActiveTenant(targetId, tenantName, userId)
            if (pushSettings.enabled.value && !authManager.isDemoMode) {
                TrouterPushService.start(appContext)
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
                    TrouterPushService.stop(appContext)
                    chatNotifier.cancelAll()
                    calls.teardownOnLogout()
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
                MailAttachmentHelper.clearCache(appContext.cacheDir)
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

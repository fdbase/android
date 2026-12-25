package com.fdbase.mobile.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fdbase.mobile.core.common.AppResult
import com.fdbase.mobile.core.database.OfflineCacheStore
import com.fdbase.mobile.core.model.ServerProfile
import com.fdbase.mobile.core.model.ThemeMode
import com.fdbase.mobile.core.network.FdbaseApiClient
import com.fdbase.mobile.core.network.ServerEndpoint
import com.fdbase.mobile.core.security.CredentialVault
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class SettingsViewModel(
    private val endpoint: ServerEndpoint,
    private val apiClient: FdbaseApiClient,
    private val credentialVault: CredentialVault,
    private val offlineCacheStore: OfflineCacheStore,
    private val themePreferenceStore: ThemePreferenceStore,
    private val appVersion: String = "0.1.0",
    private val apiVersion: String = "v1",
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        SettingsUiState(
            appVersion = appVersion,
            apiVersion = apiVersion,
        ),
    )
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    private val _effects = Channel<SettingsEffect>(Channel.BUFFERED)
    val effects: Flow<SettingsEffect> = _effects.receiveAsFlow()

    init {
        viewModelScope.launch {
            themePreferenceStore.themeMode.collect { mode ->
                _uiState.update { it.copy(themeMode = mode) }
            }
        }
    }

    fun load() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingSessions = true, error = null) }
            val servers = offlineCacheStore.listServerProfiles()
            val active = offlineCacheStore.getActiveServerProfile()
                ?: servers.firstOrNull { it.id == endpoint.serverId }
                ?: ServerProfile(
                    id = endpoint.serverId,
                    name = endpoint.baseUrl,
                    baseUrl = endpoint.baseUrl,
                    isActive = true,
                )

            val serverVersion = active.serverVersion.orEmpty().ifBlank {
                apiClient.fetchCapabilities(endpoint.baseUrl).getOrNull()?.serverVersion.orEmpty()
            }

            val summary = buildDiagnosticSummary(
                appVersion = appVersion,
                serverVersion = serverVersion,
                apiVersion = apiVersion,
                serverId = endpoint.serverId,
                baseUrl = endpoint.baseUrl,
            )

            _uiState.update {
                it.copy(
                    activeServer = active,
                    servers = servers.toImmutableList(),
                    serverVersion = serverVersion,
                    diagnosticSummary = summary,
                )
            }

            when (val sessionsResult = apiClient.listAuthSessions(endpoint)) {
                is AppResult.Success -> {
                    _uiState.update {
                        it.copy(
                            sessions = sessionsResult.value.toImmutableList(),
                            isLoadingSessions = false,
                            error = null,
                        )
                    }
                }

                is AppResult.Failure -> {
                    _uiState.update {
                        it.copy(
                            isLoadingSessions = false,
                            error = sessionsResult.error,
                        )
                    }
                }
            }
        }
    }

    fun selectThemeMode(mode: ThemeMode) {
        viewModelScope.launch {
            themePreferenceStore.setThemeMode(mode)
            _uiState.update { it.copy(themeMode = mode) }
        }
    }

    fun switchServer(serverId: String) {
        if (serverId == endpoint.serverId) return
        viewModelScope.launch {
            offlineCacheStore.setActiveServer(serverId)
            val target = offlineCacheStore.listServerProfiles().firstOrNull { it.id == serverId }
            if (target != null) {
                _uiState.update { it.copy(activeServer = target) }
                _effects.send(SettingsEffect.ServerSwitched(target))
            }
        }
    }

    fun requestAddServer() {
        viewModelScope.launch {
            _effects.send(SettingsEffect.AddServerRequested)
        }
    }

    fun revokeSession(sessionId: String) {
        viewModelScope.launch {
            when (val result = apiClient.revokeAuthSession(endpoint, sessionId)) {
                is AppResult.Success -> {
                    _uiState.update { state ->
                        state.copy(
                            sessions = state.sessions.filterNot { it.id == sessionId }.toImmutableList(),
                            feedbackMessage = "已下线该登录设备",
                            error = null,
                        )
                    }
                }

                is AppResult.Failure -> {
                    _uiState.update { it.copy(error = result.error) }
                }
            }
        }
    }

    fun logout() {
        if (_uiState.value.isLoggingOut) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoggingOut = true, error = null) }
            // Best-effort remote logout; always wipe local credentials & offline cache cleanly
            runCatching { apiClient.logout(endpoint) }
            credentialVault.clearServer(endpoint.serverId)
            offlineCacheStore.wipeServer(endpoint.serverId)
            offlineCacheStore.removeServerProfile(endpoint.serverId)
            _uiState.update { it.copy(isLoggingOut = false) }
            _effects.send(SettingsEffect.LoggedOut)
        }
    }

    fun copyDiagnosticSummary() {
        val summary = _uiState.value.diagnosticSummary
        if (summary.isBlank()) return
        viewModelScope.launch {
            _effects.send(SettingsEffect.CopyDiagnostic(summary))
            _uiState.update { it.copy(feedbackMessage = "已复制诊断摘要") }
        }
    }

    fun clearError() {
        _uiState.update { it.copy(error = null) }
    }

    private fun buildDiagnosticSummary(
        appVersion: String,
        serverVersion: String,
        apiVersion: String,
        serverId: String,
        baseUrl: String,
    ): String = buildString {
        appendLine("FDBase Android Diagnostic")
        appendLine("app_version=$appVersion")
        appendLine("server_version=${serverVersion.ifBlank { "unknown" }}")
        appendLine("api_version=$apiVersion")
        appendLine("server_id=$serverId")
        append("server_origin=$baseUrl")
    }
}

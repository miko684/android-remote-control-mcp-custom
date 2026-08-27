package com.danielealbano.androidremotecontrolmcp.ui.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.danielealbano.androidremotecontrolmcp.data.model.GroupPeer
import com.danielealbano.androidremotecontrolmcp.data.model.ServerConfig
import com.danielealbano.androidremotecontrolmcp.data.repository.SettingsRepository
import com.danielealbano.androidremotecontrolmcp.di.IoDispatcher
import com.danielealbano.androidremotecontrolmcp.services.p2p.P2pConnectivityService
import com.danielealbano.androidremotecontrolmcp.services.p2p.P2pEndpoint
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class P2pSettingsViewModel
    @Inject
    constructor(
        private val settingsRepository: SettingsRepository,
        private val p2pConnectivityService: P2pConnectivityService,
        @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    ) : ViewModel() {
        private val _config = MutableStateFlow(ServerConfig())
        val config: StateFlow<ServerConfig> = _config.asStateFlow()

        private val _stunText = MutableStateFlow("")
        val stunText: StateFlow<String> = _stunText.asStateFlow()

        private val _stunError = MutableStateFlow<String?>(null)
        val stunError: StateFlow<String?> = _stunError.asStateFlow()

        private val _endpoint = p2pConnectivityService.endpointState
        val endpoint: StateFlow<P2pEndpoint> = _endpoint

        init {
            viewModelScope.launch(ioDispatcher) {
                settingsRepository.serverConfig.collect { value ->
                    _config.value = value
                    _stunText.value = value.stunServers.joinToString("\n")
                }
            }
        }

        fun updateStunText(value: String) {
            _stunText.value = value
            _stunError.value = null
        }

        fun updateP2pEnabled(enabled: Boolean) {
            viewModelScope.launch(ioDispatcher) {
                settingsRepository.updateP2pEnabled(enabled)
                p2pConnectivityService.reloadFromSettings()
            }
        }

        fun saveStunServers() {
            val servers = _stunText.value.lines().map(String::trim).filter(String::isNotBlank).distinct()
            val invalid = servers.firstOrNull { !isValidStunServer(it) }
            if (invalid != null) {
                _stunError.value = "Invalid STUN server: $invalid (use host:port)"
                return
            }
            if (servers.isEmpty()) {
                _stunError.value = "At least one STUN server is required"
                return
            }
            viewModelScope.launch(ioDispatcher) {
                settingsRepository.updateStunServers(servers)
                p2pConnectivityService.reloadFromSettings()
            }
        }

        fun resetStunDefaults() {
            updateStunText(ServerConfig.DEFAULT_STUN_SERVERS.joinToString("\n"))
            saveStunServers()
        }

        fun refreshP2p() {
            viewModelScope.launch(ioDispatcher) { p2pConnectivityService.reloadFromSettings() }
        }

        fun addPeer(id: String, url: String, token: String): Boolean {
            if (id.isBlank() || url.isBlank() || token.isBlank()) return false
            val peer = GroupPeer(id.trim(), url.trim(), token.trim())
            viewModelScope.launch(ioDispatcher) {
                settingsRepository.updateGroupPeers(
                    _config.value.groupPeers.filterNot { it.id == peer.id } + peer,
                )
            }
            return true
        }

        fun removePeer(id: String) {
            viewModelScope.launch(ioDispatcher) {
                settingsRepository.updateGroupPeers(_config.value.groupPeers.filterNot { it.id == id })
            }
        }

        private fun isValidStunServer(value: String): Boolean {
            val separator = value.lastIndexOf(':')
            val port = value.substringAfterLast(':', "").toIntOrNull()
            return separator > 0 && separator < value.lastIndex && port in 1..65535
        }
    }

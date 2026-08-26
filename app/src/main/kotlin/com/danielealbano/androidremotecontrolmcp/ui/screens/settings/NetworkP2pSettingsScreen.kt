@file:Suppress("FunctionNaming", "LongMethod")

package com.danielealbano.androidremotecontrolmcp.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.danielealbano.androidremotecontrolmcp.R
import com.danielealbano.androidremotecontrolmcp.ui.viewmodels.P2pSettingsViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NetworkP2pSettingsScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: P2pSettingsViewModel = hiltViewModel(),
) {
    val config by viewModel.config.collectAsStateWithLifecycle()
    val stunText by viewModel.stunText.collectAsStateWithLifecycle()
    val stunError by viewModel.stunError.collectAsStateWithLifecycle()
    val endpoint by viewModel.endpoint.collectAsStateWithLifecycle()
    var peerId by remember { mutableStateOf("") }
    var peerUrl by remember { mutableStateOf("") }
    var peerToken by remember { mutableStateOf("") }
    var peerError by remember { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text(stringResource(R.string.settings_network_p2p_title)) },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                }
            },
            windowInsets = WindowInsets(0),
        )
        Column(
            modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.settings_network_p2p_intro), style = MaterialTheme.typography.bodyMedium)

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.p2p_enable_label), style = MaterialTheme.typography.titleMedium)
                            Text(stringResource(R.string.p2p_enable_supporting), style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(checked = config.p2pEnabled, onCheckedChange = viewModel::updateP2pEnabled)
                    }
                    Text(
                        text = if (endpoint.ready) {
                            stringResource(
                                R.string.p2p_endpoint_ready,
                                endpoint.publicIp ?: "?",
                                endpoint.publicPort ?: endpoint.localPort,
                                endpoint.stunServer ?: "-",
                            )
                        } else {
                            stringResource(R.string.p2p_endpoint_not_ready)
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedButton(onClick = viewModel::refreshP2p, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.p2p_refresh_button))
                    }
                }
            }

            Text(stringResource(R.string.p2p_stun_section_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.p2p_stun_section_supporting), style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(
                value = stunText,
                onValueChange = viewModel::updateStunText,
                label = { Text(stringResource(R.string.p2p_stun_servers_label)) },
                supportingText = { Text(stunError ?: stringResource(R.string.p2p_stun_servers_hint)) },
                isError = stunError != null,
                minLines = 3,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = viewModel::saveStunServers, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.p2p_save_button))
                }
                OutlinedButton(onClick = viewModel::resetStunDefaults, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.p2p_reset_button))
                }
            }

            Text(stringResource(R.string.group_control_section_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.group_control_section_supporting), style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(
                value = peerId,
                onValueChange = { peerId = it; peerError = false },
                label = { Text(stringResource(R.string.group_peer_id_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = peerUrl,
                onValueChange = { peerUrl = it; peerError = false },
                label = { Text(stringResource(R.string.group_peer_url_label)) },
                placeholder = { Text("http://192.168.0.207:8080/mcp") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = peerToken,
                onValueChange = { peerToken = it; peerError = false },
                label = { Text(stringResource(R.string.group_peer_token_label)) },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            if (peerError) Text(stringResource(R.string.group_peer_error), color = MaterialTheme.colorScheme.error)
            Button(
                onClick = {
                    if (viewModel.addPeer(peerId, peerUrl, peerToken)) {
                        peerId = ""
                        peerUrl = ""
                        peerToken = ""
                    } else {
                        peerError = true
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.group_add_peer_button)) }

            if (config.groupPeers.isEmpty()) {
                Text(stringResource(R.string.group_no_peers), style = MaterialTheme.typography.bodySmall)
            } else {
                config.groupPeers.forEach { peer ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(peer.id, style = MaterialTheme.typography.titleSmall)
                                Text(peer.url, style = MaterialTheme.typography.bodySmall)
                            }
                            TextButton(onClick = { viewModel.removePeer(peer.id) }) {
                                Text(stringResource(R.string.group_remove_peer_button))
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            Text(stringResource(R.string.group_tool_note), style = MaterialTheme.typography.bodySmall)
        }
    }
}

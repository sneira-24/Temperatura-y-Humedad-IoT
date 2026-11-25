package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.components.BidirectionalControlCard
import com.example.ui.components.BrokerConnectionCard
import com.example.ui.components.HistorialLecturasCard
import com.example.ui.components.QuickTestingCard
import com.example.ui.components.TarjetaTelemetria
import com.example.ui.theme.MyApplicationTheme
import com.example.viewmodel.TelemetriaScreenUiState
import com.example.viewmodel.TelemetriaViewModel

class MainActivity : ComponentActivity() {

    private val viewModel: TelemetriaViewModel by viewModels()

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            MyApplicationTheme {
                val screenState by viewModel.screenState.collectAsStateWithLifecycle()
                var showTokenDialog by rememberSaveable { mutableStateOf(false) }

                Scaffold(
                    modifier = Modifier.fillMaxSize(),
                    topBar = {
                        CenterAlignedTopAppBar(
                            title = {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Sensors,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(20.dp)
                                        )
                                        Text(
                                            text = stringResource(id = R.string.app_name),
                                            fontWeight = FontWeight.Bold,
                                            style = MaterialTheme.typography.titleMedium
                                        )
                                    }
                                    Text(
                                        text = stringResource(id = R.string.subtitle_appbar),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            },
                            actions = {
                                IconButton(
                                    onClick = { showTokenDialog = true },
                                    modifier = Modifier.testTag("appbar_btn_token")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Key,
                                        contentDescription = stringResource(id = R.string.cd_configure_token),
                                        tint = if (screenState.telemetria.isTokenConfigured) {
                                            Color(0xFF10B981)
                                        } else {
                                            Color(0xFFF59E0B)
                                        }
                                    )
                                }
                                IconButton(
                                    onClick = { viewModel.reconnect() },
                                    modifier = Modifier.testTag("appbar_btn_reconnect")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Refresh,
                                        contentDescription = stringResource(id = R.string.cd_reconnect_mqtt),
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            },
                            colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                                containerColor = MaterialTheme.colorScheme.surface
                            )
                        )
                    }
                ) { innerPadding ->
                    TelemetriaMainScreen(
                        screenState = screenState,
                        showTokenDialog = showTokenDialog,
                        onShowTokenDialogChange = { showTokenDialog = it },
                        onSaveAuthToken = { viewModel.updateAuthToken(it) },
                        onClearAuthToken = { viewModel.clearAuthToken() },
                        onReconnect = { viewModel.reconnect() },
                        onUpdateTopic = { viewModel.updateTopic(it) },
                        onSendActuator = { viewModel.sendActuatorCommand(it) },
                        onSendThreshold = { viewModel.sendThresholdCommand(it) },
                        onSendHumidityThreshold = { viewModel.sendHumidityThresholdCommand(it) },
                        onSendPing = { viewModel.sendPingCommand() },
                        onSendUnknownCommandTest = { viewModel.sendUnknownCommandTest() },
                        onSendOutOfRangeTest = { viewModel.sendOutOfRangeTest() },
                        onSendNormal = { viewModel.sendTestNormal() },
                        onSendAlert = { viewModel.sendTestAlerta() },
                        onToggleAutoSimulation = { viewModel.toggleAutoSimulation() },
                        onClearHistorial = { viewModel.clearHistorial() },
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    )
                }
            }
        }
    }
}

@Composable
fun TelemetriaMainScreen(
    screenState: TelemetriaScreenUiState,
    showTokenDialog: Boolean,
    onShowTokenDialogChange: (Boolean) -> Unit,
    onSaveAuthToken: (String) -> Boolean,
    onClearAuthToken: () -> Unit,
    onReconnect: () -> Unit,
    onUpdateTopic: (String) -> Unit,
    onSendActuator: (Boolean) -> Unit,
    onSendThreshold: (Double) -> Unit,
    onSendHumidityThreshold: (Double) -> Unit,
    onSendPing: () -> Unit,
    onSendUnknownCommandTest: () -> Unit,
    onSendOutOfRangeTest: () -> Unit,
    onSendNormal: () -> Unit,
    onSendAlert: () -> Unit,
    onToggleAutoSimulation: () -> Unit,
    onClearHistorial: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
                .padding(horizontal = 16.dp),
            contentPadding = PaddingValues(vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                TarjetaTelemetria(state = screenState.telemetria)
            }

            item {
                BidirectionalControlCard(
                    state = screenState.telemetria,
                    pendingSyncCount = screenState.pendingSyncCount,
                    showTokenDialog = showTokenDialog,
                    onShowTokenDialogChange = onShowTokenDialogChange,
                    onSaveAuthToken = onSaveAuthToken,
                    onClearAuthToken = onClearAuthToken,
                    onSendActuator = onSendActuator,
                    onSendThreshold = onSendThreshold,
                    onSendHumidityThreshold = onSendHumidityThreshold,
                    onSendPing = onSendPing,
                    onSendUnknownCommandTest = onSendUnknownCommandTest,
                    onSendOutOfRangeTest = onSendOutOfRangeTest
                )
            }

            item {
                QuickTestingCard(
                    isAutoSimulating = screenState.isAutoSimulating,
                    onSendNormal = onSendNormal,
                    onSendAlert = onSendAlert,
                    onToggleAutoSimulation = onToggleAutoSimulation
                )
            }

            item {
                BrokerConnectionCard(
                    brokerUri = screenState.brokerUri,
                    topic = screenState.telemetryTopic,
                    connectionState = screenState.telemetria.connectionState,
                    totalMessages = screenState.telemetria.totalMensajesRecibidos,
                    discardedCorruptCount = screenState.telemetria.discardedCorruptCount,
                    localCacheCount = screenState.localCacheCount,
                    pendingSyncCount = screenState.pendingSyncCount,
                    rawJson = screenState.telemetria.rawJson,
                    onReconnect = onReconnect,
                    onUpdateTopic = onUpdateTopic
                )
            }

            item {
                HistorialLecturasCard(
                    historial = screenState.historial,
                    onClearHistorial = onClearHistorial
                )
            }

            item {
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}

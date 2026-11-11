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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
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
                                            text = "Telemetría IoT",
                                            fontWeight = FontWeight.Bold,
                                            style = MaterialTheme.typography.titleMedium
                                        )
                                    }
                                    Text(
                                        text = "ESP32 (DHT11) · HiveMQ MQTT",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            },
                            actions = {
                                IconButton(
                                    onClick = { viewModel.reconnect() },
                                    modifier = Modifier.testTag("appbar_btn_reconnect")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Refresh,
                                        contentDescription = "Reconectar MQTT",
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
                        onReconnect = { viewModel.reconnect() },
                        onUpdateTopic = { viewModel.updateTopic(it) },
                        onSendActuator = { viewModel.sendActuatorCommand(it) },
                        onSendThreshold = { viewModel.sendThresholdCommand(it) },
                        onSendHumidityThreshold = { viewModel.sendHumidityThresholdCommand(it) },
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
    onReconnect: () -> Unit,
    onUpdateTopic: (String) -> Unit,
    onSendActuator: (Boolean) -> Unit,
    onSendThreshold: (Double) -> Unit,
    onSendHumidityThreshold: (Double) -> Unit,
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
            // 1. Componente principal requerido: TarjetaTelemetria
            item {
                TarjetaTelemetria(state = screenState.telemetria)
            }

            // 2. Bloque A y C: Control Bidireccional Serial (App -> ESP32)
            item {
                BidirectionalControlCard(
                    state = screenState.telemetria,
                    onSendActuator = onSendActuator,
                    onSendThreshold = onSendThreshold,
                    onSendHumidityThreshold = onSendHumidityThreshold
                )
            }

            // 3. Simulador y probador rápido de paquetes ESP32
            item {
                QuickTestingCard(
                    isAutoSimulating = screenState.isAutoSimulating,
                    onSendNormal = onSendNormal,
                    onSendAlert = onSendAlert,
                    onToggleAutoSimulation = onToggleAutoSimulation
                )
            }

            // 4. Información del Broker y Tópico MQTT
            item {
                BrokerConnectionCard(
                    brokerUri = screenState.brokerUri,
                    topic = screenState.telemetryTopic,
                    connectionState = screenState.telemetria.connectionState,
                    totalMessages = screenState.telemetria.totalMensajesRecibidos,
                    rawJson = screenState.telemetria.rawJson,
                    onReconnect = onReconnect,
                    onUpdateTopic = onUpdateTopic
                )
            }

            // 5. Historial de lecturas recibidas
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

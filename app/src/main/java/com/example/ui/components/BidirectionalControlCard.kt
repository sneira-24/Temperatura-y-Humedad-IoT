package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.TelemetriaUiState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Panel de Control Bidireccional App <-> ESP32
 * - Ajuste dinámico de umbrales de Temperatura y Turbidez (Slider o Entrada Manual sin recorte para probar rechazo en ESP32)
 * - Confirmación inmediata en la misma sesión (ACK / ERR) con hora exacta
 * - Pruebas de protocolo para demostración (Ping, Comando inexistente, Valor fuera de rango)
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BidirectionalControlCard(
    state: TelemetriaUiState,
    pendingSyncCount: Int,
    onSendThreshold: (Double) -> Unit,
    onSendTurbidityThreshold: (Double) -> Unit,
    onSendPing: () -> Unit,
    onSendUnknownCommandTest: () -> Unit,
    onSendOutOfRangeTest: () -> Unit,
    modifier: Modifier = Modifier
) {
    var tempSliderValue by remember(state.dynamicThreshold) {
        mutableFloatStateOf(state.dynamicThreshold.toFloat().coerceIn(10f, 60f))
    }
    var tempTextInput by remember(state.dynamicThreshold) {
        mutableStateOf(String.format(Locale.US, "%.1f", state.dynamicThreshold))
    }
    var tempFormatError by remember { mutableStateOf(false) }

    var turbSliderValue by remember(state.dynamicTurbidityThreshold) {
        mutableFloatStateOf(state.dynamicTurbidityThreshold.toFloat().coerceIn(1f, 1000f))
    }
    var turbTextInput by remember(state.dynamicTurbidityThreshold) {
        mutableStateOf(String.format(Locale.US, "%.0f", state.dynamicTurbidityThreshold))
    }
    var turbFormatError by remember { mutableStateOf(false) }

    val formattedAckHour = remember(state.lastAckTimestamp) {
        if (state.lastAckTimestamp > 0L) {
            SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(state.lastAckTimestamp))
        } else {
            ""
        }
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("card_control_bidireccional"),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Cabecera del panel de control bidireccional
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.PowerSettingsNew,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = "Control Bidireccional (App ↔ ESP32)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
            }

            Text(
                text = "Ajusta los umbrales de alerta en el ESP32 por '${state.commandTopic}' y recibe confirmación ACK/ERR con hora exacta. El LED (GPIO 2) se enciende solo ante alerta de temperatura, turbidez o ambas.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // Indicador de cola SQLite pendiente de sincronización (3.1.2.7)
            if (pendingSyncCount > 0) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                    modifier = Modifier.fillMaxWidth().testTag("banner_cola_room")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Sync,
                            contentDescription = "Cola SQLite",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "$pendingSyncCount orden(es) guardada(s) en Room/SQLite — se sincronizarán automáticamente al reconectar.",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                }
            }

            // =========================================================================
            // 2. Umbral de Temperatura (Slider + Entrada Manual sin recorte)
            // =========================================================================
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Thermostat,
                                contentDescription = null,
                                tint = Color(0xFFF97316),
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "Umbral Alerta Temperatura",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Text(
                            text = "Activo: ${String.format(Locale.US, "%.1f", state.dynamicThreshold)} °C",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }

                    Slider(
                        value = tempSliderValue,
                        onValueChange = {
                            tempSliderValue = it
                            tempTextInput = String.format(Locale.US, "%.1f", it)
                            tempFormatError = false
                        },
                        valueRange = 10f..60f,
                        steps = 50,
                        modifier = Modifier.fillMaxWidth().testTag("slider_umbral_temp")
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = tempTextInput,
                            onValueChange = { input ->
                                tempTextInput = input
                                tempFormatError = false
                                val parsed = input.toDoubleOrNull()
                                if (parsed != null && parsed in 10.0..60.0) {
                                    tempSliderValue = parsed.toFloat()
                                }
                            },
                            label = { Text("Ingresar °C (10-60)") },
                            isError = tempFormatError,
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.weight(1f).testTag("input_manual_temp")
                        )

                        FilledTonalButton(
                            onClick = {
                                val parsed = tempTextInput.replace(",", ".").toDoubleOrNull()
                                if (parsed == null) {
                                    tempFormatError = true
                                } else {
                                    onSendThreshold(Math.round(parsed * 10.0) / 10.0)
                                }
                            },
                            modifier = Modifier.testTag("btn_enviar_umbral_temp")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Send,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Aplicar °C", fontSize = 11.sp)
                        }
                    }
                }
            }

            // =========================================================================
            // 3. Umbral de Turbidez (Slider + Entrada Manual sin recorte)
            // =========================================================================
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.WaterDrop,
                                contentDescription = null,
                                tint = Color(0xFF06B6D4),
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "Umbral Alerta Turbidez",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Text(
                            text = "Activo: ${String.format(Locale.US, "%.0f", state.dynamicTurbidityThreshold)} NTU",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }

                    Slider(
                        value = turbSliderValue,
                        onValueChange = {
                            turbSliderValue = it
                            turbTextInput = String.format(Locale.US, "%.0f", it)
                            turbFormatError = false
                        },
                        valueRange = 1f..1000f,
                        modifier = Modifier.fillMaxWidth().testTag("slider_umbral_turb")
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = turbTextInput,
                            onValueChange = { input ->
                                turbTextInput = input
                                turbFormatError = false
                                val parsed = input.toDoubleOrNull()
                                if (parsed != null && parsed in 1.0..1000.0) {
                                    turbSliderValue = parsed.toFloat()
                                }
                            },
                            label = { Text("Ingresar NTU (1-1000)") },
                            isError = turbFormatError,
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.weight(1f).testTag("input_manual_turb")
                        )

                        FilledTonalButton(
                            onClick = {
                                val parsed = turbTextInput.replace(",", ".").toDoubleOrNull()
                                if (parsed == null) {
                                    turbFormatError = true
                                } else {
                                    onSendTurbidityThreshold(Math.round(parsed * 10.0) / 10.0)
                                }
                            },
                            modifier = Modifier.testTag("btn_enviar_umbral_turb")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Send,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Aplicar NTU", fontSize = 11.sp)
                        }
                    }
                }
            }

            // =========================================================================
            // 4. Pruebas de Validación de Protocolo en Firmware (3.1.3.9)
            // =========================================================================
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Pruebas de validación de protocolo (ESP32):",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.SemiBold
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedButton(
                        onClick = onSendPing,
                        modifier = Modifier.testTag("btn_test_ping")
                    ) {
                        Text("PING", fontSize = 11.sp)
                    }
                    OutlinedButton(
                        onClick = onSendUnknownCommandTest,
                        modifier = Modifier.testTag("btn_test_cmd_inexistente")
                    ) {
                        Text("Cmd Inexistente", fontSize = 11.sp)
                    }
                    OutlinedButton(
                        onClick = onSendOutOfRangeTest,
                        modifier = Modifier.testTag("btn_test_fuera_rango")
                    ) {
                        Text("Fuera Rango (99°C)", fontSize = 11.sp)
                    }
                }
            }

            // =========================================================================
            // 5. Confirmación Inmediata ACK / ERR con Hora Exacta (3.1.2.6)
            // =========================================================================
            if (state.lastAckMessage.isNotEmpty()) {
                val isPendingWait = !state.isAckError && state.lastAckMessage.startsWith("Enviando")
                val bannerBgColor = when {
                    state.isAckError -> Color(0xFF7F1D1D).copy(alpha = 0.2f)
                    isPendingWait -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                    else -> Color(0xFF065F46).copy(alpha = 0.2f)
                }
                val bannerBorderColor = when {
                    state.isAckError -> Color(0xFFEF4444)
                    isPendingWait -> MaterialTheme.colorScheme.primary
                    else -> Color(0xFF10B981)
                }
                val bannerTitleColor = when {
                    state.isAckError -> Color(0xFFFCA5A5)
                    isPendingWait -> MaterialTheme.colorScheme.primary
                    else -> Color(0xFF6EE7B7)
                }
                val bannerTextColor = when {
                    state.isAckError -> Color(0xFFFEE2E2)
                    isPendingWait -> MaterialTheme.colorScheme.onSurface
                    else -> Color(0xFFD1FAE5)
                }

                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = bannerBgColor,
                    border = BorderStroke(1.dp, bannerBorderColor),
                    modifier = Modifier.fillMaxWidth().testTag("banner_ack_respuesta")
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = when {
                                state.isAckError -> Icons.Filled.ErrorOutline
                                isPendingWait -> Icons.Filled.Sync
                                else -> Icons.Filled.CheckCircle
                            },
                            contentDescription = null,
                            tint = bannerBorderColor,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column {
                            val titlePrefix = if (isPendingWait) {
                                "Esperando respuesta del ESP32"
                            } else {
                                "Respuesta del ESP32"
                            }
                            Text(
                                text = if (formattedAckHour.isNotEmpty()) {
                                    "$titlePrefix · $formattedAckHour"
                                } else {
                                    "$titlePrefix:"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = bannerTitleColor
                            )
                            Text(
                                text = state.lastAckMessage,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = bannerTextColor
                            )
                        }
                    }
                }
            }
        }
    }
}

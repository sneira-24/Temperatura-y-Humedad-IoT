package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import java.util.Locale

/**
 * Panel de Control Bidireccional App <-> ESP32
 * - Control directo del actuador físico (LED GPIO 2 / Relé)
 * - Ajuste dinámico de umbrales de Temperatura y Humedad mediante Slider o Entrada Manual
 * - Confirmación inmediata en la misma sesión (ACK / ERR)
 */
@Composable
fun BidirectionalControlCard(
    state: TelemetriaUiState,
    onSendActuator: (Boolean) -> Unit,
    onSendThreshold: (Double) -> Unit,
    onSendHumidityThreshold: (Double) -> Unit,
    modifier: Modifier = Modifier
) {
    // Estado para Umbral de Temperatura (Slider y campo de texto manual)
    var tempSliderValue by remember(state.dynamicThreshold) {
        mutableFloatStateOf(state.dynamicThreshold.toFloat())
    }
    var tempTextInput by remember(state.dynamicThreshold) {
        mutableStateOf(String.format(Locale.US, "%.1f", state.dynamicThreshold))
    }

    // Estado para Umbral de Humedad (Slider y campo de texto manual)
    var humSliderValue by remember(state.dynamicHumidityThreshold) {
        mutableFloatStateOf(state.dynamicHumidityThreshold.toFloat())
    }
    var humTextInput by remember(state.dynamicHumidityThreshold) {
        mutableStateOf(String.format(Locale.US, "%.0f", state.dynamicHumidityThreshold))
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
            // Cabecera limpia sin el chip SR_SEC_99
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
                text = "Envía órdenes de control al ESP32 por '${state.commandTopic}' y recibe respuestas ACK de confirmación en la misma sesión.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // =========================================================================
            // 1. Control del Actuador Físico (LED GPIO 2 / Relé)
            // =========================================================================
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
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
                                imageVector = Icons.Filled.Lightbulb,
                                contentDescription = null,
                                tint = if (state.actuatorState) Color(0xFF0284C7) else Color(0xFF64748B),
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "Actuador (LED GPIO 2):",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                        }

                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = if (state.actuatorState) Color(0xFF0284C7) else Color(0xFF475569)
                        ) {
                            Text(
                                text = if (state.actuatorState) "ACTIVO (ON)" else "INACTIVO (OFF)",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { onSendActuator(true) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("btn_encender_actuador"),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFF0284C7),
                                contentColor = Color.White
                            )
                        ) {
                            Text("Encender", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }

                        OutlinedButton(
                            onClick = { onSendActuator(false) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("btn_apagar_actuador")
                        ) {
                            Text("Apagar", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            // =========================================================================
            // 2. Umbral de Temperatura (Slider + Entrada Manual)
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

                    // Slider de Temperatura
                    Slider(
                        value = tempSliderValue,
                        onValueChange = {
                            tempSliderValue = it
                            tempTextInput = String.format(Locale.US, "%.1f", it)
                        },
                        valueRange = 10f..60f,
                        steps = 50,
                        modifier = Modifier.fillMaxWidth().testTag("slider_umbral_temp")
                    )

                    // Fila con Entrada Manual y Botón Aplicar
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = tempTextInput,
                            onValueChange = { input ->
                                tempTextInput = input
                                val parsed = input.toDoubleOrNull()
                                if (parsed != null && parsed in 10.0..60.0) {
                                    tempSliderValue = parsed.toFloat()
                                }
                            },
                            label = { Text("Ingresar °C (10-60)") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.weight(1f).testTag("input_manual_temp")
                        )

                        FilledTonalButton(
                            onClick = {
                                val valueToSend = tempTextInput.toDoubleOrNull() ?: tempSliderValue.toDouble()
                                val clamped = valueToSend.coerceIn(10.0, 60.0)
                                onSendThreshold(Math.round(clamped * 10.0) / 10.0)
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
            // 3. Umbral de Humedad (Slider + Entrada Manual)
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
                                text = "Umbral Alerta Humedad",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Text(
                            text = "Activo: ${String.format(Locale.US, "%.0f", state.dynamicHumidityThreshold)} %",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }

                    // Slider de Humedad
                    Slider(
                        value = humSliderValue,
                        onValueChange = {
                            humSliderValue = it
                            humTextInput = String.format(Locale.US, "%.0f", it)
                        },
                        valueRange = 20f..95f,
                        steps = 75,
                        modifier = Modifier.fillMaxWidth().testTag("slider_umbral_hum")
                    )

                    // Fila con Entrada Manual y Botón Aplicar
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = humTextInput,
                            onValueChange = { input ->
                                humTextInput = input
                                val parsed = input.toDoubleOrNull()
                                if (parsed != null && parsed in 20.0..95.0) {
                                    humSliderValue = parsed.toFloat()
                                }
                            },
                            label = { Text("Ingresar % (20-95)") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.weight(1f).testTag("input_manual_hum")
                        )

                        FilledTonalButton(
                            onClick = {
                                val valueToSend = humTextInput.toDoubleOrNull() ?: humSliderValue.toDouble()
                                val clamped = valueToSend.coerceIn(20.0, 95.0)
                                onSendHumidityThreshold(Math.round(clamped * 10.0) / 10.0)
                            },
                            modifier = Modifier.testTag("btn_enviar_umbral_hum")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Send,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Aplicar %", fontSize = 11.sp)
                        }
                    }
                }
            }

            // =========================================================================
            // 4. Confirmación Inmediata de Respuesta ACK / ERR (Bloque A y B)
            // =========================================================================
            if (state.lastAckMessage.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (state.isAckError) Color(0xFF7F1D1D).copy(alpha = 0.2f) else Color(0xFF065F46).copy(alpha = 0.2f),
                    border = BorderStroke(
                        1.dp,
                        if (state.isAckError) Color(0xFFEF4444) else Color(0xFF10B981)
                    ),
                    modifier = Modifier.fillMaxWidth().testTag("banner_ack_respuesta")
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (state.isAckError) Icons.Filled.ErrorOutline else Icons.Filled.CheckCircle,
                            contentDescription = null,
                            tint = if (state.isAckError) Color(0xFFEF4444) else Color(0xFF10B981),
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column {
                            Text(
                                text = "Respuesta del ESP32:",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = if (state.isAckError) Color(0xFFFCA5A5) else Color(0xFF6EE7B7)
                            )
                            Text(
                                text = state.lastAckMessage,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (state.isAckError) Color(0xFFFEE2E2) else Color(0xFFD1FAE5)
                            )
                        }
                    }
                }
            }
        }
    }
}

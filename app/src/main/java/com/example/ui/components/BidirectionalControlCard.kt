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
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.TelemetriaUiState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Panel de Control Bidireccional App <-> ESP32
 * - Control directo del actuador físico (LED GPIO 2)
 * - Ajuste dinámico de umbrales de Temperatura y Humedad (Slider o Entrada Manual sin recorte para probar rechazo en ESP32)
 * - Gestión de Token de sesión en Android KeyStore (sin valores por defecto en el repositorio)
 * - Confirmación inmediata en la misma sesión (ACK / ERR) con hora exacta
 * - Pruebas de protocolo para demostración (Ping, Comando inexistente, Valor fuera de rango)
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BidirectionalControlCard(
    state: TelemetriaUiState,
    pendingSyncCount: Int,
    showTokenDialog: Boolean,
    onShowTokenDialogChange: (Boolean) -> Unit,
    onSaveAuthToken: (String) -> Boolean,
    onClearAuthToken: () -> Unit,
    onSendActuator: (Boolean) -> Unit,
    onSendThreshold: (Double) -> Unit,
    onSendHumidityThreshold: (Double) -> Unit,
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

    var humSliderValue by remember(state.dynamicHumidityThreshold) {
        mutableFloatStateOf(state.dynamicHumidityThreshold.toFloat().coerceIn(20f, 95f))
    }
    var humTextInput by remember(state.dynamicHumidityThreshold) {
        mutableStateOf(String.format(Locale.US, "%.0f", state.dynamicHumidityThreshold))
    }
    var humFormatError by remember { mutableStateOf(false) }

    var tokenDraft by remember { mutableStateOf("") }
    var tokenVisible by remember { mutableStateOf(false) }
    var tokenError by remember { mutableStateOf(false) }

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
            // Cabecera limpia con botón accesible para configurar Token en KeyStore
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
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

                IconButton(
                    onClick = { onShowTokenDialogChange(true) },
                    modifier = Modifier.testTag("btn_config_token")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Key,
                        contentDescription = "Configurar token de sesión",
                        tint = if (state.isTokenConfigured) Color(0xFF10B981) else Color(0xFFF59E0B)
                    )
                }
            }

            Text(
                text = "Envía órdenes al ESP32 por '${state.commandTopic}' y recibe confirmación ACK/ERR con hora exacta.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // Aviso si el token aún no fue provisionado (cero credenciales por defecto)
            if (!state.isTokenConfigured) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = Color(0xFFF59E0B).copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, Color(0xFFF59E0B).copy(alpha = 0.55f)),
                    modifier = Modifier.fillMaxWidth().testTag("banner_token_pendiente")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Security,
                                contentDescription = null,
                                tint = Color(0xFFF59E0B),
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "Token no configurado en KeyStore. Ingrésalo para autenticar órdenes.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        TextButton(
                            onClick = { onShowTokenDialogChange(true) },
                            modifier = Modifier.testTag("btn_abrir_dialogo_token")
                        ) {
                            Text("Configurar", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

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
            // 1. Control del Actuador Físico (LED GPIO 2)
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
            // 3. Umbral de Humedad (Slider + Entrada Manual sin recorte)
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

                    Slider(
                        value = humSliderValue,
                        onValueChange = {
                            humSliderValue = it
                            humTextInput = String.format(Locale.US, "%.0f", it)
                            humFormatError = false
                        },
                        valueRange = 20f..95f,
                        steps = 75,
                        modifier = Modifier.fillMaxWidth().testTag("slider_umbral_hum")
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = humTextInput,
                            onValueChange = { input ->
                                humTextInput = input
                                humFormatError = false
                                val parsed = input.toDoubleOrNull()
                                if (parsed != null && parsed in 20.0..95.0) {
                                    humSliderValue = parsed.toFloat()
                                }
                            },
                            label = { Text("Ingresar % (20-95)") },
                            isError = humFormatError,
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.weight(1f).testTag("input_manual_hum")
                        )

                        FilledTonalButton(
                            onClick = {
                                val parsed = humTextInput.replace(",", ".").toDoubleOrNull()
                                if (parsed == null) {
                                    humFormatError = true
                                } else {
                                    onSendHumidityThreshold(Math.round(parsed * 10.0) / 10.0)
                                }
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
                                text = if (formattedAckHour.isNotEmpty()) {
                                    "Respuesta del ESP32 · $formattedAckHour"
                                } else {
                                    "Respuesta del ESP32:"
                                },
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

    // Diálogo para ingresar/rotar token de sesión guardado en Android KeyStore AES-256-GCM
    if (showTokenDialog) {
        AlertDialog(
            onDismissRequest = { onShowTokenDialogChange(false) },
            title = { Text("Token de Sesión (KeyStore AES-256)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Ingresa el token configurado en tu placa ESP32. Se cifra con hardware KeyStore (sin valores por defecto en el código).",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = tokenDraft,
                        onValueChange = {
                            tokenDraft = it
                            tokenError = false
                        },
                        label = { Text("Token de autorización") },
                        singleLine = true,
                        isError = tokenError,
                        visualTransformation = if (tokenVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { tokenVisible = !tokenVisible }) {
                                Icon(
                                    imageVector = if (tokenVisible) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                    contentDescription = if (tokenVisible) "Ocultar token" else "Mostrar token"
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth().testTag("input_auth_token")
                    )
                    if (state.isTokenConfigured) {
                        TextButton(
                            onClick = {
                                onClearAuthToken()
                                tokenDraft = ""
                                onShowTokenDialogChange(false)
                            },
                            modifier = Modifier.testTag("btn_borrar_token")
                        ) {
                            Text("Borrar token almacenado", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (onSaveAuthToken(tokenDraft)) {
                            tokenDraft = ""
                            onShowTokenDialogChange(false)
                        } else {
                            tokenError = true
                        }
                    },
                    modifier = Modifier.testTag("btn_guardar_token")
                ) {
                    Text("Guardar cifrado")
                }
            },
            dismissButton = {
                TextButton(onClick = { onShowTokenDialogChange(false) }) {
                    Text("Cancelar")
                }
            }
        )
    }
}

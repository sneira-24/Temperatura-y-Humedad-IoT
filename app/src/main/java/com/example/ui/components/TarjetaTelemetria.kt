package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.TelemetriaUiState
import kotlinx.coroutines.delay
import java.util.Locale

// Constantes de límites según código ESP32
private const val TEMP_LIMITE = 40.0
private const val HUM_LIMITE = 80.0

/**
 * TarjetaTelemetria:
 * - Muestra temperatura y humedad del sensor DHT11 en tarjetas grandes.
 * - Si 'st' es 'alerta', pinta el fondo con acento rojo de alerta.
 * - Refleja el estado del LED en GPIO 2 del ESP32.
 * - Muestra un texto inferior: "Recibido hace X seg" calculado en tiempo real.
 */
@Composable
fun TarjetaTelemetria(
    state: TelemetriaUiState,
    modifier: Modifier = Modifier
) {
    // Cálculo continuo del tiempo transcurrido en tiempo real (segundo a segundo)
    var currentTimeMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(state.timestamp) {
        while (true) {
            currentTimeMillis = System.currentTimeMillis()
            delay(1000L)
        }
    }

    val elapsedSeconds: Long? = if (state.timestamp > 0L) {
        val diff = (currentTimeMillis - state.timestamp) / 1000L
        if (diff < 0L) 0L else diff
    } else {
        null
    }

    val isAlert = state.isAlert

    // Animación de pulso para la alerta
    val infiniteTransition = rememberInfiniteTransition(label = "alert_pulse")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = if (isAlert) 1.08f else 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse_scale"
    )

    // Colores dinámicos según estado 'alerta' o normal
    val alertBackgroundColor = Color(0xFF3F0B0B)
    val alertBorderColor = Color(0xFFEF4444)
    val normalBackgroundColor = MaterialTheme.colorScheme.surfaceVariant
    val normalBorderColor = MaterialTheme.colorScheme.outlineVariant

    val targetContainerColor = if (isAlert) alertBackgroundColor else normalBackgroundColor
    val animatedContainerColor by animateColorAsState(
        targetValue = targetContainerColor,
        animationSpec = tween(durationMillis = 350),
        label = "container_color"
    )

    val targetBorderColor = if (isAlert) alertBorderColor else normalBorderColor

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("tarjeta_telemetria"),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = animatedContainerColor
        ),
        border = BorderStroke(
            width = if (isAlert) 2.dp else 1.dp,
            color = targetBorderColor
        ),
        elevation = CardDefaults.cardElevation(
            defaultElevation = if (isAlert) 6.dp else 2.dp
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Cabecera: Identificación del nodo y Badges
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .scale(if (isAlert) pulseScale else 1f)
                            .size(12.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    isAlert -> Color(0xFFEF4444)
                                    state.hasReceivedData -> Color(0xFF10B981)
                                    else -> Color(0xFF94A3B8)
                                }
                            )
                    )
                    Column {
                        Text(
                            text = "NODO ESP32 · DHT11 (GPIO 4)",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isAlert) Color(0xFFFCA5A5) else MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.1.sp
                        )
                        Text(
                            text = "Límites: Temp > ${String.format(Locale.US, "%.1f", state.dynamicThreshold)}°C · Hum > ${String.format(Locale.US, "%.0f", state.dynamicHumidityThreshold)}%",
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = 10.sp,
                            color = if (isAlert) Color(0xFFF87171) else MaterialTheme.colorScheme.outline
                        )
                    }
                }

                // Badge de estado ('normal', 'alerta', etc.)
                StatusBadge(status = state.st, isAlert = isAlert)
            }

            // Tarjetas grandes de Temperatura y Humedad
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Tarjeta grande de Temperatura
                SensorMetricCard(
                    title = "Temperatura",
                    valueText = if (state.hasReceivedData) String.format(Locale.US, "%.1f", state.temp) else "--.-",
                    unit = "°C",
                    icon = Icons.Filled.Thermostat,
                    accentColor = if (state.temp > state.dynamicThreshold) Color(0xFFEF4444) else Color(0xFFF97316),
                    isExceeded = state.hasReceivedData && state.temp > state.dynamicThreshold,
                    isAlert = isAlert,
                    testTag = "card_temperatura",
                    modifier = Modifier.weight(1f)
                )

                // Tarjeta grande de Humedad
                SensorMetricCard(
                    title = "Humedad",
                    valueText = if (state.hasReceivedData) String.format(Locale.US, "%.1f", state.hum) else "--.-",
                    unit = "%",
                    icon = Icons.Filled.WaterDrop,
                    accentColor = if (state.hum > state.dynamicHumidityThreshold) Color(0xFFEF4444) else Color(0xFF06B6D4),
                    isExceeded = state.hasReceivedData && state.hum > state.dynamicHumidityThreshold,
                    isAlert = isAlert,
                    testTag = "card_humedad",
                    modifier = Modifier.weight(1f)
                )
            }

            // Barra de estado del LED de hardware (GPIO 2 en ESP32)
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (isAlert) Color(0xFF280707) else MaterialTheme.colorScheme.surface.copy(alpha = 0.5f),
                border = BorderStroke(
                    1.dp,
                    if (isAlert) Color(0xFFEF4444).copy(alpha = 0.4f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Lightbulb,
                            contentDescription = "LED GPIO 2",
                            tint = if (isAlert) Color(0xFF38BDF8) else Color(0xFF64748B),
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "LED Físico (GPIO 2):",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isAlert) Color(0xFFF1F5F9) else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = if (isAlert) Color(0xFF0284C7) else Color(0xFF334155)
                    ) {
                        Text(
                            text = if (isAlert) "ENCENDIDO" else "APAGADO",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            // Texto inferior requerido: "Recibido hace X seg" calculado en tiempo real
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (isAlert) Color(0xFF5A1414) else MaterialTheme.colorScheme.surface.copy(alpha = 0.6f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.Schedule,
                        contentDescription = "Tiempo transcurrido",
                        modifier = Modifier.size(16.dp),
                        tint = if (isAlert) Color(0xFFFCA5A5) else MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = when {
                            elapsedSeconds == null -> "Esperando primera lectura del ESP32..."
                            elapsedSeconds == 0L -> "Recibido hace 0 seg"
                            else -> "Recibido hace $elapsedSeconds seg"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = if (isAlert) Color(0xFFFEE2E2) else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.testTag("texto_tiempo_recibido")
                    )
                }
            }

            // Banner explicativo si está en alerta
            AnimatedVisibility(visible = isAlert) {
                val alertaDetalle = when {
                    state.temp > TEMP_LIMITE && state.hum > HUM_LIMITE ->
                        "¡Temperatura (>40°C) y Humedad (>80%) excedidas! LED integrado en GPIO 2 encendido."
                    state.temp > TEMP_LIMITE ->
                        "¡Temperatura de ${String.format(Locale.US, "%.1f", state.temp)}°C supera límite (40°C)! LED en GPIO 2 encendido."
                    state.hum > HUM_LIMITE ->
                        "¡Humedad de ${String.format(Locale.US, "%.1f", state.hum)}% supera límite (80%)! LED en GPIO 2 encendido."
                    else ->
                        "Alerta reportada por ESP32. LED en GPIO 2 encendido."
                }

                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = Color(0xFFB91C1C).copy(alpha = 0.25f),
                    border = BorderStroke(1.dp, Color(0xFFEF4444).copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Warning,
                            contentDescription = "Alerta crítica",
                            tint = Color(0xFFEF4444),
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = alertaDetalle,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFFCA5A5),
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}

/**
 * Sub-tarjeta grande para métrica individual (Temperatura o Humedad)
 */
@Composable
private fun SensorMetricCard(
    title: String,
    valueText: String,
    unit: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    accentColor: Color,
    isExceeded: Boolean,
    isAlert: Boolean,
    testTag: String,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier.testTag(testTag),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isAlert) {
                Color(0xFF280707)
            } else {
                MaterialTheme.colorScheme.surface
            }
        ),
        border = BorderStroke(
            width = if (isExceeded) 1.5.dp else 1.dp,
            color = if (isExceeded) Color(0xFFEF4444) else if (isAlert) Color(0xFFDC2626).copy(alpha = 0.4f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelMedium,
                    color = if (isAlert) Color(0xFFFCA5A5) else MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.Medium
                )
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(accentColor.copy(alpha = 0.15f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = title,
                        tint = accentColor,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            Row(
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = valueText,
                    fontSize = 32.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.SansSerif,
                    color = if (isExceeded) Color(0xFFEF4444) else if (isAlert) Color(0xFFFFFFFF) else MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = unit,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = accentColor,
                    modifier = Modifier.padding(bottom = 4.dp)
                )
            }
        }
    }
}

/**
 * Chip para el estado recibido (normal / alerta / esperando)
 */
@Composable
private fun StatusBadge(
    status: String,
    isAlert: Boolean
) {
    val cleanStatus = status.trim().uppercase()
    val badgeBg = when {
        isAlert -> Color(0xFFEF4444)
        cleanStatus == "NORMAL" -> Color(0xFF10B981)
        else -> MaterialTheme.colorScheme.secondaryContainer
    }
    val badgeTextColor = when {
        isAlert -> Color.White
        cleanStatus == "NORMAL" -> Color.White
        else -> MaterialTheme.colorScheme.onSecondaryContainer
    }

    Surface(
        shape = RoundedCornerShape(50),
        color = badgeBg,
        modifier = Modifier.testTag("badge_estado")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = when {
                    isAlert -> Icons.Filled.Warning
                    cleanStatus == "NORMAL" -> Icons.Filled.CheckCircle
                    else -> Icons.Filled.Info
                },
                contentDescription = null,
                modifier = Modifier.size(12.dp),
                tint = badgeTextColor
            )
            Text(
                text = cleanStatus,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = badgeTextColor
            )
        }
    }
}

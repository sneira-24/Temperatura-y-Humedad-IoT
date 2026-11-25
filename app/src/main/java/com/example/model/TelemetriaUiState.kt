package com.example.model

/**
 * Estados de conexión con el broker MQTT
 */
sealed interface MqttConnectionState {
    data object Disconnected : MqttConnectionState
    data object Connecting : MqttConnectionState
    data object Connected : MqttConnectionState
    data class Error(val message: String) : MqttConnectionState
}

/**
 * Registro de lectura individual para el historial de telemetría (respaldado por Room/SQLite)
 */
data class LecturaHistorica(
    val id: Long = System.currentTimeMillis(),
    val temp: Double,
    val hum: Double,
    val st: String,
    val actuatorState: Boolean = false,
    val timestamp: Long = System.currentTimeMillis(),
    val isCachedFromEsp: Boolean = false
) {
    val isAlert: Boolean get() = st.trim().equals("alerta", ignoreCase = true)
}

/**
 * Evento atómico de telemetría validada (no conflado) para persistencia en Room
 */
data class ValidTelemetryPacket(
    val temp: Double,
    val hum: Double,
    val st: String,
    val actuatorState: Boolean?,
    val uTemp: Double?,
    val uHum: Double?,
    val bootId: String,
    val espSeq: Long,
    val isCachedFromEsp: Boolean,
    val rawJson: String,
    val receivedAt: Long
)

/**
 * Estado principal de la UI para la telemetría y control bidireccional App <-> ESP32
 */
data class TelemetriaUiState(
    val temp: Double = 0.0,
    val hum: Double = 0.0,
    val st: String = "esperando",
    val timestamp: Long = 0L,
    val connectionState: MqttConnectionState = MqttConnectionState.Disconnected,
    val rawJson: String = "",
    val totalMensajesRecibidos: Int = 0,
    val discardedCorruptCount: Int = 0,
    // Control Bidireccional (Bloque A y B)
    val actuatorState: Boolean = false,
    val dynamicThreshold: Double = 40.0,
    val dynamicHumidityThreshold: Double = 80.0,
    val lastAckMessage: String = "",
    val lastAckTimestamp: Long = 0L,
    val isAckError: Boolean = false,
    // Seguridad sin credenciales por defecto (3.1.4.11)
    val isTokenConfigured: Boolean = false,
    val telemetryTopic: String = "inacap/ti3042/dupla_SR/rodrigotemp",
    val commandTopic: String = "inacap/ti3042/dupla_SR/rodrigocmd",
    // Reconexión con espera creciente y tope + disponibilidad ESP32 (3.1.1.3)
    val reconnectAttempt: Int = 0,
    val nextRetrySeconds: Int = 0,
    val isEsp32Online: Boolean = false,
    val lastLivePacketAt: Long = 0L,
    val esp32SilenceSeconds: Long = 0L,
    val isShowingCachedData: Boolean = false,
    val lastPacketWasEspCached: Boolean = false
) {
    val isAlert: Boolean
        get() = st.trim().equals("alerta", ignoreCase = true)

    val hasReceivedData: Boolean
        get() = timestamp > 0L
}

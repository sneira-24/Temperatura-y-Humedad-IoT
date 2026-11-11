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
 * Registro de lectura individual para el historial de telemetría
 */
data class LecturaHistorica(
    val id: Long = System.currentTimeMillis(),
    val temp: Double,
    val hum: Double,
    val st: String,
    val actuatorState: Boolean = false,
    val timestamp: Long = System.currentTimeMillis()
) {
    val isAlert: Boolean get() = st.trim().equals("alerta", ignoreCase = true)
}

/**
 * Estado principal de la UI para la telemetría y control bidireccional App <-> ESP32
 * Cumple con Rúbrica: Comunicación Bidireccional (Bloque A), Integridad (Bloque B)
 * y Seguridad (Bloque C y D).
 */
data class TelemetriaUiState(
    val temp: Double = 0.0,
    val hum: Double = 0.0,
    val st: String = "esperando",
    val timestamp: Long = 0L,
    val connectionState: MqttConnectionState = MqttConnectionState.Disconnected,
    val rawJson: String = "",
    val totalMensajesRecibidos: Int = 0,
    // Control Bidireccional (Bloque A)
    val actuatorState: Boolean = false,      // Estado del actuador (LED GPIO 2 / Relé)
    val dynamicThreshold: Double = 40.0,    // Umbral dinámico temperatura (°C)
    val dynamicHumidityThreshold: Double = 80.0, // Umbral dinámico humedad (%)
    val lastAckMessage: String = "",         // Última confirmación recibida (ACK / ERR)
    val lastAckTimestamp: Long = 0L,
    val isAckError: Boolean = false,
    val authToken: String = "SR_SEC_99",     // Token de autenticación de comandos
    val telemetryTopic: String = "inacap/ti3042/dupla_SR/rodrigotemp",
    val commandTopic: String = "inacap/ti3042/dupla_SR/rodrigocmd"
) {
    /**
     * Determina si el estado actual es de alerta
     */
    val isAlert: Boolean
        get() = st.trim().equals("alerta", ignoreCase = true)

    /**
     * Indica si ya se ha recibido al menos un paquete de telemetría válido
     */
    val hasReceivedData: Boolean
        get() = timestamp > 0L
}

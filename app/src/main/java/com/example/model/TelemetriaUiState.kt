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
    val timestamp: Long = System.currentTimeMillis()
) {
    val isAlert: Boolean get() = st.trim().equals("alerta", ignoreCase = true)
}

/**
 * Estado principal de la UI para la telemetría recibida del ESP32
 */
data class TelemetriaUiState(
    val temp: Double = 0.0,
    val hum: Double = 0.0,
    val st: String = "esperando",
    val timestamp: Long = 0L,
    val connectionState: MqttConnectionState = MqttConnectionState.Disconnected,
    val rawJson: String = "",
    val totalMensajesRecibidos: Int = 0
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

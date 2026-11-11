package com.example.viewmodel

import android.app.Application
import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.model.LecturaHistorica
import com.example.model.TelemetriaUiState
import com.example.mqtt.MqttManager
import com.example.security.SecureStorageManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.random.Random

data class TelemetriaScreenUiState(
    val telemetria: TelemetriaUiState = TelemetriaUiState(),
    val historial: List<LecturaHistorica> = emptyList(),
    val isAutoSimulating: Boolean = false,
    val brokerUri: String = "tcp://broker.hivemq.com:1883",
    val telemetryTopic: String = "inacap/ti3042/dupla_SR/rodrigotemp",
    val commandTopic: String = "inacap/ti3042/dupla_SR/rodrigocmd",
    val isSecureStorageReady: Boolean = true
)

class TelemetriaViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        private const val TAG = "TelemetriaViewModel"
    }

    private val secureStorage = SecureStorageManager(application.applicationContext)
    val mqttManager = MqttManager()

    private val _historial = MutableStateFlow<List<LecturaHistorica>>(emptyList())
    private val _isAutoSimulating = MutableStateFlow(false)
    private val _telemetryTopic = MutableStateFlow(mqttManager.telemetryTopic)
    private val _authToken = MutableStateFlow(secureStorage.getAuthToken())

    private var simulationJob: Job? = null
    private var lastAlertTimestamp: Long = 0L

    val screenState: StateFlow<TelemetriaScreenUiState> = combine(
        mqttManager.telemetriaState,
        _historial,
        _isAutoSimulating,
        _telemetryTopic,
        _authToken
    ) { telemetria, historial, isAutoSimulating, currentTopic, currentAuthToken ->
        TelemetriaScreenUiState(
            telemetria = telemetria.copy(
                authToken = currentAuthToken,
                telemetryTopic = currentTopic
            ),
            historial = historial,
            isAutoSimulating = isAutoSimulating,
            brokerUri = mqttManager.serverUri,
            telemetryTopic = currentTopic,
            commandTopic = mqttManager.commandTopic,
            isSecureStorageReady = true
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = TelemetriaScreenUiState()
    )

    init {
        // Conexión automática al broker MQTT
        mqttManager.connect()

        // Observar flujo de telemetría y actualizar historial
        viewModelScope.launch {
            mqttManager.telemetriaState.collect { lectura ->
                if (lectura.timestamp > 0L) {
                    _historial.update { currentList ->
                        val nuevaLectura = LecturaHistorica(
                            temp = lectura.temp,
                            hum = lectura.hum,
                            st = lectura.st,
                            actuatorState = lectura.actuatorState,
                            timestamp = lectura.timestamp
                        )
                        listOf(nuevaLectura) + currentList.take(29)
                    }

                    if (lectura.isAlert && lectura.timestamp != lastAlertTimestamp) {
                        lastAlertTimestamp = lectura.timestamp
                        triggerAlertVibration()
                    }
                }
            }
        }
    }

    // =========================================================================
    // BLOQUE A: ACCIONES DE CONTROL BIDIRECCIONAL (APP -> ESP32)
    // =========================================================================

    /**
     * Envía instrucción para accionar el actuador físico (LED GPIO 2 / Relé)
     */
    fun sendActuatorCommand(enable: Boolean) {
        val token = _authToken.value
        mqttManager.sendActuatorCommand(enable = enable, token = token)
    }

    /**
     * Envía instrucción para configurar el umbral de temperatura en el firmware
     */
    fun sendThresholdCommand(threshold: Double) {
        val token = _authToken.value
        mqttManager.sendSetThresholdCommand(threshold = threshold, token = token)
    }

    /**
     * Envía instrucción para configurar el umbral de humedad en el firmware
     */
    fun sendHumidityThresholdCommand(threshold: Double) {
        val token = _authToken.value
        mqttManager.sendSetHumidityThresholdCommand(threshold = threshold, token = token)
    }

    /**
     * Envía verificación de conectividad PING
     */
    fun sendPingCommand() {
        val token = _authToken.value
        mqttManager.sendPingCommand(token = token)
    }

    // =========================================================================
    // BLOQUE D: GESTIÓN SEGURA DE CREDENCIALES (ISO 27000 / 27400)
    // =========================================================================

    /**
     * Actualiza y persiste el token de autorización en el Android KeyStore cifrado con AES-256-GCM
     */
    fun updateAuthToken(newToken: String) {
        val cleanToken = newToken.trim()
        if (cleanToken.isNotEmpty()) {
            secureStorage.saveAuthToken(cleanToken)
            _authToken.value = cleanToken
        }
    }

    fun reconnect() {
        mqttManager.reconnect()
    }

    fun disconnect() {
        mqttManager.disconnect()
    }

    fun updateTopic(newTopic: String) {
        val cleanTopic = newTopic.trim()
        if (cleanTopic.isNotEmpty()) {
            mqttManager.updateTelemetryTopic(cleanTopic)
            _telemetryTopic.value = cleanTopic
        }
    }

    fun sendTestNormal() {
        val temp = 22.0 + Random.nextDouble(1.0, 5.0)
        val hum = 55.0 + Random.nextDouble(1.0, 10.0)
        val roundedTemp = Math.round(temp * 10.0) / 10.0
        val roundedHum = Math.round(hum * 10.0) / 10.0
        mqttManager.publishTestMessage(roundedTemp, roundedHum, "normal", screenState.value.telemetria.actuatorState)
    }

    fun sendTestAlerta() {
        val alertType = Random.nextInt(3)
        val (temp, hum) = when (alertType) {
            0 -> Pair(41.5 + Random.nextDouble(0.5, 4.0), 65.0)
            1 -> Pair(26.0, 83.0 + Random.nextDouble(1.0, 8.0))
            else -> Pair(42.0 + Random.nextDouble(1.0, 3.0), 85.0 + Random.nextDouble(1.0, 5.0))
        }
        val roundedTemp = Math.round(temp * 10.0) / 10.0
        val roundedHum = Math.round(hum * 10.0) / 10.0
        mqttManager.publishTestMessage(roundedTemp, roundedHum, "alerta", true)
    }

    fun toggleAutoSimulation() {
        val nextState = !_isAutoSimulating.value
        _isAutoSimulating.value = nextState

        if (nextState) {
            simulationJob?.cancel()
            simulationJob = viewModelScope.launch {
                while (isActive) {
                    val alertProbability = Random.nextInt(100) < 25
                    if (alertProbability) {
                        sendTestAlerta()
                    } else {
                        sendTestNormal()
                    }
                    delay(3000L)
                }
            }
        } else {
            simulationJob?.cancel()
            simulationJob = null
        }
    }

    fun clearHistorial() {
        _historial.value = emptyList()
    }

    private fun triggerAlertVibration() {
        try {
            val context = getApplication<Application>().applicationContext
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vibratorManager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                val vibrator = vibratorManager?.defaultVibrator
                vibrator?.vibrate(VibrationEffect.createOneShot(300, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                @Suppress("DEPRECATION")
                vibrator?.vibrate(300)
            }
        } catch (e: Exception) {
            Log.w(TAG, "No se pudo vibrar el dispositivo: ${e.message}")
        }
    }

    override fun onCleared() {
        super.onCleared()
        simulationJob?.cancel()
        mqttManager.disconnect()
    }
}

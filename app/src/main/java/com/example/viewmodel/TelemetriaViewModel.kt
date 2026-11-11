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
import com.example.model.MqttConnectionState
import com.example.model.TelemetriaUiState
import com.example.mqtt.MqttManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
    val topic: String = "inacap/ti3042/dupla_SR/rodrigotemp"
)

class TelemetriaViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        private const val TAG = "TelemetriaViewModel"
    }

    val mqttManager = MqttManager()

    private val _historial = MutableStateFlow<List<LecturaHistorica>>(emptyList())
    private val _isAutoSimulating = MutableStateFlow(false)

    private var simulationJob: Job? = null
    private var lastAlertTimestamp: Long = 0L

    // Combina el estado recibido del MQTT con el historial y la UI
    val screenState: StateFlow<TelemetriaScreenUiState> = combine(
        mqttManager.telemetriaState,
        _historial,
        _isAutoSimulating
    ) { telemetria, historial, isAutoSimulating ->
        TelemetriaScreenUiState(
            telemetria = telemetria,
            historial = historial,
            isAutoSimulating = isAutoSimulating,
            brokerUri = mqttManager.serverUri,
            topic = mqttManager.topic
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = TelemetriaScreenUiState()
    )

    init {
        // Conectar al broker al iniciar
        mqttManager.connect()

        // Observar lecturas para guardar en historial y vibrar en caso de alerta
        viewModelScope.launch {
            mqttManager.telemetriaState.collect { lectura ->
                if (lectura.timestamp > 0L) {
                    _historial.update { currentList ->
                        val nuevaLectura = LecturaHistorica(
                            temp = lectura.temp,
                            hum = lectura.hum,
                            st = lectura.st,
                            timestamp = lectura.timestamp
                        )
                        // Conservar las últimas 30 lecturas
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

    fun reconnect() {
        mqttManager.reconnect()
    }

    fun disconnect() {
        mqttManager.disconnect()
    }

    fun sendTestNormal() {
        // Genera lectura realista en rango normal (20-25°C, 50-65% Hum)
        val temp = 20.0 + Random.nextDouble(1.0, 6.0)
        val hum = 50.0 + Random.nextDouble(1.0, 15.0)
        val roundedTemp = Math.round(temp * 10.0) / 10.0
        val roundedHum = Math.round(hum * 10.0) / 10.0
        mqttManager.publishTestMessage(roundedTemp, roundedHum, "normal")
    }

    fun sendTestAlerta() {
        // Genera lectura en rango de alerta (35-42°C, 80-95% Hum)
        val temp = 35.0 + Random.nextDouble(2.0, 8.0)
        val hum = 80.0 + Random.nextDouble(2.0, 15.0)
        val roundedTemp = Math.round(temp * 10.0) / 10.0
        val roundedHum = Math.round(hum * 10.0) / 10.0
        mqttManager.publishTestMessage(roundedTemp, roundedHum, "alerta")
    }

    fun toggleAutoSimulation() {
        val nextState = !_isAutoSimulating.value
        _isAutoSimulating.value = nextState

        if (nextState) {
            simulationJob?.cancel()
            simulationJob = viewModelScope.launch {
                while (isActive) {
                    val alertProbability = Random.nextInt(100) < 25 // 25% de probabilidad de alerta
                    if (alertProbability) {
                        sendTestAlerta()
                    } else {
                        sendTestNormal()
                    }
                    delay(3000L) // Envío periódico cada 3 segundos como un ESP32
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

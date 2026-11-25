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
import com.example.data.local.AppDatabase
import com.example.data.local.PendingCommandEntity
import com.example.data.local.TelemetriaRepository
import com.example.model.LecturaHistorica
import com.example.model.MqttConnectionState
import com.example.model.TelemetriaUiState
import com.example.mqtt.MqttManager
import com.example.security.SecureStorageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import kotlin.random.Random

data class TelemetriaScreenUiState(
    val telemetria: TelemetriaUiState = TelemetriaUiState(),
    val historial: List<LecturaHistorica> = emptyList(),
    val isAutoSimulating: Boolean = false,
    val brokerUri: String = "tcp://broker.hivemq.com:1883",
    val telemetryTopic: String = "inacap/ti3042/dupla_SR/rodrigotemp",
    val commandTopic: String = "inacap/ti3042/dupla_SR/rodrigocmd",
    val isSecureStorageReady: Boolean = true,
    val localCacheCount: Int = 0,
    val pendingSyncCount: Int = 0
)

class TelemetriaViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        private const val TAG = "TelemetriaViewModel"
    }

    private val secureStorage = SecureStorageManager(application.applicationContext)
    private val database = AppDatabase.getInstance(application.applicationContext)
    private val repository = TelemetriaRepository(database.telemetriaDao())

    val mqttManager = MqttManager()

    private val _isAutoSimulating = MutableStateFlow(false)
    private val _telemetryTopic = MutableStateFlow(mqttManager.telemetryTopic)
    private val _authToken = MutableStateFlow(secureStorage.getAuthToken())

    private var simulationJob: Job? = null
    private var lastAlertTimestamp: Long = 0L
    private val syncMutex = Mutex()

    val screenState: StateFlow<TelemetriaScreenUiState> = combine(
        mqttManager.telemetriaState,
        repository.observeHistorial(50),
        _isAutoSimulating,
        _telemetryTopic,
        _authToken,
        repository.observeTelemetryCount(),
        repository.observePendingCommandsCount()
    ) { values ->
        val telemetria = values[0] as TelemetriaUiState
        @Suppress("UNCHECKED_CAST")
        val historial = values[1] as List<LecturaHistorica>
        val isAutoSimulating = values[2] as Boolean
        val currentTopic = values[3] as String
        val currentAuthToken = values[4] as String?
        val localCacheCount = values[5] as Int
        val pendingSyncCount = values[6] as Int

        TelemetriaScreenUiState(
            telemetria = telemetria.copy(
                isTokenConfigured = !currentAuthToken.isNullOrBlank(),
                telemetryTopic = currentTopic
            ),
            historial = historial,
            isAutoSimulating = isAutoSimulating,
            brokerUri = mqttManager.serverUri,
            telemetryTopic = currentTopic,
            commandTopic = mqttManager.commandTopic,
            isSecureStorageReady = true,
            localCacheCount = localCacheCount,
            pendingSyncCount = pendingSyncCount
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = TelemetriaScreenUiState()
    )

    init {
        // 1. Restaurar última lectura local desde Room/SQLite si existe (Criterio 3.1.2.7)
        viewModelScope.launch(Dispatchers.IO) {
            val latest = repository.observeLatestTelemetry().firstOrNull()
            if (latest != null) {
                mqttManager.restoreCachedReading(
                    temp = latest.temp,
                    hum = latest.hum,
                    st = latest.st,
                    actuatorState = latest.actuatorState,
                    uTemp = latest.uTemp,
                    uHum = latest.uHum,
                    originalTimestamp = latest.receivedAt,
                    wasEspCached = latest.isCachedFromEsp
                )
            }
        }

        // 2. Iniciar conexión MQTT (si falla, arranca backoff exponencial automático)
        mqttManager.connect()

        // 3. Persistir cada paquete validado en Room/SQLite sin duplicados (SharedFlow no conflado)
        viewModelScope.launch(Dispatchers.IO) {
            mqttManager.validatedPackets.collect { packet ->
                val inserted = repository.saveTelemetryIfNew(
                    bootId = packet.bootId,
                    espSeq = packet.espSeq,
                    temp = packet.temp,
                    hum = packet.hum,
                    st = packet.st,
                    actuatorState = packet.actuatorState ?: mqttManager.telemetriaState.value.actuatorState,
                    uTemp = packet.uTemp ?: mqttManager.telemetriaState.value.dynamicThreshold,
                    uHum = packet.uHum ?: mqttManager.telemetriaState.value.dynamicHumidityThreshold,
                    receivedAt = packet.receivedAt,
                    isCachedFromEsp = packet.isCachedFromEsp
                )

                if (inserted && packet.st.trim().equals("alerta", ignoreCase = true) && packet.receivedAt != lastAlertTimestamp) {
                    lastAlertTimestamp = packet.receivedAt
                    triggerAlertVibration()
                }
            }
        }

        // 4. Sincronizar comandos pendientes de Room en FIFO al recuperar conexión MQTT
        viewModelScope.launch(Dispatchers.IO) {
            mqttManager.telemetriaState
                .map { it.connectionState is MqttConnectionState.Connected }
                .distinctUntilChanged()
                .collect { connected ->
                    if (connected) {
                        flushPendingCommands()
                    }
                }
        }

        // 5. Monitor de disponibilidad del ESP32 cada 1 segundo (detecta apagado > 10s y recuperación)
        viewModelScope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(1000L)
                mqttManager.updateEsp32Liveness()
            }
        }
    }

    // =========================================================================
    // BLOQUE A y D: CONTROL BIDIRECCIONAL + COLA OFFLINE ROOM (3.1.2.5, 3.1.2.7)
    // =========================================================================

    fun sendActuatorCommand(enable: Boolean) {
        val token = _authToken.value.orEmpty()
        val payload = mqttManager.buildActuatorPayload(enable = enable, token = token)
        sendOrQueueCommand(
            cmdName = if (enable) "ACTUADOR:1" else "ACTUADOR:0",
            payload = payload,
            sendingLabel = "Enviando ACTUADOR:${if (enable) 1 else 0}..."
        )
    }

    /**
     * Envía el umbral sin recortar localmente para permitir que el ESP32 valide
     * y responda ERR:OUT_OF_RANGE si está fuera de 10..60°C (Criterio 3.1.3.9).
     */
    fun sendThresholdCommand(threshold: Double) {
        val token = _authToken.value.orEmpty()
        val payload = mqttManager.buildThresholdPayload(threshold = threshold, token = token)
        sendOrQueueCommand(
            cmdName = "SET_UMBRAL:$threshold",
            payload = payload,
            sendingLabel = "Enviando umbral Temp ${threshold}°C..."
        )
    }

    /**
     * Envía el umbral de humedad sin recortar localmente para validación en firmware (20..95%).
     */
    fun sendHumidityThresholdCommand(threshold: Double) {
        val token = _authToken.value.orEmpty()
        val payload = mqttManager.buildHumidityThresholdPayload(threshold = threshold, token = token)
        sendOrQueueCommand(
            cmdName = "SET_UMBRAL_HUM:$threshold",
            payload = payload,
            sendingLabel = "Enviando umbral Hum ${threshold}%..."
        )
    }

    fun sendPingCommand() {
        val token = _authToken.value.orEmpty()
        val payload = mqttManager.buildPingPayload(token = token)
        sendOrQueueCommand(
            cmdName = "PING",
            payload = payload,
            sendingLabel = "Enviando PING al ESP32..."
        )
    }

    /**
     * Prueba de rúbrica (Demo 9 min): envía un comando inexistente al ESP32 para
     * demostrar que rechaza con ERR:UNKNOWN_COMMAND sin accionar hardware.
     */
    fun sendUnknownCommandTest() {
        val token = _authToken.value.orEmpty()
        val payload = mqttManager.buildUnknownCommandTestPayload(token = token)
        viewModelScope.launch(Dispatchers.IO) {
            mqttManager.updatePendingAckStatus("Enviando prueba comando inexistente...", isError = false)
            val sent = mqttManager.publishCommandSync(payload)
            if (!sent) {
                mqttManager.updatePendingAckStatus("ERR:NO_CONEXION_BROKER (Conecta para prueba en vivo)", isError = true)
            }
        }
    }

    /**
     * Prueba de rúbrica (Demo 9 min): envía un valor fuera de rango (99.0 °C)
     * para demostrar que el firmware lo rechaza con ERR:OUT_OF_RANGE.
     */
    fun sendOutOfRangeTest() {
        val token = _authToken.value.orEmpty()
        val payload = mqttManager.buildThresholdPayload(threshold = 99.0, token = token)
        viewModelScope.launch(Dispatchers.IO) {
            mqttManager.updatePendingAckStatus("Enviando prueba fuera de rango (99.0 °C)...", isError = false)
            val sent = mqttManager.publishCommandSync(payload)
            if (!sent) {
                mqttManager.updatePendingAckStatus("ERR:NO_CONEXION_BROKER (Conecta para prueba en vivo)", isError = true)
            }
        }
    }

    private fun sendOrQueueCommand(cmdName: String, payload: String, sendingLabel: String) {
        viewModelScope.launch(Dispatchers.IO) {
            mqttManager.updatePendingAckStatus(sendingLabel, isError = false)
            val published = mqttManager.publishCommandSync(payload)
            if (!published) {
                val pending = PendingCommandEntity(
                    commandId = UUID.randomUUID().toString(),
                    cmdName = cmdName,
                    topic = mqttManager.commandTopic,
                    payload = payload,
                    createdAt = System.currentTimeMillis()
                )
                repository.enqueuePendingCommand(pending)
                mqttManager.updatePendingAckStatus(
                    "Sin conexión: '$cmdName' guardado en Room/SQLite para sincronizar al volver",
                    isError = false
                )
            }
        }
    }

    private suspend fun flushPendingCommands() {
        syncMutex.withLock {
            val pendingList = repository.getPendingCommands()
            if (pendingList.isEmpty()) return

            Log.i(TAG, "Sincronizando ${pendingList.size} comando(s) pendientes desde Room...")
            var syncedCount = 0
            for (item in pendingList) {
                if (!mqttManager.isConnected) break
                val published = mqttManager.publishCommandSync(item.payload, item.topic)
                if (published) {
                    repository.markCommandSynced(item.commandId)
                    syncedCount += 1
                    delay(150L)
                } else {
                    repository.incrementCommandRetry(item.commandId)
                    break
                }
            }
            if (syncedCount > 0) {
                mqttManager.updatePendingAckStatus(
                    "Sincronización automática: $syncedCount orden(es) enviada(s) desde SQLite",
                    isError = false
                )
            }
        }
    }

    // =========================================================================
    // BLOQUE E: GESTIÓN SEGURA DE CREDENCIALES SIN DEFAULTS (3.1.4.11)
    // =========================================================================

    fun updateAuthToken(newToken: String): Boolean {
        val cleanToken = newToken.trim()
        if (cleanToken.isEmpty()) return false
        val saved = secureStorage.saveAuthToken(cleanToken)
        if (saved) {
            _authToken.value = cleanToken
        }
        return saved
    }

    fun clearAuthToken() {
        secureStorage.clearAuthToken()
        _authToken.value = null
    }

    fun reconnect() {
        mqttManager.reconnect()
    }

    fun disconnect() {
        mqttManager.disconnect(manual = true)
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
        viewModelScope.launch(Dispatchers.IO) {
            repository.clearHistorial()
        }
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
        mqttManager.disconnect(manual = true)
    }
}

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
    val localCacheCount: Int = 0,
    val pendingSyncCount: Int = 0
)

class TelemetriaViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        private const val TAG = "TelemetriaViewModel"
        private const val COMMAND_ACK_TIMEOUT_MS = 5000L
    }

    private val database = AppDatabase.getInstance(application.applicationContext)
    private val repository = TelemetriaRepository(database.telemetriaDao())

    val mqttManager = MqttManager()

    private val _isAutoSimulating = MutableStateFlow(false)
    private val _telemetryTopic = MutableStateFlow(mqttManager.telemetryTopic)

    private var simulationJob: Job? = null
    private var commandTimeoutJob: Job? = null
    private var lastAlertTimestamp: Long = 0L
    private val syncMutex = Mutex()

    val screenState: StateFlow<TelemetriaScreenUiState> = combine(
        mqttManager.telemetriaState,
        repository.observeHistorial(50),
        _isAutoSimulating,
        _telemetryTopic,
        repository.observeTelemetryCount(),
        repository.observePendingCommandsCount()
    ) { values ->
        val telemetria = values[0] as TelemetriaUiState
        @Suppress("UNCHECKED_CAST")
        val historial = values[1] as List<LecturaHistorica>
        val isAutoSimulating = values[2] as Boolean
        val currentTopic = values[3] as String
        val localCacheCount = values[4] as Int
        val pendingSyncCount = values[5] as Int

        TelemetriaScreenUiState(
            telemetria = telemetria.copy(
                telemetryTopic = currentTopic
            ),
            historial = historial,
            isAutoSimulating = isAutoSimulating,
            brokerUri = mqttManager.serverUri,
            telemetryTopic = currentTopic,
            commandTopic = mqttManager.commandTopic,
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
                    turb = latest.turb,
                    st = latest.st,
                    actuatorState = latest.actuatorState,
                    uTemp = latest.uTemp,
                    uTurb = latest.uTurb,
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
                    turb = packet.turb,
                    st = packet.st,
                    actuatorState = packet.actuatorState ?: mqttManager.telemetriaState.value.actuatorState,
                    uTemp = packet.uTemp ?: mqttManager.telemetriaState.value.dynamicThreshold,
                    uTurb = packet.uTurb ?: mqttManager.telemetriaState.value.dynamicTurbidityThreshold,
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

    /**
     * Envía el umbral sin recortar localmente para permitir que el ESP32 valide
     * y responda ERR:OUT_OF_RANGE si está fuera de 10..60°C (Criterio 3.1.3.9).
     */
    fun sendThresholdCommand(threshold: Double) {
        val payload = mqttManager.buildThresholdPayload(threshold = threshold)
        sendOrQueueCommand(
            cmdName = "SET_UMBRAL:$threshold",
            payload = payload,
            sendingLabel = "Enviando umbral Temp ${threshold}°C..."
        )
    }

    /**
     * Envía el umbral de turbidez sin recortar localmente para validación en firmware (1..1000 NTU).
     */
    fun sendTurbidityThresholdCommand(threshold: Double) {
        val payload = mqttManager.buildTurbidityThresholdPayload(threshold = threshold)
        sendOrQueueCommand(
            cmdName = "SET_UMBRAL_TURB:$threshold",
            payload = payload,
            sendingLabel = "Enviando umbral Turb ${threshold} NTU..."
        )
    }

    fun sendPingCommand() {
        val payload = mqttManager.buildPingPayload()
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
        val payload = mqttManager.buildUnknownCommandTestPayload()
        val sendingLabel = "Enviando prueba comando inexistente..."
        commandTimeoutJob?.cancel()
        viewModelScope.launch(Dispatchers.IO) {
            mqttManager.updatePendingAckStatus(sendingLabel, isError = false)
            val sent = mqttManager.publishCommandSync(payload)
            if (sent) {
                if (mqttManager.telemetriaState.value.lastAckMessage == sendingLabel) {
                    scheduleCommandResponseTimeout(sendingLabel)
                }
            } else {
                commandTimeoutJob?.cancel()
                mqttManager.updatePendingAckStatus("ERR:NO_CONEXION_BROKER (Conecta para prueba en vivo)", isError = true)
            }
        }
    }

    /**
     * Prueba de rúbrica (Demo 9 min): envía un valor fuera de rango (99.0 °C)
     * para demostrar que el firmware lo rechaza con ERR:OUT_OF_RANGE.
     */
    fun sendOutOfRangeTest() {
        val payload = mqttManager.buildThresholdPayload(threshold = 99.0)
        val sendingLabel = "Enviando prueba fuera de rango (99.0 °C)..."
        commandTimeoutJob?.cancel()
        viewModelScope.launch(Dispatchers.IO) {
            mqttManager.updatePendingAckStatus(sendingLabel, isError = false)
            val sent = mqttManager.publishCommandSync(payload)
            if (sent) {
                if (mqttManager.telemetriaState.value.lastAckMessage == sendingLabel) {
                    scheduleCommandResponseTimeout(sendingLabel)
                }
            } else {
                commandTimeoutJob?.cancel()
                mqttManager.updatePendingAckStatus("ERR:NO_CONEXION_BROKER (Conecta para prueba en vivo)", isError = true)
            }
        }
    }

    private fun sendOrQueueCommand(cmdName: String, payload: String, sendingLabel: String) {
        commandTimeoutJob?.cancel()
        viewModelScope.launch(Dispatchers.IO) {
            mqttManager.updatePendingAckStatus(sendingLabel, isError = false)
            val published = mqttManager.publishCommandSync(payload)
            if (published) {
                if (mqttManager.telemetriaState.value.lastAckMessage == sendingLabel) {
                    scheduleCommandResponseTimeout(sendingLabel)
                }
            } else {
                commandTimeoutJob?.cancel()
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

    private fun scheduleCommandResponseTimeout(expectedSendingLabel: String) {
        commandTimeoutJob?.cancel()
        commandTimeoutJob = viewModelScope.launch(Dispatchers.IO) {
            delay(COMMAND_ACK_TIMEOUT_MS)
            val espOnline = mqttManager.telemetriaState.value.isEsp32Online
            val timeoutMsg = if (espOnline) {
                "ERR:SIN_RESPUESTA_ESP32 — El ESP32 está en línea pero no respondió en 5s (verifica que tenga el firmware actualizado)"
            } else {
                "ERR:SIN_RESPUESTA_ESP32 — El ESP32 no respondió en 5s (placa desconectada o sin respuesta)"
            }
            mqttManager.resolvePendingAckTimeout(
                expectedPendingMessage = expectedSendingLabel,
                timeoutMessage = timeoutMsg
            )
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
        val turb = 10.0 + Random.nextDouble(1.0, 15.0)
        val roundedTemp = Math.round(temp * 10.0) / 10.0
        val roundedTurb = Math.round(turb * 10.0) / 10.0
        mqttManager.publishTestMessage(roundedTemp, roundedTurb, "normal", false)
    }

    fun sendTestAlerta() {
        val alertType = Random.nextInt(3)
        val (temp, turb) = when (alertType) {
            0 -> Pair(41.5 + Random.nextDouble(0.5, 4.0), 18.0)
            1 -> Pair(26.0, 60.0 + Random.nextDouble(1.0, 30.0))
            else -> Pair(42.0 + Random.nextDouble(1.0, 3.0), 70.0 + Random.nextDouble(1.0, 30.0))
        }
        val roundedTemp = Math.round(temp * 10.0) / 10.0
        val roundedTurb = Math.round(turb * 10.0) / 10.0
        mqttManager.publishTestMessage(roundedTemp, roundedTurb, "alerta", true)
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
        commandTimeoutJob?.cancel()
        mqttManager.disconnect(manual = true)
    }
}

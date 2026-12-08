package com.example.mqtt

import android.util.Log
import com.example.model.MqttConnectionState
import com.example.model.TelemetriaUiState
import com.example.model.ValidTelemetryPacket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.squareup.moshi.JsonReader
import okio.Buffer
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken
import org.eclipse.paho.client.mqttv3.MqttCallbackExtended
import org.eclipse.paho.client.mqttv3.MqttClient
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.MqttException
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import org.json.JSONObject
import java.util.UUID
import kotlin.math.min

/**
 * Funciones puras de protocolo, validación de integridad y cálculo de backoff exponencial
 * (separadas para pruebas unitarias JVM determinísticas).
 */
object TelemetryProtocol {

    private const val BASE_BACKOFF_SECONDS = 2
    private const val MAX_BACKOFF_SECONDS = 60

    /**
     * Calcula espera creciente (backoff exponencial) con tope de 60 segundos:
     * intento 1 -> 2s, 2 -> 4s, 3 -> 8s, 4 -> 16s, 5 -> 32s, 6+ -> 60s.
     */
    fun computeBackoffSeconds(attempt: Int): Int {
        if (attempt <= 1) return BASE_BACKOFF_SECONDS
        val shift = min(attempt - 1, 5)
        val raw = BASE_BACKOFF_SECONDS shl shift
        return min(raw, MAX_BACKOFF_SECONDS)
    }

    /**
     * Valida estrictamente integridad de trama JSON de telemetría (Criterio 3.1.1.2).
     * Usa Moshi JsonReader en modo estricto (RFC 8259): descarta JSON truncado, corrupto,
     * sin campos obligatorios `temp`/`turb`, NaN/Infinito o fuera de rango físico coherente.
     */
    fun parseValidTelemetry(rawJson: String, nowMillis: Long = System.currentTimeMillis()): ValidTelemetryPacket? {
        val trimmed = rawJson.trim()
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) return null

        return try {
            val reader = JsonReader.of(Buffer().writeUtf8(trimmed)).apply {
                isLenient = false
            }

            var hasTemp = false
            var hasTurb = false
            var temp = Double.NaN
            var turb = Double.NaN
            var st = ""
            var actReported: Boolean? = null
            var uTempReported: Double? = null
            var uTurbReported: Double? = null
            var bootId = ""
            var espSeq = -1L
            var isCached = false

            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "temp" -> {
                        if (reader.peek() != JsonReader.Token.NUMBER) return null
                        temp = reader.nextDouble()
                        hasTemp = true
                    }
                    "turb" -> {
                        if (reader.peek() != JsonReader.Token.NUMBER) return null
                        turb = reader.nextDouble()
                        hasTurb = true
                    }
                    "st" -> {
                        if (reader.peek() != JsonReader.Token.STRING) return null
                        st = reader.nextString().trim()
                    }
                    "act" -> {
                        if (reader.peek() == JsonReader.Token.NUMBER) {
                            actReported = reader.nextInt() == 1
                        } else {
                            reader.skipValue()
                        }
                    }
                    "u_temp" -> {
                        if (reader.peek() == JsonReader.Token.NUMBER) {
                            uTempReported = reader.nextDouble().takeIf { it.isFinite() }
                        } else {
                            reader.skipValue()
                        }
                    }
                    "u_turb" -> {
                        if (reader.peek() == JsonReader.Token.NUMBER) {
                            uTurbReported = reader.nextDouble().takeIf { it.isFinite() }
                        } else {
                            reader.skipValue()
                        }
                    }
                    "boot" -> {
                        if (reader.peek() == JsonReader.Token.STRING) {
                            bootId = reader.nextString().trim()
                        } else {
                            reader.skipValue()
                        }
                    }
                    "seq" -> {
                        if (reader.peek() == JsonReader.Token.NUMBER) {
                            espSeq = reader.nextLong()
                        } else {
                            reader.skipValue()
                        }
                    }
                    "cached" -> {
                        if (reader.peek() == JsonReader.Token.BOOLEAN) {
                            isCached = reader.nextBoolean()
                        } else {
                            reader.skipValue()
                        }
                    }
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
            if (reader.peek() != JsonReader.Token.END_DOCUMENT) return null

            if (!hasTemp || !hasTurb) return null
            if (!temp.isFinite() || !turb.isFinite()) return null
            if (temp < -40.0 || temp > 125.0 || turb < 0.0 || turb > 3000.0) return null
            if (st.isEmpty()) return null

            ValidTelemetryPacket(
                temp = temp,
                turb = turb,
                st = st,
                actuatorState = actReported,
                uTemp = uTempReported,
                uTurb = uTurbReported,
                bootId = bootId,
                espSeq = espSeq,
                isCachedFromEsp = isCached,
                rawJson = trimmed,
                receivedAt = nowMillis
            )
        } catch (_: Exception) {
            null
        }
    }

}

/**
 * Gestor de comunicación bidireccional MQTT (App <-> ESP32).
 * Implementa:
 * - Reconexión automática con backoff exponencial (2s -> 4s -> 8s -> 16s -> 32s -> tope 60s) sin reiniciar la app.
 * - Validación estricta de tramas JSON e integridad de datos.
 * - Separación estricta entre `telemetryTopic` (RX) y `commandTopic` (TX).
 */
class MqttManager(
    private val brokerHost: String = "broker.hivemq.com",
    private val brokerPort: Int = 1883,
    initialTelemetryTopic: String = "inacap/ti3042/dupla_SR/rodrigotemp",
    initialCmdTopic: String = "inacap/ti3042/dupla_SR/rodrigocmd"
) {
    var telemetryTopic: String = initialTelemetryTopic
        private set
    var commandTopic: String = initialCmdTopic
        private set

    companion object {
        private const val TAG = "MqttManager"
    }

    val serverUri: String = "tcp://$brokerHost:$brokerPort"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _telemetriaState = MutableStateFlow(
        TelemetriaUiState(
            telemetryTopic = telemetryTopic,
            commandTopic = commandTopic
        )
    )
    val telemetriaState: StateFlow<TelemetriaUiState> = _telemetriaState.asStateFlow()

    private val _validatedPackets = MutableSharedFlow<ValidTelemetryPacket>(
        replay = 0,
        extraBufferCapacity = 64
    )
    val validatedPackets: SharedFlow<ValidTelemetryPacket> = _validatedPackets.asSharedFlow()

    @Volatile
    private var mqttClient: MqttClient? = null

    @Volatile
    private var userRequestedDisconnect = false

    @Volatile
    private var reconnectAttempt = 0

    private var reconnectJob: Job? = null

    val isConnected: Boolean
        get() = mqttClient?.isConnected == true

    /**
     * Inicia la conexión asíncrona al broker MQTT. Si falla, activa reconexión automática
     * con espera creciente y tope de 60s.
     */
    fun connect(isManualTrigger: Boolean = true) {
        if (isManualTrigger) {
            userRequestedDisconnect = false
            reconnectJob?.cancel()
            reconnectAttempt = 0
        }

        scope.launch(Dispatchers.IO) {
            if (mqttClient?.isConnected == true) {
                Log.d(TAG, "Cliente MQTT ya conectado")
                return@launch
            }

            _telemetriaState.update {
                it.copy(
                    connectionState = MqttConnectionState.Connecting,
                    nextRetrySeconds = 0
                )
            }

            try {
                // Cerrar instancia previa si quedó huérfana
                try {
                    mqttClient?.close()
                } catch (_: Exception) {
                }

                val clientId = "Android_DuplaSR_" + UUID.randomUUID().toString().take(8)
                val client = MqttClient(serverUri, clientId, MemoryPersistence())
                mqttClient = client

                client.setCallback(object : MqttCallbackExtended {
                    override fun connectComplete(reconnect: Boolean, serverURI: String?) {
                        Log.i(TAG, "Conexión MQTT exitosa (reconnect=$reconnect) a $serverURI")
                        reconnectAttempt = 0
                        reconnectJob?.cancel()
                        scope.launch(Dispatchers.IO) {
                            subscribeToTopics(client)
                            _telemetriaState.update {
                                it.copy(
                                    connectionState = MqttConnectionState.Connected,
                                    reconnectAttempt = 0,
                                    nextRetrySeconds = 0
                                )
                            }
                        }
                    }

                    override fun connectionLost(cause: Throwable?) {
                        val errorMsg = cause?.message ?: "Conexión perdida con el broker"
                        Log.w(TAG, "Conexión MQTT perdida: $errorMsg")
                        scope.launch(Dispatchers.IO) {
                            _telemetriaState.update {
                                it.copy(
                                    connectionState = MqttConnectionState.Disconnected,
                                    isEsp32Online = false
                                )
                            }
                            if (!userRequestedDisconnect) {
                                scheduleExponentialReconnect(errorMsg)
                            }
                        }
                    }

                    override fun messageArrived(topicReceived: String?, message: MqttMessage?) {
                        if (message == null) return
                        val payload = String(message.payload, Charsets.UTF_8).trim()
                        Log.d(TAG, "Mensaje MQTT recibido en '$topicReceived'")

                        scope.launch(Dispatchers.IO) {
                            processIncomingMessage(topicReceived, payload)
                        }
                    }

                    override fun deliveryComplete(token: IMqttDeliveryToken?) {
                        Log.d(TAG, "Entrega QoS completada: ${token?.messageId}")
                    }
                })

                val options = MqttConnectOptions().apply {
                    isCleanSession = true
                    connectionTimeout = 10
                    keepAliveInterval = 20
                    // Manejamos nuestro propio backoff exponencial determinístico
                    isAutomaticReconnect = false
                }

                Log.i(TAG, "Conectando al broker: $serverUri...")
                client.connect(options)

                // Garantizar actualización si connectComplete aún no disparó o ya está conectado
                if (client.isConnected) {
                    reconnectAttempt = 0
                    subscribeToTopics(client)
                    _telemetriaState.update {
                        it.copy(
                            connectionState = MqttConnectionState.Connected,
                            reconnectAttempt = 0,
                            nextRetrySeconds = 0
                        )
                    }
                }
            } catch (e: Exception) {
                val errorMsg = e.localizedMessage ?: "Error de conexión MQTT"
                Log.e(TAG, "Fallo al conectar a $serverUri: $errorMsg")
                _telemetriaState.update {
                    it.copy(
                        connectionState = MqttConnectionState.Error(errorMsg),
                        isEsp32Online = false
                    )
                }
                if (!userRequestedDisconnect) {
                    scheduleExponentialReconnect(errorMsg)
                }
            }
        }
    }

    /**
     * Programa reintentos con espera creciente (2s, 4s, 8s, 16s, 32s, tope 60s)
     * actualizando el contador regresivo para la UI sin reiniciar la aplicación.
     */
    private fun scheduleExponentialReconnect(reason: String) {
        if (reconnectJob?.isActive == true || userRequestedDisconnect) return

        reconnectAttempt += 1
        val attempt = reconnectAttempt
        val waitSeconds = TelemetryProtocol.computeBackoffSeconds(attempt)

        Log.w(TAG, "Reconexión #$attempt programada en ${waitSeconds}s (motivo: $reason)")

        reconnectJob = scope.launch(Dispatchers.IO) {
            for (remaining in waitSeconds downTo 1) {
                if (!isActive || userRequestedDisconnect) return@launch
                _telemetriaState.update {
                    it.copy(
                        reconnectAttempt = attempt,
                        nextRetrySeconds = remaining
                    )
                }
                delay(1000L)
            }
            if (!userRequestedDisconnect) {
                connect(isManualTrigger = false)
            }
        }
    }

    private fun subscribeToTopics(client: MqttClient) {
        try {
            if (client.isConnected) {
                client.subscribe(telemetryTopic, 1)
                client.subscribe("$commandTopic/ack", 1)
                Log.i(TAG, "Suscripción activa a: $telemetryTopic y $commandTopic/ack")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error suscribiendo a tópicos: ${e.message}", e)
        }
    }

    /**
     * Procesa mensaje entrante validando integridad antes de emitir.
     */
    fun processIncomingMessage(topic: String?, payload: String) {
        try {
            if (payload.startsWith("ACK:") || payload.startsWith("ERR:")) {
                handleAckString(payload)
                return
            }

            if (payload.startsWith("{") && payload.endsWith("}")) {
                val json = JSONObject(payload)
                if (json.has("ack") || json.has("err")) {
                    handleAckJson(json)
                    return
                }
                parseAndEmitTelemetry(payload)
            } else {
                Log.w(TAG, "Trama cortada o corrupta descartada: $payload")
                _telemetriaState.update {
                    it.copy(discardedCorruptCount = it.discardedCorruptCount + 1)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "JSON malformado descartado por integridad: ${e.message}")
            _telemetriaState.update {
                it.copy(discardedCorruptCount = it.discardedCorruptCount + 1)
            }
        }
    }

    private fun handleAckString(ackString: String) {
        val isError = ackString.startsWith("ERR:")
        val ts = System.currentTimeMillis()

        _telemetriaState.update { current ->
            var updatedActuator = current.actuatorState
            var updatedThreshold = current.dynamicThreshold
            var updatedTurbThreshold = current.dynamicTurbidityThreshold

            if (ackString.contains("ACTUADOR:1")) {
                updatedActuator = true
            } else if (ackString.contains("ACTUADOR:0")) {
                updatedActuator = false
            } else if (ackString.startsWith("ACK:SET_UMBRAL_TURB:")) {
                val parts = ackString.split(":")
                if (parts.size >= 3) {
                    parts[2].toDoubleOrNull()?.let { updatedTurbThreshold = it }
                }
            } else if (ackString.startsWith("ACK:SET_UMBRAL:") || ackString.startsWith("ACK:SET_UMBRAL_TEMP:")) {
                val parts = ackString.split(":")
                if (parts.size >= 3) {
                    parts[2].toDoubleOrNull()?.let { updatedThreshold = it }
                }
            }

            current.copy(
                lastAckMessage = ackString,
                lastAckTimestamp = ts,
                isAckError = isError,
                actuatorState = updatedActuator,
                dynamicThreshold = updatedThreshold,
                dynamicTurbidityThreshold = updatedTurbThreshold,
                isEsp32Online = true,
                lastLivePacketAt = ts,
                esp32SilenceSeconds = 0L
            )
        }
        Log.i(TAG, "Confirmación ESP32 procesada: $ackString")
    }

    private fun handleAckJson(json: JSONObject) {
        val isError = json.has("err")
        val ackMsg = if (isError) "ERR:${json.optString("err")}" else "ACK:${json.optString("ack")}"
        val ts = System.currentTimeMillis()

        _telemetriaState.update { current ->
            var updatedActuator = current.actuatorState
            if (json.has("act")) {
                updatedActuator = json.optInt("act", 0) == 1
            }
            var updatedThreshold = current.dynamicThreshold
            if (json.has("u_temp")) {
                updatedThreshold = json.optDouble("u_temp", current.dynamicThreshold)
            }
            var updatedTurbThreshold = current.dynamicTurbidityThreshold
            if (json.has("u_turb")) {
                updatedTurbThreshold = json.optDouble("u_turb", current.dynamicTurbidityThreshold)
            }

            current.copy(
                lastAckMessage = ackMsg,
                lastAckTimestamp = ts,
                isAckError = isError,
                actuatorState = updatedActuator,
                dynamicThreshold = updatedThreshold,
                dynamicTurbidityThreshold = updatedTurbThreshold,
                isEsp32Online = true,
                lastLivePacketAt = ts,
                esp32SilenceSeconds = 0L
            )
        }
    }

    /**
     * Valida y emite lectura íntegra en Dispatchers.IO + publica al SharedFlow de Room.
     */
    fun parseAndEmitTelemetry(rawJson: String) {
        val now = System.currentTimeMillis()
        val packet = TelemetryProtocol.parseValidTelemetry(rawJson, now)
        if (packet == null) {
            Log.w(TAG, "Trama de telemetría inválida descartada: $rawJson")
            _telemetriaState.update {
                it.copy(discardedCorruptCount = it.discardedCorruptCount + 1)
            }
            return
        }

        _validatedPackets.tryEmit(packet)

        _telemetriaState.update { current ->
            current.copy(
                temp = packet.temp,
                turb = packet.turb,
                st = packet.st,
                timestamp = packet.receivedAt,
                rawJson = packet.rawJson,
                totalMensajesRecibidos = current.totalMensajesRecibidos + 1,
                actuatorState = packet.actuatorState ?: current.actuatorState,
                dynamicThreshold = packet.uTemp ?: current.dynamicThreshold,
                dynamicTurbidityThreshold = packet.uTurb ?: current.dynamicTurbidityThreshold,
                isEsp32Online = true,
                lastLivePacketAt = packet.receivedAt,
                esp32SilenceSeconds = 0L,
                isShowingCachedData = false,
                lastPacketWasEspCached = packet.isCachedFromEsp
            )
        }
    }

    /**
     * Restaura la última lectura desde la caché local (Room/SQLite) sin sobrescribir la hora real original.
     */
    fun restoreCachedReading(
        temp: Double,
        turb: Double,
        st: String,
        actuatorState: Boolean,
        uTemp: Double,
        uTurb: Double,
        originalTimestamp: Long,
        wasEspCached: Boolean
    ) {
        _telemetriaState.update { current ->
            if (current.hasReceivedData) {
                current
            } else {
                current.copy(
                    temp = temp,
                    turb = turb,
                    st = st,
                    timestamp = originalTimestamp,
                    actuatorState = actuatorState,
                    dynamicThreshold = uTemp,
                    dynamicTurbidityThreshold = uTurb,
                    isShowingCachedData = true,
                    lastPacketWasEspCached = wasEspCached
                )
            }
        }
    }

    /**
     * Actualiza el estado de disponibilidad del ESP32 (apagado/sin respuesta tras >10s).
     */
    fun updateEsp32Liveness(nowMillis: Long = System.currentTimeMillis()) {
        _telemetriaState.update { current ->
            val refTime = current.lastLivePacketAt
            if (refTime <= 0L) {
                current.copy(isEsp32Online = false, esp32SilenceSeconds = 0L)
            } else {
                val silenceSec = ((nowMillis - refTime) / 1000L).coerceAtLeast(0L)
                current.copy(
                    isEsp32Online = silenceSec <= 10L,
                    esp32SilenceSeconds = silenceSec
                )
            }
        }
    }

    fun updatePendingAckStatus(message: String, isError: Boolean) {
        _telemetriaState.update {
            it.copy(
                lastAckMessage = message,
                lastAckTimestamp = System.currentTimeMillis(),
                isAckError = isError
            )
        }
    }

    /**
     * Si el estado sigue esperando la respuesta del comando (`expectedPendingMessage`),
     * lo reemplaza de forma atómica por un mensaje de error por timeout.
     * Evita sobrescribir una respuesta real (`ACK:` / `ERR:`) que haya llegado antes.
     */
    fun resolvePendingAckTimeout(expectedPendingMessage: String, timeoutMessage: String): Boolean {
        var updated = false
        _telemetriaState.update { current ->
            if (current.lastAckMessage == expectedPendingMessage) {
                updated = true
                current.copy(
                    lastAckMessage = timeoutMessage,
                    lastAckTimestamp = System.currentTimeMillis(),
                    isAckError = true
                )
            } else {
                current
            }
        }
        return updated
    }

    // =========================================================================
    // CONSTRUCCIÓN Y PUBLICACIÓN DE COMANDOS (APP -> ESP32)
    // =========================================================================

    fun buildThresholdPayload(threshold: Double): String {
        return JSONObject().apply {
            put("cmd", "SET_UMBRAL")
            put("val", threshold)
        }.toString()
    }

    fun buildTurbidityThresholdPayload(threshold: Double): String {
        return JSONObject().apply {
            put("cmd", "SET_UMBRAL_TURB")
            put("val", threshold)
        }.toString()
    }

    fun buildPingPayload(): String {
        return JSONObject().apply {
            put("cmd", "PING")
        }.toString()
    }

    fun buildUnknownCommandTestPayload(): String {
        return JSONObject().apply {
            put("cmd", "CMD_INEXISTENTE")
            put("val", 1)
        }.toString()
    }

    /**
     * Publica un payload JSON al tópico de comandos de forma síncrona en Dispatchers.IO.
     * Devuelve true si el broker aceptó el envío; false si no hay conexión o falló.
     */
    suspend fun publishCommandSync(payload: String, targetTopic: String = commandTopic): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                val client = mqttClient
                if (client != null && client.isConnected) {
                    val message = MqttMessage(payload.toByteArray(Charsets.UTF_8)).apply {
                        qos = 1
                    }
                    client.publish(targetTopic, message)
                    Log.i(TAG, "[TX CMD] $targetTopic -> $payload")
                    true
                } else {
                    false
                }
            } catch (e: Exception) {
                Log.w(TAG, "Fallo al publicar comando (${e.message}), se delegará a cola Room")
                false
            }
        }
    }

    /**
     * Publica mensaje simulado de telemetría (para pruebas en emulador sin placa física)
     */
    fun publishTestMessage(temp: Double, turb: Double, st: String, actuator: Boolean = false) {
        scope.launch(Dispatchers.IO) {
            try {
                val jsonObject = JSONObject().apply {
                    put("temp", temp)
                    put("turb", turb)
                    put("st", st)
                    put("act", if (actuator) 1 else 0)
                    put("u_temp", _telemetriaState.value.dynamicThreshold)
                    put("u_turb", _telemetriaState.value.dynamicTurbidityThreshold)
                }
                val payloadString = jsonObject.toString()
                val message = MqttMessage(payloadString.toByteArray(Charsets.UTF_8)).apply {
                    qos = 1
                }

                val client = mqttClient
                if (client != null && client.isConnected) {
                    client.publish(telemetryTopic, message)
                } else {
                    parseAndEmitTelemetry(payloadString)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error publicando mensaje de prueba: ${e.message}", e)
            }
        }
    }

    fun updateTelemetryTopic(newTopic: String) {
        val cleanTopic = newTopic.trim()
        if (cleanTopic.isEmpty() || cleanTopic == telemetryTopic) return
        scope.launch(Dispatchers.IO) {
            val client = mqttClient
            if (client != null && client.isConnected) {
                try {
                    client.unsubscribe(telemetryTopic)
                } catch (e: Exception) {
                    Log.w(TAG, "Error desuscribiendo: ${e.message}")
                }
            }
            telemetryTopic = cleanTopic
            _telemetriaState.update { it.copy(telemetryTopic = cleanTopic) }
            if (client != null && client.isConnected) {
                subscribeToTopics(client)
            }
        }
    }

    fun disconnect(manual: Boolean = true) {
        if (manual) {
            userRequestedDisconnect = true
            reconnectJob?.cancel()
        }
        scope.launch(Dispatchers.IO) {
            try {
                mqttClient?.let { client ->
                    if (client.isConnected) {
                        client.disconnect(1000)
                    }
                    client.close()
                }
            } catch (e: MqttException) {
                Log.w(TAG, "Error en desconexión: ${e.message}")
            } finally {
                mqttClient = null
                _telemetriaState.update {
                    it.copy(
                        connectionState = MqttConnectionState.Disconnected,
                        isEsp32Online = false
                    )
                }
            }
        }
    }

    fun reconnect() {
        userRequestedDisconnect = false
        reconnectJob?.cancel()
        reconnectAttempt = 0
        scope.launch(Dispatchers.IO) {
            try {
                mqttClient?.let { client ->
                    if (client.isConnected) client.disconnect(500)
                    client.close()
                }
            } catch (_: Exception) {
            } finally {
                mqttClient = null
            }
            connect(isManualTrigger = true)
        }
    }
}

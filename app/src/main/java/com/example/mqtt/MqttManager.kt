package com.example.mqtt

import android.util.Log
import com.example.model.MqttConnectionState
import com.example.model.TelemetriaUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken
import org.eclipse.paho.client.mqttv3.MqttCallbackExtended
import org.eclipse.paho.client.mqttv3.MqttClient
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.MqttException
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import org.json.JSONObject
import java.util.UUID

/**
 * Gestor de conexión MQTT para recibir telemetría IoT desde el ESP32
 * Broker: broker.hivemq.com:1883 (sin autenticación)
 * Tópico: inacap/ti3042/dupla_SR/rodrigotemp
 */
class MqttManager(
    private val brokerHost: String = "broker.hivemq.com",
    private val brokerPort: Int = 1883,
    initialTopic: String = "inacap/ti3042/dupla_SR/rodrigotemp"
) {
    var topic: String = initialTopic
        private set
    companion object {
        private const val TAG = "MqttManager"
    }

    val serverUri: String = "tcp://$brokerHost:$brokerPort"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _telemetriaState = MutableStateFlow(TelemetriaUiState())
    val telemetriaState: StateFlow<TelemetriaUiState> = _telemetriaState.asStateFlow()

    private var mqttClient: MqttClient? = null

    /**
     * Inicia la conexión asíncrona al broker HiveMQ y se suscribe al tópico
     */
    fun connect() {
        scope.launch(Dispatchers.IO) {
            if (mqttClient?.isConnected == true) {
                Log.d(TAG, "Cliente MQTT ya se encuentra conectado")
                return@launch
            }

            _telemetriaState.update {
                it.copy(connectionState = MqttConnectionState.Connecting)
            }

            try {
                val clientId = "ESP32_Watcher_" + UUID.randomUUID().toString().take(8)
                val client = MqttClient(serverUri, clientId, MemoryPersistence())
                mqttClient = client

                client.setCallback(object : MqttCallbackExtended {
                    override fun connectComplete(reconnect: Boolean, serverURI: String?) {
                        Log.i(TAG, "Conexión MQTT exitosa (reconnect=$reconnect) a $serverURI")
                        scope.launch(Dispatchers.IO) {
                            subscribeToTopic(client)
                            _telemetriaState.update {
                                it.copy(connectionState = MqttConnectionState.Connected)
                            }
                        }
                    }

                    override fun connectionLost(cause: Throwable?) {
                        val errorMsg = cause?.message ?: "Conexión perdida con el broker"
                        Log.w(TAG, "Conexión MQTT perdida: $errorMsg")
                        scope.launch(Dispatchers.IO) {
                            _telemetriaState.update {
                                it.copy(connectionState = MqttConnectionState.Disconnected)
                            }
                        }
                    }

                    override fun messageArrived(topicReceived: String?, message: MqttMessage?) {
                        if (message == null) return
                        val payload = String(message.payload, Charsets.UTF_8)
                        Log.d(TAG, "Mensaje MQTT recibido en '$topicReceived': $payload")

                        // Procesar y parsear en Dispatchers.IO
                        scope.launch(Dispatchers.IO) {
                            parseAndEmitTelemetry(payload)
                        }
                    }

                    override fun deliveryComplete(token: IMqttDeliveryToken?) {
                        Log.d(TAG, "Entrega de mensaje completada: ${token?.messageId}")
                    }
                })

                val options = MqttConnectOptions().apply {
                    isCleanSession = true
                    connectionTimeout = 15
                    keepAliveInterval = 30
                    isAutomaticReconnect = true
                    // Sin autenticación según requerimiento
                }

                Log.i(TAG, "Conectando a broker: $serverUri...")
                client.connect(options)

            } catch (e: Exception) {
                val errorMsg = e.localizedMessage ?: "Error de conexión MQTT"
                Log.e(TAG, "Fallo al conectar a $serverUri: $errorMsg", e)
                _telemetriaState.update {
                    it.copy(connectionState = MqttConnectionState.Error(errorMsg))
                }
            }
        }
    }

    /**
     * Suscripción segura al tópico de telemetría
     */
    private fun subscribeToTopic(client: MqttClient) {
        try {
            if (client.isConnected) {
                client.subscribe(topic, 1)
                Log.i(TAG, "Suscripción activa al tópico: $topic")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error suscribiendo al tópico '$topic': ${e.message}", e)
        }
    }

    /**
     * Parsea de forma segura el JSON {"temp":24.5, "hum":60, "st":"normal"}
     * y emite a StateFlow<TelemetriaUiState> con timestamp actual.
     */
    fun parseAndEmitTelemetry(rawJson: String) {
        try {
            val json = JSONObject(rawJson)

            // Parseo seguro tolerante a entero/decimal o nulls
            val temp = if (json.has("temp")) json.optDouble("temp", 0.0) else 0.0
            val hum = if (json.has("hum")) json.optDouble("hum", 0.0) else 0.0
            val st = if (json.has("st")) json.optString("st", "desconocido") else "desconocido"
            val timestamp = System.currentTimeMillis()

            _telemetriaState.update { current ->
                current.copy(
                    temp = temp,
                    hum = hum,
                    st = st,
                    timestamp = timestamp,
                    rawJson = rawJson,
                    totalMensajesRecibidos = current.totalMensajesRecibidos + 1
                )
            }
            Log.d(TAG, "Telemetría emitida: temp=$temp, hum=$hum, st=$st, ts=$timestamp")
        } catch (e: Exception) {
            Log.e(TAG, "Error parseando JSON de telemetría: $rawJson - ${e.message}")
        }
    }

    /**
     * Publica un mensaje simulado al broker para pruebas de integración o demostración
     */
    fun publishTestMessage(temp: Double, hum: Double, st: String) {
        scope.launch(Dispatchers.IO) {
            try {
                val jsonObject = JSONObject().apply {
                    put("temp", temp)
                    put("hum", hum)
                    put("st", st)
                }
                val payloadString = jsonObject.toString()
                val message = MqttMessage(payloadString.toByteArray(Charsets.UTF_8)).apply {
                    qos = 1
                }

                val client = mqttClient
                if (client != null && client.isConnected) {
                    client.publish(topic, message)
                    Log.i(TAG, "Mensaje de prueba publicado en $topic: $payloadString")
                } else {
                    Log.w(TAG, "Cliente desconectado al intentar publicar. Procesando localmente como fallback.")
                    parseAndEmitTelemetry(payloadString)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error publicando mensaje MQTT: ${e.message}", e)
            }
        }
    }

    /**
     * Desconecta limpiamente el cliente
     */
    fun disconnect() {
        scope.launch(Dispatchers.IO) {
            try {
                mqttClient?.let { client ->
                    if (client.isConnected) {
                        client.disconnect(1000)
                    }
                    client.close()
                }
            } catch (e: MqttException) {
                Log.w(TAG, "Error durante desconexión MQTT: ${e.message}")
            } finally {
                mqttClient = null
                _telemetriaState.update {
                    it.copy(connectionState = MqttConnectionState.Disconnected)
                }
            }
        }
    }

    /**
     * Permite cambiar dinámicamente el tópico al que se suscribe la app
     */
    fun updateTopic(newTopic: String) {
        val cleanTopic = newTopic.trim()
        if (cleanTopic.isEmpty() || cleanTopic == topic) return
        scope.launch(Dispatchers.IO) {
            val client = mqttClient
            if (client != null && client.isConnected) {
                try {
                    client.unsubscribe(topic)
                    Log.i(TAG, "Desuscrito del tópico anterior: $topic")
                } catch (e: Exception) {
                    Log.w(TAG, "Error desuscribiendo: ${e.message}")
                }
            }
            topic = cleanTopic
            if (client != null && client.isConnected) {
                subscribeToTopic(client)
            }
        }
    }

    /**
     * Reconecta al broker
     */
    fun reconnect() {
        disconnect()
        connect()
    }
}

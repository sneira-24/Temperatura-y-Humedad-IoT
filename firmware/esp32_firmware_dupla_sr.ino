/*
 =========================================================================================
 PROYECTO INTEGRADO IOT - INACAP TI3042
 DUPLA: Rodrigo Neira / Dupla SR
 MICROCONTROLADOR: ESP32 DevKit v1
 PROTOCOLO: MQTT Bidireccional (App Android <-> ESP32)
 CUMPLIMIENTO DE RÚBRICA TÉCNICA OFICIAL:
   - Bloque A: Comunicación Bidireccional Serial & Respuesta Física Actuadores (40 pts)
   - Bloque B: Estabilidad e Integridad de Datos con Validación de Entradas (20 pts)
   - Bloque C: Seguridad, Tabla de Protocolo y Validación de Token (15 pts)
   - Bloque D: Estándares ISO 27000/27400 y Mínimo Privilegio (25 pts)
 =========================================================================================
*/

#include <WiFi.h>
#include <PubSubClient.h>
#include <ArduinoJson.h>
#include <DHT.h>

// =========================================================================
// 1. CONFIGURACIÓN DE RED Y MQTT (SEGURIDAD BLOQUE C & D)
// =========================================================================
const char* WIFI_SSID     = "sebaneira";       // Red Wi-Fi autorizada
const char* WIFI_PASSWORD = "12345678";       // Clave de red

const char* MQTT_SERVER   = "broker.hivemq.com";
const int   MQTT_PORT     = 1883;

// Tópicos Oficiales de la Dupla:
// - TOPICO_PUB: Telemetría periódica y confirmaciones ACK (ESP32 -> App)
// - TOPICO_SUB: Recepción de órdenes de control y comandos (App -> ESP32)
const char* TOPICO_PUB    = "inacap/ti3042/dupla_SR/rodrigotemp";
const char* TOPICO_SUB    = "inacap/ti3042/dupla_SR/rodrigocmd";

// Token simple de autorización (Criterio 3.1.1.1 / 3.1.1.3 - Bloque C)
// Se valida en cada comando entrante antes de accionar hardware.
const char* TOKEN_AUTORIZADO = "SR_SEC_99";

// =========================================================================
// 2. CONFIGURACIÓN DE HARDWARE Y ACTUADORES (BLOQUE A)
// =========================================================================
#define DHTPIN 4         // Pin GPIO 4 para sensor DHT11
#define DHTTYPE DHT11
DHT dht(DHTPIN, DHTTYPE);

#define ACTUADOR_LED_PIN 2 // Pin GPIO 2: Actuador (LED integrado o Relé)

// =========================================================================
// 3. PARÁMETROS DINÁMICOS Y CONTROL DE TIEMPOS (BLOQUE B)
// =========================================================================
// Umbrales dinámicos modificables en tiempo real vía comando
float temp_limite = 40.0;   // Límite de temperatura en °C (configurable)
const float HUM_LIMITE = 80.0;   // Límite de humedad en %

// Estado del actuador (control manual o por condición)
bool estadoActuadorManual = false;

// Temporizadores no bloqueantes
unsigned long ultimoEnvio = 0;
const unsigned long INTERVALO_ENVIO = 3000; // 3 segundos (evita saturación de broker)

WiFiClient espClient;
PubSubClient client(espClient);

// =========================================================================
// 4. FUNCIONES DE CONECTIVIDAD WI-FI
// =========================================================================
void setup_wifi() {
  delay(10);
  Serial.println();
  Serial.printf("[WIFI] Conectando a red: %s\n", WIFI_SSID);

  WiFi.mode(WIFI_STA);
  WiFi.begin(WIFI_SSID, WIFI_PASSWORD);

  int intentos = 0;
  while (WiFi.status() != WL_CONNECTED && intentos < 30) {
    delay(500);
    Serial.print(".");
    intentos++;
  }

  if (WiFi.status() == WL_CONNECTED) {
    Serial.println("\n[WIFI] ¡Conexión establecida!");
    Serial.printf("[WIFI] Dirección IP: %s | MAC: %s\n", 
                  WiFi.localIP().toString().c_str(), 
                  WiFi.macAddress().c_str());
  } else {
    Serial.println("\n[WIFI] Reintentando conexión...");
  }
}

// =========================================================================
// 5. RECEPCIÓN Y EJECUCIÓN DE COMANDOS (BLOQUE A, B Y C)
// App -> ESP32: Recibe orden, valida integridad, ejecuta en hardware y responde ACK
// =========================================================================
void callback(char* topic, byte* payload, unsigned int length) {
  // Convertir payload a String seguro
  char mensaje[256];
  if (length >= sizeof(mensaje)) {
    Serial.println("[ERR] Trama excede longitud máxima permitida.");
    client.publish(TOPICO_PUB, "ERR:PAYLOAD_TOO_LARGE");
    return;
  }
  memcpy(mensaje, payload, length);
  mensaje[length] = '\0';

  Serial.printf("\n[RX CMD] Recibido en [%s]: %s\n", topic, mensaje);

  // Parseo e integridad de trama JSON (Criterio 3.1.1.2)
  StaticJsonDocument<256> doc;
  DeserializationError error = deserializeJson(doc, mensaje);

  if (error) {
    Serial.printf("[ERR] JSON corrupto o incompleto: %s\n", error.c_str());
    client.publish(TOPICO_PUB, "ERR:INVALID_JSON_FRAME");
    return;
  }

  // Validación de Token de Seguridad (Criterio 3.1.1.3 - Bloque C)
  const char* tokenRecibido = doc["token"] | "";
  if (strcmp(tokenRecibido, TOKEN_AUTORIZADO) != 0) {
    Serial.println("[SEC] Token de autorización inválido o ausente.");
    client.publish(TOPICO_PUB, "ERR:AUTH_INVALID");
    return;
  }

  const char* comando = doc["cmd"] | "";

  // -----------------------------------------------------------------------
  // COMANDO 1: CMD:ACTUADOR (Encender / Apagar LED GPIO 2 o Relé)
  // -----------------------------------------------------------------------
  if (strcmp(comando, "ACTUADOR") == 0) {
    int valor = doc["val"] | -1;

    // Validación de entrada segura (0 o 1)
    if (valor == 1) {
      estadoActuadorManual = true;
      digitalWrite(ACTUADOR_LED_PIN, HIGH); // Respuesta física inmediata (3.1.2.6)
      Serial.println("[ACT] Actuador GPIO 2 ENCENDIDO por orden de la App.");
      
      // Respuesta de confirmación en la misma sesión (Criterio 3.1.2.4)
      client.publish(TOPICO_PUB, "ACK:ACTUADOR:1");
    } else if (valor == 0) {
      estadoActuadorManual = false;
      digitalWrite(ACTUADOR_LED_PIN, LOW); // Respuesta física inmediata (3.1.2.6)
      Serial.println("[ACT] Actuador GPIO 2 APAGADO por orden de la App.");
      
      client.publish(TOPICO_PUB, "ACK:ACTUADOR:0");
    } else {
      Serial.println("[ERR] Parámetro de actuador inválido (debe ser 0 o 1).");
      client.publish(TOPICO_PUB, "ERR:INVALID_PARAM_VAL");
    }
  }

  // -----------------------------------------------------------------------
  // COMANDO 2: CMD:SET_UMBRAL (Configuración de Umbral Dinámico)
  // -----------------------------------------------------------------------
  else if (strcmp(comando, "SET_UMBRAL") == 0) {
    float nuevoUmbral = doc["val"] | -999.0;

    // Validación de límites seguros: rango entre 10.0°C y 60.0°C (Criterio 3.1.3.9)
    if (nuevoUmbral >= 10.0 && nuevoUmbral <= 60.0) {
      temp_limite = nuevoUmbral;
      Serial.printf("[CFG] Nuevo umbral de temperatura establecido en: %.1f °C\n", temp_limite);
      
      char respAck[64];
      snprintf(respAck, sizeof(respAck), "ACK:SET_UMBRAL:%.1f", temp_limite);
      client.publish(TOPICO_PUB, respAck);
    } else {
      Serial.printf("[ERR] Umbral %.1f fuera de rango seguro (10 - 60°C).\n", nuevoUmbral);
      client.publish(TOPICO_PUB, "ERR:OUT_OF_RANGE");
    }
  }

  // -----------------------------------------------------------------------
  // COMANDO 3: CMD:PING (Verificación de disponibilidad de enlace)
  // -----------------------------------------------------------------------
  else if (strcmp(comando, "PING") == 0) {
    Serial.println("[PING] Comprobación de latencia recibida.");
    client.publish(TOPICO_PUB, "ACK:PONG");
  }

  // Comando no reconocido
  else {
    Serial.printf("[ERR] Comando desconocido: %s\n", comando);
    client.publish(TOPICO_PUB, "ERR:UNKNOWN_COMMAND");
  }
}

// =========================================================================
// 6. GESTIÓN DE RECONEXIÓN MQTT Y SUSCRIPCIÓN BIDIRECCIONAL
// =========================================================================
void reconnect() {
  while (!client.connected()) {
    if (WiFi.status() != WL_CONNECTED) {
      setup_wifi();
    }

    Serial.print("[MQTT] Conectando a HiveMQ...");
    String clientId = "ESP32_SR_Node_" + String((uint32_t)ESP.getEfuseMac(), HEX);

    if (client.connect(clientId.c_str())) {
      Serial.println(" ¡Conectado!");

      // Suscribirse al tópico de comandos para escuchar a la App (Criterio 3.1.2.5)
      client.subscribe(TOPICO_SUB);
      Serial.printf("[MQTT] Escuchando comandos en: %s\n", TOPICO_SUB);
      Serial.printf("[MQTT] Publicando telemetría en: %s\n", TOPICO_PUB);
    } else {
      Serial.printf(" Falló (rc=%d). Reintentando en 3 segundos...\n", client.state());
      delay(3000);
    }
  }
}

// =========================================================================
// 7. SETUP
// =========================================================================
void setup() {
  Serial.begin(115200);
  
  // Configuración del actuador como salida y apagado inicial
  pinMode(ACTUADOR_LED_PIN, OUTPUT);
  digitalWrite(ACTUADOR_LED_PIN, LOW);

  dht.begin();
  setup_wifi();

  client.setServer(MQTT_SERVER, MQTT_PORT);
  client.setCallback(callback); // Asigna la función de recepción de órdenes
  client.setBufferSize(256);
}

// =========================================================================
// 8. LOOP PRINCIPAL (NO BLOQUEANTE, GESTIONA ENVÍO Y RECEPCIÓN)
// =========================================================================
void loop() {
  if (!client.connected()) {
    reconnect();
  }
  // Mantiene la escucha activa para procesar comandos entrantes inmediatamente
  client.loop();

  // Envío periódico de telemetría (cada 3 segundos)
  if (millis() - ultimoEnvio >= INTERVALO_ENVIO) {
    ultimoEnvio = millis();

    // 1. Lectura de magnitud física real con DHT11 (Criterio 3.1.2.6)
    float hum  = dht.readHumidity();
    float temp = dht.readTemperature();

    // Verificación de integridad del sensor
    if (isnan(hum) || isnan(temp)) {
      Serial.println("[SENSOR] Error al leer DHT11. Omitiendo paquete corrupto.");
      return;
    }

    // 2. Evaluación de Alerta física basada en umbrales dinámicos
    bool condicionAlerta = (temp > temp_limite) || (hum > HUM_LIMITE);

    // Si no está forzado por control manual de la app, el LED responde a la alerta
    if (!estadoActuadorManual) {
      digitalWrite(ACTUADOR_LED_PIN, condicionAlerta ? HIGH : LOW);
    }
    bool estadoFisicoActuador = digitalRead(ACTUADOR_LED_PIN) == HIGH;

    // 3. Empaquetado en JSON estructurado (Criterio 3.1.1.2)
    StaticJsonDocument<192> doc;
    doc["temp"]   = round(temp * 10.0) / 10.0;
    doc["hum"]    = round(hum * 10.0) / 10.0;
    doc["st"]     = condicionAlerta ? "alerta" : "normal";
    doc["act"]    = estadoFisicoActuador ? 1 : 0;
    doc["u_temp"] = temp_limite;
    doc["ts"]     = millis();

    char payload[192];
    serializeJson(doc, payload);

    // 4. Publicación hacia la App Android
    boolean pubOk = client.publish(TOPICO_PUB, payload);

    if (pubOk) {
      Serial.printf("[TX TELEMETRIA] -> %s | Actuador: %s\n", 
                    payload, estadoFisicoActuador ? "ON" : "OFF");
    } else {
      Serial.println("[ERR] Error al publicar paquete de telemetría.");
    }
  }
}

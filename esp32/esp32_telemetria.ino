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
const char* TOPICO_PUB    = "inacap/ti3042/dupla_SR/rodrigotemp";
const char* TOPICO_SUB    = "inacap/ti3042/dupla_SR/rodrigocmd";

// Token simple de autorización (Criterio 3.1.1.1 / 3.1.1.3 - Bloque C)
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
float temp_limite = 40.0;   // Límite de temperatura en °C (configurable dinámicamente)
const float HUM_LIMITE = 80.0;   // Límite de humedad en %

bool estadoActuadorManual = false;

unsigned long ultimoEnvio = 0;
const unsigned long INTERVALO_ENVIO = 3000; // 3 segundos (no saturante)

WiFiClient espClient;
PubSubClient client(espClient);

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
    Serial.printf("[WIFI] Dirección IP: %s\n", WiFi.localIP().toString().c_str());
  } else {
    Serial.println("\n[WIFI] Reintentando conexión...");
  }
}

void callback(char* topic, byte* payload, unsigned int length) {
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

  // COMANDO 1: ACTUADOR
  if (strcmp(comando, "ACTUADOR") == 0) {
    int valor = doc["val"] | -1;

    if (valor == 1) {
      estadoActuadorManual = true;
      digitalWrite(ACTUADOR_LED_PIN, HIGH);
      Serial.println("[ACT] Actuador GPIO 2 ENCENDIDO.");
      client.publish(TOPICO_PUB, "ACK:ACTUADOR:1");
    } else if (valor == 0) {
      estadoActuadorManual = false;
      digitalWrite(ACTUADOR_LED_PIN, LOW);
      Serial.println("[ACT] Actuador GPIO 2 APAGADO.");
      client.publish(TOPICO_PUB, "ACK:ACTUADOR:0");
    } else {
      client.publish(TOPICO_PUB, "ERR:INVALID_PARAM_VAL");
    }
  }

  // COMANDO 2: SET_UMBRAL
  else if (strcmp(comando, "SET_UMBRAL") == 0) {
    float nuevoUmbral = doc["val"] | -999.0;

    if (nuevoUmbral >= 10.0 && nuevoUmbral <= 60.0) {
      temp_limite = nuevoUmbral;
      Serial.printf("[CFG] Umbral actualizado: %.1f °C\n", temp_limite);
      
      char respAck[64];
      snprintf(respAck, sizeof(respAck), "ACK:SET_UMBRAL:%.1f", temp_limite);
      client.publish(TOPICO_PUB, respAck);
    } else {
      client.publish(TOPICO_PUB, "ERR:OUT_OF_RANGE");
    }
  }

  // COMANDO 3: PING
  else if (strcmp(comando, "PING") == 0) {
    client.publish(TOPICO_PUB, "ACK:PONG");
  }

  else {
    client.publish(TOPICO_PUB, "ERR:UNKNOWN_COMMAND");
  }
}

void reconnect() {
  while (!client.connected()) {
    if (WiFi.status() != WL_CONNECTED) {
      setup_wifi();
    }

    Serial.print("[MQTT] Conectando a HiveMQ...");
    String clientId = "ESP32_SR_Node_" + String((uint32_t)ESP.getEfuseMac(), HEX);

    if (client.connect(clientId.c_str())) {
      Serial.println(" ¡Conectado!");
      client.subscribe(TOPICO_SUB);
    } else {
      delay(3000);
    }
  }
}

void setup() {
  Serial.begin(115200);
  pinMode(ACTUADOR_LED_PIN, OUTPUT);
  digitalWrite(ACTUADOR_LED_PIN, LOW);

  dht.begin();
  setup_wifi();

  client.setServer(MQTT_SERVER, MQTT_PORT);
  client.setCallback(callback);
  client.setBufferSize(256);
}

void loop() {
  if (!client.connected()) {
    reconnect();
  }
  client.loop();

  if (millis() - ultimoEnvio >= INTERVALO_ENVIO) {
    ultimoEnvio = millis();

    float hum  = dht.readHumidity();
    float temp = dht.readTemperature();

    if (isnan(hum) || isnan(temp)) {
      return;
    }

    bool condicionAlerta = (temp > temp_limite) || (hum > HUM_LIMITE);

    if (!estadoActuadorManual) {
      digitalWrite(ACTUADOR_LED_PIN, condicionAlerta ? HIGH : LOW);
    }
    bool estadoFisicoActuador = digitalRead(ACTUADOR_LED_PIN) == HIGH;

    StaticJsonDocument<192> doc;
    doc["temp"]   = round(temp * 10.0) / 10.0;
    doc["hum"]    = round(hum * 10.0) / 10.0;
    doc["st"]     = condicionAlerta ? "alerta" : "normal";
    doc["act"]    = estadoFisicoActuador ? 1 : 0;
    doc["u_temp"] = temp_limite;
    doc["ts"]     = millis();

    char payload[192];
    serializeJson(doc, payload);

    client.publish(TOPICO_PUB, payload);
    Serial.printf("[PUB] %s\n", payload);
  }
}

/*
 =========================================================================================
 PROYECTO IOT INACAP TI3042 - ESP32 BIDIRECCIONAL (COMPLETO)
 DUPLA: Rodrigo Neira / Dupla SR
 =========================================================================================
*/

#include <WiFi.h>
#include <PubSubClient.h>
#include <ArduinoJson.h>
#include <DHT.h>

// --- Configuración de Red Wi-Fi ---
const char* ssid = "sebaneira";
const char* password = "12345678";

// --- Configuración MQTT ---
const char* mqtt_server = "broker.hivemq.com";
const int mqtt_port = 1883; 

// SEPARACIÓN ESTRICTA DE CANALES (EVITA BUCLES):
// 1. TOPICO_PUB: Solo salida del ESP32 hacia la App (Telemetría y ACKs)
const char* TOPICO_PUB = "inacap/ti3042/dupla_SR/rodrigotemp";

// 2. TOPICO_CMD: Solo entrada de órdenes desde la App hacia el ESP32
const char* TOPICO_CMD = "inacap/ti3042/dupla_SR/rodrigocmd";

WiFiClient espClient;
PubSubClient client(espClient);

// --- Configuración del Sensor DHT11 y LED ---
#define DHTPIN 4     // Pin GPIO conectado al DHT11
#define DHTTYPE DHT11
DHT dht(DHTPIN, DHTTYPE);

#define LED_PIN 2    // Pin del LED (GPIO 2)

// --- Variables de Control y Umbrales Dinámicos ---
float TEMP_LIMITE = 40.0;       // Umbral dinámico temperatura (°C)
float HUM_LIMITE  = 80.0;       // Umbral dinámico humedad (%)

bool controlManualActivo = false; // true = forzado por app, false = automático por sensor
bool estadoLedManual = false;

// --- Control de Tiempos no bloqueante ---
unsigned long ultimoEnvio = 0;
const unsigned long INTERVALO = 3000; // Cada 3 segundos

void setup_wifi() {
  delay(10);
  Serial.println();
  Serial.print("[WiFi] Conectando a ");
  Serial.println(ssid);

  WiFi.mode(WIFI_STA);
  WiFi.begin(ssid, password);

  while (WiFi.status() != WL_CONNECTED) {
    delay(500);
    Serial.print(".");
  }

  Serial.println("\n[WiFi] Conectado!");
  Serial.print("[WiFi] IP: ");
  Serial.println(WiFi.localIP());
}

// =========================================================================
// FUNCIÓN CALLBACK: PROCESA EXCLUSIVAMENTE COMANDOS DE LA APP
// =========================================================================
void callback(char* topic, byte* payload, unsigned int length) {
  // FILTRO ANTI-BUCLE: Ignora mensajes que no sean del tópico de comandos
  if (strcmp(topic, TOPICO_CMD) != 0) {
    return;
  }

  char mensaje[128];
  if (length >= sizeof(mensaje)) return;
  memcpy(mensaje, payload, length);
  mensaje[length] = '\0';

  Serial.printf("[RX COMANDO] %s\n", mensaje);

  // Deserializar JSON del comando
  StaticJsonDocument<128> doc;
  DeserializationError err = deserializeJson(doc, mensaje);
  if (err) {
    Serial.println("[ERR] Trama no es JSON válido.");
    return;
  }

  const char* cmd = doc["cmd"] | "";

  // 1. COMANDO ACTUADOR (Encender / Apagar)
  if (strcmp(cmd, "ACTUADOR") == 0) {
    int val = doc["val"] | 0;
    controlManualActivo = true;
    estadoLedManual = (val == 1);

    // Accionar el hardware físico inmediatamente
    digitalWrite(LED_PIN, estadoLedManual ? HIGH : LOW);
    
    // Responder confirmación ACK hacia TOPICO_PUB para la App
    if (val == 1) {
      client.publish(TOPICO_PUB, "ACK:ACTUADOR:1");
      Serial.println("[ACTUADOR] LED Encendido por comando de la App.");
    } else {
      client.publish(TOPICO_PUB, "ACK:ACTUADOR:0");
      Serial.println("[ACTUADOR] LED Apagado por comando de la App.");
    }
  }

  // 2. COMANDO SET_UMBRAL (Ajustar Umbral de Temperatura)
  else if (strcmp(cmd, "SET_UMBRAL") == 0) {
    float nuevoUmbral = doc["val"] | -1.0;

    // Validación de límites seguros (10 a 60 °C)
    if (nuevoUmbral >= 10.0 && nuevoUmbral <= 60.0) {
      TEMP_LIMITE = nuevoUmbral;
      
      char ackBuf[48];
      snprintf(ackBuf, sizeof(ackBuf), "ACK:SET_UMBRAL:%.1f", TEMP_LIMITE);
      client.publish(TOPICO_PUB, ackBuf);
      Serial.printf("[UMBRAL TEMP] Asignado: %.1f °C\n", TEMP_LIMITE);
    } else {
      client.publish(TOPICO_PUB, "ERR:OUT_OF_RANGE");
      Serial.printf("[UMBRAL TEMP] Rechazado: %.1f fuera de rango (10-60°C)\n", nuevoUmbral);
    }
  }

  // 3. COMANDO SET_UMBRAL_HUM (Ajustar Umbral de Humedad)
  else if (strcmp(cmd, "SET_UMBRAL_HUM") == 0) {
    float nuevoUmbralHum = doc["val"] | -1.0;

    // Validación de límites seguros (20 a 95 %)
    if (nuevoUmbralHum >= 20.0 && nuevoUmbralHum <= 95.0) {
      HUM_LIMITE = nuevoUmbralHum;
      
      char ackBuf[48];
      snprintf(ackBuf, sizeof(ackBuf), "ACK:SET_UMBRAL_HUM:%.1f", HUM_LIMITE);
      client.publish(TOPICO_PUB, ackBuf);
      Serial.printf("[UMBRAL HUM] Asignado: %.1f %%\n", HUM_LIMITE);
    } else {
      client.publish(TOPICO_PUB, "ERR:OUT_OF_RANGE");
      Serial.printf("[UMBRAL HUM] Rechazado: %.1f fuera de rango (20-95%%)\n", nuevoUmbralHum);
    }
  }
}

void reconnect() {
  while (!client.connected()) {
    Serial.print("[MQTT] Conectando...");
    String clientId = "ESP32_SR_" + String((uint32_t)ESP.getEfuseMac(), HEX);

    if (client.connect(clientId.c_str())) {
      Serial.println(" Conectado!");

      // SUSCRIPCIÓN ÚNICAMENTE A TOPICO_CMD
      client.subscribe(TOPICO_CMD);
      Serial.printf("[MQTT] Escuchando comandos en: %s\n", TOPICO_CMD);
    } else {
      Serial.printf(" Falló (rc=%d), reintentando en 3s...\n", client.state());
      delay(3000);
    }
  }
}

void setup() {
  Serial.begin(115200);

  pinMode(LED_PIN, OUTPUT);
  digitalWrite(LED_PIN, LOW);

  dht.begin();
  setup_wifi();

  client.setServer(mqtt_server, mqtt_port);
  client.setCallback(callback); // Asigna la función de comandos
}

void loop() {
  if (!client.connected()) {
    reconnect();
  }
  client.loop(); // Escucha comandos en tiempo real sin bloquear

  // Envío periódico cada 3 segundos
  if (millis() - ultimoEnvio >= INTERVALO) {
    ultimoEnvio = millis();

    float hum = dht.readHumidity();
    float temp = dht.readTemperature();

    if (isnan(hum) || isnan(temp)) {
      Serial.println("[DHT11] Error al leer sensor.");
      return;
    }

    // Condición de alerta según los dos umbrales activos
    bool enAlerta = (temp > TEMP_LIMITE) || (hum > HUM_LIMITE);

    // Si el usuario no ha forzado el LED desde la app, responde a la alerta del sensor
    if (!controlManualActivo) {
      digitalWrite(LED_PIN, enAlerta ? HIGH : LOW);
    }

    bool estadoFisicoLed = digitalRead(LED_PIN) == HIGH;

    // JSON estructurado de telemetría hacia TOPICO_PUB
    StaticJsonDocument<192> doc;
    doc["temp"]   = round(temp * 10.0) / 10.0;
    doc["hum"]    = round(hum * 10.0) / 10.0;
    doc["st"]     = enAlerta ? "alerta" : "normal";
    doc["act"]    = estadoFisicoLed ? 1 : 0;
    doc["u_temp"] = TEMP_LIMITE;
    doc["u_hum"]  = HUM_LIMITE;

    char payload[192];
    serializeJson(doc, payload);

    client.publish(TOPICO_PUB, payload);
    Serial.printf("[PUB] %s | LED: %s | Umbrales: Temp=%.1f°C Hum=%.1f%%\n", 
                  payload, estadoFisicoLed ? "ON" : "OFF", TEMP_LIMITE, HUM_LIMITE);
  }
}

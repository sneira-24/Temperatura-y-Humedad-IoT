/*
 =========================================================================================
 PROYECTO IOT INACAP TI3042 - ESP32 BIDIRECCIONAL CON BUFFER NVS Y BACKOFF EXPONENCIAL
 DUPLA: Dupla SR (Rodrigo Neira)
 Cumplimiento de Criterios:
 - 3.1.1.1 / 3.1.3.9 : Protocolo estructurado con validación estricta y rechazo seguro
 - 3.1.1.2           : Tramas JSON delimitadas y descarte de mensajes corruptos
 - 3.1.1.3           : Reconexión no bloqueante con backoff exponencial (2s -> 60s tope)
 - 3.1.1.4           : Buffer circular en Flash NVS (Preferences) solo al perder conexión
 - 3.1.4.11 / 3.1.4.12: Cero credenciales hardcodeadas (secrets.h gitignored o NVS Serial)
 =========================================================================================
*/

#include <WiFi.h>
#include <PubSubClient.h>
#include <ArduinoJson.h>
#include <DHT.h>
#include <Preferences.h>

#if __has_include("secrets.h")
  #include "secrets.h"
  #define HAS_BUILD_SECRETS 1
#else
  #define HAS_BUILD_SECRETS 0
#endif

// --- Configuración MQTT ---
const char* mqtt_server = "broker.hivemq.com";
const int mqtt_port = 1883;

// SEPARACIÓN ESTRICTA DE CANALES (EVITA BUCLES DE ECO):
// 1. TOPICO_PUB: Salida del ESP32 hacia la App (Telemetría y ACK/ERR)
const char* TOPICO_PUB = "inacap/ti3042/dupla_SR/rodrigotemp";
// 2. TOPICO_CMD: Entrada exclusiva de órdenes desde la App hacia el ESP32
const char* TOPICO_CMD = "inacap/ti3042/dupla_SR/rodrigocmd";

WiFiClient espClient;
PubSubClient client(espClient);

// --- Sensor DHT11 y Actuador LED ---
#define DHTPIN 4
#define DHTTYPE DHT11
DHT dht(DHTPIN, DHTTYPE);

#define LED_PIN 2

// --- Credenciales en memoria (cargadas desde secrets.h o NVS, jamás por defecto) ---
String cfgSsid = "";
String cfgPass = "";
String cfgToken = "";

// --- Variables de Control y Umbrales Dinámicos ---
float TEMP_LIMITE = 40.0;
float HUM_LIMITE  = 80.0;

bool controlManualActivo = false;
bool estadoLedManual = false;

// --- Identificador de sesión de arranque y secuencia monotónica (deduplicación Room) ---
char bootId[9] = {0};
uint16_t seqCounter = 0;

// --- Control de Tiempos no bloqueante ---
unsigned long ultimoEnvioOnline = 0;
unsigned long ultimoGuardadoOffline = 0;
unsigned long ultimoDrenajeFlash = 0;

const unsigned long INTERVALO_ONLINE = 3000;      // Cada 3s conectado
const unsigned long INTERVALO_OFFLINE_NVS = 5000; // Cada 5s offline para cuidar la Flash
const unsigned long INTERVALO_DRENAJE_MS = 250;   // 1 lectura cada 250ms al reconectar

// --- Backoff Exponencial no bloqueante (3.1.1.3) ---
int mqttBackoffAttempt = 0;
unsigned long nextMqttRetryAt = 0;
unsigned long nextWifiRetryAt = 0;
const unsigned long BASE_BACKOFF_MS = 2000;
const unsigned long MAX_BACKOFF_MS  = 60000;

// --- Buffer Circular en Flash NVS (3.1.1.4) ---
Preferences nvsSec;
Preferences nvsBuf;

const uint8_t MAX_FLASH_RECORDS = 30;

struct __attribute__((packed)) FlashReading {
  int16_t tempX10;     // Ej: 245 = 24.5 °C
  int16_t humX10;      // Ej: 620 = 62.0 %
  uint8_t flags;       // bit0: alerta (1=alerta), bit1: actuador (1=ON)
  uint8_t reserved;
  uint16_t seq;
  uint32_t uptimeSec;
}; // 12 bytes por registro -> 30 * 12 = 360 bytes en NVS

uint8_t bufHead = 0;
uint8_t bufTail = 0;
uint8_t bufCount = 0;

// =========================================================================
// UTILIDADES DE SEGURIDAD Y TIEMPO
// =========================================================================

unsigned long computeBackoffMs(int attempt) {
  if (attempt <= 1) return BASE_BACKOFF_MS;
  int shift = (attempt - 1 > 5) ? 5 : (attempt - 1);
  unsigned long waitMs = BASE_BACKOFF_MS << shift;
  return (waitMs > MAX_BACKOFF_MS) ? MAX_BACKOFF_MS : waitMs;
}

// Genera ID anónimo derivado por hash FNV-1a (evita exponer MAC real en broker público)
String buildAnonymousClientId() {
  uint64_t mac = ESP.getEfuseMac();
  uint32_t hash = 2166136261u;
  for (int i = 0; i < 8; i++) {
    hash ^= (uint8_t)((mac >> (i * 8)) & 0xFF);
    hash *= 16777619u;
  }
  char idBuf[24];
  snprintf(idBuf, sizeof(idBuf), "ESP32_SR_%08lX", (unsigned long)hash);
  return String(idBuf);
}

bool constantTimeEquals(const char* a, const char* b) {
  if (!a || !b) return false;
  size_t lenA = strlen(a);
  size_t lenB = strlen(b);
  size_t maxLen = (lenA > lenB) ? lenA : lenB;
  volatile uint8_t diff = (lenA != lenB) ? 1 : 0;
  for (size_t i = 0; i < maxLen; i++) {
    uint8_t ca = (i < lenA) ? (uint8_t)a[i] : 0;
    uint8_t cb = (i < lenB) ? (uint8_t)b[i] : 0;
    diff |= (ca ^ cb);
  }
  return diff == 0;
}

String readSerialLineWithTimeout(const char* prompt, unsigned long timeoutMs) {
  Serial.println(prompt);
  unsigned long start = millis();
  String input = "";
  while (millis() - start < timeoutMs) {
    while (Serial.available() > 0) {
      char c = (char)Serial.read();
      if (c == '\r') continue;
      if (c == '\n') {
        input.trim();
        if (input.length() > 0) return input;
      } else {
        input += c;
      }
    }
    delay(20);
  }
  input.trim();
  return input;
}

void loadOrProvisionCredentials() {
  nvsSec.begin("iot_sec", false);

#if HAS_BUILD_SECRETS
  cfgSsid = String(WIFI_SSID_SECRET);
  cfgPass = String(WIFI_PASSWORD_SECRET);
  cfgToken = String(IOT_AUTH_TOKEN_SECRET);
  // Guardar también en NVS si no existían para resiliencia
  if (cfgSsid.length() > 0) nvsSec.putString("ssid", cfgSsid);
  if (cfgPass.length() > 0) nvsSec.putString("pass", cfgPass);
  if (cfgToken.length() > 0) nvsSec.putString("token", cfgToken);
  Serial.println("[SEC] Credenciales cargadas desde secrets.h local (no versionado).");
#else
  cfgSsid = nvsSec.getString("ssid", "");
  cfgPass = nvsSec.getString("pass", "");
  cfgToken = nvsSec.getString("token", "");

  if (cfgSsid.length() == 0 || cfgPass.length() == 0 || cfgToken.length() == 0) {
    Serial.println("\n[SEC] Sin credenciales en NVS ni secrets.h.");
    Serial.println("[SEC] Ingrese credenciales por Serial (15s por campo, no se imprimen secretos):");
    String s = readSerialLineWithTimeout("1/3 SSID Wi-Fi:", 15000);
    String p = readSerialLineWithTimeout("2/3 Password Wi-Fi:", 15000);
    String t = readSerialLineWithTimeout("3/3 Token Sesion IoT:", 15000);
    if (s.length() > 0) { cfgSsid = s; nvsSec.putString("ssid", cfgSsid); }
    if (p.length() > 0) { cfgPass = p; nvsSec.putString("pass", cfgPass); }
    if (t.length() > 0) { cfgToken = t; nvsSec.putString("token", cfgToken); }
  } else {
    Serial.println("[SEC] Credenciales cargadas desde memoria segura NVS.");
  }
#endif
  nvsSec.end();
}

// =========================================================================
// GESTIÓN DEL BUFFER CIRCULAR EN FLASH NVS (3.1.1.4)
// =========================================================================

void initFlashBuffer() {
  nvsBuf.begin("iot_buf", false);
  bufHead = nvsBuf.getUChar("head", 0) % MAX_FLASH_RECORDS;
  bufTail = nvsBuf.getUChar("tail", 0) % MAX_FLASH_RECORDS;
  bufCount = nvsBuf.getUChar("count", 0);
  if (bufCount > MAX_FLASH_RECORDS) {
    bufHead = 0;
    bufTail = 0;
    bufCount = 0;
    nvsBuf.putUChar("head", 0);
    nvsBuf.putUChar("tail", 0);
    nvsBuf.putUChar("count", 0);
  }
  Serial.printf("[NVS] Buffer offline listo (%u/%u lecturas pendientes).\n", bufCount, MAX_FLASH_RECORDS);
}

void pushToFlashBuffer(float temp, float hum, bool alerta, bool actOn, uint16_t seq) {
  FlashReading rec;
  rec.tempX10 = (int16_t)round(temp * 10.0f);
  rec.humX10  = (int16_t)round(hum * 10.0f);
  rec.flags   = (alerta ? 0x01 : 0x00) | (actOn ? 0x02 : 0x00);
  rec.reserved = 0;
  rec.seq     = seq;
  rec.uptimeSec = (uint32_t)(millis() / 1000UL);

  char key[8];
  snprintf(key, sizeof(key), "r%u", bufHead);
  nvsBuf.putBytes(key, &rec, sizeof(FlashReading));

  if (bufCount == MAX_FLASH_RECORDS) {
    // Política FIFO circular: al llenarse sobrescribe la lectura más antigua
    bufTail = (bufTail + 1) % MAX_FLASH_RECORDS;
    Serial.println("[NVS] Buffer lleno (30/30): sobrescribiendo lectura más antigua (FIFO circular).");
  } else {
    bufCount++;
  }

  bufHead = (bufHead + 1) % MAX_FLASH_RECORDS;
  nvsBuf.putUChar("head", bufHead);
  nvsBuf.putUChar("tail", bufTail);
  nvsBuf.putUChar("count", bufCount);

  Serial.printf("[NVS] Guardado offline #%u (T=%.1f H=%.1f) -> %u/%u ocupados.\n",
                seq, temp, hum, bufCount, MAX_FLASH_RECORDS);
}

void drainOneFlashRecord() {
  if (bufCount == 0 || !client.connected()) return;

  char key[8];
  snprintf(key, sizeof(key), "r%u", bufTail);

  FlashReading rec;
  size_t readLen = nvsBuf.getBytes(key, &rec, sizeof(FlashReading));
  if (readLen == sizeof(FlashReading)) {
    bool alerta = (rec.flags & 0x01) != 0;
    bool actOn  = (rec.flags & 0x02) != 0;

    StaticJsonDocument<224> doc;
    doc["temp"]   = rec.tempX10 / 10.0f;
    doc["hum"]    = rec.humX10 / 10.0f;
    doc["st"]     = alerta ? "alerta" : "normal";
    doc["act"]    = actOn ? 1 : 0;
    doc["u_temp"] = TEMP_LIMITE;
    doc["u_hum"]  = HUM_LIMITE;
    doc["boot"]   = bootId;
    doc["seq"]    = rec.seq;
    doc["cached"] = true;

    char payload[224];
    serializeJson(doc, payload);
    if (client.publish(TOPICO_PUB, payload)) {
      Serial.printf("[NVS DRAIN] Sincronizado seq=%u (%u restantes)\n", rec.seq, bufCount - 1);
    } else {
      return; // Reintenta en el siguiente ciclo sin perder el registro
    }
  }

  bufTail = (bufTail + 1) % MAX_FLASH_RECORDS;
  bufCount--;
  if (bufCount == 0) {
    bufHead = 0;
    bufTail = 0;
    nvsBuf.putUChar("head", 0);
    nvsBuf.putUChar("tail", 0);
    nvsBuf.putUChar("count", 0);
    Serial.println("[NVS] Buffer offline vaciado completamente.");
  } else {
    nvsBuf.putUChar("tail", bufTail);
    nvsBuf.putUChar("count", bufCount);
  }
}

// =========================================================================
// CALLBACK DE COMANDOS (APP -> ESP32) CON VALIDACIÓN ESTRICTA (3.1.3.9)
// =========================================================================

void callback(char* topic, byte* payload, unsigned int length) {
  if (strcmp(topic, TOPICO_CMD) != 0) {
    return;
  }

  char mensaje[256];
  if (length == 0 || length >= sizeof(mensaje)) {
    client.publish(TOPICO_PUB, "ERR:PAYLOAD_TOO_LARGE");
    Serial.println("[ERR] Trama fuera de tamaño permitido.");
    return;
  }
  memcpy(mensaje, payload, length);
  mensaje[length] = '\0';

  StaticJsonDocument<256> doc;
  DeserializationError err = deserializeJson(doc, mensaje);
  if (err) {
    client.publish(TOPICO_PUB, "ERR:INVALID_JSON");
    Serial.println("[ERR] Trama corrupta o no es JSON válido.");
    return;
  }

  if (!doc["cmd"].is<const char*>()) {
    client.publish(TOPICO_PUB, "ERR:MISSING_CMD");
    Serial.println("[ERR] Campo 'cmd' ausente.");
    return;
  }
  const char* cmd = doc["cmd"];

  // Validación obligatoria de token antes de ejecutar cualquier acción
  const char* rxToken = doc["token"] | "";
  if (cfgToken.length() == 0 || !constantTimeEquals(rxToken, cfgToken.c_str())) {
    client.publish(TOPICO_PUB, "ERR:AUTH_INVALID");
    Serial.println("[SEC] Comando rechazado: token inválido o no configurado.");
    return;
  }

  // 1. COMANDO ACTUADOR (solo acepta entero 0 o 1)
  if (strcmp(cmd, "ACTUADOR") == 0) {
    if (!doc["val"].is<int>()) {
      client.publish(TOPICO_PUB, "ERR:INVALID_PARAM");
      Serial.println("[ERR] ACTUADOR requiere val entero (0 o 1).");
      return;
    }
    int val = doc["val"].as<int>();
    if (val != 0 && val != 1) {
      client.publish(TOPICO_PUB, "ERR:OUT_OF_RANGE");
      Serial.printf("[ERR] ACTUADOR valor fuera de rango: %d\n", val);
      return;
    }

    controlManualActivo = true;
    estadoLedManual = (val == 1);
    digitalWrite(LED_PIN, estadoLedManual ? HIGH : LOW);

    client.publish(TOPICO_PUB, (val == 1) ? "ACK:ACTUADOR:1" : "ACK:ACTUADOR:0");
    Serial.printf("[ACTUADOR] LED GPIO2 -> %s\n", (val == 1) ? "ON" : "OFF");
  }
  // 2. COMANDO SET_UMBRAL (Temperatura: 10.0 a 60.0 °C)
  else if (strcmp(cmd, "SET_UMBRAL") == 0) {
    if (!(doc["val"].is<float>() || doc["val"].is<double>() || doc["val"].is<int>())) {
      client.publish(TOPICO_PUB, "ERR:INVALID_PARAM");
      return;
    }
    float nuevoUmbral = doc["val"].as<float>();
    if (isnan(nuevoUmbral) || nuevoUmbral < 10.0f || nuevoUmbral > 60.0f) {
      client.publish(TOPICO_PUB, "ERR:OUT_OF_RANGE");
      Serial.printf("[UMBRAL TEMP] Rechazado fuera de rango (10-60): %.1f\n", nuevoUmbral);
      return;
    }
    TEMP_LIMITE = nuevoUmbral;
    char ackBuf[48];
    snprintf(ackBuf, sizeof(ackBuf), "ACK:SET_UMBRAL:%.1f", TEMP_LIMITE);
    client.publish(TOPICO_PUB, ackBuf);
    Serial.printf("[UMBRAL TEMP] Actualizado: %.1f C\n", TEMP_LIMITE);
  }
  // 3. COMANDO SET_UMBRAL_HUM (Humedad: 20.0 a 95.0 %)
  else if (strcmp(cmd, "SET_UMBRAL_HUM") == 0) {
    if (!(doc["val"].is<float>() || doc["val"].is<double>() || doc["val"].is<int>())) {
      client.publish(TOPICO_PUB, "ERR:INVALID_PARAM");
      return;
    }
    float nuevoUmbralHum = doc["val"].as<float>();
    if (isnan(nuevoUmbralHum) || nuevoUmbralHum < 20.0f || nuevoUmbralHum > 95.0f) {
      client.publish(TOPICO_PUB, "ERR:OUT_OF_RANGE");
      Serial.printf("[UMBRAL HUM] Rechazado fuera de rango (20-95): %.1f\n", nuevoUmbralHum);
      return;
    }
    HUM_LIMITE = nuevoUmbralHum;
    char ackBuf[48];
    snprintf(ackBuf, sizeof(ackBuf), "ACK:SET_UMBRAL_HUM:%.1f", HUM_LIMITE);
    client.publish(TOPICO_PUB, ackBuf);
    Serial.printf("[UMBRAL HUM] Actualizado: %.1f %%\n", HUM_LIMITE);
  }
  // 4. COMANDO PING
  else if (strcmp(cmd, "PING") == 0) {
    client.publish(TOPICO_PUB, "ACK:PONG");
    Serial.println("[PING] ACK:PONG enviado.");
  }
  // 5. COMANDO INEXISTENTE (no acciona nada, responde ERR)
  else {
    client.publish(TOPICO_PUB, "ERR:UNKNOWN_COMMAND");
    Serial.printf("[ERR] Comando desconocido rechazado: %s\n", cmd);
  }
}

// =========================================================================
// CONECTIVIDAD NO BLOQUEANTE CON BACKOFF EXPONENCIAL (3.1.1.3)
// =========================================================================

void handleConnectivityNonBlocking() {
  unsigned long now = millis();

  if (cfgSsid.length() == 0) return;

  if (WiFi.status() != WL_CONNECTED) {
    if (now >= nextWifiRetryAt) {
      Serial.println("[WiFi] Intentando conexión WPA2...");
      WiFi.mode(WIFI_STA);
      WiFi.begin(cfgSsid.c_str(), cfgPass.c_str());
      nextWifiRetryAt = now + 8000UL;
    }
    return;
  }

  if (!client.connected()) {
    if (now >= nextMqttRetryAt) {
      mqttBackoffAttempt++;
      String clientId = buildAnonymousClientId();
      Serial.printf("[MQTT] Conectando (intento #%d)...\n", mqttBackoffAttempt);

      if (client.connect(clientId.c_str())) {
        Serial.println("[MQTT] Conectado a HiveMQ!");
        mqttBackoffAttempt = 0;
        nextMqttRetryAt = 0;
        client.subscribe(TOPICO_CMD);
        Serial.printf("[MQTT] Suscrito exclusivamente a: %s\n", TOPICO_CMD);
      } else {
        unsigned long waitMs = computeBackoffMs(mqttBackoffAttempt);
        nextMqttRetryAt = now + waitMs;
        Serial.printf("[MQTT] Falló (rc=%d). Próximo reintento en %lu ms\n", client.state(), waitMs);
      }
    }
  }
}

void setup() {
  Serial.begin(115200);
  delay(200);

  pinMode(LED_PIN, OUTPUT);
  digitalWrite(LED_PIN, LOW);

  // Generar bootId único para deduplicación en SQLite/Room
  uint32_t rnd = (uint32_t)esp_random();
  snprintf(bootId, sizeof(bootId), "%08lX", (unsigned long)rnd);

  dht.begin();
  loadOrProvisionCredentials();
  initFlashBuffer();

  if (cfgSsid.length() > 0) {
    WiFi.mode(WIFI_STA);
    WiFi.begin(cfgSsid.c_str(), cfgPass.c_str());
    nextWifiRetryAt = millis() + 8000UL;
  }

  client.setServer(mqtt_server, mqtt_port);
  client.setBufferSize(512);
  client.setCallback(callback);
}

void loop() {
  handleConnectivityNonBlocking();

  if (client.connected()) {
    client.loop();

    // Vaciar 1 registro del buffer NVS cada 250ms sin saturar el broker
    if (bufCount > 0 && (millis() - ultimoDrenajeFlash >= INTERVALO_DRENAJE_MS)) {
      ultimoDrenajeFlash = millis();
      drainOneFlashRecord();
    }
  }

  unsigned long now = millis();
  bool isOnline = (WiFi.status() == WL_CONNECTED && client.connected());
  unsigned long targetInterval = isOnline ? INTERVALO_ONLINE : INTERVALO_OFFLINE_NVS;
  unsigned long& lastTimer = isOnline ? ultimoEnvioOnline : ultimoGuardadoOffline;

  if (now - lastTimer >= targetInterval) {
    lastTimer = now;

    float hum = dht.readHumidity();
    float temp = dht.readTemperature();

    if (isnan(hum) || isnan(temp)) {
      Serial.println("[DHT11] Error al leer sensor.");
      return;
    }

    bool enAlerta = (temp > TEMP_LIMITE) || (hum > HUM_LIMITE);
    if (!controlManualActivo) {
      digitalWrite(LED_PIN, enAlerta ? HIGH : LOW);
    }
    bool estadoFisicoLed = (digitalRead(LED_PIN) == HIGH);

    seqCounter++;

    if (isOnline) {
      StaticJsonDocument<224> doc;
      doc["temp"]   = round(temp * 10.0f) / 10.0f;
      doc["hum"]    = round(hum * 10.0f) / 10.0f;
      doc["st"]     = enAlerta ? "alerta" : "normal";
      doc["act"]    = estadoFisicoLed ? 1 : 0;
      doc["u_temp"] = TEMP_LIMITE;
      doc["u_hum"]  = HUM_LIMITE;
      doc["boot"]   = bootId;
      doc["seq"]    = seqCounter;
      doc["cached"] = false;

      char payload[224];
      serializeJson(doc, payload);
      client.publish(TOPICO_PUB, payload);
      Serial.printf("[PUB] %s\n", payload);
    } else {
      // Solo escribe en Flash NVS cuando no hay conexión (protege desgaste Flash)
      pushToFlashBuffer(temp, hum, enAlerta, estadoFisicoLed, seqCounter);
    }
  }
}

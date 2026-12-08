/*
 =========================================================================================
 PROYECTO IOT INACAP TI3042 - ESP32 BIDIRECCIONAL CON BUFFER NVS Y BACKOFF EXPONENCIAL
 DUPLA: Dupla SR (Sebastián Neira y Rodrigo Rodriguez)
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
#include <OneWire.h>
#include <DallasTemperature.h>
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

// --- Sensores de agua (DS18B20 + turbidez SEN0189) y Actuador LED ---
// MODO_SIMULACION = 1: genera temperatura y turbidez simuladas (sin sensores conectados).
// MODO_SIMULACION = 0: lee el DS18B20 (GPIO 4) y el sensor de turbidez SEN0189 (GPIO 34).
#define MODO_SIMULACION 1

#define ONE_WIRE_PIN 4        // DS18B20 DATA (pull-up 4,7 kOhm a 3.3 V)
#define TURB_PIN 34           // Salida analógica SEN0189 vía divisor 10k/20k (ADC1, compatible con Wi-Fi)
#define TURB_MUESTRAS 10      // Promedio de muestras para reducir ruido
#define DIVISOR_FACTOR 1.5f   // (10k + 20k) / 20k: recupera el voltaje real del sensor (0-4.5 V)

OneWire oneWire(ONE_WIRE_PIN);
DallasTemperature ds18b20(&oneWire);

#define LED_PIN 2

// --- Credenciales Wi-Fi en memoria (cargadas desde secrets.h o NVS, jamás por defecto) ---
String cfgSsid = "";
String cfgPass = "";

// --- Variables de Control y Umbrales Dinámicos ---
float TEMP_LIMITE = 40.0;
float TURB_LIMITE = 50.0;   // NTU

float ultimaTemp = NAN;
float ultimaTurb = NAN;

// Evalúa alerta de temperatura, turbidez o ambas y acciona el LED GPIO 2 exclusivamente por alerta
bool evaluarYActualizarLedAlerta() {
  if (isnan(ultimaTemp) || isnan(ultimaTurb)) {
    digitalWrite(LED_PIN, LOW);
    return false;
  }
  bool enAlerta = (ultimaTemp > TEMP_LIMITE) || (ultimaTurb > TURB_LIMITE);
  digitalWrite(LED_PIN, enAlerta ? HIGH : LOW);
  return enAlerta;
}

// --- Lectura de sensores ---
// Temperatura del agua en °C. Devuelve NAN si la lectura no es válida.
float leerTemperaturaAgua() {
#if MODO_SIMULACION
  return 12.0f + random(-150, 151) / 100.0f;   // ~10.5 a 13.5 °C (rango típico salmón)
#else
  ds18b20.requestTemperatures();
  float t = ds18b20.getTempCByIndex(0);
  if (t == DEVICE_DISCONNECTED_C) return NAN;
  return t;
#endif
}

// Turbidez en NTU (0-3000). Devuelve NAN si la lectura no es válida.
float leerTurbidez() {
#if MODO_SIMULACION
  return 20.0f + random(-800, 801) / 100.0f;   // ~12 a 28 NTU
#else
  uint32_t sumaMv = 0;
  for (int i = 0; i < TURB_MUESTRAS; i++) {
    sumaMv += analogReadMilliVolts(TURB_PIN);
    delay(2);
  }
  float voltaje = (sumaMv / (float)TURB_MUESTRAS) / 1000.0f * DIVISOR_FACTOR;
  if (voltaje < 0.1f) return NAN;              // Sensor desconectado
  if (voltaje >= 4.2f) return 0.0f;            // Agua limpia (fuera de la curva)
  if (voltaje < 2.5f) return 3000.0f;          // Turbidez máxima de la curva
  // Curva de calibración DFRobot SEN0189 (ajustar con muestras de referencia)
  float ntu = -1120.4f * voltaje * voltaje + 5742.3f * voltaje - 4352.9f;
  if (ntu < 0.0f) ntu = 0.0f;
  if (ntu > 3000.0f) ntu = 3000.0f;
  return ntu;
#endif
}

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
  int16_t turbX10;     // Ej: 255 = 25.5 NTU (máx 30000 = 3000 NTU)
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
  if (cfgSsid.length() > 0) nvsSec.putString("ssid", cfgSsid);
  if (cfgPass.length() > 0) nvsSec.putString("pass", cfgPass);
  Serial.printf("[SEC] Credenciales Wi-Fi cargadas desde secrets.h (SSID: %s).\n", cfgSsid.c_str());
#else
  cfgSsid = nvsSec.getString("ssid", "");
  cfgPass = nvsSec.getString("pass", "");

  if (cfgSsid.length() == 0 || cfgPass.length() == 0) {
    Serial.println("\n[SEC] Sin credenciales Wi-Fi en NVS ni secrets.h.");
    Serial.println("[SEC] Ingrese credenciales por Serial (15s por campo, no se imprimen secretos):");
    String s = readSerialLineWithTimeout("1/2 SSID Wi-Fi:", 15000);
    String p = readSerialLineWithTimeout("2/2 Password Wi-Fi:", 15000);
    if (s.length() > 0) { cfgSsid = s; nvsSec.putString("ssid", cfgSsid); }
    if (p.length() > 0) { cfgPass = p; nvsSec.putString("pass", cfgPass); }
  } else {
    Serial.printf("[SEC] Credenciales Wi-Fi cargadas desde NVS (SSID: %s).\n", cfgSsid.c_str());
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

void pushToFlashBuffer(float temp, float turb, bool alerta, bool actOn, uint16_t seq) {
  FlashReading rec;
  rec.tempX10 = (int16_t)round(temp * 10.0f);
  rec.turbX10 = (int16_t)round(turb * 10.0f);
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

  Serial.printf("[NVS] Guardado offline #%u (T=%.1f Turb=%.1f) -> %u/%u ocupados.\n",
                seq, temp, turb, bufCount, MAX_FLASH_RECORDS);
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
    doc["turb"]   = rec.turbX10 / 10.0f;
    doc["st"]     = alerta ? "alerta" : "normal";
    doc["act"]    = actOn ? 1 : 0;
    doc["u_temp"] = TEMP_LIMITE;
    doc["u_turb"] = TURB_LIMITE;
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

  Serial.printf("[RX CMD] Tópico=%s Bytes=%u\n", topic, length);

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

  // 1. COMANDO SET_UMBRAL (Temperatura: 10.0 a 60.0 °C)
  if (strcmp(cmd, "SET_UMBRAL") == 0) {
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
    evaluarYActualizarLedAlerta();
    char ackBuf[48];
    snprintf(ackBuf, sizeof(ackBuf), "ACK:SET_UMBRAL:%.1f", TEMP_LIMITE);
    client.publish(TOPICO_PUB, ackBuf);
    Serial.printf("[UMBRAL TEMP] Actualizado: %.1f C\n", TEMP_LIMITE);
  }
  // 2. COMANDO SET_UMBRAL_TURB (Turbidez: 1.0 a 1000.0 NTU)
  else if (strcmp(cmd, "SET_UMBRAL_TURB") == 0) {
    if (!(doc["val"].is<float>() || doc["val"].is<double>() || doc["val"].is<int>())) {
      client.publish(TOPICO_PUB, "ERR:INVALID_PARAM");
      return;
    }
    float nuevoUmbralTurb = doc["val"].as<float>();
    if (isnan(nuevoUmbralTurb) || nuevoUmbralTurb < 1.0f || nuevoUmbralTurb > 1000.0f) {
      client.publish(TOPICO_PUB, "ERR:OUT_OF_RANGE");
      Serial.printf("[UMBRAL TURB] Rechazado fuera de rango (1-1000): %.1f\n", nuevoUmbralTurb);
      return;
    }
    TURB_LIMITE = nuevoUmbralTurb;
    evaluarYActualizarLedAlerta();
    char ackBuf[48];
    snprintf(ackBuf, sizeof(ackBuf), "ACK:SET_UMBRAL_TURB:%.1f", TURB_LIMITE);
    client.publish(TOPICO_PUB, ackBuf);
    Serial.printf("[UMBRAL TURB] Actualizado: %.1f NTU\n", TURB_LIMITE);
  }
  // 4. COMANDO PING
  else if (strcmp(cmd, "PING") == 0) {
    client.publish(TOPICO_PUB, "ACK:PONG");
    Serial.println("[PING] ACK:PONG enviado.");
  }
  // 5. COMANDO INEXISTENTE (no acciona nada, responde ERR)
  else {
    bool pubOk = client.publish(TOPICO_PUB, "ERR:UNKNOWN_COMMAND");
    Serial.printf("[ERR] Comando desconocido rechazado: %s (pub=%d)\n", cmd, pubOk ? 1 : 0);
  }
}

// =========================================================================
// CONECTIVIDAD NO BLOQUEANTE CON BACKOFF EXPONENCIAL (3.1.1.3)
// =========================================================================

bool wifiWasConnected = false;

void handleConnectivityNonBlocking() {
  unsigned long now = millis();

  if (cfgSsid.length() == 0) return;

  if (WiFi.status() != WL_CONNECTED) {
    wifiWasConnected = false;
    if (now >= nextWifiRetryAt) {
      Serial.printf("[WiFi] Intentando conectar a '%s' (status=%d)...\n", cfgSsid.c_str(), (int)WiFi.status());
      WiFi.disconnect(false, false);
      WiFi.begin(cfgSsid.c_str(), cfgPass.c_str());
      nextWifiRetryAt = now + 15000UL;
    }
    return;
  }

  if (!wifiWasConnected) {
    wifiWasConnected = true;
    Serial.print("[WiFi] Conectado! IP: ");
    Serial.println(WiFi.localIP());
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
        bool subOk = client.subscribe(TOPICO_CMD);
        Serial.printf("[MQTT] Suscrito a %s (ok=%d)\n", TOPICO_CMD, subOk ? 1 : 0);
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

#if MODO_SIMULACION
  randomSeed(esp_random());
  Serial.println("[SENSOR] MODO_SIMULACION activo: temperatura y turbidez simuladas.");
#else
  ds18b20.begin();
  analogSetPinAttenuation(TURB_PIN, ADC_11db);   // Rango ADC hasta ~3.1 V
#endif
  loadOrProvisionCredentials();
  initFlashBuffer();

  WiFi.mode(WIFI_STA);
  WiFi.setSleep(false);
  if (cfgSsid.length() > 0) {
    Serial.printf("[WiFi] Conectando a '%s'...\n", cfgSsid.c_str());
    WiFi.begin(cfgSsid.c_str(), cfgPass.c_str());
    nextWifiRetryAt = millis() + 15000UL;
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

    float temp = leerTemperaturaAgua();
    float turb = leerTurbidez();

    if (isnan(turb) || isnan(temp)) {
      Serial.println("[SENSOR] Lectura inválida (DS18B20 o turbidez), se descarta.");
      return;
    }

    ultimaTemp = temp;
    ultimaTurb = turb;

    // LED GPIO 2 se enciende exclusivamente ante alerta de temperatura, turbidez o ambas
    bool enAlerta = evaluarYActualizarLedAlerta();
    bool estadoFisicoLed = enAlerta;

    seqCounter++;

    if (isOnline) {
      StaticJsonDocument<224> doc;
      doc["temp"]   = round(temp * 10.0f) / 10.0f;
      doc["turb"]   = round(turb * 10.0f) / 10.0f;
      doc["st"]     = enAlerta ? "alerta" : "normal";
      doc["act"]    = estadoFisicoLed ? 1 : 0;
      doc["u_temp"] = TEMP_LIMITE;
      doc["u_turb"] = TURB_LIMITE;
      doc["boot"]   = bootId;
      doc["seq"]    = seqCounter;
      doc["cached"] = false;

      char payload[224];
      serializeJson(doc, payload);
      client.publish(TOPICO_PUB, payload);
      Serial.printf("[PUB] %s\n", payload);
    } else {
      // Solo escribe en Flash NVS cuando no hay conexión (protege desgaste Flash)
      pushToFlashBuffer(temp, turb, enAlerta, estadoFisicoLed, seqCounter);
    }
  }
}

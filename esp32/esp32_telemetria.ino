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
const char* TOPICO_PUB = "inacap/ti3042/dupla_SR/rodrigotemp";

WiFiClient espClient;
PubSubClient client(espClient);

// --- Configuración del Sensor DHT11 y LED ---
#define DHTPIN 4     // Pin GPIO conectado al DHT11
#define DHTTYPE DHT11
DHT dht(DHTPIN, DHTTYPE);

#define LED_PIN 2    // Pin del LED (GPIO 2 es el LED integrado en la mayoría de ESP32)

// --- Límites para las Alertas ---
const float TEMP_LIMITE = 40.0; // Límite de temperatura en °C
const float HUM_LIMITE  = 80.0; // Límite de humedad en %

// --- Control de Tiempos ---
unsigned long ultimoEnvio = 0;
const unsigned long INTERVALO = 3000; // Cada 3 segundos

void setup_wifi() {
  delay(10);
  Serial.println();
  Serial.print("Conectando a la red Wi-Fi: ");
  Serial.println(ssid);

  WiFi.begin(ssid, password);

  while (WiFi.status() != WL_CONNECTED) {
    delay(500);
    Serial.print(".");
  }

  Serial.println("");
  Serial.println("¡Wi-Fi conectado!");
  Serial.print("Dirección IP del ESP32: ");
  Serial.println(WiFi.localIP());
}

void reconnect() {
  while (!client.connected()) {
    Serial.print("Intentando conexión MQTT...");
    
    String clientId = "ESP32Client-";
    clientId += String((uint32_t)ESP.getEfuseMac(), HEX);

    if (client.connect(clientId.c_str())) {
      Serial.println("¡Conectado al broker MQTT!");
    } else {
      Serial.print("falló, rc=");
      Serial.print(client.state());
      Serial.println(" reintentando en 5 segundos...");
      delay(5000);
    }
  }
}

void setup() {
  Serial.begin(115200);
  
  // Configurar el pin del LED como salida
  pinMode(LED_PIN, OUTPUT);
  digitalWrite(LED_PIN, LOW); // Asegurar que inicie apagado

  dht.begin();
  setup_wifi();
  
  client.setServer(mqtt_server, mqtt_port);
}

void loop() {
  if (!client.connected()) {
    reconnect();
  }
  client.loop();

  if (millis() - ultimoEnvio >= INTERVALO) {
    ultimoEnvio = millis();

    // Leer datos del DHT11
    float hum = dht.readHumidity();
    float temp = dht.readTemperature();

    // Validar lecturas correctas
    if (isnan(hum) || isnan(temp)) {
      Serial.println("¡Error al leer los datos del sensor DHT11!");
      return;
    }

    // --- LÓGICA DE ALERTA ---
    // Se activa si la temperatura supera el límite O la humedad supera el límite
    bool enAlerta = (temp > TEMP_LIMITE) || (hum > HUM_LIMITE);

    // Controlar el LED físico según la alerta
    if (enAlerta) {
      digitalWrite(LED_PIN, HIGH); // Encender LED
    } else {
      digitalWrite(LED_PIN, LOW);  // Apagar LED
    }

    // Construir JSON
    StaticJsonDocument<128> doc;
    doc["temp"] = temp;
    doc["hum"]  = hum;
    doc["st"]   = enAlerta ? "alerta" : "normal";

    char payload[128];
    serializeJson(doc, payload);

    // Publicar
    client.publish(TOPICO_PUB, payload);
    Serial.printf("[PUB] Enviado a [%s]: %s | LED: %s\n", TOPICO_PUB, payload, enAlerta ? "ENCENDIDO" : "APAGADO");
  }
}

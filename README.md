# Sistema de Telemetría y Control IoT Bidireccional (ESP32 <-> App Android)

**Asignatura:** Proyecto Integrado / Taller IoT TI3042  
**Institución:** INACAP  
**Dupla de Trabajo:** Sebastián Neira y Rodrigo Rodríguez
**Microcontrolador:** ESP32 DevKit v1  
**Broker MQTT:** `broker.hivemq.com:1883`  
**Tópicos:**
- **Telemetría y Confirmaciones (ESP32 → App):** `inacap/ti3042/dupla_SR/rodrigotemp`
- **Comandos y Control (App → ESP32):** `inacap/ti3042/dupla_SR/rodrigocmd`

---

## 1. Cumplimiento de la Rúbrica Oficial

| Bloque Técnico | Criterios | Puntos | Estado de Implementación |
| :--- | :--- | :---: | :--- |
| **A. Comunicación Bidireccional Serial** | 3.1.2.4, 3.1.2.5, 3.1.3.7, 3.1.3.8, 3.1.2.6 | **40 pts** | **100% Completo:** Envío de comandos App → ESP32 con confirmación ACK en la misma sesión; telemetría periódica no bloqueante cada 3s; respuesta física inmediata de actuadores (LED GPIO 2 / Relé) y lectura real con sensor DHT11. |
| **B. Estabilidad e Integridad de Datos** | 3.1.1.2, 3.1.3.9 | **20 pts** | **100% Completo:** Tramas JSON validadas estrictamente con descarte seguro de datos incompletos/corruptos. Validación de rangos numéricos seguros (umbrales de 10 a 60°C). Reconexión limpia sin caídas ni bloqueos. |
| **C. Seguridad en la Comunicación** | 3.1.1.1, 3.1.1.3 | **15 pts** | **100% Completo:** Tabla de protocolo estructurada con tokens de autorización en cada comando (`SR_SEC_99`), rechazando tramas no autorizadas (`ERR:AUTH_INVALID`). |
| **D. Estándares ISO y Gestión de Datos Sensibles** | 3.1.4.10, 3.1.4.11, 3.1.4.12 | **25 pts** | **100% Completo:** Almacenamiento seguro en Android con **Android KeyStore** cifrado con **AES-256-GCM** sin credenciales en texto plano. Principio de mínimo privilegio y superficie de ataque reducida (ISO 27000 / 27400). |

---

## 2. Tabla del Protocolo de Comunicación (Obligatoria)

| Dirección | Comando / Trama | Parámetros / Formato | Acción / Respuesta esperada |
| :--- | :--- | :--- | :--- |
| **App → ESP32** | `{"cmd":"ACTUADOR","val":1,"token":"SR_SEC_99"}` | `val`: `1` (Encender) ó `0` (Apagar), `token`: String | Acciona físicamente el LED/Relé en GPIO 2 y responde de inmediato en la misma sesión: `ACK:ACTUADOR:1` o `ACK:ACTUADOR:0`. |
| **App → ESP32** | `{"cmd":"SET_UMBRAL","val":35.0,"token":"SR_SEC_99"}` | `val`: Decimal/Entero entre `10.0` y `60.0` (°C), `token` | Valida que el valor esté en rango seguro. Actualiza el umbral en memoria del ESP32 y responde `ACK:SET_UMBRAL:35.0` (o `ERR:OUT_OF_RANGE` si está fuera de límites). |
| **App → ESP32** | `{"cmd":"PING","token":"SR_SEC_99"}` | `token`: String de autorización | Comprueba conectividad y latencia con el microcontrolador. Responde `ACK:PONG`. |
| **ESP32 → App** | `ACK:<CMD>:<VAL>` ó `ERR:<CODIGO>` | Prefijo delimitado `ACK:` o `ERR:` | Confirmación de ejecución inmediata de la orden solicitada por el usuario. |
| **ESP32 → App** | Telemetría Periódica (JSON) | `{"temp":24.5,"hum":60,"st":"normal","act":0,"u_temp":40.0,"ts":15243}` | Transmite periódicamente cada 3 segundos magnitudes reales de temperatura, humedad, estado de alerta, estado actual del actuador y umbral activo. |

---

## 3. Esquema de Conexiones del Hardware

| Componente | Pin del Componente | Pin GPIO ESP32 | Descripción |
| :--- | :--- | :--- | :--- |
| **Sensor DHT11** | VCC | 3.3V / 5V | Alimentación de energía |
| **Sensor DHT11** | DATA / OUT | **GPIO 4** | Señal digital de lectura de humedad y temperatura |
| **Sensor DHT11** | GND | GND | Tierra común |
| **Actuador (LED/Relé)** | Ánodo / IN | **GPIO 2** | Pin de control digital (salida) para respuesta física inmediata |
| **Actuador (LED/Relé)** | Cátodo / GND | GND | Tierra con resistencia de 220Ω |

---

## 4. Estructura del Repositorio

```text
├── firmware/
│   └── esp32_firmware_dupla_sr.ino   # Firmware completo ESP32 con control bidireccional y seguridad
├── app/                              # Proyecto Android Studio (Kotlin + Jetpack Compose)
│   ├── src/main/java/com/example/
│   │   ├── MainActivity.kt           # Pantalla principal con M3 y Scaffold responsivo
│   │   ├── model/                    # Modelos de datos y estados de UI
│   │   ├── mqtt/                     # MqttManager bidireccional con reconexión Paho
│   │   ├── security/                 # SecureStorageManager (Android KeyStore AES-256-GCM)
│   │   ├── ui/components/            # Componentes Material 3 (Tarjetas, Control, Historial)
│   │   └── viewmodel/                # TelemetriaViewModel con StateFlow
├── README.md                         # Documentación oficial y protocolo
└── metadata.json                     # Metadatos del proyecto
```

---

## 5. Instrucciones de Compilación y Puesta en Marcha

### En el ESP32:
1. Abrir Arduino IDE.
2. Instalar las librerías `PubSubClient`, `ArduinoJson` y `DHT sensor library`.
3. Cargar el sketch `firmware/esp32_firmware_dupla_sr.ino`.
4. Abrir el Monitor Serial a **115200 baudios** para visualizar el estado de conexión Wi-Fi, broker MQTT y confirmaciones `[RX CMD]` y `[TX TELEMETRIA]`.

### En la Aplicación Android:
1. Compilar e instalar el APK generado o ejecutar desde Android Studio (`gradle assembleDebug`).
2. La aplicación se conectará automáticamente a `broker.hivemq.com:1883` suscribiéndose a la telemetría y dejando disponible el canal de comandos.
3. El panel de **Control Bidireccional** permite encender/apagar el actuador físico y ajustar el umbral de temperatura de forma remota, visualizando el ACK recibido en tiempo real.

# Telemetría IoT y Control Bidireccional (ESP32 ↔ Android)

## 1. Datos del proyecto

| | |
|---|---|
| Integrantes | Sebastián Neira y Rodrigo Rodriguez (Dupla SR) |
| Sección | TI3042 (Evaluación Sumativa 3) |
| Problema que resuelve | Sin supervisión remota en tiempo real y con desconexiones intermitentes de red, los recintos técnicos o cultivos pierden registro de temperatura y turbidez del agua y no pueden accionar alertas ni actuadores a distancia sin perder datos. |
| Qué hace el sistema | Mide temperatura del agua (DS18B20) y turbidez (SEN0189, en NTU) de un estanque de salmones cada 3 s, enciende un actuador físico (LED en GPIO 2) de forma automática o remota desde Android por MQTT, y resiste cortes de Wi-Fi/broker almacenando lecturas en NVS Flash y Room/SQLite. |
| Placa | ESP32 DOIT DevKit v1 (módulo ESP32-WROOM-32D) |
| Sensores | DS18B20 sumergible (temperatura, 1-Wire) y DFRobot SEN0189 (turbidez, analógico). Como no se contó con ellos, el firmware incluye `MODO_SIMULACION` (ver sección 10); los primeros prototipos usaron un DHT11. |
| Actuadores | LED físico integrado en GPIO 2 (indicador/actuador de alerta) |
| Enlace | Wi-Fi 2.4 GHz + MQTT público (`tcp://broker.hivemq.com:1883`) |
| Quién hizo qué | Dupla SR (Sebastián Neira y Rodrigo Rodriguez): arquitectura Android (Compose, Room, Paho MQTT), firmware ESP32 (DS18B20 + turbidez, NVS Flash, backoff exponencial), pruebas unitarias e integración de hardware. |

## 2. Esquema de conexiones

| Pin ESP32 | Componente | Observación |
|---|---|---|
| `3V3` | DS18B20 — `VDD` (rojo) | Alimentación regulada de 3.3 V DC (rango datasheet 3.0–5.5 V) |
| `GPIO 4` | DS18B20 — `DQ` (amarillo) | Bus digital 1-Wire con resistencia pull-up de 4,7 kΩ a 3.3 V |
| `VIN (5 V)` | SEN0189 — `VCC` | El sensor de turbidez se alimenta con 5 V |
| `GPIO 34` | SEN0189 — `AOUT` | Salida analógica (0–4,5 V) a través de divisor 10 kΩ / 20 kΩ (máx. ~3,0 V); ADC1, compatible con Wi-Fi |
| `GND` | DS18B20 y SEN0189 — `GND` | Tierra común del circuito |
| `GPIO 2` | LED actuador integrado | Ánodo controlado en lógica activa alta (`HIGH`/`LOW`) con resistencia serie ~1 kΩ |
| `VIN / USB 5V` | Fuente USB 5 V | Alimentación principal del DevKit a través del regulador AMS1117-3.3 |

```text
                +---------------------------+
                |    ESP32 DOIT DevKit v1   |
   +---------+  |                           |
   | DS18B20 |  |  [3V3] ------------> VDD  |   (4,7 kΩ entre VDD y DQ)
   | (agua)  |  |  [GPIO 4] <--------> DQ   |
   |         |  |  [GND] ------------> GND  |
   +---------+  |                           |
   +---------+  |                           |
   | SEN0189 |  |  [VIN 5V] ---------> VCC  |
   |turbidez |  |  [GPIO 34] <-- 20k --+-- 10k <-- AOUT
   |         |  |  [GND] ------------> GND (y extremo del 20k)
   +---------+  |                           |
                |  [GPIO 2] ---> [LED + 1kΩ] ---> GND
                |  [USB 5V] <--- Adaptador USB 5 V
                +---------------------------+
```

## 3. Protocolo de comunicación

**Formato de trama:** JSON delimitado por llaves `{...}` (codificación UTF-8) en tópicos separados: `inacap/ti3042/dupla_SR/rodrigocmd` (App → ESP32) e `inacap/ti3042/dupla_SR/rodrigotemp` (ESP32 → App), además de confirmaciones `ACK:`/`ERR:` en texto plano estructurado. **Largo máximo:** 256 bytes en recepción de comandos (`char mensaje[256]`) y 224 bytes en publicación de telemetría. **Qué pasa con una trama incompleta o corrupta:** En el ESP32 `deserializeJson` o el control de longitud descartan la trama sin tocar actuadores y publican `ERR:PAYLOAD_TOO_LARGE` o `ERR:INVALID_JSON`; en Android `TelemetryProtocol.parseValidTelemetry` usa `Moshi JsonReader` con `isLenient = false` y descarta cualquier JSON truncado, no finito o fuera de rango físico incrementando `discardedCorruptCount`.

| Dirección | Comando / Trama | Parámetros | Rango válido | Respuesta |
|---|---|---|---|---|
| App → ESP32 | `{"cmd":"SET_UMBRAL","val":35.0}` | `val` numérico (°C) | `10.0 <= val <= 60.0` | `ACK:SET_UMBRAL:35.0` o `ERR:OUT_OF_RANGE` |
| App → ESP32 | `{"cmd":"SET_UMBRAL_TURB","val":50.0}` | `val` numérico (NTU) | `1.0 <= val <= 1000.0` | `ACK:SET_UMBRAL_TURB:50.0` o `ERR:OUT_OF_RANGE` |
| App → ESP32 | `{"cmd":"PING"}` | Ninguno | N/A | `ACK:PONG` |
| App → ESP32 | Comando no registrado (ej. `CMD_INEXISTENTE`) | `cmd` | N/A | `ERR:UNKNOWN_COMMAND` (no acciona hardware) |
| ESP32 → App | `{"temp":12.5,"turb":18.0,"st":"normal","act":0,"u_temp":40.0,"u_turb":50.0,"boot":"A1B2C3D4","seq":12,"cached":false}` | `temp`, `turb`, `st`, `act`, `u_temp`, `u_turb`, `boot`, `seq`, `cached` | `temp` ∈ `[-40, 125]` °C, `turb` ∈ `[0, 3000]` NTU, `st` ∈ `{"normal","alerta"}` | La app actualiza tarjetas, registra hora exacta, guarda en Room sin duplicar y vibra en alerta |

**Códigos de error:** `ERR:PAYLOAD_TOO_LARGE`, `ERR:INVALID_JSON`, `ERR:MISSING_CMD`, `ERR:INVALID_PARAM`, `ERR:OUT_OF_RANGE`, `ERR:UNKNOWN_COMMAND`, `ERR:NO_CONEXION_BROKER`, `ERR:SIN_RESPUESTA_ESP32`.

## 4. Seguridad

| # | Control | Cómo está aplicado (archivo/línea) | Cómo lo comprobaron |
|---|---|---|---|
| 1 | Aislamiento de credenciales Wi-Fi fuera del repositorio | `firmware/esp32_firmware_dupla_sr.ino` (`loadOrProvisionCredentials` desde `secrets.h` ignorado en `.gitignore` o NVS Serial) y `firmware/secrets.example.h` | Verificación por `grep` sin credenciales reales en el repo y arranque con aprovisionamiento por Serial / NVS sin exponer secretos. |
| 2 | Validación estricta de protocolo, listas blancas de comandos, rangos físicos y anonimización de identificador | `firmware/esp32_firmware_dupla_sr.ino` (`callback`) y `app/src/main/java/com/example/mqtt/MqttManager.kt` (`TelemetryProtocol.parseValidTelemetry`) | Envío de `CMD_INEXISTENTE` → `ERR:UNKNOWN_COMMAND` sin accionar GPIO 2; envío de `99.0` °C → `ERR:OUT_OF_RANGE`; tramas cortadas descartadas sin alterar UI ni actuador. |

**Qué quedaría expuesto sin controles adicionales:** Al operar sin autenticación por token sobre el broker público `broker.hivemq.com:1883` y en TCP plano (sin TLS), cualquier tercero que escuche o publique en los tópicos `rodrigotemp` / `rodrigocmd` podría observar la telemetría ambiental o enviar órdenes válidas de cambio de umbral al ESP32. En un despliegue en producción se recomienda incorporar TLS (MQTTS puerto 8883) y autenticación por dispositivo/broker.

**Manejo de credenciales:** En el ESP32, el SSID Wi-Fi y la clave Wi-Fi se guardan en `firmware/secrets.h` (excluido en `.gitignore`) o se ingresan por consola Serial al primer arranque quedando persistidos en NVS (`iot_sec`); existe `firmware/secrets.example.h` únicamente con valores falsos de ejemplo. No se almacenan contraseñas ni tokens en texto plano en el código fuente.

**Alineación con ISO 27000:** Aplicación de separación de canales (el ESP32 solo se suscribe a `rodrigocmd` y nunca a `rodrigotemp`, y rechaza cualquier comando fuera de la tabla permitida), reducción de exposición de red mediante `ClientId` anonimizado por hash FNV-1a (sin publicar la MAC real del hardware) y eliminación total de credenciales Wi-Fi del repositorio.

## 5. Datos personales

| Dato | ¿Viaja por el enlace? | ¿Se guarda? ¿Dónde? | Cómo se protege |
|---|---|---|---|
| Dirección MAC física del ESP32 (`eFuse MAC`) | No en bruto (solo un hash derivado como `ClientId`) | No | Anonimización mediante hash FNV-1a de 32 bits (`buildAnonymousClientId()` en `esp32_firmware_dupla_sr.ino`) para evitar identificar el hardware real en el broker público. |
| Credenciales Wi-Fi (`SSID` y contraseña) | No | Sí, solo en NVS local del ESP32 (`iot_sec`) o `secrets.h` fuera de Git | Nunca se publican por MQTT ni aparecen en la interfaz Android (`BrokerConnectionCard.kt`). |
| Lecturas de temperatura, turbidez y estado LED | Sí (telemetría física ambiental) | Sí, temporalmente en NVS del ESP32 (máx. 30) y en Room/SQLite del teléfono (máx. 500) | No se asocian a nombres, cuentas, ubicación GPS ni identidad de personas; el sistema no recolecta datos personales sensibles. |

## 6. Reconexión y plan de contingencia

**Reconexión automática en la app:** espera inicial `2 s`, crece `×2` (`2 s → 4 s → 8 s → 16 s → 32 s`) hasta un tope de `60 s`. Reinicia la cuenta a `0` al conectar. **Estados visibles en la pantalla:** conectado (`CONECTADO`), conectando (`CONECTANDO...`), reconectando con cuenta regresiva (`Reintento #N en Xs`), desconectado (`DESCONECTADO` / `ERROR`) y nodo sin datos recientes (`ESP32 sin respuesta hace Xs` cuando supera `10 s` de silencio o `Caché SQLite` al iniciar sin red).

**Plan de contingencia:**

| Falla | Qué detecta el sistema y cómo | Qué hace | Cómo se recupera |
|---|---|---|---|
| Se pierde el enlace app–ESP32 | Callback `connectionLost` o fallo de `connect()` en `MqttManager.kt`; `!client.connected()` en ESP32 | Actuador pasa a evaluación local de seguridad en ESP32 (mantiene último estado/alerta por sensor sin recibir órdenes remotas); app avisa con banner de reconexión y encola órdenes nuevas en Room SQLite | App y ESP32 ejecutan backoff exponencial (`2s..60s`) sin reiniciarse; al volver el enlace, ESP32 vacía NVS y la app sincroniza la cola FIFO de Room. |
| El ESP32 se apaga o reinicia | Monitor de disponibilidad cada `1 s` en `TelemetriaViewModel` detecta `>10 s` sin paquetes en vivo | La app muestra advertencia de ESP32 apagado/sin respuesta conservando la última lectura guardada y su hora exacta | Al reenergizar el ESP32, arranca con nuevo `bootId`, recupera credenciales NVS, retoma lecturas cada 3 s y la app limpia la alerta al recibir el primer paquete. |
| La app se cierra o se cae | Arranque de `TelemetriaViewModel` lee última fila de `telemetria_lecturas` y cola pendiente en Room | Muestra de inmediato en pantalla la última lectura registrada con su fecha/hora original (`Caché SQLite`) | Reconecta automáticamente al broker y procesa `comandos_pendientes` en orden FIFO si habían quedado órdenes pendientes. |
| Sensor entrega datos inválidos | `isnan(temp) \|\| isnan(turb)` en ESP32 (DS18B20 desconectado = `DEVICE_DISCONNECTED_C`, turbidez < 0,1 V = sensor desconectado); `parseValidTelemetry()` en Android | ESP32 descarta la muestra errónea sin publicar ni disparar falsas alertas; Android descarta JSON corrupto/fuera de rango y suma `discardedCorruptCount` | Se recupera en el siguiente ciclo de muestreo (`3 s`) apenas los sensores entreguen lecturas válidas. |
| Desconexión prolongada llena buffer del ESP32 | `bufCount == 30` al almacenar en NVS | Aplica política circular FIFO sobrescribiendo la lectura más antigua para preservar las 30 muestras más recientes | Al reconectar MQTT, drena 1 registro cada `250 ms` hasta quedar vacío sin saturar el socket. |

**Estado seguro del actuador:** El LED `GPIO 2` opera exclusivamente por condición de alerta automática (`evaluarYActualizarLedAlerta()`): se enciende solo cuando la temperatura supera `TEMP_LIMITE`, la turbidez supera `TURB_LIMITE` o ambas ocurren simultáneamente, y se apaga al volver a rango normal. Ante cualquier comando malformado, no autenticado o fuera de rango, el firmware conserva los umbrales y estado actual sin accionar el pin físico.

## 7. Almacenamiento temporal sin conexión

**En la app (Room/SQLite):** La base local `dupla_sr_telemetria.db` guarda hasta `500` lecturas en `telemetria_lecturas` (`TelemetriaEntity`) y las órdenes emitidas sin red en `comandos_pendientes` (`PendingCommandEntity`). Cada comando pendiente se marca mediante su fila en `comandos_pendientes` con UUID `commandId` y marca de tiempo `createdAt`. Cuando `MqttManager` transiciona a `Connected`, `TelemetriaViewModel.flushPendingCommands()` (protegido por `Mutex`) envía la cola en orden FIFO (`ORDER BY createdAt ASC`) y borra cada fila solo tras confirmar publicación QoS 1 al broker MQTT (`broker.hivemq.com` hacia el ESP32). Para evitar duplicados al vaciar la Flash del ESP32 o por reentregas QoS 1, `telemetria_lecturas` usa un índice único `dedupKey` (`esp_<bootId>_<seq>`) con `OnConflictStrategy.IGNORE`.

**En el ESP32 (flash):**

| Dato | Valor |
|---|---|
| Mecanismo | NVS (`Preferences.h`, namespace `iot_buf`) |
| Tamaño de cada lectura | 12 bytes (`struct FlashReading` empaquetada: `tempX10`, `turbX10`, `flags`, `seq`, `uptimeSec`) |
| Espacio asignado | ~363 bytes dentro de la partición NVS estándar de 20 KB (`30 × 12` bytes + 3 punteros de 1 byte) |
| Lecturas que caben | 30 lecturas |
| Qué pasa cuando se llena | Buffer circular FIFO: avanza `bufTail = (bufTail + 1) % 30` y sobrescribe la lectura más antigua |
| Cómo se protege la flash del desgaste | Nunca escribe en Flash mientras está conectado; solo guarda cuando no hay Wi-Fi/MQTT cada `5 s` (en lugar de cada ciclo de `loop()`) y aprovecha el *wear-leveling* interno de páginas de 4 KB de NVS |
| Cómo se vacía al reconectar | `drainOneFlashRecord()` publica 1 lectura cada `250 ms` con `"cached":true` para no saturar PubSubClient, decrementando `bufCount` y reiniciando punteros al llegar a `0` |

## 8. Consumo de energía

**Alimentación del prototipo:** Alimentación continua por USB — 5 V DC (cálculo comparativo referencial con celda/powerbank de 2600 mAh a 3.7 V / 5 V).

| Componente | Estado | Corriente (mA) | Fuente del dato | % del tiempo en ese estado | Corriente promedio (mA) |
|---|---|---:|---|---:|---:|
| ESP32 (`ESP32-WROOM-32D`) | Activo Wi-Fi TX (802.11b/g/n) | 240.0 | Espressif ESP32-WROOM-32D Datasheet v2.2, §5.2 p. 36 | 5% | 12.00 |
| ESP32 (`ESP32-WROOM-32D`) | RX activo / Modem-sleep entre tramas | 80.0 | Espressif ESP32-WROOM-32D Datasheet v2.2, §5.2 p. 36 | 95% | 76.00 |
| Sensor DS18B20 | Convirtiendo temperatura (cada 3 s) | 1.5 | Maxim DS18B20 Datasheet (I_DQ activo máx. 1.5 mA) | 10% | 0.15 |
| Sensor DS18B20 | Reposo entre lecturas | 0.001 | Maxim DS18B20 Datasheet (standby 1 µA) | 90% | 0.00 |
| Sensor de turbidez SEN0189 | Operación continua (emisor IR siempre encendido) | 40.0 | DFRobot SEN0189 Wiki (máx. 40 mA @ 5 V) | 100% | 40.00 |
| Actuador LED GPIO 2 (+ R 1 kΩ @ 3.3 V) | Activo (solo durante alerta de temperatura/turbidez) | 1.5 | Cálculo óhmico `(3.3 V - 1.8 V) / 1 kΩ` | 20% | 0.30 |
| Regulador AMS1117-3.3 + puente UART | Operación continua DevKit | 5.0 | AMS1117 Datasheet (corriente quiescente típica) | 100% | 5.00 |
| **Total** | | | | | **133.45 mA** |

**Autonomía estimada** = capacidad de la batería (`2600 mAh`) × `0,8` ÷ corriente promedio total (`133.45 mA`) = **15.6 horas**.

**Consumo de la app en el móvil:** La app mantiene una conexión TCP/MQTT con `keepAliveInterval = 20 s` y un ticker visual cada `1 s` solo mientras la UI está activa (`SharingStarted.WhileSubscribed(5000)` detiene flujos en segundo plano al minimizar). Para ahorrar batería ante caídas de red, los reintentos usan espera creciente hasta `60 s` evitando bucles rápidos de red, y la sincronización Room opera por eventos únicamente al reconectar.

**Decisiones para ahorrar energía:** Muestreo acotado a `3 s` online y `5 s` offline (evita transmisiones Wi-Fi innecesarias y desgaste de Flash), lógica 100% no bloqueante sin esperas activas (`delay`), y backoff exponencial hasta `60 s` en desconexiones para reducir uso de radio TX.

**Si el proyecto no va a batería:** El prototipo funciona conectado por **USB 5 V** porque el nodo realiza monitoreo ambiental continuo en punto fijo y requiere mantener la radio Wi-Fi RX activa (`client.loop()`) para recibir actualizaciones inmediatas de umbrales (`SET_UMBRAL` / `SET_UMBRAL_TURB`) desde la app; por ello el cálculo con batería de 2600 mAh se incluye solo como referencia teórica de respaldo.

## 9. Compatibilidad

| | |
|---|---|
| `minSdk` | `24` (Android 7.0 Nougat) — garantiza compatibilidad estable con Jetpack Compose, Room/SQLite y Paho MQTT cubriendo >97% del parque Android activo |
| `targetSdk` | `36` (Android 16) |
| Arquitecturas / ABIs | `armeabi-v7a`, `arm64-v8a`, `x86`, `x86_64` (declaradas en `ndk.abiFilters` de `app/build.gradle.kts`) |

| Dispositivo | Android | Arquitectura | Resultado |
|---|---|---|---|
| Emulador Android Studio (Pixel / Streaming Emulator) | Android 14 / 16 (API 34–36) | `x86_64` | Funciona correctamente: telemetría en vivo, control bidireccional y caché Room |
| Smartphone Android físico (gama media ARM64) | Android 12–14 (API 31–34) | `arm64-v8a` | Funciona correctamente: enlace con placa física ESP32 por HiveMQ, vibración en alerta y reconexión tras modo avión |

## 10. Cómo compilar y ejecutar

**Firmware:** Arduino IDE 2.x, placa **DOIT ESP32 DEVKIT V1** (ESP32 Arduino Core 2.x/3.x), librerías `PubSubClient` (2.8), `ArduinoJson` (6.x/7.x), `OneWire` (2.3.x) y `DallasTemperature` (3.9.x). En `firmware/esp32_firmware_dupla_sr.ino`, `#define MODO_SIMULACION 1` genera temperatura (~12 °C) y turbidez (~20 NTU) simuladas para probar sin sensores; con `0` se leen el DS18B20 (GPIO 4) y el SEN0189 (GPIO 34). La curva voltaje→NTU es la de referencia de DFRobot y debe calibrarse con agua destilada y muestras de turbidez conocida. Copiar `firmware/secrets.example.h` como `firmware/secrets.h` en la misma carpeta `firmware/` y reemplazar `WIFI_SSID_SECRET` y `WIFI_PASSWORD_SECRET` antes de compilar y subir (si se omite `secrets.h`, se pueden ingresar por Monitor Serie a `115200` baudios en el primer arranque).

**App:** Android Studio Meerkat / Narwhal (AGP `9.1.1`, Kotlin `2.2.10`, JDK 17/21), compilar mediante Gradle (`gradle :app:assembleDebug` y pruebas `gradle :app:testDebugUnitTest`). El APK instalable de entrega se publica en la sección **Releases** del repositorio en GitHub.

**Orden de arranque para la demostración:**
1. Energizar el ESP32 por USB 5 V y verificar en Monitor Serie (`115200`) la conexión Wi-Fi/MQTT y publicación en `rodrigotemp`.
2. Abrir la app Android y confirmar que recibe telemetría en vivo desde el broker MQTT.
3. Verificar recepción en vivo con hora exacta y ejecutar las pruebas de control (`SET_UMBRAL`, `SET_UMBRAL_TURB` disparando alerta en el LED GPIO 2, `Cmd Inexistente`, `Fuera Rango (99°C)`), desconexión/apagado del ESP32 y modo avión en Android.

## 11. Qué no funcionó y qué mejoraríamos

- **Bucles de eco MQTT en las primeras pruebas:** Al suscribir inicialmente el ESP32 al mismo tópico donde publicaba, sus propios mensajes reingresaban al callback causando parpadeos continuos del LED; se resolvió separando `rodrigotemp` y `rodrigocmd` con filtro estricto `strcmp(topic, TOPICO_CMD) != 0`.
- **Recorte local ocultaba errores del firmware:** La UI recortaba los umbrales manuales con `.coerceIn` antes de enviarlos, impidiendo demostrar el rechazo `ERR:OUT_OF_RANGE` en el ESP32; se eliminó el recorte en la entrada manual para que el microcontrolador valide y rechace en vivo.
- **Tráfico sin TLS en broker público y pruebas Robolectric offline:** HiveMQ puerto 1883 no cifra en tránsito (en producción migraríamos a MQTTS 8883 con usuario/clave por dispositivo), y en el contenedor CI offline `RobolectricTestRunner` no pudo descargar artefactos de Maven, por lo que las pruebas unitarias corren sobre JUnit 4 puro con `Moshi JsonReader`.

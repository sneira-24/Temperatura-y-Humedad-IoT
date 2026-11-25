# Telemetría IoT y Control Bidireccional (ESP32 ↔ Android)

## 1. Datos del proyecto

| | |
|---|---|
| Integrantes | Rodrigo Neira · Dupla SR |
| Sección | TI3042 (Evaluación Sumativa 3) |
| Problema que resuelve | Sin supervisión remota en tiempo real y con desconexiones intermitentes de red, los recintos técnicos o cultivos pierden registro de temperatura/humedad y no pueden accionar alertas ni actuadores a distancia sin perder datos. |
| Qué hace el sistema | Mide temperatura y humedad ambiental con un DHT11 cada 3 s, enciende un actuador físico (LED en GPIO 2) de forma automática o remota desde Android por MQTT, y resiste cortes de Wi-Fi/broker almacenando lecturas en NVS Flash y Room/SQLite. |
| Placa | ESP32 DOIT DevKit v1 (módulo ESP32-WROOM-32D) |
| Sensores | DHT11 (temperatura y humedad relativa digital) |
| Actuadores | LED físico integrado en GPIO 2 (indicador/actuador de alerta) |
| Enlace | Wi-Fi 2.4 GHz + MQTT público (`tcp://broker.hivemq.com:1883`) |
| Quién hizo qué | Dupla SR (Rodrigo Neira): arquitectura Android (Compose, Room, KeyStore, Paho MQTT), firmware ESP32 (DHT11, NVS Flash, backoff exponencial), pruebas unitarias e integración de hardware. |

## 2. Esquema de conexiones

| Pin ESP32 | Componente | Observación |
|---|---|---|
| `3V3` | DHT11 — `VCC` | Alimentación regulada de 3.3 V DC (rango datasheet 3.0–5.5 V) |
| `GPIO 4` | DHT11 — `DATA` | Bus digital 1-Wire con resistencia pull-up de 10 kΩ a 3.3 V |
| `GND` | DHT11 — `GND` | Tierra común del circuito |
| `GPIO 2` | LED actuador integrado | Ánodo controlado en lógica activa alta (`HIGH`/`LOW`) con resistencia serie ~1 kΩ |
| `VIN / USB 5V` | Fuente USB 5 V | Alimentación principal del DevKit a través del regulador AMS1117-3.3 |

```text
                +---------------------------+
                |    ESP32 DOIT DevKit v1   |
   +--------+   |                           |
   | DHT11  |   |  [3V3] ------------> VCC  |
   | Sensor |   |  [GPIO 4] <--------> DATA |
   |        |   |  [GND] ------------> GND  |
   +--------+   |                           |
                |  [GPIO 2] ---> [LED + 1kΩ] ---> GND
                |  [USB 5V] <--- Adaptador USB 5 V
                +---------------------------+
```

## 3. Protocolo de comunicación

**Formato de trama:** JSON delimitado por llaves `{...}` (codificación UTF-8) en tópicos separados: `inacap/ti3042/dupla_SR/rodrigocmd` (App → ESP32) e `inacap/ti3042/dupla_SR/rodrigotemp` (ESP32 → App), además de confirmaciones `ACK:`/`ERR:` en texto plano estructurado. **Largo máximo:** 256 bytes en recepción de comandos (`char mensaje[256]`) y 224 bytes en publicación de telemetría. **Qué pasa con una trama incompleta o corrupta:** En el ESP32 `deserializeJson` o el control de longitud descartan la trama sin tocar actuadores y publican `ERR:PAYLOAD_TOO_LARGE` o `ERR:INVALID_JSON`; en Android `TelemetryProtocol.parseValidTelemetry` usa `Moshi JsonReader` con `isLenient = false` y descarta cualquier JSON truncado, no finito o fuera de rango físico incrementando `discardedCorruptCount`.

| Dirección | Comando / Trama | Parámetros | Rango válido | Respuesta |
|---|---|---|---|---|
| App → ESP32 | `{"cmd":"ACTUADOR","val":1,"token":"<TOKEN>"}` | `val` entero, `token` String | `val` ∈ `{0, 1}`, `token` válido | `ACK:ACTUADOR:1` / `ACK:ACTUADOR:0` o `ERR:INVALID_PARAM` / `ERR:OUT_OF_RANGE` / `ERR:AUTH_INVALID` |
| App → ESP32 | `{"cmd":"SET_UMBRAL","val":35.0,"token":"<TOKEN>"}` | `val` numérico (°C), `token` | `10.0 <= val <= 60.0` | `ACK:SET_UMBRAL:35.0` o `ERR:OUT_OF_RANGE` |
| App → ESP32 | `{"cmd":"SET_UMBRAL_HUM","val":75.0,"token":"<TOKEN>"}` | `val` numérico (%), `token` | `20.0 <= val <= 95.0` | `ACK:SET_UMBRAL_HUM:75.0` o `ERR:OUT_OF_RANGE` |
| App → ESP32 | `{"cmd":"PING","token":"<TOKEN>"}` | `token` String | `token` válido | `ACK:PONG` |
| App → ESP32 | Comando no registrado (ej. `CMD_INEXISTENTE`) | `cmd`, `token` | N/A | `ERR:UNKNOWN_COMMAND` (no acciona hardware) |
| ESP32 → App | `{"temp":24.5,"hum":60.0,"st":"normal","act":0,"u_temp":40.0,"u_hum":80.0,"boot":"A1B2C3D4","seq":12,"cached":false}` | `temp`, `hum`, `st`, `act`, `u_temp`, `u_hum`, `boot`, `seq`, `cached` | `temp` ∈ `[-40, 125]` °C, `hum` ∈ `[0, 100]` %, `st` ∈ `{"normal","alerta"}` | La app actualiza tarjetas, registra hora exacta, guarda en Room sin duplicar y vibra en alerta |

**Códigos de error:** `ERR:PAYLOAD_TOO_LARGE`, `ERR:INVALID_JSON`, `ERR:MISSING_CMD`, `ERR:AUTH_INVALID`, `ERR:INVALID_PARAM`, `ERR:OUT_OF_RANGE`, `ERR:UNKNOWN_COMMAND`, `ERR:NO_CONEXION_BROKER`.

## 4. Seguridad

| # | Control | Cómo está aplicado (archivo/línea) | Cómo lo comprobaron |
|---|---|---|---|
| 1 | Cifrado en reposo con Android KeyStore AES-256-GCM y provisión sin credenciales por defecto | `app/src/main/java/com/example/security/SecureStorageManager.kt` líneas 42–133 (`ensureMasterKeyExists`, `encrypt`, `saveAuthToken`) y `firmware/esp32_firmware_dupla_sr.ino` líneas 138–164 (`loadOrProvisionCredentials` desde `secrets.h` o NVS Serial) | Verificación por `grep` sin coincidencias de secretos en el repo; prueba con diálogo de token en UI y verificación de retorno `null` si no existe token configurado; pruebas unitarias `testTokenRedactionAndRoomDedupKey` en `TelemetriaParserTest.kt`. |
| 2 | Autenticación por token en tiempo constante, validación estricta de comandos y redacción en logs | `firmware/esp32_firmware_dupla_sr.ino` líneas 97–107 (`constantTimeEquals`) y líneas 320–409 (`callback`); `app/src/main/java/com/example/mqtt/MqttManager.kt` líneas 153–155 (`redactTokenForLog`) | Envío de comando sin token / token erróneo → ESP32 responde `ERR:AUTH_INVALID` sin accionar GPIO 2; envío de `CMD_INEXISTENTE` → `ERR:UNKNOWN_COMMAND`; envío de `99.0` °C → `ERR:OUT_OF_RANGE`; revisión de Logcat mostrando `"token":"***"`. |

**Qué quedaría expuesto sin estos controles:** Sin el token autenticado y la validación en el firmware, cualquier tercero conectado al broker público `broker.hivemq.com:1883` que conociera el tópico `rodrigocmd` podría encender o apagar el actuador GPIO 2 arbitrariamente, fijar umbrales falsos para suprimir alertas o provocar fallos de memoria/comportamiento con tramas malformadas; además, las credenciales Wi-Fi quedarían expuestas en el historial de Git. *(Limitación declarada: al usarse HiveMQ en TCP plano puerto 1883 para la evaluación, el tráfico en tránsito no va cifrado por TLS, por lo que en producción debe migrarse a MQTTS puerto 8883 con credenciales de broker).*

**Manejo de credenciales:** En el ESP32, el SSID Wi-Fi, la clave Wi-Fi y el token de sesión se guardan en `firmware/secrets.h` (excluido en `.gitignore`) o se ingresan por consola Serial al primer arranque quedando persistidos en NVS (`iot_sec`); existe `firmware/secrets.example.h` únicamente con valores falsos de ejemplo. En Android, el usuario ingresa el token mediante el diálogo seguro en la app y se almacena cifrado con `AndroidKeyStore` en `SharedPreferences` privadas (`MODE_PRIVATE`).

**Alineación con ISO 27000:** Aplicación de mínimo privilegio (el ESP32 solo se suscribe a `rodrigocmd` y nunca a `rodrigotemp`, y rechaza cualquier comando fuera de la tabla permitida), reducción de superficie de ataque (cero credenciales o valores por defecto en el repositorio, redacción de tokens en logs, `ClientId` anonimizado por hash), y uso de criptografía estándar validada (`AES-256-GCM` respaldado por hardware en `AndroidKeyStore`, alineado con ISO/IEC 27001 A.8.24 y A.8.26).

## 5. Datos personales

| Dato | ¿Viaja por el enlace? | ¿Se guarda? ¿Dónde? | Cómo se protege |
|---|---|---|---|
| Dirección MAC física del ESP32 (`eFuse MAC`) | No en bruto (solo un hash derivado como `ClientId`) | No | Anonimización mediante hash FNV-1a de 32 bits (`buildAnonymousClientId()` en `esp32_firmware_dupla_sr.ino` líneas 84–95) para evitar identificar el hardware real en el broker público. |
| Credenciales Wi-Fi (`SSID` y contraseña) | No | Sí, solo en NVS local del ESP32 (`iot_sec`) o `secrets.h` fuera de Git | Nunca se publican por MQTT ni aparecen en la interfaz Android (`BrokerConnectionCard.kt`). |
| Token de autorización IoT | Sí, en el campo `token` de tramas en `rodrigocmd` | Sí, cifrado en Android (`AndroidKeyStore`) y NVS local del ESP32 | Cifrado AES-256-GCM en dispositivo, comparación constante en ESP32 y redacción `***` en logs. |
| Lecturas de temperatura, humedad y estado LED | Sí (telemetría física ambiental) | Sí, temporalmente en NVS del ESP32 (máx. 30) y en Room/SQLite del teléfono (máx. 500) | No se asocian a nombres, cuentas, ubicación GPS ni identidad de personas; el sistema no recolecta datos personales sensibles. |

## 6. Reconexión y plan de contingencia

**Reconexión automática en la app:** espera inicial `2 s`, crece `×2` (`2 s → 4 s → 8 s → 16 s → 32 s`) hasta un tope de `60 s`. Reinicia la cuenta a `0` al conectar. **Estados visibles en la pantalla:** conectado (`CONECTADO`), conectando (`CONECTANDO...`), reconectando con cuenta regresiva (`Reintento #N en Xs`), desconectado (`DESCONECTADO` / `ERROR`) y nodo sin datos recientes (`ESP32 sin respuesta hace Xs` cuando supera `10 s` de silencio o `Caché SQLite` al iniciar sin red).

**Plan de contingencia:**

| Falla | Qué detecta el sistema y cómo | Qué hace | Cómo se recupera |
|---|---|---|---|
| Se pierde el enlace app–ESP32 | Callback `connectionLost` o fallo de `connect()` en `MqttManager.kt`; `!client.connected()` en ESP32 | Actuador pasa a evaluación local de seguridad en ESP32 (mantiene último estado/alerta por sensor sin recibir órdenes remotas); app avisa con banner de reconexión y encola órdenes nuevas en Room SQLite | App y ESP32 ejecutan backoff exponencial (`2s..60s`) sin reiniciarse; al volver el enlace, ESP32 vacía NVS y la app sincroniza la cola FIFO de Room. |
| El ESP32 se apaga o reinicia | Monitor de disponibilidad cada `1 s` en `TelemetriaViewModel` detecta `>10 s` sin paquetes en vivo | La app muestra advertencia de ESP32 apagado/sin respuesta conservando la última lectura guardada y su hora exacta | Al reenergizar el ESP32, arranca con nuevo `bootId`, recupera credenciales NVS, retoma lecturas cada 3 s y la app limpia la alerta al recibir el primer paquete. |
| La app se cierra o se cae | Arranque de `TelemetriaViewModel` lee última fila de `telemetria_lecturas` y cola pendiente en Room | Muestra de inmediato en pantalla la última lectura registrada con su fecha/hora original (`Caché SQLite`) | Reconecta automáticamente al broker y procesa `comandos_pendientes` en orden FIFO si habían quedado órdenes pendientes. |
| Sensor entrega datos inválidos | `isnan(temp) \|\| isnan(hum)` en ESP32; `parseValidTelemetry()` en Android | ESP32 descarta la muestra errónea sin publicar ni disparar falsas alertas; Android descarta JSON corrupto/fuera de rango y suma `discardedCorruptCount` | Se recupera en el siguiente ciclo de muestreo (`3 s`) apenas el DHT11 entregue lecturas válidas. |
| Desconexión prolongada llena buffer del ESP32 | `bufCount == 30` al almacenar en NVS | Aplica política circular FIFO sobrescribiendo la lectura más antigua para preservar las 30 muestras más recientes | Al reconectar MQTT, drena 1 registro cada `250 ms` hasta quedar vacío sin saturar el socket. |

**Estado seguro del actuador:** Con control automático activo (`controlManualActivo == false`), el LED `GPIO 2` enciende solo si la temperatura o humedad superan los umbrales seguros (`40.0 °C` / `80.0 %` por defecto al arranque) y se apaga al volver a rango normal. Ante cualquier comando malformado, no autenticado o fuera de rango (`ACTUADOR` distinto de `0`/`1`), el firmware conserva el estado actual sin accionar el pin físico.

## 7. Almacenamiento temporal sin conexión

**En la app (Room/SQLite):** La base local `dupla_sr_telemetria.db` guarda hasta `500` lecturas en `telemetria_lecturas` (`TelemetriaEntity`) y las órdenes emitidas sin red en `comandos_pendientes` (`PendingCommandEntity`). Cada comando pendiente se marca mediante su fila en `comandos_pendientes` con UUID `commandId` y marca de tiempo `createdAt`. Cuando `MqttManager` transiciona a `Connected`, `TelemetriaViewModel.flushPendingCommands()` (protegido por `Mutex`) envía la cola en orden FIFO (`ORDER BY createdAt ASC`) y borra cada fila solo tras confirmar publicación QoS 1 al broker MQTT (`broker.hivemq.com` hacia el ESP32). Para evitar duplicados al vaciar la Flash del ESP32 o por reentregas QoS 1, `telemetria_lecturas` usa un índice único `dedupKey` (`esp_<bootId>_<seq>`) con `OnConflictStrategy.IGNORE`.

**En el ESP32 (flash):**

| Dato | Valor |
|---|---|
| Mecanismo | NVS (`Preferences.h`, namespace `iot_buf`) |
| Tamaño de cada lectura | 12 bytes (`struct FlashReading` empaquetada: `tempX10`, `humX10`, `flags`, `seq`, `uptimeSec`) |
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
| Sensor DHT11 | Midiendo (conversión 1-Wire cada 3 s) | 2.5 | Aosong DHT11 Datasheet, §3 (máx. 2.5 mA) | 10% | 0.25 |
| Sensor DHT11 | Reposo entre lecturas | 0.15 | Aosong DHT11 Datasheet, §3 (standby 100–150 µA) | 90% | 0.14 |
| Actuador LED GPIO 2 (+ R 1 kΩ @ 3.3 V) | Activo (alerta o encendido manual) | 1.5 | Cálculo óhmico `(3.3 V - 1.8 V) / 1 kΩ` | 20% | 0.30 |
| Regulador AMS1117-3.3 + puente UART | Operación continua DevKit | 5.0 | AMS1117 Datasheet (corriente quiescente típica) | 100% | 5.00 |
| **Total** | | | | | **93.69 mA** |

**Autonomía estimada** = capacidad de la batería (`2600 mAh`) × `0,8` ÷ corriente promedio total (`93.69 mA`) = **22.2 horas**.

**Consumo de la app en el móvil:** La app mantiene una conexión TCP/MQTT con `keepAliveInterval = 20 s` y un ticker visual cada `1 s` solo mientras la UI está activa (`SharingStarted.WhileSubscribed(5000)` detiene flujos en segundo plano al minimizar). Para ahorrar batería ante caídas de red, los reintentos usan espera creciente hasta `60 s` evitando bucles rápidos de red, y la sincronización Room opera por eventos únicamente al reconectar.

**Decisiones para ahorrar energía:** Muestreo acotado a `3 s` online y `5 s` offline (evita transmisiones Wi-Fi innecesarias y desgaste de Flash), lógica 100% no bloqueante sin esperas activas (`delay`), y backoff exponencial hasta `60 s` en desconexiones para reducir uso de radio TX.

**Si el proyecto no va a batería:** El prototipo funciona conectado por **USB 5 V** porque el nodo realiza monitoreo ambiental continuo en punto fijo y requiere mantener la radio Wi-Fi RX activa (`client.loop()`) para recibir órdenes instantáneas `ACTUADOR` desde la app (un modo *deep sleep* impediría responder comandos en tiempo real); por ello el cálculo con batería de 2600 mAh se incluye solo como referencia teórica de respaldo.

## 9. Compatibilidad

| | |
|---|---|
| `minSdk` | `24` (Android 7.0 Nougat) — garantiza compatibilidad nativa estable con `AndroidKeyStore` AES-256-GCM sin hardware legado y cubre >97% del parque Android activo |
| `targetSdk` | `36` (Android 16) |
| Arquitecturas / ABIs | `armeabi-v7a`, `arm64-v8a`, `x86`, `x86_64` (declaradas en `ndk.abiFilters` de `app/build.gradle.kts`) |

| Dispositivo | Android | Arquitectura | Resultado |
|---|---|---|---|
| Emulador Android Studio (Pixel / Streaming Emulator) | Android 14 / 16 (API 34–36) | `x86_64` | Funciona correctamente: telemetría en vivo, control bidireccional, caché Room y KeyStore |
| Smartphone Android físico (gama media ARM64) | Android 12–14 (API 31–34) | `arm64-v8a` | Funciona correctamente: enlace con placa física ESP32 por HiveMQ, vibración en alerta y reconexión tras modo avión |

## 10. Cómo compilar y ejecutar

**Firmware:** Arduino IDE 2.x, placa **DOIT ESP32 DEVKIT V1** (ESP32 Arduino Core 2.x/3.x), librerías `PubSubClient` (2.8), `ArduinoJson` (6.x/7.x) y `DHT sensor library` (1.4.x). Copiar `firmware/secrets.example.h` como `firmware/secrets.h` en la misma carpeta `firmware/` y reemplazar `WIFI_SSID_SECRET`, `WIFI_PASSWORD_SECRET` e `IOT_AUTH_TOKEN_SECRET` antes de compilar y subir (si se omite `secrets.h`, se pueden ingresar por Monitor Serie a `115200` baudios en el primer arranque).

**App:** Android Studio Meerkat / Narwhal (AGP `9.1.1`, Kotlin `2.2.10`, JDK 17/21), compilar mediante Gradle (`gradle :app:assembleDebug` y pruebas `gradle :app:testDebugUnitTest`). El APK instalable de entrega se publica en la sección **Releases** del repositorio en GitHub.

**Orden de arranque para la demostración:**
1. Energizar el ESP32 por USB 5 V y verificar en Monitor Serie (`115200`) la conexión Wi-Fi/MQTT y publicación en `rodrigotemp`.
2. Abrir la app Android, tocar el ícono de llave en la barra superior e ingresar el mismo token configurado en el ESP32.
3. Verificar recepción en vivo con hora exacta y ejecutar las pruebas de control (`ACTUADOR`, `SET_UMBRAL`, `Cmd Inexistente`, `Fuera Rango (99°C)`), desconexión/apagado del ESP32 y modo avión en Android.

## 11. Qué no funcionó y qué mejoraríamos

- **Bucles de eco MQTT en las primeras pruebas:** Al suscribir inicialmente el ESP32 al mismo tópico donde publicaba, sus propios mensajes reingresaban al callback causando parpadeos continuos del LED; se resolvió separando `rodrigotemp` y `rodrigocmd` con filtro estricto `strcmp(topic, TOPICO_CMD) != 0`.
- **Recorte local ocultaba errores del firmware:** La UI recortaba los umbrales manuales con `.coerceIn` antes de enviarlos, impidiendo demostrar el rechazo `ERR:OUT_OF_RANGE` en el ESP32; se eliminó el recorte en la entrada manual para que el microcontrolador valide y rechace en vivo.
- **Tráfico sin TLS en broker público y pruebas Robolectric offline:** HiveMQ puerto 1883 no cifra en tránsito (en producción migraríamos a MQTTS 8883 con usuario/clave por dispositivo), y en el contenedor CI offline `RobolectricTestRunner` no pudo descargar artefactos de Maven, por lo que las pruebas unitarias corren sobre JUnit 4 puro con `Moshi JsonReader`.

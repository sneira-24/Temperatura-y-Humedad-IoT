# Nombre del proyecto

> Plantilla de README para la ES3 de TI3042. Reemplacen todo lo que esté entre `[corchetes]` y borren las instrucciones en cita (las líneas que empiezan con `>`). Este archivo documenta lo que **no se ve en el código**: lo que no esté aquí no se puede evaluar.

## 1. Datos del proyecto

| | |
|---|---|
| Integrantes | [Nombre 1] · [Nombre 2] |
| Sección | [sección] |
| Problema que resuelve | [1 o 2 frases: qué pasa hoy y qué soluciona su sistema] |
| Qué hace el sistema | [1 o 2 frases: qué mide, qué controla] |
| Placa | ESP32 [modelo exacto] |
| Sensores | [lista] |
| Actuadores | [lista] |
| Enlace | [Bluetooth clásico / BLE / WiFi] |
| Quién hizo qué | [Integrante 1: ...] · [Integrante 2: ...] |

## 2. Esquema de conexiones

> Imagen o tabla con cada pin del ESP32 y a qué componente va. Pueden subir la imagen a `docs/`.

| Pin ESP32 | Componente | Observación |
|---|---|---|
| [GPIO..] | [sensor/actuador] | [resistencia, alimentación, etc.] |

## 3. Protocolo de comunicación

> Todos los comandos, datos y errores. Indiquen formato, rangos y qué responde el ESP32. Esto cubre 3.1.1.1 y 3.1.1.2.

**Formato de trama:** [por ejemplo `CMD:ACCION:VALOR\n` o JSON con inicio/fin]. **Largo máximo:** [n bytes]. **Qué pasa con una trama incompleta o corrupta:** [se descarta y responde ERR:...].

| Dirección | Comando / Trama | Parámetros | Rango válido | Respuesta |
|---|---|---|---|---|
| App → ESP32 | `[CMD:...]` | [..] | [..] | `ACK:...` o `ERR:...` |
| ESP32 → App | `[DATA:...]` | [..] | [..] | [la app hace ...] |

**Códigos de error:** [ERR:UNKNOWN_CMD, ERR:OUT_OF_RANGE, ...]

## 4. Seguridad

> Cubre 3.1.4.11. Se piden **al menos dos controles**, aplicados y comprobados. Nada de valores por defecto ni credenciales en el repositorio.

| # | Control | Cómo está aplicado (archivo/línea) | Cómo lo comprobaron |
|---|---|---|---|
| 1 | [ej.: PIN de emparejamiento propio] | [..] | [captura, prueba con PIN incorrecto, etc.] |
| 2 | [ej.: token en comandos críticos] | [..] | [..] |

**Qué quedaría expuesto sin estos controles:** [un párrafo: qué podría hacer un tercero cercano].

**Manejo de credenciales:** [dónde se guardan (por ejemplo `secrets.h`, fuera de Git), y que existe `secrets.example.h` con valores falsos].

**Alineación con ISO 27000:** [mínimo privilegio, superficie reducida, sin accesos abiertos: qué hicieron].

## 5. Datos personales

> Cubre 3.1.4.12. Si el sistema no maneja datos personales, indíquenlo y expliquen por qué.

| Dato | ¿Viaja por el enlace? | ¿Se guarda? ¿Dónde? | Cómo se protege |
|---|---|---|---|
| [ej.: nombre de usuario, ubicación, lecturas de un sensor asociadas a una persona] | [sí/no] | [app/flash/nube] | [cifrado, anonimización, mínimo necesario] |

## 6. Reconexión y plan de contingencia

> Cubre 3.1.1.3 y 3.1.4.13.

**Reconexión automática en la app:** espera inicial [n s], crece [x2 / +n s] hasta un tope de [n s]. Reinicia la cuenta al conectar. **Estados visibles en la pantalla:** [conectado / reconectando / desconectado / sin datos recientes].

**Plan de contingencia:**

| Falla | Qué detecta el sistema y cómo | Qué hace | Cómo se recupera |
|---|---|---|---|
| Se pierde el enlace app–ESP32 | [..] | [actuador en estado seguro: cuál; aviso al usuario] | [reconecta sola; sincroniza lo guardado] |
| El ESP32 se apaga o reinicia | [..] | [..] | [..] |
| La app se cierra o se cae | [..] | [..] | [..] |
| Sensor entrega datos inválidos | [..] | [..] | [..] |
| [otra falla relevante para su proyecto] | | | |

**Estado seguro del actuador:** [cuál es y cuándo se aplica].

## 7. Almacenamiento temporal sin conexión

> Cubre 3.1.2.7 y 3.1.1.4. El ESP32 no tiene SD: guarda en su flash (NVS/Preferences o LittleFS).

**En la app (Room/SQLite):** [qué se guarda, cómo se marca lo no sincronizado, cuándo y cómo se sincroniza, cómo evitan duplicados y pérdidas, a qué almacenamiento externo se envía].

**En el ESP32 (flash):**

| Dato | Valor |
|---|---|
| Mecanismo | [NVS / LittleFS] |
| Tamaño de cada lectura | [n bytes] |
| Espacio asignado | [n KB] |
| Lecturas que caben | [n] |
| Qué pasa cuando se llena | [se sobrescribe la más antigua / se detiene el registro / ...] |
| Cómo se protege la flash del desgaste | [escritura por bloques cada n lecturas / buffer circular / ...] |
| Cómo se vacía al reconectar | [..] |

## 8. Consumo de energía

> Cubre 3.1.3.10. **No se pide medir**: se calcula con los datos de cada componente (datasheet) y se suma. Citen de dónde sacaron cada valor.

**Alimentación del prototipo:** [batería, powerbank, USB] — capacidad: [mAh] a [V].

| Componente | Estado | Corriente (mA) | Fuente del dato | % del tiempo en ese estado | Corriente promedio (mA) |
|---|---|---:|---|---:|---:|
| ESP32 | [activo con Bluetooth/WiFi] | [..] | [datasheet, página] | [..] | [..] |
| ESP32 | [reposo / deep sleep] | [..] | [..] | [..] | [..] |
| [Sensor 1] | [midiendo] | [..] | [..] | [..] | [..] |
| [Actuador 1] | [activo] | [..] | [..] | [..] | [..] |
| [LED, regulador, etc.] | [..] | [..] | [..] | [..] | [..] |
| **Total** | | | | | **[suma] mA** |

> Corriente promedio = corriente × porcentaje del tiempo / 100. El total es la suma de los promedios.

**Autonomía estimada** = capacidad de la batería (mAh) × 0,8 ÷ corriente promedio total (mA) = **[n horas]**. El 0,8 es un margen por pérdidas y descarga real.

**Consumo de la app en el móvil:** [qué hace la app que gasta batería (conexión activa, reintentos, pantalla encendida, sincronización) y qué decisiones tomaron para reducirlo].

**Decisiones para ahorrar energía:** [frecuencia de muestreo elegida y por qué, deep sleep, reintentos con espera creciente, etc.]

**Si el proyecto no va a batería:** [indíquenlo y expliquen por qué no aplica la autonomía].

## 9. Compatibilidad

> Cubre 3.1.4.14.

| | |
|---|---|
| `minSdk` | [n] — [por qué] |
| `targetSdk` | [n] |
| Arquitecturas / ABIs | [arm64-v8a, armeabi-v7a, ...] |

| Dispositivo | Android | Arquitectura | Resultado |
|---|---|---|---|
| [marca y modelo] | [versión] | [..] | [funciona / problema encontrado] |
| [marca y modelo] | [versión] | [..] | [..] |

## 10. Cómo compilar y ejecutar

**Firmware:** [IDE y versión, placa seleccionada, librerías con versión, cómo crear `secrets.h` a partir de `secrets.example.h`].

**App:** [versión de Android Studio, cómo compilar, dónde está el APK (sección Releases del repositorio)].

**Orden de arranque para la demostración:** [1. ..., 2. ...]

## 11. Qué no funcionó y qué mejoraríamos

> Declarar las limitaciones suma. Ocultarlas, no.

- [limitación 1]
- [limitación 2]

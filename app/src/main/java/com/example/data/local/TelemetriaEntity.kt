package com.example.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Entidad Room para almacenar lecturas de telemetría localmente sin conexión (Criterio 3.1.2.7).
 * El índice único sobre `dedupKey` impide duplicados cuando el ESP32 vacía su buffer Flash/NVS
 * o ante reentregas QoS 1 del broker MQTT.
 */
@Entity(
    tableName = "telemetria_lecturas",
    indices = [Index(value = ["dedupKey"], unique = true)]
)
data class TelemetriaEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val dedupKey: String,
    val temp: Double,
    val turb: Double,
    val st: String,
    val actuatorState: Boolean,
    val uTemp: Double,
    val uTurb: Double,
    val receivedAt: Long,
    val espSeq: Long = -1L,
    val isCachedFromEsp: Boolean = false
)

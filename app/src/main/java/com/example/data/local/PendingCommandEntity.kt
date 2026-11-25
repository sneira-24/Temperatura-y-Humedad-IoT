package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Cola persistente de comandos en SQLite/Room cuando la App pierde conectividad con el broker.
 * Al restablecerse la conexión MQTT, se sincroniza en orden FIFO sin duplicar ni perder órdenes (Criterio 3.1.2.7).
 */
@Entity(tableName = "comandos_pendientes")
data class PendingCommandEntity(
    @PrimaryKey
    val commandId: String,
    val cmdName: String,
    val topic: String,
    val payload: String,
    val createdAt: Long,
    val retryCount: Int = 0
)

package com.example.data.local

import com.example.model.LecturaHistorica
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Repositorio local sobre Room/SQLite (Criterio 3.1.2.7).
 * Gestiona almacenamiento persistente sin conexión, deduplicación por llave única
 * y cola FIFO de comandos pendientes para sincronización automática al reconectar.
 */
class TelemetriaRepository(private val dao: TelemetriaDao) {

    companion object {
        private const val MAX_STORED_READINGS = 500

        /**
         * Construye una clave determinística de deduplicación.
         * Si el ESP32 envía `bootId` + `seq`, garantiza unicidad exacta incluso cuando vacía
         * su memoria Flash NVS o ante reintentos QoS 1.
         */
        fun buildDedupKey(
            bootId: String,
            espSeq: Long,
            receivedAt: Long,
            temp: Double,
            turb: Double,
            st: String
        ): String {
            return if (bootId.isNotBlank() && espSeq >= 0L) {
                "esp_${bootId.trim()}_$espSeq"
            } else {
                "rx_${receivedAt}_${temp}_${turb}_${st.trim()}"
            }
        }
    }

    fun observeHistorial(limit: Int = 50): Flow<List<LecturaHistorica>> {
        return dao.observeRecentTelemetry(limit).map { entities ->
            entities.map { entity ->
                LecturaHistorica(
                    id = entity.id,
                    temp = entity.temp,
                    turb = entity.turb,
                    st = entity.st,
                    actuatorState = entity.actuatorState,
                    timestamp = entity.receivedAt,
                    isCachedFromEsp = entity.isCachedFromEsp
                )
            }
        }
    }

    fun observeLatestTelemetry(): Flow<TelemetriaEntity?> = dao.observeLatestTelemetry()

    fun observeTelemetryCount(): Flow<Int> = dao.observeTelemetryCount()

    fun observePendingCommandsCount(): Flow<Int> = dao.observePendingCommandsCount()

    /**
     * Inserta lectura ignorando duplicados mediante el índice único `dedupKey`.
     * Devuelve true si se insertó una nueva fila o false si era duplicado.
     */
    suspend fun saveTelemetryIfNew(
        bootId: String,
        espSeq: Long,
        temp: Double,
        turb: Double,
        st: String,
        actuatorState: Boolean,
        uTemp: Double,
        uTurb: Double,
        receivedAt: Long,
        isCachedFromEsp: Boolean
    ): Boolean {
        val dedupKey = buildDedupKey(
            bootId = bootId,
            espSeq = espSeq,
            receivedAt = receivedAt,
            temp = temp,
            turb = turb,
            st = st
        )
        val rowId = dao.insertTelemetry(
            TelemetriaEntity(
                dedupKey = dedupKey,
                temp = temp,
                turb = turb,
                st = st,
                actuatorState = actuatorState,
                uTemp = uTemp,
                uTurb = uTurb,
                receivedAt = receivedAt,
                espSeq = espSeq,
                isCachedFromEsp = isCachedFromEsp
            )
        )
        if (rowId != -1L) {
            dao.pruneOldTelemetry(MAX_STORED_READINGS)
            return true
        }
        return false
    }

    suspend fun clearHistorial() {
        dao.clearAllTelemetry()
    }

    suspend fun enqueuePendingCommand(command: PendingCommandEntity) {
        dao.insertPendingCommand(command)
    }

    suspend fun getPendingCommands(): List<PendingCommandEntity> = dao.getPendingCommands()

    suspend fun markCommandSynced(commandId: String) {
        dao.deletePendingCommand(commandId)
    }

    suspend fun incrementCommandRetry(commandId: String) {
        dao.incrementRetryCount(commandId)
    }
}

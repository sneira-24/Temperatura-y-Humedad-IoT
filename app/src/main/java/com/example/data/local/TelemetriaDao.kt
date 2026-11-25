package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface TelemetriaDao {

    @Query("SELECT * FROM telemetria_lecturas ORDER BY receivedAt DESC, id DESC LIMIT :limit")
    fun observeRecentTelemetry(limit: Int = 50): Flow<List<TelemetriaEntity>>

    @Query("SELECT * FROM telemetria_lecturas ORDER BY receivedAt DESC, id DESC LIMIT 1")
    fun observeLatestTelemetry(): Flow<TelemetriaEntity?>

    @Query("SELECT COUNT(*) FROM telemetria_lecturas")
    fun observeTelemetryCount(): Flow<Int>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertTelemetry(entity: TelemetriaEntity): Long

    @Query("DELETE FROM telemetria_lecturas WHERE id NOT IN (SELECT id FROM telemetria_lecturas ORDER BY receivedAt DESC, id DESC LIMIT :keepLimit)")
    suspend fun pruneOldTelemetry(keepLimit: Int = 500)

    @Query("DELETE FROM telemetria_lecturas")
    suspend fun clearAllTelemetry()

    // --- Cola de comandos pendientes para sincronización automática ---

    @Query("SELECT COUNT(*) FROM comandos_pendientes")
    fun observePendingCommandsCount(): Flow<Int>

    @Query("SELECT * FROM comandos_pendientes ORDER BY createdAt ASC")
    suspend fun getPendingCommands(): List<PendingCommandEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertPendingCommand(command: PendingCommandEntity): Long

    @Query("DELETE FROM comandos_pendientes WHERE commandId = :commandId")
    suspend fun deletePendingCommand(commandId: String)

    @Query("UPDATE comandos_pendientes SET retryCount = retryCount + 1 WHERE commandId = :commandId")
    suspend fun incrementRetryCount(commandId: String)
}

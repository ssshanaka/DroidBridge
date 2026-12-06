package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface DroidBridgeDao {

    @Query("SELECT * FROM paired_ides WHERE isRevoked = 0 ORDER BY lastConnectedAt DESC")
    fun observeActivePairedIdes(): Flow<List<PairedIdeEntity>>

    @Query("SELECT * FROM paired_ides ORDER BY lastConnectedAt DESC")
    fun observeAllPairedIdes(): Flow<List<PairedIdeEntity>>

    @Query("SELECT * FROM paired_ides WHERE authToken = :token AND isRevoked = 0 LIMIT 1")
    suspend fun findByToken(token: String): PairedIdeEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPairedIde(entity: PairedIdeEntity): Long

    @Query("UPDATE paired_ides SET lastLatencyMs = :latencyMs, lastConnectedAt = :timestamp WHERE id = :id")
    suspend fun updateLatency(id: Long, latencyMs: Long, timestamp: Long = System.currentTimeMillis())

    @Query("UPDATE paired_ides SET isRevoked = 1 WHERE id = :id")
    suspend fun revokeIde(id: Long)

    @Query("DELETE FROM paired_ides WHERE id = :id")
    suspend fun deleteIde(id: Long)

    @Query("SELECT * FROM deployment_records ORDER BY deployedAt DESC LIMIT 30")
    fun observeDeployments(): Flow<List<DeploymentRecordEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertDeployment(record: DeploymentRecordEntity): Long

    @Query("UPDATE deployment_records SET status = :status, statusMessage = :message WHERE id = :id")
    suspend fun updateDeploymentStatus(id: Long, status: String, message: String)

    @Query("SELECT * FROM buffered_logs ORDER BY timestampMs DESC LIMIT :limit")
    fun observeLogs(limit: Int = 500): Flow<List<BufferedLogEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLog(log: BufferedLogEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLogs(logs: List<BufferedLogEntity>)

    @Query("DELETE FROM buffered_logs WHERE id NOT IN (SELECT id FROM buffered_logs ORDER BY timestampMs DESC LIMIT :keepCount)")
    suspend fun trimLogs(keepCount: Int)

    @Query("DELETE FROM buffered_logs")
    suspend fun clearAllLogs()
}

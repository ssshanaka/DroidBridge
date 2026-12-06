package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "paired_ides")
data class PairedIdeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val ideName: String,
    val ideType: String,
    val endpointUrl: String,
    val connectionMode: String,
    val authToken: String,
    val lastLatencyMs: Long = 0,
    val lastConnectedAt: Long = System.currentTimeMillis(),
    val isRevoked: Boolean = false
)

@Entity(tableName = "deployment_records")
data class DeploymentRecordEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val packageName: String,
    val appName: String,
    val versionName: String,
    val sizeBytes: Long,
    val splitCount: Int = 1,
    val isUpdate: Boolean = false,
    val status: String,
    val statusMessage: String = "",
    val deployedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "buffered_logs")
data class BufferedLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestampMs: Long,
    val channel: String,
    val level: String,
    val tag: String,
    val processName: String,
    val message: String,
    val metadataJson: String? = null,
    val isDelivered: Boolean = false
)

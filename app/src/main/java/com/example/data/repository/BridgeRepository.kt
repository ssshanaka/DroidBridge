package com.example.data.repository

import com.example.data.local.BufferedLogEntity
import com.example.data.local.DeploymentRecordEntity
import com.example.data.local.DroidBridgeDao
import com.example.data.local.PairedIdeEntity
import com.example.data.preferences.BridgeSettings
import com.example.data.preferences.BridgeSettingsStore
import com.example.data.preferences.TargetFrameworkPreset
import com.example.data.preferences.ThemeMode
import com.example.protocol.LogChannel
import com.example.protocol.LogLevel
import com.example.protocol.UnifiedLogEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.security.SecureRandom
import java.util.UUID

data class PairingCodeState(
    val code: String,
    val expiresAtMs: Long
)

class BridgeRepository(
    private val dao: DroidBridgeDao,
    private val settingsStore: BridgeSettingsStore
) {
    private val random = SecureRandom()

    val settings: Flow<BridgeSettings> = settingsStore.settingsFlow
    val activePairedIdes: Flow<List<PairedIdeEntity>> = dao.observeActivePairedIdes()
    val allPairedIdes: Flow<List<PairedIdeEntity>> = dao.observeAllPairedIdes()
    val deployments: Flow<List<DeploymentRecordEntity>> = dao.observeDeployments()
    val persistedLogs: Flow<List<UnifiedLogEvent>> = dao.observeLogs(500).map { list ->
        list.map { entity ->
            UnifiedLogEvent(
                id = entity.id,
                timestampMs = entity.timestampMs,
                channel = runCatching { LogChannel.valueOf(entity.channel) }.getOrDefault(LogChannel.LOGCAT),
                level = LogLevel.fromCode(entity.level),
                tag = entity.tag,
                processName = entity.processName,
                message = entity.message,
                metadataJson = entity.metadataJson
            )
        }
    }

    private val _pairingCode = MutableStateFlow(generateNewPairingState())
    val pairingCode: StateFlow<PairingCodeState> = _pairingCode.asStateFlow()

    fun rotatePairingCode(): PairingCodeState {
        val next = generateNewPairingState()
        _pairingCode.value = next
        return next
    }

    private fun generateNewPairingState(): PairingCodeState {
        val digits = (100000 + random.nextInt(900000)).toString()
        return PairingCodeState(
            code = digits,
            expiresAtMs = System.currentTimeMillis() + 5 * 60 * 1000L
        )
    }

    suspend fun verifyOrPairToken(
        pairingCodeInput: String?,
        tokenInput: String?,
        ideName: String,
        ideType: String,
        endpoint: String,
        mode: String
    ): PairedIdeEntity? {
        if (!tokenInput.isNullOrBlank()) {
            val existing = dao.findByToken(tokenInput.trim())
            if (existing != null && !existing.isRevoked) {
                dao.updateLatency(existing.id, existing.lastLatencyMs, System.currentTimeMillis())
                return existing
            }
        }
        val currentCode = _pairingCode.value
        val normalizedInput = pairingCodeInput?.replace("-", "")?.trim()
        if (normalizedInput != null &&
            normalizedInput == currentCode.code &&
            System.currentTimeMillis() <= currentCode.expiresAtMs
        ) {
            val newToken = "db_${UUID.randomUUID().toString().replace("-", "")}"
            val entity = PairedIdeEntity(
                ideName = ideName.ifBlank { "IDE Agent" },
                ideType = ideType,
                endpointUrl = endpoint,
                connectionMode = mode,
                authToken = newToken,
                lastConnectedAt = System.currentTimeMillis()
            )
            val id = dao.upsertPairedIde(entity)
            rotatePairingCode()
            return entity.copy(id = id)
        }
        return null
    }

    suspend fun saveOutboundPairing(
        ideName: String,
        ideType: String,
        endpointUrl: String,
        mode: String,
        authToken: String,
        latencyMs: Long
    ): PairedIdeEntity {
        val entity = PairedIdeEntity(
            ideName = ideName,
            ideType = ideType,
            endpointUrl = endpointUrl,
            connectionMode = mode,
            authToken = authToken,
            lastLatencyMs = latencyMs,
            lastConnectedAt = System.currentTimeMillis()
        )
        val id = dao.upsertPairedIde(entity)
        return entity.copy(id = id)
    }

    suspend fun updateSessionLatency(token: String, latencyMs: Long) {
        val existing = dao.findByToken(token) ?: return
        dao.updateLatency(existing.id, latencyMs, System.currentTimeMillis())
    }

    suspend fun revokeIde(id: Long) = dao.revokeIde(id)

    suspend fun deleteIde(id: Long) = dao.deleteIde(id)

    suspend fun recordDeployment(record: DeploymentRecordEntity): Long =
        dao.insertDeployment(record)

    suspend fun updateDeploymentStatus(id: Long, status: String, message: String) =
        dao.updateDeploymentStatus(id, status, message)

    suspend fun persistLogIfEnabled(event: UnifiedLogEvent, isDelivered: Boolean) {
        val current = settingsStore.settingsFlow.first()
        if (!current.persistLogsToDatabase) return
        dao.insertLog(
            BufferedLogEntity(
                timestampMs = event.timestampMs,
                channel = event.channel.name,
                level = event.level.code,
                tag = event.tag,
                processName = event.processName,
                message = event.message,
                metadataJson = event.metadataJson,
                isDelivered = isDelivered
            )
        )
        dao.trimLogs(current.maxLogBufferSize)
    }

    suspend fun clearPersistedLogs() = dao.clearAllLogs()

    suspend fun updatePorts(wsPort: Int, httpMcpPort: Int) = settingsStore.updatePorts(wsPort, httpMcpPort)
    suspend fun setTlsEnabled(enabled: Boolean) = settingsStore.setTlsEnabled(enabled)
    suspend fun setTrustUsbLoopback(enabled: Boolean) = settingsStore.setTrustUsbLoopback(enabled)
    suspend fun setAutoStartBridge(enabled: Boolean) = settingsStore.setAutoStartBridge(enabled)
    suspend fun setAutoLaunchAfterInstall(enabled: Boolean) = settingsStore.setAutoLaunchAfterInstall(enabled)
    suspend fun setPersistLogsToDatabase(enabled: Boolean) = settingsStore.setPersistLogsToDatabase(enabled)
    suspend fun setMaxLogBufferSize(size: Int) = settingsStore.setMaxLogBufferSize(size)
    suspend fun setBackendDebugUrl(url: String) = settingsStore.setBackendDebugUrl(url)
    suspend fun setLastManualEndpoint(url: String) = settingsStore.setLastManualEndpoint(url)
    suspend fun setThemeMode(mode: ThemeMode) = settingsStore.setThemeMode(mode)
    suspend fun setDynamicColor(enabled: Boolean) = settingsStore.setDynamicColor(enabled)
    suspend fun setHasCompletedTour(completed: Boolean) = settingsStore.setHasCompletedTour(completed)
    suspend fun setFrameworkPreset(preset: TargetFrameworkPreset) = settingsStore.setFrameworkPreset(preset)
    suspend fun setMonitoredTargetPackage(packageName: String) = settingsStore.setMonitoredTargetPackage(packageName)
}

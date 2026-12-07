package com.example.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.bridgeDataStore: DataStore<Preferences> by preferencesDataStore(name = "droidbridge_settings")

enum class ThemeMode {
    LIGHT, DARK, SYSTEM
}

enum class TargetFrameworkPreset(
    val displayName: String,
    val shortLabel: String,
    val logFilterTags: List<String>
) {
    KOTLIN(
        displayName = "Kotlin / Compose",
        shortLabel = "Kotlin",
        logFilterTags = listOf("AndroidRuntime", "System.err", "ActivityManager", "PerfMonitor", "UncaughtException")
    ),
    REACT_NATIVE(
        displayName = "React Native",
        shortLabel = "React Native",
        logFilterTags = listOf("ReactNativeJS", "ReactNative", "Metro", "SoLoader", "OkHttp", "AndroidRuntime")
    ),
    FLUTTER(
        displayName = "Flutter",
        shortLabel = "Flutter",
        logFilterTags = listOf("flutter", "DartVM", "FlutterJNI", "FlutterActivity", "AndroidRuntime")
    ),
    ALL(
        displayName = "All Android",
        shortLabel = "All",
        logFilterTags = emptyList()
    )
}

data class BridgeSettings(
    val wsPort: Int = 8765,
    val httpMcpPort: Int = 8766,
    val tlsEnabled: Boolean = false,
    val trustUsbLoopback: Boolean = true,
    val autoStartBridge: Boolean = true,
    val autoLaunchAfterInstall: Boolean = true,
    val requireManualInstallConfirmation: Boolean = true,
    val persistLogsToDatabase: Boolean = false,
    val maxLogBufferSize: Int = 1000,
    val backendDebugUrl: String = "",
    val lastManualEndpoint: String = "",
    val themeMode: ThemeMode = ThemeMode.LIGHT,
    val dynamicColor: Boolean = false,
    val hasCompletedTour: Boolean = false,
    val frameworkPreset: TargetFrameworkPreset = TargetFrameworkPreset.KOTLIN,
    val monitoredTargetPackage: String = ""
)

class BridgeSettingsStore(private val context: Context) {

    private object Keys {
        val WS_PORT = intPreferencesKey("ws_port")
        val HTTP_MCP_PORT = intPreferencesKey("http_mcp_port")
        val TLS_ENABLED = booleanPreferencesKey("tls_enabled")
        val TRUST_USB_LOOPBACK = booleanPreferencesKey("trust_usb_loopback")
        val AUTO_START_BRIDGE = booleanPreferencesKey("auto_start_bridge")
        val AUTO_LAUNCH_AFTER_INSTALL = booleanPreferencesKey("auto_launch_after_install")
        val PERSIST_LOGS_TO_DB = booleanPreferencesKey("persist_logs_to_db")
        val MAX_LOG_BUFFER_SIZE = intPreferencesKey("max_log_buffer_size")
        val BACKEND_DEBUG_URL = stringPreferencesKey("backend_debug_url")
        val LAST_MANUAL_ENDPOINT = stringPreferencesKey("last_manual_endpoint")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        val HAS_COMPLETED_TOUR = booleanPreferencesKey("has_completed_tour")
        val FRAMEWORK_PRESET = stringPreferencesKey("framework_preset")
        val MONITORED_TARGET_PACKAGE = stringPreferencesKey("monitored_target_package")
    }

    val settingsFlow: Flow<BridgeSettings> = context.bridgeDataStore.data.map { prefs ->
        val themeStr = prefs[Keys.THEME_MODE] ?: ThemeMode.LIGHT.name
        val parsedTheme = runCatching { ThemeMode.valueOf(themeStr) }.getOrDefault(ThemeMode.LIGHT)
        val presetStr = prefs[Keys.FRAMEWORK_PRESET] ?: TargetFrameworkPreset.KOTLIN.name
        val parsedPreset = runCatching { TargetFrameworkPreset.valueOf(presetStr) }
            .getOrDefault(TargetFrameworkPreset.KOTLIN)
        BridgeSettings(
            wsPort = prefs[Keys.WS_PORT] ?: 8765,
            httpMcpPort = prefs[Keys.HTTP_MCP_PORT] ?: 8766,
            tlsEnabled = prefs[Keys.TLS_ENABLED] ?: false,
            trustUsbLoopback = prefs[Keys.TRUST_USB_LOOPBACK] ?: true,
            autoStartBridge = prefs[Keys.AUTO_START_BRIDGE] ?: true,
            autoLaunchAfterInstall = prefs[Keys.AUTO_LAUNCH_AFTER_INSTALL] ?: true,
            requireManualInstallConfirmation = true,
            persistLogsToDatabase = prefs[Keys.PERSIST_LOGS_TO_DB] ?: false,
            maxLogBufferSize = prefs[Keys.MAX_LOG_BUFFER_SIZE] ?: 1000,
            backendDebugUrl = prefs[Keys.BACKEND_DEBUG_URL] ?: "",
            lastManualEndpoint = prefs[Keys.LAST_MANUAL_ENDPOINT] ?: "",
            themeMode = parsedTheme,
            dynamicColor = prefs[Keys.DYNAMIC_COLOR] ?: false,
            hasCompletedTour = prefs[Keys.HAS_COMPLETED_TOUR] ?: false,
            frameworkPreset = parsedPreset,
            monitoredTargetPackage = prefs[Keys.MONITORED_TARGET_PACKAGE] ?: ""
        )
    }

    suspend fun updatePorts(wsPort: Int, httpMcpPort: Int) {
        context.bridgeDataStore.edit { prefs ->
            prefs[Keys.WS_PORT] = wsPort.coerceIn(1024, 65535)
            prefs[Keys.HTTP_MCP_PORT] = httpMcpPort.coerceIn(1024, 65535)
        }
    }

    suspend fun setTlsEnabled(enabled: Boolean) {
        context.bridgeDataStore.edit { it[Keys.TLS_ENABLED] = enabled }
    }

    suspend fun setTrustUsbLoopback(enabled: Boolean) {
        context.bridgeDataStore.edit { it[Keys.TRUST_USB_LOOPBACK] = enabled }
    }

    suspend fun setAutoStartBridge(enabled: Boolean) {
        context.bridgeDataStore.edit { it[Keys.AUTO_START_BRIDGE] = enabled }
    }

    suspend fun setAutoLaunchAfterInstall(enabled: Boolean) {
        context.bridgeDataStore.edit { it[Keys.AUTO_LAUNCH_AFTER_INSTALL] = enabled }
    }

    suspend fun setPersistLogsToDatabase(enabled: Boolean) {
        context.bridgeDataStore.edit { it[Keys.PERSIST_LOGS_TO_DB] = enabled }
    }

    suspend fun setMaxLogBufferSize(size: Int) {
        context.bridgeDataStore.edit { it[Keys.MAX_LOG_BUFFER_SIZE] = size.coerceIn(200, 5000) }
    }

    suspend fun setBackendDebugUrl(url: String) {
        context.bridgeDataStore.edit { it[Keys.BACKEND_DEBUG_URL] = url.trim() }
    }

    suspend fun setLastManualEndpoint(url: String) {
        context.bridgeDataStore.edit { it[Keys.LAST_MANUAL_ENDPOINT] = url.trim() }
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.bridgeDataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setDynamicColor(enabled: Boolean) {
        context.bridgeDataStore.edit { it[Keys.DYNAMIC_COLOR] = enabled }
    }

    suspend fun setHasCompletedTour(completed: Boolean) {
        context.bridgeDataStore.edit { it[Keys.HAS_COMPLETED_TOUR] = completed }
    }

    suspend fun setFrameworkPreset(preset: TargetFrameworkPreset) {
        context.bridgeDataStore.edit { it[Keys.FRAMEWORK_PRESET] = preset.name }
    }

    suspend fun setMonitoredTargetPackage(packageName: String) {
        context.bridgeDataStore.edit { it[Keys.MONITORED_TARGET_PACKAGE] = packageName.trim() }
    }
}

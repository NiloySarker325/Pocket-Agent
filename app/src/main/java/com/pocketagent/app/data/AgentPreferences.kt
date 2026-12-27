package com.pocketagent.app.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.pocketagent.app.agent.AgentLogEntry
import com.pocketagent.app.ai.ModelProvider
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

private val Context.settingsDataStore by preferencesDataStore(name = "pocket_agent_settings")

data class AgentSettings(
    val activeProvider: ModelProvider = ModelProvider.LOCAL,
    val ttsEnabled: Boolean = true,
    val scrubPiiForCloud: Boolean = true,
    val cloudFallbackEnabled: Boolean = true,
    val preferOfflineSpeech: Boolean = true,
    val preferGpuForLocalModel: Boolean = true,
    val requireSensitiveApproval: Boolean = true,
    val bubbleAlpha: Float = 0.85f,
    val localModelFileName: String = "",
    val geminiModelName: String = "gemini-3.5-flash-lite",
    val openAiModelName: String = "gpt-4o-mini",
)

/** Persists user preferences (provider, voice, privacy, and active model) in DataStore. */
class AgentPreferences(private val context: Context) {

    private object Keys {
        val ACTIVE_PROVIDER = stringPreferencesKey("active_provider")
        val TTS_ENABLED = booleanPreferencesKey("tts_enabled")
        val SCRUB_PII = booleanPreferencesKey("scrub_pii_for_cloud")
        val CLOUD_FALLBACK = booleanPreferencesKey("cloud_fallback_enabled")
        val PREFER_OFFLINE_SPEECH = booleanPreferencesKey("prefer_offline_speech")
        val PREFER_GPU = booleanPreferencesKey("prefer_gpu_local_model")
        val REQUIRE_SENSITIVE_APPROVAL = booleanPreferencesKey("require_sensitive_approval")
        val BUBBLE_ALPHA = floatPreferencesKey("bubble_alpha")
        val LOCAL_MODEL_FILE = stringPreferencesKey("local_model_file_name")
        val GEMINI_MODEL = stringPreferencesKey("gemini_model_name")
        val OPENAI_MODEL = stringPreferencesKey("openai_model_name")
    }

    val settingsFlow: Flow<AgentSettings> = context.settingsDataStore.data.map { prefs ->
        val provider = prefs[Keys.ACTIVE_PROVIDER]
            ?.let { runCatching { ModelProvider.valueOf(it) }.getOrNull() }
            ?: ModelProvider.LOCAL
        AgentSettings(
            activeProvider = provider,
            ttsEnabled = prefs[Keys.TTS_ENABLED] ?: true,
            scrubPiiForCloud = prefs[Keys.SCRUB_PII] ?: true,
            cloudFallbackEnabled = prefs[Keys.CLOUD_FALLBACK] ?: true,
            preferOfflineSpeech = prefs[Keys.PREFER_OFFLINE_SPEECH] ?: true,
            preferGpuForLocalModel = prefs[Keys.PREFER_GPU] ?: true,
            requireSensitiveApproval = prefs[Keys.REQUIRE_SENSITIVE_APPROVAL] ?: true,
            bubbleAlpha = (prefs[Keys.BUBBLE_ALPHA] ?: 0.85f).coerceIn(0.25f, 1.0f),
            localModelFileName = prefs[Keys.LOCAL_MODEL_FILE].orEmpty(),
            geminiModelName = prefs[Keys.GEMINI_MODEL]?.takeIf { it.isNotBlank() } ?: "gemini-3.5-flash-lite",
            openAiModelName = prefs[Keys.OPENAI_MODEL]?.takeIf { it.isNotBlank() } ?: "gpt-4o-mini",
        )
    }

    suspend fun getSettings(): AgentSettings = settingsFlow.first()

    suspend fun setActiveProvider(provider: ModelProvider) {
        context.settingsDataStore.edit { it[Keys.ACTIVE_PROVIDER] = provider.name }
    }

    suspend fun setTtsEnabled(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.TTS_ENABLED] = enabled }
    }

    suspend fun setScrubPii(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.SCRUB_PII] = enabled }
    }

    suspend fun setCloudFallback(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.CLOUD_FALLBACK] = enabled }
    }

    suspend fun setPreferOfflineSpeech(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.PREFER_OFFLINE_SPEECH] = enabled }
    }

    suspend fun setPreferGpu(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.PREFER_GPU] = enabled }
    }

    suspend fun setRequireSensitiveApproval(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.REQUIRE_SENSITIVE_APPROVAL] = enabled }
    }

    suspend fun setBubbleAlpha(alpha: Float) {
        context.settingsDataStore.edit { it[Keys.BUBBLE_ALPHA] = alpha.coerceIn(0.25f, 1.0f) }
    }

    suspend fun setLocalModelFileName(fileName: String) {
        context.settingsDataStore.edit { it[Keys.LOCAL_MODEL_FILE] = fileName }
    }
}

/**
 * Process-wide reactive telemetry and command log (no Context or Service references).
 */
object AgentRuntimeState {
    private const val MAX_LOGS = 200

    private val _serviceConnected = MutableStateFlow(false)
    val serviceConnected: StateFlow<Boolean> = _serviceConnected.asStateFlow()

    private val _notificationListenerConnected = MutableStateFlow(false)
    val notificationListenerConnected: StateFlow<Boolean> = _notificationListenerConnected.asStateFlow()

    private val _lastStatus = MutableStateFlow("Ready")
    val lastStatus: StateFlow<String> = _lastStatus.asStateFlow()

    private val _logs = MutableStateFlow<List<AgentLogEntry>>(emptyList())
    val logs: StateFlow<List<AgentLogEntry>> = _logs.asStateFlow()

    private val _memoryVersion = MutableStateFlow(0)
    val memoryVersion: StateFlow<Int> = _memoryVersion.asStateFlow()

    fun setServiceConnected(connected: Boolean) {
        _serviceConnected.value = connected
    }

    fun setNotificationListenerConnected(connected: Boolean) {
        _notificationListenerConnected.value = connected
    }

    fun setStatus(status: String) {
        _lastStatus.value = status
    }

    fun recordLog(source: String, command: String, result: String, isError: Boolean = false) {
        val entry = AgentLogEntry(
            source = source,
            command = command.take(240),
            result = result.take(2000),
            isError = isError,
        )
        _logs.update { current -> (listOf(entry) + current).take(MAX_LOGS) }
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }

    fun notifyMemoryChanged() {
        _memoryVersion.update { it + 1 }
    }
}

package com.pocketagent.app.ai

import android.graphics.Bitmap
import com.pocketagent.app.agent.BrainResult
import com.pocketagent.app.data.AgentPreferences
import com.pocketagent.app.security.PiiScrubber
import com.pocketagent.app.security.SecretVault

enum class ModelProvider { LOCAL, GEMINI, OPENAI }

/**
 * Routes prompts to the selected provider (local LiteRT-LM, Gemini, or OpenAI)
 * and handles optional PII redaction and cloud fallback.
 */
class AgentBrainRouter(
    private val localEngine: LocalLiteRtEngine,
    private val cloud: CloudRestClients,
    private val vault: SecretVault,
    private val preferences: AgentPreferences,
) {
    @Volatile var activeProvider: ModelProvider = ModelProvider.LOCAL

    suspend fun generateResult(
        systemPrompt: String,
        userPrompt: String,
        screenshot: Bitmap? = null,
    ): BrainResult {
        val settings = preferences.getSettings()
        val provider = settings.activeProvider
        activeProvider = provider

        return when (provider) {
            ModelProvider.LOCAL -> handleLocal(
                systemPrompt = systemPrompt,
                userPrompt = userPrompt,
                screenshot = screenshot,
                preferredModelName = settings.localModelFileName,
                preferGpu = settings.preferGpuForLocalModel,
                scrubPii = settings.scrubPiiForCloud,
                allowCloudFallback = settings.cloudFallbackEnabled,
                geminiModel = settings.geminiModelName,
                openAiModel = settings.openAiModelName,
            )

            ModelProvider.GEMINI -> {
                localEngine.unload()
                callGemini(
                    systemPrompt = systemPrompt,
                    userPrompt = userPrompt,
                    screenshot = screenshot,
                    scrubPii = settings.scrubPiiForCloud,
                    model = settings.geminiModelName,
                )
            }

            ModelProvider.OPENAI -> {
                localEngine.unload()
                callOpenAi(
                    systemPrompt = systemPrompt,
                    userPrompt = userPrompt,
                    screenshot = screenshot,
                    scrubPii = settings.scrubPiiForCloud,
                    model = settings.openAiModelName,
                )
            }
        }
    }

    suspend fun generate(
        systemPrompt: String,
        userPrompt: String,
        screenshot: Bitmap? = null,
    ): String = when (val res = generateResult(systemPrompt, userPrompt, screenshot)) {
        is BrainResult.Success -> res.text
        is BrainResult.Error -> res.message
    }

    private suspend fun handleLocal(
        systemPrompt: String,
        userPrompt: String,
        screenshot: Bitmap?,
        preferredModelName: String,
        preferGpu: Boolean,
        scrubPii: Boolean,
        allowCloudFallback: Boolean,
        geminiModel: String,
        openAiModel: String,
    ): BrainResult {
        // Vision screenshot tasks require a multimodal cloud model unless local vision is added
        if (screenshot == null && localEngine.isModelAvailable(preferredModelName)) {
            val sb = StringBuilder()
            val localAttempt = runCatching {
                localEngine.streamPrompt(
                    systemPrompt = systemPrompt,
                    userPrompt = userPrompt,
                    preferredModelName = preferredModelName,
                    preferGpu = preferGpu,
                ).collect { sb.append(it) }
            }
            if (localAttempt.isSuccess && sb.isNotBlank()) {
                return BrainResult.Success(sb.toString().trim(), "LOCAL")
            }
            val errMsg = localAttempt.exceptionOrNull()?.message ?: localEngine.lastError ?: "Local generation failed"
            if (!allowCloudFallback) {
                return BrainResult.Error("Local AI error: $errMsg", "LOCAL")
            }
            // Attempt cloud fallback if user enabled it and configured a key
            tryCloudFallback(systemPrompt, userPrompt, screenshot, scrubPii, geminiModel, openAiModel)?.let {
                return it
            }
            return BrainResult.Error("Local AI error: $errMsg", "LOCAL")
        }

        if (allowCloudFallback) {
            tryCloudFallback(systemPrompt, userPrompt, screenshot, scrubPii, geminiModel, openAiModel)?.let {
                return it
            }
        }

        val message = if (screenshot != null) {
            "Visual Scan needs a Gemini or OpenAI API key in Nexus Settings (local text models cannot inspect screenshots)."
        } else {
            "No local .litertlm model loaded yet. Built-in offline commands still work (e.g., \"open settings\", \"take a photo\", \"remember ...\", \"latest otp\", \"scroll down\"). Import a .litertlm model or add a Gemini/OpenAI key in Nexus Dashboard for full AI chat."
        }
        return BrainResult.Error(message, "LOCAL")
    }

    private suspend fun tryCloudFallback(
        systemPrompt: String,
        userPrompt: String,
        screenshot: Bitmap?,
        scrubPii: Boolean,
        geminiModel: String,
        openAiModel: String,
    ): BrainResult? {
        if (!vault.getSecret(SecretVault.KEY_GEMINI).isNullOrBlank()) {
            return callGemini(systemPrompt, userPrompt, screenshot, scrubPii, geminiModel)
        }
        if (!vault.getSecret(SecretVault.KEY_OPENAI).isNullOrBlank()) {
            return callOpenAi(systemPrompt, userPrompt, screenshot, scrubPii, openAiModel)
        }
        return null
    }

    private suspend fun callGemini(
        systemPrompt: String,
        userPrompt: String,
        screenshot: Bitmap?,
        scrubPii: Boolean,
        model: String,
    ): BrainResult {
        val key = vault.getSecret(SecretVault.KEY_GEMINI)
            ?: return BrainResult.Error("Set a Gemini API key in Nexus Settings first.", "GEMINI")
        val payload = if (scrubPii) PiiScrubber.redact(userPrompt) else null
        return runCatching {
            val raw = cloud.askGemini(key, systemPrompt, payload?.sanitizedText ?: userPrompt, screenshot, model)
            BrainResult.Success(payload?.restore(raw) ?: raw, "GEMINI")
        }.getOrElse { err ->
            BrainResult.Error("Gemini error: ${err.message ?: "Request failed"}", "GEMINI")
        }
    }

    private suspend fun callOpenAi(
        systemPrompt: String,
        userPrompt: String,
        screenshot: Bitmap?,
        scrubPii: Boolean,
        model: String,
    ): BrainResult {
        val key = vault.getSecret(SecretVault.KEY_OPENAI)
            ?: return BrainResult.Error("Set an OpenAI API key in Nexus Settings first.", "OPENAI")
        val payload = if (scrubPii) PiiScrubber.redact(userPrompt) else null
        return runCatching {
            val raw = cloud.askOpenAi(key, systemPrompt, payload?.sanitizedText ?: userPrompt, screenshot, model)
            BrainResult.Success(payload?.restore(raw) ?: raw, "OPENAI")
        }.getOrElse { err ->
            BrainResult.Error("OpenAI error: ${err.message ?: "Request failed"}", "OPENAI")
        }
    }
}

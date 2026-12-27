package com.pocketagent.app.agent

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

enum class RiskTier {
    TIER_0_READ_ONLY,     // Auto-run silently
    TIER_1_REVERSIBLE,    // Auto-run + brief status feedback
    TIER_2_REQUIRES_OK,   // Hard pause -> Approve / Cancel card in overlay
}

@Serializable
data class AgentToolCall(
    val tool: String,
    val args: Map<String, String> = emptyMap(),
)

data class PendingApproval(
    val call: AgentToolCall,
    val summary: String,
    val onApprove: suspend () -> String,
    val onDeny: () -> Unit,
)

data class AgentLogEntry(
    val id: Long = System.nanoTime(),
    val timestamp: Long = System.currentTimeMillis(),
    val source: String,
    val command: String,
    val result: String,
    val isError: Boolean = false,
)

enum class VoiceState {
    IDLE,
    LISTENING,
    PROCESSING,
    ERROR,
}

sealed interface BrainResult {
    data class Success(val text: String, val providerUsed: String) : BrainResult
    data class Error(val message: String, val providerAttempted: String) : BrainResult
}

/**
 * Extracts an [AgentToolCall] JSON object from model output, handling plain JSON,
 * fenced code blocks, or JSON wrapped in short text.
 */
object ToolCallParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val fenceRegex = Regex("""```(?:json)?\s*(\{[\s\S]*?\})\s*```""", RegexOption.IGNORE_CASE)

    fun extract(raw: String): AgentToolCall? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null

        // 1. Try fenced JSON code block first
        fenceRegex.find(trimmed)?.groupValues?.getOrNull(1)?.let { block ->
            parseJsonObject(block)?.let { return it }
        }

        // 2. Try direct object if the response starts with '{'
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            parseJsonObject(trimmed)?.let { return it }
        }

        // 3. Scan balanced JSON object candidates containing "tool"
        var start = trimmed.indexOf('{')
        while (start != -1) {
            var depth = 0
            var inString = false
            var escaped = false
            for (i in start until trimmed.length) {
                val c = trimmed[i]
                if (escaped) {
                    escaped = false
                    continue
                }
                if (c == '\\' && inString) {
                    escaped = true
                    continue
                }
                if (c == '"') {
                    inString = !inString
                    continue
                }
                if (!inString) {
                    if (c == '{') depth++
                    else if (c == '}') {
                        depth--
                        if (depth == 0) {
                            val candidate = trimmed.substring(start, i + 1)
                            if (candidate.contains("\"tool\"")) {
                                parseJsonObject(candidate)?.let { return it }
                            }
                            break
                        }
                    }
                }
            }
            start = trimmed.indexOf('{', start + 1)
        }

        return null
    }

    private fun parseJsonObject(candidate: String): AgentToolCall? {
        return runCatching {
            val obj = json.parseToJsonElement(candidate).jsonObject
            val toolName = obj["tool"]?.jsonPrimitive?.content?.trim().orEmpty()
            if (toolName.isBlank()) return null

            val argsElement = obj["args"]
            val argsMap = if (argsElement is JsonObject) {
                argsElement.entries.associate { (k, v) ->
                    k to (runCatching { v.jsonPrimitive.content }.getOrElse { v.toString() })
                }
            } else {
                emptyMap()
            }
            AgentToolCall(tool = toolName, args = argsMap)
        }.getOrNull()
    }
}

package com.pocketagent.app.ai

import android.graphics.Bitmap
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

/** Minimal OkHttp REST client for optional Gemini and OpenAI cloud requests. */
class CloudRestClients {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true }
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    suspend fun askGemini(
        apiKey: String,
        systemPrompt: String,
        userPrompt: String,
        screenshot: Bitmap? = null,
        model: String = "gemini-3.5-flash-lite",
    ): String = withContext(Dispatchers.IO) {
        val parts = buildJsonArray {
            add(buildJsonObject { put("text", userPrompt) })
            screenshot?.let { bmp ->
                add(
                    buildJsonObject {
                        putJsonObject("inline_data") {
                            put("mime_type", "image/jpeg")
                            put("data", bitmapToBase64(bmp))
                        }
                    },
                )
            }
        }

        val body = buildJsonObject {
            putJsonObject("system_instruction") {
                putJsonArray("parts") { add(buildJsonObject { put("text", systemPrompt) }) }
            }
            putJsonArray("contents") {
                add(
                    buildJsonObject {
                        put("role", "user")
                        put("parts", parts)
                    },
                )
            }
        }.toString()

        val req = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
            .addHeader("x-goog-api-key", apiKey.trim())
            .post(body.toRequestBody(jsonMedia))
            .build()

        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("Gemini HTTP ${resp.code}: ${extractApiError(raw)}")
            }
            val root = json.parseToJsonElement(raw).jsonObject
            val candidateText = root["candidates"]?.jsonArray?.firstOrNull()
                ?.jsonObject?.get("content")?.jsonObject?.get("parts")?.jsonArray
                ?.mapNotNull { it.jsonObject["text"]?.jsonPrimitive?.content }
                ?.joinToString("")
                ?.trim()
            candidateText?.takeIf { it.isNotEmpty() } ?: "No response from Gemini."
        }
    }

    suspend fun askOpenAi(
        apiKey: String,
        systemPrompt: String,
        userPrompt: String,
        screenshot: Bitmap? = null,
        model: String = "gpt-4o-mini",
    ): String = withContext(Dispatchers.IO) {
        val userContent = if (screenshot == null) {
            JsonPrimitive(userPrompt)
        } else {
            buildJsonArray {
                add(buildJsonObject { put("type", "text"); put("text", userPrompt) })
                add(
                    buildJsonObject {
                        put("type", "image_url")
                        putJsonObject("image_url") {
                            put("url", "data:image/jpeg;base64,${bitmapToBase64(screenshot)}")
                        }
                    },
                )
            }
        }

        val body = buildJsonObject {
            put("model", model)
            putJsonArray("messages") {
                add(buildJsonObject { put("role", "system"); put("content", systemPrompt) })
                add(buildJsonObject { put("role", "user"); put("content", userContent) })
            }
        }.toString()

        val req = Request.Builder()
            .url("https://api.openai.com/v1/chat/completions")
            .addHeader("Authorization", "Bearer ${apiKey.trim()}")
            .post(body.toRequestBody(jsonMedia))
            .build()

        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("OpenAI HTTP ${resp.code}: ${extractApiError(raw)}")
            }
            val root = json.parseToJsonElement(raw).jsonObject
            root["choices"]?.jsonArray?.firstOrNull()
                ?.jsonObject?.get("message")?.jsonObject?.get("content")?.jsonPrimitive?.content
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: "No response from OpenAI."
        }
    }

    private fun extractApiError(raw: String): String {
        val parsed = runCatching {
            json.parseToJsonElement(raw).jsonObject["error"]?.jsonObject?.get("message")?.jsonPrimitive?.content
        }.getOrNull()
        return (parsed ?: raw).replace('\n', ' ').trim().take(180).ifBlank { "Request failed" }
    }

    private fun bitmapToBase64(bitmap: Bitmap): String {
        val maxDim = maxOf(bitmap.width, bitmap.height).coerceAtLeast(1)
        val scale = minOf(1f, 1024f / maxDim)
        val resized = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * scale).toInt().coerceAtLeast(1),
                (bitmap.height * scale).toInt().coerceAtLeast(1),
                true,
            )
        } else {
            bitmap
        }
        return try {
            val out = ByteArrayOutputStream()
            resized.compress(Bitmap.CompressFormat.JPEG, 78, out)
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        } finally {
            if (resized !== bitmap && !resized.isRecycled) {
                resized.recycle()
            }
        }
    }
}

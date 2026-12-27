package com.pocketagent.app.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.util.Log
import androidx.core.content.ContextCompat
import com.pocketagent.app.agent.AgentToolCall
import com.pocketagent.app.agent.LocalCommandParser
import com.pocketagent.app.agent.VoiceState
import java.util.Locale

/**
 * Handles speech-to-text (preferring on-device recognition with fallback to the
 * system default) and optional text-to-speech playback.
 */
class VoiceController(
    private val context: Context,
    private val onFastToolMatch: (AgentToolCall, String) -> Unit,
    private val onComplexTranscript: (String) -> Unit,
    private val onStateChange: (VoiceState, String) -> Unit = { _, _ -> },
    private val isTtsEnabled: () -> Boolean = { true },
    private val preferOffline: () -> Boolean = { true },
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    private var recognizer: SpeechRecognizer? = null
    private var usingOnDeviceRecognizer = false
    private var onDeviceUnavailableForSession = false
    private var triedFallbackToDefault = false
    private var isFollowUpSession = false
    private var pendingFollowUpRunnable: Runnable? = null
    private var isListening = false
    private var isDestroyed = false

    init {
        initTts()
        // Pre-warm recognizer so first tap starts capturing immediately
        mainHandler.post { ensureRecognizer(forceStandard = false) }
    }

    private fun initTts() {
        runCatching {
            tts = TextToSpeech(context.applicationContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    tts?.language = Locale.getDefault()
                    ttsReady = true
                }
            }
        }.onFailure {
            Log.w(TAG, "TTS initialization failed: ${it.message}")
        }
    }

    private fun ensureRecognizer(forceStandard: Boolean = false): SpeechRecognizer? {
        if (isDestroyed) return null
        if (recognizer != null && (!forceStandard || !usingOnDeviceRecognizer)) {
            return recognizer
        }
        destroyRecognizerOnly()

        return runCatching {
            val useOnDevice = !forceStandard &&
                !onDeviceUnavailableForSession &&
                preferOffline() &&
                SpeechRecognizer.isOnDeviceRecognitionAvailable(context)

            val created = if (useOnDevice) {
                usingOnDeviceRecognizer = true
                SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            } else if (SpeechRecognizer.isRecognitionAvailable(context)) {
                usingOnDeviceRecognizer = false
                SpeechRecognizer.createSpeechRecognizer(context)
            } else {
                null
            }

            created?.also { it.setRecognitionListener(createListener()) }
        }.onFailure {
            Log.w(TAG, "Failed to create SpeechRecognizer: ${it.message}")
        }.getOrNull().also { recognizer = it }
    }

    private fun createListener() = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            isListening = true
            onStateChange(VoiceState.LISTENING, "Listening...")
        }

        override fun onBeginningOfSpeech() {
            onStateChange(VoiceState.LISTENING, "Hearing you...")
        }

        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}

        override fun onEndOfSpeech() {
            isListening = false
            onStateChange(VoiceState.PROCESSING, "Thinking...")
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val partial = partialResults
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
            if (!partial.isNullOrBlank()) {
                onStateChange(VoiceState.LISTENING, partial)
            }
        }

        override fun onResults(results: Bundle?) {
            isListening = false
            triedFallbackToDefault = false
            val wasFollowUp = isFollowUpSession
            isFollowUpSession = false
            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            val best = matches?.firstOrNull()?.trim().orEmpty()
            if (best.isBlank()) {
                if (wasFollowUp) {
                    onStateChange(VoiceState.IDLE, "Ready")
                } else {
                    onStateChange(VoiceState.ERROR, "Didn't catch that. Tap to try again.")
                }
                return
            }
            onStateChange(VoiceState.PROCESSING, "\"$best\"")
            // Try fast offline command matching across top recognition candidates
            for (candidate in matches.orEmpty().take(3)) {
                val parsed = LocalCommandParser.parse(candidate)
                if (parsed != null) {
                    onFastToolMatch(parsed, candidate.trim())
                    return
                }
            }
            onComplexTranscript(best)
        }

        override fun onError(error: Int) {
            isListening = false
            val message = mapSpeechError(error)
            Log.w(TAG, "SpeechRecognizer error=$error ($message), onDevice=$usingOnDeviceRecognizer")

            // Cache offline pack unavailability for this session to avoid repeated 300ms stalls
            if (usingOnDeviceRecognizer && error in setOf(
                    SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE,
                    SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
                )
            ) {
                onDeviceUnavailableForSession = true
            }

            // Auto-fallback once from on-device recognizer to standard recognizer on model/client errors
            val shouldFallback = usingOnDeviceRecognizer &&
                !triedFallbackToDefault &&
                error in setOf(
                    SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE,
                    SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
                    SpeechRecognizer.ERROR_SERVER,
                    SpeechRecognizer.ERROR_CLIENT,
                    SpeechRecognizer.ERROR_NETWORK,
                    SpeechRecognizer.ERROR_AUDIO,
                )

            // If this was an automatic follow-up listen and the user stayed silent, stop cleanly
            if (isFollowUpSession && error in setOf(
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
                )
            ) {
                isFollowUpSession = false
                triedFallbackToDefault = false
                onStateChange(VoiceState.IDLE, "Ready")
                return
            }

            if (shouldFallback && !isDestroyed) {
                triedFallbackToDefault = true
                onStateChange(VoiceState.LISTENING, "Retrying with default voice...")
                mainHandler.postDelayed({ startListeningInternal(forceStandard = true) }, 150)
                return
            }

            isFollowUpSession = false
            triedFallbackToDefault = false
            onStateChange(VoiceState.ERROR, message)
        }

        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    fun hasMicrophonePermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    fun startListening() {
        mainHandler.post {
            if (isDestroyed) return@post
            cancelPendingFollowUp()
            if (!hasMicrophonePermission()) {
                onStateChange(VoiceState.ERROR, "Mic permission needed. Open Nexus app to allow.")
                return@post
            }
            // Stop TTS so it doesn't feed back into the microphone
            if (ttsReady) {
                runCatching { tts?.stop() }
            }

            if (isListening) {
                stopListening()
                onStateChange(VoiceState.IDLE, "Cancelled")
                return@post
            }

            isFollowUpSession = false
            triedFallbackToDefault = false
            startListeningInternal(forceStandard = false)
        }
    }

    /**
     * Opens a follow-up voice window after a task completes. If no command is
     * spoken before timeout, stops silently and returns to IDLE.
     */
    fun startFollowUpListening(delayMs: Long = 350L) {
        mainHandler.post {
            if (isDestroyed || !hasMicrophonePermission()) return@post
            cancelPendingFollowUp()
            if (ttsReady) {
                runCatching { tts?.stop() }
            }
            val runnable = Runnable {
                pendingFollowUpRunnable = null
                if (isDestroyed || isListening || !hasMicrophonePermission()) return@Runnable
                isFollowUpSession = true
                triedFallbackToDefault = false
                startListeningInternal(forceStandard = false)
            }
            pendingFollowUpRunnable = runnable
            mainHandler.postDelayed(runnable, delayMs.coerceAtLeast(0L))
        }
    }

    private fun cancelPendingFollowUp() {
        pendingFollowUpRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingFollowUpRunnable = null
    }

    private fun startListeningInternal(forceStandard: Boolean) {
        val active = ensureRecognizer(forceStandard = forceStandard)
        if (active == null) {
            onStateChange(VoiceState.ERROR, "Speech service unavailable on this device.")
            return
        }

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            // Snappier silence cutoffs reduce wait time between finishing a sentence and action
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 750L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 550L)
            if (usingOnDeviceRecognizer) {
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            }
        }

        runCatching {
            active.cancel()
            active.startListening(intent)
            isListening = true
            onStateChange(VoiceState.LISTENING, "Listening...")
        }.onFailure { err ->
            isListening = false
            Log.e(TAG, "startListening crashed safely: ${err.message}", err)
            onStateChange(VoiceState.ERROR, "Voice error: ${err.localizedMessage ?: "Retry"}")
        }
    }

    fun stopListening() {
        mainHandler.post {
            cancelPendingFollowUp()
            isFollowUpSession = false
            isListening = false
            runCatching { recognizer?.stopListening() }
            runCatching { recognizer?.cancel() }
        }
    }

    fun speak(text: String) {
        if (!isTtsEnabled() || !ttsReady || text.isBlank()) return
        val cleaned = text.replace("**", "").replace("`", "").take(320)
        runCatching {
            tts?.speak(cleaned, TextToSpeech.QUEUE_FLUSH, null, "pocket_agent_tts")
        }
    }

    private fun destroyRecognizerOnly() {
        runCatching { recognizer?.cancel() }
        runCatching { recognizer?.destroy() }
        recognizer = null
        isListening = false
    }

    fun destroy() {
        isDestroyed = true
        cancelPendingFollowUp()
        isFollowUpSession = false
        mainHandler.removeCallbacksAndMessages(null)
        destroyRecognizerOnly()
        runCatching { tts?.stop() }
        runCatching { tts?.shutdown() }
        tts = null
        ttsReady = false
    }

    private fun mapSpeechError(code: Int): String = when (code) {
        SpeechRecognizer.ERROR_AUDIO -> "Audio recording error."
        SpeechRecognizer.ERROR_CLIENT -> "Voice client busy. Tap again."
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Mic permission denied. Open Nexus app."
        SpeechRecognizer.ERROR_NETWORK -> "Network error (offline pack missing?)."
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Voice network timeout."
        SpeechRecognizer.ERROR_NO_MATCH -> "No speech matched. Speak closer and retry."
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Recognizer busy. Wait a moment."
        SpeechRecognizer.ERROR_SERVER -> "Speech server error."
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Didn't hear anything. Tap to retry."
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> "Language not supported offline."
        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "Offline voice pack unavailable."
        else -> "Voice error ($code)."
    }

    companion object {
        private const val TAG = "NexusVoice"
    }
}

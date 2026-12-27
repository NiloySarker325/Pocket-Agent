package com.pocketagent.app.ai

import android.content.Context
import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.SamplerConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors

data class LocalModelInfo(
    val file: File,
    val sizeBytes: Long,
    val backendName: String? = null,
) {
    val name: String get() = file.name
    val sizeMb: Long get() = sizeBytes / (1024L * 1024L)
}

/**
 * Wraps the LiteRT-LM engine on a dedicated single-thread executor so native
 * model calls stay thread-safe and off the UI thread.
 */
class LocalLiteRtEngine(private val context: Context) {

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "Nexus-LiteRT-Engine").apply { isDaemon = true }
    }
    private val engineDispatcher = executor.asCoroutineDispatcher()
    private val mutex = Mutex()

    @Volatile private var engine: Engine? = null
    @Volatile private var initializedPath: String? = null
    @Volatile private var activeBackendName: String? = null
    @Volatile private var activeConversation: Conversation? = null
    @Volatile var lastError: String? = null
        private set

    fun findModelFiles(): List<File> {
        val dirs = listOfNotNull(
            context.filesDir,
            context.getExternalFilesDir(null),
            File(context.filesDir, "models"),
        )
        return dirs
            .filter { it.exists() && it.isDirectory }
            .flatMap { dir ->
                dir.listFiles { file ->
                    file.isFile && file.name.endsWith(".litertlm", ignoreCase = true) && file.length() > 0L
                }?.toList().orEmpty()
            }
            .distinctBy { it.absolutePath }
            .sortedBy { it.name }
    }

    fun resolveModelFile(preferredName: String = ""): File? {
        val files = findModelFiles()
        if (files.isEmpty()) return null
        if (preferredName.isNotBlank()) {
            files.firstOrNull { it.name.equals(preferredName, ignoreCase = true) }?.let { return it }
        }
        return files.firstOrNull { it.name.equals("gemma-4-E2B-it.litertlm", ignoreCase = true) }
            ?: files.firstOrNull { it.name.contains("gemma", ignoreCase = true) }
            ?: files.firstOrNull()
    }

    fun getModelInfo(preferredName: String = ""): LocalModelInfo? {
        val file = resolveModelFile(preferredName) ?: return null
        return LocalModelInfo(
            file = file,
            sizeBytes = file.length(),
            backendName = if (initializedPath == file.absolutePath) activeBackendName else null,
        )
    }

    fun isModelAvailable(preferredName: String = ""): Boolean = resolveModelFile(preferredName) != null

    suspend fun ensureLoaded(
        preferredModelName: String = "",
        preferGpu: Boolean = true,
    ): Boolean = withContext(engineDispatcher) {
        mutex.withLock {
            val file = resolveModelFile(preferredModelName)
            if (file == null) {
                lastError = "No .litertlm model file found in app storage."
                return@withLock false
            }
            if (engine != null && initializedPath == file.absolutePath) {
                lastError = null
                return@withLock true
            }

            releaseInternal()

            val backends = if (preferGpu) {
                listOf("GPU" to Backend.GPU(), "CPU" to Backend.CPU())
            } else {
                listOf("CPU" to Backend.CPU())
            }

            for ((name, backend) in backends) {
                val loaded = tryInitialize(file, backend, name)
                if (loaded) {
                    lastError = null
                    return@withLock true
                }
            }
            false
        }
    }

    private fun tryInitialize(file: File, backend: Backend, backendName: String): Boolean {
        return try {
            val config = EngineConfig(
                modelPath = file.absolutePath,
                backend = backend,
                cacheDir = context.cacheDir.path,
            )
            val candidate = Engine(config)
            // Only keep the engine reference after initialize() succeeds;
            // calling close() on a failed engine can crash the native layer.
            candidate.initialize()
            engine = candidate
            initializedPath = file.absolutePath
            activeBackendName = backendName
            Log.i(TAG, "Loaded local model ${file.name} on $backendName")
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to initialize ${file.name} on $backendName: ${t.message}")
            lastError = "$backendName init failed: ${t.message ?: t::class.java.simpleName}"
            false
        }
    }

    /**
     * Streams generated tokens using channelFlow so emissions happen outside
     * the single-thread engine dispatcher context.
     */
    fun streamPrompt(
        systemPrompt: String,
        userPrompt: String,
        preferredModelName: String = "",
        preferGpu: Boolean = true,
    ): Flow<String> = channelFlow {
        val loaded = ensureLoaded(preferredModelName, preferGpu)
        if (!loaded) {
            throw IllegalStateException(lastError ?: "Local model failed to load.")
        }

        withContext(engineDispatcher) {
            mutex.withLock {
                val activeEngine = engine
                    ?: throw IllegalStateException("Local model engine is not initialized.")

                val convConfig = ConversationConfig(
                    systemInstruction = Contents.of(systemPrompt),
                    samplerConfig = SamplerConfig(topK = 20, topP = 0.95, temperature = 0.4),
                )
                val conversation = activeEngine.createConversation(convConfig)
                activeConversation = conversation
                try {
                    conversation.sendMessageAsync(userPrompt).collect { chunk ->
                        send(chunk.toString())
                    }
                } catch (ce: CancellationException) {
                    runCatching { conversation.cancelProcess() }
                    throw ce
                } finally {
                    activeConversation = null
                    runCatching { conversation.close() }
                }
            }
        }
    }

    suspend fun cancelGeneration() = withContext(engineDispatcher) {
        runCatching { activeConversation?.cancelProcess() }
    }

    suspend fun unload() = withContext(engineDispatcher) {
        mutex.withLock { releaseInternal() }
    }

    suspend fun shutdown() {
        runCatching { unload() }
        runCatching { executor.shutdown() }
    }

    private fun releaseInternal() {
        val conv = activeConversation
        activeConversation = null
        if (conv != null) {
            runCatching { conv.cancelProcess() }
            runCatching { conv.close() }
        }
        val current = engine
        engine = null
        initializedPath = null
        activeBackendName = null
        if (current != null) {
            runCatching { current.close() }
        }
    }

    companion object {
        private const val TAG = "NexusLiteRT"
    }
}

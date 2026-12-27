package com.pocketagent.app.ai

import android.content.Context
import android.os.StatFs
import android.util.Log
import com.pocketagent.app.data.AgentRuntimeState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

sealed interface ModelDownloadState {
    data object Idle : ModelDownloadState
    data class Downloading(
        val modelId: String,
        val fileName: String,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val bytesPerSec: Long,
    ) : ModelDownloadState {
        val progress: Float
            get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
        val etaSeconds: Long
            get() = if (bytesPerSec > 0L && totalBytes > downloadedBytes) {
                (totalBytes - downloadedBytes) / bytesPerSec
            } else {
                0L
            }
    }

    data class Completed(val modelId: String, val fileName: String, val absolutePath: String) : ModelDownloadState
    data class Error(val modelId: String, val message: String) : ModelDownloadState
}

/**
 * Downloads `.litertlm` files into `filesDir` with HTTP Range resume support,
 * checks free space and final file size, and triggers activation when finished.
 */
object ModelDownloadManager {
    private const val TAG = "NexusModelDownload"
    private const val MIN_BUFFER_BYTES = 250L * 1024L * 1024L

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeJob: Job? = null
    @Volatile private var activeCall: okhttp3.Call? = null

    private val _state = MutableStateFlow<ModelDownloadState>(ModelDownloadState.Idle)
    val state: StateFlow<ModelDownloadState> = _state.asStateFlow()

    fun getInstalledFile(context: Context, fileName: String): File? {
        val file = File(context.filesDir, fileName)
        return if (file.exists() && file.isFile && file.length() > 0L) file else null
    }

    fun getPartialBytes(context: Context, fileName: String): Long {
        val part = File(context.filesDir, "$fileName.part")
        return if (part.exists()) part.length() else 0L
    }

    fun startDownload(
        context: Context,
        model: CatalogModel,
        onReady: suspend (File) -> Unit,
    ) {
        val appContext = context.applicationContext
        val existing = getInstalledFile(appContext, model.fileName)
        if (existing != null && existing.length() >= (model.sizeBytes * 0.90).toLong()) {
            _state.value = ModelDownloadState.Completed(model.id, model.fileName, existing.absolutePath)
            scope.launch { onReady(existing) }
            return
        }

        val freeBytes = runCatching { StatFs(appContext.filesDir.absolutePath).availableBytes }.getOrDefault(0L)
        val partFile = File(appContext.filesDir, "${model.fileName}.part")
        val needed = (model.sizeBytes - partFile.length()).coerceAtLeast(0L) + MIN_BUFFER_BYTES
        if (freeBytes > 0L && freeBytes < needed) {
            val msg = "Not enough storage: need ${ModelCatalog.formatBytes(needed)}, have ${ModelCatalog.formatBytes(freeBytes)} free."
            AgentRuntimeState.recordLog("Model", "Download ${model.name}", msg, isError = true)
            _state.value = ModelDownloadState.Error(model.id, msg)
            return
        }

        cancel()
        activeJob = scope.launch {
            try {
                downloadInternal(appContext, model, partFile, onReady)
            } catch (_: CancellationException) {
                _state.value = ModelDownloadState.Idle
            } catch (err: Exception) {
                Log.e(TAG, "Download failed for ${model.fileName}: ${err.message}", err)
                val msg = err.localizedMessage?.take(400) ?: "Download failed. Check internet and retry."
                AgentRuntimeState.recordLog("Model", "Download ${model.name}", msg, isError = true)
                _state.value = ModelDownloadState.Error(
                    model.id,
                    msg.take(160),
                )
            } finally {
                activeCall = null
            }
        }
    }

    fun cancel() {
        runCatching { activeCall?.cancel() }
        activeCall = null
        activeJob?.cancel()
        activeJob = null
        if (_state.value is ModelDownloadState.Downloading) {
            _state.value = ModelDownloadState.Idle
        }
    }

    fun deleteModel(context: Context, fileName: String): Boolean {
        val current = _state.value
        if (current is ModelDownloadState.Downloading && current.fileName == fileName) {
            cancel()
        }
        val dest = File(context.filesDir, fileName)
        val part = File(context.filesDir, "$fileName.part")
        val d1 = if (dest.exists()) dest.delete() else true
        val d2 = if (part.exists()) part.delete() else true
        if (current is ModelDownloadState.Completed && current.fileName == fileName) {
            _state.value = ModelDownloadState.Idle
        }
        return d1 && d2
    }

    fun clearError() {
        if (_state.value is ModelDownloadState.Error) {
            _state.value = ModelDownloadState.Idle
        }
    }

    private suspend fun downloadInternal(
        context: Context,
        model: CatalogModel,
        partFile: File,
        onReady: suspend (File) -> Unit,
    ) {
        val destFile = File(context.filesDir, model.fileName)
        val resumeOffset = if (partFile.exists()) partFile.length() else 0L

        val reqBuilder = Request.Builder().url(model.downloadUrl)
        if (resumeOffset > 0L) {
            reqBuilder.addHeader("Range", "bytes=$resumeOffset-")
        }

        val call = client.newCall(reqBuilder.build())
        activeCall = call

        call.execute().use { response ->
            if (response.code == 416) {
                // Range not satisfiable -> restart cleanly
                partFile.delete()
                throw IllegalStateException("Restarting stale partial download. Tap Download again.")
            }
            if (!response.isSuccessful) {
                val hint = when (response.code) {
                    401, 403 -> "Repository requires authentication or access approval."
                    404 -> "Model file not found on Hugging Face."
                    else -> "HTTP ${response.code}"
                }
                throw IllegalStateException("Download failed: $hint")
            }

            val body = response.body ?: throw IllegalStateException("Empty download response.")
            val isResuming = response.code == 206 && resumeOffset > 0L
            val contentLength = body.contentLength()
            val expectedTotal = when {
                isResuming && contentLength > 0L -> resumeOffset + contentLength
                !isResuming && contentLength > 0L -> contentLength
                else -> model.sizeBytes
            }

            var downloaded = if (isResuming) resumeOffset else 0L
            var lastTickTime = System.currentTimeMillis()
            var lastTickBytes = downloaded

            _state.value = ModelDownloadState.Downloading(
                modelId = model.id,
                fileName = model.fileName,
                downloadedBytes = downloaded,
                totalBytes = expectedTotal,
                bytesPerSec = 0L,
            )

            FileOutputStream(partFile, isResuming).use { output ->
                body.byteStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloaded += read

                        val now = System.currentTimeMillis()
                        val elapsed = now - lastTickTime
                        if (elapsed >= 350L) {
                            val delta = downloaded - lastTickBytes
                            val speedBps = (delta * 1000L) / elapsed.coerceAtLeast(1L)
                            lastTickTime = now
                            lastTickBytes = downloaded
                            _state.value = ModelDownloadState.Downloading(
                                modelId = model.id,
                                fileName = model.fileName,
                                downloadedBytes = downloaded,
                                totalBytes = maxOf(expectedTotal, downloaded),
                                bytesPerSec = speedBps,
                            )
                        }
                    }
                }
                output.flush()
            }

            // Integrity check: reject truncated files (allow ±10% tolerance for minor upstream model revisions)
            val minAcceptable = (model.sizeBytes * 0.90).toLong()
            if (partFile.length() < minAcceptable) {
                throw IllegalStateException(
                    "File appears incomplete (${ModelCatalog.formatBytes(partFile.length())} of ${ModelCatalog.formatBytes(model.sizeBytes)}). Tap Download to resume.",
                )
            }

            if (destFile.exists()) destFile.delete()
            if (!partFile.renameTo(destFile)) {
                partFile.copyTo(destFile, overwrite = true)
                partFile.delete()
            }

            AgentRuntimeState.recordLog(
                source = "Model",
                command = "Download ${model.name}",
                result = "Saved ${destFile.name} (${ModelCatalog.formatBytes(destFile.length())}).",
            )
            _state.value = ModelDownloadState.Completed(model.id, model.fileName, destFile.absolutePath)
            onReady(destFile)
        }
    }
}

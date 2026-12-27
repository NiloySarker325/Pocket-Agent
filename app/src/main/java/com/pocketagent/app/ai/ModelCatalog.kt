package com.pocketagent.app.ai

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.StatFs
import java.util.Locale

enum class CompatibilityLevel(val label: String) {
    RECOMMENDED("Recommended"),
    COMPATIBLE("Compatible"),
    TIGHT("Tight Fit"),
    INCOMPATIBLE("Not Compatible"),
}

data class CatalogModel(
    val id: String,
    val name: String,
    val tagline: String,
    val repo: String,
    val fileName: String,
    val sizeBytes: Long,
    val quantization: String,
    val minRamGb: Double,
    val recommendedRamGb: Double,
    val notes: String,
) {
    val downloadUrl: String get() = "https://huggingface.co/$repo/resolve/main/$fileName"
    val modelCardUrl: String get() = "https://huggingface.co/$repo"
    val sizeMb: Long get() = sizeBytes / (1024L * 1024L)
}

data class DeviceHardwareSpecs(
    val deviceName: String,
    val sdkInt: Int,
    val totalRamBytes: Long,
    val availableRamBytes: Long,
    val totalStorageBytes: Long,
    val availableStorageBytes: Long,
    val primaryAbi: String,
    val is64Bit: Boolean,
) {
    val totalRamGb: Double get() = totalRamBytes / BYTES_PER_GIB
    val availableRamGb: Double get() = availableRamBytes / BYTES_PER_GIB
    val totalStorageGb: Double get() = totalStorageBytes / BYTES_PER_GB
    val availableStorageGb: Double get() = availableStorageBytes / BYTES_PER_GB
    val usedStorageFraction: Float
        get() = if (totalStorageBytes <= 0L) 0f
        else ((totalStorageBytes - availableStorageBytes).toFloat() / totalStorageBytes.toFloat()).coerceIn(0f, 1f)

    companion object {
        const val BYTES_PER_GIB = 1024.0 * 1024.0 * 1024.0
        const val BYTES_PER_GB = 1000.0 * 1000.0 * 1000.0

        fun inspect(context: Context): DeviceHardwareSpecs {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val memInfo = ActivityManager.MemoryInfo()
            am?.getMemoryInfo(memInfo)

            val stat = runCatching { StatFs(context.filesDir.absolutePath) }.getOrNull()
            val totalStorage = stat?.totalBytes ?: 0L
            val availStorage = stat?.availableBytes ?: 0L

            val abis = Build.SUPPORTED_ABIS.orEmpty()
            val primaryAbi = abis.firstOrNull().orEmpty().ifBlank { "unknown" }
            val is64Bit = Build.SUPPORTED_64_BIT_ABIS.orEmpty().isNotEmpty()

            val manufacturer = Build.MANUFACTURER.orEmpty().replaceFirstChar {
                if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString()
            }
            val model = Build.MODEL.orEmpty()
            val name = if (model.startsWith(manufacturer, ignoreCase = true)) model else "$manufacturer $model".trim()

            return DeviceHardwareSpecs(
                deviceName = name.ifBlank { "Android Device" },
                sdkInt = Build.VERSION.SDK_INT,
                totalRamBytes = memInfo.totalMem,
                availableRamBytes = memInfo.availMem,
                totalStorageBytes = totalStorage,
                availableStorageBytes = availStorage,
                primaryAbi = primaryAbi,
                is64Bit = is64Bit,
            )
        }
    }
}

data class ModelCompatibility(
    val level: CompatibilityLevel,
    val summary: String,
    val storagePercentOfFree: Float,
    val hasEnoughStorage: Boolean,
    val hasEnoughRam: Boolean,
)

object ModelCatalog {
    // Extra headroom required for cacheDir compilation artifacts and OS stability
    private const val MIN_STORAGE_BUFFER_BYTES = 300L * 1024L * 1024L
    private const val COMFORT_STORAGE_BUFFER_BYTES = 1_500L * 1024L * 1024L

    /** Public CPU+GPU `.litertlm` models hosted under Hugging Face `litert-community`. */
    val models: List<CatalogModel> = listOf(
        CatalogModel(
            id = "qwen3-0.6b-int4",
            name = "Qwen3 0.6B (Fast INT4)",
            tagline = "Ultra-light & instant replies",
            repo = "litert-community/Qwen3-0.6B-int4",
            fileName = "qwen3_0.6b_nothink_q4_block32_ekv1280.litertlm",
            sizeBytes = 347_251_840L,
            quantization = "INT4 • 1280 ctx • No-Think",
            minRamGb = 3.5,
            recommendedRamGb = 5.5,
            notes = "Smallest footprint. Best for fast tool calls and older phones.",
        ),
        CatalogModel(
            id = "qwen3-0.6b-std",
            name = "Qwen3 0.6B (Standard)",
            tagline = "Tiny all-around starter",
            repo = "litert-community/Qwen3-0.6B",
            fileName = "Qwen3-0.6B.litertlm",
            sizeBytes = 613_722_264L,
            quantization = "INT8/INT4 • CPU + GPU",
            minRamGb = 4.0,
            recommendedRamGb = 6.0,
            notes = "Great starter model recommended by LiteRT-LM docs.",
        ),
        CatalogModel(
            id = "qwen3-1.7b-int4",
            name = "Qwen3 1.7B (INT4)",
            tagline = "Smart compact daily driver",
            repo = "litert-community/Qwen3-1.7B",
            fileName = "Qwen3-1.7B_dynamic_wi4b32_afp32.litertlm",
            sizeBytes = 977_000_000L,
            quantization = "INT4 • Block-32",
            minRamGb = 5.5,
            recommendedRamGb = 7.5,
            notes = "Stronger reasoning than 0.6B while staying under 1 GB.",
        ),
        CatalogModel(
            id = "qwen3-1.7b-int8",
            name = "Qwen3 1.7B (INT8)",
            tagline = "Higher accuracy under 2 GB",
            repo = "litert-community/Qwen3-1.7B",
            fileName = "Qwen3_1.7B.litertlm",
            sizeBytes = 1_750_000_000L,
            quantization = "INT8 • CPU + GPU",
            minRamGb = 6.0,
            recommendedRamGb = 8.0,
            notes = "Crisper answers than INT4 with moderate memory use.",
        ),
        CatalogModel(
            id = "gemma-4-e2b",
            name = "Gemma 4 E2B IT",
            tagline = "Best overall phone assistant",
            repo = "litert-community/gemma-4-E2B-it-litert-lm",
            fileName = "gemma-4-E2B-it.litertlm",
            sizeBytes = 2_481_831_936L,
            quantization = "Mixed 2/4/8-bit • CPU + GPU",
            minRamGb = 7.5,
            recommendedRamGb = 10.5,
            notes = "Top balance of intelligence, speed, and mobile efficiency.",
        ),
        CatalogModel(
            id = "gemma-4-e4b",
            name = "Gemma 4 E4B IT",
            tagline = "Flagship quality reasoning",
            repo = "litert-community/gemma-4-E4B-it-litert-lm",
            fileName = "gemma-4-E4B-it.litertlm",
            sizeBytes = 3_490_000_000L,
            quantization = "Mixed • 4096 ctx • CPU + GPU",
            minRamGb = 10.0,
            recommendedRamGb = 12.0,
            notes = "Best for Pixel Pro / flagship phones with 12+ GB RAM.",
        ),
        CatalogModel(
            id = "phi-4-mini",
            name = "Phi-4 Mini Instruct",
            tagline = "Strong instruction following",
            repo = "litert-community/Phi-4-mini-instruct",
            fileName = "Phi-4-mini-instruct_multi-prefill-seq_q8_ekv4096.litertlm",
            sizeBytes = 3_910_000_000L,
            quantization = "INT8 • 4096 ctx • CPU + GPU",
            minRamGb = 10.5,
            recommendedRamGb = 14.0,
            notes = "Large Q8 bundle; recommended only on high-RAM flagships.",
        ),
    )

    fun evaluateCompatibility(
        model: CatalogModel,
        specs: DeviceHardwareSpecs,
        isInstalled: Boolean = false,
    ): ModelCompatibility {
        val freeBytes = specs.availableStorageBytes
        val ramGb = specs.totalRamGb
        val freeRamGb = specs.availableRamGb
        val storageFraction = if (freeBytes <= 0L) 1f else (model.sizeBytes.toFloat() / freeBytes.toFloat()).coerceIn(0f, 1.5f)
        val hasMinStorage = isInstalled || freeBytes >= (model.sizeBytes + MIN_STORAGE_BUFFER_BYTES)
        val hasComfortStorage = isInstalled || freeBytes >= (model.sizeBytes + COMFORT_STORAGE_BUFFER_BYTES)
        val hasMinRam = ramGb >= model.minRamGb
        val hasRecommendedRam = ramGb >= model.recommendedRamGb

        if (!specs.is64Bit) {
            return ModelCompatibility(
                level = CompatibilityLevel.INCOMPATIBLE,
                summary = "Requires a 64-bit CPU (${specs.primaryAbi} detected).",
                storagePercentOfFree = storageFraction,
                hasEnoughStorage = hasMinStorage,
                hasEnoughRam = hasMinRam,
            )
        }

        if (!hasMinStorage) {
            val needMore = (model.sizeBytes + MIN_STORAGE_BUFFER_BYTES - freeBytes).coerceAtLeast(0L)
            return ModelCompatibility(
                level = CompatibilityLevel.INCOMPATIBLE,
                summary = "Need ${formatBytes(needMore)} more free storage (${formatBytes(freeBytes)} free).",
                storagePercentOfFree = storageFraction,
                hasEnoughStorage = false,
                hasEnoughRam = hasMinRam,
            )
        }

        if (!hasMinRam) {
            return ModelCompatibility(
                level = CompatibilityLevel.INCOMPATIBLE,
                summary = "Low RAM: ${formatRam(ramGb)} total (${formatRam(model.minRamGb)}+ needed).",
                storagePercentOfFree = storageFraction,
                hasEnoughStorage = true,
                hasEnoughRam = false,
            )
        }

        if (!hasRecommendedRam || !hasComfortStorage) {
            val reason = buildString {
                if (!hasRecommendedRam) append("RAM is tight (${formatRam(ramGb)} / ${formatRam(model.recommendedRamGb)} ideal)")
                if (!hasRecommendedRam && !hasComfortStorage) append(" • ")
                if (!hasComfortStorage) append("Storage leaves under 1.5 GB free")
            }
            return ModelCompatibility(
                level = CompatibilityLevel.TIGHT,
                summary = "$reason. May run slowly on CPU.",
                storagePercentOfFree = storageFraction,
                hasEnoughStorage = true,
                hasEnoughRam = true,
            )
        }

        val isTopPick = model.id == "gemma-4-e2b" || (ramGb < 9.5 && model.id == "qwen3-1.7b-int4") || (ramGb < 5.8 && model.id == "qwen3-0.6b-int4")
        val storageNote = if (isInstalled) {
            "${formatBytes(freeBytes)} free"
        } else {
            "${formatBytes(freeBytes - model.sizeBytes)} free after download"
        }
        val lowFreeRamNote = if (freeRamGb > 0.0 && freeRamGb < (model.sizeBytes / DeviceHardwareSpecs.BYTES_PER_GIB) + 0.8) {
            " • Only ${formatRam(freeRamGb)} free RAM now"
        } else {
            ""
        }
        return ModelCompatibility(
            level = if (isTopPick) CompatibilityLevel.RECOMMENDED else CompatibilityLevel.COMPATIBLE,
            summary = "Fits well • ${formatRam(ramGb)} RAM, $storageNote$lowFreeRamNote.",
            storagePercentOfFree = storageFraction,
            hasEnoughStorage = true,
            hasEnoughRam = true,
        )
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 0L) return "0 MB"
        val mb = bytes / (1000.0 * 1000.0)
        return if (mb >= 1000.0) {
            String.format(Locale.US, "%.2f GB", mb / 1000.0)
        } else {
            String.format(Locale.US, "%.0f MB", mb)
        }
    }

    fun formatRam(gb: Double): String = String.format(Locale.US, "%.1f GB", gb)
}

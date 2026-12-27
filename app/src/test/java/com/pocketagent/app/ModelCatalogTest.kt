package com.pocketagent.app

import com.pocketagent.app.ai.CompatibilityLevel
import com.pocketagent.app.ai.DeviceHardwareSpecs
import com.pocketagent.app.ai.ModelCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelCatalogTest {

    private val gb = 1_000_000_000L
    private val gib = 1024L * 1024L * 1024L

    @Test
    fun `all catalog models have valid public huggingface litertlm urls`() {
        val ids = mutableSetOf<String>()
        val files = mutableSetOf<String>()
        for (model in ModelCatalog.models) {
            assertTrue("Duplicate id: ${model.id}", ids.add(model.id))
            assertTrue("Duplicate file: ${model.fileName}", files.add(model.fileName))
            assertTrue(model.fileName.endsWith(".litertlm"))
            assertTrue(model.downloadUrl.startsWith("https://huggingface.co/litert-community/"))
            assertTrue(model.downloadUrl.contains("/resolve/main/"))
            assertTrue(model.sizeBytes > 100_000_000L)
        }
    }

    @Test
    fun `flagship phone recommends gemma 4 e2b and supports large models`() {
        val flagship = DeviceHardwareSpecs(
            deviceName = "Pixel 9 Pro",
            sdkInt = 35,
            totalRamBytes = 16L * gib,
            availableRamBytes = 9L * gib,
            totalStorageBytes = 256L * gb,
            availableStorageBytes = 90L * gb,
            primaryAbi = "arm64-v8a",
            is64Bit = true,
        )
        val gemma2b = ModelCatalog.models.first { it.id == "gemma-4-e2b" }
        val verdict = ModelCatalog.evaluateCompatibility(gemma2b, flagship)
        assertEquals(CompatibilityLevel.RECOMMENDED, verdict.level)
        assertTrue(verdict.hasEnoughRam)
        assertTrue(verdict.hasEnoughStorage)
    }

    @Test
    fun `midrange 6gb phone flags heavy models as incompatible and recommends compact model`() {
        val midrange = DeviceHardwareSpecs(
            deviceName = "Midrange Phone",
            sdkInt = 34,
            totalRamBytes = 6L * gib,
            availableRamBytes = 2L * gib,
            totalStorageBytes = 64L * gb,
            availableStorageBytes = 12L * gb,
            primaryAbi = "arm64-v8a",
            is64Bit = true,
        )
        val qwen06Int4 = ModelCatalog.models.first { it.id == "qwen3-0.6b-int4" }
        val phi4 = ModelCatalog.models.first { it.id == "phi-4-mini" }

        val smallVerdict = ModelCatalog.evaluateCompatibility(qwen06Int4, midrange)
        assertTrue(smallVerdict.level == CompatibilityLevel.COMPATIBLE || smallVerdict.level == CompatibilityLevel.RECOMMENDED)

        val bigVerdict = ModelCatalog.evaluateCompatibility(phi4, midrange)
        assertEquals(CompatibilityLevel.INCOMPATIBLE, bigVerdict.level)
        assertFalse(bigVerdict.hasEnoughRam)
    }

    @Test
    fun `low storage phone marks large model incompatible`() {
        val lowStorage = DeviceHardwareSpecs(
            deviceName = "Full Phone",
            sdkInt = 34,
            totalRamBytes = 12L * gib,
            availableRamBytes = 6L * gib,
            totalStorageBytes = 128L * gb,
            availableStorageBytes = 1L * gb,
            primaryAbi = "arm64-v8a",
            is64Bit = true,
        )
        val gemma2b = ModelCatalog.models.first { it.id == "gemma-4-e2b" }
        val verdict = ModelCatalog.evaluateCompatibility(gemma2b, lowStorage)
        assertEquals(CompatibilityLevel.INCOMPATIBLE, verdict.level)
        assertFalse(verdict.hasEnoughStorage)
    }

    @Test
    fun `32bit device is incompatible with all models`() {
        val oldDevice = DeviceHardwareSpecs(
            deviceName = "Old 32-bit",
            sdkInt = 31,
            totalRamBytes = 8L * gib,
            availableRamBytes = 4L * gib,
            totalStorageBytes = 64L * gb,
            availableStorageBytes = 30L * gb,
            primaryAbi = "armeabi-v7a",
            is64Bit = false,
        )
        val tiny = ModelCatalog.models.first { it.id == "qwen3-0.6b-int4" }
        assertEquals(CompatibilityLevel.INCOMPATIBLE, ModelCatalog.evaluateCompatibility(tiny, oldDevice).level)
    }

    @Test
    fun `installed model does not double subtract storage`() {
        val tight = DeviceHardwareSpecs(
            deviceName = "Pixel 7 Pro",
            sdkInt = 35,
            totalRamBytes = 11_200_000_000L * 1074 / 1000,
            availableRamBytes = 4L * gib,
            totalStorageBytes = 118L * gb,
            availableStorageBytes = 2L * gb,
            primaryAbi = "arm64-v8a",
            is64Bit = true,
        )
        val gemma2b = ModelCatalog.models.first { it.id == "gemma-4-e2b" }
        val notInstalled = ModelCatalog.evaluateCompatibility(gemma2b, tight, isInstalled = false)
        assertFalse(notInstalled.hasEnoughStorage)

        val installed = ModelCatalog.evaluateCompatibility(gemma2b, tight, isInstalled = true)
        assertTrue(installed.hasEnoughStorage)
        assertFalse(installed.summary.contains("after download"))
    }

    @Test
    fun `formats bytes cleanly in MB and GB`() {
        assertEquals("347 MB", ModelCatalog.formatBytes(347_251_840L))
        assertEquals("2.48 GB", ModelCatalog.formatBytes(2_481_831_936L))
    }
}

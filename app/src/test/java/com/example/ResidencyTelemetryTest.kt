package com.example

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

/**
 * Pruebas unitarias puras (JUnit4, sin Robolectric) para ResidencyTelemetry.
 * Usan smaps sintéticos para verificar la suma de Rss, el filtrado por pathname
 * y el acotado de los valores derivados.
 */
class ResidencyTelemetryTest {

    private val modelPath =
        "/data/user/0/com.diero777.otterlocalllm/files/models/qwen2.5-0.5b-q4_k_m.gguf"

    private fun mappingBlock(
        addressRange: String,
        perms: String,
        pathname: String,
        rssKb: Long
    ): String = buildString {
        appendLine("$addressRange $perms 00000000 fd:01 12345 $pathname")
        appendLine("Size:             $rssKb kB")
        appendLine("Rss:              $rssKb kB")
        appendLine("Pss:              $rssKb kB")
        appendLine()
    }

    private fun smapsOf(vararg blocks: String): String = blocks.joinToString(separator = "")

    @Test
    fun `sums rss of all mappings of the same model`() {
        val smaps = smapsOf(
            mappingBlock("7f1000000000-7f1000200000", "r--p", modelPath, 4096),
            mappingBlock("7f1000200000-7f1000400000", "rw-p", modelPath, 2048),
            mappingBlock("7f2000000000-7f2000100000", "r-xp", "/system/lib64/libc.so", 8192)
        )

        val residency = ResidencyTelemetry.parseSmaps(smaps, modelPath, totalFileMb = 512)

        assertNotNull(residency)
        assertEquals(512L, residency!!.totalMb)
        assertEquals(6L, residency.residentMb)
        assertEquals(506L, residency.storageBackedMb)
        assertEquals(6f / 512f, residency.inRamRatio, 1e-6f)
    }

    @Test
    fun `ignores mappings from other libraries`() {
        val smaps = smapsOf(
            mappingBlock("7f2000000000-7f2000100000", "r-xp", "/system/lib64/libc.so", 8192),
            mappingBlock(
                "7f3000000000-7f3000100000",
                "r--p",
                "/data/user/0/com.diero777.otterlocalllm/files/models/other-model.gguf",
                4096
            ),
            mappingBlock("7f1000000000-7f1000200000", "r--p", modelPath, 1024)
        )

        val residency = ResidencyTelemetry.parseSmaps(smaps, modelPath, totalFileMb = 256)

        assertNotNull(residency)
        assertEquals(1L, residency!!.residentMb)
        assertEquals(255L, residency.storageBackedMb)
    }

    @Test
    fun `matches model path regardless of separator style`() {
        val smaps = smapsOf(
            mappingBlock("7f1000000000-7f1000200000", "r--p", modelPath, 2048)
        )
        val windowsStylePath = modelPath.replace('/', '\\')

        val residency = ResidencyTelemetry.parseSmaps(smaps, windowsStylePath, totalFileMb = 128)

        assertNotNull(residency)
        assertEquals(2L, residency!!.residentMb)
    }

    @Test
    fun `returns null when there are no matching mappings`() {
        val smaps = smapsOf(
            mappingBlock("7f2000000000-7f2000100000", "r-xp", "/system/lib64/libc.so", 8192)
        )

        assertNull(ResidencyTelemetry.parseSmaps(smaps, modelPath, totalFileMb = 256))
        assertNull(ResidencyTelemetry.parseSmaps("", modelPath, totalFileMb = 256))
    }

    @Test
    fun `readForModel returns null for a nonexistent file`() {
        val missing = File("residency-telemetry-missing-${System.nanoTime()}.gguf")

        assertNull(ResidencyTelemetry.readForModel(missing))
    }

    @Test
    fun `storage backed is never negative when rss exceeds file size`() {
        val smaps = smapsOf(
            mappingBlock("7f1000000000-7f1000200000", "r--p", modelPath, 65536)
        )

        val residency = ResidencyTelemetry.parseSmaps(smaps, modelPath, totalFileMb = 8)

        assertNotNull(residency)
        assertEquals(0L, residency!!.storageBackedMb)
        assertEquals(1f, residency.inRamRatio, 1e-6f)
    }
}

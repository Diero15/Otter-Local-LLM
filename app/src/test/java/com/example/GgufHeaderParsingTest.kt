package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * Verifica que la cabecera GGUF se lea correctamente incluso cuando hay arrays de tokenizer
 * en medio de los metadatos, y que se detecten los campos MoE (`expert_count`,
 * `expert_used_count`) y el contexto máximo entrenado.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GgufHeaderParsingTest {

    @Test
    fun `detecta metadatos MoE y contexto entrenado`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File.createTempFile("moe-mini", ".gguf")
        try {
            file.writeBytes(
                buildMinimalGguf(
                    architecture = "qwen2moe",
                    contextLength = 4096,
                    expertCount = 60,
                    expertUsedCount = 4
                )
            )

            val header = GGUFEngine(context).parseGgufBinaryHeader(file)

            assertTrue(header.isValidGguf)
            assertEquals("qwen2moe", header.architecture)
            assertEquals(4096, header.trainedContextLength)
            assertEquals(60, header.expertCount)
            assertEquals(4, header.expertUsedCount)
            assertTrue(header.isMoe)
        } finally {
            file.delete()
        }
    }

    @Test
    fun `un modelo denso no se marca como MoE`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File.createTempFile("dense-mini", ".gguf")
        try {
            file.writeBytes(
                buildMinimalGguf(
                    architecture = "llama",
                    contextLength = 2048,
                    expertCount = 0,
                    expertUsedCount = 0
                )
            )

            val header = GGUFEngine(context).parseGgufBinaryHeader(file)

            assertTrue(header.isValidGguf)
            assertEquals("llama", header.architecture)
            assertEquals(2048, header.trainedContextLength)
            assertEquals(0, header.expertCount)
            assertFalse(header.isMoe)
        } finally {
            file.delete()
        }
    }

    /**
     * Construye un GGUF v3 mínimo con metadatos reales de arquitectura, un array de strings
     * (como `general.tags` / `tokenizer.ggml.tokens`) y, opcionalmente, campos MoE.
     */
    private fun buildMinimalGguf(
        architecture: String,
        contextLength: Int,
        expertCount: Int,
        expertUsedCount: Int
    ): ByteArray {
        val meta = ByteBuffer.allocate(48 * 1024).order(ByteOrder.LITTLE_ENDIAN)
        var kvCount = 0

        fun putString(value: String) {
            val bytes = value.toByteArray(StandardCharsets.UTF_8)
            meta.putLong(bytes.size.toLong())
            meta.put(bytes)
        }

        fun putKey(key: String, valueType: Int) {
            putString(key)
            meta.putInt(valueType)
            kvCount++
        }

        fun putUInt32(key: String, value: Int) {
            putKey(key, 4)
            meta.putInt(value)
        }

        fun putStringArray(key: String, values: List<String>) {
            putKey(key, 9)
            meta.putInt(8) // elementos de tipo string
            meta.putLong(values.size.toLong())
            values.forEach { putString(it) }
        }

        putKey("general.architecture", 8)
        putString(architecture)
        putStringArray("general.tags", listOf("local-ai", "edge"))
        putUInt32("$architecture.context_length", contextLength)
        putUInt32("$architecture.block_count", 24)
        if (expertCount > 0) {
            putUInt32("$architecture.expert_count", expertCount)
            putUInt32("$architecture.expert_used_count", expertUsedCount)
        }
        putStringArray("tokenizer.ggml.tokens", listOf("<unk>", "hola", "mundo"))

        val header = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        header.put("GGUF".toByteArray(StandardCharsets.US_ASCII))
        header.putInt(3)   // versión GGUF v3
        header.putLong(0L) // sin tensores
        header.putLong(kvCount.toLong())

        return header.array() + meta.array().copyOf(meta.position())
    }
}

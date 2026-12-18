package com.example

import com.example.data.local.ChatMessageEntity
import com.example.domain.EdgeModelCatalog
import com.example.domain.PromptTemplateFormat
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifica la construcción del prompt: los modelos pequeños reciben instrucciones
 * mínimas (no el prompt largo que los hace repetir) y el historial respeta el
 * presupuesto de la ventana de contexto.
 */
class ContextualPromptTest {

    private val longPersona =
        "Eres un asistente de inteligencia artificial útil, culto y versátil. " +
            "Respondes en español con claridad y precisión sobre cualquier tema. " +
            "Si escribes código usa bloques Markdown y sangrías de 4 espacios."

    @Test
    fun `modelos pequenos reciben un system prompt compacto`() {
        val prompt = EdgeModelCatalog.buildContextualPrompt(
            format = PromptTemplateFormat.CHATML,
            systemPrompt = longPersona,
            contextHistory = emptyList(),
            currentUserMessage = "Hola, ¿quién eres?",
            maxContextTokens = 512,
            isSmallModel = true
        )

        assertTrue(prompt.contains("No repitas la pregunta"))
        assertFalse(prompt.contains("UN SOLO bloque"))
        assertFalse(prompt.contains("4 espacios"))
        assertFalse(prompt.contains("```lenguaje"))
    }

    @Test
    fun `modelo pequeno con peticion de codigo agrega una regla corta`() {
        val prompt = EdgeModelCatalog.buildContextualPrompt(
            format = PromptTemplateFormat.CHATML,
            systemPrompt = longPersona,
            contextHistory = emptyList(),
            currentUserMessage = "Hazme una página HTML",
            maxContextTokens = 512,
            isSmallModel = true
        )

        assertTrue(prompt.contains("solo bloque"))
    }

    @Test
    fun `modelos grandes conservan la persona completa y la regla de codigo`() {
        val prompt = EdgeModelCatalog.buildContextualPrompt(
            format = PromptTemplateFormat.CHATML,
            systemPrompt = longPersona,
            contextHistory = emptyList(),
            currentUserMessage = "Explícame los agujeros negros",
            maxContextTokens = 4096,
            isSmallModel = false
        )

        assertTrue(prompt.contains("asistente de inteligencia artificial"))
        assertTrue(prompt.contains("UN SOLO bloque"))
    }

    @Test
    fun `historial respeta el presupuesto de contexto`() {
        val history = (1..10).map {
            ChatMessageEntity(
                id = it.toLong(),
                sessionId = 1L,
                content = "Mensaje $it " + "relleno ".repeat(80),
                isUser = it % 2 == 1
            )
        }
        val prompt = EdgeModelCatalog.buildContextualPrompt(
            format = PromptTemplateFormat.CHATML,
            systemPrompt = longPersona,
            contextHistory = history,
            currentUserMessage = "¿De qué hablábamos?",
            maxContextMessages = 10,
            maxContextTokens = 512,
            isSmallModel = true
        )

        // Con 512 tokens de contexto no caben los 10 mensajes largos
        assertFalse(prompt.contains("Mensaje 1 "))
        assertTrue(prompt.length < 512 * 3)
    }
}

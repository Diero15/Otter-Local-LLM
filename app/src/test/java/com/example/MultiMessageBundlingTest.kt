package com.example

import com.example.data.local.ChatMessageEntity
import com.example.ui.components.CodeBundler
import com.example.ui.screens.MessageContentSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas unitarias puras (JUnit sin Robolectric) para el contexto de rachas del asistente
 * ([CodeBundler.buildAssistantRunContext]) y el empaquetado de documentos partidos en
 * varios mensajes ([CodeBundler.bundleWebBlocks] sobre [CodeBundler.parseMessageSegments]).
 */
class MultiMessageBundlingTest {

    private fun message(id: Long, content: String, isUser: Boolean) = ChatMessageEntity(
        id = id,
        sessionId = 1L,
        content = content,
        isUser = isUser
    )

    @Test
    fun `dos mensajes consecutivos del asistente tras el usuario se concatenan en el contexto`() {
        val messages = listOf(
            message(1, "Genera una página de saludo", isUser = true),
            message(2, "Aquí tienes el HTML base.", isUser = false),
            message(3, "Y ahora añade el estilo y el saludo.", isUser = false)
        )

        val context = CodeBundler.buildAssistantRunContext(messages, messages.lastIndex)

        assertNotNull("El último mensaje de la racha debe tener contexto", context)
        assertTrue(context!!.contains("Aquí tienes el HTML base."))
        assertTrue(context.contains("Y ahora añade el estilo y el saludo."))
    }

    @Test
    fun `el primer mensaje de una racha del asistente no devuelve contexto`() {
        val messages = listOf(
            message(1, "Genera una página de saludo", isUser = true),
            message(2, "Aquí tienes el HTML base.", isUser = false),
            message(3, "Y ahora añade el estilo y el saludo.", isUser = false)
        )

        val context = CodeBundler.buildAssistantRunContext(messages, 1)

        assertNull("Solo el último mensaje de la racha puede construir contexto", context)
    }

    @Test
    fun `un mensaje del asistente sin racha previa no devuelve contexto`() {
        val messages = listOf(
            message(1, "Explícame los agujeros negros", isUser = true),
            message(2, "Un agujero negro es una región del espacio-tiempo.", isUser = false)
        )

        val context = CodeBundler.buildAssistantRunContext(messages, 1)

        assertNull("Con un único mensaje del asistente no hay nada que concatenar", context)
    }

    @Test
    fun `un documento partido en mensajes se empaqueta como HTML+CSS+JS combinado`() {
        val messages = listOf(
            message(1, "Crea una página completa con estilo y saludo", isUser = true),
            message(2, "```html\n<html><head></head><body>\n```", isUser = false),
            message(3, "```css\nbody { background: #0f172a; color: #f8fafc; }\n```", isUser = false),
            message(4, "```js\ndocument.body.append('Hola desde JS');\n```", isUser = false)
        )

        val context = CodeBundler.buildAssistantRunContext(messages, messages.lastIndex)
        assertNotNull("El documento partido debe reconstruirse desde la racha", context)

        val segments = CodeBundler.parseMessageSegments(context!!)
        val bundled = CodeBundler.bundleWebBlocks(segments)
        val pkg = bundled
            .filterIsInstance<MessageContentSegment.CodeBlock>()
            .firstOrNull { it.isBundled }

        assertNotNull("Debe generarse al menos un bloque empaquetado", pkg)
        assertEquals("html", pkg!!.language)
        assertTrue("El CSS debe inyectarse inline", pkg.code.contains("<style>"))
        assertTrue(pkg.code.contains("background: #0f172a"))
        assertTrue("El JS debe inyectarse inline", pkg.code.contains("<script>"))
        assertTrue(pkg.code.contains("Hola desde JS"))
    }

    @Test
    fun `fences sin cerrar entre mensajes no se comen el bloque siguiente`() {
        val messages = listOf(
            message(1, "Crea la página", isUser = true),
            message(2, "```html\n<html><body><h1>Hola</h1>", isUser = false),
            message(3, "```css\nh1 { color: red; }", isUser = false),
            message(4, "```js\nconsole.log('listo')", isUser = false)
        )

        val bundled = CodeBundler.bundleAssistantRun(messages, messages.lastIndex)

        assertNotNull("La racha debe empaquetarse", bundled)
        val pkg = bundled!!
            .filterIsInstance<MessageContentSegment.CodeBlock>()
            .firstOrNull { it.isBundled }

        assertNotNull("Debe generarse el paquete HTML+CSS+JS", pkg)
        assertEquals("html", pkg!!.language)
        assertTrue(pkg.code.contains("h1 { color: red; }"))
        assertTrue(pkg.code.contains("console.log('listo')"))
    }
}

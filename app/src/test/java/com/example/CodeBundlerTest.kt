package com.example

import com.example.ui.components.CodeBundler
import com.example.ui.screens.MessageContentSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pruebas unitarias puras (JUnit sin Robolectric) para el parser robusto y empaquetador CodeBundler.
 */
class CodeBundlerTest {

    @Test
    fun `parses tilde fences, unclosed fence at EOF, and language with filename`() {
        val message = """
            Aquí tienes los archivos:
            ~~~html index.html
            <div id="app">Hola</div>
            <link rel="stylesheet" href="style.css">
            <script src="app.js"></script>
            ~~~

            ```css style.css
            #app { color: red; }
            ```

            ```javascript app.js
            document.getElementById('app').innerText = 'Listo';
        """.trimIndent()

        val parsed = CodeBundler.parseMessageSegments(message)
        val blocks = parsed.filterIsInstance<MessageContentSegment.CodeBlock>()
        assertEquals(3, blocks.size)

        assertEquals("html", blocks[0].language)
        assertEquals("index.html", blocks[0].fileName)

        assertEquals("css", blocks[1].language)
        assertEquals("style.css", blocks[1].fileName)

        assertEquals("javascript", blocks[2].language)
        assertEquals("app.js", blocks[2].fileName)
        assertTrue(blocks[2].code.contains("Listo"))
    }

    @Test
    fun `bundles separate HTML CSS and JS blocks into one self-contained HTML5 package`() {
        val message = """
            ```html index.html
            <link rel="stylesheet" href="style.css">
            <h1>Contador</h1>
            <script src="app.js"></script>
            ```
            ```css style.css
            h1 { color: #38bdf8; }
            ```
            ```js app.js
            console.log("ok");
            ```
        """.trimIndent()

        val parsed = CodeBundler.parseMessageSegments(message)
        val bundled = CodeBundler.bundleWebBlocks(parsed)
        val codeBlocks = bundled.filterIsInstance<MessageContentSegment.CodeBlock>()

        // Los 3 originales siguen presentes (copiables, sin Play individual) + 1 paquete combinado con Play
        assertEquals(4, codeBlocks.size)
        assertFalse(codeBlocks[0].allowPlay)
        assertFalse(codeBlocks[1].allowPlay)
        assertFalse(codeBlocks[2].allowPlay)

        val pkg = codeBlocks[3]
        assertTrue(pkg.isBundled)
        assertTrue(pkg.allowPlay)
        assertEquals("html", pkg.language)
        assertEquals("HTML+CSS+JS combinado", pkg.bundleBadge)
        assertTrue(pkg.code.contains("<!DOCTYPE html>"))
        assertTrue(pkg.code.contains("<meta charset=\"UTF-8\">"))
        assertTrue(pkg.code.contains("<meta name=\"viewport\""))
        assertTrue(pkg.code.contains("<style>"))
        assertTrue(pkg.code.contains("h1 { color: #38bdf8; }"))
        assertTrue(pkg.code.contains("<script>"))
        assertTrue(pkg.code.contains("console.log(\"ok\");"))
        assertFalse("Debe reemplazar link externo por inline", pkg.code.contains("href=\"style.css\""))
        assertFalse("Debe reemplazar script externo por inline", pkg.code.contains("src=\"app.js\""))
    }

    @Test
    fun `bundles multi-file Python blocks with virtual FS extraFiles and main entry point`() {
        val message = """
            ```python utils.py
            def doble(x):
                return x * 2
            ```
            ```python main.py
            from utils import doble
            print(doble(21))
            ```
        """.trimIndent()

        val parsed = CodeBundler.parseMessageSegments(message)
        val bundled = CodeBundler.bundleWebBlocks(parsed)
        val codeBlocks = bundled.filterIsInstance<MessageContentSegment.CodeBlock>()

        assertEquals(3, codeBlocks.size)
        val pkg = codeBlocks.last()
        assertTrue(pkg.isBundled)
        assertEquals("python", pkg.language)
        assertEquals("main.py", pkg.fileName)
        assertTrue(pkg.code.contains("from utils import doble"))
        assertTrue(pkg.extraFiles.containsKey("utils.py"))
        assertTrue(pkg.extraFiles["utils.py"]!!.contains("def doble"))
    }
}

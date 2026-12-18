package com.example.ui.components

import com.example.data.local.ChatMessageEntity
import com.example.ui.screens.MessageContentSegment
import com.example.ui.screens.formatCodeWithProperIndentation

/**
 * Parser robusto de bloques Markdown (``` y ~~~, bloques sin cerrar al final del mensaje,
 * lenguaje + nombre de archivo en la apertura) y empaquetador automático ("bundler")
 * para combinar HTML + CSS + JS o múltiples bloques Python dentro de un mismo mensaje.
 */
object CodeBundler {

    private val imgTagRegex = Regex("""\[GENERAR_IMAGEN:\s*([^\]]+)\]""", RegexOption.IGNORE_CASE)
    private val mdImgRegex = Regex("""!\[([^\]]*)\]\((https?://[^\)]+|data:image/[^\)]+|content://[^\)]+)\)""")
    private val rawHtmlRegex = Regex("""(?is)(<!DOCTYPE\s+html.*?</html\s*>|<html\b.*?</html\s*>)""")
    private val fenceOpenRegex = Regex("""^\s*(`{3,}|~{3,})(.*)$""")

    /**
     * Normaliza alias de lenguajes de programación comunes.
     */
    fun normalizeLanguage(rawLang: String): String {
        val cleaned = rawLang.lowercase().trim().removePrefix(".")
        return when {
            cleaned in setOf("js", "javascript", "jsx", "mjs", "cjs") -> "javascript"
            cleaned in setOf("css", "scss") -> "css"
            cleaned in setOf("html", "htm", "xhtml") -> "html"
            cleaned in setOf("py", "python", "python3") -> "python"
            cleaned.endsWith(".html") || cleaned.endsWith(".htm") -> "html"
            cleaned.endsWith(".css") || cleaned.endsWith(".scss") -> "css"
            cleaned.endsWith(".js") || cleaned.endsWith(".jsx") || cleaned.endsWith(".mjs") -> "javascript"
            cleaned.endsWith(".py") -> "python"
            else -> cleaned
        }
    }

    /**
     * Extrae lenguaje normalizado y nombre de archivo opcional de la línea de apertura de un fence.
     * Ejemplos soportados:
     * - `html index.html` -> ("html", "index.html")
     * - `css style.css` -> ("css", "style.css")
     * - `javascript app.js` -> ("javascript", "app.js")
     * - `python utils.py` -> ("python", "utils.py")
     * - `script.py` -> ("python", "script.py")
     * - `js:main.js` -> ("javascript", "main.js")
     * - `html title="demo.html"` -> ("html", "demo.html")
     */
    fun parseFenceHeader(headerText: String): Pair<String, String?> {
        val trimmed = headerText.trim()
        if (trimmed.isEmpty()) return "" to null

        // Ignorar cabeceras que claramente son código inline en vez de identificador de lenguaje
        if (trimmed.contains("{") || trimmed.contains("}") || trimmed.contains("(") || trimmed.startsWith("<")) {
            return "" to null
        }

        // Soporte para `lang:filename.ext`
        if (trimmed.contains(":") && !trimmed.contains(" ")) {
            val left = trimmed.substringBefore(":").trim()
            val right = trimmed.substringAfter(":").trim().trim('"', '\'')
            val lang = normalizeLanguage(left.ifEmpty { right })
            val file = right.takeIf { it.contains(".") && it.length <= 80 }
            return lang to file
        }

        val tokens = trimmed.split(Regex("""\s+""")).filter { it.isNotBlank() }
        if (tokens.isEmpty()) return "" to null

        val first = tokens[0].trim('"', '\'')
        var detectedFile: String? = null

        // Si el primer token ya es un nombre de archivo (ej. `index.html`, `script.py`, `style.css`)
        if (looksLikeFileName(first)) {
            detectedFile = first
            val langFromFile = normalizeLanguage(first)
            return langFromFile to detectedFile
        }

        // Buscar nombre de archivo en tokens posteriores (`html index.html`, `python title="utils.py"`)
        for (i in 1 until tokens.size) {
            val candidate = tokens[i]
                .removePrefix("title=")
                .removePrefix("file=")
                .removePrefix("filename=")
                .trim('"', '\'', ',', ';')
            if (looksLikeFileName(candidate)) {
                detectedFile = candidate
                break
            }
        }

        val normalizedLang = normalizeLanguage(first)
        return normalizedLang to detectedFile
    }

    private fun looksLikeFileName(token: String): Boolean {
        if (token.length < 3 || token.length > 80) return false
        if (!token.contains(".")) return false
        if (token.startsWith(".")) return false
        val ext = token.substringAfterLast('.').lowercase()
        return ext.matches(Regex("""[a-z0-9]{1,8}"""))
    }

    /**
     * Parser robusto de mensajes:
     * - Soporta fences con ``` y ~~~ (de 3 o más caracteres)
     * - Soporta bloques sin cerrar al final del mensaje (EOF actúa como cierre)
     * - Soporta lenguaje + nombre de archivo en la línea de apertura
     * - Normaliza lenguajes y conserva `fileName` en `CodeBlock`
     */
    fun parseMessageSegments(rawContent: String): List<MessageContentSegment> {
        val segments = mutableListOf<MessageContentSegment>()

        // 1. Extraer etiqueta [GENERAR_IMAGEN: ...]
        var remainingContent = rawContent
        imgTagRegex.findAll(rawContent).forEach { match ->
            val imgPrompt = match.groupValues[1].trim()
            if (imgPrompt.isNotBlank()) {
                segments.add(MessageContentSegment.GeneratedImage(prompt = imgPrompt))
            }
        }
        remainingContent = remainingContent.replace(imgTagRegex, "").trim()

        // 2. Extraer imágenes Markdown ![alt](url) incluyendo data:image y content://
        mdImgRegex.findAll(remainingContent).forEach { match ->
            val alt = match.groupValues[1].ifBlank { "Foto adjunta" }
            val url = match.groupValues[2].trim()
            segments.add(MessageContentSegment.GeneratedImage(prompt = alt, directUrl = url))
        }
        remainingContent = remainingContent.replace(mdImgRegex, "").trim()

        if (remainingContent.isEmpty()) {
            return if (segments.isEmpty()) listOf(MessageContentSegment.PlainText(rawContent)) else segments
        }

        val lines = remainingContent.replace("\r\n", "\n").split('\n')
        val textBuffer = StringBuilder()
        var inFence = false
        var fenceChar = '`'
        var fenceLength = 3
        var currentHeader = ""
        val codeBuffer = StringBuilder()
        var foundAnyFence = false

        fun flushPlainText() {
            val text = textBuffer.toString().trim('\n')
            textBuffer.clear()
            if (text.isNotBlank()) {
                segments.add(MessageContentSegment.PlainText(text))
            }
        }

        fun flushCodeBlock() {
            val rawBody = codeBuffer.toString().trim('\n')
            codeBuffer.clear()
            if (rawBody.isBlank()) return

            val (headerLang, parsedFileName) = parseFenceHeader(currentHeader)
            val resolvedLang = when {
                headerLang.isNotBlank() -> headerLang
                isHtmlCodeFormat("", rawBody) -> "html"
                isPythonCodeFormat("", rawBody) -> "python"
                isJsCodeFormat("", rawBody) -> "javascript"
                else -> "text"
            }

            val formattedCode = formatCodeWithProperIndentation(rawBody, resolvedLang)
            if (formattedCode.isNotBlank()) {
                if (resolvedLang == "svg" || formattedCode.trimStart().startsWith("<svg", ignoreCase = true)) {
                    segments.add(
                        MessageContentSegment.GeneratedImage(
                            prompt = "Gráfico Vectorial SVG",
                            svgMarkup = formattedCode
                        )
                    )
                }
                segments.add(
                    MessageContentSegment.CodeBlock(
                        language = resolvedLang,
                        code = formattedCode,
                        fileName = parsedFileName
                    )
                )
            }
        }

        for (line in lines) {
            if (!inFence) {
                val openMatch = fenceOpenRegex.matchEntire(line)
                if (openMatch != null) {
                    val marker = openMatch.groupValues[1]
                    val rest = openMatch.groupValues[2]
                    // Verificar que no sea un bloque inline cerrado en la misma línea (ej. ```html```)
                    val sameLineClosingIdx = rest.indexOf(marker)
                    if (sameLineClosingIdx >= 0 && rest.trim().endsWith(marker)) {
                        // Tratar como texto plano si está vacío o inline trivial
                        textBuffer.append(line).append('\n')
                    } else {
                        flushPlainText()
                        inFence = true
                        foundAnyFence = true
                        fenceChar = marker[0]
                        fenceLength = marker.length
                        currentHeader = rest
                        codeBuffer.clear()
                    }
                } else {
                    textBuffer.append(line).append('\n')
                }
            } else {
                // Cierre de fence: línea con al menos `fenceLength` repeticiones del mismo carácter y nada más
                val trimmedLine = line.trim()
                val isClosingFence = trimmedLine.length >= fenceLength &&
                    trimmedLine.all { it == fenceChar }
                if (isClosingFence) {
                    flushCodeBlock()
                    inFence = false
                    currentHeader = ""
                } else {
                    if (codeBuffer.isNotEmpty()) codeBuffer.append('\n')
                    codeBuffer.append(line)
                }
            }
        }

        // Si el bloque quedó sin cerrar al final del mensaje, tratar EOF como cierre
        if (inFence) {
            flushCodeBlock()
        } else {
            // Si no hubo ningún fence pero el mensaje contiene un documento HTML directo, extraerlo
            if (!foundAnyFence) {
                val plainRemaining = textBuffer.toString().trim()
                val htmlMatch = rawHtmlRegex.find(plainRemaining)
                if (htmlMatch != null) {
                    textBuffer.clear()
                    val beforeHtml = plainRemaining.substring(0, htmlMatch.range.first).trim()
                    val htmlCode = formatCodeWithProperIndentation(htmlMatch.value.trim(), "html")
                    val afterHtml = plainRemaining.substring(htmlMatch.range.last + 1).trim()
                    if (beforeHtml.isNotBlank()) {
                        segments.add(MessageContentSegment.PlainText(beforeHtml))
                    }
                    if (htmlCode.isNotBlank()) {
                        segments.add(MessageContentSegment.CodeBlock(language = "html", code = htmlCode))
                    }
                    if (afterHtml.isNotBlank()) {
                        segments.add(MessageContentSegment.PlainText(afterHtml))
                    }
                } else {
                    flushPlainText()
                }
            } else {
                flushPlainText()
            }
        }

        return if (segments.isEmpty()) {
            listOf(MessageContentSegment.PlainText(rawContent))
        } else {
            segments
        }
    }

    /**
     * Rango de la racha de mensajes del asistente que termina en [index], o null si el mensaje
     * no es el último de la racha o si la racha tiene un solo mensaje.
     */
    private fun assistantRunRange(messages: List<ChatMessageEntity>, index: Int): IntRange? {
        val current = messages.getOrNull(index) ?: return null
        if (current.isUser) return null
        val isLastOfRun = index == messages.lastIndex || messages[index + 1].isUser
        if (!isLastOfRun) return null

        var start = index
        while (start > 0) {
            val prev = messages[start - 1]
            if (prev.isUser || prev.content.isBlank() || prev.content.startsWith("¡Hola!")) break
            start--
        }
        return if (start == index) null else start..index
    }

    /**
     * Contexto de ejecución en texto para un mensaje del asistente: los modelos pequeños suelen
     * partir un documento en varios mensajes consecutivos, así que se concatenan todos los
     * mensajes del asistente desde el último mensaje del usuario.
     */
    fun buildAssistantRunContext(messages: List<ChatMessageEntity>, index: Int): String? {
        val range = assistantRunRange(messages, index) ?: return null
        return messages.subList(range.first, range.last + 1).joinToString("\n\n") { it.content }
    }

    /**
     * Segmentos listos para ejecutar de la racha del asistente que termina en [index].
     *
     * Cada mensaje se parsea por separado: así un fence sin cerrar en un mensaje no se
     * "come" el bloque del mensaje siguiente. Después se empaqueta el conjunto completo
     * (HTML+CSS+JS o Python multi-bloque) igual que dentro de un solo mensaje.
     */
    fun bundleAssistantRun(messages: List<ChatMessageEntity>, index: Int): List<MessageContentSegment>? {
        val range = assistantRunRange(messages, index) ?: return null
        val runMessages = messages.subList(range.first, range.last + 1)
        val combinedSegments = runMessages.flatMap { parseMessageSegments(it.content) }
        val bundled = bundleWebBlocks(combinedSegments)
        if (bundled.any { it is MessageContentSegment.CodeBlock }) {
            return bundled
        }

        // Sin fences ni bloques: el modelo pudo escribir HTML crudo partido entre mensajes
        // (apertura en uno y cierre en otro). Se reintenta parseando la racha completa.
        val wholeRunText = runMessages.joinToString("\n") { it.content }
        return bundleWebBlocks(parseMessageSegments(wholeRunText))
    }

    /**
     * Empaquetador automático dentro de UN mismo mensaje del asistente:
     * 1) HTML + CSS y/o JS -> fusiona en un único documento HTML5 autocontenido ("HTML+CSS+JS combinado"),
     *    reemplazando `<link href="...">` / `<script src="...">` coincidentes o inyectando inline.
     * 2) Solo JS suelto con `document.` / `window.` / `canvas` -> envuelve en HTML5 mínimo ejecutable.
     * 3) Múltiples bloques Python -> concatena continuaciones o monta módulos con nombre en el FS virtual
     *    de Pyodide ejecutando `main.py` (o el que contenga `if __name__ == "__main__"`).
     * Los bloques originales permanecen visibles y copiables con `allowPlay = false` cuando forman parte de un paquete.
     */
    fun bundleWebBlocks(segments: List<MessageContentSegment>): List<MessageContentSegment> {
        val codeBlocksWithIndex = segments.mapIndexedNotNull { idx, seg ->
            if (seg is MessageContentSegment.CodeBlock) idx to seg else null
        }
        if (codeBlocksWithIndex.isEmpty()) return segments

        val result = segments.toMutableList()
        val bundledOriginalIndices = mutableSetOf<Int>()
        val extraBundledBlocks = mutableListOf<MessageContentSegment.CodeBlock>()

        // --- A. Empaquetado Web (HTML + CSS + JS) ---
        val htmlBlocks = codeBlocksWithIndex.filter { (_, cb) -> cb.language == "html" }
        val cssBlocks = codeBlocksWithIndex.filter { (_, cb) -> cb.language == "css" }
        val jsBlocks = codeBlocksWithIndex.filter { (_, cb) -> cb.language == "javascript" }

        if (htmlBlocks.isNotEmpty() && (cssBlocks.isNotEmpty() || jsBlocks.isNotEmpty())) {
            val combinedHtml = mergeHtmlCssJs(
                htmlBlocks = htmlBlocks.map { it.second },
                cssBlocks = cssBlocks.map { it.second },
                jsBlocks = jsBlocks.map { it.second }
            )
            htmlBlocks.forEach { bundledOriginalIndices.add(it.first) }
            cssBlocks.forEach { bundledOriginalIndices.add(it.first) }
            jsBlocks.forEach { bundledOriginalIndices.add(it.first) }

            extraBundledBlocks.add(
                MessageContentSegment.CodeBlock(
                    language = "html",
                    code = combinedHtml,
                    fileName = "index.html",
                    isBundled = true,
                    bundleBadge = "HTML+CSS+JS combinado",
                    allowPlay = true
                )
            )
        } else if (htmlBlocks.isEmpty() && jsBlocks.isNotEmpty()) {
            val combinedJsCode = jsBlocks.joinToString("\n\n") { it.second.code }
            val combinedCssCode = cssBlocks.joinToString("\n\n") { it.second.code }
            if (usesDomOrCanvas(combinedJsCode) || cssBlocks.isNotEmpty()) {
                val minimalHtml = wrapStandaloneDomJsInHtml(combinedJsCode, combinedCssCode)
                jsBlocks.forEach { bundledOriginalIndices.add(it.first) }
                cssBlocks.forEach { bundledOriginalIndices.add(it.first) }

                extraBundledBlocks.add(
                    MessageContentSegment.CodeBlock(
                        language = "html",
                        code = minimalHtml,
                        fileName = "index.html",
                        isBundled = true,
                        bundleBadge = if (cssBlocks.isNotEmpty()) "HTML+CSS+JS combinado" else "JS Web autocontenido",
                        allowPlay = true
                    )
                )
            } else if (jsBlocks.size > 1) {
                jsBlocks.forEach { bundledOriginalIndices.add(it.first) }
                extraBundledBlocks.add(
                    MessageContentSegment.CodeBlock(
                        language = "javascript",
                        code = combinedJsCode,
                        fileName = "script.js",
                        isBundled = true,
                        bundleBadge = "JavaScript combinado (${jsBlocks.size} bloques)",
                        allowPlay = true
                    )
                )
            }
        } else if (htmlBlocks.size > 1 && cssBlocks.isEmpty() && jsBlocks.isEmpty()) {
            // Varios fragmentos HTML en el mismo mensaje -> combinar en un documento completo
            val combinedHtml = mergeHtmlCssJs(
                htmlBlocks = htmlBlocks.map { it.second },
                cssBlocks = emptyList(),
                jsBlocks = emptyList()
            )
            htmlBlocks.forEach { bundledOriginalIndices.add(it.first) }
            extraBundledBlocks.add(
                MessageContentSegment.CodeBlock(
                    language = "html",
                    code = combinedHtml,
                    fileName = "index.html",
                    isBundled = true,
                    bundleBadge = "HTML+CSS+JS combinado",
                    allowPlay = true
                )
            )
        }

        // --- B. Empaquetado Python multi-bloque / multi-archivo ---
        val pyBlocks = codeBlocksWithIndex.filter { (_, cb) -> cb.language == "python" }
        if (pyBlocks.size > 1) {
            val namedFiles = pyBlocks.mapNotNull { (_, cb) ->
                val f = cb.fileName?.trim()?.takeIf { it.isNotEmpty() }
                if (f != null) f to cb else null
            }
            val distinctFileNames = namedFiles.map { it.first.lowercase() }.toSet()

            if (distinctFileNames.size >= 2 && namedFiles.size == pyBlocks.size) {
                // Múltiples archivos Python con nombre (ej. utils.py + main.py) -> montar en FS virtual de Pyodide
                val entryBlock = pyBlocks.map { it.second }.firstOrNull {
                    it.fileName.equals("main.py", ignoreCase = true) ||
                        it.fileName.equals("app.py", ignoreCase = true)
                } ?: pyBlocks.map { it.second }.firstOrNull {
                    it.code.contains("""if __name__""")
                } ?: pyBlocks.last().second

                val entryFileName = entryBlock.fileName ?: "main.py"
                val extraFiles = linkedMapOf<String, String>()
                pyBlocks.forEach { (_, cb) ->
                    val fname = cb.fileName ?: "module.py"
                    if (!fname.equals(entryFileName, ignoreCase = true)) {
                        extraFiles[fname] = cb.code
                    }
                }

                pyBlocks.forEach { bundledOriginalIndices.add(it.first) }
                extraBundledBlocks.add(
                    MessageContentSegment.CodeBlock(
                        language = "python",
                        code = entryBlock.code,
                        fileName = entryFileName,
                        isBundled = true,
                        bundleBadge = "Python multipaquete (${pyBlocks.size} archivos)",
                        allowPlay = true,
                        extraFiles = extraFiles
                    )
                )
            } else {
                // Bloques Python secuenciales del mismo programa -> concatenar en orden
                val concatenated = pyBlocks.joinToString("\n\n") { it.second.code.trimEnd() }
                pyBlocks.forEach { bundledOriginalIndices.add(it.first) }
                extraBundledBlocks.add(
                    MessageContentSegment.CodeBlock(
                        language = "python",
                        code = concatenated,
                        fileName = pyBlocks.first().second.fileName ?: "main.py",
                        isBundled = true,
                        bundleBadge = "Python combinado (${pyBlocks.size} bloques)",
                        allowPlay = true
                    )
                )
            }
        }

        if (extraBundledBlocks.isEmpty()) {
            return segments
        }

        // Deshabilitar Play individual en los bloques originales ya fusionados (siguen copiables),
        // e insertar el bloque paquete con un único botón Play.
        for (idx in bundledOriginalIndices) {
            val orig = result[idx]
            if (orig is MessageContentSegment.CodeBlock) {
                result[idx] = orig.copy(allowPlay = false)
            }
        }
        result.addAll(extraBundledBlocks)
        return result
    }

    private fun usesDomOrCanvas(jsCode: String): Boolean {
        return jsCode.contains("document.") ||
            jsCode.contains("window.") ||
            jsCode.contains("canvas", ignoreCase = true) ||
            jsCode.contains("getElementById") ||
            jsCode.contains("querySelector") ||
            jsCode.contains("createElement") ||
            jsCode.contains("addEventListener") ||
            jsCode.contains("requestAnimationFrame")
    }

    private fun wrapStandaloneDomJsInHtml(jsCode: String, cssCode: String): String {
        val needsDefaultCanvas = jsCode.contains("canvas", ignoreCase = true) &&
            !jsCode.contains("createElement('canvas'") &&
            !jsCode.contains("createElement(\"canvas\"")
        val styleBlock = if (cssCode.isNotBlank()) {
            "\n    <style>\n$cssCode\n    </style>"
        } else {
            "\n    <style>\n        body { font-family: system-ui, -apple-system, sans-serif; margin: 16px; background: #0f172a; color: #f8fafc; }\n        canvas { display: block; margin: 12px auto; border: 1px solid #334155; border-radius: 8px; background: #1e293b; }\n    </style>"
        }
        val canvasTag = if (needsDefaultCanvas) {
            "\n    <canvas id=\"canvas\" width=\"360\" height=\"260\"></canvas>"
        } else {
            ""
        }
        return """
            <!DOCTYPE html>
            <html lang="es">
            <head>
                <meta charset="UTF-8">
                <meta name="viewport" content="width=device-width, initial-scale=1.0">
                <title>App JS Interactiva</title>$styleBlock
            </head>
            <body>
                <div id="app"></div>$canvasTag
                <script>
            $jsCode
                </script>
            </body>
            </html>
        """.trimIndent()
    }

    /**
     * Fusiona bloques HTML, CSS y JS en un documento HTML5 autocontenido.
     * Reemplaza `<link rel="stylesheet" href="...">` y `<script src="..."></script>` cuando coinciden
     * con los archivos entregados; de lo contrario inyecta `<style>` en `<head>` y `<script>` antes de `</body>`.
     */
    fun mergeHtmlCssJs(
        htmlBlocks: List<MessageContentSegment.CodeBlock>,
        cssBlocks: List<MessageContentSegment.CodeBlock>,
        jsBlocks: List<MessageContentSegment.CodeBlock>
    ): String {
        // Si un mensaje posterior reescribe el documento desde cero (<!DOCTYPE html> o <html>),
        // descartar los fragmentos anteriores en vez de pegar dos documentos incompatibles.
        val htmlPieces = mutableListOf<String>()
        for (block in htmlBlocks) {
            val code = block.code.trim()
            if (code.isEmpty()) continue
            val startsNewDocument = code.startsWith("<!DOCTYPE", ignoreCase = true) ||
                code.startsWith("<html", ignoreCase = true)
            if (startsNewDocument && htmlPieces.isNotEmpty()) {
                htmlPieces.clear()
            }
            htmlPieces.add(code)
        }
        val rawHtml = htmlPieces.joinToString("\n\n")
        var doc = ensureFullHtmlDocument(rawHtml)

        // 1. Inyectar / reemplazar CSS
        val remainingCss = mutableListOf<String>()
        for (cssBlock in cssBlocks) {
            val cssContent = cssBlock.code.trim()
            if (cssContent.isEmpty()) continue
            val inlineStyle = "<style>\n$cssContent\n</style>"
            val fName = cssBlock.fileName?.substringAfterLast('/')
            var replaced = false

            if (!fName.isNullOrBlank()) {
                val escapedName = Regex.escape(fName)
                val specificLinkRegex = Regex(
                    """<link\b[^>]*rel\s*=\s*["']stylesheet["'][^>]*href\s*=\s*["'][^"']*$escapedName["'][^>]*>|<link\b[^>]*href\s*=\s*["'][^"']*$escapedName["'][^>]*rel\s*=\s*["']stylesheet["'][^>]*>""",
                    RegexOption.IGNORE_CASE
                )
                if (specificLinkRegex.containsMatchIn(doc)) {
                    doc = specificLinkRegex.replaceFirst(doc, Regex.escapeReplacement(inlineStyle))
                    replaced = true
                }
            }

            if (!replaced && cssBlocks.size == 1) {
                val genericLocalLinkRegex = Regex(
                    """<link\b[^>]*rel\s*=\s*["']stylesheet["'][^>]*href\s*=\s*["'](?!https?://)[^"']+\.css["'][^>]*>|<link\b[^>]*href\s*=\s*["'](?!https?://)[^"']+\.css["'][^>]*rel\s*=\s*["']stylesheet["'][^>]*>""",
                    RegexOption.IGNORE_CASE
                )
                if (genericLocalLinkRegex.containsMatchIn(doc)) {
                    doc = genericLocalLinkRegex.replaceFirst(doc, Regex.escapeReplacement(inlineStyle))
                    replaced = true
                }
            }

            if (!replaced) {
                remainingCss.add(cssContent)
            }
        }

        if (remainingCss.isNotEmpty()) {
            val styleTag = "<style>\n${remainingCss.joinToString("\n\n")}\n</style>"
            doc = injectIntoHead(doc, styleTag)
        }

        // 2. Inyectar / reemplazar JS
        val remainingJs = mutableListOf<String>()
        for (jsBlock in jsBlocks) {
            val jsContent = jsBlock.code.trim()
            if (jsContent.isEmpty()) continue
            val inlineScript = "<script>\n$jsContent\n</script>"
            val fName = jsBlock.fileName?.substringAfterLast('/')
            var replaced = false

            if (!fName.isNullOrBlank()) {
                val escapedName = Regex.escape(fName)
                val specificScriptRegex = Regex(
                    """<script\b[^>]*src\s*=\s*["'][^"']*$escapedName["'][^>]*>\s*</script\s*>""",
                    RegexOption.IGNORE_CASE
                )
                if (specificScriptRegex.containsMatchIn(doc)) {
                    doc = specificScriptRegex.replaceFirst(doc, Regex.escapeReplacement(inlineScript))
                    replaced = true
                }
            }

            if (!replaced && jsBlocks.size == 1) {
                val genericLocalScriptRegex = Regex(
                    """<script\b[^>]*src\s*=\s*["'](?!https?://)[^"']+\.m?js["'][^>]*>\s*</script\s*>""",
                    RegexOption.IGNORE_CASE
                )
                if (genericLocalScriptRegex.containsMatchIn(doc)) {
                    doc = genericLocalScriptRegex.replaceFirst(doc, Regex.escapeReplacement(inlineScript))
                    replaced = true
                }
            }

            if (!replaced) {
                remainingJs.add(jsContent)
            }
        }

        if (remainingJs.isNotEmpty()) {
            val scriptTag = "<script>\n${remainingJs.joinToString("\n\n")}\n</script>"
            doc = injectBeforeBodyEnd(doc, scriptTag)
        }

        return doc
    }

    fun ensureFullHtmlDocument(rawHtml: String): String {
        val trimmed = rawHtml.trim()
        val hasHtmlTag = trimmed.contains("<html", ignoreCase = true)
        if (!hasHtmlTag) {
            return """
                <!DOCTYPE html>
                <html lang="es">
                <head>
                    <meta charset="UTF-8">
                    <meta name="viewport" content="width=device-width, initial-scale=1.0">
                </head>
                <body>
                $trimmed
                </body>
                </html>
            """.trimIndent()
        }

        var doc = if (!trimmed.startsWith("<!DOCTYPE", ignoreCase = true)) {
            "<!DOCTYPE html>\n$trimmed"
        } else {
            trimmed
        }

        if (!doc.contains("<head", ignoreCase = true)) {
            val htmlOpenRegex = Regex("""<html\b[^>]*>""", RegexOption.IGNORE_CASE)
            val match = htmlOpenRegex.find(doc)
            if (match != null) {
                val headBlock = "${match.value}\n<head>\n    <meta charset=\"UTF-8\">\n    <meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\">\n</head>"
                doc = doc.replaceRange(match.range, headBlock)
            }
        } else {
            if (!doc.contains("charset", ignoreCase = true)) {
                doc = injectIntoHead(doc, "<meta charset=\"UTF-8\">")
            }
            if (!doc.contains("viewport", ignoreCase = true)) {
                doc = injectIntoHead(doc, "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\">")
            }
        }

        if (!doc.contains("<body", ignoreCase = true)) {
            val closeHtmlRegex = Regex("""</html\s*>""", RegexOption.IGNORE_CASE)
            doc = closeHtmlRegex.replaceFirst(doc, "<body></body>\n</html>")
        }

        return doc
    }

    private fun injectIntoHead(doc: String, tag: String): String {
        val closeHeadRegex = Regex("""</head\s*>""", RegexOption.IGNORE_CASE)
        return if (closeHeadRegex.containsMatchIn(doc)) {
            closeHeadRegex.replaceFirst(doc, Regex.escapeReplacement("$tag\n</head>"))
        } else {
            "$tag\n$doc"
        }
    }

    private fun injectBeforeBodyEnd(doc: String, tag: String): String {
        val closeBodyRegex = Regex("""</body\s*>""", RegexOption.IGNORE_CASE)
        return if (closeBodyRegex.containsMatchIn(doc)) {
            closeBodyRegex.replaceFirst(doc, Regex.escapeReplacement("$tag\n</body>"))
        } else {
            "$doc\n$tag"
        }
    }
}

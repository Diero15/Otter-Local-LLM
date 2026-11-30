package com.example

/**
 * Resultado de la inspección del detector de bucles de repetición.
 */
data class LoopDetectionResult(
    val detected: Boolean,
    val reason: String? = null,
    val trimmedText: String
)

/**
 * Detector de bucles de repetición independiente de la librería llama.cpp.
 *
 * Evalúa el texto acumulado cada ~[checkIntervalTokens] tokens buscando:
 * 1) La misma línea no trivial repetida >= 3 veces consecutivas.
 * 2) Un n-grama de >= 8 palabras/tokens repetido >= 4 veces en las últimas ~400 palabras.
 * 3) Cola del texto idéntica a un fragmento sustancial anterior.
 *
 * Incluye guardias para evitar falsos positivos en bloques de código (sangrías, llaves `}` repetidas,
 * cierres HTML/JSON y tablas Markdown).
 */
class LoopDetector(
    val checkIntervalTokens: Int = 32,
    private val minConsecutiveLines: Int = 3,
    private val ngramSize: Int = 8,
    private val minNgramRepeats: Int = 4,
    private val ngramWindowWords: Int = 400
) {

    fun shouldCheck(tokenCount: Int): Boolean {
        return tokenCount > 0 && tokenCount % checkIntervalTokens == 0
    }

    fun detect(text: String): LoopDetectionResult {
        if (text.length < 40) {
            return LoopDetectionResult(detected = false, trimmedText = text)
        }

        detectConsecutiveRepeatedLines(text)?.let { return it }
        detectRepeatedNgram(text)?.let { return it }
        detectRepeatedTail(text)?.let { return it }

        return LoopDetectionResult(detected = false, trimmedText = text)
    }

    /**
     * Regla 1: Misma línea sustancial repetida >= 3 veces seguidas.
     */
    private fun detectConsecutiveRepeatedLines(text: String): LoopDetectionResult? {
        val rawLines = text.split('\n')
        if (rawLines.size < minConsecutiveLines) return null

        // Precalcular offsets de inicio de cada línea en `text`
        val lineStarts = IntArray(rawLines.size)
        var cursor = 0
        for (i in rawLines.indices) {
            lineStarts[i] = cursor
            cursor += rawLines[i].length + 1
        }

        var prevNorm = ""
        var runCount = 0
        var runStartIndex = -1

        for (i in rawLines.indices) {
            val norm = normalizeLine(rawLines[i])
            if (norm.isEmpty()) {
                // Ignorar líneas vacías intermedias solo si no rompen un bloque normal;
                // las líneas vacías reinician la racha para no confundir párrafos.
                prevNorm = ""
                runCount = 0
                runStartIndex = -1
                continue
            }

            if (isTrivialStructuralLine(norm)) {
                prevNorm = ""
                runCount = 0
                runStartIndex = -1
                continue
            }

            if (norm == prevNorm) {
                runCount++
                if (runCount >= minConsecutiveLines) {
                    // Conservar la primera aparición y recortar desde la segunda línea repetida
                    val cutLineIndex = (runStartIndex + 1).coerceAtMost(rawLines.lastIndex)
                    val cutPos = lineStarts[cutLineIndex].coerceIn(0, text.length)
                    val trimmed = text.substring(0, cutPos).trimEnd()
                    return LoopDetectionResult(
                        detected = true,
                        reason = "Línea repetida $runCount veces consecutivas",
                        trimmedText = trimmed
                    )
                }
            } else {
                prevNorm = norm
                runCount = 1
                runStartIndex = i
            }
        }
        return null
    }

    /**
     * Regla 2: Un n-grama de >= 8 palabras/tokens repetido >= 4 veces en las últimas ~400 palabras.
     */
    private fun detectRepeatedNgram(text: String): LoopDetectionResult? {
        val wordRegex = Regex("""\S+""")
        val allMatches = wordRegex.findAll(text).toList()
        if (allMatches.size < ngramSize * minNgramRepeats) return null

        val windowStartIdx = (allMatches.size - ngramWindowWords).coerceAtLeast(0)
        val windowMatches = allMatches.subList(windowStartIdx, allMatches.size)
        val normalizedTokens = windowMatches.map { normalizeToken(it.value) }

        // Mapa de n-grama -> lista de índices de inicio en windowMatches (no solapados)
        val occurrences = HashMap<String, MutableList<Int>>()

        val limit = normalizedTokens.size - ngramSize
        for (i in 0..limit) {
            val slice = normalizedTokens.subList(i, i + ngramSize)
            if (isTrivialNgram(slice)) continue

            val key = slice.joinToString(" ")
            val list = occurrences.getOrPut(key) { mutableListOf() }
            // Exigir ocurrencias no solapadas para evitar falsos positivos por simetría local
            if (list.isEmpty() || i - list.last() >= ngramSize) {
                list.add(i)
                if (list.size >= minNgramRepeats) {
                    // Recortar desde la segunda aparición del n-grama repetitivo
                    val secondOccurrenceWordIdx = list[1]
                    val cutPos = windowMatches[secondOccurrenceWordIdx].range.first.coerceIn(0, text.length)
                    val trimmed = text.substring(0, cutPos).trimEnd()
                    return LoopDetectionResult(
                        detected = true,
                        reason = "Patrón de $ngramSize palabras repetido ${list.size} veces",
                        trimmedText = trimmed
                    )
                }
            }
        }
        return null
    }

    /**
     * Regla 3: Cola del texto idéntica a un fragmento sustancial anterior.
     */
    private fun detectRepeatedTail(text: String): LoopDetectionResult? {
        val trimmedEnd = text.trimEnd()
        if (trimmedEnd.length < 96) return null

        // Analizar sobre los últimos 1800 caracteres para mantener O(N) ligero
        val baseOffset = (trimmedEnd.length - 1800).coerceAtLeast(0)
        val window = trimmedEnd.substring(baseOffset)

        // 3A. Duplicación inmediata en la cola: "... + X + [espacios] + X" con |X| >= 48 chars y >= 8 palabras
        val maxImmediateLen = minOf(window.length / 2, 500)
        val minImmediateLen = 48
        if (maxImmediateLen >= minImmediateLen) {
            for (len in maxImmediateLen downTo minImmediateLen) {
                val candidate = window.substring(window.length - len)
                if (!isSubstantialChunk(candidate)) continue

                val beforeCandidate = window.substring(0, window.length - len).trimEnd()
                if (beforeCandidate.endsWith(candidate)) {
                    val cutInWindow = window.length - len
                    val cutPos = (baseOffset + cutInWindow).coerceIn(0, trimmedEnd.length)
                    return LoopDetectionResult(
                        detected = true,
                        reason = "Cola duplicada inmediatamente ($len caracteres)",
                        trimmedText = trimmedEnd.substring(0, cutPos).trimEnd()
                    )
                }
            }
        }

        // 3B. Cola larga idéntica a un bloque anterior (no necesariamente adyacente): |X| >= 72 chars y >= 12 palabras
        val minDistantTailLen = 72
        if (window.length >= minDistantTailLen * 2) {
            val tailSample = window.substring(window.length - minDistantTailLen)
            if (isSubstantialChunk(tailSample, minWords = 10)) {
                val searchArea = window.substring(0, window.length - minDistantTailLen)
                val earlierIdx = searchArea.lastIndexOf(tailSample)
                if (earlierIdx >= 0) {
                    // Expandir hacia atrás el bloque coincidente para recortar el fragmento repetido completo
                    var tailStart = window.length - minDistantTailLen
                    var prevStart = earlierIdx
                    while (tailStart > earlierIdx + minDistantTailLen &&
                        prevStart > 0 &&
                        window[tailStart - 1] == window[prevStart - 1]
                    ) {
                        tailStart--
                        prevStart--
                    }
                    val cutPos = (baseOffset + tailStart).coerceIn(0, trimmedEnd.length)
                    return LoopDetectionResult(
                        detected = true,
                        reason = "Cola idéntica a un fragmento anterior del texto",
                        trimmedText = trimmedEnd.substring(0, cutPos).trimEnd()
                    )
                }
            }
        }

        return null
    }

    private fun normalizeLine(line: String): String {
        return line.trim().replace(Regex("""\s+"""), " ")
    }

    private fun normalizeToken(token: String): String {
        return token.lowercase().trim(',', '.', ';', ':', '!', '?', '"', '\'', '(', ')', '[', ']')
    }

    /**
     * Filtra líneas cortas o puramente estructurales de código/tablas para no disparar falsos positivos.
     */
    private fun isTrivialStructuralLine(normLine: String): Boolean {
        if (normLine.length < 6) return true
        // Divisores de tablas Markdown (|---|---|) o separadores (---, ===)
        if (Regex("""^[\s|\-:=\*`_~]+$""").matches(normLine)) return true
        // Solo llaves, corchetes, paréntesis, puntos y comas o cierres simples
        if (Regex("""^[\s{}\[\]();,./<>\\]+$""").matches(normLine)) return true
        // Etiquetas de cierre HTML/XML solitarias (</div>, </tr>, </td>, etc.)
        if (Regex("""^</?[a-zA-Z0-9]+\s*/?>$""").matches(normLine)) return true
        // Palabras clave cortas de control repetibles en código (pass, break, continue, else:, return)
        val lower = normLine.lowercase()
        if (lower in setOf("pass", "break", "continue", "else:", "else {", "} else {", "return", "return;", "end", "fi", "done")) {
            return true
        }
        // Exigir al menos 3 caracteres alfanuméricos
        val alphaNumCount = normLine.count { it.isLetterOrDigit() }
        return alphaNumCount < 3
    }

    /**
     * Filtra n-gramas dominados por símbolos de código, etiquetas o pipes de tabla Markdown.
     */
    private fun isTrivialNgram(tokens: List<String>): Boolean {
        val substantialWords = tokens.count { tok ->
            tok.length >= 2 && tok.any { it.isLetter() } && !tok.startsWith("<") && !tok.contains("|")
        }
        if (substantialWords < 4) return true

        val symbolOnly = tokens.count { tok -> tok.all { !it.isLetterOrDigit() } }
        if (symbolOnly >= tokens.size / 2) return true

        return false
    }

    /**
     * Verifica que un bloque de cola tenga contenido léxico real y no sea solo código de cierre o tabla vacía.
     */
    private fun isSubstantialChunk(chunk: String, minWords: Int = 8): Boolean {
        val trimmed = chunk.trim()
        if (trimmed.length < 40) return false
        val words = trimmed.split(Regex("""\s+""")).filter { it.isNotBlank() }
        if (words.size < minWords) return false

        val alphaWords = words.count { w ->
            val letters = w.count { it.isLetter() }
            letters >= 2
        }
        if (alphaWords < minWords / 2) return false

        // Evitar detectar líneas repetitivas de tablas Markdown o cierres de etiquetas HTML
        val pipeCount = trimmed.count { it == '|' }
        if (pipeCount > words.size / 2) return false

        return true
    }
}

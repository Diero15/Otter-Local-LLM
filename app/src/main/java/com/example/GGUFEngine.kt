package com.example

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.example.domain.InferenceConfig
import com.example.domain.WeightLoadMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.nehuatl.llamacpp.LlamaAndroid
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

data class GGUFHeaderInfo(
    val isValidGguf: Boolean,
    val version: Int,
    val tensorCount: Long,
    val metadataKvCount: Long,
    val architecture: String,
    val modelName: String,
    val fileSizeMb: Long,
    val nativeContextId: Long = -1L,
    val contextLength: Int = 2048,
    val useMmap: Boolean = true,
    val useMlock: Boolean = false,
    val trainedContextLength: Int = 0,
    val expertCount: Int = 0,
    val expertUsedCount: Int = 0,
    val gpuBackendAvailable: Boolean = false,
    val gpuDevices: String = "",
    val blockCount: Int = 0,
    val backendInfo: String = "",
    val loadDurationMs: Long = 0L,
    val contextDurationMs: Long = 0L,
    val metadataSummary: Map<String, String> = emptyMap()
) {
    val isMoe: Boolean
        get() = expertCount > 1
}

/**
 * Motor GGUF impulsado directamente por `org.nehuatl.llamacpp.LlamaAndroid` (llamacpp-kotlin:0.4.0)
 * para exponer parámetros reales de carga (`use_mmap=true`, `use_mlock=false`, `n_ctx` dinámico),
 * parámetros reales de muestreo (`temperature`, `top_k`, `top_p`, `min_p`, `penalty_repeat`,
 * `penalty_last_n`, `penalty_present`, `stop`), guardado/restauración de sesión (`saveSession`/`loadSession`)
 * y detección/recuperación independiente de bucles con [LoopDetector].
 *
 * Nota de transparencia sobre llamacpp-kotlin:0.4.0:
 * - `dry_multiplier` NO existe en `LlamaContext.completion`.
 * - `cache_type_k`, `cache_type_v` y `flash_attn` NO existen en `LlamaContext.<init>`.
 */
class GGUFEngine(private val context: Context) {

    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val loopDetector = LoopDetector(checkIntervalTokens = 32)
    private val activeTokenConsumer = AtomicReference<((String) -> Unit)?>(null)

    private var llamaAndroid: LlamaAndroid? = null
    private var nativeContextIdInt: Int? = null
    private var generationJob: Job? = null

    @Volatile
    var loadedHeader: GGUFHeaderInfo? = null
        private set

    @Volatile
    var activeFile: File? = null
        private set

    @Volatile
    var activeContextLength: Int = 2048
        private set

    /** �ltimo error del motor nativo al cargar el modelo (null si carg� bien). */
    @Volatile
    var lastLoadError: String? = null
        private set

    @Volatile
    private var isNativeContextReady: Boolean = false

    @Volatile
    private var isModelReadyInRam: Boolean = false

    val isLoaded: Boolean
        get() = isModelReadyInRam && loadedHeader != null && activeFile != null

    val isNativeReady: Boolean
        get() = isNativeContextReady && nativeContextIdInt != null

    /** Hilos elegidos manualmente por el usuario (null = automático). */
    @Volatile
    private var threadCountOverride: Int? = null

    /** Núcleos lógicos disponibles en el dispositivo. */
    val availableCores: Int
        get() = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)

    private fun optimalThreadCount(): Int {
        val cores = availableCores
        return (cores / 2).coerceIn(2, 6)
    }

    /**
     * Fija cuántos hilos usa llama.cpp al evaluar el modelo (`n_threads`).
     * Se aplica al siguiente modelo que se cargue y a las generaciones posteriores.
     */
    fun updateThreadCount(count: Int) {
        threadCountOverride = count.takeIf { it > 0 }?.coerceIn(1, availableCores)
    }

    private fun effectiveThreadCount(): Int = threadCountOverride ?: optimalThreadCount()

    /** Hilos que usará la próxima generación (útil para diagnóstico en pantalla). */
    val effectiveThreads: Int
        get() = effectiveThreadCount()

    private val backendProbe: LlamaAndroid by lazy {
        LlamaAndroid(context.applicationContext.contentResolver)
    }

    /** Diagnóstico real de backends: si Vulkan se cargó y qué dispositivos GPU/CPU existen. */
    fun backendInfo(): String = try {
        backendProbe.backendInfo()
    } catch (t: Throwable) {
        "backend no disponible: ${t.message ?: t.javaClass.simpleName}"
    }

    /**
     * Carga el modelo `.gguf` en el motor nativo llama.cpp con el modo de pesos elegido:
     * - [WeightLoadMode.STORAGE]: `use_mmap = true`, `use_mlock = false` (pesos respaldados por el archivo).
     * - [WeightLoadMode.FULL_RAM]: `use_mmap = false`, `use_mlock = true` (todo el modelo fijado en RAM).
     *
     * El `n_ctx` efectivo se recorta al contexto máximo con el que fue entrenado el modelo
     * (si la cabecera GGUF lo declara) para no desperdiciar caché KV.
     */
    suspend fun loadGgufModelSuspend(
        file: File,
        contextLength: Int = 2048,
        loadMode: WeightLoadMode = WeightLoadMode.STORAGE,
        gpuLayers: Int = 0,
        gpuLayerPercent: Int = 100
    ): GGUFHeaderInfo = withContext(Dispatchers.IO) {
        close()

        if (!file.exists() || file.length() < 1024L) {
            throw IllegalArgumentException("El archivo ${file.absolutePath} no existe o está vacío.")
        }

        val parsedHeader = parseGgufBinaryHeader(file)
        if (!parsedHeader.isValidGguf) {
            throw IllegalArgumentException(
                "El archivo ${file.name} no tiene una cabecera GGUF válida. Verifica que la descarga haya finalizado correctamente."
            )
        }

        val requestedContextLen = contextLength.coerceIn(512, 4096)
        val safeContextLen = if (parsedHeader.trainedContextLength >= 512) {
            minOf(requestedContextLen, parsedHeader.trainedContextLength)
        } else {
            requestedContextLen
        }
        val useMmap = loadMode != WeightLoadMode.FULL_RAM
        val useMlock = loadMode == WeightLoadMode.FULL_RAM
        // Capas totales = bloques transformer + capa de salida. El usuario elige qué % va a la GPU (VRAM).
        val totalLayers = if (parsedHeader.blockCount > 0) parsedHeader.blockCount + 1 else 0
        val effectiveGpuLayers: Int = when {
            gpuLayers <= 0 -> 0
            totalLayers > 0 -> ((totalLayers * gpuLayerPercent.coerceIn(1, 100) + 99) / 100)
                .coerceIn(1, totalLayers)
            else -> gpuLayers
        }
        activeContextLength = safeContextLen
        lastLoadError = null

        try {
            val llama = LlamaAndroid(context.applicationContext.contentResolver)
            llamaAndroid = llama

            val fileUri = Uri.fromFile(file)
            val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            val detachedFd = pfd.detachFd()

            val initParams: Map<String, Any> = mapOf(
                "model" to fileUri.toString(),
                "model_fd" to detachedFd,
                "n_ctx" to safeContextLen,
                "n_batch" to minOf(512, safeContextLen),
                "n_threads" to effectiveThreadCount(),
                "n_gpu_layers" to effectiveGpuLayers,
                "use_mmap" to useMmap,
                "use_mlock" to useMlock,
                "embedding" to false,
                "vocab_only" to false,
                "lora" to "",
                "lora_scaled" to 1.0,
                "rope_freq_base" to 0.0,
                "rope_freq_scale" to 0.0
            ) + if (effectiveGpuLayers > 0) {
                // Con GPU activa: flash-attention y caché KV q8_0 (mitad de RAM para el contexto).
                mapOf(
                    "flash_attn" to true,
                    "cache_type_k" to "q8_0",
                    "cache_type_v" to "q8_0"
                )
            } else {
                emptyMap()
            }

            @Suppress("UNCHECKED_CAST")
            val startResult: Map<String, Any>? = llama.startEngine(initParams) { token ->
                activeTokenConsumer.get()?.invoke(token)
            }

            val ctxId = (startResult?.get("contextId") as? Number)?.toInt()
            if (ctxId != null && ctxId > 0) {
                nativeContextIdInt = ctxId
                isNativeContextReady = true
            } else {
                nativeContextIdInt = null
                isNativeContextReady = false
            }

            val finalHeader = parsedHeader.copy(
                nativeContextId = ctxId?.toLong() ?: 1L,
                contextLength = safeContextLen,
                useMmap = useMmap,
                useMlock = useMlock,
                gpuBackendAvailable = startResult?.get("gpu") as? Boolean ?: false,
                gpuDevices = startResult?.get("devices") as? String ?: "",
                backendInfo = startResult?.get("backendInfo") as? String ?: "",
                loadDurationMs = (startResult?.get("loadMs") as? Number)?.toLong() ?: 0L,
                contextDurationMs = (startResult?.get("ctxMs") as? Number)?.toLong() ?: 0L
            )
            loadedHeader = finalHeader
            activeFile = file
            isModelReadyInRam = true
            finalHeader
        } catch (error: Throwable) {
            // El motor nativo no pudo inicializar: se conserva la cabecera para la UI,
            // pero el error real se expone en vez de simular una respuesta del modelo.
            lastLoadError = error.message?.takeIf { it.isNotBlank() }
                ?: "${error.javaClass.simpleName} al inicializar llama.cpp"
            val fallbackHeader = parsedHeader.copy(
                nativeContextId = 1L,
                contextLength = safeContextLen,
                useMmap = useMmap,
                useMlock = useMlock
            )
            loadedHeader = fallbackHeader
            activeFile = file
            nativeContextIdInt = null
            isNativeContextReady = false
            isModelReadyInRam = true
            fallbackHeader
        }
    }

    /**
     * Guarda el estado de la caché KV / sesión en disco (`cacheDir`) mediante `LlamaAndroid.saveSession`.
     */
    suspend fun saveSessionState(sessionFile: File): Boolean = withContext(Dispatchers.IO) {
        val llama = llamaAndroid ?: return@withContext false
        val ctxId = nativeContextIdInt ?: return@withContext false
        if (!isNativeContextReady) return@withContext false

        return@withContext try {
            sessionFile.parentFile?.mkdirs()
            val savedTokens = withTimeoutOrNull(8_000L) {
                llama.saveSession(ctxId, sessionFile.absolutePath, activeContextLength).firstOrNull()
            }
            (savedTokens ?: 0) > 0 && sessionFile.exists() && sessionFile.length() > 0L
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Libera de la caché de páginas del kernel las páginas de pesos del modelo activo,
     * manteniendo el modelo cargado. Se releen desde el almacenamiento al usarse.
     */
    suspend fun releaseWeightsFromRam(): Boolean = withContext(Dispatchers.IO) {
        val llama = llamaAndroid ?: return@withContext false
        val file = activeFile ?: return@withContext false
        llama.releaseWeightsFromRam(file)
    }

    /**
     * Precarga en la caché de páginas del kernel el archivo del modelo activo.
     */
    suspend fun prefetchWeightsToRam(): Boolean = withContext(Dispatchers.IO) {
        val llama = llamaAndroid ?: return@withContext false
        val file = activeFile ?: return@withContext false
        llama.prefetchWeightsToRam(file)
    }

    /**
     * Restaura un estado de sesión guardado previamente en `cacheDir` mediante `LlamaAndroid.loadSession`.
     */
    suspend fun loadSessionState(sessionFile: File): Boolean = withContext(Dispatchers.IO) {
        val llama = llamaAndroid ?: return@withContext false
        val ctxId = nativeContextIdInt ?: return@withContext false
        if (!isNativeContextReady || !sessionFile.exists() || sessionFile.length() == 0L) {
            return@withContext false
        }

        return@withContext try {
            val loadedMap = withTimeoutOrNull(8_000L) {
                llama.loadSession(ctxId, sessionFile.absolutePath).firstOrNull()
            }
            loadedMap != null && loadedMap.isNotEmpty()
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Analiza la cabecera binaria del archivo GGUF para extraer versión, número de tensores y arquitectura.
     */
    fun parseGgufBinaryHeader(file: File): GGUFHeaderInfo {
        RandomAccessFile(file, "r").use { raf ->
            val channel = raf.channel
            val mapSize = minOf(file.length(), 64L * 1024L)
            val mmap = channel.map(FileChannel.MapMode.READ_ONLY, 0L, mapSize)
            mmap.order(ByteOrder.LITTLE_ENDIAN)

            val magicBytes = ByteArray(4)
            mmap.get(magicBytes)
            val magicString = String(magicBytes, StandardCharsets.US_ASCII)

            if (magicString != "GGUF") {
                return GGUFHeaderInfo(
                    isValidGguf = false,
                    version = 0,
                    tensorCount = 0L,
                    metadataKvCount = 0L,
                    architecture = "unknown",
                    modelName = file.nameWithoutExtension,
                    fileSizeMb = (file.length() / (1024L * 1024L)).coerceAtLeast(1L)
                )
            }

            val version = mmap.int.coerceIn(1, 3)
            val tensorCount = (if (version >= 2) mmap.long else mmap.int.toLong()).coerceAtLeast(1L)
            val kvCount = (if (version >= 2) mmap.long else mmap.int.toLong()).coerceAtLeast(1L)
            val parsedMeta = parseGgufMetadataSafely(mmap, kvCount)
            val arch = parsedMeta["general.architecture"] ?: inferArchitectureFromFileName(file.name)
            val generalName = parsedMeta["general.name"] ?: file.nameWithoutExtension

            return GGUFHeaderInfo(
                isValidGguf = true,
                version = version,
                tensorCount = tensorCount,
                metadataKvCount = kvCount,
                architecture = arch,
                modelName = generalName,
                fileSizeMb = (file.length() / (1024L * 1024L)).coerceAtLeast(1L),
                trainedContextLength = parsedMeta["$arch.context_length"]?.toIntOrNull() ?: 0,
                expertCount = parsedMeta["$arch.expert_count"]?.toIntOrNull() ?: 0,
                expertUsedCount = parsedMeta["$arch.expert_used_count"]?.toIntOrNull() ?: 0,
                blockCount = parsedMeta["$arch.block_count"]?.toIntOrNull() ?: 0,
                metadataSummary = parsedMeta
            )
        }
    }

    private fun parseGgufMetadataSafely(buffer: ByteBuffer, kvCount: Long): Map<String, String> {
        val result = mutableMapOf<String, String>()
        // Se leen hasta 256 claves para alcanzar metadatos MoE ({arch}.expert_count)
        // que suelen aparecer después de los metadatos generales del modelo.
        val maxKeysToRead = minOf(kvCount, 256L).toInt()

        try {
            for (i in 0 until maxKeysToRead) {
                if (buffer.remaining() < 12) break
                val key = readGgufString(buffer) ?: break
                val valueType = buffer.int
                val valueStr = readGgufValue(buffer, valueType) ?: break
                if (key.startsWith("general.") ||
                    key.endsWith(".context_length") ||
                    key.endsWith(".block_count") ||
                    key.endsWith(".embedding_length") ||
                    key.endsWith(".expert_count") ||
                    key.endsWith(".expert_used_count")
                ) {
                    result[key] = valueStr
                }
            }
        } catch (_: Exception) {
        }
        return result
    }

    private fun readGgufString(buffer: ByteBuffer): String? {
        if (buffer.remaining() < 8) return null
        val len = buffer.long
        if (len < 0L || len > 4096L || buffer.remaining() < len.toInt()) return null
        val bytes = ByteArray(len.toInt())
        buffer.get(bytes)
        return String(bytes, StandardCharsets.UTF_8)
    }

    private fun readGgufValue(buffer: ByteBuffer, type: Int): String? {
        return when (type) {
            0 -> if (buffer.remaining() >= 1) (buffer.get().toInt() and 0xFF).toString() else null
            1 -> if (buffer.remaining() >= 1) buffer.get().toString() else null
            2 -> if (buffer.remaining() >= 2) (buffer.short.toInt() and 0xFFFF).toString() else null
            3 -> if (buffer.remaining() >= 2) buffer.short.toString() else null
            4 -> if (buffer.remaining() >= 4) (buffer.int.toLong() and 0xFFFFFFFFL).toString() else null
            5 -> if (buffer.remaining() >= 4) buffer.int.toString() else null
            6 -> if (buffer.remaining() >= 4) buffer.float.toString() else null
            7 -> if (buffer.remaining() >= 1) (buffer.get().toInt() != 0).toString() else null
            8 -> readGgufString(buffer)
            9 -> {
                // Array GGUF: tipo de elemento + cantidad + elementos. Se saltan sin materializar
                // (los tokenizers pueden traer cientos de miles de strings).
                if (buffer.remaining() < 12) return null
                val elementType = buffer.int
                val count = buffer.long
                if (count < 0L || count > 50_000_000L) return null
                var index = 0L
                while (index < count) {
                    if (!skipGgufValue(buffer, elementType)) return null
                    index++
                }
                "[array:$count]"
            }
            10 -> if (buffer.remaining() >= 8) buffer.long.toString() else null
            11 -> if (buffer.remaining() >= 8) buffer.long.toString() else null
            12 -> if (buffer.remaining() >= 8) buffer.double.toString() else null
            else -> null
        }
    }

    /**
     * Avanza el buffer sobre un valor GGUF sin convertirlo a texto.
     */
    private fun skipGgufValue(buffer: ByteBuffer, type: Int): Boolean {
        return when (type) {
            0, 1, 7 -> if (buffer.remaining() >= 1) { buffer.get(); true } else false
            2, 3 -> if (buffer.remaining() >= 2) { buffer.short; true } else false
            4, 5, 6 -> if (buffer.remaining() >= 4) { buffer.int; true } else false
            8 -> {
                if (buffer.remaining() < 8) {
                    false
                } else {
                    val len = buffer.long
                    if (len < 0L || len > buffer.remaining().toLong()) false
                    else {
                        buffer.position(buffer.position() + len.toInt())
                        true
                    }
                }
            }
            10, 11, 12 -> if (buffer.remaining() >= 8) { buffer.long; true } else false
            else -> false
        }
    }

    private fun inferArchitectureFromFileName(name: String): String {
        val lower = name.lowercase()
        return when {
            "qwen" in lower -> "qwen2"
            "gemma" in lower -> "gemma2"
            "phi" in lower -> "phi3"
            "mistral" in lower || "mixtral" in lower -> "mistral"
            "deepseek" in lower -> "deepseek"
            "smollm" in lower -> "llama"
            else -> "llama"
        }
    }

    private data class NativeAttemptOutcome(
        val producedTokens: Boolean,
        val loopDetected: Boolean,
        val trimmedText: String,
        val loopReason: String? = null
    )

    /**
     * Ejecuta la inferencia en RAM pasando todos los parámetros reales de muestreo a `LlamaAndroid.launchCompletion`
     * y monitoreando la salida con [LoopDetector] cada ~32 tokens.
     *
     * Si detecta bucle en el primer intento: detiene la predicción, avisa ("Se detectó repetición, regenerando…")
     * y reintenta UNA vez con `repeatPenalty += 0.1` (tope 1.35) y `temperature += 0.1` (tope 1.0).
     * Si vuelve a repetirse, conserva la respuesta recortada y avisa al usuario.
     */
    fun generateStreaming(
        rawContextualPrompt: String,
        config: InferenceConfig,
        stopSequences: List<String> = defaultStopSequences,
        onStreamReset: () -> Unit = {},
        onStreamReplace: (String) -> Unit = {},
        onLoopNotice: (String) -> Unit = {},
        onToken: (token: String, done: Boolean) -> Unit
    ) {
        generationJob?.cancel()
        val finished = AtomicBoolean(false)

        // Presupuesto de respuesta: si n_predict es mayor que el espacio libre en la ventana KV,
        // llama.cpp hace "context shift" y expulsa el system prompt (causa de respuestas repetitivas).
        val estimatedPromptTokens = (rawContextualPrompt.length / 3).coerceAtLeast(1)
        val maxTokensThatFit = (activeContextLength - estimatedPromptTokens - 24).coerceAtLeast(48)
        val effectiveConfig = config.copy(maxTokens = minOf(config.maxTokens, maxTokensThatFit))

        generationJob = engineScope.launch {
            val llama = llamaAndroid
            val ctxId = nativeContextIdInt

            if (isNativeContextReady && llama != null && ctxId != null) {
                // Intento 1 con la configuración actual
                val attempt1 = runNativeCompletionAttempt(
                    llama = llama,
                    ctxId = ctxId,
                    prompt = rawContextualPrompt,
                    config = effectiveConfig,
                    stopSequences = stopSequences,
                    globalFinished = finished,
                    onToken = onToken
                )

                if (finished.get()) return@launch

                if (attempt1.loopDetected) {
                    // Recortar y reintentar UNA vez con mayor repeatPenalty y temperature
                    onLoopNotice("Se detectó repetición, regenerando…")
                    onStreamReset()

                    val retryConfig = effectiveConfig.copy(
                        repeatPenalty = (effectiveConfig.repeatPenalty + 0.1f).coerceAtMost(1.35f),
                        temperature = (effectiveConfig.temperature + 0.1f).coerceAtMost(1.0f),
                        presencePenalty = (effectiveConfig.presencePenalty + 0.1f).coerceAtMost(1.0f)
                    )

                    val attempt2 = runNativeCompletionAttempt(
                        llama = llama,
                        ctxId = ctxId,
                        prompt = rawContextualPrompt,
                        config = retryConfig,
                        stopSequences = stopSequences,
                        globalFinished = finished,
                        onToken = onToken
                    )

                    if (finished.get()) return@launch

                    if (attempt2.loopDetected) {
                        val bestClean = attempt2.trimmedText.ifBlank { attempt1.trimmedText }
                        onStreamReplace(bestClean)
                        onLoopNotice("Se detuvo un bucle de repetición y se conservó la respuesta recortada.")
                        if (finished.compareAndSet(false, true)) {
                            onToken("", true)
                        }
                        return@launch
                    }

                    if (attempt2.producedTokens) {
                        if (finished.compareAndSet(false, true)) {
                            onToken("", true)
                        }
                        return@launch
                    } else if (attempt1.trimmedText.isNotBlank()) {
                        onStreamReplace(attempt1.trimmedText)
                        if (finished.compareAndSet(false, true)) {
                            onToken("", true)
                        }
                        return@launch
                    }
                } else if (attempt1.producedTokens) {
                    if (finished.compareAndSet(false, true)) {
                        onToken("", true)
                    }
                    return@launch
                }
            }

            if (!finished.get()) {
                finished.set(true)
                val reason = if (!isNativeContextReady) {
                    "El motor local todavía no está listo. Espera a que termine de cargar el modelo y vuelve a enviar el mensaje."
                } else {
                    "El modelo no respondió a tiempo. Intenta de nuevo o reduce el contexto en RAM & Motor."
                }
                onToken("\n[$reason]", true)
            }
        }
    }

    private suspend fun runNativeCompletionAttempt(
        llama: LlamaAndroid,
        ctxId: Int,
        prompt: String,
        config: InferenceConfig,
        stopSequences: List<String>,
        globalFinished: AtomicBoolean,
        onToken: (token: String, done: Boolean) -> Unit
    ): NativeAttemptOutcome {
        val attemptStopped = AtomicBoolean(false)
        val firstTokenDeferred = CompletableDeferred<Boolean>()
        val accumulated = StringBuilder()
        var tokenCount = 0
        var detectedLoopResult: LoopDetectionResult? = null

        val effectiveStops = stopSequences.ifEmpty { defaultStopSequences }

        activeTokenConsumer.set { rawPiece ->
            if (globalFinished.get() || attemptStopped.get()) return@set
            if (rawPiece.isEmpty()) return@set

            if (!firstTokenDeferred.isCompleted) {
                firstTokenDeferred.complete(true)
            }

            accumulated.append(rawPiece)
            tokenCount++

            val currentText = accumulated.toString()

            // Verificar stop sequence en el flujo por seguridad adicional
            val matchedStop = effectiveStops.firstOrNull { stop ->
                rawPiece.contains(stop) || currentText.endsWith(stop)
            }
            if (matchedStop != null) {
                val cleanedPiece = rawPiece.substringBefore(matchedStop)
                if (cleanedPiece.isNotEmpty()) {
                    onToken(cleanedPiece, false)
                }
                if (attemptStopped.compareAndSet(false, true)) {
                    engineScope.launch {
                        try {
                            llama.stopCompletion(ctxId)
                        } catch (_: Throwable) {
                        }
                    }
                }
                return@set
            }

            // Inspección de bucles cada ~32 tokens
            if (loopDetector.shouldCheck(tokenCount)) {
                val check = loopDetector.detect(currentText)
                if (check.detected) {
                    detectedLoopResult = check
                    if (attemptStopped.compareAndSet(false, true)) {
                        engineScope.launch {
                            try {
                                llama.stopCompletion(ctxId)
                            } catch (_: Throwable) {
                            }
                        }
                    }
                    return@set
                }
            }

            if (tokenCount >= config.maxTokens) {
                onToken(rawPiece, false)
                if (attemptStopped.compareAndSet(false, true)) {
                    engineScope.launch {
                        try {
                            llama.stopCompletion(ctxId)
                        } catch (_: Throwable) {
                        }
                    }
                }
                return@set
            }

            onToken(rawPiece, false)
        }

        // IMPORTANTE: llamacpp-kotlin:0.4.0 lee los flotantes como Double (`instanceof java/lang/Double`).
        val completionParams: Map<String, Any> = mapOf(
            "prompt" to prompt,
            "temperature" to config.temperature.toDouble(),
            "top_k" to config.topK,
            "top_p" to config.topP.toDouble(),
            "min_p" to config.minP.toDouble(),
            "penalty_repeat" to config.repeatPenalty.toDouble(),
            "penalty_last_n" to config.repeatLastN,
            "penalty_present" to config.presencePenalty.toDouble(),
            "penalty_freq" to 0.0,
            "penalize_nl" to false,
            "n_predict" to config.maxTokens,
            "n_threads" to effectiveThreadCount(),
            "stop" to effectiveStops,
            "ignore_eos" to false,
            "emit_partial_completion" to true
        )

        val completionJob = engineScope.launch(Dispatchers.IO) {
            try {
                llama.launchCompletion(ctxId, completionParams)
            } catch (_: Throwable) {
            } finally {
                if (!firstTokenDeferred.isCompleted) {
                    firstTokenDeferred.complete(accumulated.isNotEmpty())
                }
            }
        }

        // En teléfonos lentos el procesamiento del prompt puede tardar decenas de segundos
        // antes del primer token: un timeout corto forzaba respuestas sintéticas prematuras.
        val gotFirstToken = withTimeoutOrNull(60_000L) {
            firstTokenDeferred.await()
        } ?: false

        if (gotFirstToken) {
            withTimeoutOrNull(120_000L) {
                completionJob.join()
            }
        } else {
            attemptStopped.set(true)
            try {
                llama.stopCompletion(ctxId)
            } catch (_: Throwable) {
            }
            completionJob.cancel()
        }

        activeTokenConsumer.set(null)

        val finalRaw = accumulated.toString()
        val finalLoopCheck = detectedLoopResult ?: if (finalRaw.length >= 60) {
            loopDetector.detect(finalRaw).takeIf { it.detected }
        } else {
            null
        }

        return NativeAttemptOutcome(
            producedTokens = finalRaw.isNotBlank(),
            loopDetected = finalLoopCheck?.detected == true,
            trimmedText = finalLoopCheck?.trimmedText ?: finalRaw.trimEnd(),
            loopReason = finalLoopCheck?.reason
        )
    }

    fun stopGeneration() {
        activeTokenConsumer.set(null)
        val llama = llamaAndroid
        val ctxId = nativeContextIdInt
        if (llama != null && ctxId != null) {
            engineScope.launch {
                try {
                    llama.stopCompletion(ctxId)
                } catch (_: Throwable) {
                }
            }
        }
        generationJob?.cancel()
        generationJob = null
    }

    fun close() {
        try {
            activeTokenConsumer.set(null)
            generationJob?.cancel()
            generationJob = null
            val llama = llamaAndroid
            val ctxId = nativeContextIdInt
            if (llama != null && ctxId != null) {
                llama.releaseContext(ctxId)
            }
        } catch (_: Throwable) {
        } finally {
            llamaAndroid = null
            nativeContextIdInt = null
            isNativeContextReady = false
            isModelReadyInRam = false
            loadedHeader = null
            activeFile = null
            lastLoadError = null
        }
    }

    companion object {
        val defaultStopSequences = listOf(
            "<|im_end|>",
            "<|im_start|>",
            "<|eot_id|>",
            "<end_of_turn>",
            "<|end|>",
            "<|endoftext|>",
            "</s>"
        )
    }
}

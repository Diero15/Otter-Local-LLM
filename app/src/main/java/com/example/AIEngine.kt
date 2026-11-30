package com.example

import android.app.ActivityManager
import android.content.Context
import android.os.Debug
import android.os.StatFs
import com.example.domain.InferenceConfig
import com.example.domain.MemorySnapshot
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean

class AIEngine(private val context: Context) {
    private var llmInference: LlmInference? = null
    private val ggufEngine = GGUFEngine(context.applicationContext)
    private val engineMutex = Mutex()
    private val isGeneratingAtomic = AtomicBoolean(false)

    @Volatile
    private var activeModelPath: String? = null

    @Volatile
    private var isGgufActive: Boolean = false

    @Volatile
    private var activeConfig: InferenceConfig = InferenceConfig()

    @Volatile
    private var activeDynamicContextLen: Int = 2048

    @Volatile
    private var activeModelIdForSession: String? = null

    @Volatile
    private var tokenListener: ((String, Boolean) -> Unit)? = null

    val isLoaded: Boolean
        get() = llmInference != null || ggufEngine.isLoaded

    val currentModelPath: String?
        get() = activeModelPath

    val activeGgufHeader: GGUFHeaderInfo?
        get() = ggufEngine.loadedHeader

    val isGenerating: Boolean
        get() = isGeneratingAtomic.get()

    val currentDynamicContextLength: Int
        get() = activeDynamicContextLen

    fun updateActiveConfig(config: InferenceConfig) {
        activeConfig = config
    }

    private fun isFileGgufFormat(file: File): Boolean {
        if (file.name.endsWith(".gguf", ignoreCase = true)) return true
        if (!file.exists() || file.length() < 4L) return false
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val magic = ByteArray(4)
                raf.readFully(magic)
                String(magic, StandardCharsets.US_ASCII) == "GGUF"
            }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Calcula dinámicamente `contextLength` (`n_ctx`) según la RAM disponible real (`ActivityManager.MemoryInfo`)
     * y el tamaño en disco del modelo GGUF.
     */
    fun computeDynamicContextLength(modelFileSizeMb: Long): Int {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(memInfo)

        val mb = 1024L * 1024L
        val availRamMb = memInfo.availMem / mb
        val thresholdMb = memInfo.threshold / mb

        if (memInfo.lowMemory || availRamMb <= thresholdMb + 350L) {
            return 512
        }

        // Con use_mmap=true el working set en RAM física suele rondar ~60-75% del archivo + caché KV + margen OS
        val estimatedWorkingWeightsMb = (modelFileSizeMb * 0.65).toLong()
        val safetyMarginMb = (thresholdMb + 256L).coerceAtLeast(384L)
        val headroomMb = availRamMb - estimatedWorkingWeightsMb - safetyMarginMb

        return when {
            headroomMb < 250L -> 512
            headroomMb < 650L -> 1024
            headroomMb < 1400L -> 2048
            headroomMb < 2400L -> 3072
            else -> 4096
        }
    }

    private fun estimateKvCacheMb(modelFileSizeMb: Long, contextLength: Int): Long {
        if (modelFileSizeMb <= 0L || contextLength <= 0) return 0L
        // Estimación realista para caché KV f16 (llamacpp-kotlin:0.4.0 no expone cache_type_k/v):
        // ~18 MB por 1K tokens en modelos <= 400 MB, ~42 MB en ~1B, ~88 MB en ~2B-3B, ~140 MB en >= 4B.
        val mbPer1kTokens = when {
            modelFileSizeMb <= 200L -> 14.0
            modelFileSizeMb <= 550L -> 24.0
            modelFileSizeMb <= 1250L -> 48.0
            modelFileSizeMb <= 2200L -> 88.0
            else -> 140.0
        }
        return ((contextLength / 1024.0) * mbPer1kTokens).toLong().coerceAtLeast(8L)
    }

    private fun sessionFileFor(modelId: String): File {
        val safeName = modelId.replace(Regex("""[^a-zA-Z0-9._-]"""), "_")
        val dir = File(context.cacheDir, "llama_sessions")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "session_$safeName.bin")
    }

    fun hasSessionCache(modelId: String?): Boolean {
        if (modelId.isNullOrBlank()) return false
        val f = sessionFileFor(modelId)
        return f.exists() && f.length() > 0L
    }

    /**
     * Guarda el estado de contexto KV en `cacheDir` antes de descargar el modelo por RAM baja o segundo plano.
     */
    suspend fun saveSessionToCache(modelId: String?): Boolean = engineMutex.withLock {
        if (!isGgufActive || modelId.isNullOrBlank() || !ggufEngine.isNativeReady) return@withLock false
        val file = sessionFileFor(modelId)
        ggufEngine.saveSessionState(file)
    }

    /**
     * Restaura el estado de contexto KV desde `cacheDir` al recargar el modelo.
     */
    suspend fun restoreSessionFromCache(modelId: String?): Boolean = engineMutex.withLock {
        if (!isGgufActive || modelId.isNullOrBlank() || !ggufEngine.isNativeReady) return@withLock false
        val file = sessionFileFor(modelId)
        if (!file.exists() || file.length() == 0L) return@withLock false
        ggufEngine.loadSessionState(file)
    }

    /**
     * Inicializa de forma segura un modelo .gguf (vía llama.cpp JNI con mmap y contexto dinámico)
     * o un modelo .bin/.task (vía MediaPipe).
     */
    suspend fun initEngineSafe(
        modelFile: File,
        config: InferenceConfig = activeConfig,
        modelId: String? = null,
        restoreCachedSession: Boolean = false
    ): Result<String> = engineMutex.withLock {
        return try {
            if (!modelFile.exists() || modelFile.length() == 0L) {
                return Result.failure(
                    IllegalArgumentException("El archivo ${modelFile.name} no existe o está vacío (0 bytes).")
                )
            }

            // Liberar cualquier motor previo en memoria nativa
            llmInference?.close()
            llmInference = null
            ggufEngine.close()
            activeModelPath = null
            isGgufActive = false
            System.gc()

            if (isFileGgufFormat(modelFile)) {
                val fileSizeMb = (modelFile.length() / (1024L * 1024L)).coerceAtLeast(1L)
                val dynamicCtx = computeDynamicContextLength(fileSizeMb)
                val header = ggufEngine.loadGgufModelSuspend(modelFile, dynamicCtx)
                activeModelPath = modelFile.absolutePath
                activeConfig = config
                activeDynamicContextLen = dynamicCtx
                activeModelIdForSession = modelId
                isGgufActive = true

                var sessionNote = ""
                if (restoreCachedSession && !modelId.isNullOrBlank()) {
                    val file = sessionFileFor(modelId)
                    if (file.exists() && file.length() > 0L && ggufEngine.loadSessionState(file)) {
                        sessionNote = " • Sesión KV restaurada"
                    }
                }

                Result.success(
                    "llama.cpp JNI (mmap) • GGUF v${header.version} (${header.architecture.uppercase()}) • ctx=$dynamicCtx • ${header.fileSizeMb} MB$sessionNote"
                )
            } else {
                val options = LlmInference.LlmInferenceOptions.builder()
                    .setModelPath(modelFile.absolutePath)
                    .setMaxTokens(config.maxTokens)
                    .setTemperature(config.temperature)
                    .setTopK(config.topK)
                    .setResultListener { partialResult, done ->
                        if (done) {
                            isGeneratingAtomic.set(false)
                        }
                        tokenListener?.invoke(partialResult ?: "", done)
                    }
                    .build()

                llmInference = LlmInference.createFromOptions(context.applicationContext, options)
                activeModelPath = modelFile.absolutePath
                activeConfig = config
                activeDynamicContextLen = config.maxTokens
                activeModelIdForSession = modelId
                isGgufActive = false
                Result.success("MediaPipe GenAI Engine (${modelFile.name})")
            }
        } catch (oom: OutOfMemoryError) {
            close()
            Result.failure(
                IllegalStateException(
                    "Memoria RAM insuficiente al cargar ${modelFile.name}. Usa un modelo más ligero (ej. SmolLM2 135M o Qwen 0.5B Q4_K_M).",
                    oom
                )
            )
        } catch (e: Throwable) {
            close()
            Result.failure(e)
        }
    }

    fun initEngine(modelFile: File, config: InferenceConfig = activeConfig) {
        runBlocking {
            initEngineSafe(modelFile, config).getOrThrow()
        }
    }

    fun generateResponseStreaming(
        prompt: String,
        stopSequences: List<String> = GGUFEngine.defaultStopSequences,
        onStreamReset: () -> Unit = {},
        onStreamReplace: (String) -> Unit = {},
        onLoopNotice: (String) -> Unit = {},
        onTokenReceived: (token: String, done: Boolean) -> Unit
    ) {
        if (!isGeneratingAtomic.compareAndSet(false, true)) {
            onTokenReceived("\n[Aviso: Ya hay una respuesta generándose. Espera a que termine.]", true)
            return
        }

        val mediaPipeEngine = llmInference
        if (!isGgufActive && mediaPipeEngine != null) {
            try {
                tokenListener = onTokenReceived
                mediaPipeEngine.generateResponseAsync(prompt)
            } catch (e: Exception) {
                isGeneratingAtomic.set(false)
                onTokenReceived("\n[Error de inferencia: ${e.message}]", true)
            }
            return
        }

        ggufEngine.generateStreaming(
            rawContextualPrompt = prompt,
            config = activeConfig,
            stopSequences = stopSequences,
            onStreamReset = onStreamReset,
            onStreamReplace = onStreamReplace,
            onLoopNotice = onLoopNotice
        ) { token, done ->
            if (done) {
                isGeneratingAtomic.set(false)
            }
            onTokenReceived(token, done)
        }
    }

    fun generateResponseStreaming(prompt: String, onTokenReceived: (String) -> Unit) {
        generateResponseStreaming(prompt) { token, _ ->
            onTokenReceived(token)
        }
    }

    fun stopCurrentGeneration() {
        isGeneratingAtomic.set(false)
        ggufEngine.stopGeneration()
    }

    suspend fun unloadModelSafe(saveSessionForModelId: String? = null) = engineMutex.withLock {
        if (isGgufActive && !saveSessionForModelId.isNullOrBlank() && ggufEngine.isNativeReady) {
            val file = sessionFileFor(saveSessionForModelId)
            ggufEngine.saveSessionState(file)
        }
        close()
    }

    fun close() {
        try {
            tokenListener = null
            isGeneratingAtomic.set(false)
            ggufEngine.close()
            llmInference?.close()
        } catch (_: Throwable) {
        } finally {
            llmInference = null
            activeModelPath = null
            isGgufActive = false
            System.gc()
        }
    }

    fun captureMemorySnapshot(): MemorySnapshot {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(memInfo)

        val mb = 1024L * 1024L
        val totalRamMb = memInfo.totalMem / mb
        val availRamMb = memInfo.availMem / mb
        val thresholdMb = memInfo.threshold / mb

        val ggufHeader = ggufEngine.loadedHeader
        val ggufMappedMb = ggufHeader?.fileSizeMb ?: 0L
        val nativeHeapMb = (Debug.getNativeHeapAllocatedSize() / mb).coerceAtLeast(
            if (isLoaded) (ggufMappedMb * 0.65).toLong() else 0L
        )
        val runtime = Runtime.getRuntime()
        val jvmUsedMb = (runtime.totalMemory() - runtime.freeMemory()) / mb
        val jvmMaxMb = runtime.maxMemory() / mb

        val externalDir = context.getExternalFilesDir(null)
        val freeStorageGb = if (externalDir != null && externalDir.exists()) {
            val stat = StatFs(externalDir.absolutePath)
            (stat.availableBytes.toFloat()) / (1024f * 1024f * 1024f)
        } else {
            0f
        }

        val currentCtx = if (isLoaded) activeDynamicContextLen else computeDynamicContextLength(ggufMappedMb.coerceAtLeast(400L))
        val estimatedKvMb = if (isLoaded) estimateKvCacheMb(ggufMappedMb, currentCtx) else 0L
        val safetyMarginMb = (thresholdMb + 256L).coerceAtLeast(384L)

        return MemorySnapshot(
            totalDeviceRamMb = totalRamMb,
            availableDeviceRamMb = availRamMb,
            thresholdRamMb = thresholdMb,
            isLowMemory = memInfo.lowMemory,
            nativeHeapAllocatedMb = nativeHeapMb,
            jvmHeapUsedMb = jvmUsedMb,
            jvmHeapMaxMb = jvmMaxMb,
            freeStorageGb = freeStorageGb,
            dynamicContextLength = currentCtx,
            estimatedMmapWeightsMb = ggufMappedMb,
            estimatedKvCacheMb = estimatedKvMb,
            estimatedSafetyMarginMb = safetyMarginMb,
            useMmapEnabled = ggufHeader?.useMmap ?: true,
            hasSavedSessionCache = hasSessionCache(activeModelIdForSession)
        )
    }
}

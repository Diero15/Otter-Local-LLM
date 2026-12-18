package com.example

import android.app.ActivityManager
import android.content.Context
import android.os.Debug
import android.os.StatFs
import com.example.domain.InferenceConfig
import com.example.domain.MemorySnapshot
import com.example.domain.WeightLoadMode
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
    private var activeLoadMode: WeightLoadMode = WeightLoadMode.STORAGE

    // Caché de residencia real (smaps es costoso de leer en cada refresco de telemetría)
    private val residencyLock = Any()
    private var cachedResidency: ModelResidency? = null
    private var cachedResidencyAtMs = 0L
    private var cachedResidencyPath: String? = null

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

    /** true si el contexto nativo de llama.cpp está realmente inicializado. */
    val isNativeGgufReady: Boolean
        get() = ggufEngine.isNativeReady

    /** Error real del último intento de carga nativa (null si cargó bien). */
    val lastEngineError: String?
        get() = ggufEngine.lastLoadError

    val currentDynamicContextLength: Int
        get() = activeDynamicContextLen

    fun updateActiveConfig(config: InferenceConfig) {
        activeConfig = config
    }

    /**
     * Modo de carga de pesos solicitado por el usuario. Se aplica al próximo modelo que se cargue
     * y también ajusta el presupuesto de contexto mientras el motor está activo.
     */
    fun updateLoadMode(mode: WeightLoadMode) {
        activeLoadMode = mode
    }

    /** Hilos de CPU para inferencia (`n_threads`). Se aplica al siguiente modelo y a las generaciones. */
    fun updateThreadCount(count: Int) {
        ggufEngine.updateThreadCount(count)
    }

    /** Núcleos lógicos del dispositivo, para el selector de hilos. */
    val availableCores: Int
        get() = ggufEngine.availableCores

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
     * Calcula dinámicamente `contextLength` (`n_ctx`) según la RAM disponible real (`ActivityManager.MemoryInfo`),
     * el tamaño en disco del modelo GGUF y el [WeightLoadMode] elegido:
     *
     * - `FULL_RAM`: hay que reservar el archivo completo (se copia a RAM anónima y se fija con mlock).
     * - `STORAGE`: los pesos son páginas de archivo descartables por el kernel; solo se reserva una
     *   fracción caliente para el page cache y el resto queda para caché KV + margen del sistema.
     */
    fun computeDynamicContextLength(
        modelFileSizeMb: Long,
        loadMode: WeightLoadMode = activeLoadMode
    ): Int {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(memInfo)

        val mb = 1024L * 1024L
        val availRamMb = memInfo.availMem / mb
        val thresholdMb = memInfo.threshold / mb

        if (memInfo.lowMemory || availRamMb <= thresholdMb + 350L) {
            return 512
        }

        val estimatedWorkingWeightsMb = when (loadMode) {
            // Pesos + buffers nativos de llama.cpp (decodificadores, tensores temporales)
            WeightLoadMode.FULL_RAM -> modelFileSizeMb + (modelFileSizeMb / 10L)
            // Páginas mmap calientes: el kernel puede descartarlas cuando necesita RAM para la caché KV
            WeightLoadMode.STORAGE -> (modelFileSizeMb * 0.15).toLong().coerceAtMost(512L)
        }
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
        restoreCachedSession: Boolean = false,
        loadMode: WeightLoadMode = activeLoadMode,
        gpuLayers: Int = 0,
        gpuLayerPercent: Int = 100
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
                activeLoadMode = loadMode
                val dynamicCtx = computeDynamicContextLength(fileSizeMb, loadMode)
                val header = ggufEngine.loadGgufModelSuspend(
                    modelFile, dynamicCtx, loadMode, gpuLayers, gpuLayerPercent
                )
                activeModelPath = modelFile.absolutePath
                activeConfig = config
                activeDynamicContextLen = header.contextLength
                activeModelIdForSession = modelId
                isGgufActive = true

                var sessionNote = ""
                if (restoreCachedSession && !modelId.isNullOrBlank()) {
                    val file = sessionFileFor(modelId)
                    if (file.exists() && file.length() > 0L && ggufEngine.loadSessionState(file)) {
                        sessionNote = " • Sesión KV restaurada"
                    }
                }

                val modeNote = if (header.useMmap) "mmap" else "mlock"
                val totalLayers = if (header.blockCount > 0) header.blockCount + 1 else 0
                val offloadLayers = if (gpuLayers > 0 && totalLayers > 0) {
                    ((totalLayers * gpuLayerPercent.coerceIn(1, 100) + 99) / 100).coerceIn(1, totalLayers)
                } else gpuLayers
                val gpuNote = if (gpuLayers > 0) {
                    if (header.gpuBackendAvailable) " • GPU Vulkan ($offloadLayers/$totalLayers capas)"
                    else " • GPU pedida, pero Vulkan no está disponible (CPU)"
                } else " • CPU"
                val moeNote = if (header.isMoe) {
                    " • MoE ${header.expertCount} expertos (${header.expertUsedCount.coerceAtLeast(1)} activos)"
                } else ""
                val nativeNote = if (!ggufEngine.isNativeReady) " • ⚠️ motor nativo no inicializado" else ""
                val devicesNote = if (header.gpuDevices.isNotBlank()) " • ${header.gpuDevices}" else ""
                val threadsNote = " • ${ggufEngine.effectiveThreads} hilos"
                val timeNote = if (header.loadDurationMs > 0L || header.contextDurationMs > 0L) {
                    " • carga ${header.loadDurationMs} ms + contexto ${header.contextDurationMs} ms"
                } else ""
                Result.success(
                    "llama.cpp JNI ($modeNote$gpuNote$devicesNote$threadsNote) • GGUF v${header.version} (${header.architecture.uppercase()}) • ctx=${header.contextLength}$moeNote • ${header.fileSizeMb} MB$timeNote$sessionNote$nativeNote"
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

    /**
     * Descarta los pesos de la caché de páginas (siguen en ROM) manteniendo el modelo cargado.
     */
    suspend fun releaseWeightsFromRam(): Boolean = engineMutex.withLock {
        ggufEngine.releaseWeightsFromRam()
    }

    /**
     * Precarga el archivo del modelo en la caché de páginas para acelerar la siguiente respuesta.
     */
    suspend fun prefetchWeightsToRam(): Boolean = engineMutex.withLock {
        ggufEngine.prefetchWeightsToRam()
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

    /**
     * Residencia real de los pesos del modelo activo (RAM vs almacenamiento) con caché de 2 s
     * para no releer `/proc/self/smaps` en cada refresco de la telemetría.
     */
    private fun currentModelResidency(): ModelResidency? {
        val file = ggufEngine.activeFile ?: return null
        synchronized(residencyLock) {
            val now = System.currentTimeMillis()
            if (cachedResidencyPath == file.absolutePath && now - cachedResidencyAtMs < 2_000L) {
                return cachedResidency
            }
            val fresh = ResidencyTelemetry.readForModel(file)
            cachedResidency = fresh
            cachedResidencyAtMs = now
            cachedResidencyPath = file.absolutePath
            return fresh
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

        val currentCtx = if (isLoaded) activeDynamicContextLen else computeDynamicContextLength(ggufMappedMb.coerceAtLeast(400L), activeLoadMode)
        val estimatedKvMb = if (isLoaded) estimateKvCacheMb(ggufMappedMb, currentCtx) else 0L
        val safetyMarginMb = (thresholdMb + 256L).coerceAtLeast(384L)
        val residency = if (isLoaded) currentModelResidency() else null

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
            hasSavedSessionCache = hasSessionCache(activeModelIdForSession),
            isMoeModel = ggufHeader?.isMoe == true,
            expertCount = ggufHeader?.expertCount ?: 0,
            expertUsedCount = ggufHeader?.expertUsedCount ?: 0,
            trainedContextLength = ggufHeader?.trainedContextLength ?: 0,
            modelResidentMb = residency?.residentMb ?: 0L,
            modelStorageBackedMb = residency?.storageBackedMb ?: 0L,
            modelInRamRatio = residency?.inRamRatio ?: 0f,
            gpuBackendAvailable = ggufHeader?.gpuBackendAvailable == true,
            gpuDevices = ggufHeader?.gpuDevices ?: "",
            modelLayerCount = ggufHeader?.blockCount ?: 0,
            backendInfo = ggufEngine.backendInfo()
        )
    }
}

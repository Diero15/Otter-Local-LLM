package org.nehuatl.llamacpp

import android.content.ContentResolver
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Reemplazo de la clase `LlamaAndroid` de llamacpp-kotlin:0.4.0 sobre nuestro
 * propio JNI (`libotterllama.so` + llama.cpp con backend Vulkan).
 *
 * Mantiene el mismo paquete y las mismas firmas publicas que usa GGUFEngine:
 * startEngine, launchCompletion, stopCompletion, saveSession, loadSession y releaseContext.
 */
class LlamaAndroid(val resolver: ContentResolver) {

    companion object {
        private const val NAME = "OtterLlama"
        private const val LIB_NAME = "otterllama"

        @Volatile
        private var nativeInitialized = false

        init {
            Log.d(NAME, "Primary ABI: ${Build.SUPPORTED_ABIS[0]}")
            System.loadLibrary(LIB_NAME)
        }
    }

    // ---------------------------------------------------------------------
    // Native methods (implemented in _gpu_build/jni/otter_llama.cpp)
    // ---------------------------------------------------------------------

    private external fun init(nativeLibDir: String)

    private external fun startEngineNative(
        params: Map<String, Any>,
        tokenCallback: (String) -> Unit
    ): Map<String, Any>?

    private external fun launchCompletionNative(
        id: Int,
        params: Map<String, Any>
    ): Map<String, Any>?

    private external fun stopCompletionNative(id: Int)

    private external fun saveSessionNative(id: Int, path: String, size: Int): Int

    private external fun loadSessionNative(id: Int, path: String): Map<String, Any>

    private external fun releaseContextNative(id: Int)

    private external fun dropModelPageCacheNative(fd: Int, length: Long): Boolean

    private external fun prefetchModelNative(fd: Int, length: Long): Boolean

    private external fun backendInfoNative(): String

    // ---------------------------------------------------------------------
    // Public API (same signatures as llamacpp-kotlin:0.4.0)
    // ---------------------------------------------------------------------

    fun startEngine(
        params: Map<String, Any>,
        tokenCallback: ((String) -> Unit)
    ): Map<String, Any>? {
        return try {
            ensureNativeInitialized(params)
            val modelRef = params["model"] as? String
            if (modelRef != null && !isGGUF(Uri.parse(modelRef))) {
                throw IllegalArgumentException("File is not in GGUF format")
            }
            startEngineNative(params, tokenCallback)
        } catch (e: Exception) {
            Log.e(NAME, "Error initializing context", e)
            null
        }
    }

    fun launchCompletion(id: Int, params: Map<String, Any>): Map<String, Any>? {
        return try {
            val result = launchCompletionNative(id, params)
            if (result != null && result.containsKey("error")) {
                Log.e(NAME, "Completion error: ${result["error"]}")
                null
            } else {
                result
            }
        } catch (e: Exception) {
            Log.e(NAME, "Error during completion", e)
            null
        }
    }

    suspend fun stopCompletion(id: Int) = withContext(Dispatchers.IO) {
        try {
            stopCompletionNative(id)
        } catch (e: Exception) {
            Log.e(NAME, "Error stopping completion", e)
        }
    }

    fun saveSession(id: Int, path: String, size: Int): Flow<Int> = flow {
        try {
            emit(saveSessionNative(id, path, size))
        } catch (e: Exception) {
            Log.e(NAME, "Error saving session", e)
            emit(-1)
        }
    }.flowOn(Dispatchers.IO)

    fun loadSession(id: Int, path: String): Flow<Map<String, Any>> = flow {
        try {
            val result = loadSessionNative(id, path)
            if (result.containsKey("error")) {
                throw IllegalStateException(result["error"] as String)
            }
            emit(result)
        } catch (e: Exception) {
            Log.e(NAME, "Error loading session", e)
        }
    }.flowOn(Dispatchers.IO)

    fun releaseContext(id: Int) {
        try {
            releaseContextNative(id)
        } catch (e: Exception) {
            Log.e(NAME, "Error releasing context", e)
        }
    }

    /**
     * Inicializa el motor nativo si hace falta y devuelve el diagnóstico real de backends:
     * si Vulkan se cargó y qué dispositivos de cómputo existen (GPU/CPU).
     */
    fun backendInfo(): String {
        ensureNativeInitialized(null)
        return backendInfoNative()
    }

    /**
     * Pide al kernel que descarte las páginas de pesos del archivo del modelo.
     * El modelo sigue cargado (mmap válido) y se relee desde el almacenamiento al usarse.
     */
    fun releaseWeightsFromRam(file: File): Boolean = withModelFd(file) { fd, length ->
        dropModelPageCacheNative(fd, length)
    }

    /**
     * Pide al kernel que traiga el archivo del modelo a la caché de páginas por adelantado.
     */
    fun prefetchWeightsToRam(file: File): Boolean = withModelFd(file) { fd, length ->
        prefetchModelNative(fd, length)
    }

    private inline fun withModelFd(file: File, block: (Int, Long) -> Boolean): Boolean {
        if (!file.exists() || file.length() <= 0L) return false
        return try {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                block(pfd.fd, file.length())
            }
        } catch (t: Throwable) {
            Log.e(NAME, "Page cache control failed for ${file.name}", t)
            false
        }
    }

    // ---------------------------------------------------------------------
    // Internal helpers
    // ---------------------------------------------------------------------

    private fun ensureNativeInitialized(params: Map<String, Any>? = null) {
        if (nativeInitialized) return
        synchronized(LlamaAndroid::class.java) {
            if (nativeInitialized) return
            init(resolveNativeLibDir(params))
            nativeInitialized = true
        }
    }

    /**
     * Directory that holds libotterllama.so and the ggml backend libraries
     * (libggml-vulkan.so, libggml-cpu-*.so, ...). It is needed by
     * ggml_backend_load_all_from_path().
     */
    private fun resolveNativeLibDir(params: Map<String, Any>?): String {
        (params?.get("native_lib_dir") as? String)
            ?.takeIf { it.isNotEmpty() }
            ?.let { return it }
        return try {
            val activityThread = Class.forName("android.app.ActivityThread")
            val application = activityThread
                .getMethod("currentApplication")
                .invoke(null) as? android.app.Application
            application?.applicationInfo?.nativeLibraryDir.orEmpty()
        } catch (t: Throwable) {
            Log.w(NAME, "Could not resolve native library dir", t)
            ""
        }
    }

    private fun isGGUF(uri: Uri): Boolean {
        val ggufHeader = byteArrayOf(0x47, 0x47, 0x55, 0x46)
        return try {
            val stream = when {
                uri.scheme == null -> File(uri.path ?: return false).inputStream()
                else -> resolver.openInputStream(uri) ?: return false
            }
            stream.use { input ->
                val header = ByteArray(4)
                val read = input.read(header)
                read == 4 && header.contentEquals(ggufHeader)
            }
        } catch (e: Exception) {
            Log.w(NAME, "isGGUF check failed for $uri: ${e.message}")
            false
        }
    }
}

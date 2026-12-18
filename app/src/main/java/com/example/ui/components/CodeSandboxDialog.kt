package com.example.ui.components

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.JsPromptResult
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Html
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Javascript
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.webkit.WebViewAssetLoader
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder

const val PYODIDE_VERSION = "0.27.7"
const val PHP_WASM_VERSION = "0.2.0"
private const val PYODIDE_LOCAL_BASE_URL = "https://appassets.androidplatform.net/assets/pyodide/"
private const val PYODIDE_CDN_BASE_URL = "https://cdn.jsdelivr.net/pyodide/v$PYODIDE_VERSION/full/"
private const val PHP_WASM_LOCAL_BASE_URL = "https://appassets.androidplatform.net/assets/phpwasm/"
private const val SANDBOX_TIMEOUT_MS = 20_000L

enum class SandboxEngineMode(val label: String) {
    HTML_PREVIEW("Vista HTML5 en Vivo"),
    PYTHON_CONSOLE("Python real (Pyodide)"),
    JS_CONSOLE("Consola JavaScript"),
    PHP_CONSOLE("PHP real (php-wasm)")
}

private data class JsPromptDialogRequest(
    val message: String,
    val defaultValue: String,
    val result: JsPromptResult
)

fun isHtmlCodeFormat(language: String, code: String): Boolean {
    val lang = language.lowercase().trim().removePrefix(".")
    val trimmed = code.trim()
    if (trimmed.isEmpty()) return false

    if (lang == "html" || lang == "htm" || lang == "xhtml" || lang.endsWith(".html") || lang.endsWith(".htm")) {
        return true
    }

    if (lang.isEmpty() || lang == "code") {
        return trimmed.startsWith("<!DOCTYPE html", ignoreCase = true) ||
            trimmed.startsWith("<html", ignoreCase = true) ||
            (trimmed.startsWith("<") &&
                (trimmed.contains("<body", ignoreCase = true) ||
                    trimmed.contains("<div", ignoreCase = true) ||
                    trimmed.contains("<head", ignoreCase = true) ||
                    trimmed.contains("<section", ignoreCase = true) ||
                    trimmed.contains("<main", ignoreCase = true) ||
                    trimmed.contains("<form", ignoreCase = true) ||
                    trimmed.contains("<table", ignoreCase = true) ||
                    trimmed.contains("<canvas", ignoreCase = true)) &&
                trimmed.contains("</"))
    }

    return false
}

fun isPythonCodeFormat(language: String, code: String): Boolean {
    val lang = language.lowercase().trim()
    val normalizedLang = lang.removePrefix(".")
    val trimmed = code.trim()
    if (trimmed.isEmpty()) return false

    if (normalizedLang == "py" ||
        normalizedLang == "python" ||
        normalizedLang == "python3" ||
        lang.endsWith(".py")
    ) {
        return true
    }

    if (normalizedLang.isEmpty() || normalizedLang == "code") {
        val hasPythonKeywords = Regex("""(?m)^\s*(def\s+\w+\s*\(|import\s+\w+|from\s+\w+\s+import\s+|print\s*\(|for\s+\w+\s+in\s+range\s*\(|if\s+__name__\s*==)""")
            .containsMatchIn(trimmed)
        val looksLikeOtherLang = trimmed.startsWith("<") ||
            trimmed.contains("fun main(") ||
            trimmed.contains("public static void") ||
            trimmed.contains("#include") ||
            trimmed.contains("console.log(") ||
            trimmed.contains("function ")
        return hasPythonKeywords && !looksLikeOtherLang
    }

    return false
}

fun isJsCodeFormat(language: String, code: String): Boolean {
    val lang = language.lowercase().trim()
    val normalizedLang = lang.removePrefix(".")
    val trimmed = code.trim()
    if (trimmed.isEmpty()) return false

    if (normalizedLang in setOf("js", "javascript", "jsx", "mjs", "cjs") ||
        lang.endsWith(".js") || lang.endsWith(".jsx") || lang.endsWith(".mjs")
    ) {
        return true
    }

    if (normalizedLang.isEmpty() || normalizedLang == "code") {
        val hasJsConstructs = trimmed.contains("console.log(") ||
            trimmed.contains("document.getElementById") ||
            trimmed.contains("document.querySelector") ||
            Regex("""(?m)^\s*(const|let|var)\s+\w+\s*=""").containsMatchIn(trimmed) ||
            Regex("""(?m)^\s*function\s+\w+\s*\(""").containsMatchIn(trimmed)
        val looksLikeOther = trimmed.startsWith("<") ||
            trimmed.contains("fun main(") ||
            trimmed.contains("public static void") ||
            trimmed.contains("#include")
        return hasJsConstructs && !looksLikeOther
    }

    return false
}

/**
 * Detecta bloques PHP (php, .php, phtml) o código con etiquetas `<?php` / `<?=`.
 */
fun isPhpCodeFormat(language: String, code: String): Boolean {
    val lang = language.lowercase().trim()
    val normalizedLang = lang.removePrefix(".")
    val trimmed = code.trim()
    if (trimmed.isEmpty()) return false

    if (normalizedLang in setOf("php", "phtml", "php3", "php4", "php5", "phps") ||
        lang.endsWith(".php") || lang.endsWith(".phtml")
    ) {
        return true
    }

    if (normalizedLang.isEmpty() || normalizedLang == "code") {
        return trimmed.contains("<?php", ignoreCase = true) || trimmed.contains("<?=")
    }

    return false
}

/**
 * Habilita el botón Play cuando el bloque corresponde a HTML, Python (.py), JavaScript o PHP.
 */
fun isExecutableCodeLanguage(language: String, code: String): Boolean {
    return isHtmlCodeFormat(language, code) ||
        isPythonCodeFormat(language, code) ||
        isJsCodeFormat(language, code) ||
        isPhpCodeFormat(language, code)
}

fun detectSandboxMode(language: String, code: String): SandboxEngineMode {
    return when {
        isPhpCodeFormat(language, code) -> SandboxEngineMode.PHP_CONSOLE
        isHtmlCodeFormat(language, code) -> SandboxEngineMode.HTML_PREVIEW
        isPythonCodeFormat(language, code) -> SandboxEngineMode.PYTHON_CONSOLE
        isJsCodeFormat(language, code) -> SandboxEngineMode.JS_CONSOLE
        else -> SandboxEngineMode.PYTHON_CONSOLE
    }
}

private fun hasLocalPyodideAssets(context: Context): Boolean {
    return try {
        val files = context.assets.list("pyodide")?.toSet().orEmpty()
        files.contains("pyodide.js") && files.contains("pyodide.asm.wasm")
    } catch (_: Exception) {
        false
    }
}

private fun hasLocalPhpWasmAssets(context: Context): Boolean {
    return try {
        val files = context.assets.list("phpwasm")?.toSet().orEmpty()
        files.contains("PhpWeb.mjs") &&
            files.contains("php8.4-web.mjs") &&
            files.any { it.endsWith(".wasm") }
    } catch (_: Exception) {
        false
    }
}

/**
 * Sirve assets locales garantizando MIME types correctos para módulos ESM (`.mjs`)
 * y WebAssembly (`.wasm`), que Android no siempre reconoce por extensión.
 */
private class SandboxAssetsPathHandler(
    private val context: Context
) : WebViewAssetLoader.PathHandler {
    private val defaultHandler = WebViewAssetLoader.AssetsPathHandler(context)

    override fun handle(path: String): WebResourceResponse? {
        if (!path.startsWith("phpwasm/")) {
            return defaultHandler.handle(path)
        }
        val extension = path.substringAfterLast('.', "").lowercase()
        val (mimeType, encoding) = when (extension) {
            "mjs", "js" -> "text/javascript" to "UTF-8"
            "wasm" -> "application/wasm" to null
            "json" -> "application/json" to "UTF-8"
            "html" -> "text/html" to "UTF-8"
            "css" -> "text/css" to "UTF-8"
            else -> "application/octet-stream" to null
        }
        return try {
            WebResourceResponse(mimeType, encoding, context.assets.open(path))
        } catch (_: IOException) {
            null
        }
    }
}

private class SandboxJsBridge(
    private val onConsoleOutput: (String) -> Unit,
    private val onExecutionDone: (Long) -> Unit,
    private val onStatusUpdate: (String) -> Unit
) {
    @JavascriptInterface
    fun postLog(message: String) {
        onConsoleOutput(message)
    }

    @JavascriptInterface
    fun postError(message: String) {
        val text = if (message.startsWith("[Error") || message.startsWith("Traceback")) {
            message
        } else {
            "[Error] $message"
        }
        onConsoleOutput(text)
    }

    @JavascriptInterface
    fun postStatus(status: String) {
        onStatusUpdate(status)
    }

    @JavascriptInterface
    fun postDone(elapsedMs: Long) {
        onExecutionDone(elapsedMs)
    }
}

/**
 * Visor interactivo seguro:
 * - HTML5 + CSS + JS autocontenido en WebView
 * - Python real (CPython WebAssembly) mediante Pyodide servido con WebViewAssetLoader (offline) o CDN fallback
 * - PHP real (php-wasm de seanmorris) servido 100% offline desde `assets/phpwasm` (sin SharedArrayBuffer)
 * - JavaScript puro con captura de consola
 * Incluye límite de ejecución de 20s, botón "Detener" que destruye y recrea el WebView, y diálogo para `input()`.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun CodeSandboxDialog(
    initialLanguage: String,
    initialCode: String,
    extraFiles: Map<String, String> = emptyMap(),
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val mode = remember(initialLanguage, initialCode) {
        detectSandboxMode(initialLanguage, initialCode)
    }
    val localPyodideReady = remember(context) { hasLocalPyodideAssets(context) }
    val localPhpWasmReady = remember(context) { hasLocalPhpWasmAssets(context) }

    var consoleLogs by remember { mutableStateOf(listOf<String>()) }
    var lastExecTimeMs by remember { mutableStateOf<Long?>(null) }
    var statusText by remember {
        mutableStateOf(
            when (mode) {
                SandboxEngineMode.PYTHON_CONSOLE ->
                    if (localPyodideReady) "Cargando CPython WebAssembly local (offline)..."
                    else "Cargando Pyodide v$PYODIDE_VERSION desde CDN..."
                SandboxEngineMode.PHP_CONSOLE ->
                    if (localPhpWasmReady) "Cargando PHP 8.4 WebAssembly local (offline)..."
                    else "Runtime PHP no encontrado en assets..."
                SandboxEngineMode.JS_CONSOLE -> "Ejecutando JavaScript..."
                SandboxEngineMode.HTML_PREVIEW -> "Renderizando HTML5..."
            }
        )
    }
    var isRunning by remember { mutableStateOf(mode != SandboxEngineMode.HTML_PREVIEW) }
    var runTrigger by remember { mutableIntStateOf(1) }
    var webViewInstanceId by remember { mutableIntStateOf(1) }
    var copiedOutput by remember { mutableStateOf(false) }
    var activeWebView by remember { mutableStateOf<WebView?>(null) }
    var pendingJsPrompt by remember { mutableStateOf<JsPromptDialogRequest?>(null) }

    val clipboardManager = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    fun stopAndRecreateWebView(stopReason: String?) {
        pendingJsPrompt?.result?.cancel()
        pendingJsPrompt = null
        try {
            activeWebView?.stopLoading()
            activeWebView?.loadUrl("about:blank")
            activeWebView?.destroy()
        } catch (_: Throwable) {
        }
        activeWebView = null
        isRunning = false
        if (stopReason != null) {
            consoleLogs = consoleLogs + stopReason
            statusText = "Ejecución detenida"
        }
        webViewInstanceId++
    }

    // Límite de ejecución de 20 segundos para scripts Python/JS (evita congelamientos por `while True`)
    LaunchedEffect(runTrigger, webViewInstanceId, isRunning, mode) {
        if (isRunning && mode != SandboxEngineMode.HTML_PREVIEW) {
            delay(SANDBOX_TIMEOUT_MS)
            if (isRunning) {
                stopAndRecreateWebView(
                    "[Error] Tiempo límite de ejecución alcanzado (20s). El entorno se detuvo y reinició para evitar bloqueos (posible bucle infinito)."
                )
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            pendingJsPrompt?.result?.cancel()
            pendingJsPrompt = null
            try {
                activeWebView?.stopLoading()
                activeWebView?.destroy()
            } catch (_: Throwable) {
            }
            activeWebView = null
        }
    }

    // Diálogo interactivo para `input()` en Python / `prompt()` en JS
    pendingJsPrompt?.let { req ->
        var inputValue by remember(req) { mutableStateOf(req.defaultValue) }
        AlertDialog(
            onDismissRequest = {
                req.result.cancel()
                pendingJsPrompt = null
            },
            title = { Text("Entrada solicitada (input)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = req.message.ifBlank { "Ingresa un valor para continuar:" },
                        style = MaterialTheme.typography.bodyMedium
                    )
                    OutlinedTextField(
                        value = inputValue,
                        onValueChange = { inputValue = it },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("sandbox_prompt_input"),
                        placeholder = { Text("Escribe aquí...") }
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        req.result.confirm(inputValue)
                        pendingJsPrompt = null
                    },
                    modifier = Modifier.testTag("sandbox_prompt_confirm")
                ) {
                    Text("Enviar")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        req.result.cancel()
                        pendingJsPrompt = null
                    }
                ) {
                    Text("Cancelar")
                }
            }
        )
    }

    Dialog(
        onDismissRequest = {
            stopAndRecreateWebView(null)
            onDismiss()
        },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .fillMaxHeight(0.86f),
            shape = RoundedCornerShape(18.dp),
            color = Color(0xFF0F131C),
            tonalElevation = 10.dp
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Cabecera limpia con título del motor, tiempo, botón Detener / Re-ejecutar y Cerrar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF191F2E))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        val headerIcon = when (mode) {
                            SandboxEngineMode.HTML_PREVIEW -> Icons.Default.Html
                            SandboxEngineMode.PYTHON_CONSOLE -> Icons.Default.Terminal
                            SandboxEngineMode.JS_CONSOLE -> Icons.Default.Javascript
                            SandboxEngineMode.PHP_CONSOLE -> Icons.Default.Code
                        }
                        val headerTint = when (mode) {
                            SandboxEngineMode.HTML_PREVIEW -> Color(0xFF7AA2F7)
                            SandboxEngineMode.PYTHON_CONSOLE -> Color(0xFF9ECE6A)
                            SandboxEngineMode.JS_CONSOLE -> Color(0xFFE0AF68)
                            SandboxEngineMode.PHP_CONSOLE -> Color(0xFFBB9AF7)
                        }
                        Icon(
                            imageVector = headerIcon,
                            contentDescription = null,
                            tint = headerTint,
                            modifier = Modifier.size(22.dp)
                        )
                        Column {
                            Text(
                                text = mode.label,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFFE0E6FF),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = when (mode) {
                                        SandboxEngineMode.PYTHON_CONSOLE ->
                                            if (localPyodideReady) "Offline WASM • ${extraFiles.size + 1} archivo(s)"
                                            else "CDN v$PYODIDE_VERSION"
                                        SandboxEngineMode.PHP_CONSOLE ->
                                            if (localPhpWasmReady) "Offline WASM • php-wasm v$PHP_WASM_VERSION"
                                            else "Assets offline faltantes"
                                        else -> "Lenguaje: ${initialLanguage.uppercase()}"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFF9AA5CE),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                lastExecTimeMs?.let { ms ->
                                    Text(
                                        text = "• ${ms}ms",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color(0xFF9ECE6A)
                                    )
                                }
                            }
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (isRunning && mode != SandboxEngineMode.HTML_PREVIEW) {
                            // Botón Detener (destruye y recrea el WebView para cortar bucles infinitos)
                            Surface(
                                color = Color(0xFF4A1F2B),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable {
                                        stopAndRecreateWebView("[Aviso] Ejecución detenida manualmente por el usuario.")
                                    }
                                    .testTag("stop_sandbox_button")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        Icons.Default.Stop,
                                        contentDescription = "Detener ejecución",
                                        modifier = Modifier.size(14.dp),
                                        tint = Color(0xFFF7768E)
                                    )
                                    Text(
                                        text = "Detener",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color(0xFFF7768E)
                                    )
                                }
                            }
                        } else {
                            // Botón Re-ejecutar
                            Surface(
                                color = Color(0xFF252D42),
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable {
                                        consoleLogs = emptyList()
                                        lastExecTimeMs = null
                                        isRunning = mode != SandboxEngineMode.HTML_PREVIEW
                                        statusText = when (mode) {
                                            SandboxEngineMode.PYTHON_CONSOLE -> "Ejecutando en Python real (Pyodide)..."
                                            SandboxEngineMode.JS_CONSOLE -> "Ejecutando JavaScript..."
                                            SandboxEngineMode.PHP_CONSOLE -> "Ejecutando en PHP real (php-wasm)..."
                                            SandboxEngineMode.HTML_PREVIEW -> "Recargando HTML5..."
                                        }
                                        runTrigger++
                                    }
                                    .testTag("rerun_sandbox_button")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        Icons.Default.Refresh,
                                        contentDescription = "Volver a ejecutar",
                                        modifier = Modifier.size(14.dp),
                                        tint = Color(0xFF7DCFFF)
                                    )
                                    Text(
                                        text = "Re-ejecutar",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color(0xFF7DCFFF)
                                    )
                                }
                            }
                        }

                        IconButton(
                            onClick = {
                                stopAndRecreateWebView(null)
                                onDismiss()
                            },
                            modifier = Modifier
                                .size(32.dp)
                                .testTag("close_sandbox_button")
                        ) {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = "Cerrar visor",
                                tint = Color(0xFFC0CAF5)
                            )
                        }
                    }
                }

                // Cuerpo Principal: WebView (visible para HTML5, oculto 1dp para Python/JS)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(if (mode == SandboxEngineMode.HTML_PREVIEW) 1f else 0.01f)
                ) {
                    key(webViewInstanceId) {
                        AndroidView(
                            modifier = if (mode == SandboxEngineMode.HTML_PREVIEW) {
                                Modifier
                                    .fillMaxSize()
                                    .padding(12.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .border(1.dp, Color(0xFF2B3245), RoundedCornerShape(12.dp))
                            } else {
                                Modifier.size(1.dp)
                            },
                            factory = { ctx ->
                                val assetLoader = WebViewAssetLoader.Builder()
                                    .addPathHandler("/assets/", SandboxAssetsPathHandler(ctx))
                                    .build()

                                WebView(ctx).apply {
                                    settings.javaScriptEnabled = true
                                    settings.domStorageEnabled = true
                                    settings.cacheMode = WebSettings.LOAD_DEFAULT
                                    settings.allowFileAccess = false
                                    settings.allowContentAccess = false
                                    webViewClient = object : WebViewClient() {
                                        override fun shouldInterceptRequest(
                                            view: WebView?,
                                            request: WebResourceRequest?
                                        ): WebResourceResponse? {
                                            val url = request?.url ?: return null
                                            return assetLoader.shouldInterceptRequest(url)
                                        }
                                    }
                                    webChromeClient = object : WebChromeClient() {
                                        override fun onConsoleMessage(cm: ConsoleMessage?): Boolean {
                                            cm?.let {
                                                val msg = it.message().orEmpty()
                                                if (msg.isNotBlank() && mode == SandboxEngineMode.HTML_PREVIEW) {
                                                    val prefix = if (it.messageLevel() == ConsoleMessage.MessageLevel.ERROR) "[Error] " else ""
                                                    scope.launch {
                                                        consoleLogs = consoleLogs + "$prefix$msg"
                                                    }
                                                }
                                            }
                                            return true
                                        }

                                        override fun onJsPrompt(
                                            view: WebView?,
                                            url: String?,
                                            message: String?,
                                            defaultValue: String?,
                                            result: JsPromptResult?
                                        ): Boolean {
                                            if (result == null) return false
                                            pendingJsPrompt = JsPromptDialogRequest(
                                                message = message.orEmpty(),
                                                defaultValue = defaultValue.orEmpty(),
                                                result = result
                                            )
                                            return true
                                        }
                                    }
                                    addJavascriptInterface(
                                        SandboxJsBridge(
                                            onConsoleOutput = { line ->
                                                scope.launch {
                                                    consoleLogs = consoleLogs + line
                                                }
                                            },
                                            onExecutionDone = { ms ->
                                                scope.launch {
                                                    lastExecTimeMs = ms
                                                    isRunning = false
                                                    statusText = "Finalizado (${ms}ms)"
                                                }
                                            },
                                            onStatusUpdate = { st ->
                                                scope.launch {
                                                    statusText = st
                                                }
                                            }
                                        ),
                                        "AndroidSandbox"
                                    )
                                    activeWebView = this
                                }
                            },
                            update = { webView ->
                                val payloadKey = "${mode.name}_${webViewInstanceId}_$runTrigger"
                                if (webView.tag != payloadKey) {
                                    webView.tag = payloadKey
                                    val htmlPayload = when (mode) {
                                        SandboxEngineMode.HTML_PREVIEW -> buildHtmlPreviewDocument(initialCode)
                                        SandboxEngineMode.PYTHON_CONSOLE -> buildPyodideRunnerDocument(
                                            pythonCode = initialCode,
                                            extraFiles = extraFiles,
                                            useLocalAssets = localPyodideReady
                                        )
                                        SandboxEngineMode.JS_CONSOLE -> buildJsConsoleDocument(initialCode)
                                        SandboxEngineMode.PHP_CONSOLE -> buildPhpRunnerDocument(initialCode)
                                    }
                                    // Base URL de appassets permite cargar assets locales con MIME application/wasm
                                    webView.loadDataWithBaseURL(
                                        "https://appassets.androidplatform.net/",
                                        htmlPayload,
                                        "text/html",
                                        "UTF-8",
                                        null
                                    )
                                }
                            }
                        )
                    }
                }

                // Panel de Resultado de Consola (Principal para Python/JS, o auxiliar si el HTML imprimió logs)
                if (mode != SandboxEngineMode.HTML_PREVIEW || consoleLogs.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(if (mode == SandboxEngineMode.HTML_PREVIEW) 0.28f else 0.99f)
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                            .border(1.dp, Color(0xFF2B3245), RoundedCornerShape(12.dp))
                            .background(Color(0xFF0B0E14), RoundedCornerShape(12.dp))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Color(0xFF161B26))
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                if (isRunning) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(12.dp),
                                        strokeWidth = 2.dp,
                                        color = Color(0xFF9ECE6A)
                                    )
                                }
                                Text(
                                    text = if (isRunning) statusText else "SALIDA DEL SCRIPT (STDOUT / STDERR)",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFF9ECE6A),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            Surface(
                                color = Color(0xFF242B3D),
                                shape = RoundedCornerShape(6.dp),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable {
                                        val fullOut = consoleLogs.joinToString("\n")
                                        clipboardManager.setText(AnnotatedString(fullOut))
                                        copiedOutput = true
                                        scope.launch {
                                            delay(1500L)
                                            copiedOutput = false
                                        }
                                    }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = if (copiedOutput) Icons.Default.Check else Icons.Default.ContentCopy,
                                        contentDescription = "Copiar resultado",
                                        modifier = Modifier.size(12.dp),
                                        tint = Color(0xFFC0CAF5)
                                    )
                                    Text(
                                        text = if (copiedOutput) "¡Copiado!" else "Copiar",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color(0xFFC0CAF5)
                                    )
                                }
                            }
                        }

                        val scrollState = rememberScrollState()
                        LaunchedEffect(consoleLogs.size) {
                            scrollState.animateScrollTo(scrollState.maxValue)
                        }

                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(scrollState)
                                .horizontalScroll(rememberScrollState())
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            if (consoleLogs.isEmpty()) {
                                Text(
                                    text = if (isRunning) {
                                        "> $statusText"
                                    } else {
                                        "> Script ejecutado (sin salida en print/console)."
                                    },
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 13.sp,
                                    color = Color(0xFF787C99)
                                )
                            } else {
                                consoleLogs.forEach { logLine ->
                                    val isErr = logLine.startsWith("[Error") ||
                                        logLine.startsWith("Traceback") ||
                                        logLine.startsWith("  File ") ||
                                        logLine.contains("Error:") ||
                                        logLine.contains("Exception:")
                                    val isWarn = logLine.startsWith("[Aviso]")
                                    Text(
                                        text = logLine,
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 13.sp,
                                        lineHeight = 19.sp,
                                        color = when {
                                            isErr -> Color(0xFFF7768E)
                                            isWarn -> Color(0xFFE0AF68)
                                            else -> Color(0xFFE0E6FF)
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Tarjeta visual que renderiza imágenes generadas o adjuntas (URL, base64 o SVG) en la burbuja del chat.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun GeneratedImageCard(
    promptOrDescription: String,
    directImageUrl: String? = null,
    svgMarkup: String? = null
) {
    val cleanPrompt = promptOrDescription.trim().ifEmpty { "Arte Digital IA" }
    val resolvedUrl = remember(cleanPrompt, directImageUrl) {
        if (!directImageUrl.isNullOrBlank() &&
            (directImageUrl.startsWith("http://") ||
                directImageUrl.startsWith("https://") ||
                directImageUrl.startsWith("data:image/") ||
                directImageUrl.startsWith("content://"))
        ) {
            directImageUrl
        } else {
            val encoded = URLEncoder.encode(cleanPrompt, "UTF-8")
            "https://image.pollinations.ai/prompt/$encoded?width=768&height=512&nologo=true"
        }
    }

    Surface(
        color = Color(0xFF141824),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, Color(0xFF2E3750), RoundedCornerShape(12.dp))
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF1D2333))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    Icons.Default.Image,
                    contentDescription = null,
                    modifier = Modifier.size(15.dp),
                    tint = Color(0xFFBB9AF7)
                )
                Text(
                    text = "IMAGEN • ${cleanPrompt.take(40)}",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFFBB9AF7),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(220.dp)
                    .padding(8.dp)
                    .clip(RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center
            ) {
                if (!svgMarkup.isNullOrBlank()) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.loadWithOverviewMode = true
                                settings.useWideViewPort = true
                                webViewClient = WebViewClient()
                            }
                        },
                        update = { webView ->
                            if (webView.tag != svgMarkup) {
                                webView.tag = svgMarkup
                                val html = buildSvgRenderHtml(svgMarkup)
                                webView.loadDataWithBaseURL(
                                    "https://localhost/",
                                    html,
                                    "text/html",
                                    "UTF-8",
                                    null
                                )
                            }
                        }
                    )
                } else {
                    AsyncImage(
                        model = resolvedUrl,
                        contentDescription = cleanPrompt,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
    }
}

private fun buildSvgRenderHtml(svgMarkup: String): String {
    return """
        <!DOCTYPE html>
        <html>
        <head>
            <meta name="viewport" content="width=device-width, initial-scale=1.0">
            <style>
                body { margin: 0; background: #0f131c; display: flex; align-items: center; justify-content: center; height: 100vh; overflow: hidden; }
                svg { max-width: 100%; max-height: 100%; width: auto; height: auto; }
            </style>
        </head>
        <body>$svgMarkup</body>
        </html>
    """.trimIndent()
}

private fun buildHtmlPreviewDocument(rawCode: String): String {
    val fullDoc = CodeBundler.ensureFullHtmlDocument(rawCode)
    val consoleHook = """
        <script>
            (function() {
                const origLog = console.log;
                const origErr = console.error;
                function formatArgs(args) {
                    return Array.from(args).map(a => {
                        try {
                            return typeof a === 'object' ? JSON.stringify(a) : String(a);
                        } catch(e) {
                            return String(a);
                        }
                    }).join(' ');
                }
                console.log = function() {
                    if (window.AndroidSandbox) window.AndroidSandbox.postLog(formatArgs(arguments));
                    origLog.apply(console, arguments);
                };
                console.error = function() {
                    if (window.AndroidSandbox) window.AndroidSandbox.postError(formatArgs(arguments));
                    origErr.apply(console, arguments);
                };
                window.onerror = function(msg, url, line) {
                    if (window.AndroidSandbox) window.AndroidSandbox.postError('Línea ' + line + ': ' + msg);
                };
            })();
        </script>
    """.trimIndent()

    val headOpenRegex = Regex("""<head\b[^>]*>""", RegexOption.IGNORE_CASE)
    val match = headOpenRegex.find(fullDoc)
    return if (match != null) {
        fullDoc.replaceRange(match.range, "${match.value}\n$consoleHook")
    } else {
        "$consoleHook\n$fullDoc"
    }
}

private fun buildJsConsoleDocument(jsCode: String): String {
    val escapedJs = JSONObject.quote(jsCode)
    return """
        <!DOCTYPE html>
        <html>
        <head><meta charset="utf-8"></head>
        <body>
        <script>
            (function() {
                const t0 = performance.now();
                function formatArgs(args) {
                    return Array.from(args).map(a => {
                        try {
                            return typeof a === 'object' && a !== null ? JSON.stringify(a, null, 2) : String(a);
                        } catch (e) {
                            return String(a);
                        }
                    }).join(' ');
                }
                console.log = function() {
                    if (window.AndroidSandbox) window.AndroidSandbox.postLog(formatArgs(arguments));
                };
                console.warn = function() {
                    if (window.AndroidSandbox) window.AndroidSandbox.postLog('[Aviso] ' + formatArgs(arguments));
                };
                console.error = function() {
                    if (window.AndroidSandbox) window.AndroidSandbox.postError(formatArgs(arguments));
                };
                try {
                    const src = $escapedJs;
                    const fn = new Function(src);
                    const res = fn();
                    if (res !== undefined) {
                        console.log(res);
                    }
                } catch (err) {
                    if (window.AndroidSandbox) {
                        window.AndroidSandbox.postError((err && err.stack) ? err.stack : String(err));
                    }
                }
                const elapsed = Math.max(1, Math.round(performance.now() - t0));
                if (window.AndroidSandbox) window.AndroidSandbox.postDone(elapsed);
            })();
        </script>
        </body>
        </html>
    """.trimIndent()
}

/**
 * Ejecuta CPython real compilado a WebAssembly mediante Pyodide.
 * - Si `useLocalAssets` es true, sirve todo 100% offline desde `app/src/main/assets/pyodide/`
 *   a través de `WebViewAssetLoader` (`https://appassets.androidplatform.net/assets/pyodide/`).
 * - Si no existen assets locales (build local sin paso de GitHub Actions), hace fallback a jsDelivr CDN.
 * - Si tampoco hay internet, muestra un mensaje claro en la consola sin cerrar la app.
 */
private fun buildPyodideRunnerDocument(
    pythonCode: String,
    extraFiles: Map<String, String>,
    useLocalAssets: Boolean
): String {
    val escapedPy = JSONObject.quote(pythonCode)
    val extraFilesJson = JSONObject().apply {
        extraFiles.forEach { (name, content) -> put(name, content) }
    }.toString()
    val indexUrl = if (useLocalAssets) PYODIDE_LOCAL_BASE_URL else PYODIDE_CDN_BASE_URL
    val pyodideScriptUrl = "${indexUrl}pyodide.js"

    return """
        <!DOCTYPE html>
        <html>
        <head>
            <meta charset="utf-8">
        </head>
        <body>
        <script>
            (function() {
                const PY_SOURCE = $escapedPy;
                const EXTRA_FILES = $extraFilesJson;
                const INDEX_URL = ${JSONObject.quote(indexUrl)};
                const SCRIPT_URL = ${JSONObject.quote(pyodideScriptUrl)};
                const IS_LOCAL = $useLocalAssets;

                function emitLog(line) {
                    if (window.AndroidSandbox) window.AndroidSandbox.postLog(String(line));
                }
                function emitError(line) {
                    if (window.AndroidSandbox) window.AndroidSandbox.postError(String(line));
                }
                function emitStatus(st) {
                    if (window.AndroidSandbox) window.AndroidSandbox.postStatus(String(st));
                }
                function emitDone(ms) {
                    if (window.AndroidSandbox) window.AndroidSandbox.postDone(ms);
                }

                function loadScript(src) {
                    return new Promise(function(resolve, reject) {
                        const s = document.createElement('script');
                        s.src = src;
                        s.onload = resolve;
                        s.onerror = function() {
                            reject(new Error('No se pudo cargar ' + src));
                        };
                        document.head.appendChild(s);
                    });
                }

                async function runRealPython() {
                    const tStart = performance.now();
                    try {
                        emitStatus(IS_LOCAL ? 'Inicializando CPython WebAssembly offline...' : 'Descargando Pyodide v$PYODIDE_VERSION (CDN)...');
                        await loadScript(SCRIPT_URL);

                        if (typeof loadPyodide !== 'function') {
                            throw new Error('loadPyodide no está disponible tras cargar pyodide.js');
                        }

                        const pyodide = await loadPyodide({
                            indexURL: INDEX_URL,
                            stdout: function(text) { emitLog(text); },
                            stderr: function(text) { emitError(text); }
                        });

                        // Redirigir sys.stdout, sys.stderr y builtins.input() hacia el puente Android
                        pyodide.globals.set('_android_emit_log', function(s) { emitLog(s); });
                        pyodide.globals.set('_android_emit_err', function(s) { emitError(s); });
                        pyodide.globals.set('_android_prompt', function(promptText) {
                            const ans = window.prompt(promptText || 'Entrada Python:');
                            return ans === null ? '' : String(ans);
                        });

                        await pyodide.runPythonAsync([
                            'import sys, builtins',
                            'class _AndroidStream:',
                            '    def __init__(self, fn):',
                            '        self._fn = fn',
                            '        self._buf = ""',
                            '    def write(self, data):',
                            '        if not data: return 0',
                            '        self._buf += str(data)',
                            '        while "\\n" in self._buf:',
                            '            line, self._buf = self._buf.split("\\n", 1)',
                            '            self._fn(line)',
                            '        return len(data)',
                            '    def flush(self):',
                            '        if self._buf:',
                            '            self._fn(self._buf)',
                            '            self._buf = ""',
                            'sys.stdout = _AndroidStream(_android_emit_log)',
                            'sys.stderr = _AndroidStream(_android_emit_err)',
                            'def _android_input(prompt=""):',
                            '    if prompt:',
                            '        _android_emit_log(str(prompt))',
                            '    return _android_prompt(str(prompt))',
                            'builtins.input = _android_input',
                            'if "." not in sys.path:',
                            '    sys.path.insert(0, ".")'
                        ].join('\n'));

                        // Montar archivos Python adicionales (ej. utils.py) en el FS virtual
                        const fileNames = Object.keys(EXTRA_FILES);
                        for (let i = 0; i < fileNames.length; i++) {
                            const fname = fileNames[i];
                            pyodide.FS.writeFile(fname, EXTRA_FILES[fname], { encoding: 'utf8' });
                        }

                        // Cargar paquetes de Pyodide (numpy, pandas, etc.) si hay imports externos y red/lock disponible
                        emitStatus('Preparando módulos Python...');
                        try {
                            await pyodide.loadPackagesFromImports(PY_SOURCE, {
                                messageCallback: function(msg) { emitStatus(msg); },
                                errorCallback: function(msg) { emitLog('[Aviso] ' + msg); }
                            });
                        } catch (pkgErr) {
                            const errText = pkgErr && pkgErr.message ? pkgErr.message : String(pkgErr);
                            emitLog('[Aviso] Paquete externo no disponible offline o no encontrado en Pyodide: ' + errText);
                        }

                        emitStatus('Ejecutando script Python...');
                        const tExec = performance.now();
                        await pyodide.runPythonAsync(PY_SOURCE);
                        await pyodide.runPythonAsync('sys.stdout.flush(); sys.stderr.flush()');

                        const elapsed = Math.max(1, Math.round(performance.now() - tExec));
                        emitDone(elapsed);
                    } catch (err) {
                        const rawMsg = (err && err.message) ? err.message : String(err);
                        if (rawMsg.indexOf('No se pudo cargar') !== -1 || rawMsg.indexOf('Failed to fetch') !== -1) {
                            emitError(
                                'No se pudo cargar Python real (Pyodide). ' +
                                (IS_LOCAL
                                    ? 'Los archivos de app/src/main/assets/pyodide/ están incompletos.'
                                    : 'Esta compilación local no incluye los assets offline de Pyodide y no hay conexión a Internet para usar el CDN. Compila el APK desde GitHub Actions o conéctate a Internet.')
                            );
                        } else {
                            // Mostrar traceback real de CPython línea por línea en rojo
                            const lines = rawMsg.split('\n');
                            for (let i = 0; i < lines.length; i++) {
                                if (lines[i].length > 0) emitError(lines[i]);
                            }
                        }
                        const elapsed = Math.max(1, Math.round(performance.now() - tStart));
                        emitDone(elapsed);
                    }
                }

                runRealPython();
            })();
        </script>
        </body>
        </html>
    """.trimIndent()
}

/**
 * Ejecuta PHP real compilado a WebAssembly mediante php-wasm (seanmorris).
 * Todo el runtime (módulos ESM y binario .wasm) se sirve 100% offline desde
 * `app/src/main/assets/phpwasm/` a través de `WebViewAssetLoader`
 * (`https://appassets.androidplatform.net/assets/phpwasm/`); no se usa CDN.
 * Si los assets faltan o el WebView no soporta WebAssembly, muestra un error claro
 * en la consola sin cerrar la app.
 */
private fun buildPhpRunnerDocument(phpCode: String): String {
    val escapedPhp = JSONObject.quote(phpCode)
    return """
        <!DOCTYPE html>
        <html>
        <head>
            <meta charset="utf-8">
        </head>
        <body>
        <script type="module">
            (function() {
                const PHP_SOURCE = $escapedPhp;
                const PHP_BASE_URL = ${JSONObject.quote(PHP_WASM_LOCAL_BASE_URL)};

                function emitLog(line) {
                    if (window.AndroidSandbox) window.AndroidSandbox.postLog(String(line));
                }
                function emitError(line) {
                    if (window.AndroidSandbox) window.AndroidSandbox.postError(String(line));
                }
                function emitStatus(st) {
                    if (window.AndroidSandbox) window.AndroidSandbox.postStatus(String(st));
                }
                function emitDone(ms) {
                    if (window.AndroidSandbox) window.AndroidSandbox.postDone(ms);
                }

                const ERROR_LINE = /^(Fatal error|Parse error|Warning|Notice|Deprecated|Uncaught|Stack trace|#\d+ |\s+thrown in)/;

                function emitMultiline(text, forceError) {
                    String(text).split('\n').forEach(function(line) {
                        if (!line) return;
                        if (forceError || ERROR_LINE.test(line)) emitError(line);
                        else emitLog(line);
                    });
                }

                async function runRealPhp() {
                    const tStart = performance.now();
                    try {
                        emitStatus('Cargando php-wasm v$PHP_WASM_VERSION offline...');
                        const module = await import(PHP_BASE_URL + 'PhpWeb.mjs');
                        const PhpWeb = module.PhpWeb;
                        if (typeof PhpWeb !== 'function') {
                            throw new Error('PhpWeb no está disponible tras cargar PhpWeb.mjs');
                        }

                        emitStatus('Inicializando PHP 8.4 WebAssembly...');
                        const php = new PhpWeb({
                            print: function(text) { emitMultiline(text, false); },
                            printErr: function(text) { emitMultiline(text, true); }
                        });

                        php.onoutput = function(event) {
                            const detail = event && event.detail ? event.detail[0] : '';
                            emitMultiline(detail, false);
                        };
                        php.onerror = function(event) {
                            const detail = event && event.detail ? event.detail[0] : '';
                            emitMultiline(detail, true);
                        };

                        // Igual que php-cli: si el snippet no trae etiquetas PHP, se ejecuta como script PHP.
                        const source = PHP_SOURCE.indexOf('<?') === -1
                            ? '<?php\n' + PHP_SOURCE
                            : PHP_SOURCE;

                        emitStatus('Ejecutando script PHP...');
                        const tExec = performance.now();
                        const exitCode = await php.run(source);
                        const elapsed = Math.max(1, Math.round(performance.now() - tExec));
                        if (typeof exitCode === 'number' && exitCode !== 0) {
                            emitLog('[Aviso] PHP terminó con código de salida ' + exitCode);
                        }
                        emitDone(elapsed);
                    } catch (err) {
                        const msg = err && err.message ? err.message : String(err);
                        if (msg.indexOf('Failed to fetch') !== -1 ||
                            msg.indexOf('404') !== -1 ||
                            msg.indexOf('WebAssembly') !== -1 ||
                            msg.indexOf('wasm') !== -1) {
                            emitError('No se pudo cargar el runtime PHP (php-wasm). ' +
                                'Verifica que app/src/main/assets/phpwasm/ contiene PhpWeb.mjs, php8.4-web.mjs y el binario .wasm.');
                        }
                        emitError(msg);
                        if (err && err.stack) {
                            String(err.stack).split('\n').slice(1, 5).forEach(function(line) {
                                if (line.trim()) emitError(line.trim());
                            });
                        }
                        emitDone(Math.max(1, Math.round(performance.now() - tStart)));
                    }
                }

                runRealPhp();
            })();
        </script>
        </body>
        </html>
    """.trimIndent()
}

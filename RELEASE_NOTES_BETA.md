# 🦦 Otter Local LLM — `v1.0.2-beta` (Release Optimizado)

Nueva versión beta pública de **Otter Local LLM** (`com.diero777.otterlocalllm`, `versionCode = 4`), compilada en modo **`Release`** y firmada con el mismo certificado oficial RSA-2048 (`upload`) para actualizar directamente sobre instalaciones previas sin perder tus conversaciones.

---

### 🌟 Novedades en `v1.0.2-beta`

#### 1. 🌐 Visor de Código Mejorado + Python Real (Pyodide WebAssembly)
- **Python real (CPython WASM):** Se eliminó el transpilador casero por regex. Ahora los scripts Python se ejecutan en **CPython real mediante Pyodide v0.27.7** servido 100% **offline** con `WebViewAssetLoader` (con fallback automático a CDN en builds locales sin assets).
  - Soporte completo para diccionarios, comprensiones, clases, slicing, f-strings, stdlib, `input()` interactivo mediante diálogo, tracebacks reales en rojo y paquetes de Pyodide.
  - Límite de seguridad de **20 segundos** y botón **Detener** que destruye y recrea el `WebView` para cortar bucles infinitos (`while True`) sin congelar la app.
- **Parser robusto y Empaquetador automático (`CodeBundler`):**
  - Soporta bloques delimitados con ```` ``` ```` y `~~~`, bloques sin cerrar al final del mensaje y cabeceras con lenguaje + archivo (ej. ```` ```html index.html ````, ```` ```css style.css ````).
  - Combina automáticamente bloques separados de **HTML + CSS + JS** de un mismo mensaje en un único documento autocontenido (`HTML+CSS+JS combinado`) con un solo botón **Play**, manteniendo cada bloque original copiable.
  - Empaqueta scripts **JS web** y proyectos **Python multi-archivo** (ej. `utils.py` + `main.py` montados en el sistema de archivos virtual de Pyodide).
- **Plantilla "Modo código ejecutable":** Nuevo perfil optimizado para modelos de 1B–4B que instruye entregar código completo y ejecutable en un solo bloque.

#### 2. 🔁 Control Real Anti-Bucles para Modelos Pequeños
- **Parámetros reales en `llama.cpp` (`LlamaAndroid.launchCompletion`):** Ahora se envían directamente `temperature`, `top_k`, `top_p`, `min_p`, `penalty_repeat` (def. `1.15`), `penalty_last_n` (`128`), `penalty_present` y *stop sequences* nativas por arquitectura (`ChatML`, `Llama 3`, `Gemma`, `Phi-3`, `Mistral`).
- **Perfil automático ≤2B:** Al cargar modelos de hasta 2B parámetros se ajusta automáticamente `repeatPenalty = 1.20`, `temperature = 0.60` y `topK = 30`.
- **Detector de bucles independiente (`LoopDetector`):** Analiza la salida cada ~32 tokens para detectar líneas repetidas, n-gramas de 8 palabras y colas duplicadas. Si detecta un bucle, detiene la generación, muestra *"Se detectó repetición, regenerando…"* y reintenta automáticamente una vez aumentando `repeatPenalty` y `temperature`.

#### 3. 🧠 Gestión Realista de RAM y Contexto Dinámico
- **Carga con `use_mmap = true` y `use_mlock = false`:** Permite al kernel de Android descartar y releer páginas de pesos respaldadas por almacenamiento sin bloquear toda la RAM anónima.
- **Contexto dinámico (`n_ctx`):** Se calcula automáticamente entre `512` y `4096` tokens según `ActivityManager.MemoryInfo` (`availMem`, `lowMemory`) y el tamaño del modelo GGUF, con ventana deslizante y resumen compacto del historial.
- **Descarga proactiva + guardado de sesión KV:** Ante `TRIM_MEMORY_RUNNING_LOW / CRITICAL` o tras 2 minutos en segundo plano, guarda el estado KV en `cacheDir`, libera el modelo y lo recarga bajo demanda al volver.
- **Monitor de RAM transparente:** Muestra el desglose estimado (**Pesos mmap + Caché KV + Margen OS/LMK**) y explica claramente qué es *"RAM Plus / RAM expandible"* del fabricante.

#### 4. 🔐 Pipeline de Releases Seguro con Verificación de Firma
- El workflow de GitHub Actions lee la firma únicamente desde GitHub Secrets (`RELEASE_KEYSTORE_BASE64`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_PASSWORD`) sin fallback que genere claves nuevas.
- Verifica obligatoriamente con `apksigner verify --print-certs` que la huella SHA-256 coincida con `E9:7F:2A:39:16:1E:05:C7:BB:0B:1F:65:D6:6A:A9:5D:09:3C:AD:9C:29:92:C2:AE:68:9F:31:CE:AC:61:7E:82` antes de publicar.

---

### 📥 Instalación

1. Descarga `Otter-Local-LLM-v1.0.2-beta-release.apk` adjunto en este release.
2. Instálalo sobre tu versión anterior sin desinstalar (misma firma verificada).

# 🦦 Otter Local LLM (`v1.0.2-beta`)

<p align="center">
  <img src="public/assets/aistudio/otterLLMblanco_af27c1ec.png" alt="Otter Local LLM Logo" width="160" />
</p>

<p align="center">
  <b>Estudio de Inteligencia Artificial Local (Edge AI) & OpenCode Cloud para Android</b><br/>
  Ejecuta modelos <b>GGUF</b> localmente en RAM mediante <code>llama.cpp</code> (con <code>mmap</code> y anti-bucles) o conecta <b>OpenCode Cloud AI</b>, con visor en vivo de <b>HTML5+CSS+JS</b> y <b>Python real (Pyodide WASM offline)</b>.
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Versi%C3%B3n-v1.0.2--beta-f59e0b?style=for-the-badge" alt="Versión v1.0.2-beta" />
  <img src="https://img.shields.io/badge/Build-Release%20APK-10b981?style=for-the-badge" alt="Build Release" />
  <img src="https://img.shields.io/badge/Android-7.0%2B%20(API%2024%2B)-3ddc84?style=for-the-badge&logo=android&logoColor=white" alt="Android 7.0+" />
  <img src="https://img.shields.io/badge/Package-com.diero777.otterlocalllm-0ea5e9?style=for-the-badge" alt="Package ID" />
</p>

---

## 🌟 Novedades Principales en `v1.0.2-beta`

1. **Python real offline con Pyodide (CPython WebAssembly) + Auto-Bundler Web (`CodeBundler`):**
   - Ejecución real de Python 3 (stdlib, diccionarios, clases, comprensiones, `input()`, tracebacks reales en rojo y proyectos multi-archivo) usando Pyodide `v0.27.7` servido offline vía `WebViewAssetLoader`.
   - Límite de tiempo de 20 segundos y botón **Detener** con recreación de WebView para proteger la app ante bucles infinitos.
   - Parser Markdown robusto (```` ``` ```` y `~~~`, bloques sin cerrar y lenguaje + nombre de archivo) y empaquetador automático que combina HTML + CSS + JS separados en un único paquete ejecutable (`HTML+CSS+JS combinado`).
   - Nueva plantilla **"Modo código ejecutable"** optimizada para modelos de 1B–4B.
   - **Ejecución multi-mensaje:** si el modelo parte un documento en varios mensajes consecutivos del asistente, el botón **Play** del último mensaje empaqueta y ejecuta el documento completo (HTML+CSS+JS combinado o Python multi-bloque). Cada mensaje se parsea por separado para que un bloque sin cerrar no se "coma" el siguiente.
   - **Prompt compacto para modelos ≤2B:** las instrucciones largas de sistema se reducen a una regla breve y se omite el resumen de historial, para que los modelos pequeños no repitan el prompt. La longitud de respuesta se recorta además al espacio libre de la ventana KV, evitando el *context shift* que expulsa el system prompt.

2. **Protección Anti-Bucles en 2 Capas:**
   - **Capa 1 (llama.cpp JNI):** Parámetros reales de muestreo configurables en UI (`temperature`, `topK`, `topP`, `minP`, `repeatPenalty`, `repeatLastN`, `presencePenalty`), perfil automático anti-bucles para modelos ≤2B (`repeatPenalty=1.20`, `temp=0.60`, `topK=30`) y *stop sequences* por familia de modelo (`ChatML`, `Llama 3`, `Gemma`, `Phi-3`, `Mistral`).
   - **Capa 2 (`LoopDetector` independiente):** Revisa la salida cada ~32 tokens, corta bucles de repetición, recorta el texto repetido y reintenta automáticamente una vez con mayor penalización.

3. **Gestión Realista de RAM:**
   - **Modo de carga seleccionable en la pantalla RAM Monitor:**
     - **Almacenamiento (mmap):** `use_mmap=true` + `use_mlock=false`. Los pesos quedan respaldados por el archivo GGUF y el kernel trae solo las páginas que se usan, pudiendo descartar las frías. Permite cargar modelos más grandes que la RAM libre y habilita el *streaming de expertos* en modelos MoE (solo se leen del almacenamiento los expertos activos de cada token).
     - **RAM completa (mlock):** `use_mmap=false` + `use_mlock=true`. Copia y fija todo el modelo en RAM: es más rápido, pero solo si el modelo cabe con holgura.
   - Detección de arquitecturas **MoE** desde la cabecera GGUF (`expert_count` / `expert_used_count`) y recorte automático de `n_ctx` al contexto máximo entrenado del modelo.
   - Cálculo dinámico de ventana de contexto (`n_ctx` entre 512 y 4096) según `ActivityManager.MemoryInfo`, tamaño del modelo y modo de carga, con recorte deslizante del historial.
   - Descarga proactiva ante `onTrimMemory(LOW/CRITICAL)` o tras 2 minutos en segundo plano, guardando la sesión KV en `cacheDir` y recargando bajo demanda al volver.
   - Monitor de RAM con desglose estimado (**Pesos mmap + Caché KV + Margen OS/LMK**) y explicación transparente sobre *"RAM Plus / RAM expandible"*.

4. **Visión Multimodal / OCR & OpenCode Cloud AI:**
   - Adjunta fotos mediante el Android Photo Picker (sin permisos invasivos) para análisis visual y OCR.
   - Alterna entre motor local GGUF offline y modelos en la nube de OpenCode (tiers Gratis, Go y Premium).

---

## 📱 Requisitos de Hardware

| Modo de Uso | RAM Mínima | Procesador Sugerido | Espacio Libre |
| :--- | :--- | :--- | :--- |
| **OpenCode Cloud AI** | 3 GB RAM | Cualquier CPU | 250 MB |
| **GGUF Local (0.5B – 1.5B Q4_K_M)** | 4 GB RAM | Snapdragon 680 / Helio G85+ | 2 GB |
| **GGUF Local (2B – 3.8B Q4_K_M)** | 6 GB – 8 GB RAM | Snapdragon 7+ Gen 2 / Dimensity 8000+ | 5 GB |
| **GGUF Local (7B – 8B Q4_K_M)** | 12 GB – 16 GB RAM | Snapdragon 8 Gen 2 / 3 / Elite | 10 GB |

> **Arquitectura requerida para motor local GGUF:** Android 7.0+ (API 24+) de 64 bits (`arm64-v8a` o `x86_64`).

---

## 🔐 Releases Firmados en GitHub Actions

Consulta la guía completa en [`release/README_RELEASE.md`](release/README_RELEASE.md) para configurar los 3 GitHub Secrets (`RELEASE_KEYSTORE_BASE64`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_PASSWORD`), publicar tags `v*` y verificar la huella SHA-256 del APK:

```text
E9:7F:2A:39:16:1E:05:C7:BB:0B:1F:65:D6:6A:A9:5D:09:3C:AD:9C:29:92:C2:AE:68:9F:31:CE:AC:61:7E:82
```

---

## 📄 Identificación del Proyecto

- **Aplicación:** `Otter Local LLM`
- **Application ID:** `com.diero777.otterlocalllm`
- **Versión:** `1.0.2-beta` (`versionCode = 4`)
- **Autor:** `diero777`

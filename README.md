# 🦦 Otter Local LLM (`v1.0.3-beta`)

<p align="center">
  <img src="public/assets/aistudio/otterLLMblanco_af27c1ec.png" alt="Otter Local LLM Logo" width="160" />
</p>

<p align="center">
  <b>Estudio de Inteligencia Artificial Local (Edge AI) & OpenCode Cloud para Android</b><br/>
  Ejecuta modelos <b>GGUF</b> directamente desde el almacenamiento con <b>mmap</b>, memoria por niveles (almacenamiento → RAM → VRAM) y aceleración <b>GPU Vulkan</b> (Mali/Adreno) mediante un motor nativo propio sobre <code>llama.cpp</code> + JNI. Incluye visor en vivo de <b>HTML5+CSS+JS</b>, <b>Python real (Pyodide WASM offline)</b> y consola <b>PHP offline</b>.
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Versi%C3%B3n-v1.0.3--beta-f59e0b?style=for-the-badge" alt="Versión v1.0.3-beta" />
  <img src="https://img.shields.io/badge/Build-Release%20APK-10b981?style=for-the-badge" alt="Build Release" />
  <img src="https://img.shields.io/badge/Android-7.0%2B%20(API%2024%2B)-3ddc84?style=for-the-badge&logo=android&logoColor=white" alt="Android 7.0+" />
  <img src="https://img.shields.io/badge/ABI-arm64--v8a-0ea5e9?style=for-the-badge" alt="arm64-v8a" />
  <img src="https://img.shields.io/badge/Package-com.diero777.otterlocalllm-0ea5e9?style=for-the-badge" alt="Package ID" />
</p>

---

## 🌟 Novedades Principales en `v1.0.3-beta`

#### 1. 🧠 Motor nativo propio (llama.cpp + JNI + Vulkan)
- Se eliminó la dependencia del AAR `llamacpp-kotlin` y se integró un **puente JNI propio (`libotterllama.so`)** sobre `llama.cpp` compilado para **arm64-v8a** con **Vulkan**.
- Se empaquetan las variantes de CPU con **KleidiAI** (`libggml-cpu-android_armv8.x/armv9.x`) con kernels optimizados `dotprod`/`i8mm`/SME según el chip.
- Binarios alineados a **16 KB** (`p_align 0x4000`), compatibles con teléfonos con páginas de 16 KB.

#### 2. 🎮 Aceleración GPU real (Mali / Adreno) + corrección crítica
- **Corregida la carga del backend Vulkan:** `llama.cpp` solo descubre backends `libggml-vulkan-<variante>.so`; ahora `libggml-vulkan.so` se carga explícitamente y se registra en logcat.
- Nuevo diagnóstico **"Backend nativo"** en la pantalla RAM & Motor: muestra si Vulkan se cargó y qué dispositivos existen (`[GPU] Vulkan0 (Mali-…) | [CPU] CPU`).
- Nuevo **slider de capas en GPU (VRAM)** de 10% a 100%, calculado con el `block_count` real de la cabecera GGUF.
- Con GPU activa se usa **flash-attention** y caché KV **q8_0** para reducir el consumo de RAM.

#### 3. 🧩 Memoria por niveles (almacenamiento → RAM → VRAM)
- **Switches reales** en RAM & Motor:
  - **Cargar pesos desde almacenamiento (mmap):** pesos leídos bajo demanda desde el archivo GGUF.
  - **RAM completa (mlock):** fija todo el modelo en RAM (solo si cabe con holgura).
  - **Aceleración GPU (Vulkan).**
- Al cambiar un switch o un slider, el modelo activo **se recarga automáticamente** para aplicar el cambio.
- **Línea "Activo ahora"** con el estado real del motor: `mmap/mlock • GPU Vulkan (dispositivo) • contexto • hilos`.
- Control de caché de páginas con `posix_fadvise`: **"Soltar pesos de RAM"** y **"Precargar en RAM"**.
- Contexto dinámico (`n_ctx` 512–4096) según RAM libre, tamaño del modelo y modo de carga; recorte al contexto entrenado del modelo.
- Detección de arquitecturas **MoE** (`expert_count` / `expert_used_count`) con streaming de expertos en modo mmap.

#### 4. ⚙️ Ajuste fino de rendimiento
- Nuevo **slider de hilos de CPU** (`n_threads`): automático (mitad de núcleos, máx. 6) o manual de 1 a N núcleos. Se aplica en la siguiente respuesta sin recargar el modelo (`llama_set_n_threads`).
- Diagnóstico en la línea del motor: `mmap/mlock • GPU Vulkan (X/Y capas) • hilos • carga ms + contexto ms`.

#### 5. 💬 Chat limpio y consolas offline
- **Chat sin mensajes precargados** de ningún tipo; solo responde el modelo real.
- Sin respuestas sintéticas ("soul"/plantillas): si el motor falla, se muestra el error real.
- **Consola Python offline** con Pyodide `0.27.7` y **consola PHP offline** con `php-wasm 8.4.1` empaquetadas en el APK.
- Empaquetado multi-mensaje de código (HTML+CSS+JS o Python multi-archivo) y plantilla **"Modo código ejecutable"**.
- Protección anti-bucles (`LoopDetector`) y prompt compacto para modelos ≤2B.

> Esta versión consolida además lo presentado en `v1.0.2-beta`: Python real offline con Pyodide, consolas sin conexión, anti-bucles en dos capas, gestión dinámica de RAM y soporte de OpenCode Cloud AI.

---

## 📱 Requisitos de Hardware

| Modo de Uso | RAM Mínima | Procesador Sugerido | Espacio Libre |
| :--- | :--- | :--- | :--- |
| **OpenCode Cloud AI** | 3 GB RAM | Cualquier CPU | 250 MB |
| **GGUF Local (0.5B – 1.5B Q4_K_M)** | 4 GB RAM | Snapdragon 680 / Helio G85+ | 2 GB |
| **GGUF Local (2B – 3.8B Q4_K_M)** | 6 GB – 8 GB RAM | Snapdragon 7+ Gen 2 / Dimensity 8000+ | 5 GB |
| **GGUF Local (7B – 8B Q4_K_M)** | 12 GB – 16 GB RAM | Snapdragon 8 Gen 2 / 3 / Elite | 10 GB |

> **Arquitectura requerida para el motor local GGUF:** Android 7.0+ (API 24+) de 64 bits **`arm64-v8a`**.

---

## 📥 Descarga e Instalación

Los APK y AAB se publican en la sección de **[Releases](https://github.com/Diero15/Otter-Local-LLM/releases)** del repositorio.

- Descarga el APK de la versión más reciente (`Otter-Local-LLM-v1.0.3-beta-release.apk` o la variante local `-release-local.apk`).
- Si tienes instalada una versión anterior firmada con otro certificado, **desinstálala antes de instalar**.
- Tras abrir la app, revisa **RAM & Motor → "Backend nativo"** para confirmar si Vulkan está disponible en tu teléfono.

---

## 📚 Documentación

- [`docs/RENDIMIENTO_Y_HILOS.md`](docs/RENDIMIENTO_Y_HILOS.md) — guía de rendimiento, hilos de CPU, capas GPU y diagnóstico Vulkan.
- [`docs/MODELOS_MOE_LIGEROS.md`](docs/MODELOS_MOE_LIGEROS.md) — modelos MoE ligeros compatibles.
- [`RELEASE_NOTES_BETA.md`](RELEASE_NOTES_BETA.md) — notas completas de la última versión.
- [`release/README_RELEASE.md`](release/README_RELEASE.md) — guía de releases y firma con GitHub Actions.

---

## 🔐 Firmas y Releases en GitHub Actions

Las releases se compilan y publican con el workflow [`.github/workflows/android-release.yml`](.github/workflows/android-release.yml). La firma oficial se configura **únicamente** mediante GitHub Secrets (`RELEASE_KEYSTORE_BASE64`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_PASSWORD` y, opcionalmente, `RELEASE_CERT_SHA256` para verificar la huella del APK). **No se almacena ningún keystore ni contraseña en el repositorio.**

Consulta [`release/README_RELEASE.md`](release/README_RELEASE.md) para configurar los Secrets y publicar una release con un tag `v*` o mediante `workflow_dispatch`.

---

## 📄 Identificación del Proyecto

- **Aplicación:** `Otter Local LLM`
- **Application ID:** `com.diero777.otterlocalllm`
- **Versión:** `1.0.3-beta` (`versionCode = 5`)
- **Arquitectura:** `arm64-v8a`
- **Autor:** `diero777`

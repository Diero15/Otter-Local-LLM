# 🦦 Otter Local LLM — `v1.0.3-beta` (Release Optimizado)

Nueva versión beta pública de **Otter Local LLM** (`com.diero777.otterlocalllm`, `versionCode = 5`), compilada en modo **`Release`** para Android **arm64-v8a**.

> 📦 **APKs adjuntos:**
> - `Otter-Local-LLM-v1.0.3-beta-release.apk` — compilado y firmado automáticamente por GitHub Actions.
> - `Otter-Local-LLM-v1.0.3-beta-release-local.apk` — build local firmado con `release-local.jks` (el probado en dispositivo).
> - `Otter-Local-LLM-v1.0.3-beta-release.aab` — Android App Bundle.
>
> ⚠️ Ambas firmas son de desarrollo (los Secrets de firma oficial aún no están configurados en el repositorio). Si tienes instalada una versión anterior, **desinstálala antes de instalar** esta, porque la firma cambia entre builds.

---

### 🚀 Novedades en `v1.0.3-beta`

#### 1. 🧠 Motor nativo propio (llama.cpp + JNI + Vulkan)
- Se eliminó la dependencia del AAR `llamacpp-kotlin` y se integró un **puente JNI propio (`libotterllama.so`)** sobre llama.cpp compilado para arm64 con **Vulkan**.
- Se empaquetan las variantes de CPU con **KleidiAI** (`libggml-cpu-android_armv8.x/armv9.x`) con kernels optimizados dotprod/i8mm/SME según el chip.
- Binarios alineados a **16 KB** (`p_align 0x4000`), compatibles con teléfonos con páginas de 16 KB.

#### 2. 🎮 Aceleración GPU real (Mali / Adreno) + corrección crítica
- **Corregida la carga del backend Vulkan:** llama.cpp solo descubre `libggml-vulkan-<variante>.so`; ahora `libggml-vulkan.so` se carga explícitamente y se registra en logcat.
- Nuevo diagnóstico **"Backend nativo"** en RAM & Motor: muestra si Vulkan se cargó y qué dispositivos existen (`[GPU] Vulkan0 (Mali-…) | [CPU] CPU`).
- Nuevo **slider de capas en GPU (VRAM)** de 10% a 100%, calculado con `block_count` real de la cabecera GGUF.
- Con GPU activa se usa **flash-attention** y caché KV **q8_0** para reducir RAM.

#### 3. 🧩 Memoria por niveles (almacenamiento → RAM → VRAM)
- **Switches reales** en RAM & Motor (reemplazan chips):
  - **Cargar pesos desde almacenamiento (mmap):** pesos leídos bajo demanda desde el GGUF.
  - **RAM completa (mlock):** fija todo el modelo en RAM (solo si cabe con holgura).
  - **Aceleración GPU (Vulkan).**
- Al cambiar un switch o slider, el modelo activo **se recarga automáticamente** para aplicar el cambio.
- **Línea "Activo ahora"** con el estado real del motor: `mmap/mlock • GPU Vulkan (dispositivo) • contexto • hilos`.
- Control de caché de páginas con `posix_fadvise`: **"Soltar pesos de RAM"** y **"Precargar en RAM"**.
- Contexto dinámico (`n_ctx` 512–4096) según RAM libre, tamaño del modelo y modo de carga; recorte al contexto entrenado del modelo.
- Detección de arquitecturas **MoE** (`expert_count`/`expert_used_count`) con streaming de expertos en modo mmap.

#### 4. ⚙️ Ajuste fino de rendimiento
- Nuevo **slider de hilos de CPU** (`n_threads`): automático (mitad de núcleos, máx. 6) o manual de 1 a N núcleos. Se aplica en la siguiente respuesta sin recargar el modelo (`llama_set_n_threads`).
- Diagnóstico en la línea del motor: `mmap/mlock • GPU Vulkan (X/Y capas) • hilos • carga ms + contexto ms`.

#### 5. 💬 Chat limpio y consolas offline
- **Chat sin mensajes precargados** de ningún tipo; solo responde el modelo real.
- Sin respuestas sintéticas ("soul"/plantillas): si el motor falla, se muestra el error real.
- **Consola Python offline** con Pyodide 0.27.7 y **consola PHP offline** con php-wasm 8.4.1 empaquetadas en el APK.
- Empaquetado multi-mensaje de código (HTML+CSS+JS o Python multi-archivo) y plantilla "Modo código ejecutable".
- Protección anti-bucles (`LoopDetector`) y prompt compacto para modelos ≤2B.

---

### 📲 Instalación

1. Descarga el APK adjunto en este release (`Otter-Local-LLM-v1.0.3-beta-release.apk`, o la variante `-release-local.apk`).
2. Instálalo (si tienes una versión previa con otra firma, desinstálala primero).
3. Abre **RAM & Motor** y revisa **"Backend nativo"** para confirmar si Vulkan está disponible en tu teléfono.

### 📄 Documentación

- `docs/RENDIMIENTO_Y_HILOS.md` — guía de rendimiento, hilos, capas GPU y diagnóstico Vulkan.
- `docs/MODELOS_MOE_LIGEROS.md` — modelos MoE ligeros compatibles.

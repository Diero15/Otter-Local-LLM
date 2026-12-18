# ⚡ Rendimiento y ajuste de hilos (CPU/GPU)

> Última actualización: 17-dic-2026 · APK `Otter-Local-LLM-v1.0.2-release-local.apk`

## Dónde se ajusta

En **RAM & Motor**:

1. **Switch "Cargar pesos desde almacenamiento"** → `mmap` (bajo demanda) o `mlock` (todo en RAM).
2. **Switch "Aceleración GPU (Vulkan)"** → capas en GPU (Mali/Adreno) si el driver lo soporta.
3. **Slider "Hilos de CPU para inferencia"** → `n_threads` de llama.cpp.
   - `Automático` = mitad de los núcleos, máximo 6.
   - Se aplica en la **siguiente respuesta** sin recargar el modelo (el JNI llama a `llama_set_n_threads`).
4. **Línea "Activo ahora"** → muestra lo que el motor tiene cargado de verdad: `mmap/mlock`, GPU disponible, contexto y hilos.

## Cómo medir (mismo modelo, mismo prompt)

Anota `tok/s` que aparece bajo la respuesta y la RAM libre del monitor.

| Combinación | tok/s | RAM libre |
|---|---|---|
| mmap + CPU (auto) | | |
| mmap + CPU (4 hilos) | | |
| mlock + CPU (auto) | | |
| mmap + GPU | | |
| mlock + GPU | | |

## Reglas prácticas

- **Más hilos no siempre es más rápido**: los núcleos "pequeños" (little) frenan al resto.
  Si el teléfono tiene 4 grandes + 4 pequeños, prueba con 4 hilos.
- **Calentamiento (throttling)**: tras 1–2 minutos de generación la frecuencia baja. Mide la
  primera respuesta, no la quinta.
- **mmap vs mlock**: `mlock` es más rápido si el modelo cabe con holgura en RAM; si no cabe,
  provoca presión de memoria y el sistema mata el proceso (OOM). Con `mmap` el kernel puede
  descartar páginas y el modelo puede ser mayor que la RAM.
- **GPU**: la GPU comparte la RAM física, así que activarla no libera memoria; puede subir
  el uso. Si `Activo ahora` dice "sin GPU Vulkan", el driver no expone Vulkan y todo va a CPU.
- **KleidiAI** está activado en las variantes `libggml-cpu-android_armv*.so`: usa los
  micro-kernels dotprod/i8mm/SME del chip. Sin él, la caída era ~3x.

## Backend Vulkan: bug corregido (17-dic-2026)

llama.cpp solo descubre backends llamados `libggml-vulkan-<variante>.so`, pero el nuestro
se empaqueta como `libggml-vulkan.so`. Resultado: **Vulkan nunca se cargaba** y todo corría
en CPU aunque el switch de GPU estuviera encendido.

Corrección en `otter_llama.cpp`:
- Tras `ggml_backend_load_all_from_path(dir)` se llama a `ggml_backend_load("<dir>/libggml-vulkan.so")`
  explícitamente y se registra el resultado en logcat (`otterllama`).
- Nuevo JNI `backendInfoNative()` que devuelve `Vulkan OK | [GPU] Vulkan0 (Mali-…) | [CPU] CPU`
  o `Vulkan no disponible | ...`.
- La UI muestra **"Backend nativo: …"** en RAM & Motor (sin necesidad de cargar modelo).
- Nuevo slider **"Capas del modelo en GPU (VRAM)"** (10–100%) usando `*.block_count` de la cabecera GGUF.

Memoria por niveles (equivalente a lo que hacen los runtimes de PC tipo Strata):
1. **Almacenamiento**: pesos GGUF con `mmap` (páginas bajo demanda).
2. **RAM**: caché de páginas + caché KV (q8_0 con GPU/flash-attn).
3. **VRAM**: capas enviadas a la GPU por Vulkan según el %.

## Referencias internas

- `GGUFEngine.kt` → `effectiveThreadCount()`, `updateThreadCount()`.
- `otter_llama.cpp` → `cparams.n_threads`, `llama_set_n_threads` antes de cada generación.
- `RamMonitorScreen.kt` → switches y slider.

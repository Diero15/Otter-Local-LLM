# Modelos MoE ligeros para streaming de expertos en Android

**Proyecto:** Otter Local LLM  
**Fecha de verificación:** 13 de diciembre de 2026  
**Alcance:** modelos MoE con GGUF real, pensados para ejecutarse en CPU con `llama.cpp` + `mmap` en un teléfono Android.

---

## Resumen ejecutivo

Se investigaron 17 modelos MoE (o presuntamente MoE) y se verificaron **13 modelos con GGUF real** (14 archivos, contando un Q4_K_S alternativo) mediante peticiones HTTP `HEAD`. De ellos, **6 caben en 10 GB o menos en Q4_K_M** y solo **3 se recomiendan** para la app:

| Puesto | Modelo | Q4_K_M | Por qué |
|---|---|---:|---|
| 1 | **Granite-3.1-3B-A800M-Instruct** | 1 923,5 MB | 40 expertos, top-8, ~800 M activos: el mejor equilibrio tamaño/calidad para la mayoría de teléfonos. |
| 2 | **OLMoE-1B-7B-0924-Instruct** | 4 018,3 MB | 64 expertos, top-8, ~1,3 B activos: más calidad que Granite, todavía manejable en 6-8 GB de RAM. |
| 3 | **DeepSeek-V2-Lite-Chat** | 9 884,3 MB | La mayor calidad del grupo ≤10 GB, pero solo para gama alta (≥12 GB de RAM y UFS rápida). |

Los demás quedaron descartados por tamaño (>10 GB), por no tener GGUF real, por no ser MoE o por ser modelos comunitarios sin garantías.

---

## 1. Qué es el “streaming de expertos” con mmap

Un modelo **MoE** (*Mixture of Experts*) sustituye parte de las capas *feed-forward* por un conjunto de expertos y un *router*. Para cada token, el router elige los `k` expertos más adecuados (por ejemplo, 8 de 64) y solo esos expertos se multiplican. El resto de los expertos no participa en ese token.

Con **mmap**, los pesos del GGUF no se copian enteros a la RAM: el archivo queda mapeado en el espacio de direcciones del proceso y el sistema operativo carga páginas **bajo demanda**. Cuando un token activa un experto, se tocan sus tensores; el kernel trae esas páginas desde el almacenamiento a la *page cache*. Si la memoria aprieta, el kernel puede descartar páginas frías (expertos que no se están usando) y volver a leerlas más tarde.

Eso es el *streaming de expertos*: en cada token solo se leen del almacenamiento los expertos activos, no los 10-30 GB completos del modelo.

### Qué se queda residente y qué se transmite

| Parte del modelo | Comportamiento con mmap |
|---|---|
| Embeddings, atención, *router*, *shared experts*, normas | Se tocan en casi todos los tokens: permanecen calientes en la page cache. |
| Expertos enrutados (FFN) | Solo los `k` elegidos por token y por capa: se leen cuando hacen falta y se pueden descartar después. |
| Caché KV | No forma parte del GGUF: vive en RAM anónima y crece con el contexto. |

### Implicaciones prácticas

- **El archivo puede ser mayor que la RAM libre**, pero el conjunto caliente (parte no experta + expertos frecuentes + caché KV + app) debe caber con holgura. Si no, el teléfono entra en *thrashing*: lee y descarta páginas sin parar y la generación se vuelve lentísima.
- **El prefill es más pesado que la generación.** Al procesar un prompt, muchos tokens distintos activan expertos distintos, así que el conjunto de expertos tocados es mucho mayor. La generación token a token es donde el streaming brilla.
- **La caché KV se suma al presupuesto.** Con 4 096 tokens de contexto y arquitecturas típicas de 8 cabezas KV y 32 capas, la caché KV en FP16 ronda los 0,5 GB; a 16 384 tokens se acerca a 2 GB. En un teléfono conviene quedarse en 2 048-4 096 tokens.
- **La velocidad depende del almacenamiento.** UFS 3.x/4.x y lecturas de bloques grandes ayudan; una microSD lenta arruina la experiencia.
- **`use_mmap=true` + `use_mlock=false` es la configuración correcta** para este caso. `mlock` fijaría todo el modelo en RAM y anularía el streaming.
- **No todos los MoE se benefician igual.** Cuantos más expertos haya y menos se activen, más pequeña es la fracción leída por token. Un MoE con top-8 sobre 40 expertos lee el 20 % de los expertos; uno con top-8 sobre 64 lee el 12,5 %; uno con top-2 sobre 16 lee el 12,5 % pero activa muchos parámetros por experto.

---

## 2. Metodología

1. Búsqueda en la API de Hugging Face (`/api/models?search=...&filter=gguf`) y revisión de los árboles de archivos (`/api/models/<repo>/tree/main?recursive=true`).
2. Para cada GGUF candidato se ejecutó `Invoke-WebRequest -Method Head` sobre la URL de descarga de Hugging Face (`/<repo>/resolve/main/<archivo>.gguf`). Hugging Face responde con **302** hacia su CDN y luego **200**; el tamaño se tomó del `Content-Length` final, en MiB (1 MB = 1 048 576 bytes).
3. Se comparó preferentemente **Q4_K_M** (o `MXFP4` cuando es el único quant oficial, como en GPT-OSS).
4. El soporte de arquitectura en `llama.cpp` se contrastó con la lista de `src/llama-arch.cpp` del repositorio `ggml-org/llama.cpp` (diciembre de 2026).
5. **Lo que sí está verificado:** existencia del archivo, URL, tamaño, código HTTP y soporte de arquitectura. **Lo que no:** velocidad real, calidad de respuesta y consumo energético en un teléfono concreto. Eso requiere medirlo en el dispositivo.

---

## 3. Tabla comparativa

### 3.1 Aptos o viables (≤ 10 GB en Q4_K_M)

| Modelo | GGUF verificado (Q4_K_M) | Tamaño | Expertos (total / por token) | Parámetros (total / activos) | Veredicto |
|---|---|---:|---|---|---|
| Granite-3.0-1B-A400M-Instruct | [bartowski/granite-3.0-1b-a400m-instruct-Q4_K_M.gguf](https://huggingface.co/bartowski/granite-3.0-1b-a400m-instruct-GGUF/resolve/main/granite-3.0-1b-a400m-instruct-Q4_K_M.gguf) | 783,8 MB | 32 / 8 | 1,33 B / 0,4 B | ✅ Gama baja |
| Granite-3.1-3B-A800M-Instruct | [bartowski/granite-3.1-3b-a800m-instruct-Q4_K_M.gguf](https://huggingface.co/bartowski/granite-3.1-3b-a800m-instruct-GGUF/resolve/main/granite-3.1-3b-a800m-instruct-Q4_K_M.gguf) | 1 923,5 MB | 40 / 8 | 3,30 B / 0,8 B | ✅ **Recomendado** |
| Granite-3.0-3B-A800M-Instruct | [bartowski/granite-3.0-3b-a800m-instruct-Q4_K_M.gguf](https://huggingface.co/bartowski/granite-3.0-3b-a800m-instruct-GGUF/resolve/main/granite-3.0-3b-a800m-instruct-Q4_K_M.gguf) | 1 964,0 MB | 40 / 8 | 3,37 B / 0,8 B | ✅ Alternativa a 3.1 |
| OLMoE-1B-7B-0924-Instruct | [allenai/olmoe-1b-7b-0924-instruct-q4_k_m.gguf](https://huggingface.co/allenai/OLMoE-1B-7B-0924-Instruct-GGUF/resolve/main/olmoe-1b-7b-0924-instruct-q4_k_m.gguf) | 4 018,3 MB | 64 / 8 | 6,92 B / ~1,3 B | ✅ **Recomendado** |
| Qwen1.5-MoE-A2.7B-Chat | [duyntnet/Qwen1.5-MoE-A2.7B-Chat-Q4_K_M.gguf](https://huggingface.co/duyntnet/Qwen1.5-MoE-A2.7B-Chat-imatrix-GGUF/resolve/main/Qwen1.5-MoE-A2.7B-Chat-Q4_K_M.gguf) | 9 056,3 MB | 60 / 4 | 14,32 B / 2,7 B | ⚠️ Viable, modelo antiguo |
| DeepSeek-V2-Lite-Chat | [mradermacher/DeepSeek-V2-Lite-Chat.Q4_K_M.gguf](https://huggingface.co/mradermacher/DeepSeek-V2-Lite-Chat-GGUF/resolve/main/DeepSeek-V2-Lite-Chat.Q4_K_M.gguf) | 9 884,3 MB | 64 + 2 compartidos / 6 | 15,71 B / 2,4 B | ⚠️ Solo gama alta |

> Todos los enlaces de esta tabla devolvieron `302 → 200` y un `Content-Length` coincidente con el tamaño mostrado.

### 3.2 Descartados por tamaño (> 10 GB)

| Modelo | GGUF verificado | Tamaño | Expertos (total / por token) | Parámetros (total / activos) | Motivo |
|---|---|---:|---|---|---|
| Ling-lite | [bartowski/inclusionAI_Ling-lite-Q4_K_M.gguf](https://huggingface.co/bartowski/inclusionAI_Ling-lite-GGUF/resolve/main/inclusionAI_Ling-lite-Q4_K_M.gguf) | 10 657,8 MB | 64 / 6 | 16,80 B / 2,75 B | Supera los 10 GB. Existe Q4_K_S de 9 745,9 MB ([verificado](https://huggingface.co/bartowski/inclusionAI_Ling-lite-GGUF/resolve/main/inclusionAI_Ling-lite-Q4_K_S.gguf)), pero pierde calidad. |
| GPT-OSS-20B | [ggml-org/gpt-oss-20b-MXFP4.gguf](https://huggingface.co/ggml-org/gpt-oss-20b-GGUF/resolve/main/gpt-oss-20b-MXFP4.gguf) | 11 548,6 MB | 32 / 4 | 20,91 B / 3,6 B | 11,5 GB; no hay Q4_K_M oficial, el quant nativo es MXFP4. |
| ERNIE-4.5-21B-A3B-PT | [unsloth/ERNIE-4.5-21B-A3B-PT-Q4_K_M.gguf](https://huggingface.co/unsloth/ERNIE-4.5-21B-A3B-PT-GGUF/resolve/main/ERNIE-4.5-21B-A3B-PT-Q4_K_M.gguf) | 12 713,4 MB | s/d | ~21 B / 3 B | 12,7 GB; demasiado para un teléfono. |
| Qwen3-30B-A3B | [Qwen/Qwen3-30B-A3B-Q4_K_M.gguf](https://huggingface.co/Qwen/Qwen3-30B-A3B-GGUF/resolve/main/Qwen3-30B-A3B-Q4_K_M.gguf) | 17 697,0 MB | 128 / 8 | 30,53 B / 3 B | 17,7 GB; excelente MoE, pero de escritorio. |
| Phi-3.5-MoE-instruct | [bartowski/Phi-3.5-MoE-instruct-Q4_K_M.gguf](https://huggingface.co/bartowski/Phi-3.5-MoE-instruct-GGUF/resolve/main/Phi-3.5-MoE-instruct-Q4_K_M.gguf) | 24 171,8 MB | 16 / 2 | 41,87 B / 6,6 B | 24,2 GB; el más pesado del estudio. |

### 3.3 Descartados por no tener GGUF real o por no ser MoE

| Modelo | Estado | Detalle verificado |
|---|---|---|
| JetMoE-8B-Chat | ❌ Sin GGUF | Los repos [chenhunghan/jetmoe-8b-chat-GGUF](https://huggingface.co/chenhunghan/jetmoe-8b-chat-GGUF) y [jessica07/jetmoe-8b-GGUF](https://huggingface.co/jessica07/jetmoe-8b-GGUF) solo contienen `.gitattributes`, sin archivos `.gguf`. Además, `llama.cpp` no lista la arquitectura `jetmoe` en `src/llama-arch.cpp`. |
| MiniCPM-MoE-8x2B | ❌ Sin GGUF | [openbmb/MiniCPM-MoE-8x2B](https://huggingface.co/openbmb/MiniCPM-MoE-8x2B) declara 8 expertos y top-2, pero no publica GGUF; los GGUF con “minicpm” encontrados corresponden a otros modelos o mezclas no equivalentes. |
| Nemotron-Mini-4B-Instruct | ❌ No es MoE | Su configuración usa `NemotronForCausalLM` (modelo denso, 4 B). No aporta streaming de expertos. |
| Granite-Switch-4.1-8B | ❌ No es MoE disperso | `GraniteSwitchForCausalLM` declara `num_local_experts = 0`; es una arquitectura “switch” con adaptadores, no un MoE clásico con expertos enrutados. Hay GGUF oficial, pero no aplica a esta comparativa. |

### 3.4 Experimentales (sin garantías de calidad)

| Modelo | GGUF verificado | Tamaño | Expertos (total / por token) | Parámetros (total / activos) | Nota |
|---|---|---:|---|---|---|
| Qwen3.5-2B-MoE-A1.3B | [bayliner1980/Qwen35-2B-MoE-A1.3B-Q4_K_M.gguf](https://huggingface.co/bayliner1980/Qwen3.5-2B-MoE-A1.3B-GGUF/resolve/main/Qwen35-2B-MoE-A1.3B-Q4_K_M.gguf) | 1 277,4 MB | 32 / 12 | 1,89 B / 1,3 B | Construcción comunitaria sobre arquitectura `qwen35moe`; soporte reciente en `llama.cpp`, calidad desconocida. |
| wikimind-moe-3B-A0.9B | [Tom09S/wikimind-moe-3B-A0.9B-Q4_K_M.gguf](https://huggingface.co/Tom09S/wikimind-moe-3B-A0.9B/resolve/main/wikimind-moe-3B-A0.9B-Q4_K_M.gguf) | 1 752,6 MB | 10 / 2 | 2,97 B / 0,9 B | Fine-tune comunitario con base `qwen3moe`; útil para experimentar, no para producción. |

---

## 4. Fichas de los modelos recomendados

### 4.1 Granite-3.1-3B-A800M-Instruct

- **Repo:** [bartowski/granite-3.1-3b-a800m-instruct-GGUF](https://huggingface.co/bartowski/granite-3.1-3b-a800m-instruct-GGUF)
- **Archivo verificado:** `granite-3.1-3b-a800m-instruct-Q4_K_M.gguf` → **1 923,5 MB**, HTTP `302 → 200`.
- **Arquitectura:** `granitemoe` (soportada por `llama.cpp`), 32 capas, 40 expertos, top-8, 8 cabezas KV.
- **Parámetros:** 3,30 B totales, ~800 M activos.
- **Contexto:** hasta 131 072 tokens en la ficha original; en el teléfono conviene usar 2 048-4 096.
- **Por qué conviene:** es el mejor equilibrio del estudio. Cabe en cualquier teléfono moderno, el working set de expertos es pequeño (8 de 40 por token y capa), y la parte no experta es modesta. Ideal para respuestas de chat rápidas con consumo de RAM bajo.
- **Por qué no siempre:** su capacidad es la de un modelo de ~3 B; para tareas de razonamiento complejo se queda corto frente a DeepSeek-V2-Lite.

### 4.2 OLMoE-1B-7B-0924-Instruct

- **Repo:** [allenai/OLMoE-1B-7B-0924-Instruct-GGUF](https://huggingface.co/allenai/OLMoE-1B-7B-0924-Instruct-GGUF)
- **Archivo verificado:** `olmoe-1b-7b-0924-instruct-q4_k_m.gguf` → **4 018,3 MB**, HTTP `302 → 200`.
- **Arquitectura:** `olmoe` (soportada por `llama.cpp`), 16 capas, 64 expertos, top-8, 16 cabezas KV.
- **Parámetros:** 6,92 B totales, ~1,3 B activos.
- **Contexto:** 4 096 tokens.
- **Por qué conviene:** mucha capacidad total con muy poco trabajo por token. Es el MoE “de libro” para streaming: 8 de 64 expertos por token y capa. En un teléfono de 6-8 GB ofrece más calidad que Granite sin acercarse a los 10 GB.
- **Por qué no siempre:** el archivo de 4 GB más la caché KV deja menos margen en teléfonos de 4 GB. Además, el prefill con prompts largos toca muchos expertos y puede sentirse lento.

### 4.3 DeepSeek-V2-Lite-Chat

- **Repo:** [mradermacher/DeepSeek-V2-Lite-Chat-GGUF](https://huggingface.co/mradermacher/DeepSeek-V2-Lite-Chat-GGUF)
- **Archivo verificado:** `DeepSeek-V2-Lite-Chat.Q4_K_M.gguf` → **9 884,3 MB**, HTTP `302 → 200`.
- **Arquitectura:** `deepseek2` (soportada por `llama.cpp`), 27 capas, 64 expertos enrutados + 2 compartidos, top-6, MLA.
- **Parámetros:** 15,71 B totales, 2,4 B activos.
- **Contexto:** hasta 163 840 tokens en la ficha; usar 2 048-4 096 en el teléfono.
- **Por qué conviene:** es el de mayor calidad del grupo ≤10 GB y usa atención MLA, que comprime la caché KV. En un teléfono de 12 GB con UFS rápida es la opción “grande”.
- **Por qué no siempre:** 9,9 GB dejan poco margen para la caché KV, la app y el sistema. En un teléfono de 8 GB el *thrashing* es probable. Requiere almacenamiento rápido.

### 4.4 Granite-3.0-1B-A400M-Instruct (ultra ligero)

- **Repo:** [bartowski/granite-3.0-1b-a400m-instruct-GGUF](https://huggingface.co/bartowski/granite-3.0-1b-a400m-instruct-GGUF)
- **Archivo verificado:** `granite-3.0-1b-a400m-instruct-Q4_K_M.gguf` → **783,8 MB**, HTTP `302 → 200`.
- **Arquitectura:** `granitemoe`, 24 capas, 32 expertos, top-8.
- **Parámetros:** 1,33 B totales, ~400 M activos.
- **Por qué conviene:** menos de 1 GB. Es la opción para teléfonos de 4 GB o para respuestas rápidas de bajo consumo. La calidad es limitada, pero el streaming de expertos es casi trivial.
- **Por qué no siempre:** poca capacidad de razonamiento y de contexto útil.

### 4.5 Qwen1.5-MoE-A2.7B-Chat (viable, legado)

- **Repo:** [duyntnet/Qwen1.5-MoE-A2.7B-Chat-imatrix-GGUF](https://huggingface.co/duyntnet/Qwen1.5-MoE-A2.7B-Chat-imatrix-GGUF)
- **Archivo verificado:** `Qwen1.5-MoE-A2.7B-Chat-Q4_K_M.gguf` → **9 056,3 MB**, HTTP `302 → 200`.
- **Arquitectura:** `qwen2moe`, 24 capas, 60 expertos, top-4.
- **Parámetros:** 14,32 B totales, 2,7 B activos.
- **Por qué conviene:** top-4 sobre 60 expertos (6,7 % por token) y buena calidad de chat para su época.
- **Por qué no siempre:** es un modelo de 2024, hoy superado por DeepSeek-V2-Lite con un tamaño similar; y 9 GB siguen siendo mucho para un teléfono.

---

## 5. Recomendación final

1. **Granite-3.1-3B-A800M-Instruct Q4_K_M (1 923,5 MB)** para la mayoría de usuarios. Es el mejor equilibrio entre RAM, velocidad y calidad; funciona incluso en teléfonos de 6 GB.
2. **OLMoE-1B-7B-0924-Instruct Q4_K_M (4 018,3 MB)** para teléfonos de 6-8 GB que quieran más capacidad. Su relación parámetros activos/totales es la mejor del grupo.
3. **DeepSeek-V2-Lite-Chat Q4_K_M (9 884,3 MB)** solo para gama alta (≥12 GB de RAM y UFS 3.1 o superior). Es la mayor calidad en ≤10 GB, pero sin margen para contextos largos.

Si el objetivo es un modo “ultra ligero” para cualquier teléfono, añadir **Granite-3.0-1B-A400M-Instruct Q4_K_M (783,8 MB)** como cuarta opción de bajo consumo.

---

## 6. Ajustes prácticos para Otter en Android

- **Espacio libre:** reserva al menos 1,5× el tamaño del GGUF. mmap no duplica el archivo en RAM, pero la page cache y los archivos temporales necesitan margen.
- **Contexto:** empieza con `n_ctx = 2048` o `4096`. Cada token extra de contexto suma caché KV y reduce el margen para expertos.
- **Configuración:** `use_mmap = true` y `use_mlock = false`. Nunca `mlock` en este escenario.
- **Lote de prompt:** un `n_batch` pequeño reduce el pico de expertos activos durante el prefill.
- **Almacenamiento:** el GGUF debe estar en almacenamiento interno rápido, no en una microSD lenta.
- **Selección de modelo:** usa la detección de `expert_count` / `expert_used_count` de la cabecera GGUF que ya implementa Otter para mostrar el ratio de expertos activos.
- **Medición:** prueba siempre en el dispositivo concreto. Un MoE que va bien en un gama alta puede hacer *thrashing* en un gama media con 6 GB.

---

## 7. Referencias

- [llama.cpp: lista de arquitecturas soportadas](https://github.com/ggml-org/llama.cpp/blob/master/src/llama-arch.cpp)
- [llama.cpp: MoE cache](https://github.com/ggml-org/llama.cpp/blob/master/docs/moe-cache.md)
- [OLMoE-1B-7B-0924-Instruct-GGUF](https://huggingface.co/allenai/OLMoE-1B-7B-0924-Instruct-GGUF)
- [Granite-3.1-3B-A800M-Instruct-GGUF](https://huggingface.co/bartowski/granite-3.1-3b-a800m-instruct-GGUF)
- [DeepSeek-V2-Lite-Chat-GGUF](https://huggingface.co/mradermacher/DeepSeek-V2-Lite-Chat-GGUF)

> Verificación realizada el 13 de diciembre de 2026. Los enlaces y tamaños pueden cambiar si los autores actualizan los repositorios.

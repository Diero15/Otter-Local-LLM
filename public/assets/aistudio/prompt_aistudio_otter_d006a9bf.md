# PROMPT PARA GOOGLE AI STUDIO — Otter Local LLM (v1.0.2-beta)

Copia todo lo que está debajo de la línea y pégalo en AI Studio.

---

Actúa como ingeniero Android senior (Kotlin + Jetpack Compose + llama.cpp JNI). Trabaja SOBRE el código existente del proyecto "Otter Local LLM" (applicationId `com.diero777.otterlocalllm`). No reescribas la app ni cambies la arquitectura: haz cambios quirúrgicos en los archivos que ya existen. Antes de tocar nada, lee estos archivos completos:

- `app/src/main/java/com/example/ui/components/CodeSandboxDialog.kt`
- `app/src/main/java/com/example/ui/screens/ChatScreen.kt` (en especial `parseMessageSegments`, `formatCodeWithProperIndentation` y el uso de `isExecutableCodeLanguage` / `CodeSandboxDialog`)
- `app/src/main/java/com/example/GGUFEngine.kt`, `AIEngine.kt`, `domain/EdgeModels.kt` (`InferenceConfig`)
- `app/src/main/java/com/example/ui/EdgeAIViewModel.kt` y `ui/screens/SystemPromptScreen.kt`
- `app/src/main/java/com/example/ui/screens/RamMonitorScreen.kt`
- `.github/workflows/android-release.yml`, `app/build.gradle.kts`, `.gitignore`

Reglas generales: no inventes APIs. Si una función de la librería `io.github.ljcamargo:llamacpp-kotlin:0.4.0` (clase `LlamaHelper`) no existe, dilo explícitamente y usa la alternativa indicada. Todo debe compilar con `./gradlew :app:assembleRelease`. Mantén intactos los bloques `signingConfigs` y las asignaciones `signingConfig` de `app/build.gradle.kts` (AI Studio los necesita). Textos de UI en español.

## TAREA 1 — Que el código HTML y Python realmente se ejecute en el visor

### Problemas actuales detectados
1. Cuando el modelo escribe HTML, CSS y JS en bloques ``` separados, cada uno es un `CodeBlock` independiente; el botón Play solo ejecuta el primer bloque "ejecutable", así que se ve una página sin estilos ni lógica (o el JS suelto ni siquiera es ejecutable).
2. Los modelos pequeños no cierran el bloque con ``` o usan `~~~`, o ponen el nombre del archivo en la línea de apertura (` ```html index.html `, ` ```css style.css `, ` ```javascript `). El parser actual (`split("```")`) rompe en esos casos.
3. El "Python" actual (`buildPythonRunnerDocument`) NO es Python: es un transpilador casero por regex a JavaScript. Falla con cualquier código real (diccionarios, comprensiones, clases, imports, `input`, slicing, f-strings con formato, etc.).

### Cambios requeridos
**A. Parser robusto** (`parseMessageSegments` en ChatScreen.kt, o muévelo a un archivo nuevo `CodeBundler.kt` y llámalo desde ahí):
- Soportar fences ``` y ~~~, bloque sin cerrar al final del mensaje (tratar fin de texto como cierre), y lenguaje + nombre de archivo en la línea de apertura. Conservar el nombre de archivo en `CodeBlock` (agrega campo opcional `fileName: String?`).
- Normalizar lenguajes: `js/javascript/jsx` → `javascript`, `css`, `html/htm`, `py/python/python3`.

**B. Empaquetado automático ("bundler")**: crea `fun bundleWebBlocks(segments): List<MessageContentSegment>` que, dentro de UN mismo mensaje del asistente:
- Si hay un bloque HTML + bloques CSS y/o JS → fusionarlos en un único documento HTML autocontenido: CSS dentro de `<style>` en `<head>`, JS dentro de `<script>` justo antes de `</body>`. Si el HTML ya trae `<link rel="stylesheet" href="style.css">` o `<script src="script.js">` que apuntan al nombre de un bloque entregado, reemplazar esa etiqueta por el contenido inline (si no, inyectar al final). Si el HTML es solo un fragmento sin `<html>`, envolverlo en un documento completo con `<meta charset>` y `<meta viewport>`.
- Si hay solo JS suelto (sin HTML) que use `document.`/`window.`/`canvas` → generar un documento HTML mínimo que lo ejecute. Si es JS puro de consola → ejecutarlo con captura de `console.log`.
- Resultado: UN solo `CodeBlock(language="html")` marcado como "paquete" (muestra una etiqueta "HTML+CSS+JS combinado") y un único botón Play que lo ejecuta. Los bloques originales se siguen pudiendo copiar.
- Varios bloques Python en el mismo mensaje que parecen partes de un mismo programa (mismo archivo, o el segundo no define `if __name__` y solo continúa) → concatenarlos en orden. Si son archivos distintos con nombres (`utils.py`, `main.py`), montarlos en el sistema de archivos virtual de Pyodide y ejecutar `main.py` (o el que tenga `if __name__ == "__main__"`).
- Actualizar `isExecutableCodeLanguage` para que JS web también habilite Play, y que `firstExecutableBlock` en ChatScreen use el bloque ya empaquetado.

**C. Python real con Pyodide** (reemplaza el transpilador casero; elimina `transpilePythonToJs`):
- Usar Pyodide (CPython compilado a WebAssembly) dentro del WebView del visor, cargado con `androidx.webkit.WebViewAssetLoader` (agrega la dependencia `androidx.webkit:webkit`) sirviendo `app/src/main/assets/pyodide/` en `https://appassets.androidplatform.net/assets/pyodide/`. Así el `.wasm` se sirve con el MIME correcto y todo funciona **offline**.
- NO subas los binarios de Pyodide al repositorio. Descárgalos en el workflow de GitHub (paso nuevo antes del build): bajar el release oficial de Pyodide (versión fija, p. ej. 0.27.x; verifica cuál es la última estable en https://github.com/pyodide/pyodide/releases) y extraer en `app/src/main/assets/pyodide/` solo lo necesario: `pyodide.js`, `pyodide.asm.js`, `pyodide.asm.wasm`, `python_stdlib.zip`, `pyodide-lock.json`. Añade esa carpeta a `.gitignore`.
- Si la carpeta de assets no existe (build local en AI Studio sin el paso del workflow), el visor hace fallback a cargar Pyodide desde `https://cdn.jsdelivr.net/pyodide/v<VERSIÓN>/full/` y, si tampoco hay internet, muestra un mensaje claro en la consola del visor (no un crash).
- Redirigir `sys.stdout` y `sys.stderr` hacia `AndroidSandbox.postLog` (ya existe en `SandboxJsBridge`); errores con traceback real en rojo. Soportar `input()` mediante un `prompt()` de JS o un campo de entrada en el visor. Si el código importa paquetes del stdlib funciona directo; si importa paquetes de PyPI puros o del set de Pyodide (numpy, pandas, matplotlib…), usar `pyodide.loadPackagesFromImports(code)` solo si están en assets o hay internet, y avisar si no.
- Límite de tiempo de ejecución (p. ej. 20 s) con botón "Detener" que destruya y recree el WebView, para que un `while True` de un modelo no congele la app.
- Mostrar en la cabecera "Python real (Pyodide)" en vez del texto actual.

**D. Que los agentes escriban código ejecutable**: agrega al system prompt por defecto (y en `SystemPromptScreen`, como plantilla "Modo código ejecutable") reglas cortas, adecuadas para modelos de 1B–4B:
```
Cuando escribas una página web, entrega UN SOLO bloque ```html con el documento COMPLETO (<!DOCTYPE html>, <style> y <script> dentro). Nunca separes CSS o JS en otros bloques.
Cuando escribas Python, entrega UN SOLO bloque ```python completo y ejecutable, que imprima el resultado con print().
No expliques antes del código. Cierra siempre el bloque con ```.
```

## TAREA 2 — Modelos pequeños que se quedan repitiendo lo mismo

Hay dos capas, implementa ambas:

**A. Parámetros de muestreo.** Revisa `InferenceConfig` y cómo `GGUFEngine.predict(...)` los pasa a `LlamaHelper`. Inspecciona la API real de la librería (sus clases/params de `load` y `predict`) y expón en `InferenceConfig` + UI de ajustes lo que exista: `temperature` (def. 0.7), `topK` (40), `topP` (0.9), `minP` (0.05), `repeatPenalty` (def. **1.15**), `repeatLastN` (**128**), y si la lib lo soporta `dry_multiplier`/`presence_penalty`. Si la lib NO expone alguno de estos, dilo en tu respuesta final y no finjas que funciona. Aplica perfiles por tamaño de modelo: para modelos ≤2B usar repeatPenalty 1.2, temp 0.6, topK 30. Agrega stop sequences del template de chat del modelo (`<|im_end|>`, `<end_of_turn>`, `</s>`, `<|eot_id|>`, etc.) y verifica que se aplica el template correcto por familia de modelo (un template equivocado es una causa muy común de bucles).

**B. Detector de bucles en la app (independiente de la librería).** En el flujo de tokens de `GGUFEngine` (donde ya se acumula el texto en `LLMEvent.Ongoing`), añade un `LoopDetector` que cada ~32 tokens revise el texto generado y detecte: (1) la misma línea repetida ≥3 veces seguidas, (2) un n-grama de ≥8 tokens/palabras repetido ≥4 veces en las últimas ~400 palabras, (3) cola del texto idéntica a un fragmento anterior. Al detectarlo: `stopPrediction()`, recortar la parte repetida del mensaje, y reintentar UNA vez automáticamente con `repeatPenalty += 0.1` y `temperature += 0.1` (tope 1.35 / 1.0) y mostrar un aviso discreto "Se detectó repetición, regenerando…". Si vuelve a ocurrir, dejar la respuesta recortada y avisar al usuario. Añade pruebas unitarias del `LoopDetector` (JUnit, sin Robolectric) con casos de bucle y de texto normal para evitar falsos positivos, incluyendo bloques de código con líneas parecidas (indentación, `}` repetidos, tablas).

## TAREA 3 — Liberar RAM: ser realistas con lo que Android permite

IMPORTANTE: una app Android normal **no puede** crear ni usar swap/RAM virtual por sí sola (el swap/zram/"RAM expandible" lo gestiona el kernel, sin root y sin control para apps). No implementes hacks falsos ni pidas root. Lo que SÍ se puede hacer, implementa esto:

1. **Carga del modelo con mmap**: verifica en la librería si carga con `use_mmap=true` y `use_mlock=false`. Con mmap los pesos viven como páginas de archivo respaldadas por el almacenamiento (el kernel puede descartarlas y releerlas), así el modelo no ocupa RAM "anónima" completa y el sistema puede reclamar memoria sin matar la app. Si la lib permite configurarlo, hazlo; si no, dilo.
2. **Caché KV más ligera**: si la lib expone `cache_type_k` / `cache_type_v`, ofrecer `q8_0` (por defecto) y `q4_0` (opcional) en vez de `f16` — reduce a la mitad o menos la RAM del contexto. Activar flash-attention si la versión de llama.cpp de la lib lo soporta (requerido para cuantizar la caché V). Si la lib no lo expone, no lo finjas.
3. **Contexto dinámico**: calcular `contextLength` según RAM disponible (`ActivityManager.MemoryInfo.availMem`, `lowMemory`) y tamaño del modelo, en vez de un valor fijo; hoy está limitado a 512–4096. Mostrar en `RamMonitorScreen` la estimación: pesos (mmap) + KV cache + margen. Recortar el historial enviado al modelo (ventana deslizante con resumen corto) para no llenar el contexto.
4. **Descarga proactiva**: al `onTrimMemory(TRIM_MEMORY_RUNNING_LOW/CRITICAL)` y al pasar la app a segundo plano un tiempo (p. ej. 2 min), liberar el contexto/modelo (`release()`) y recargarlo bajo demanda al volver, con indicador de carga. Ya hay manejo de `onTrimMemory`: reutilízalo.
5. **Guardado de contexto en disco** (opcional, solo si la lib lo soporta, p. ej. `llama_state_save_file`): guardar el estado de la conversación en `cacheDir` al descargar el modelo y restaurarlo al recargar, para no reprocesar el prompt.
6. En `RamMonitorScreen` agrega un texto breve explicando que "RAM Plus / RAM expandible" del fabricante es swap del sistema operativo: ayuda al sistema globalmente, pero la app no la controla; y que la mejor forma de ahorrar RAM es usar modelos más pequeños/cuantizados (Q4_K_M).

> **Nota de seguridad (actualización):** El antiguo keystore `my-upload-key.jks` y su contraseña estuvieron expuestos en el historial público de Git y han sido purgados del repositorio. Se consideran **comprometidos** y no deben reutilizarse. Crea una clave nueva para firmar y guárdala solo en GitHub Secrets (ver `release/README_RELEASE.md`).

## TAREA 4 — Dejar todo listo para GitHub y que el APK conserve SIEMPRE la misma firma

### Diagnóstico del workflow actual (`.github/workflows/android-release.yml`)
- Si `my-upload-key.jks` no está en el repo ni en el secret `RELEASE_KEYSTORE_BASE64`, el workflow **genera un keystore nuevo** → el APK sale con otra firma y Android rechaza actualizarlo sobre la versión instalada. Hay que eliminar ese fallback: si falta la clave, el workflow debe FALLAR con un mensaje claro.
- El `.jks` y las contraseñas están en el repositorio/workflow en texto plano. Cualquiera con acceso al repo puede firmar apps como tú. Solución: sacar la clave del repo y usar GitHub Secrets.
- El workflow corre en cada push a main/master, en cada tag y en cada release → puede publicar releases duplicadas. Limitar la publicación a `workflow_dispatch` y a tags `v*`; en push a main solo compilar y subir artifact.

### Cambios requeridos
1. **Genera una clave nueva** (no reutilices la clave filtrada) y guarda el keystore fuera del repositorio. Configura su huella SHA-256 como `RELEASE_CERT_SHA256` para que el workflow verifique que todo APK publicado use esa firma.
2. Workflow: leer el keystore ÚNICAMENTE de los secrets `RELEASE_KEYSTORE_BASE64`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_PASSWORD` (alias fijo `upload`). Decodificar a `$RUNNER_TEMP/otter-release-key.jks` y exportar `KEYSTORE_PATH`, `STORE_PASSWORD`, `KEY_PASSWORD` por `$GITHUB_ENV`. Mantener `*.jks` y `*.keystore` en `.gitignore`.
3. **Verificación de firma obligatoria** al final del build: con `apksigner verify --print-certs` (build-tools del SDK) extraer el SHA-256 del certificado del APK y compararlo con `RELEASE_CERT_SHA256`. Si no coincide, el job falla y NO publica nada.
4. `app/build.gradle.kts`: dejar `signingConfigs` y `signingConfig` como están. Subir `versionCode` a 5 y `versionName` a `"1.0.3-beta"`. Mantener `applicationId` sin cambios.
5. Un solo nombre de archivo de salida: `Otter-Local-LLM-${TAG}-release.apk` (y `.aab`). Eliminar las copias duplicadas con nombres fijos viejos (`v1.0.1-beta`).
6. Cachear Gradle (ya usa `setup-gradle`), mantener JDK 21, y agregar el paso de descarga de Pyodide de la Tarea 1-C.
7. Actualizar `RELEASE_NOTES_BETA.md`, `README.md` y `release/README_RELEASE.md` con los cambios de v1.0.3-beta: cómo crear los secrets (`base64 -w0 otter-release-key.jks`), cómo lanzar el release (`git tag v1.0.3-beta && git push origin v1.0.3-beta`) y cómo verificar la huella del APK en el teléfono/PC (`apksigner verify --print-certs`).
8. Asegurar que `./gradlew :app:assembleRelease` y `:app:testDebugUnitTest` pasan. Si algún test existente falla por tus cambios, corrígelo.

## ENTREGABLE
Al terminar, responde con: (a) lista de archivos modificados/creados, (b) qué partes de las tareas 2 y 3 NO se pudieron hacer porque la librería llama.cpp no expone ese parámetro, (c) los pasos exactos que debo hacer yo en GitHub (crear secrets, subir el proyecto, lanzar el workflow). No dejes TODOs ni código de ejemplo sin implementar.

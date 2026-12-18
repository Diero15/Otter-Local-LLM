package com.example.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.domain.MemorySnapshot
import com.example.domain.ModelRuntimeInfo
import com.example.domain.WeightLoadMode
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun RamMonitorScreen(
    memorySnapshot: MemorySnapshot,
    loadedModel: ModelRuntimeInfo?,
    weightLoadMode: WeightLoadMode,
    onSelectWeightLoadMode: (WeightLoadMode) -> Unit,
    gpuAcceleration: Boolean = false,
    onToggleGpuAcceleration: (Boolean) -> Unit = {},
    gpuLayerPercent: Int = 100,
    onGpuLayerPercentChange: (Int) -> Unit = {},
    threadCount: Int = 0,
    availableCores: Int = 1,
    onThreadCountChange: (Int) -> Unit = {},
    onReleaseWeights: () -> Unit = {},
    onPrefetchWeights: () -> Unit = {},
    onUnloadModel: () -> Unit,
    onForceGc: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Cabecera
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Default.Memory,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(28.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column {
                Text(
                    text = "Gestión Real de RAM & Telemetría",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Monitoreo de RAM física, pesos mmap, caché KV, contexto dinámico y protección OOM.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Tarjeta Principal de RAM del Dispositivo
        ElevatedCard(
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "RAM Física del Dispositivo",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = String.format(
                            Locale.US,
                            "%.0f%% en uso",
                            memorySnapshot.deviceRamUsageRatio * 100f
                        ),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = if (memorySnapshot.isLowMemory) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.primary
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                LinearProgressIndicator(
                    progress = { memorySnapshot.deviceRamUsageRatio },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(10.dp),
                    color = if (memorySnapshot.isLowMemory) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.primary
                )

                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    MetricColumn(
                        label = "Disponible",
                        value = "${memorySnapshot.availableDeviceRamMb} MB"
                    )
                    MetricColumn(
                        label = "En Uso",
                        value = "${memorySnapshot.usedDeviceRamMb} MB"
                    )
                    MetricColumn(
                        label = "Total Dispositivo",
                        value = "${memorySnapshot.totalDeviceRamMb} MB"
                    )
                }
            }
        }

        // Tarjeta de Modo de Carga de Pesos: Almacenamiento (mmap) vs RAM completa (mlock)
        ElevatedCard(
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Default.Memory,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Modo de Carga de Pesos",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }

                Text(
                    text = "Elige cómo llama.cpp carga el archivo GGUF. El cambio se aplica al próximo modelo que cargues.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                // Switch: pesos desde almacenamiento (mmap) vs RAM completa (mlock)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Cargar pesos desde almacenamiento",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = if (weightLoadMode == WeightLoadMode.STORAGE) {
                                "Encendido: mmap bajo demanda, permite modelos más grandes que la RAM."
                            } else {
                                "Apagado: RAM completa con mlock, más rápido si el modelo cabe."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = weightLoadMode == WeightLoadMode.STORAGE,
                        onCheckedChange = { checked ->
                            onSelectWeightLoadMode(
                                if (checked) WeightLoadMode.STORAGE else WeightLoadMode.FULL_RAM
                            )
                        },
                        modifier = Modifier.testTag("switch_storage_mode")
                    )
                }

                HorizontalDivider()

                // Switch: aceleración GPU Vulkan
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Aceleración GPU (Vulkan)",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = if (gpuAcceleration) {
                                "Encendida: las capas del modelo se envían a la GPU (Mali / Adreno)."
                            } else {
                                "Apagada: inferencia en CPU."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = gpuAcceleration,
                        onCheckedChange = onToggleGpuAcceleration,
                        modifier = Modifier.testTag("switch_gpu")
                    )
                }

                HorizontalDivider()

                // Selector de capas en GPU (nivel VRAM) — solo visible con GPU activada
                if (gpuAcceleration) {
                    var pendingGpuPct by remember(gpuLayerPercent) {
                        mutableFloatStateOf(gpuLayerPercent.toFloat())
                    }
                    val renderedPct = pendingGpuPct.roundToInt()
                    val totalLayers = if (memorySnapshot.modelLayerCount > 0) memorySnapshot.modelLayerCount + 1 else 0
                    val layersForPct = if (totalLayers > 0) {
                        ((totalLayers * renderedPct + 99) / 100).coerceIn(1, totalLayers)
                    } else 0
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Capas del modelo en GPU (VRAM)",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f)
                            )
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Text(
                                    text = if (totalLayers > 0) "$renderedPct% · $layersForPct/$totalLayers"
                                    else "$renderedPct%",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                        Slider(
                            value = pendingGpuPct,
                            onValueChange = { pendingGpuPct = it },
                            onValueChangeFinished = {
                                onGpuLayerPercentChange(pendingGpuPct.roundToInt())
                            },
                            valueRange = 10f..100f,
                            steps = 8,
                            modifier = Modifier.testTag("slider_gpu_layers")
                        )
                        Text(
                            text = "Memoria por niveles: pesos en almacenamiento (mmap) → RAM → capas en GPU. " +
                                "100% manda todas las capas a la GPU (si no caben, el resto cae a CPU). " +
                                "Baja el % si la GPU se queda sin memoria o el teléfono se calienta.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    HorizontalDivider()
                }

                // Hilos de CPU (n_threads)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Hilos de CPU para inferencia",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text(
                                text = if (threadCount == 0) "Automático"
                                else "$threadCount de $availableCores",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                    Slider(
                        value = threadCount.toFloat(),
                        onValueChange = { onThreadCountChange(it.roundToInt()) },
                        valueRange = 0f..availableCores.toFloat(),
                        steps = (availableCores - 1).coerceAtLeast(0),
                        modifier = Modifier.testTag("slider_threads")
                    )
                    Text(
                        text = if (threadCount == 0) {
                            "Automático: usa la mitad de los núcleos (máx. 6). Mueve el control para forzar un valor."
                        } else {
                            "Fijado en $threadCount hilo(s). Más hilos no siempre es más rápido: si el teléfono se calienta, baja el valor."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                HorizontalDivider()

                // Estado REAL del motor cargado (no la preferencia)
                Text(
                    text = buildString {
                        append("Activo ahora: ")
                        append(
                            if (memorySnapshot.useMmapEnabled) "mmap (pesos desde almacenamiento)"
                            else "mlock (pesos fijados en RAM)"
                        )
                        if (memorySnapshot.gpuBackendAvailable) {
                            append(" • GPU Vulkan disponible")
                            if (memorySnapshot.gpuDevices.isNotBlank()) {
                                append(" (${memorySnapshot.gpuDevices})")
                            }
                        } else {
                            append(" • sin GPU Vulkan")
                        }
                        append(" • ${memorySnapshot.dynamicContextLength} tok de contexto")
                        append(
                            " • " + (if (threadCount == 0) {
                                (availableCores / 2).coerceIn(2, 6)
                            } else {
                                threadCount
                            }) + " hilos"
                        )
                    },
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )

                // Diagnóstico real del backend nativo (Vulkan cargado o no + dispositivos)
                if (memorySnapshot.backendInfo.isNotBlank()) {
                    Text(
                        text = "Backend nativo: ${memorySnapshot.backendInfo}",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (memorySnapshot.backendInfo.startsWith("Vulkan OK")) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.error
                        },
                        modifier = Modifier.testTag("text_backend_info")
                    )
                }

                Text(
                    text = "Al cambiar un switch o un slider, el modelo se recarga automáticamente para aplicar el cambio.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                val loadedModelMb = (loadedModel?.sizeOnDiskBytes ?: 0L) / (1024L * 1024L)
                if (weightLoadMode == WeightLoadMode.FULL_RAM &&
                    loadedModelMb > memorySnapshot.availableDeviceRamMb
                ) {
                    Text(
                        text = "⚠️ El modelo cargado (~$loadedModelMb MB) supera la RAM disponible " +
                            "(${memorySnapshot.availableDeviceRamMb} MB). Usa Almacenamiento (mmap) para evitar OOM.",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.error
                    )
                }

                if (memorySnapshot.isMoeModel) {
                    HorizontalDivider()
                    Text(
                        text = "MoE detectado: ${memorySnapshot.expertCount} expertos, " +
                            "${memorySnapshot.expertUsedCount} activos por token.",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "Con mmap, solo los expertos que usa cada token se leen desde el almacenamiento: " +
                            "el modelo puede ocupar más que la RAM libre.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (memorySnapshot.trainedContextLength > 0) {
                    Text(
                        text = "Contexto entrenado del modelo: ${memorySnapshot.trainedContextLength} tokens " +
                            "(el n_ctx se recorta a ese máximo).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Tarjeta de Estimación Real del Modelo: Pesos (mmap) + Caché KV + Margen
        ElevatedCard(
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Desglose Estimado del Modelo",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = "Contexto dinámico: ${memorySnapshot.dynamicContextLength} tok",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    MetricColumn(
                        label = "Pesos (mmap)",
                        value = "${memorySnapshot.estimatedMmapWeightsMb} MB"
                    )
                    MetricColumn(
                        label = "Caché KV (f16)",
                        value = "${memorySnapshot.estimatedKvCacheMb} MB"
                    )
                    MetricColumn(
                        label = "Margen OS/LMK",
                        value = "${memorySnapshot.estimatedSafetyMarginMb} MB"
                    )
                }

                if (memorySnapshot.modelResidentMb > 0L) {
                    HorizontalDivider()

                    Text(
                        text = "Residencia real de pesos: ${memorySnapshot.modelResidentMb} MB en RAM • " +
                            "${memorySnapshot.modelStorageBackedMb} MB en almacenamiento " +
                            "(${(memorySnapshot.modelInRamRatio * 100).toInt()}% en RAM)",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    LinearProgressIndicator(
                        progress = { memorySnapshot.modelInRamRatio },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                    )
                    Text(
                        text = "El resto de los pesos permanece en el archivo GGUF y el kernel los lee bajo demanda " +
                            "(en modelos MoE solo se traen los expertos activos de cada token).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Text(
                    text = buildString {
                        append("• Carga actual: ")
                        append(
                            if (memorySnapshot.useMmapEnabled) {
                                "mmap (pesos respaldados por el archivo; el kernel puede descartar y releer páginas sin bloquear RAM anónima)."
                            } else {
                                "mlock (pesos fijados en RAM anónima; sin paginación a disco)."
                            }
                        )
                        append("\n• Sesión KV en caché de disco: ")
                        append(if (memorySnapshot.hasSavedSessionCache) "Guardada en cacheDir (lista para restaurar)." else "Se guardará automáticamente al pausar o liberar por RAM baja.")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Tarjeta de Heap Nativo C++ vs Heap JVM + Acciones
        ElevatedCard(
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Memoria del Proceso (Native C++ & JVM)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    MetricColumn(
                        label = "Native Heap (C++/LLM)",
                        value = "${memorySnapshot.nativeHeapAllocatedMb} MB"
                    )
                    MetricColumn(
                        label = "JVM Heap Usado",
                        value = "${memorySnapshot.jvmHeapUsedMb} / ${memorySnapshot.jvmHeapMaxMb} MB"
                    )
                    MetricColumn(
                        label = "Umbral LMK OS",
                        value = "${memorySnapshot.thresholdRamMb} MB"
                    )
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                Text(
                    text = if (loadedModel != null) {
                        "Modelo cargado en RAM: ${loadedModel.spec.name} (${loadedModel.spec.quantization})"
                    } else {
                        "Ningún modelo cargado actualmente en memoria nativa."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    FilledTonalButton(
                        onClick = onReleaseWeights,
                        enabled = loadedModel != null,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("release_weights_button")
                    ) {
                        Text("Soltar pesos de RAM", style = MaterialTheme.typography.labelMedium)
                    }
                    FilledTonalButton(
                        onClick = onPrefetchWeights,
                        enabled = loadedModel != null,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("prefetch_weights_button")
                    ) {
                        Text("Precargar en RAM", style = MaterialTheme.typography.labelMedium)
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = onUnloadModel,
                        enabled = loadedModel != null,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("unload_ram_action_button")
                    ) {
                        Icon(
                            Icons.Default.StopCircle,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Liberar Modelo")
                    }

                    FilledTonalButton(
                        onClick = onForceGc,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("force_gc_button")
                    ) {
                        Icon(
                            Icons.Default.CleaningServices,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Compactar GC")
                    }
                }
            }
        }

        // Tarjeta de Guardias de Protección Activos
        OutlinedCard(
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Default.Security,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Protecciones Anti-OOM Activas",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }

                Text(
                    text = "• Contexto dinámico (n_ctx): se ajusta automáticamente entre 512 y 4096 tokens según availMem, lowMemory, el tamaño del archivo GGUF y el modo de carga (almacenamiento o RAM completa), recortándose al contexto entrenado del modelo.",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    text = "• Descarga proactiva + sesión KV: ante TRIM_MEMORY_RUNNING_LOW / CRITICAL o tras 2 min en segundo plano, guarda el contexto en cacheDir, libera el modelo y lo recarga bajo demanda al volver.",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    text = "• Ventana deslizante de historial: recorta mensajes antiguos con resumen compacto antes de enviar el prompt para no saturar la caché KV.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        // Tarjeta Informativa Honesta sobre "RAM Plus / RAM Expandible"
        OutlinedCard(
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.outlinedCardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
            )
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Default.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Sobre \"RAM Plus / RAM expandible\"",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }

                Text(
                    text = "La función \"RAM Plus\" o \"RAM expandible\" del fabricante es memoria swap/zram gestionada exclusivamente por el kernel de Android: ayuda al sistema operativo globalmente a mantener otras apps abiertas, pero ninguna app normal puede controlarla ni reservar swap directo.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "La forma más efectiva y real de ahorrar memoria y evitar cierres es elegir modelos más pequeños (0.5B–2B) o con cuantización Q4_K_M, aprovechando la carga por mmap.",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

@Composable
private fun MetricColumn(label: String, value: String) {
    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold
        )
    }
}

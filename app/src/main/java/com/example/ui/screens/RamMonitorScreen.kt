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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.domain.MemorySnapshot
import com.example.domain.ModelRuntimeInfo
import java.util.Locale

@Composable
fun RamMonitorScreen(
    memorySnapshot: MemorySnapshot,
    loadedModel: ModelRuntimeInfo?,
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

                Text(
                    text = buildString {
                        append("• Carga con use_mmap=true y use_mlock=false: el kernel puede descartar y releer páginas de pesos sin bloquear RAM anónima.\n")
                        append("• Sesión KV en caché de disco: ")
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
                    text = "• Contexto dinámico (n_ctx): se ajusta automáticamente entre 512 y 4096 tokens según availMem, lowMemory y el tamaño del archivo GGUF.",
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

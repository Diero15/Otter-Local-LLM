package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.domain.InferenceConfig
import com.example.domain.SystemPersona
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun SystemPromptScreen(
    personas: List<SystemPersona>,
    selectedPersona: SystemPersona,
    customSystemPrompt: String,
    inferenceConfig: InferenceConfig,
    onSelectPersona: (SystemPersona) -> Unit,
    onUpdateCustomPrompt: (String) -> Unit,
    onUpdateConfig: (InferenceConfig) -> Unit,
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
                Icons.Default.Psychology,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(28.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column {
                Text(
                    text = "System Prompts & Muestreo",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Define la personalidad de la IA, el Modo código ejecutable y los parámetros anti-bucles de llama.cpp.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Lista de Perfiles Predefinidos
        Text(
            text = "Perfiles de Personalidad y Plantillas",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold
        )

        personas.forEach { persona ->
            val isSelected = persona.id == selectedPersona.id
            OutlinedCard(
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(
                    width = if (isSelected) 2.dp else 1.dp,
                    color = if (isSelected) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.outlineVariant
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSelectPersona(persona) }
                    .testTag("persona_card_${persona.id}")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = persona.title,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Surface(
                                color = MaterialTheme.colorScheme.primaryContainer,
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text(
                                    text = persona.badge,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = persona.subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    if (isSelected) {
                        Icon(
                            Icons.Default.CheckCircle,
                            contentDescription = "Seleccionado",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }

        // Editor de System Prompt en vivo
        ElevatedCard(
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "Instrucción de Sistema Activa (System Prompt)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = customSystemPrompt,
                    onValueChange = onUpdateCustomPrompt,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 110.dp)
                        .testTag("system_prompt_input"),
                    label = { Text("Se inyecta al inicio del prompt antes del historial") }
                )
            }
        }

        // Parámetros reales de muestreo y control anti-repetición (llamacpp-kotlin:0.4.0)
        ElevatedCard(
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Default.Tune,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Parámetros de Muestreo y Anti-Bucles",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }

                Text(
                    text = "Al cargar modelos ≤2B se aplica automáticamente el perfil anti-bucles (repeatPenalty 1.20, temperatura 0.60, topK 30). Además el detector de bucles supervisa la salida cada 32 tokens.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                // Temperatura
                ParameterSliderRow(
                    title = "Temperatura",
                    valueLabel = String.format(Locale.US, "%.2f", inferenceConfig.temperature),
                    value = inferenceConfig.temperature,
                    range = 0.0f..1.2f,
                    onValueChange = { onUpdateConfig(inferenceConfig.copy(temperature = it)) }
                )

                // Repeat Penalty
                ParameterSliderRow(
                    title = "Penalización de Repetición (repeat_penalty)",
                    valueLabel = String.format(Locale.US, "%.2f", inferenceConfig.repeatPenalty),
                    value = inferenceConfig.repeatPenalty,
                    range = 1.0f..1.45f,
                    onValueChange = { onUpdateConfig(inferenceConfig.copy(repeatPenalty = it)) }
                )

                // Repeat Last N
                ParameterSliderRow(
                    title = "Ventana de Repetición (repeat_last_n)",
                    valueLabel = "${inferenceConfig.repeatLastN} tokens",
                    value = inferenceConfig.repeatLastN.toFloat(),
                    range = 32f..256f,
                    steps = 6,
                    onValueChange = {
                        val snapped = ((it / 32f).roundToInt() * 32).coerceIn(32, 256)
                        onUpdateConfig(inferenceConfig.copy(repeatLastN = snapped))
                    }
                )

                // Presence Penalty
                ParameterSliderRow(
                    title = "Penalización de Presencia (presence_penalty)",
                    valueLabel = String.format(Locale.US, "%.2f", inferenceConfig.presencePenalty),
                    value = inferenceConfig.presencePenalty,
                    range = 0.0f..1.2f,
                    onValueChange = { onUpdateConfig(inferenceConfig.copy(presencePenalty = it)) }
                )

                // Top-K
                ParameterSliderRow(
                    title = "Top-K",
                    valueLabel = "${inferenceConfig.topK}",
                    value = inferenceConfig.topK.toFloat(),
                    range = 5f..100f,
                    steps = 18,
                    onValueChange = {
                        onUpdateConfig(inferenceConfig.copy(topK = it.roundToInt().coerceIn(1, 100)))
                    }
                )

                // Top-P
                ParameterSliderRow(
                    title = "Top-P (Nucleus)",
                    valueLabel = String.format(Locale.US, "%.2f", inferenceConfig.topP),
                    value = inferenceConfig.topP,
                    range = 0.5f..1.0f,
                    onValueChange = { onUpdateConfig(inferenceConfig.copy(topP = it)) }
                )

                // Min-P
                ParameterSliderRow(
                    title = "Min-P",
                    valueLabel = String.format(Locale.US, "%.2f", inferenceConfig.minP),
                    value = inferenceConfig.minP,
                    range = 0.0f..0.3f,
                    onValueChange = { onUpdateConfig(inferenceConfig.copy(minP = it)) }
                )

                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                // Buffer de Contexto
                ParameterSliderRow(
                    title = "Buffer de Contexto (Historial)",
                    valueLabel = "${inferenceConfig.contextBufferSize} mensajes",
                    value = inferenceConfig.contextBufferSize.toFloat(),
                    range = 2f..12f,
                    steps = 9,
                    onValueChange = {
                        onUpdateConfig(inferenceConfig.copy(contextBufferSize = it.roundToInt()))
                    }
                )

                // Max Tokens
                ParameterSliderRow(
                    title = "Límite de Respuesta (Max Tokens)",
                    valueLabel = "${inferenceConfig.maxTokens} tokens",
                    value = inferenceConfig.maxTokens.toFloat(),
                    range = 256f..2048f,
                    steps = 13,
                    onValueChange = {
                        val snapped = ((it / 128f).roundToInt() * 128).coerceIn(256, 2048)
                        onUpdateConfig(inferenceConfig.copy(maxTokens = snapped))
                    }
                )

                Text(
                    text = "Nota técnica: todos estos parámetros se envían a llama.cpp vía LlamaAndroid.launchCompletion. El parámetro dry_multiplier no está expuesto en llamacpp-kotlin:0.4.0.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun ParameterSliderRow(
    title: String,
    valueLabel: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int = 0,
    onValueChange: (Float) -> Unit
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = valueLabel,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range,
            steps = steps
        )
    }
}

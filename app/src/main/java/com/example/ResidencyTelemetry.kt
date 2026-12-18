package com.example

import java.io.File

/**
 * Residencia estimada en memoria de un archivo de modelo.
 *
 * @property totalMb tamaño total del archivo del modelo en MB.
 * @property residentMb porción actualmente residente en RAM (Rss) en MB.
 * @property storageBackedMb porción que aún depende del almacenamiento, en MB.
 * @property inRamRatio fracción del modelo en RAM, acotada a 0..1.
 */
data class ModelResidency(
    val totalMb: Long,
    val residentMb: Long,
    val storageBackedMb: Long,
    val inRamRatio: Float
)

/**
 * Telemetría de residencia de modelos basada en `/proc/self/smaps`.
 *
 * No requiere permisos especiales: siempre inspecciona el mapa de memoria del propio proceso.
 * El parser es puro para poder probarse con smaps sintéticos en tests de JVM.
 */
object ResidencyTelemetry {

    private const val KB_PER_MB = 1024L
    private const val BYTES_PER_MB = 1024L * 1024L
    private const val SMAPS_PATH = "/proc/self/smaps"

    // Cabecera de bloque: rango de direcciones, permisos, offset, dev, inode y pathname opcional.
    private val headerRegex =
        Regex("""^[0-9a-fA-F]+-[0-9a-fA-F]+\s+\S+\s+\S+\s+\S+\s+\S+(?:\s+(.*))?$""")
    private val rssRegex = Regex("""^\s*Rss:\s+(\d+)\s*kB\s*$""")

    /**
     * Parser puro y testeable de `/proc/self/smaps`: suma el Rss de los mapeos cuyo pathname
     * coincide con [modelPath]. Devuelve null si ningún bloque corresponde al modelo.
     */
    fun parseSmaps(smapsText: String, modelPath: String, totalFileMb: Long): ModelResidency? {
        val targetPath = normalizePath(modelPath)
        if (targetPath.isEmpty()) return null

        var currentBlockMatches = false
        var matchedAnyBlock = false
        var rssKb = 0L

        for (line in smapsText.lineSequence()) {
            val header = headerRegex.matchEntire(line)
            if (header != null) {
                val pathname = header.groupValues[1]
                currentBlockMatches = pathname.isNotEmpty() &&
                    normalizePath(pathname).endsWith(targetPath)
                if (currentBlockMatches) matchedAnyBlock = true
                continue
            }

            val rss = rssRegex.matchEntire(line) ?: continue
            if (currentBlockMatches) {
                rssKb += rss.groupValues[1].toLongOrNull() ?: 0L
            }
        }

        if (!matchedAnyBlock) return null

        val residentMb = rssKb / KB_PER_MB
        val storageBackedMb = (totalFileMb - residentMb).coerceAtLeast(0L)
        val inRamRatio = if (totalFileMb > 0L) {
            (residentMb.toFloat() / totalFileMb.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }

        return ModelResidency(
            totalMb = totalFileMb,
            residentMb = residentMb,
            storageBackedMb = storageBackedMb,
            inRamRatio = inRamRatio
        )
    }

    /**
     * Lee `/proc/self/smaps` del proceso actual (best-effort) y delega en [parseSmaps].
     * Devuelve null si smaps no se puede leer o el modelo no está mapeado.
     */
    fun readForModel(modelFile: File): ModelResidency? {
        val totalFileMb = modelFile.length() / BYTES_PER_MB
        val smapsText = try {
            File(SMAPS_PATH).readText()
        } catch (_: Exception) {
            return null
        }
        return parseSmaps(smapsText, modelFile.absolutePath, totalFileMb)
    }

    /** Unifica separadores de path (Windows/Linux) y elimina sufijos habituales del kernel. */
    private fun normalizePath(raw: String): String =
        raw.trim()
            .replace('\\', '/')
            .removeSuffix(" (deleted)")
            .replace(Regex("/{2,}"), "/")
}

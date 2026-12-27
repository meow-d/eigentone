package io.github.dragjon.eigentone.data

/** Reads the raw measurement AutoEq publishes in its per-headphone result CSV files. */
object ResultCsv {
    fun parse(text: String): List<ShapePoint>? {
        val lines = text.lineSequence().filter { it.isNotBlank() }.toList()
        val header = lines.firstOrNull()?.split(',')?.map { it.trim().lowercase() } ?: return null
        val frequencyIndex = header.indexOf("frequency")
        val rawIndex = header.indexOf("raw")
        if (frequencyIndex < 0 || rawIndex < 0) return null
        val points = lines.drop(1).mapNotNull { line ->
            val cells = line.split(',')
            val hz = cells.getOrNull(frequencyIndex)?.trim()?.toDoubleOrNull() ?: return@mapNotNull null
            val db = cells.getOrNull(rawIndex)?.trim()?.toDoubleOrNull() ?: return@mapNotNull null
            if (hz > 0.0 && hz.isFinite() && db.isFinite()) ShapePoint(hz, db) else null
        }.sortedBy { it.hz }
        return points.takeIf { it.size >= 2 }
    }
}

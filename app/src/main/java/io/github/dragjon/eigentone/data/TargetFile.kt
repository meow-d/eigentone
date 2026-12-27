package io.github.dragjon.eigentone.data

/** Reads a target curve uploaded by the user, as frequency and level columns. */
object TargetFile {
    private const val MAX_POINTS = 2048
    private const val MIN_HZ = 10.0
    private const val MAX_HZ = 40_000.0
    private const val MAX_DB = 200.0
    private val separator = Regex("[,\\t ]+")

    fun parse(text: String): List<ShapePoint>? {
        val trimmed = text.removePrefix("\uFEFF").trim()
        if (trimmed.isEmpty()) return null
        val points = ArrayList<ShapePoint>()
        for (line in trimmed.lineSequence()) {
            val row = line.trim()
            if (row.isEmpty() || row.startsWith("*") || row.startsWith("#") || row.startsWith("//")) continue
            val cells = row.split(separator).filter { it.isNotEmpty() }
            if (cells.size < 2) continue
            val hz = cells[0].toDoubleOrNull() ?: continue
            val db = cells[1].removeSuffix("dB").removeSuffix("db").toDoubleOrNull() ?: continue
            if (!hz.isFinite() || !db.isFinite()) continue
            if (hz < MIN_HZ || hz > MAX_HZ || db < -MAX_DB || db > MAX_DB) continue
            points.add(ShapePoint(hz, db))
            if (points.size >= MAX_POINTS) break
        }
        if (points.size < 3) return null
        val distinct = points.associateBy { it.hz }.values.sortedBy { it.hz }
        return distinct.takeIf { it.size >= 3 }
    }
}

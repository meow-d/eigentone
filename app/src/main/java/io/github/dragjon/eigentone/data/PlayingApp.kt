package io.github.dragjon.eigentone.data

/**
 * Which app is playing, read from `dumpsys media_session`. The dump lists each session with its package and
 * playback state. Pure, so it can be unit tested.
 */
object PlayingApp {
    data class Session(val packageName: String, val state: Int)

    private const val STATE_PLAYING = 3
    private val packagePattern = Regex("""\bpackage=([A-Za-z0-9_.]+)""")
    private val statePattern = Regex("""state=PlaybackState \{state=(\d+)""")

    /** The sessions in [dump], in the order they appear. */
    fun sessions(dump: String): List<Session> {
        val found = mutableListOf<Session>()
        var packageName: String? = null
        for (line in dump.lineSequence()) {
            packagePattern.find(line)?.groupValues?.get(1)?.let { packageName = it }
            val state = statePattern.find(line)?.groupValues?.get(1)?.toIntOrNull() ?: continue
            val name = packageName ?: continue
            found += Session(name, state)
            packageName = null
        }
        return found
    }

    /** The app playing in [dump], excluding [own], or null when nothing is playing. */
    fun playing(dump: String, own: String): String? =
        sessions(dump).firstOrNull { it.packageName != own && it.state == STATE_PLAYING }?.packageName
}

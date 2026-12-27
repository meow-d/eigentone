package io.github.dragjon.eigentone.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayingAppTest {
    private val own = "io.github.dragjon.eigentone"

    private fun session(pkg: String, state: Int) = """
        Sessions Stack - have 1 sessions:
          0: MediaSessionRecord{ id=1 }
            package=$pkg
            state=PlaybackState {state=$state(PLAYING), position=0, speed=1.0}
    """.trimIndent()

    @Test
    fun readsThePlayingSession() {
        assertEquals("com.spotify.music", PlayingApp.playing(session("com.spotify.music", 3), own))
        assertNull(PlayingApp.playing(session("com.spotify.music", 2), own))
    }

    @Test
    fun ignoresItsOwnSession() {
        assertNull(PlayingApp.playing(session(own, 3), own))
    }

    @Test
    fun picksThePlayingSessionAmongPausedOnes() {
        val dump = """
            Sessions Stack - have 2 sessions:
              0: MediaSessionRecord{ id=1 }
                package=com.google.android.youtube
                state=PlaybackState {state=2(PAUSED), position=0, speed=0.0}
              1: MediaSessionRecord{ id=2 }
                package=com.spotify.music
                state=PlaybackState {state=3(PLAYING), position=0, speed=1.0}
        """.trimIndent()
        assertEquals("com.spotify.music", PlayingApp.playing(dump, own))
    }

    @Test
    fun readsOlderStateOutputWithoutNames() {
        val dump = "package=com.spotify.music\nstate=PlaybackState {state=3, position=1, speed=1.0}"
        assertEquals("com.spotify.music", PlayingApp.playing(dump, own))
    }

    @Test
    fun missingPermissionFindsNothing() {
        assertNull(PlayingApp.playing("Permission Denial: requires android.permission.DUMP", own))
    }
}

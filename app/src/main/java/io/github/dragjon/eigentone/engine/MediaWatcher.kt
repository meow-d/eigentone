package io.github.dragjon.eigentone.engine

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Reports which app is playing, for per-app presets, Leave alone, and the strip, from `dumpsys media_session`.
 * Needs `android.permission.DUMP`, granted once through ADB. Without it, nothing is reported.
 */
class MediaWatcher(
    private val context: Context,
    private val onPlaying: (String) -> Unit,
    private val onNowPlaying: (String?) -> Unit = {},
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val handler = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(AudioManager::class.java)
    private var attached = false
    private var queryJob: Job? = null

    /** Set once the service is done with it, so a query already queued can't report afterwards. */
    @Volatile private var released = false

    // Android says when playback changes, which usually says which app to look for without waiting.
    private val playbackChanged = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<android.media.AudioPlaybackConfiguration>?) = askPlayers()
    }

    /** Safe to call repeatedly, so a grant made while the service is running is picked up. */
    fun attachIfAllowed() {
        handler.post {
            if (released) return@post
            val allowed = isAllowed(context)
            if (attached && !allowed) detach()
            if (attached || !allowed) return@post
            audio.registerAudioPlaybackCallback(playbackChanged, handler)
            attached = true
            askPlayers()
        }
    }

    /** Looks again, for a change no playback callback announced. */
    fun refreshPlayers() {
        handler.post { if (attached && !released) askPlayers() }
    }

    fun release() {
        released = true
        scope.cancel()
        handler.post {
            if (attached) runCatching { audio.unregisterAudioPlaybackCallback(playbackChanged) }
            attached = false
            queryJob = null
        }
    }

    private fun detach() {
        if (attached) runCatching { audio.unregisterAudioPlaybackCallback(playbackChanged) }
        attached = false
        queryJob?.cancel()
        queryJob = null
        onNowPlaying(null)
    }

    private fun askPlayers() {
        queryJob?.cancel()
        queryJob = scope.launch {
            delay(PLAYERS_SETTLE_MS)
            val dump = readDump() ?: return@launch
            val playing = io.github.dragjon.eigentone.data.PlayingApp.playing(dump, context.packageName)
            handler.post {
                if (released || !attached) return@post
                onNowPlaying(playing)
                if (playing != null) onPlaying(playing)
            }
        }
    }

    private fun readDump(): String? = runCatching {
        val process = ProcessBuilder("/system/bin/dumpsys", "media_session").redirectErrorStream(true).start()
        val text = process.inputStream.bufferedReader().use { it.readText() }
        process.waitFor()
        text
    }.getOrNull()

    companion object {
        private const val PLAYERS_SETTLE_MS = 300L

        fun isAllowed(context: Context): Boolean =
            context.checkSelfPermission(Manifest.permission.DUMP) == PackageManager.PERMISSION_GRANTED

        fun grantCommand(context: Context): String =
            "adb shell pm grant ${context.packageName} android.permission.DUMP"

        fun appInfoIntent(context: Context): Intent =
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", context.packageName, null),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}

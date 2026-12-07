package com.andy8401.mygo.car.player

import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import androidx.media3.common.Player
import facade.Facade
import org.json.JSONObject

/**
 * Single funnel for every transport control (steering wheel / future eCarX
 * MusicClient / voice / notification). All commands land on one serial thread
 * and are de-duplicated inside a short window, so one physical key press that
 * reaches us through two paths (MediaSession + eCarX) executes exactly once.
 *
 * Every command ends in a Go facade call. We never move ExoPlayer directly:
 * the facade -> MediaOutputImpl -> PlaybackHolder chain stays the single
 * source of truth for transport state.
 */
object TransportDispatcher {

    enum class Command {
        PLAY, PAUSE, TOGGLE, NEXT, PREVIOUS, SEEK, REPLAY
    }

    private val thread = HandlerThread("transport-dispatch").apply { start() }
    private val handler = Handler(thread.looper)

    /** Last accepted (command -> uptime millis). A repeat inside the window is
     *  dropped. SEEK carries its own position in [pendingSeekMs], so two seeks
     *  to different positions are never collapsed. */
    private val lastAccepted = HashMap<Command, Long>()
    private var pendingSeekMs = 0L

    private const val TAG = "TransportDispatch"
    private const val DEDUPE_MS = 150L

    /**
     * Queue a transport command. [source] is only for logging (which path the
     * key came from); dedupe is by command so cross-path duplicates collapse.
     */
    fun dispatch(command: Command, source: String, seekMs: Long = 0L) {
        handler.post { execute(command, source, seekMs) }
    }

    /** Convenience for the Media3 player-command constants used today. */
    fun dispatchPlayerCommand(playerCommand: Int, source: String): Boolean {
        val command = when (playerCommand) {
            Player.COMMAND_PLAY_PAUSE -> Command.TOGGLE
            Player.COMMAND_SEEK_TO_NEXT -> Command.NEXT
            Player.COMMAND_SEEK_TO_PREVIOUS -> Command.PREVIOUS
            else -> return false
        }
        dispatch(command, source)
        return true
    }

    private fun execute(command: Command, source: String, seekMs: Long) {
        val now = android.os.SystemClock.uptimeMillis()
        val last = lastAccepted[command] ?: 0L
        // SEEK is position-specific: do not dedupe two different targets.
        val isDuplicate = command != Command.SEEK && now - last < DEDUPE_MS
        if (isDuplicate) {
            Log.d(TAG, "dropped duplicate $command from $source (${now - last}ms)")
            return
        }
        lastAccepted[command] = now
        if (command == Command.SEEK) pendingSeekMs = seekMs

        try {
            when (command) {
                Command.TOGGLE -> Facade.togglePlay()
                Command.PLAY -> {
                    // Go exposes only togglePlay(); read state and toggle only
                    // when actually paused, so an explicit PLAY is idempotent.
                    if (!isPlaying()) Facade.togglePlay()
                }
                Command.PAUSE -> {
                    if (isPlaying()) Facade.togglePlay()
                }
                Command.NEXT -> Facade.next()
                Command.PREVIOUS -> Facade.prev()
                Command.SEEK -> Facade.seekMs(pendingSeekMs)
                Command.REPLAY -> {
                    Facade.seekMs(0L)
                    if (!isPlaying()) Facade.togglePlay()
                }
            }
            Log.d(TAG, "$command from $source -> facade ok")
        } catch (t: Throwable) {
            Log.e(TAG, "$command from $source failed", t)
        }
    }

    /** Read Go's playing flag without mutating state. Safe: StateJSON only
     *  takes b.mu briefly and never calls back into MediaOutput. */
    private fun isPlaying(): Boolean = runCatching {
        JSONObject(Facade.stateJSON()).optBoolean("playing", false)
    }.getOrDefault(false)
}

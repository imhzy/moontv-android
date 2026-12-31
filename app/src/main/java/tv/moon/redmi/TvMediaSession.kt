package tv.moon.redmi

import android.content.Context
import android.content.Intent
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.SystemClock
import android.view.KeyEvent
import android.view.KeyEvent.*
import androidx.media3.common.Player
import java.io.Closeable

/** Forward system-routed transport controls to the same actions as the foreground TV remote. */
internal class TvMediaSession(
    context: Context, private val live: Boolean,
    private val input: (Int, Int, Long) -> Boolean, seek: (Long) -> Unit
) : Closeable {
    private val session = MediaSession(context, "MoonTV")
    private var active = true

    init {
        session.setCallback(object : MediaSession.Callback() {
            @Suppress("DEPRECATION")
            override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                val event = mediaButtonIntent.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT) ?: return false
                if (!active) return false
                if (event.action == ACTION_UP) return true
                return event.action == ACTION_DOWN && input(event.keyCode, event.repeatCount, event.eventTime)
            }
            private fun send(code: Int) {
                if (active) input(code, 0, SystemClock.uptimeMillis())
            }
            override fun onPlay() = send(KEYCODE_MEDIA_PLAY)
            override fun onPause() = send(KEYCODE_MEDIA_PAUSE)
            override fun onStop() = send(KEYCODE_MEDIA_STOP)
            override fun onSkipToNext() = send(KEYCODE_MEDIA_NEXT)
            override fun onSkipToPrevious() = send(KEYCODE_MEDIA_PREVIOUS)
            override fun onFastForward() = send(KEYCODE_MEDIA_FAST_FORWARD)
            override fun onRewind() = send(KEYCODE_MEDIA_REWIND)
            override fun onSeekTo(pos: Long) { if (active && !live) seek(pos) }
        })
        session.isActive = true
    }

    fun title(value: String) {
        session.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, value).build())
    }

    fun publish(player: Player) {
        val state = when {
            player.playerError != null -> PlaybackState.STATE_ERROR
            player.playbackState == Player.STATE_ENDED -> PlaybackState.STATE_STOPPED
            !player.playWhenReady -> PlaybackState.STATE_PAUSED
            player.isPlaying -> PlaybackState.STATE_PLAYING
            else -> PlaybackState.STATE_BUFFERING
        }
        val actions = PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_STOP
        val seekActions = if (live || !player.isCurrentMediaItemSeekable) 0L else PlaybackState.ACTION_SEEK_TO or
            PlaybackState.ACTION_REWIND or PlaybackState.ACTION_FAST_FORWARD
        session.setPlaybackState(PlaybackState.Builder().setActions(actions or seekActions)
            .setState(state, player.currentPosition, if (player.isPlaying) player.playbackParameters.speed else 0f).build())
    }

    override fun close() {
        active = false
        session.isActive = false
        session.setCallback(null)
        session.release()
    }
}

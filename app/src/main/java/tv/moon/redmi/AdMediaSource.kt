package tv.moon.redmi

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.PlayerMessage
import androidx.media3.exoplayer.hls.HlsManifest
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.source.ForwardingTimeline
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.WrappingMediaSource

/** Reuse the exact playlist chosen by Media3. No preflight request or manifest rewriting. */
@OptIn(UnstableApi::class)
internal class AdMediaSource(child: MediaSource, private val skipOpening: Boolean) : WrappingMediaSource(child) {
    @Volatile var breaks: List<AdBreak> = emptyList()
        private set

    private fun inspect(timeline: Timeline): List<AdBreak> {
        if (timeline.windowCount != 1 || timeline.periodCount != 1) return emptyList()
        val window = timeline.getWindow(0, Timeline.Window())
        if (window.isLive || window.isDynamic || !window.isSeekable || window.positionInFirstPeriodUs != 0L)
            return emptyList()
        val manifest = window.manifest as? HlsManifest ?: return emptyList()
        val media = manifest.mediaPlaylist
        // Different adaptive variants can have different edit points. Don't infer across them.
        if (manifest.multivariantPlaylist.variants.size != 1 || !media.hasEndTag ||
            media.playlistType == HlsMediaPlaylist.PLAYLIST_TYPE_EVENT ||
            media.startOffsetUs != C.TIME_UNSET || media.durationUs != window.durationUs ||
            media.protectionSchemes != null || media.interstitials.isNotEmpty() ||
            media.trailingParts.isNotEmpty() || media.segments.size !in 30..20_000 ||
            media.segments.first().relativeDiscontinuitySequence == media.segments.last().relativeDiscontinuitySequence)
            return emptyList()
        val parts = media.segments.map {
            if (it.hasGapTag || it.byteRangeLength != C.LENGTH_UNSET.toLong() || it.drmInitData != null ||
                it.fullSegmentEncryptionKeyUri != null || it.initializationSegment != null || it.parts.isNotEmpty())
                return emptyList()
            AdFilter.Segment(it.url, it.durationUs, it.relativeDiscontinuitySequence)
        }
        return AdFilter.detect(media.baseUri, parts)
    }

    override fun onChildSourceInfoRefreshed(newTimeline: Timeline) {
        // This callback runs on Media3's playback thread before it requests the first chunk.
        val found = try { inspect(newTimeline) } catch (_: Exception) { emptyList() }
        breaks = found
        val opening = found.firstOrNull()?.takeIf { skipOpening && it.position == AdPosition.START }
        if (opening == null) {
            refreshSourceInfo(newTimeline)
            return
        }
        refreshSourceInfo(object : ForwardingTimeline(newTimeline) {
            override fun getWindow(index: Int, window: Window, defaultPositionProjectionUs: Long): Window =
                super.getWindow(index, window, defaultPositionProjectionUs).apply {
                    defaultPositionUs = opening.endUs
                }
        })
    }
}

/** One instance per playback attempt. Never carry a skip or pending message over to another source. */
@OptIn(UnstableApi::class)
internal class AdPlayback(
    child: MediaSource,
    private val player: ExoPlayer,
    private val fromBeginning: Boolean,
    options: AdOptions,
    private val seeking: () -> Boolean,
    private val notifySkip: (AdBreak) -> Unit
) {
    val source = AdMediaSource(child, fromBeginning && options.enabled && options.start)
    private val messages = mutableListOf<PlayerMessage>()
    private var armed = false
    var session = AdSession(emptyList(), options)
        private set

    fun ready() {
        if (armed) return
        armed = true
        session = AdSession(source.breaks, session.options)
        for (part in session.breaks) {
            if (part.position == AdPosition.START) {
                if (fromBeginning && session.options.allows(part) &&
                    player.currentPosition in (part.endMs - 1)..(part.endMs + 250)) record(part)
                continue
            }
            // Position messages follow the presentation clock, even at 2x speed and after buffering.
            messages += player.createMessage { _, _ ->
                if (armed && player.isPlaying) checkPosition()
            }.setLooper(player.applicationLooper).setPosition(part.startMs).send()
        }
    }

    private fun record(part: AdBreak) {
        session.skipped(part)
        if (session.options.notify) notifySkip(part)
    }

    fun checkPosition() {
        if (!armed || seeking() || !player.isCurrentMediaItemSeekable || player.isCurrentMediaItemLive) return
        val part = session.next(player.currentPosition) ?: return
        if (player.duration <= 0 || part.endMs > player.duration + 1) return
        record(part)
        player.seekTo(minOf(part.endMs, player.duration))
    }

    fun close() {
        armed = false
        messages.forEach { it.cancel() }
        messages.clear()
    }
}

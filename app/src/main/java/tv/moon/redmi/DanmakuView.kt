package tv.moon.redmi

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.view.View
import androidx.media3.common.Player

class DanmakuView(context: Context) : View(context) {
    private val prefs = (context.applicationContext as MoonApp).prefs
    private val economy = (context.applicationContext as MoonApp).economy
    var player: Player? = null
    internal var adSession: AdSession? = null
    private val timeline = Timeline()
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { isFakeBoldText = true }
    private val measure: (String) -> Float = { pen.measureText(it) }
    private var crossing = 9500L
    private var size = 24
    private var area = 50
    private var opacity = 220
    private var nextFrame = 0L
    var controlsVisible = false
        set(value) {
            if (value != field) { field = value; invalidate() }
        }
    var offset = 0
    var comments: List<Comment>
        get() = timeline.items
        set(value) { timeline.items = value; invalidate() }

    fun configure() {
        size = prefs.getInt("size", 24)
        crossing = prefs.getInt("crossing", 9500).toLong()
        opacity = prefs.getInt("opacity", 85) * 255 / 100
        area = prefs.getInt("area", 50)
        visibility = if (prefs.getBoolean("show", true)) VISIBLE else GONE
        timeline.reset()
        invalidate()
    }
    override fun onDraw(canvas: Canvas) {
        val playback = player ?: return
        if (playback.playbackState != Player.STATE_READY || comments.isEmpty() || width == 0 || height == 0) return
        val position = playback.currentPosition
        val now = (adSession?.commentTime(position) ?: position) - offset * 1000L
        val font = height * size / 720f
        val gap = font * 1.35f
        val lanes = (height * area / 100 / gap).toInt().coerceIn(1, if (economy) 9 else 18)
        pen.textSize = font
        pen.strokeWidth = (font * 0.095f).coerceAtLeast(1f)
        pen.strokeJoin = Paint.Join.ROUND
        timeline.advance(now, lanes, width, crossing, measure)
        for (i in timeline.active.indices) {
            val g = timeline.active[i]
            val x = if (g.fixed) (width - g.w) / 2f else width * (1f - (now - g.comment.ms).toFloat() / crossing)
            val y = font * 1.38f + gap * g.lane
            if (controlsVisible && (y < height * 0.235f || y > height * 0.67f)) continue
            pen.style = Paint.Style.STROKE
            pen.color = Color.BLACK
            pen.alpha = opacity * 3 / 4
            canvas.drawText(g.comment.text, x, y, pen)
            pen.style = Paint.Style.FILL
            pen.color = g.comment.color
            pen.alpha = opacity
            canvas.drawText(g.comment.text, x, y, pen)
        }
        if (playback.isPlaying) {
            val t = SystemClock.uptimeMillis()
            if (timeline.active.isEmpty()) {
                val next = timeline.nextTime ?: return
                val wait = ((next - now) / playback.playbackParameters.speed).toLong()
                postInvalidateDelayed(wait.coerceIn(1L, 600L))
            } else if (economy) {
                nextFrame = maxOf(t, nextFrame) + 33L
                postInvalidateDelayed((nextFrame - t - 12).coerceIn(0, 32))
            } else postInvalidateOnAnimation()
        }
    }
}

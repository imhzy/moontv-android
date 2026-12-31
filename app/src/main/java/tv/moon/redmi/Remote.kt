package tv.moon.redmi

import android.view.KeyEvent
import android.view.KeyEvent.*
import android.view.View
import android.view.ViewConfiguration
import android.widget.EditText
import androidx.recyclerview.widget.RecyclerView

// Different Bluetooth, IR and HDMI-CEC controllers can send different keys for OK.
internal fun confirmKey(code: Int) = when (code) {
    KEYCODE_DPAD_CENTER, KEYCODE_ENTER, KEYCODE_NUMPAD_ENTER, KEYCODE_BUTTON_A,
    KEYCODE_BUTTON_SELECT -> true
    else -> false
}

// A press belongs to the view on which it began. Opening a sheet on a long press
// must never send the corresponding release to the newly focused option.
internal class ConfirmPress(private val host: TvActivity) {
    private var held: Int? = null
    private var target: View? = null
    private var triggered = false
    private var down = 0L
    private var special: (() -> Unit)? = null
    private var specialHold: (() -> Unit)? = null
    private val hold = Runnable {
        val v = target
        if (held != null && !triggered && host.hasWindowFocus()) {
            val action = specialHold
            if (action != null) {
                triggered = true
                action()
            } else if (v != null && v !is EditText && v.isFocused && v.isAttachedToWindow && v.isLongClickable) {
                triggered = v.performLongClick()
            }
        }
    }

    fun cancel() {
        host.stage.removeCallbacks(hold)
        target?.isPressed = false
        held = null
        target = null
        special = null
        specialHold = null
    }

    fun handle(event: KeyEvent, tap: (() -> Unit)? = null, long: (() -> Unit)? = null): Boolean {
        val code = event.keyCode
        if (event.action == ACTION_UP) {
            if (held != code) return false
            if (!event.isCanceled && event.eventTime - down >= ViewConfiguration.getLongPressTimeout()) hold.run()
            val v = target
            val action = special
            cancel()
            if (!triggered && !event.isCanceled) {
                if (action != null) action()
                else if (v != null && v.isFocused && v.isAttachedToWindow && v.isEnabled) v.performClick()
            }
            return true
        }
        if (event.action != ACTION_DOWN) return false
        if (held == code && (event.repeatCount > 0 || event.downTime == down)) {
            if (event.isLongPress) hold.run()
            return true
        }
        if (event.repeatCount != 0) return true
        cancel()
        val v = host.currentFocus
        if (tap == null && (v == null || !v.isClickable || !v.isEnabled)) return false
        held = code
        triggered = false
        down = event.downTime
        special = tap
        specialHold = long
        if (tap == null) {
            target = v
            if (v !is EditText) v?.isPressed = true
        }
        if (long != null || target?.isLongClickable == true && target !is EditText)
            host.stage.postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
        return true
    }
}

// Explicit vertical transitions for rows of unequal widths. Normal horizontal
// navigation, text editing and IME key handling still go through Android.
fun View.navigate(up: (() -> Unit)? = null, left: (() -> Unit)? = null,
                  right: (() -> Unit)? = null, down: (() -> Unit)? = null) {
    setOnKeyListener { _, code, event ->
        val move = when (code) {
            KEYCODE_DPAD_UP -> up
            KEYCODE_DPAD_DOWN -> down
            KEYCODE_DPAD_LEFT -> left
            KEYCODE_DPAD_RIGHT -> right?.takeIf {
                this !is EditText || selectionStart == length() && selectionEnd == length()
            }
            else -> null
        }
        if (move == null) false else {
            if (event.action == ACTION_DOWN) move()
            true
        }
    }
}

class TvList @JvmOverloads constructor(context: android.content.Context, val columns: Int = 1) : RecyclerView(context) {
    var above: (() -> Unit)? = null
    var below: (() -> Unit)? = null
    private var lastPosition: Int? = null
    val remembered get() = lastPosition ?: 0
    fun rememberedOr(start: Int) = lastPosition ?: start

    override fun requestChildFocus(child: View, focused: View) {
        val index = getChildAdapterPosition(child)
        if (index >= 0) lastPosition = index
        super.requestChildFocus(child, focused)
    }

    override fun dispatchKeyEvent(event: KeyEvent?): Boolean {
        if (event == null) return false
        if (event.action != ACTION_DOWN || !hasFocus()) return super.dispatchKeyEvent(event)
        val count = adapter?.itemCount ?: 0
        if (count == 0) return super.dispatchKeyEvent(event)
        val index = focusedChild?.let(::getChildAdapterPosition)?.takeIf { it >= 0 } ?: remembered
        val width = columns.coerceAtLeast(1)
        when (event.keyCode) {
            KEYCODE_DPAD_UP -> if ((columns == 0 || index < width) && above != null) {
                above?.invoke()
                return true
            }
            KEYCODE_DPAD_DOWN -> {
                if (columns == 0 || index / width == (count - 1) / width) {
                    below?.invoke()
                    return true
                }
                if (index + width >= count) {
                    select(count - 1)
                    return true
                }
            }
            KEYCODE_DPAD_LEFT -> if (index == 0 || columns > 0 && index % width == 0) return true
            KEYCODE_DPAD_RIGHT -> if (index + 1 == count || columns > 0 && index % width == width - 1) return true
            KEYCODE_PAGE_UP, KEYCODE_PAGE_DOWN -> {
                val page = if (columns == 0) childCount.coerceAtLeast(1) else
                    (childCount / width).coerceAtLeast(1) * width
                val delta = if (event.keyCode == KEYCODE_PAGE_UP) -page else page
                select((index + delta).coerceIn(0, count - 1))
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }
}

internal class RepeatGate {
    private var last = 0L
    private var key = -1
    fun allow(code: Int, repeat: Int, now: Long, spacing: Long): Boolean {
        if (repeat > 0 && code == key && now - last < spacing) return false
        last = now
        key = code
        return true
    }
}

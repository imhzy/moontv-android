package tv.moon.redmi

import android.os.SystemClock
import android.view.KeyEvent.*

private val intervals = listOf(5, 10, 15, 20, 30, 60)
internal val TvActivity.seekInterval get() = settings.getInt("seek-interval", 20).takeIf { it in intervals } ?: 20
internal val TvActivity.horizontalTuning get() = settings.getBoolean("tune-horizontal", true)

internal fun MainActivity.remoteSettings(row: Int = 0) {
    val step = seekInterval
    val horizontal = horizontalTuning
    val mode = if (horizontal) "左右键" else "上下键"
    choose("遥控器", listOf("点播快进快退    $step 秒", "直播换台    $mode", "按键检测"), focusAt = row) { i ->
        when (i) {
            0 -> choose("单次跳转", intervals.map { "$it 秒" }, intervals.indexOf(step),
                back = { remoteSettings(i) }) {
                settings.edit().putInt("seek-interval", intervals[it]).apply()
                remoteSettings(i)
            }
            1 -> choose("直播换台", listOf("左右换台，下键选台  ·  OrionTV", "上下换台，长按确定选台"),
                if (horizontal) 0 else 1, back = { remoteSettings(i) }) {
                settings.edit().putBoolean("tune-horizontal", it == 0).apply()
                remoteSettings(i)
            }
            2 -> keyCheck()
        }
    }
}

private fun MainActivity.keyCheck() {
    val panel = sheet(back = { remoteSettings(2) }) { inspectKey = null }
    panel.text("按键检测", 40, 51, 468, 54, 32, bold = true)
    panel.text("试按方向、确定、菜单或数字键。\n长按可以检查连发。", 40, 120, 466, 84, 20, QUIET, lines = 2)
    val result = panel.box(40, 233, 468, 189).apply {
        background = shape(0xff1b3040.toInt(), 20)
        isFocusable = true
        requestFocus()
    }
    val name = result.text("等待按键", 12, 20, 444, 52, 28, MINT, true, center = true)
    val info = result.text("", 12, 76, 444, 45, 19, WHITE, center = true)
    val stats = result.text("", 12, 125, 444, 39, 17, QUIET, center = true)
    panel.text("只显示电视传给应用的按键，系统保留键可能不会出现。检测结果不保存。", 40, 466,
        465, 113, 19, QUIET, lines = 3)
    panel.text("按返回键结束检测", 40, 615, 465, 40, 20, MINT, true)
    var repeats = 0
    var started = 0L
    var elapsed = 0L
    var lastKey = KEYCODE_UNKNOWN
    inspectKey = { event ->
        when (val key = event.keyCode) {
            KEYCODE_BACK, KEYCODE_ESCAPE, KEYCODE_BUTTON_B, KEYCODE_HOME, KEYCODE_POWER, KEYCODE_TV_POWER,
            KEYCODE_VOLUME_DOWN, KEYCODE_VOLUME_UP, KEYCODE_VOLUME_MUTE, KEYCODE_MUTE, KEYCODE_ASSIST,
            KEYCODE_VOICE_ASSIST, KEYCODE_SETTINGS, KEYCODE_SLEEP, KEYCODE_WAKEUP -> false
            else -> {
                val label = when (key) {
                    KEYCODE_DPAD_UP -> "上"
                    KEYCODE_DPAD_DOWN -> "下"
                    KEYCODE_DPAD_LEFT -> "左"
                    KEYCODE_DPAD_RIGHT -> "右"
                    KEYCODE_MENU -> "菜单"
                    else -> if (confirmKey(key)) "确定" else "按键 $key"
                }
                val now = SystemClock.uptimeMillis()
                if (key != lastKey || (event.action == ACTION_DOWN && event.repeatCount == 0)) {
                    started = now
                    lastKey = key
                    repeats = 0
                    elapsed = 0L
                }
                // Some TV input drivers reuse the original timestamp on key up.
                elapsed = maxOf(elapsed, event.eventTime - event.downTime, now - started)
                if (event.action == ACTION_DOWN) repeats = event.repeatCount
                val state = when {
                    event.isCanceled -> "取消"
                    event.action == ACTION_UP -> "松开"
                    else -> "按下"
                }
                name.text = "$label    ·    $state"
                info.text = "${keyCodeToString(key).removePrefix("KEYCODE_")}    $key"
                stats.text = "按住 $elapsed ms    ·    连发 $repeats 次"
                true
            }
        }
    }
}

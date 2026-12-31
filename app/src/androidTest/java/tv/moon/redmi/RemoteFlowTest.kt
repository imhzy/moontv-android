package tv.moon.redmi

import android.app.Activity
import android.content.Intent
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.KeyEvent.*
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.media3.ui.PlayerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Real Android dispatch and focus, using the local fixture described in docs/testing.md.
 * No click shortcuts: the only direct entry is text that an IME would normally provide.
 */
@RunWith(AndroidJUnit4::class)
class RemoteFlowTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app get() = inst.targetContext.applicationContext as MoonApp
    private val login = Login("http://127.0.0.1:37891", "", "test")
    private val up = KEYCODE_DPAD_UP
    private val down = KEYCODE_DPAD_DOWN
    private val left = KEYCODE_DPAD_LEFT
    private val right = KEYCODE_DPAD_RIGHT
    private val ok = KEYCODE_DPAD_CENTER
    private val back = KEYCODE_BACK
    private val menu = KEYCODE_MENU
    private var keys = mutableListOf<String>()

    private fun <T> main(action: () -> T): T {
        var result: Result<T>? = null
        inst.runOnMainSync { result = runCatching(action) }
        return result!!.getOrThrow()
    }
    private fun current() = ActivityLifecycleMonitorRegistry.getInstance()
        .getActivitiesInStage(Stage.RESUMED).firstOrNull() as? TvActivity
    private fun View.tree(): Sequence<View> = sequence {
        if (visibility != View.VISIBLE) return@sequence
        yield(this@tree)
        if (this@tree is ViewGroup) for (i in 0 until childCount) yieldAll(getChildAt(i).tree())
    }
    private fun View.words() = tree().filterIsInstance<TextView>().map {
        if (it is EditText) it.hint.toString() else it.text.toString().trim()
    }.filter { it.isNotEmpty() }.joinToString(" ").replace(Regex("\\s+"), " ")
    private fun focus() = current()?.currentFocus?.let { it.contentDescription?.toString() ?: it.words() } ?: "<none>"
    private fun player() = current()?.stage?.tree()?.filterIsInstance<PlayerView>()?.firstOrNull()?.player
    private fun waitFor(what: String, ms: Long = 4000, condition: () -> Boolean) {
        val stop = SystemClock.uptimeMillis() + ms
        do {
            if (main(condition)) return
            SystemClock.sleep(40)
        } while (SystemClock.uptimeMillis() < stop)
        error("Expected $what after ${keys.takeLast(12)}. " + main {
            "focus=${focus()}, visible=${current()?.stage?.words()?.takeLast(390)}"
        })
    }
    private fun focused(label: String) = waitFor("focus $label") { focus().contains(label) }
    private fun button(label: String) = waitFor("button $label") {
        current()?.currentFocus is TextView && focus() == label
    }
    private fun visible(label: String) = waitFor(label) { current()?.stage?.words()?.contains(label) == true }
    private fun key(code: Int, times: Int = 1) = repeat(times) {
        keys.add(KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_"))
        val t = SystemClock.uptimeMillis()
        event(t, code, ACTION_DOWN)
        event(t, code, ACTION_UP)
        SystemClock.sleep(78)
    }
    private fun event(start: Long, code: Int, action: Int, repeat: Int = 0, flags: Int = 0) {
        inst.sendKeySync(KeyEvent(start, SystemClock.uptimeMillis(), action, code, repeat, 0,
            KeyCharacterMap.VIRTUAL_KEYBOARD, 0, if (repeat == 1) FLAG_LONG_PRESS else flags, InputDevice.SOURCE_DPAD))
    }
    private fun hold(code: Int) {
        keys.add("hold " + KeyEvent.keyCodeToString(code))
        val t = SystemClock.uptimeMillis()
        event(t, code, ACTION_DOWN)
        SystemClock.sleep(570)
        repeat(9) { event(t, code, ACTION_DOWN, it + 1); SystemClock.sleep(33) }
        event(t, code, ACTION_UP)
        SystemClock.sleep(140)
    }
    private fun type(value: String) = main {
        val field = current()!!.currentFocus as EditText
        field.setText(value)
        field.setSelection(value.length)
    }
    private fun start(manual: Boolean = false) {
        if (!manual) app.vault.save(login)
        inst.startActivitySync(Intent(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        if (manual) focused("服务器地址") else ready()
    }
    private fun ready() {
        visible("星海漫游")
        focused("首页")
        waitFor("activity input focus") { current()?.hasWindowFocus() == true }
    }
    @Before fun setup() {
        check(app.packageName == "tv.moon.redmi.debug")
        app.prefs.edit().clear().commit()
        Library(app, MoonApi(login)).prefs.edit().clear().commit()
        main { app.library = null; app.queue = null }
    }
    @After fun finish() {
        main { current()?.finishAndRemoveTask() }
        SystemClock.sleep(350)
    }
    private fun detail() {
        key(down, 2); focused("星海漫游")
        key(ok); focused("立即播放")
    }
    private fun playing() {
        waitFor("HLS playback", 8000) { player()?.isPlaying == true && (player()?.duration ?: 0) > 100000L }
    }
    private fun paused() = waitFor("paused") { player()?.playWhenReady == false }
    private fun hidden() = waitFor("full screen") { current() is WatchActivity && current()?.stage?.words()?.contains("画面比例") == false &&
        !current()!!.stage.words().contains("选集") }

    @Test fun loginKeyboardAlternatesAndBack() {
        start(true)
        key(down, 2); focused("账号密码")
        key(down); focused("连接")
        key(right); focused("扫码导入")
        key(KEYCODE_NUMPAD_ENTER); focused("关闭")
        key(KEYCODE_ESCAPE); focused("扫码导入")
        key(up, 3); focused("服务器地址")
        type(login.base)
        key(down); focused("用户名")
        key(down); type(login.password)
        key(down); focused("连接")
        key(KEYCODE_BUTTON_A); ready()
        key(right, 7); focused("设置")
        key(KEYCODE_ENTER); focused("设置")
        key(down); focused("搜索片源")
        key(KEYCODE_BUTTON_B); focused("设置")
        key(back); focused("首页")
    }

    @Test fun sectionsAndGrids() {
        start()
        key(right); key(ok); focused("电影")
        key(down); focused("热门")
        key(right); key(ok); focused("最新")
        key(down); focused("星海漫游")
        key(right, 2); focused("白昼尽头")
        key(ok); focused("立即播放")
        key(back); focused("白昼尽头")
        key(up); focused("最新")
        key(KEYCODE_PAGE_DOWN); waitFor("more tags") { !focus().contains("最新") }
        key(up); focused("电影")
        key(right); key(down); focused("热门")
        key(up); focused("剧集")
        key(right); key(down); focused("综艺")
        key(back); focused("综艺")
        key(back); focused("首页")
        key(right, 5); key(ok); key(down); focused("最近播放")
        key(right); key(ok); focused("我的收藏")
        key(down); focused("去搜索")
        key(up); focused("我的收藏")
        key(right, 2); focused("清空")
        key(ok); focused("取消")
        key(back); focused("清空")
        key(back); focused("片库")
        key(right); key(ok); focused("搜索片名")
        type("星海漫游")
        key(left); key(right); focused("搜索片名")
        key(right); button("搜索")
        key(right); button("手机输入")
        key(ok); button("关闭")
        key(back); button("手机输入")
        key(right); button("清空记录")
        key(right); button("清空记录")
        key(left); button("手机输入")
        key(left); button("搜索")
        key(left); focused("搜索片名")
        key(right); button("搜索")
        key(ok); focused("星海漫游")
        key(back); focused("搜索")
        key(menu); focused("设置")
        key(down, 4); focused("默认显示弹幕")
        key(ok); focused("默认显示弹幕")
        key(left); focused("手机输入")
        key(left); focused("客户端更新")
        key(ok); focused("检查更新")
        key(down); key(ok); focused("version.json")
        key(back); focused("版本清单")
        key(back); focused("客户端更新")
        key(right, 2); focused("默认显示弹幕")
    }

    @Test fun imeAndKeyInspector() {
        start(true)
        key(ok)
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            waitFor("IME shown") { current()?.stage?.rootWindowInsets?.isVisible(android.view.WindowInsets.Type.ime()) == true }
            key(back)
            waitFor("IME hidden") { current()?.stage?.rootWindowInsets?.isVisible(android.view.WindowInsets.Type.ime()) == false }
        } else key(back)
        focused("服务器地址")
        type(login.base)
        key(down, 2); type(login.password)
        key(down); key(KEYCODE_BUTTON_SELECT); ready()
        key(menu); key(down, 7); focused("遥控器")
        key(ok); focused("20 秒")
        key(down, 2); key(ok); visible("等待按键")
        hold(ok); visible("连发 9 次"); visible("DPAD_CENTER")
        waitFor("recorded long-press duration") {
            val value = Regex("按住 (\\d+) ms").find(current()!!.stage.words())?.groupValues?.get(1)
            (value?.toLongOrNull() ?: 0L) >= 570L
        }
        key(menu); visible("MENU")
        key(left); visible("DPAD_LEFT")
        key(back); focused("按键检测")
        key(up, 2); key(ok); focused("20 秒")
        key(up, 2); key(ok); focused("10 秒")
        key(back); focused("遥控器")
        key(back, 2); focused("首页")
        detail(); key(ok); playing()
        key(ok); paused()
        val t = main { player()!!.currentPosition }
        key(up); key(right, 2)
        waitFor("two 10-second steps") { player()!!.currentPosition - t in 19600L..20400L }
    }

    @Test fun episodeGridLongPressAndHistory() {
        start(); detail()
        key(right); key(ok); focused("已收藏")
        key(right); key(ok); focused("已追更")
        key(right); focused("片源")
        key(down); focused("正序")
        key(ok); focused("倒序")
        key(down); focused("第28集")
        key(up); focused("倒序")
        key(ok); key(up); key(left, 3); focused("立即播放")
        key(down); focused("第1集")
        key(down, 2); focused("第17集")
        key(right); focused("第18集")
        hold(ok); playing(); visible("第18集")
        SystemClock.sleep(1150)
        key(back); hidden(); key(back); focused("第18集")
        key(back); focused("星海漫游")
        key(back); focused("首页")
        key(right, 5); key(ok); key(down, 2); focused("星海漫游")
        hold(ok); focused("查看详情")
        key(back); focused("星海漫游")
    }

    @Test fun listEdgesAndCanceledConfirmation() {
        start()
        key(left, 2); focused("首页")
        key(right, 9); focused("设置")
        key(left, 7); focused("首页")
        key(down, 2); focused("星海漫游")
        val t = SystemClock.uptimeMillis()
        event(t, ok, ACTION_DOWN)
        event(t, ok, ACTION_UP, flags = FLAG_CANCELED)
        SystemClock.sleep(350)
        focused("星海漫游")
        key(left, 2); focused("星海漫游")
        hold(right); key(right, 8); focused("云的边界")
        key(up); key(down); focused("云的边界")
        key(back); focused("首页")
        key(right); key(down); focused("热门")
        visible("星海漫游")
        key(down); key(right, 7); focused("银河旅人")
        key(down); focused("云的边界")
        key(down, 2); focused("云的边界")
        key(up); focused("雪境")
        key(up, 2); focused("电影")
    }

    /** Uses only the optional local fixture generated by tools/ad-fixture.sh. */
    @Test fun adPlayback() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("adFixture") == "true")
        app.prefs.edit().putBoolean("show", false).putBoolean("next", false).commit()
        main { app.library = Library(app, MoonApi(login)) }
        fun open(file: String = "master", startMs: Long = 0) {
            val film = Film("测试图", source = "local", id = "test",
                urls = listOf("http://127.0.0.1:37921/$file.m3u8"))
            main { app.queue = Queue(listOf(film), film, 0, startMs) }
            inst.startActivitySync(Intent(app, WatchActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            playing()
        }
        fun near(expected: Long, timeout: Long = 5000L) {
            waitFor("playing near $expected ms", timeout) {
                val p = player() ?: return@waitFor false
                p.isPlaying && p.duration == 654000L && p.currentPosition in expected..(expected + 3500)
            }
        }
        open()
        near(18000)
        key(right, 7); focused("更多")
        key(ok); focused("上一集")
        key(down, 3); focused("智能广告过滤")
        key(ok); focused("智能广告过滤 开")
        key(ok); focused("智能广告过滤 关")
        key(ok); focused("智能广告过滤 开")
        key(down); focused("跳过开头广告 开")
        key(ok); focused("跳过开头广告 关")
        key(ok); focused("跳过开头广告 开")
        key(down, 4); focused("回看上次跳过的片段")
        key(ok); near(0)
        SystemClock.sleep(1300)
        near(1000)
        // Jump close to the boundary, then let the media clock cross it.
        main { player()!!.seekTo(316500) }
        near(336000, 9000)
        key(KEYCODE_MEDIA_REWIND)
        waitFor("rewind before or inside the skipped block") { player()!!.currentPosition in 315000..321000 }
        SystemClock.sleep(2600)
        near(318000)
        main { player()!!.seekTo(634500) }
        waitFor("skip to end", 9000) { player()?.playbackState == androidx.media3.common.Player.STATE_ENDED }
        open(startMs = 120000)
        near(120000)
        open("unmarked")
        near(0)
        app.prefs.edit().putBoolean("ad-filter", false).commit()
        open()
        near(0)
        SystemClock.sleep(1300)
        near(1000)
    }

    @Test fun longMenusAndTransport() {
        start(); detail(); key(ok); playing()
        key(right, 2); key(ok); focused("第1集")
        key(KEYCODE_PAGE_DOWN, 5); focused("第28集")
        key(down, 2); focused("第28集")
        key(KEYCODE_PAGE_UP, 5); focused("第1集")
        key(back); focused("选集")
        key(right, 4); focused("跳片头尾")
        key(ok); key(down); key(ok); focused("0 秒")
        key(back); focused("片头结束于")
        key(back); focused("跳片头尾")
        key(right); key(ok); focused("上一集")
        key(down, 3); focused("智能广告过滤")
        key(ok); focused("智能广告过滤 开")
        key(ok); focused("智能广告过滤 关")
        key(ok); focused("智能广告过滤 开")
        key(back); focused("智能广告过滤")
        key(down); focused("画面比例")
        key(ok); focused("原始比例")
        key(back); focused("画面比例")
        key(down, 4); key(ok); focused("关闭")
        key(back); focused("播放信息")
        key(back); focused("更多")
        key(back); hidden()
        // Some IR receivers only deliver the initial press and a release.
        val start = SystemClock.uptimeMillis()
        event(start, ok, ACTION_DOWN)
        SystemClock.sleep(650)
        event(start, ok, ACTION_UP)
        focused("关闭弹幕")
        key(down, 7); key(ok); focused("同步")
        key(up); focused("提前 1 秒")
        key(back); focused("时间校准")
        key(back); button("暂停")
        key(KEYCODE_MEDIA_PLAY_PAUSE); paused()
        val t = main { player()!!.currentPosition }
        key(KEYCODE_MEDIA_FAST_FORWARD)
        waitFor("fast forward") { player()!!.currentPosition - t in 19600L..20400L }
        key(KEYCODE_MEDIA_REWIND)
        waitFor("rewind") { kotlin.math.abs(player()!!.currentPosition - t) <= 400L }
        key(KEYCODE_MEDIA_STOP)
        waitFor("return to detail") { current() is MainActivity && (focus().contains("继续") || focus().contains("立即播放")) }
    }

    @Test fun playerSeekAndNestedMenus() {
        start(); detail(); key(ok); playing(); button("暂停")
        key(right, 3); focused("换源")
        key(up); focused("播放进度")
        key(down); focused("换源")
        key(ok); visible("切换片源")
        key(back); focused("换源")
        key(right); focused("1.0×")
        key(ok); focused("1.0×")
        key(down, 2); key(ok); focused("1.5×")
        key(right); key(ok); focused("关闭弹幕")
        key(down, 3); key(ok); visible("显示区域")
        key(back); focused("显示区域")
        key(back); focused("弹幕")
        key(back); hidden()
        key(ok); paused(); button("播放")
        val t = main { player()!!.currentPosition }
        key(up); key(right, 2)
        waitFor("two 20-second steps") { player()!!.currentPosition - t in 39600L..40400L }
        hold(right)
        waitFor("bounded hold") { player()!!.currentPosition - t in 79000L..119500L }
        key(left); key(down); button("播放")
        key(back); hidden()
        hold(ok); focused("关闭弹幕"); paused()
        key(back); button("播放")
        key(menu); focused("关闭弹幕")
        key(ok); visible("弹幕 关")
        key(back); hidden()
        key(KEYCODE_NUMPAD_ENTER); playing()
        key(KEYCODE_MEDIA_PAUSE); paused()
        key(KEYCODE_MEDIA_PLAY); playing()
        key(KEYCODE_MEDIA_NEXT); visible("第2集")
        key(KEYCODE_MEDIA_PREVIOUS); visible("第1集")
    }

    private fun enterLive() {
        key(right, 4); key(ok); key(down); focused("添加订阅")
        key(ok); focused("M3U")
        type("http://127.0.0.1:37891/local.m3u")
        key(down); key(ok); visible("2 个频道")
        key(down); focused("全部频道")
        key(down); focused("频道一"); key(ok); playing(); visible("频道一")
    }

    @Test fun liveChannelsWithAndWithoutDedicatedButtons() {
        start()
        key(menu); key(down, 7); key(ok); key(down); key(ok); focused("左右换台")
        key(down); key(ok); focused("上下键")
        key(back, 3); focused("首页")
        enterLive()
        key(down); visible("频道二")
        key(KEYCODE_CHANNEL_UP); visible("频道一")
        key(KEYCODE_CHANNEL_DOWN); visible("频道二")
        key(KEYCODE_1); key(ok); visible("频道一")
        key(back); hidden()
        hold(ok); focused("频道一")
        key(down); key(ok); visible("频道二")
        key(menu); focused("频道二")
        key(back); button("暂停")
        key(back); hidden()
        key(right); button("暂停")
        key(right, 3); focused("频道列表")
    }

    @Test fun orionLiveAndNumbers() {
        start()
        enterLive()
        key(right); visible("频道二")
        key(left); visible("频道一")
        key(down); focused("频道一")
        key(down); key(ok); visible("频道二")
        key(KEYCODE_NUMPAD_1)
        key(back); visible("频道二")
        key(KEYCODE_1); visible("频道一")
        key(KEYCODE_PAGE_DOWN); visible("频道二")
        key(KEYCODE_PAGE_UP); visible("频道一")
        key(up); button("暂停")
        key(right, 3); focused("频道列表")
        key(ok); focused("频道一")
        key(back); focused("频道列表")
        key(back); hidden()
        hold(ok); focused("频道一")
        key(back); hidden()
        key(back); focused("频道一")
    }
}

package tv.moon.redmi

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.os.Build
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.*
import android.view.inputmethod.EditorInfo
import android.widget.*
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import coil.request.CachePolicy
import kotlinx.coroutines.*
import java.net.*

const val DARK = 0xff090f17.toInt()
const val PANEL = 0xff111c29.toInt()
const val WHITE = 0xfff4f8fd.toInt()
const val QUIET = 0xffa9bbce.toInt()
const val MINT = 0xff72f2d6.toInt()
const val INK = 0xff092023.toInt()
const val GOLD = 0xffffd283.toInt()
const val CLEAR = Color.TRANSPARENT
const val GLASS = 0x2c90afcd
const val WRAP = -2
const val MATCH = -1

fun Throwable.friendly(): String = when (this) {
    is ServiceError, is IllegalArgumentException -> message ?: "请求失败"
    is SocketTimeoutException -> "连接超时，请检查网络后重试"
    is UnknownHostException, is ConnectException -> "无法连接服务，请检查地址和网络"
    is javax.net.ssl.SSLException -> "安全连接失败，请检查证书和系统时间"
    is org.json.JSONException -> "服务返回内容无效，请检查地址"
    else -> "加载失败，请稍后重试"
}

fun Context.p(v: Int): Int = if (v == MATCH || v == WRAP) v else
    kotlin.math.round(v * minOf(resources.displayMetrics.widthPixels / 1280f, resources.displayMetrics.heightPixels / 720f)).toInt()

fun Context.shape(color: Int, radius: Int = 12, edge: Int = CLEAR, line: Int = 2) =
    GradientDrawable().apply {
        cornerRadius = p(radius).toFloat()
        setColor(color)
        if (edge != CLEAR) setStroke(p(line), edge)
    }

fun gradient(vararg colors: Int, vertical: Boolean = false) = GradientDrawable(
    if (vertical) GradientDrawable.Orientation.TOP_BOTTOM else GradientDrawable.Orientation.LEFT_RIGHT, colors)

private val focused = intArrayOf(android.R.attr.state_focused)
private val selected = intArrayOf(android.R.attr.state_selected)
private val normal = intArrayOf()

fun View.closeKeyboard() {
    (context.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
        .hideSoftInputFromWindow(windowToken, 0)
}

fun View.highlight(normalColor: Int = GLASS, focusColor: Int = MINT, radius: Int = 12, outline: Boolean = false) {
    background = StateListDrawable().apply {
        addState(focused, context.shape(focusColor, radius, if (outline) MINT else CLEAR))
        addState(selected, context.shape(0x3041edcf, radius))
        addState(normal, context.shape(normalColor, radius))
    }
    if (this is TextView) setTextColor(ColorStateList(arrayOf(focused, selected, normal),
        intArrayOf(if (outline) WHITE else INK, MINT, WHITE)))
}

fun <V : View> FrameLayout.place(v: V, x: Int, y: Int, w: Int, h: Int): V {
    addView(v, FrameLayout.LayoutParams(context.p(w), context.p(h)).apply {
        leftMargin = context.p(x)
        topMargin = context.p(y)
    })
    return v
}

fun FrameLayout.box(x: Int = 0, y: Int = 0, w: Int = MATCH, h: Int = MATCH, bg: Int = CLEAR) =
    place(FrameLayout(context).apply { if (bg != CLEAR) setBackgroundColor(bg) }, x, y, w, h)

fun FrameLayout.text(label: String, x: Int, y: Int, w: Int, h: Int, size: Int = 20,
                     color: Int = WHITE, bold: Boolean = false, lines: Int = 1, center: Boolean = false) =
    place(TextView(context).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_PX, context.p(size).toFloat())
        setTextColor(color)
        gravity = if (center) Gravity.CENTER else Gravity.CENTER_VERTICAL or Gravity.START
        includeFontPadding = false
        maxLines = lines
        ellipsize = TextUtils.TruncateAt.END
        if (bold) typeface = Typeface.DEFAULT_BOLD
        if (lines > 1) setLineSpacing(context.p(4).toFloat(), 1f)
    }, x, y, w, h)

fun FrameLayout.action(label: String, x: Int, y: Int, w: Int, h: Int = 49, size: Int = 19,
                       quiet: Boolean = false, clicked: (TextView) -> Unit): TextView =
    text(label, x, y, w, h, size, bold = true, center = true).apply {
        isFocusable = true
        isClickable = true
        highlight(if (quiet) CLEAR else GLASS, radius = h / 2)
        setOnClickListener { clicked(this) }
        setPadding(context.p(8), 0, context.p(8), 0)
        setOnFocusChangeListener { _, on ->
            val z = if (on) 1.04f else 1f
            animate().scaleX(z).scaleY(z).setDuration(115).start()
        }
    }

fun FrameLayout.entry(label: String, value: String, x: Int, y: Int, w: Int, secret: Boolean = false,
                      uri: Boolean = false): EditText =
    place(EditText(context).apply {
        inputType = InputType.TYPE_CLASS_TEXT or when {
            secret -> InputType.TYPE_TEXT_VARIATION_PASSWORD
            uri -> InputType.TYPE_TEXT_VARIATION_URI
            else -> InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        isSingleLine = true
        if (secret) transformationMethod = android.text.method.PasswordTransformationMethod.getInstance()
        showSoftInputOnFocus = false
        setOnClickListener {
            (context.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                .showSoftInput(this, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        }
        imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_DONE
        setText(value)
        setSelection(value.length)
        hint = label
        setHintTextColor(QUIET)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, context.p(19).toFloat())
        isFocusable = true
        highlight(0x801d2c3b.toInt(), 0xbd162b39.toInt(), 12, true)
        setPadding(context.p(19), 0, context.p(19), 0)
    }, x, y, w, 55)

fun FrameLayout.art(x: Int, y: Int, w: Int, h: Int, round: Int = 0) =
    place(ImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        if (round > 0) {
            background = context.shape(PANEL, round)
            clipToOutline = true
        }
    }, x, y, w, h)

fun ImageView.poster(src: String, w: Int, h: Int, fallback: Int? = null) {
    val app = context.applicationContext as MoonApp
    val address = when {
        src.startsWith("//") -> "https:$src"
        src.startsWith("/") -> app.library?.api?.base.orEmpty() + src
        src.startsWith("https://") || src.startsWith("http://") -> src
        else -> null
    }
    if (address == null) {
        dispose()
        setImageResource(fallback ?: 0)
        return
    }
    load(address, app.covers) {
        size(context.p(w), context.p(h))
        addHeader("Referer", "https://movie.douban.com/")
        if (fallback != null) { error(fallback); placeholder(fallback) }
        if (app.economy) allowRgb565(true)
        if (w > 600) memoryCachePolicy(CachePolicy.READ_ONLY)
    }
}

fun FrameLayout.brand(x: Int, y: Int) {
    place(ImageView(context).apply { setImageResource(R.drawable.mark) }, x, y, 41, 41)
    text("MoonTV", x + 51, y, 145, 41, 28, WHITE, true).letterSpacing = -0.035f
}

class TileAdapter<T>(
    private val w: Int, private val h: Int, val data: MutableList<T>,
    val make: FrameLayout.() -> Unit, val bind: FrameLayout.(T, Int) -> Unit
) : RecyclerView.Adapter<TileAdapter.Holder>() {
    class Holder(val tile: FrameLayout) : RecyclerView.ViewHolder(tile)
    override fun getItemCount() = data.size
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val tile = object : FrameLayout(parent.context) {
            override fun drawableStateChanged() {
                super.drawableStateChanged()
                // Labels which opt into duplicateParentState after inflation need an explicit refresh.
                for (i in 0 until childCount) {
                    val child = getChildAt(i)
                    if (child.isDuplicateParentStateEnabled) child.refreshDrawableState()
                }
            }
        }.apply {
            layoutParams = RecyclerView.LayoutParams(context.p(w), context.p(h))
            isFocusable = true
            isClickable = true
            clipChildren = false
            make()
        }
        return Holder(tile)
    }
    override fun onBindViewHolder(holder: Holder, position: Int) = holder.tile.bind(data[position], position)
}

fun <T> FrameLayout.list(x: Int, y: Int, w: Int, h: Int, columns: Int, tiles: TileAdapter<T>): TvList =
    place(TvList(context, columns).apply {
        layoutManager = if (columns == 0) LinearLayoutManager(context, RecyclerView.HORIZONTAL, false)
            else GridLayoutManager(context, columns)
        setHasFixedSize(true)
        itemAnimator = null
        setItemViewCacheSize(3)
        isFocusable = false
        overScrollMode = View.OVER_SCROLL_NEVER
        adapter = tiles
    }, x, y, w, h)

fun RecyclerView.select(index: Int = 0) {
    if (index !in 0 until (adapter?.itemCount ?: 0)) return
    val target = findViewHolderForAdapterPosition(index)?.itemView
    if (target != null) target.requestFocus()
    else {
        scrollToPosition(index)
        val initialFocus = rootView.findFocus()
        postOnAnimation { post {
            if (isAttachedToWindow && (rootView.findFocus() == initialFocus || rootView.findFocus() == null))
                findViewHolderForAdapterPosition(index)?.itemView?.requestFocus()
        } }
    }
}

open class TvActivity : Activity() {
    val app get() = application as MoonApp
    val lib get() = app.library!!
    val settings get() = app.prefs
    val ui = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    lateinit var stage: FrameLayout
    lateinit var scene: FrameLayout
    private var overlay: FrameLayout? = null
    private var previous: View? = null
    protected val modal get() = overlay != null
    private var closeAction: (() -> Unit)? = null
    private var returnTo: (() -> Unit)? = null
    private val confirm = ConfirmPress(this)
    private val directions = RepeatGate()
    internal var inspectKey: ((KeyEvent) -> Boolean)? = null
    private var toast: Toast? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        stage = FrameLayout(this)
        scene = stage.box()
        setContentView(stage)
        if (Build.VERSION.SDK_INT >= 33) onBackInvokedDispatcher.registerOnBackInvokedCallback(
            android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT
        ) { navigateBack() }
    }
    @Suppress("DEPRECATION")
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) confirm.cancel()
        if (hasFocus) window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
    }

    protected open fun onRemoteDown(event: KeyEvent): Boolean = false
    protected open val fullScreenKeys: Boolean get() = false
    protected open fun fullScreenConfirm(longPress: Boolean) = Unit
    protected open fun afterSheet() = Unit

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val key = event.keyCode
        if (inspectKey?.invoke(event) == true) return true
        if (event.flags and KeyEvent.FLAG_SOFT_KEYBOARD != 0 && currentFocus is EditText)
            return super.dispatchKeyEvent(event)
        if (confirmKey(key)) {
            val used = if (fullScreenKeys && !modal)
                confirm.handle(event, { fullScreenConfirm(false) }, { fullScreenConfirm(true) })
            else confirm.handle(event)
            if (used) return true
        }
        if (key == KeyEvent.KEYCODE_ESCAPE || key == KeyEvent.KEYCODE_BUTTON_B) {
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) navigateBack()
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (key in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT &&
                !directions.allow(key, event.repeatCount, event.eventTime, 66)) return true
            if (key == KeyEvent.KEYCODE_MENU && modal) {
                if (event.repeatCount == 0) dismiss()
                return true
            }
            if (onRemoteDown(event)) return true
        }
        return super.dispatchKeyEvent(event)
    }

    fun note(message: String) {
        toast?.cancel()
        toast = Toast.makeText(this, message, Toast.LENGTH_SHORT).also { it.show() }
    }
    fun sheet(back: (() -> Unit)? = null, onClose: (() -> Unit)? = null): FrameLayout {
        dismiss()
        returnTo = back
        previous = currentFocus
        scene.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        val dim = stage.box(bg = 0x91030910.toInt())
        overlay = dim
        closeAction = onClose
        return dim.box(730, 0, 550, 720, PANEL).apply {
            translationX = p(45).toFloat()
            animate().translationX(0f).setDuration(135).start()
        }
    }

    fun dismiss(back: Boolean = false): Boolean {
        val layer = overlay ?: return false
        overlay = null
        if (currentFocus is EditText) currentFocus?.closeKeyboard()
        stage.removeView(layer)
        scene.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        if (!isDestroyed && previous?.isAttachedToWindow == true) previous?.requestFocus()
        previous = null
        val action = closeAction
        val parent = returnTo
        closeAction = null
        returnTo = null
        action?.invoke()
        if (back) parent?.invoke()
        if (!modal && !isDestroyed) afterSheet()
        return true
    }
    fun sourcePicker(sources: List<Film>, current: Film, episode: Int, select: (Film) -> Unit) {
        val films = sources.toList()
        val labels = films.map { "${it.sourceName.ifBlank { it.source }}   ·   ${it.guide.count} 集" }
        choose("切换片源", labels, films.indexOfFirst { it.key == current.key }, detail = { i ->
            val film = films[i]
            val url = film.guide.corresponding(current, episode)?.let { film.urls.getOrNull(it) }
            if (url == null) null else StreamInfo.probe(url)
        }) { select(films[it]) }
    }

    fun choose(title: String, options: List<String>, at: Int = -1,
               detail: (suspend (Int) -> String?)? = null, back: (() -> Unit)? = null,
               focusAt: Int = at, onPick: (Int) -> Unit) {
        if (options.isEmpty()) { note("暂无可选项目"); return }
        var probes: Job? = null
        val panel = sheet(back) { probes?.cancel() }
        panel.text(title, 39, 39, 474, 48, 30, bold = true)
        panel.text("上下选择     确定确认     返回关闭", 40, 648, 470, 33, 17, QUIET)
        val adapter = TileAdapter(MATCH, 64, options.toMutableList(), {
            text("", 0, 4, MATCH, 56, 20, bold = true).apply {
                isDuplicateParentStateEnabled = true
                highlight(CLEAR)
                setPadding(p(16), 0, p(12), 0)
            }
        }) { item, i ->
            val row = getChildAt(0) as TextView
            row.text = if (at == i) "●   $item" else "     $item"
            isSelected = i == at
            setOnClickListener { dismiss(); onPick(i) }
        }
        val list = panel.list(25, 108, 490, 516, 1, adapter)
        // Some TV builds transfer focus to the row nearest the previous button on layout.
        // Set the requested row after layout, before the first frame is displayed.
        val initial = focusAt.coerceIn(options.indices)
        list.scrollToPosition(initial)
        androidx.core.view.OneShotPreDrawListener.add(list) { list.select(initial) }
        if (detail != null) probes = ui.launch {
            options.indices.take(16).forEach { i ->
                launch {
                    val extra = runCatching { detail(i) }.getOrNull()
                    if (isActive && extra != null) {
                        adapter.data[i] = "${options[i]}   ·   $extra"
                        adapter.notifyItemChanged(i)
                    }
                }
            }
        }
    }

    fun prompt(title: String, hint: String, value: String, uri: Boolean = false,
               back: (() -> Unit)? = null, save: (String) -> Unit) {
        val panel = sheet(back)
        panel.text(title, 40, 148, 467, 52, 30, bold = true)
        val field = panel.entry(hint, value, 40, 226, 465, uri = uri)
        fun submit() {
            field.closeKeyboard()
            val v = field.text.toString().trim()
            dismiss()
            save(v)
        }
        val ok = panel.action("确定", 40, 308, 220) { submit() }
        field.navigate(down = { ok.requestFocus() })
        ok.navigate(up = { field.requestFocus() })
        panel.action("手机输入", 275, 308, 230) {
            val pending = field.text.toString()
            phone(back = { prompt(title, hint, pending, uri, back, save) }) {
                prompt(title, hint, it, uri, back, save)
            }
        }.navigate(up = { field.requestFocus() })
        field.setOnEditorActionListener { _, id, _ -> (id == EditorInfo.IME_ACTION_DONE).also { if (it) submit() } }
        field.requestFocus()
    }
    protected open fun navigateBack() { if (!dismiss(back = true)) finish() }
    @Deprecated("Compatibility with Android 6–12 TV remotes")
    final override fun onBackPressed() = navigateBack()
    override fun onStop() {
        confirm.cancel()
        dismiss()
        super.onStop()
    }

    override fun onDestroy() {
        ui.cancel()
        dismiss()
        super.onDestroy()
    }
}

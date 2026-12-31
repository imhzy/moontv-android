package tv.moon.redmi

import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.text.method.PasswordTransformationMethod
import android.util.TypedValue
import android.view.*
import android.view.inputmethod.EditorInfo
import android.widget.*
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.*

class MainActivity : TvActivity() {
    private var section = -1
    private var screen = CoroutineScope(ui.coroutineContext + SupervisorJob(ui.coroutineContext[Job]))
    private lateinit var page: FrameLayout
    private val tabs = listOf("首页", "电影", "剧集", "综艺", "直播", "片库", "搜索", "设置")
    private var lastTab: TextView? = null
    private var enterPage: (() -> Unit)? = null
    private fun topBar() { lastTab?.requestFocus() }
    private var detailLayer: FrameLayout? = null
    private var prior: View? = null
    private var details: Job? = null
    private var refreshAfterPlayer: (() -> Unit)? = null
    private var refreshAfterDetail: (() -> Unit)? = null
    private var returning = false
    private var exitAt = 0L
    private var connectJob: Job? = null
    private var tag = "热门"
    private var shelf = Shelf.RECENT
    private val cache = linkedMapOf<String, Pair<Long, List<Film>>>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        checkUpdates(silent = true)
        if (app.library != null) { open(0); acceptRoute(); return }
        scene.art(0, 0, MATCH, MATCH).setImageResource(R.drawable.orbit)
        scene.brand(79, 68)
        ui.launch {
            val login = withContext(Dispatchers.IO) { runCatching { app.vault.restore() }.getOrNull() }
            loginScreen(login)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (app.library != null) acceptRoute()
    }

    private fun acceptRoute() {
        if (intent.action != Intent.ACTION_VIEW) return
        val route = TvRoute.parse(intent.dataString)
        setIntent(Intent())
        if (route == null) { note("无法识别此电视链接"); return }
        when (route.page) {
            "live" -> open(4)
            "settings" -> open(7)
            "favorites" -> { shelf = Shelf.SAVED; open(5) }
            "search" -> {
                open(6)
                (page.getChildAt(0) as EditText).apply { setText(route.film.title); setSelection(text.length) }
            }
            "detail", "play" -> {
                val title = route.film.title.ifEmpty { "链接中的影片" }
                choose("打开外部链接？", listOf("取消", title)) { option ->
                    if (option == 1) {
                        open(0)
                        detail(route.film, autoplay = route.page == "play", route = route)
                    }
                }
            }
        }
    }

    private fun loginScreen(login: Login? = null) {
        section = -1
        enterPage = null
        lastTab = null
        screen.coroutineContext.cancelChildren()
        scene.removeAllViews()
        scene.art(0, 0, MATCH, MATCH).setImageResource(R.drawable.orbit)
        scene.brand(80, 63)
        scene.text("连接影音服务", 78, 153, 526, 68, 46, bold = true)
        val help = "填写 MoonTV 地址和账号，或导入 TVBox 订阅"
        val status = scene.text(help, 81, 224, 558, 56, 19, QUIET, lines = 2)
        val address = scene.entry("服务器地址或 TVBox 链接", login?.base.orEmpty(), 80, 294, 434, uri = true)
        val name = scene.entry("用户名   本地模式可留空", login?.user.orEmpty(), 80, 363, 434)
        val pass = scene.entry("账号密码", "", 80, 432, 434, true)
        var imported = login?.takeIf { it.isBox }
        address.isSaveEnabled = false
        pass.isSaveEnabled = false
        address.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable) {
                imported = null
                val secret = '?' in s
                if (secret != (address.transformationMethod is PasswordTransformationMethod)) {
                    address.transformationMethod = if (secret) PasswordTransformationMethod.getInstance() else null
                    address.setSelection(s.length)
                }
                status.text = if (secret) "订阅链接已隐藏，留空账号密码可直接连接" else help
                pass.hint = "账号密码"
            }
        })
        fun loadAddress(raw: String): Boolean {
            val value = try { Login.parse(raw) } catch (e: Exception) {
                status.text = e.friendly()
                status.setTextColor(GOLD)
                return false
            }
            pass.text.clear()
            address.setText(value.base)
            address.setSelection(0)
            name.setText(value.user)
            if (value.isBox) {
                imported = value
                status.setTextColor(MINT)
                status.text = "已导入 TVBox，直接连接可在本机保存记录。\n填写 MoonTV 账号密码可改用云同步。"
                pass.hint = "账号密码   订阅模式留空"
            }
            return value.isBox
        }
        fun connect(credential: Login? = null) {
            if (connectJob?.isActive == true) return
            currentFocus?.closeKeyboard()
            connectJob = ui.launch {
                status.setTextColor(MINT)
                status.text = "正在连接 MoonTV…"
                try {
                    val request = credential ?: Login.parse(imported?.subscription ?: address.text.toString(),
                        name.text.toString(), pass.text.toString())
                    val api = MoonApi(request)
                    api.connect()
                    val library = withContext(Dispatchers.IO) {
                        runCatching { app.vault.save(request) }.onFailure {
                            app.vault.clear()
                            withContext(Dispatchers.Main) { note("电视密钥库不可用，本次登录不会保存") }
                        }
                        Library(app, api)
                    }
                    app.library = library
                    app.jobs.launch { runCatching { api.discoverDanmaku() } }
                    open(0)
                    acceptRoute()
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    status.text = e.friendly()
                    status.setTextColor(GOLD)
                    if (e is ServiceError && e.status == 401) {
                        if (imported != null && pass.text.isEmpty()) address.requestFocus() else pass.requestFocus()
                    }
                }
            }
        }
        val submit = scene.action("连接", 80, 517, 258, 56, 21) { connect() }
        submit.id = View.generateViewId()
        pass.nextFocusDownId = submit.id
        val scan = scene.action("扫码导入", 352, 517, 162, 56, 18) {
            phone { if (loadAddress(it)) submit.requestFocus() else name.requestFocus() }
        }
        address.navigate(down = { name.requestFocus() })
        name.navigate({ address.requestFocus() }) { pass.requestFocus() }
        pass.navigate({ name.requestFocus() }) { submit.requestFocus() }
        listOf(submit, scan).forEach { it.navigate(up = { pass.requestFocus() }) }
        scene.text("建议使用 HTTPS   ·   仅在可信局域网内扫码", 81, 616, 542, 29, 16, QUIET)
        address.setOnEditorActionListener { _, _, _ ->
            if ('?' in address.text && loadAddress(address.text.toString())) submit.requestFocus() else name.requestFocus()
            true
        }
        name.setOnEditorActionListener { _, _, _ -> pass.requestFocus(); true }
        pass.setOnEditorActionListener { _, _, _ -> connect(); true }
        if (login != null) {
            submit.requestFocus()
            connect(login)
        } else address.requestFocus()
    }

    private fun open(index: Int) {
        dismiss()
        closeDetails()
        screen.cancel()
        screen = CoroutineScope(ui.coroutineContext + SupervisorJob(ui.coroutineContext[Job]))
        refreshAfterDetail = null
        enterPage = null
        scene.removeAllViews()
        page = scene.box()
        if (section != index) tag = "热门"
        section = index
        val bar = scene.box(0, 0, MATCH, 94)
        bar.brand(54, 27)
        tabs.forEachIndexed { i, label ->
            val x = when (i) { 6 -> 921; 7 -> 1011; else -> 256 + i * 101 }
            val tab = bar.action(label, x, 24, if (i < 6) 88 else 82, 46, 20, true) { open(i) }
            tab.navigate(left = if (i == 0) ({}) else null, right = if (i == tabs.lastIndex) ({}) else null, down = {
                if (section != i) open(i)
                enterPage?.invoke()
            })
            if (index == i) { tab.isSelected = true; lastTab = tab; tab.requestFocus() }
        }
        bar.place(TextClock(this).apply {
            format12Hour = "HH:mm"
            format24Hour = "HH:mm"
            setTextColor(WHITE)
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_PX, p(22).toFloat())
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }, 1125, 25, 105, 46)
        when (index) {
            0 -> home()
            1, 2, 3 -> catalog()
            4 -> live()
            5 -> library()
            6 -> search()
            7 -> preferences()
        }
    }

    private suspend fun feed(kind: String, topic: String, offset: Int = 0): List<Film> {
        val id = "$kind/$topic/$offset"
        val item = cache[id]
        if (item != null && System.currentTimeMillis() - item.first < 300000) return item.second
        val result = lib.api.browse(kind, topic, offset)
        if (cache.size >= 12) cache.remove(cache.keys.first())
        cache[id] = System.currentTimeMillis() to result
        return result
    }

    private fun home() {
        val bg = page.art(380, 0, 900, 521)
        bg.setImageResource(R.drawable.orbit)
        page.box(378, 0, 902, 525).background = gradient(DARK, 0xc0090f17.toInt(), 0x15090f17, CLEAR)
        page.box(377, 0, 903, 525).background = gradient(0xc5090f17.toInt(), CLEAR, 0x37090f17, DARK, DARK, vertical = true)
        val overline = page.text("今 日 精 选", 57, 116, 600, 34, 18, MINT, true)
        val title = page.text(lib.api.site, 53, 151, 725, 75, 48, bold = true)
        val meta = page.text("正在加载片单…", 57, 231, 680, 36, 20, QUIET)
        val hint = page.text("", 57, 278, 665, 39, 18)
        val row = page.box(0, 377, MATCH, 340)
        val filters = page.box(51, 324, 1135, 55)
        val count = page.text("", 1045, 326, 176, 49, 17, QUIET)
        count.gravity = Gravity.END or Gravity.CENTER_VERTICAL
        var previousArt: Job? = null
        var current = 0
        var card = 0
        var lastHomeKey: String? = null
        enterPage = { filters.getChildAt(current)?.requestFocus() }
        val content = linkedMapOf<String, List<Film>>()
        fun show(which: Int, position: Int = 0, takeFocus: Boolean = true) {
            if (content.isEmpty()) return
            current = which.coerceIn(0, content.size - 1)
            row.removeAllViews()
            filters.removeAllViews()
            val key = content.keys.elementAt(current)
            val films = content.getValue(key)
            fun preview(f: Film, i: Int) {
                card = i
                lastHomeKey = f.key
                previousArt?.cancel()
                previousArt = screen.launch {
                    delay(105)
                    bg.poster(f.poster, 900, 520, R.drawable.orbit)
                }
                title.text = f.title
                overline.text = if (f.episode > 0) "继 续 观 看" else "今 日 精 选"
                meta.text = listOf(if (f.rate.isNotEmpty()) "★  ${f.rate}" else "", f.metadata(),
                    if (f.episode > 0) "${f.lastLabel}    已看 ${clock(f.seconds)}" else key)
                    .filter { it.isNotBlank() }.joinToString("     ")
                hint.text = if (f.episode > 0) "按确定续播    ·    长按管理记录" else "按确定查看详情和播放源"
                count.text = "${i + 1}   /   ${films.size}"
            }
            content.keys.forEachIndexed { i, s ->
                filters.action(s, 4 + i * 127, 5, 116, 42, 18, true) { show(i) }.isSelected = current == i
            }
            val rv = cards(row, films.toMutableList(), 0, 324, horizontal = true, onFocus = ::preview) { f, _ ->
                detail(f, autoplay = f.episode > 0)
            }
            rv.above = { filters.getChildAt(current)?.requestFocus() }
            for (i in 0 until filters.childCount) {
                filters.getChildAt(i).navigate(::topBar) { if (current == i) rv.select(card) else show(i) }
            }
            val start = position.coerceIn(films.indices)
            preview(films[start], start)
            if (takeFocus) rv.select(start)
        }
        fun updateRecent() {
            val latest = lib.films(Shelf.RECENT).distinctBy { it.group }
            if (latest.isNotEmpty()) content["继续观看"] = latest
            else content.remove("继续观看")
            if (content.isEmpty()) open(0) else {
                val at = content.keys.elementAtOrNull(current)
                val keep = if (at == "继续观看") lastHomeKey else null
                val updated = latest.indexOfFirst { it.key == keep }
                show(current, if (updated >= 0) updated else card)
            }
        }
        refreshAfterDetail = ::updateRecent
        val cached = lib.films(Shelf.RECENT).distinctBy { it.group }
        if (cached.isNotEmpty()) {
            content["继续观看"] = cached
            show(0, takeFocus = false)
        }
        screen.launch {
            fun publish(label: String, items: List<Film>) {
                if (!isActive) return
                val previous = content.keys.elementAtOrNull(current)
                val focused = filters.hasFocus()
                val same = content[label] == items
                if (items.isNotEmpty()) content[label] = items else content.remove(label)
                if (same || detailLayer != null || content.isEmpty()) return
                val which = content.keys.indexOf(previous).coerceAtLeast(0)
                if (previous != null && content.containsKey(previous) && previous != label) {
                    // A new row never steals focus or causes the visible posters to rebind.
                    val i = content.keys.indexOf(label)
                    if (i >= 0 && i >= filters.childCount) {
                        filters.action(label, 4 + i * 127, 5, 116, 42, 18, true) { show(i) }
                            .navigate(::topBar) { show(i) }
                        return
                    }
                }
                show(which, card, row.hasFocus())
                if (focused) filters.getChildAt(current)?.requestFocus()
            }
            var failed: Throwable? = null
            val tasks = listOf("movie" to "热门电影", "tv" to "热门剧集").map { (kind, label) ->
                launch {
                    runCatching { feed(kind, "热门") }
                        .onSuccess { if (it.isNotEmpty()) publish(label, it) }
                        .onFailure { failed = it }
                }
            }
            val records = launch {
                if (lib.remote) {
                    runCatching { lib.sync(Shelf.RECENT) }.onSuccess {
                        publish("继续观看", lib.films(Shelf.RECENT).distinctBy { it.group })
                    }
                }
            }
            tasks.joinAll()
            if (content.isEmpty()) {
                withTimeoutOrNull(800) { records.join() }
                if (content.isEmpty()) {
                    meta.text = failed?.friendly() ?: "暂无推荐内容"
                    hint.text = "你可以使用搜索，或重新加载片单"
                    row.removeAllViews()
                    filters.removeAllViews()
                    filters.action("重新加载", 5, 4, 144) { open(0) }.navigate(up = ::topBar)
                    filters.action("搜索影片", 164, 4, 144) { open(6) }.navigate(up = ::topBar)
                }
            }
        }
    }

    private fun cards(parent: FrameLayout, films: MutableList<Film>, y: Int, h: Int,
                      horizontal: Boolean = false, onFocus: (Film, Int) -> Unit = { _, _ -> },
                      click: (Film, Int) -> Unit): TvList {
        val adapter = TileAdapter(194, 312, films, {
            val tile = box(7, 8, 180, 262)
            tile.background = shape(PANEL, 13)
            tile.text("", 11, 38, 158, 170, 22, QUIET, true, 3, true)
            tile.art(4, 4, 172, 254, 10)
            tile.text("", 111, 13, 56, 28, 16, GOLD, true, center = true).background =
                shape(0xc5090e16.toInt(), 7)
            tile.box(9, 248, 161, 5).background = shape(MINT, 3)
            text("", 8, 273, 177, 34, 18, WHITE, true, center = true)
        }) { f, i ->
            val tile = getChildAt(0) as FrameLayout
            val label = getChildAt(1) as TextView
            (tile.getChildAt(0) as TextView).text = f.title
            (tile.getChildAt(1) as ImageView).poster(f.poster, 172, 254)
            val rate = tile.getChildAt(2) as TextView
            rate.text = f.rate
            rate.visibility = if (f.rate.isBlank()) View.GONE else View.VISIBLE
            val progress = tile.getChildAt(3)
            progress.visibility = if (f.progress > 0) View.VISIBLE else View.GONE
            progress.pivotX = 0f
            progress.scaleX = f.progress
            label.text = if (f.episode > 0 && f.total > 1) "${f.title}  ·  ${f.lastLabel}" else f.title
            fun style(on: Boolean) {
                tile.background = shape(if (on) MINT else PANEL, 13)
                label.setTextColor(if (on) MINT else WHITE)
                val scale = if (on) 1.044f else 1f
                tile.animate().scaleX(scale).scaleY(scale).setDuration(130).start()
            }
            style(isFocused)
            setOnFocusChangeListener { _, on -> style(on); if (on) onFocus(f, i) }
            setOnClickListener { click(f, i) }
            setOnLongClickListener {
                val key = if (section == 5) shelf else Shelf.RECENT
                if ((section == 5 || section == 0 && f.episode > 0) && f.identified) {
                    choose(f.title, listOf("查看详情", "从${key.title}移除")) { option ->
                        if (option == 0) detail(f) else { lib.put(key, f.key, null); open(section) }
                    }
                    true
                } else false
            }
        }
        return parent.list(48, y, 1180, h, if (horizontal) 0 else 6, adapter)
    }

    private fun catalog() {
        val kind = if (section == 1) "movie" else "tv"
        val labels = when (section) {
            1 -> listOf("热门", "最新", "经典", "豆瓣高分", "冷门佳片", "华语", "欧美", "韩国", "日本", "动作", "喜剧", "爱情", "科幻", "悬疑", "恐怖", "top250")
            2 -> listOf("热门", "国产剧", "美剧", "英剧", "韩剧", "日剧", "港剧", "日本动画", "动画")
            else -> listOf("综艺", "国内综艺", "韩国综艺", "日本综艺", "欧美综艺")
        }
        if (tag !in labels) tag = labels.first()
        val topics = TileAdapter(136, 54, labels.toMutableList(), {
            text("", 5, 4, 125, 44, 18, bold = true, center = true).apply {
                isDuplicateParentStateEnabled = true
                highlight(CLEAR, radius = 22)
            }
        }) { label, _ ->
            isSelected = this@MainActivity.tag == label
            (getChildAt(0) as TextView).text = if (label == "top250") "Top 250" else label
            setOnClickListener {
                this@MainActivity.tag = label
                open(section)
                enterPage?.invoke()
            }
        }
        val rail = page.list(47, 99, 1184, 55, 0, topics)
        rail.scrollToPosition(labels.indexOf(tag))
        val films = mutableListOf<Film>()
        var busy = false
        var ended = false
        var offset = 0
        val state = page.text("正在加载…", 57, 164, 1080, 60, 20, QUIET)
        lateinit var grid: TvList
        fun loadMore() {
            if (busy || ended) return
            busy = true
            screen.launch {
                try {
                    val batch = feed(kind, tag, offset)
                    val start = films.size
                    val ids = films.mapTo(mutableSetOf()) { it.id }
                    films.addAll(batch.filter { it.id.isBlank() || ids.add(it.id) })
                    offset += lib.api.pageStep(tag, batch.size)
                    ended = start == films.size
                    state.text = if (films.isEmpty()) "暂无内容，试试其他分类" else ""
                    grid.adapter?.notifyItemRangeInserted(start, films.size - start)
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    if (films.isEmpty()) state.text = e.friendly() + "    ·    重新选择分类可重试" else note(e.friendly())
                } finally { busy = false }
            }
        }
        grid = cards(page, films, 163, 536, onFocus = { _, i -> if (i >= films.size - 8) loadMore() }) { f, _ -> detail(f) }
        enterPage = { rail.select(labels.indexOf(tag)) }
        rail.above = ::topBar
        rail.below = { grid.select(grid.remembered) }
        grid.above = { rail.select(rail.remembered) }
        loadMore()
    }

    private fun library() {
        val shelves = listOf(Shelf.RECENT, Shelf.SAVED, Shelf.FOLLOW)
        val tabs = shelves.mapIndexed { i, s ->
            page.action(s.title, 56 + i * 152, 108, 140, 45, 19, true) {
                shelf = s
                open(5)
                enterPage?.invoke()
            }.apply { isSelected = shelf == s }
        }
        val activeTab = tabs[shelves.indexOf(shelf)]
        enterPage = { activeTab.requestFocus() }
        if (shelf == Shelf.SAVED || shelf == Shelf.RECENT) {
            val current = shelf
            page.action("清空", 524, 108, 98, 45, 18, true) {
                val scope = if (lib.remote) "云端及本机" else "本机"
                choose("清空${scope}的${current.title}？", listOf("取消", "确认清空，无法撤销")) { i ->
                    if (i == 1) screen.launch {
                        try { lib.clear(current); open(5) }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { note("清空失败，请刷新片库") }
                    }
                }
            }.navigate(up = ::topBar, down = { activeTab.requestFocus() })
        }
        val sync = page.text(if (lib.remote) "正在同步…" else "本机保存", 635, 109, 581, 42, 17, QUIET)
        sync.gravity = Gravity.END or Gravity.CENTER_VERTICAL
        val body = page.box(0, 169, MATCH, 530)
        var grid: TvList? = null
        var shown = emptyList<Film>()
        fun render(restore: Boolean = false) {
            val previousIndex = grid?.remembered ?: 0
            val previousKey = shown.getOrNull(previousIndex)?.key
            body.removeAllViews()
            val films = lib.films(shelf).toMutableList()
            shown = films
            grid = null
            if (films.isEmpty()) {
                body.text("还没有${shelf.title}记录", 52, 148, 1176, 57, 30, bold = true, center = true)
                body.action("去搜索", 540, 235, 200) { open(6) }.navigate(up = { activeTab.requestFocus() })
                if (restore) activeTab.requestFocus()
            } else {
                grid = cards(body, films, 0, 529) { f, _ -> detail(f, autoplay = shelf == Shelf.RECENT) }
                grid?.above = { activeTab.requestFocus() }
                if (restore) grid?.select(films.indexOfFirst { it.key == previousKey }.takeIf { it >= 0 }
                    ?: previousIndex.coerceAtMost(films.lastIndex))
            }
        }
        tabs.forEach { tab ->
            tab.navigate(::topBar) { grid?.let { it.select(it.remembered) } ?: body.requestFocus() }
        }
        render()
        refreshAfterDetail = { render(restore = true) }
        screen.launch {
            try {
                lib.sync(shelf)
                if (!body.hasFocus() && detailLayer == null) render()
                sync.text = "长按确定管理   ·   " + if (lib.remote) "已同步到 ${lib.api.site}" else "仅在这台电视保存"
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { sync.text = "同步失败，正在显示本机缓存" }
        }
    }

    private fun search() {
        val input = page.entry("搜索片名", "", 56, 108, 665)
        enterPage = { input.requestFocus() }
        val status = page.text("", 57, 178, 1150, 45, 18, QUIET)
        val body = page.box(0, 227, MATCH, 472)
        var task: Job? = null
        fun runSearch(raw: String) {
            val keyword = raw.trim()
            if (keyword.isEmpty()) { input.requestFocus(); return }
            task?.cancel()
            input.closeKeyboard()
            input.setText(keyword)
            input.setSelection(keyword.length)
            val library = lib
            app.jobs.launch { runCatching { library.history(keyword) } }
            status.text = "正在搜索「$keyword」…"
            body.removeAllViews()
            val groups = linkedMapOf<String, MutableList<Film>>()
            val films = mutableListOf<Film>()
            val grid = cards(body, films, 0, 471) { f, _ -> detail(f, groups[f.group].orEmpty()) }
            grid.above = { input.requestFocus() }
            task = screen.launch {
                val owner = this
                try {
                    val result = lib.api.search(keyword, lib.selected) { batch ->
                        owner.launch {
                            val start = films.size
                            for (film in batch) {
                                val group = groups.getOrPut(film.group) { films.add(film); mutableListOf() }
                                group.add(film)
                            }
                            if (start < films.size) {
                                grid.adapter?.notifyItemRangeInserted(start, films.size - start)
                                if (start == 0 && page.hasFocus() && !modal && detailLayer == null) grid.select()
                            }
                            status.text = "已找到 ${films.size} 部    ·    正在搜索其他来源…"
                        }
                    }
                    yield()
                    status.text = if (result.isEmpty()) "没有找到匹配影片，请更换关键词或检查片源"
                        else "「$keyword」    ${films.size} 部影片    ·    ${result.size} 条片源"
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { status.text = e.friendly() }
            }
        }
        val search = page.action("搜索", 738, 109, 133, 53) { runSearch(input.text.toString()) }
        val phoneInput = page.action("手机输入", 889, 109, 151, 53) { phone { runSearch(it) } }
        val clear = page.action("清空记录", 1058, 109, 159, 53) {
            choose("清空搜索记录？", listOf("取消", "清空搜索记录")) { i ->
                if (i == 1) screen.launch {
                    try { lib.history(clear = true); open(6) }
                    catch (_: Exception) { note("清空记录失败") }
                }
            }
        }
        input.imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        input.setOnEditorActionListener { _, _, _ -> runSearch(input.text.toString()); true }
        val controls = listOf(input, search, phoneInput, clear)
        controls.forEachIndexed { i, control ->
            control.navigate(
                up = ::topBar,
                left = if (i == 0) null else ({ controls[i - 1].requestFocus() }),
                right = { controls.getOrNull(i + 1)?.requestFocus() }
            ) {
                (body.getChildAt(0) as? TvList)?.let { it.select(it.remembered) }
            }
        }
        input.requestFocus()
        screen.launch {
            runCatching { lib.history(keyword = null) }
            if (!isActive || task != null) return@launch
            val history = lib.history()
            status.text = if (history.isEmpty()) "输入片名，或使用同一局域网的手机发送搜索词" else "最近搜索"
            val adapter = TileAdapter(288, 70, history.toMutableList(), {
                text("", 2, 5, 275, 55, 19, center = true).apply {
                    isDuplicateParentStateEnabled = true
                    highlight()
                }
            }) { s, _ ->
                (getChildAt(0) as TextView).text = s
                setOnClickListener { runSearch(s) }
                setOnLongClickListener {
                    choose("删除这条搜索记录？", listOf("取消", "删除")) { i ->
                        if (i == 1) screen.launch {
                            try { lib.history(remove = s); open(6) }
                            catch (e: CancellationException) { throw e }
                            catch (_: Exception) { note("删除失败") }
                        }
                    }
                    true
                }
            }
            body.list(53, 0, 1170, 462, 4, adapter).above = { input.requestFocus() }
        }
    }

    private fun live() {
        val address = lib.prefs.getString("playlist", "").orEmpty()
        val message = page.text("直播频道", 56, 107, 570, 53, 28, bold = true)
        fun edit() = prompt("直播订阅", "M3U 播放列表地址", address, true) {
            if (it.isNotBlank() && !it.startsWith("http://") && !it.startsWith("https://")) note("请输入完整的 HTTP 或 HTTPS 网址")
            else { lib.prefs.edit().putString("playlist", it).apply(); open(4) }
        }
        val subscription = page.action("设置订阅", 1042, 109, 178) { edit() }
        subscription.navigate(up = ::topBar)
        enterPage = { subscription.requestFocus() }
        if (address.isEmpty()) {
            page.text("添加 M3U 订阅后即可浏览频道", 55, 289, 1170, 60, 28, center = true)
            val add = page.action("添加订阅", 530, 375, 220) { edit() }
            enterPage = { add.requestFocus() }
            add.navigate(up = { subscription.requestFocus() })
            subscription.navigate(::topBar) { add.requestFocus() }
            return
        }
        screen.launch {
            try {
                message.text = "正在更新频道…"
                val all = playlist(address)
                if (all.isEmpty()) { message.text = "未找到可播放的频道"; return@launch }
                val groups = listOf("全部频道") + all.map { it.group }.distinct()
                val box = page.box(49, 180, 1180, 517)
                fun group(which: Int) {
                    box.removeAllViews()
                    val channels = if (which == 0) all else all.filter { it.group == groups[which] }
                    message.text = "直播    ·    ${channels.size} 个频道"
                    val grid = TileAdapter(293, 95, channels.toMutableList(), {
                        text("", 5, 5, 279, 81, 20, bold = true, center = true).apply {
                            isDuplicateParentStateEnabled = true
                            highlight()
                        }
                    }) { c, i ->
                        (getChildAt(0) as TextView).text = "${i + 1}     ${c.name}"
                        setOnClickListener {
                            play(Queue(emptyList(), Film(c.name, c.logo, urls = listOf(c.url)), i, channels = channels))
                        }
                    }
                    box.list(0, 0, 1180, 517, 4, grid).above = { enterPage?.invoke() }
                    page.findViewWithTag<TextView>("groups")?.text = "${groups[which]}   ▾"
                }
                var current = 0
                val picker = page.action("全部频道", 720, 109, 303) {
                    choose("频道分组", groups, current) { i -> current = i; group(i) }
                }.apply { tag = "groups" }
                enterPage = { picker.requestFocus() }
                listOf(subscription, picker).forEach { tab ->
                    tab.navigate(::topBar) { (box.getChildAt(0) as? TvList)?.let { it.select(it.remembered) } }
                }
                group(0)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { message.text = e.friendly() }
        }
    }

    private fun preferences() {
        page.text("设置", 56, 118, 550, 60, 38, bold = true)
        page.text(lib.api.site, 57, 230, 450, 56, 29, bold = true)
        val mode = when {
            lib.remote -> "${lib.api.login.user}   ·   云端同步"
            lib.api.subscribed -> "订阅 ${lib.api.subscriptionSize} 个片源   ·   本机存储"
            else -> "本地存储"
        }
        page.text(mode, 58, 288, 445, 39, 20, MINT)
        page.text(lib.api.base, 58, 333, 453, 79, 18, QUIET, lines = 3)
        val updates = page.action("客户端更新", 57, 435, 192, 50, 18) { updateMenu() }
        val inputEnabled = settings.getBoolean("phone", true)
        val phone = page.action("手机输入   " + if (inputEnabled) "开" else "关", 268, 435, 191, 50, 18) {
            settings.edit().putBoolean("phone", !inputEnabled).apply()
            open(7)
            page.getChildAt(5)?.requestFocus()
        }
        page.text("MoonTV  ${BuildConfig.VERSION_NAME}\n${android.os.Build.MODEL}    ·    Android ${android.os.Build.VERSION.RELEASE}\n" +
            if (app.economy) "低内存模式" else "标准内存模式", 57, 532, 446, 116, 17, QUIET, lines = 3)
        val pref = lib.prefs
        val rows = mutableListOf<TextView>()
        var previousRow = 4
        updates.navigate(::topBar, left = {}, right = { phone.requestFocus() }) { rows[5].requestFocus() }
        phone.navigate(::topBar, left = { updates.requestFocus() }, right = { rows[previousRow].requestFocus() }) {
            rows[5].requestFocus()
        }
        fun refresh(row: Int) {
            open(7)
            page.findViewWithTag<TextView>("pref-$row")?.requestFocus()
        }
        fun line(index: Int, label: String, value: String, click: () -> Unit) {
            val row = page.action("$label      $value", 550, 110 + index * 64, 662, 54, 19) { click() }
            row.tag = "pref-$index"
            rows.add(row)
            if (index == 0) enterPage = { row.requestFocus() }
            row.navigate(up = { if (index == 0) topBar() else rows[index - 1].requestFocus() },
                left = { previousRow = index; phone.requestFocus() }, right = {}) {
                rows.getOrNull(index + 1)?.requestFocus()
            }
            row.gravity = Gravity.CENTER_VERTICAL
            row.setPadding(p(24), 0, p(22), 0)
        }
        fun sources() {
            screen.launch {
                try {
                    val list = lib.api.sources()
                    val enabled = if (lib.selected.isBlank()) list.map { it.first }.toMutableSet() else lib.selected.split(',').toMutableSet()
                    fun pick(at: Int) {
                        choose("选择片源", listOf("启用全部") + list.map { (k, v) -> (if (k in enabled) "✓   " else "      ") + v }, at) { i ->
                            if (i == 0) { pref.edit().remove("sources").apply(); refresh(0) }
                            else {
                                val key = list[i - 1].first
                                if (!enabled.add(key)) enabled.remove(key)
                                if (enabled.isEmpty()) { enabled.add(key); note("请保留至少一个片源") }
                                pref.edit().putString("sources", enabled.joinToString(",")).apply()
                                pick(i)
                            }
                        }
                    }
                    pick(0)
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { note(e.friendly()) }
            }
        }
        line(0, "搜索片源", if (lib.selected.isBlank()) "全部" else "自定义") { sources() }
        line(1, "弹幕服务", if (pref.getString("danmaku", "").isNullOrEmpty()) "跟随 MoonTV" else "自定义") {
            prompt("弹幕服务地址", "留空跟随服务器，填写根地址", pref.getString("danmaku", "").orEmpty(), true) {
                try { pref.edit().putString("danmaku", if (it.isBlank()) "" else it.address()).apply(); refresh(1) }
                catch (e: Exception) { note(e.friendly()) }
            }
        }
        val platforms = listOf("bilibili1", "qiyi", "imgo", "youku", "qq", "renren", "hanjutv", "bahamut", "dandan", "")
        val names = listOf("哔哩哔哩", "爱奇艺", "芒果 TV", "优酷", "腾讯", "人人", "韩剧 TV", "巴哈姆特", "弹弹", "自动")
        val selected = platforms.indexOf(settings.getString("platform", "bilibili1")).coerceAtLeast(0)
        line(2, "弹幕优先平台", names[selected]) {
            choose("优先匹配平台", names, selected) { settings.edit().putString("platform", platforms[it]).apply(); refresh(2) }
        }
        fun toggle(n: Int, label: String, key: String) {
            val on = settings.getBoolean(key, true)
            line(n, label, if (on) "开启" else "关闭") {
                settings.edit().putBoolean(key, !on).apply()
                refresh(n)
            }
        }
        toggle(3, "默认显示弹幕", "show")
        toggle(4, "自动连播", "next")
        line(5, "直播频道", "管理订阅") { open(4) }
        line(6, "遥控器", "跳转、换台和按键检测") { remoteSettings() }
        line(7, "智能广告过滤", adModeLabel) { adMenu(back = { refresh(7) }) }
        line(8, "切换服务器 / 退出登录", "") {
            choose("退出当前账号？", listOf("取消", "退出登录")) { i ->
                if (i == 1) {
                    val api = lib.api
                    app.jobs.launch { runCatching { api.logout() } }
                    app.vault.clear()
                    cache.clear()
                    app.library = null
                    app.queue = null
                    loginScreen()
                }
            }
        }
    }

    private fun detail(original: Film, candidates: List<Film> = emptyList(), autoplay: Boolean = false,
                       route: TvRoute? = null) {
        if (detailLayer != null) return
        prior = currentFocus
        for (i in 0 until scene.childCount) (scene.getChildAt(i) as? ViewGroup)?.descendantFocusability =
            ViewGroup.FOCUS_BLOCK_DESCENDANTS
        val pane = scene.box(bg = DARK)
        detailLayer = pane
        pane.art(480, 0, 800, 560).poster(original.poster, 800, 560, R.drawable.orbit)
        pane.box(478, 0, 802, 560).background = gradient(DARK, 0xc8090f17.toInt(), 0xa0090f17.toInt())
        pane.box(478, 0, 802, 563).background = gradient(CLEAR, DARK, vertical = true)
        pane.art(60, 69, 246, 363, 15).poster(original.poster, 246, 363, R.drawable.orbit)
        pane.text("M O O N T V     /     影片详情", 348, 63, 789, 35, 17, MINT, true)
        val detailTitle = pane.text(original.title, 345, 102, 844, 74, 43, bold = true)
        val meta = pane.text("正在匹配可用片源…", 348, 181, 875, 40, 20, QUIET)
        val synopsis = pane.text("", 348, 230, 830, 93, 19, WHITE, lines = 3)
        val actions = pane.box(343, 344, 898, 90)
        val episodes = pane.box(53, 462, 1181, 247)
        var active = original
        val available = mutableListOf<Film>()
        val library = lib
        fun addSources(batch: List<Film>) {
            batch.filterTo(available) { f ->
                f.identified && f.urls.isNotEmpty() && available.none { it.key == f.key } &&
                    (f.key == original.key || (f.title == original.title &&
                    (original.year.isBlank() || f.year.isBlank() || original.year == f.year)))
            }
        }
        var reverse = false
        fun record(f: Film): Film? = lib.item(Shelf.RECENT, f.key)?.let { Film.parse(it, f.key) }
            ?: lib.films(Shelf.RECENT).firstOrNull { it.title == f.title && (it.year.isBlank() || f.year.isBlank() || it.year == f.year) }
        fun start(index: Int, resume: Boolean) {
            val history = record(active)
            val seek = if (resume && history != null && active.guide.resume(history) == index &&
                history.progress < .99f) history.seconds * 1000 else 0
            addSources(candidates)
            play(Queue(available, active, index, seek))
        }
        var fromEpisode: Int? = null
        fun draw(restoreEpisode: Boolean = false) {
            actions.removeAllViews()
            episodes.removeAllViews()
            val f = active
            detailTitle.text = f.title
            meta.text = listOf(original.rate.takeIf { it.isNotEmpty() }?.let { "★  $it" }.orEmpty(), f.metadata())
                .filter { it.isNotBlank() }.joinToString("    ·    ")
            synopsis.text = f.desc.ifBlank { "暂无简介" }
            val history = record(f)
            val marked = f.guide.resume(history)
            val index = marked ?: f.guide.start
            val resume = marked != null && history != null && history.seconds > 0 && history.progress < .99f
            val label = if (resume) "继续  ${if (f.total > 1) f.label(index) + "  " else ""}${clock(history!!.seconds)}" else "立即播放"
            val play = actions.action("▶   $label", 6, 10, 258, 55, 20) { start(index, resume) }
            fun saveButton(s: Shelf, x: Int, yes: String, no: String) {
                var saved = lib.item(s, f.key) != null
                actions.action(if (saved) yes else no, x, 10, 136, 55) { btn ->
                    val data = if (saved) null else f.record().apply {
                        if (s == Shelf.FOLLOW) put("watched_episodes", history?.episode ?: 0)
                    }
                    lib.put(s, f.key, data)
                    saved = !saved
                    btn.text = if (saved) yes else no
                }
            }
            saveButton(Shelf.SAVED, 280, "已收藏", "＋ 收藏")
            saveButton(Shelf.FOLLOW, 430, "已追更", "＋ 追更")
            actions.action("片源   ${f.sourceName.ifEmpty { f.source }}", 580, 10, 266, 55) {
                addSources(candidates)
                sourcePicker(available, f, index) { active = it; draw() }
            }
            episodes.text("选集    ${f.guide.description}", 7, 0, 865, 49, 25, bold = true)
            val sort = episodes.action(if (reverse) "倒序" else "正序", 1047, 1, 111, 45, 18, true) {
                reverse = !reverse
                draw()
                (episodes.getChildAt(1)).requestFocus()
            }
            val order = f.guide.order.toMutableList()
            if (reverse) order.subList(0, f.guide.count).reverse()
            val options = TileAdapter(145, 65, order, {
                text("", 5, 4, 133, 54, 18, bold = true, center = true).apply {
                    isDuplicateParentStateEnabled = true
                    highlight()
                }
            }) { n, _ ->
                isSelected = n == index
                (getChildAt(0) as TextView).text = f.guide.label(n)
                setOnClickListener { fromEpisode = n; start(n, n == index && resume) }
                setOnLongClickListener { fromEpisode = n; start(n, false); true }
            }
            val rv = episodes.list(0, 59, 1174, 175, 8, options)
            val focusIndex = order.indexOf(marked ?: fromEpisode?.takeIf { it in order } ?: order.first()).coerceAtLeast(0)
            if (order.size > 16) rv.scrollToPosition(focusIndex)
            var above: View = play
            fun enterEpisodes(button: View) {
                above = button
                rv.select(rv.rememberedOr(focusIndex))
            }
            for (i in 0 until actions.childCount) {
                val btn = actions.getChildAt(i)
                btn.navigate(down = {
                    if (i == actions.childCount - 1) sort.requestFocus() else enterEpisodes(btn)
                })
            }
            sort.navigate({ actions.getChildAt(actions.childCount - 1).requestFocus() }) { enterEpisodes(sort) }
            rv.above = { above.requestFocus() }
            play.requestFocus()
            if (restoreEpisode) rv.select(focusIndex)
        }
        details = screen.launch {
            // Publish the first playable match. Late sources are appended on the main thread
            // and remain available to the player without disrupting selection or starting over.
            val first = CompletableDeferred<Unit>()
            fun accept(batch: List<Film>) {
                addSources(batch)
                if (available.isNotEmpty()) first.complete(Unit)
            }
            accept(listOf(original))
            accept(candidates)
            val known = if (original.identified && original.urls.isEmpty()) launch {
                runCatching { library.api.detail(original) }.onSuccess { accept(listOf(it)) }
            } else null
            var failure: Throwable? = null
            val owner = this
            val lookup = if (available.isEmpty() && original.title.isNotBlank()) launch {
                try {
                    val results = library.api.search(original.title, library.selected) { batch ->
                        owner.launch { accept(batch) }
                    }
                    accept(results)
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { failure = e }
            } else null
            launch {
                known?.join()
                lookup?.join()
                first.complete(Unit)
            }
            val sync = Shelf.entries.map { shelf ->
                launch(Dispatchers.IO) { runCatching {
                    if (shelf == Shelf.SAVED && original.identified) library.syncFavorite(original.key)
                    else library.sync(shelf)
                } }
            }
            try {
                first.await()
                if (available.isEmpty()) throw failure ?: IllegalArgumentException("暂无同名可用片源，试试搜索其他片名")
                withTimeoutOrNull(900) {
                    known?.join()
                    sync.joinAll()
                }
                ensureActive()
                val preferred = if (original.identified) original.key else record(available.first())?.key
                active = available.firstOrNull { it.key == preferred } ?: available.first()
                refreshAfterPlayer = {
                    val last = app.queue?.current
                    if (last != null && last.urls.isNotEmpty()) active = last
                    draw(restoreEpisode = fromEpisode != null)
                    fromEpisode = null
                }
                draw()
                if (autoplay) {
                    val requested = route?.episode
                    if (requested != null && requested !in active.urls.indices) note("未找到链接指定的集数，请选集")
                    else {
                        val index = requested ?: active.guide.resume(record(active) ?: original) ?: active.guide.start
                        if (route?.positionMs != null) play(Queue(available, active, index, route.positionMs))
                        else start(index, true)
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                meta.text = e.friendly()
                actions.action("重试", 7, 8, 174) { closeDetails(); detail(original) }.requestFocus()
                actions.action("搜索", 195, 8, 170) { open(6) }
            }
        }
    }

    private fun play(queue: Queue) {
        app.queue = queue
        returning = true
        startActivity(Intent(this, WatchActivity::class.java))
    }

    private fun closeDetails(): Boolean {
        val layer = detailLayer ?: return false
        details?.cancel()
        detailLayer = null
        refreshAfterPlayer = null
        scene.removeView(layer)
        for (i in 0 until scene.childCount) (scene.getChildAt(i) as? ViewGroup)?.descendantFocusability =
            ViewGroup.FOCUS_AFTER_DESCENDANTS
        prior?.requestFocus()
        prior = null
        refreshAfterDetail?.invoke()
        return true
    }

    override fun onResume() {
        super.onResume()
        if (returning) {
            returning = false
            val queue = app.queue
            if (queue != null && queue.channels.isEmpty()) refreshAfterPlayer?.invoke()
            app.queue = null
        }
    }

    override fun onRemoteDown(event: KeyEvent): Boolean {
        if (!modal && section >= 0 && detailLayer == null) {
            if (event.keyCode == KeyEvent.KEYCODE_MENU) {
                if (event.repeatCount == 0) open(7)
                return true
            }
            if (event.keyCode == KeyEvent.KEYCODE_SEARCH) {
                if (event.repeatCount == 0) open(6)
                return true
            }
        }
        return false
    }

    override fun navigateBack() {
        if (dismiss(back = true) || closeDetails()) return
        when {
            section < 0 -> finish()
            page.hasFocus() -> lastTab?.requestFocus()
            section != 0 -> open(0)
            android.os.SystemClock.uptimeMillis() - exitAt < 2100 -> finish()
            else -> { exitAt = android.os.SystemClock.uptimeMillis(); note("再按一次返回退出") }
        }
    }
}

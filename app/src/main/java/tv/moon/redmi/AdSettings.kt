package tv.moon.redmi

private val adKeys = listOf("ad-filter", "ad-opening", "ad-middle", "ad-end", "ad-notify")
private val adLabels = listOf("智能广告过滤", "跳过开头广告", "跳过中间广告", "跳过结尾广告", "显示跳过提示")

internal val TvActivity.adOptions: AdOptions
    get() {
        fun on(i: Int) = settings.getBoolean(adKeys[i], true)
        return AdOptions(on(0), on(1), on(2), on(3), on(4))
    }

internal val TvActivity.adModeLabel get() = if (adOptions.enabled) "开启" else "关闭"

internal fun TvActivity.adMenu(
    focus: Int = 0,
    back: () -> Unit,
    changed: (AdOptions) -> Unit = {},
    replay: (() -> Unit)? = null
) {
    val rows = adLabels.mapIndexed { i, label ->
        label + "    " + if (settings.getBoolean(adKeys[i], true)) "开" else "关"
    }.toMutableList()
    if (replay != null) rows.add("回看上次跳过的片段")
    choose("智能广告过滤", rows, focusAt = focus, back = back) { i ->
        if (i == adKeys.size) {
            replay?.invoke()
        } else {
            val key = adKeys[i]
            settings.edit().putBoolean(key, !settings.getBoolean(key, true)).apply()
            changed(adOptions)
            adMenu(i, back, changed, replay)
        }
    }
}

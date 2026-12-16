/*
 * Copyright (c) 2020 Hemanth Savarla.
 *
 * Licensed under the GNU General Public License v3
 *
 * This is free software: you can redistribute it and/or modify it under the
 * terms of the GNU General Public License as published by the Free Software
 * Foundation either version 3 of the License, or (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 */
package code.name.monkey.retromusic.overlay

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.carmode.CarModeStore
import code.name.monkey.retromusic.glide.RetroGlideExtension
import code.name.monkey.retromusic.model.Song
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 播放悬浮窗的根容器。
 *
 * 结构（自上而下，整体做得比较紧凑，车机上不占太多桌面）：
 * 控制条（锁定 / 上一曲 / 播放暂停 / 下一曲 / 循环 / 歌词-封面切换）
 * → 歌名-歌手 → 进度条 → 内容区（歌词 或 封面）。
 *
 * 触摸策略（整块最容易做坏的地方）：
 * - 窗口**不能**设 `FLAG_NOT_TOUCHABLE`，否则按钮点不动；
 * - 又不能整块都响应拖动，否则按钮按下的瞬间窗口就跟着手指跑。
 *   所以按 `ACTION_DOWN` 的落点分流：落在控制条横带上交给按钮，落在下方正文区才变成拖动；
 * - 锁定后完全不拖动，但仍然消费触摸——避免手指划到卡片上时把点击漏给车机桌面。
 */
class PlayerOverlayRootView(context: Context) : LinearLayout(context) {

    interface Callbacks {
        fun onLockClicked()
        fun onPreviousClicked()
        fun onPlayPauseClicked()
        fun onNextClicked()
        fun onModeClicked()

        /** 切换「歌词 / 封面」 */
        fun onContentModeClicked()

        /** @param dx 相对按下点的水平位移（px） */
        fun onDrag(dx: Int, dy: Int)
        fun onDragFinished()

        /** 正文区轻点（未拖动），用于回到 App */
        fun onCardClicked()
    }

    var callbacks: Callbacks? = null

    var dragEnabled: Boolean = true
        set(value) {
            field = value
            lockButton.setImageResource(
                if (value) R.drawable.ic_lock_open else R.drawable.ic_lock
            )
        }

    private val lockButton: ImageButton
    private val previousButton: ImageButton
    private val playButton: ImageButton
    private val nextButton: ImageButton
    private val modeButton: ImageButton
    private val contentButton: ImageButton
    private val titleView: TextView
    private val progressView: PlayerOverlayProgressView
    private val contentHost: FrameLayout
    private val coverPanel: LinearLayout
    private val coverImage: ImageView
    private val coverFallback: TextView
    private val controls: LinearLayout
    val lyricsView: PlayerOverlayLyricsView

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private var downRawX = 0f
    private var downRawY = 0f
    private var dragging = false
    private var touchesControlBar = false

    private var palette: OverlayPalette = OverlayPalette.DARK
    private var showLyrics: Boolean = true

    /** 当前歌曲是否有可显示的非空歌词；false 时内容区退回「专辑封面 + 歌名」 */
    private var lyricsAvailable: Boolean = false
    private var currentSongId: Long = Long.MIN_VALUE

    init {
        orientation = VERTICAL
        // 紧凑布局：横向 10dp、纵向 6/8dp 就够，多出来的留白在桌面上反而碍事
        setPadding(dp(10f), dp(6f), dp(10f), dp(8f))

        controls = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, dp(38f))
        }

        // 上一曲 / 播放暂停 / 下一曲 / 歌词按钮直接复用原车桌面音乐控件的
        // 矢量图标（BigsurSystemUI: icon_previous_enable / icon_play_enable /
        // icon_pause / icon_next_enable / icon_lyric_enable）。
        lockButton = createButton(R.drawable.ic_lock_open)
        previousButton = createButton(R.drawable.ic_widget_previous)
        playButton = createButton(R.drawable.ic_widget_play)
        nextButton = createButton(R.drawable.ic_widget_next)
        modeButton = createButton(R.drawable.ic_repeat)
        contentButton = createButton(R.drawable.ic_widget_lyric)

        // 第一行全部等宽权重，保证 6 个控件中心等距分布（与原车 spread chain 一致）
        controls.addView(lockButton, buttonParams())
        controls.addView(previousButton, buttonParams())
        controls.addView(playButton, buttonParams())
        controls.addView(nextButton, buttonParams())
        controls.addView(modeButton, buttonParams())
        controls.addView(contentButton, buttonParams())

        titleView = TextView(context).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(1f) }
        }

        progressView = PlayerOverlayProgressView(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(4f) }
        }

        lyricsView = PlayerOverlayLyricsView(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }

        coverImage = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(150f),
            ).apply { topMargin = dp(4f) }
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    // 24dp 外圆角减去 10dp 水平内边距，内嵌封面取 14dp 视觉上更贴合原车卡片
                    outline.setRoundRect(0, 0, view.width, view.height, dp(14f).toFloat())
                }
            }
            visibility = GONE
        }

        coverFallback = TextView(context).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6f) }
            visibility = GONE
        }

        // 内容区「专辑封面 + 歌名」面板：没有歌词或用户关闭歌词时显示
        coverPanel = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            )
            addView(coverImage)
            addView(coverFallback)
            visibility = GONE
        }

        contentHost = FrameLayout(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        contentHost.addView(lyricsView)
        contentHost.addView(coverPanel)

        addView(controls)
        addView(titleView)
        addView(progressView)
        addView(contentHost)

        lockButton.setOnClickListener { callbacks?.onLockClicked() }
        previousButton.setOnClickListener { callbacks?.onPreviousClicked() }
        playButton.setOnClickListener { callbacks?.onPlayPauseClicked() }
        nextButton.setOnClickListener { callbacks?.onNextClicked() }
        modeButton.setOnClickListener { callbacks?.onModeClicked() }
        contentButton.setOnClickListener { callbacks?.onContentModeClicked() }
    }

    private fun createButton(iconRes: Int): ImageButton = ImageButton(context).apply {
        setImageResource(iconRes)
        scaleType = ImageView.ScaleType.FIT_CENTER
        setPadding(dp(7f), dp(7f), dp(7f), dp(7f))
        background = resolveSelectableBackground()
    }

    private fun resolveSelectableBackground(): Drawable? {
        val value = TypedValue()
        val resolved = context.theme.resolveAttribute(
            android.R.attr.selectableItemBackgroundBorderless, value, true
        )
        return if (resolved) {
            runCatching { ContextCompat.getDrawable(context, value.resourceId) }.getOrNull()
        } else {
            null
        }
    }

    private fun buttonParams(): LayoutParams = LayoutParams(0, dp(34f), 1f)

    /** 应用配色与尺寸（只在配置变化时调用，不要放进 200ms 的刷新循环） */
    fun applyStyle(config: PlayerOverlayConfig, newPalette: OverlayPalette) {
        palette = newPalette
        showLyrics = config.showLyrics
        applyMetrics()

        // 圆角 24dp 对齐原车桌面媒体插件（item_music_bg_normal 矢量圆角 24dp）
        background = GradientDrawable().apply {
            cornerRadius = dp(24f).toFloat()
            setColor(palette.backgroundWithAlpha(config.bgAlpha))
            if (config.bgAlpha > 0) setStroke(dp(1f), palette.stroke)
        }

        titleView.setTextColor(palette.title)
        coverFallback.setTextColor(palette.title)
        // 用户自定义歌词颜色优先；0 表示使用与原车插件对齐的主题默认色
        val lyricCurrentColor = config.lyricCurrentColor.takeIf { it != 0 } ?: palette.lyricCurrent
        val lyricOtherColor = config.lyricOtherColor.takeIf { it != 0 } ?: palette.lyricOther
        lyricsView.applyStyle(
            lineCount = config.lineCount,
            textSizeSp = config.textSizeSp,
            lineSpacing = config.lineSpacing,
            currentColor = lyricCurrentColor,
            otherColor = lyricOtherColor,
        )
        progressView.applyColors(palette.divider, palette.lyricCurrent)

        val normal = ColorStateList.valueOf(palette.icon)
        listOf(previousButton, playButton, nextButton).forEach { it.imageTintList = normal }

        dragEnabled = !config.locked
        lockButton.imageTintList = ColorStateList.valueOf(
            if (config.locked) palette.iconActive else palette.icon
        )
        applyContentMode()
    }

    /**
     * 按「车机模式」缩放按钮、歌名等控件尺寸。
     *
     * 悬浮窗运行在 Service 里，不经过 [code.name.monkey.retromusic.carmode.CarModeHelper.wrap]
     * 的 density 覆盖，所以这里自己读取车机模式开关与倍率，按比例调整按钮、控制条和歌名字号。
     */
    private fun applyMetrics() {
        val carMode = CarModeStore.isEnabled(context)
        val densityScale = if (carMode) {
            // 车机模式默认倍率（1.3）对应原车插件的实际尺寸；用户调整倍率时按比例变化
            (CarModeStore.uiScale(context) / CarModeStore.DEFAULT_SCALE).coerceIn(0.75f, 1.5f)
        } else {
            1f
        }

        if (carMode) {
            // 原车桌面音乐控件：按钮 48dp（dp_48）、图标 47dp、标题 28sp 粗体
            val s = densityScale
            setPadding(dp(16f * s), dp(10f * s), dp(16f * s), dp(12f * s))

            (controls.layoutParams as? LayoutParams)?.let {
                it.height = dp(PlayerOverlayConfig.ORIGINAL_WIDGET_BUTTON_DP * s)
                controls.layoutParams = it
            }

            val buttonSize = dp(PlayerOverlayConfig.ORIGINAL_WIDGET_BUTTON_DP * s)
            val buttonPadding = dp(0.5f * s)
            listOf(lockButton, previousButton, playButton, nextButton, modeButton, contentButton)
                .forEach { button ->
                    button.setPadding(buttonPadding, buttonPadding, buttonPadding, buttonPadding)
                    val lp = button.layoutParams as? LayoutParams ?: LayoutParams(0, buttonSize, 1f)
                    lp.width = 0
                    lp.weight = 1f
                    lp.height = buttonSize
                    button.layoutParams = lp
                }

            titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f * s)
            titleView.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            (titleView.layoutParams as? LayoutParams)?.let {
                it.topMargin = dp(8f * s)
                titleView.layoutParams = it
            }

            coverFallback.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f * s)
            (coverImage.layoutParams as? LinearLayout.LayoutParams)?.let {
                it.height = dp(180f * s)
                coverImage.layoutParams = it
            }
        } else {
            setPadding(dp(10f), dp(6f), dp(10f), dp(8f))

            (controls.layoutParams as? LayoutParams)?.let {
                it.height = dp(38f)
                controls.layoutParams = it
            }

            val buttonSize = dp(34f)
            val buttonPadding = dp(7f)
            listOf(lockButton, previousButton, playButton, nextButton, modeButton, contentButton)
                .forEach { button ->
                    button.setPadding(buttonPadding, buttonPadding, buttonPadding, buttonPadding)
                    val lp = button.layoutParams as? LayoutParams ?: LayoutParams(0, buttonSize, 1f)
                    lp.width = 0
                    lp.weight = 1f
                    lp.height = buttonSize
                    button.layoutParams = lp
                }

            titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            titleView.setTypeface(Typeface.DEFAULT, Typeface.NORMAL)
            (titleView.layoutParams as? LayoutParams)?.let {
                it.topMargin = dp(2f)
                titleView.layoutParams = it
            }

            coverFallback.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            (coverImage.layoutParams as? LinearLayout.LayoutParams)?.let {
                it.height = dp(150f)
                coverImage.layoutParams = it
            }
        }
    }

    fun setProgress(fraction: Float) {
        progressView.setFraction(fraction)
    }

    fun setTitle(text: CharSequence) {
        if (titleView.text != text) titleView.text = text
    }

    fun setPlayIcon(playing: Boolean) {
        playButton.setImageResource(
            if (playing) R.drawable.ic_widget_pause else R.drawable.ic_widget_play
        )
    }

    /**
     * 循环三态：列表 → 单曲 → 随机。
     * 列表态用中性色，另两种用激活色，方便一眼看出「不是默认的列表循环」。
     */
    /**
     * 循环图标四态：不循环 = `ic_repeat` 常规色，列表 = `ic_repeat` 高亮，
     * 单曲 = `ic_repeat_one` 高亮，随机 = `ic_shuffle` 高亮。
     *
     * 前三档的图标与配色与原生播放页保持一致，随机是悬浮窗多出来的第四档。
     */
    fun setModeIcon(mode: OverlayPlayMode, currentPalette: OverlayPalette = palette) {
        modeButton.setImageResource(
            when (mode) {
                OverlayPlayMode.NONE, OverlayPlayMode.LIST -> R.drawable.ic_repeat
                OverlayPlayMode.ONE -> R.drawable.ic_repeat_one
                OverlayPlayMode.SHUFFLE -> R.drawable.ic_shuffle
            }
        )
        modeButton.imageTintList = ColorStateList.valueOf(
            if (mode == OverlayPlayMode.NONE) currentPalette.icon else currentPalette.iconActive
        )
    }

    // ------------------------------------------------------------ 内容区

    /**
     * 歌词是否可用（当前歌曲存在至少一行非空歌词）。
     *
     * 不可用时内容区不隐藏，改为展示「专辑封面 + 歌名」。
     */
    fun setLyricsAvailable(available: Boolean) {
        if (lyricsAvailable == available) return
        lyricsAvailable = available
        applyContentMode()
    }

    private fun applyContentMode() {
        val showLyricView = showLyrics && lyricsAvailable
        lyricsView.visibility = if (showLyricView) VISIBLE else GONE
        coverPanel.visibility = if (showLyricView) GONE else VISIBLE

        // 切换按钮图标反映用户选择：歌词模式 vs 封面模式
        contentButton.setImageResource(
            if (showLyrics) R.drawable.ic_widget_lyric else R.drawable.ic_album
        )
        contentButton.imageTintList = ColorStateList.valueOf(
            if (showLyrics) palette.iconActive else palette.icon
        )
    }

    /**
     * 加载封面。
     *
     * 封面模式下专辑图与歌名会同时显示；没有封面（或读取失败）时只保留歌名，
     * 不显示默认占位图——占位图在桌面上和桌面壁纸糊在一起，比空白更难看。
     */
    fun setCover(song: Song?) {
        currentSongId = song?.id ?: Long.MIN_VALUE
        val label = if (song == null) "" else buildString {
            append(song.title)
            val artist = song.artistName.trim()
            if (artist.isNotEmpty() && !artist.equals("<unknown>", ignoreCase = true)) {
                append("\n").append(artist)
            }
        }
        coverFallback.text = label
        coverFallback.visibility = if (label.isEmpty()) GONE else VISIBLE

        if (song == null || song.id == -1L) {
            Glide.with(context.applicationContext).clear(coverImage)
            coverImage.visibility = GONE
            return
        }

        // 新歌曲加载期间先隐藏旧图，避免新歌名配旧封面
        coverImage.visibility = INVISIBLE
        Glide.with(context.applicationContext)
            .load(RetroGlideExtension.getSongModel(song))
            .centerCrop()
            .addListener(object : RequestListener<Drawable> {
                override fun onLoadFailed(
                    e: GlideException?,
                    model: Any?,
                    target: Target<Drawable>,
                    isFirstResource: Boolean,
                ): Boolean {
                    coverImage.visibility = GONE
                    return false
                }

                override fun onResourceReady(
                    resource: Drawable,
                    model: Any,
                    target: Target<Drawable>,
                    dataSource: DataSource,
                    isFirstResource: Boolean,
                ): Boolean {
                    coverImage.visibility = VISIBLE
                    return false
                }
            })
            .into(coverImage)
    }

    // ------------------------------------------------------------ 触摸分流

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = ev.rawX
                downRawY = ev.rawY
                dragging = false
                touchesControlBar = isInsideControlBar(ev.y)
                return false
            }

            MotionEvent.ACTION_MOVE -> {
                if (!dragEnabled || touchesControlBar) return false
                if (!dragging && movedBeyondSlop(ev)) {
                    dragging = true
                    return true
                }
                return false
            }
        }
        return false
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (!dragEnabled || touchesControlBar) {
            // 不拖动，但仍消费事件，防止误触穿透到车机桌面
            return true
        }
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = ev.rawX
                downRawY = ev.rawY
                dragging = false
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (!dragging && movedBeyondSlop(ev)) dragging = true
                if (dragging) {
                    callbacks?.onDrag(
                        (ev.rawX - downRawX).roundToInt(),
                        (ev.rawY - downRawY).roundToInt(),
                    )
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                if (dragging) {
                    dragging = false
                    callbacks?.onDragFinished()
                } else if (!movedBeyondSlop(ev)) {
                    callbacks?.onCardClicked()
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    dragging = false
                    callbacks?.onDragFinished()
                }
                return true
            }
        }
        return true
    }

    private fun movedBeyondSlop(ev: MotionEvent): Boolean =
        abs(ev.rawX - downRawX) > touchSlop || abs(ev.rawY - downRawY) > touchSlop

    /**
     * 触点是否落在控制条横带内。
     *
     * 用「横带」而不是「各按钮自己的矩形」：按钮之间有间隙，
     * 间隙里按下若被判成拖动，按钮周围就会有一圈点不动的死区。
     */
    private fun isInsideControlBar(y: Float): Boolean =
        y >= controls.top - dp(2f) && y <= controls.bottom + dp(2f)

    private fun dp(value: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)
            .roundToInt()
}

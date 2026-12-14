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

        lockButton = createButton(R.drawable.ic_lock_open)
        previousButton = createButton(R.drawable.ic_skip_previous)
        playButton = createButton(R.drawable.ic_play_arrow)
        nextButton = createButton(R.drawable.ic_skip_next)
        modeButton = createButton(R.drawable.ic_repeat)
        contentButton = createButton(R.drawable.ic_lyrics)

        controls.addView(lockButton, buttonParams())
        controls.addView(previousButton, buttonParams())
        controls.addView(playButton, buttonParams(grow = true))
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
            setPadding(0, dp(6f), 0, 0)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                dp(150f),
            ).apply { topMargin = dp(4f) }
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(8f).toFloat())
                }
            }
            visibility = GONE
        }

        coverFallback = TextView(context).apply {
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                dp(150f),
            ).apply { topMargin = dp(4f) }
            visibility = GONE
        }

        contentHost = FrameLayout(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        contentHost.addView(lyricsView)
        contentHost.addView(coverImage)
        contentHost.addView(coverFallback)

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

    private fun buttonParams(grow: Boolean = false): LayoutParams = LayoutParams(
        if (grow) 0 else dp(34f),
        dp(34f),
        if (grow) 1f else 0f,
    )

    /** 应用配色与尺寸（只在配置变化时调用，不要放进 200ms 的刷新循环） */
    fun applyStyle(config: PlayerOverlayConfig, newPalette: OverlayPalette) {
        palette = newPalette
        showLyrics = config.showLyrics

        background = GradientDrawable().apply {
            cornerRadius = dp(12f).toFloat()
            setColor(palette.backgroundWithAlpha(config.bgAlpha))
            if (config.bgAlpha > 0) setStroke(dp(1f).toFloat(), palette.stroke)
        }

        titleView.setTextColor(palette.title)
        coverFallback.setTextColor(palette.title)
        lyricsView.applyStyle(
            lineCount = config.lineCount,
            textSizeSp = config.textSizeSp,
            lineSpacing = config.lineSpacing,
            currentColor = palette.lyricCurrent,
            otherColor = palette.lyricOther,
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

    fun setProgress(fraction: Float) {
        progressView.setFraction(fraction)
    }

    fun setTitle(text: CharSequence) {
        if (titleView.text != text) titleView.text = text
    }

    fun setPlayIcon(playing: Boolean) {
        playButton.setImageResource(
            if (playing) R.drawable.ic_pause else R.drawable.ic_play_arrow
        )
    }

    /**
     * 循环三态：列表 → 单曲 → 随机。
     * 列表态用中性色，另两种用激活色，方便一眼看出「不是默认的列表循环」。
     */
    fun setModeIcon(mode: OverlayPlayMode, currentPalette: OverlayPalette = palette) {
        modeButton.setImageResource(
            when (mode) {
                OverlayPlayMode.LIST -> R.drawable.ic_repeat
                OverlayPlayMode.ONE -> R.drawable.ic_repeat_one
                OverlayPlayMode.SHUFFLE -> R.drawable.ic_shuffle
            }
        )
        modeButton.imageTintList = ColorStateList.valueOf(
            if (mode == OverlayPlayMode.LIST) currentPalette.icon else currentPalette.iconActive
        )
    }

    // ------------------------------------------------------------ 内容区

    private fun applyContentMode() {
        lyricsView.visibility = if (showLyrics) VISIBLE else GONE
        if (showLyrics) {
            coverImage.visibility = GONE
            coverFallback.visibility = GONE
        } else {
            // 封面加载成功/失败由 setCover 的 listener 决定谁可见
            if (currentSongId == Long.MIN_VALUE) {
                coverImage.visibility = GONE
                coverFallback.visibility = VISIBLE
            }
        }
        // 切换按钮图标反映「当前显示的是什么」，点一下切到另一种
        contentButton.setImageResource(
            if (showLyrics) R.drawable.ic_lyrics else R.drawable.ic_album
        )
        contentButton.imageTintList = ColorStateList.valueOf(
            if (showLyrics) palette.iconActive else palette.icon
        )
    }

    /**
     * 加载封面。
     *
     * 没有封面（或读取失败）时退回「歌名 - 歌手」，而不是显示一张默认占位图——
     * 占位图在桌面上和桌面壁纸糊在一起，比空白更难看。
     */
    fun setCover(song: Song?) {
        currentSongId = song?.id ?: Long.MIN_VALUE
        coverFallback.text = if (song == null) "" else buildString {
            append(song.title)
            val artist = song.artistName.trim()
            if (artist.isNotEmpty()) append("\n").append(artist)
        }

        if (song == null || song.id == -1L) {
            Glide.with(context.applicationContext).clear(coverImage)
            coverImage.visibility = GONE
            coverFallback.visibility = VISIBLE
            return
        }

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
                    if (showLyrics) return false
                    coverImage.visibility = GONE
                    coverFallback.visibility = VISIBLE
                    return false
                }

                override fun onResourceReady(
                    resource: Drawable,
                    model: Any,
                    target: Target<Drawable>,
                    dataSource: DataSource,
                    isFirstResource: Boolean,
                ): Boolean {
                    if (!showLyrics) {
                        coverFallback.visibility = GONE
                        coverImage.visibility = VISIBLE
                    }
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

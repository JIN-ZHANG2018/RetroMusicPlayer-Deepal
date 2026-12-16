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
package code.name.monkey.retromusic.hud

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.TypedValue
import android.view.View

/**
 * HUD 歌词绘制视图。
 *
 * 设计要点（针对 AR-HUD 投影）：
 * 1. 纯文字 + 描边，不使用阴影/渐变，投影后更锐利；
 * 2. 当前行高亮放大，其余行降低不透明度，形成层次；
 * 3. 支持绘制标定框，方便用户把矩形对齐到 HUD 投影区；
 * 4. 宽度自适应，自动处理超长行的省略。
 */
class HudLyricsView(context: Context) : View(context) {

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        textAlign = Paint.Align.LEFT
    }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        textAlign = Paint.Align.LEFT
    }

    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f
        color = Color.argb(140, 255, 255, 255)
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(12f, 10f), 0f)
    }

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private var config: HudConfig = HudConfig()

    /** 当前应显示的歌词行（已包含当前行后的若干行） */
    private var lines: List<String> = emptyList()

    /** 当前高亮行在 lines 中的下标 */
    private var currentIndex: Int = 0

    fun applyConfig(newConfig: HudConfig) {
        config = newConfig
        textPaint.color = newConfig.textColor
        strokePaint.color = newConfig.strokeColor
        strokePaint.strokeWidth = newConfig.strokeWidth * 2
        bgPaint.color = Color.argb(
            newConfig.bgAlpha,
            Color.red(newConfig.textColor),
            Color.green(newConfig.textColor),
            Color.blue(newConfig.textColor),
        )
        textPaint.textSize = spToPx(newConfig.textSizeSp)
        strokePaint.textSize = spToPx(newConfig.textSizeSp)
        requestLayout()
        invalidate()
    }

    /**
     * @param newLines 需要显示的行（从当前行开始向后取的窗口）
     * @param current 当前行在这批行里的下标，用于高亮
     */
    fun setLines(newLines: List<String>, current: Int) {
        if (lines == newLines && currentIndex == current) return
        lines = newLines
        currentIndex = current
        invalidate()
    }

    fun hasContent(): Boolean =
        lines.any { line -> line.split('\n').any { it.isNotBlank() } }

    /**
     * 渲染缩放系数。
     *
     * 悬浮窗里恒为 1f；设置页的预览画布按屏幕宽度缩小显示时，
     * 需要同步缩小字号，否则预览看起来会比真机「大一圈」，调出来的位置就对不上。
     */
    var renderScale: Float = 1f
        set(value) {
            val safe = if (value > 0f) value else 1f
            if (field != safe) {
                field = safe
                requestLayout()
                invalidate()
            }
        }

    private fun spToPx(sp: Float): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics
    ) * renderScale

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val widthSize = MeasureSpec.getSize(widthMeasureSpec)
        val width = if (config.width > 0) minOf(config.width, widthSize) else widthSize

        val textSize = spToPx(config.textSizeSp)
        val lineHeight = (textSize * config.lineSpacing).toInt()
        val desiredHeight = (lineHeight * config.lineCount.coerceIn(1, 3)).toInt() +
            paddingTop + paddingBottom

        setMeasuredDimension(width, desiredHeight)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val w = width.toFloat()
        val h = height.toFloat()

        if (config.bgAlpha > 0) {
            canvas.drawRoundRect(
                RectF(0f, 0f, w, h), dp(8f), dp(8f), bgPaint
            )
        }

        if (config.showFrame) {
            canvas.drawRoundRect(
                RectF(0.5f, 0.5f, w - 0.5f, h - 0.5f), dp(4f), dp(4f), framePaint
            )
        }

        if (lines.isEmpty()) return

        val textSize = spToPx(config.textSizeSp)
        val lineHeight = textSize * config.lineSpacing
        val fontMetrics = textPaint.fontMetrics
        // 首行基线：让每行文字在自己的行高内垂直居中。
        // 注意这里是 (bottom - top)，不是 (descent + ascent)——后者符号相反，
        // 会让整体下移将近 0.6 行，多行时最后一行直接被视图底部裁掉。
        val firstBaseline = (lineHeight - fontMetrics.bottom + fontMetrics.top) / 2f -
            fontMetrics.top + paddingTop

        for (i in lines.indices) {
            val isCurrent = i == currentIndex
            // 颜色完全按用户设置绘制，不再叠加半透明衰减。
            // 之前其他行统一压到 alpha 130，导致「其他行颜色」设成什么都偏暗，
            // 用户在色板上选了却看不到预期效果。要淡一点请直接选灰色。
            val baseColor = if (isCurrent) config.textColor else config.otherTextColor
            val scale = if (isCurrent) 1f else 0.86f

            textPaint.color = baseColor
            strokePaint.color = config.strokeColor

            val size = textSize * scale
            textPaint.textSize = size
            strokePaint.textSize = size

            val display = ellipsize(lines[i], w - paddingLeft - paddingRight)

            val baseline = firstBaseline + i * lineHeight
            // 非当前行略微下移，视觉上更贴近「当前行居中」
            val x = when (config.alignment) {
                HudConfig.ALIGN_LEFT -> paddingLeft.toFloat()
                HudConfig.ALIGN_RIGHT -> w - paddingRight - textPaint.measureText(display)
                else -> (w - textPaint.measureText(display)) / 2f
            }

            if (config.strokeWidth > 0f) {
                canvas.drawText(display, x, baseline, strokePaint)
            }
            canvas.drawText(display, x, baseline, textPaint)
        }

        // 恢复主字号，避免影响后续测量
        textPaint.textSize = textSize
        strokePaint.textSize = textSize
    }

    private fun ellipsize(text: String, maxWidth: Float): String {
        if (maxWidth <= 0f) return text
        if (textPaint.measureText(text) <= maxWidth) return text
        val ellipsis = "…"
        var end = text.length
        while (end > 0 && textPaint.measureText(text.substring(0, end) + ellipsis) > maxWidth) {
            end--
        }
        return if (end <= 0) "" else text.substring(0, end) + ellipsis
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)
}

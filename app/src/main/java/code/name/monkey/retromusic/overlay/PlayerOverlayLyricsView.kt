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
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.util.TypedValue
import android.view.View
import kotlin.math.roundToInt

/**
 * 悬浮窗里的歌词绘制区。
 *
 * 与 [code.name.monkey.retromusic.hud.HudLyricsView] 的差别：
 * 1. 高度**固定为配置的行数**，不随「当前有几行词」变化。
 *    否则一句长词换到短词时窗口高度会跳，叠在桌面上非常刺眼；
 * 2. 当前行始终出现在**中间槽位**（窗口截取在 Service 里做），这里只管画；
 * 3. 同一时间戳的双语歌词（解析时用 \n 合并）在一个槽位里上下两排显示，
 *    不额外占行，保证行数与用户设置一致。
 */
class PlayerOverlayLyricsView(context: Context) : View(context) {

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        textAlign = Paint.Align.CENTER
    }

    private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        textAlign = Paint.Align.CENTER
    }

    private var lineCount: Int = 3
    private var textSizePx: Float = 0f
    private var lineHeight: Float = 0f

    private var currentColor: Int = 0xFFFFFFFF.toInt()
    private var otherColor: Int = 0x8AFFFFFF.toInt()

    private var lines: List<String> = emptyList()
    private var currentIndex: Int = -1

    private val normalTypeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
    private val currentTypeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)

    fun applyStyle(
        lineCount: Int,
        textSizeSp: Float,
        lineSpacing: Float,
        currentColor: Int,
        otherColor: Int,
    ) {
        val newSize = spToPx(textSizeSp)
        val newHeight = newSize * lineSpacing
        val count = lineCount.coerceAtLeast(1)
        if (this.lineCount == count &&
            this.textSizePx == newSize &&
            this.lineHeight == newHeight &&
            this.currentColor == currentColor &&
            this.otherColor == otherColor
        ) {
            return
        }
        this.lineCount = count
        this.textSizePx = newSize
        this.lineHeight = newHeight
        this.currentColor = currentColor
        this.otherColor = otherColor
        requestLayout()
        invalidate()
    }

    fun setLines(newLines: List<String>, current: Int) {
        if (lines == newLines && currentIndex == current) return
        lines = newLines
        currentIndex = current
        invalidate()
    }

    fun clear() {
        if (lines.isEmpty() && currentIndex == -1) return
        lines = emptyList()
        currentIndex = -1
        invalidate()
    }

    fun hasContent(): Boolean =
        lines.any { line -> line.split('\n').any { it.isNotBlank() } }

    private companion object {
        /** 原车未选中歌词 20sp / 选中歌词 26sp */
        const val OTHER_LINE_RATIO = 20f / 26f
    }

    private fun spToPx(sp: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        // 高度按「配置行数」固定，与当前实际有几行词无关
        val desired = (lineHeight * lineCount).roundToInt() + paddingTop + paddingBottom
        setMeasuredDimension(width, desired)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (lines.isEmpty() || lineHeight <= 0f) return

        val w = width.toFloat()
        for (i in lines.indices) {
            val isCurrent = i == currentIndex
            val slotCenterY = paddingTop + lineHeight * (i + 0.5f)
            val parts = lines[i].split('\n').filter { it.isNotBlank() }
            if (parts.isEmpty()) continue

            if (parts.size == 1) {
                // 对齐原车 LyricView：当前行 lrcTextSize（26sp），其余行
                // lrcUnselectedTextSize（20sp），比例约 0.77
                val size = if (isCurrent) textSizePx else textSizePx * OTHER_LINE_RATIO
                drawSlot(
                    canvas = canvas,
                    text = parts[0],
                    centerY = slotCenterY,
                    maxWidth = w - paddingLeft - paddingRight,
                    size = size,
                    color = if (isCurrent) currentColor else otherColor,
                    bold = isCurrent,
                )
            } else {
                // 双语：原文稍大，译文小一号，两排一起落在同一个槽位里
                val primary = if (isCurrent) textSizePx * 0.86f else textSizePx * 0.86f * OTHER_LINE_RATIO
                val secondary = primary * 0.74f
                val gap = primary * 0.92f
                drawSlot(
                    canvas = canvas,
                    text = parts[0],
                    centerY = slotCenterY - gap / 2f,
                    maxWidth = w - paddingLeft - paddingRight,
                    size = primary,
                    color = if (isCurrent) currentColor else otherColor,
                    bold = isCurrent,
                )
                drawSlot(
                    canvas = canvas,
                    text = parts[1],
                    centerY = slotCenterY + gap / 2f,
                    maxWidth = w - paddingLeft - paddingRight,
                    size = secondary,
                    color = if (isCurrent) currentColor else otherColor,
                    bold = false,
                    alpha = 0.72f,
                )
            }
        }
    }

    private fun drawSlot(
        canvas: Canvas,
        text: String,
        centerY: Float,
        maxWidth: Float,
        size: Float,
        color: Int,
        bold: Boolean,
        alpha: Float = 1f,
    ) {
        val paint = if (size >= textSizePx * 0.9f) textPaint else subPaint
        paint.textSize = size
        paint.typeface = if (bold) currentTypeface else normalTypeface
        paint.color = color
        paint.alpha = (android.graphics.Color.alpha(color) * alpha).roundToInt().coerceIn(0, 255)

        val display = ellipsize(paint, text, maxWidth)
        if (display.isEmpty()) return
        val metrics = paint.fontMetrics
        val baseline = centerY - (metrics.ascent + metrics.descent) / 2f
        canvas.drawText(display, width / 2f, baseline, paint)
    }

    private fun ellipsize(paint: Paint, text: String, maxWidth: Float): String {
        if (maxWidth <= 0f) return ""
        if (paint.measureText(text) <= maxWidth) return text
        val ellipsis = "…"
        val available = maxWidth - paint.measureText(ellipsis)
        if (available <= 0f) return ""
        val count = paint.breakText(text, true, available, null)
        if (count <= 0) return ""
        return text.substring(0, count) + ellipsis
    }
}

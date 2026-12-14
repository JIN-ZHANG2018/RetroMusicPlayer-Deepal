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
import android.graphics.RectF
import android.util.TypedValue
import android.view.View
import kotlin.math.roundToInt

/**
 * 悬浮窗里的细进度条。
 *
 * 用自绘而不是 ProgressBar：车机桌面上这条只有 3dp 高，
 * ProgressBar 自带的动画/indeterminate 逻辑完全用不上，还会带来一次多余的 invalidate。
 */
class PlayerOverlayProgressView(context: Context) : View(context) {

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private var fraction: Float = 0f
    private val barHeight = dp(3f).toFloat()

    fun applyColors(track: Int, bar: Int) {
        if (trackPaint.color == track && barPaint.color == bar) return
        trackPaint.color = track
        barPaint.color = bar
        invalidate()
    }

    /**
     * @param value 0..1
     */
    fun setFraction(value: Float) {
        val safe = value.coerceIn(0f, 1f)
        // 0.5% 以内不重绘：200ms 一次的 tick 大部分时候只动了不到一个像素
        if (kotlin.math.abs(safe - fraction) < 0.005f) return
        fraction = safe
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(
            MeasureSpec.getSize(widthMeasureSpec),
            barHeight.roundToInt() + paddingTop + paddingBottom,
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val r = barHeight / 2f
        val top = (height - barHeight) / 2f
        val bottom = top + barHeight
        val w = width.toFloat()

        canvas.drawRoundRect(RectF(0f, top, w, bottom), r, r, trackPaint)
        val progressWidth = w * fraction
        if (progressWidth > barHeight) {
            canvas.drawRoundRect(RectF(0f, top, progressWidth, bottom), r, r, barPaint)
        }
    }

    private fun dp(value: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)
            .roundToInt()
}

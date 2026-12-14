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
import android.content.SharedPreferences
import androidx.core.content.edit

/**
 * 车机 HUD 歌词的显示配置。
 *
 * 坐标系说明：x / y 为歌词绘制矩形左上角相对于屏幕左上角的像素偏移，
 * width 为绘制宽度（0 表示铺满屏幕宽度）。车机上 HUD 投影区域是固定矩形，
 * 用户把这块矩形对准投影区即可。
 */
data class HudConfig(
    /** 是否启用 HUD 歌词悬浮层 */
    val enabled: Boolean = false,
    /** 距屏幕左边缘的偏移量（px） */
    val x: Int = 0,
    /** 距屏幕上边缘的偏移量（px） */
    val y: Int = 0,
    /** 绘制宽度（px），<= 0 时铺满 */
    val width: Int = 0,
    /** 歌词字号（sp） */
    val textSizeSp: Float = 28f,
    /**
     * 同时显示的行数（1-3）。
     *
     * 1 = 仅当前播放行；
     * 2 = 当前行 + 下一行；
     * 3 = 上一行 + 当前行 + 下一行。
     *
     * 之所以不是「从当前行往后再取 N 行」，是因为提前看到下一行能让人
     * 有余光预判的时间，而同时保留上一行能接住刚唱完的一句，都不是「往下堆」的效果。
     */
    val lineCount: Int = 2,
    /** 行距倍数 */
    val lineSpacing: Float = 1.25f,
    /** 当前播放行的文字颜色 */
    val textColor: Int = 0xFFFFFFFF.toInt(),
    /** 其他行（上下相邻行）的文字颜色；lineCount 为 1 时不生效 */
    val otherTextColor: Int = 0xFFBDBDBD.toInt(),
    /** 描边颜色（提升 HUD 投影可读性） */
    val strokeColor: Int = 0xFF000000.toInt(),
    /** 描边宽度（px） */
    val strokeWidth: Float = 3f,
    /** 背景不透明度 0-255 */
    val bgAlpha: Int = 0,
    /** 对齐方式：0 左 1 居中 2 右 */
    val alignment: Int = 1,
    /** 是否绘制定位标定框，方便对准 HUD 投影区域 */
    val showFrame: Boolean = false,
) {
    companion object {
        const val ALIGN_LEFT = 0
        const val ALIGN_CENTER = 1
        const val ALIGN_RIGHT = 2
    }
}

/**
 * HUD 配置的持久化。
 */
object HudConfigStore {

    private const val PREF_NAME = "hud_lyrics_config"

    private const val KEY_ENABLED = "enabled"
    private const val KEY_X = "x"
    private const val KEY_Y = "y"
    private const val KEY_WIDTH = "width"
    private const val KEY_TEXT_SIZE = "text_size"
    private const val KEY_LINE_COUNT = "line_count"
    private const val KEY_LINE_SPACING = "line_spacing"
    private const val KEY_TEXT_COLOR = "text_color"
    private const val KEY_OTHER_TEXT_COLOR = "other_text_color"
    private const val KEY_STROKE_COLOR = "stroke_color"
    private const val KEY_STROKE_WIDTH = "stroke_width"
    private const val KEY_BG_ALPHA = "bg_alpha"
    private const val KEY_ALIGNMENT = "alignment"
    private const val KEY_SHOW_FRAME = "show_frame"

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun load(context: Context): HudConfig {
        val p = prefs(context)
        val def = HudConfig()
        return HudConfig(
            enabled = p.getBoolean(KEY_ENABLED, def.enabled),
            x = p.getInt(KEY_X, def.x),
            y = p.getInt(KEY_Y, def.y),
            width = p.getInt(KEY_WIDTH, def.width),
            textSizeSp = p.getFloat(KEY_TEXT_SIZE, def.textSizeSp),
            lineCount = p.getInt(KEY_LINE_COUNT, def.lineCount).coerceIn(1, 3),
            lineSpacing = p.getFloat(KEY_LINE_SPACING, def.lineSpacing),
            textColor = p.getInt(KEY_TEXT_COLOR, def.textColor),
            otherTextColor = p.getInt(KEY_OTHER_TEXT_COLOR, def.otherTextColor),
            strokeColor = p.getInt(KEY_STROKE_COLOR, def.strokeColor),
            strokeWidth = p.getFloat(KEY_STROKE_WIDTH, def.strokeWidth),
            bgAlpha = p.getInt(KEY_BG_ALPHA, def.bgAlpha),
            alignment = p.getInt(KEY_ALIGNMENT, def.alignment),
            showFrame = p.getBoolean(KEY_SHOW_FRAME, def.showFrame),
        )
    }

    fun save(context: Context, config: HudConfig) {
        prefs(context).edit {
            putBoolean(KEY_ENABLED, config.enabled)
            putInt(KEY_X, config.x)
            putInt(KEY_Y, config.y)
            putInt(KEY_WIDTH, config.width)
            putFloat(KEY_TEXT_SIZE, config.textSizeSp)
            putInt(KEY_LINE_COUNT, config.lineCount)
            putFloat(KEY_LINE_SPACING, config.lineSpacing)
            putInt(KEY_TEXT_COLOR, config.textColor)
            putInt(KEY_OTHER_TEXT_COLOR, config.otherTextColor)
            putInt(KEY_STROKE_COLOR, config.strokeColor)
            putFloat(KEY_STROKE_WIDTH, config.strokeWidth)
            putInt(KEY_BG_ALPHA, config.bgAlpha)
            putInt(KEY_ALIGNMENT, config.alignment)
            putBoolean(KEY_SHOW_FRAME, config.showFrame)
        }
    }

    /** 供悬浮层服务监听配置变化 */
    fun registerListener(context: Context, listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs(context).registerOnSharedPreferenceChangeListener(listener)
    }

    fun unregisterListener(
        context: Context,
        listener: SharedPreferences.OnSharedPreferenceChangeListener,
    ) {
        prefs(context).unregisterOnSharedPreferenceChangeListener(listener)
    }
}

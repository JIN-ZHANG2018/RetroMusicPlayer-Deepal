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
import android.content.SharedPreferences
import androidx.core.content.edit

/**
 * 车机中控屏上的「播放控制悬浮窗」配置。
 *
 * 与 [code.name.monkey.retromusic.hud.HudConfig] 的区别：
 * - HudConfig 负责**投影到 AR-HUD 的纯文字**（不可触摸、无控件、描边可读性优先）；
 * - 本配置负责**中控屏上可操作的播放卡片**（有按钮、可拖动、有背景）。
 * 两者互相独立，可以同时开启。
 *
 * 坐标单位是像素，相对屏幕左上角。
 */
data class PlayerOverlayConfig(
    /** 是否启用播放悬浮窗 */
    val enabled: Boolean = false,
    /** 窗口左上角的 x 偏移（px） */
    val x: Int = 0,
    /** 窗口左上角的 y 偏移（px） */
    val y: Int = 0,
    /**
     * 窗口宽度（px）。
     *
     * 0 表示「按屏幕宽度的 [AUTO_WIDTH_RATIO] 自动取值」。
     * 这里刻意不支持 MATCH_PARENT：悬浮窗是触摸窗口，宽度铺满会导致
     * 整条横带上的桌面点击全部被吃掉，看着透明其实点不动。
     */
    val widthPx: Int = 0,
    /** 歌词行数（1-[MAX_LINES]），高度随行数变化 */
    val lineCount: Int = 3,
    /**
     * 是否对齐原车桌面音乐控件的宽度。
     *
     * 原车 `mega_slice_music_width = @dimen/dp_580`，开启后窗口宽度固定为 580dp
     * （不超过屏幕宽度），[widthPx] 不再生效；关闭后回到自定义/自动宽度。
     */
    val alignWidgetWidth: Boolean = true,
    /**
     * 歌词字号（sp）。
     *
     * 默认 26sp 对齐原车桌面音乐插件 `layout_media_widget` 里 LyricView 的
     * `lrcTextSize`（当前行 26sp、其余行 20sp）。用户可以在设置页单独调整。
     */
    val textSizeSp: Float = ORIGINAL_WIDGET_LYRIC_TEXT_SIZE,
    /** 行距倍数 */
    val lineSpacing: Float = 1.32f,
    /** true = 深色背景 + 浅色字；false = 浅色背景 + 深色字 */
    val darkTheme: Boolean = true,
    /**
     * 是否跟随系统（车机）的昼夜模式自动切换深浅色。
     *
     * 原车桌面/媒体插件就是靠 Android 的 `uiMode` 自动切：系统切 night 时
     * 资源自动换成 `values-night` 那一套。默认开启，和原车保持一致。
     */
    val followSystemTheme: Boolean = true,
    /** 卡片背景不透明度（0-255），0 表示完全透明（只留文字控件） */
    val bgAlpha: Int = 210,
    /**
     * 当前行歌词颜色（ARGB）。0 表示使用主题默认色，与原车 `color_lyric_high`
     * 保持一致：浅色 #FF000000 / 深色 #FFFFFFFF。
     */
    val lyricCurrentColor: Int = 0,
    /**
     * 其他歌词行颜色（ARGB）。0 表示使用主题默认色，与原车 `color/text_disable`
     * （`main_disable`）保持一致：浅色 #4D00031F / 深色 #4DFFFFFF。
     */
    val lyricOtherColor: Int = 0,
    /** 是否锁定位置（锁定后按钮仍可点，只是不能拖动） */
    val locked: Boolean = false,
    /**
     * 内容区显示什么。
     *
     * true = 滚动歌词；false = 专辑封面（没有封面时退回「歌名 - 歌手」）。
     * 由卡片第一行最右侧的按钮切换，用户的选择会记住。
     */
    val showLyrics: Boolean = true,
) {
    companion object {
        const val MIN_LINES = 1
        const val MAX_LINES = 7
        const val MIN_WIDTH_DP = 260
        const val MIN_TEXT_SIZE = 12f
        const val MAX_TEXT_SIZE = 44f
        const val AUTO_WIDTH_RATIO = 0.62f
        /** 原车桌面音乐控件宽度（dimen/mega_slice_music_width = dp_580） */
        const val ORIGINAL_WIDGET_WIDTH_DP = 580
        /** 原车桌面音乐控件当前行歌词字号（dimen/sp_26） */
        const val ORIGINAL_WIDGET_LYRIC_TEXT_SIZE = 26f
        /** 原车桌面音乐控件非当前行歌词字号（dimen/sp_20） */
        const val ORIGINAL_WIDGET_LYRIC_OTHER_SIZE = 20f
        /** 原车桌面音乐控件按钮边长（dimen/dp_48） */
        const val ORIGINAL_WIDGET_BUTTON_DP = 48
    }
}

/**
 * 播放悬浮窗配置的持久化。
 */
object PlayerOverlayConfigStore {

    private const val PREF_NAME = "player_overlay_config"

    const val KEY_ENABLED = "enabled"
    const val KEY_X = "x"
    const val KEY_Y = "y"
    const val KEY_WIDTH = "width"
    const val KEY_ALIGN_WIDGET_WIDTH = "align_widget_width"
    const val KEY_LINE_COUNT = "line_count"
    const val KEY_TEXT_SIZE = "text_size"
    const val KEY_LINE_SPACING = "line_spacing"
    const val KEY_DARK_THEME = "dark_theme"
    const val KEY_FOLLOW_SYSTEM_THEME = "follow_system_theme"
    const val KEY_BG_ALPHA = "bg_alpha"
    const val KEY_LYRIC_CURRENT_COLOR = "lyric_current_color"
    const val KEY_LYRIC_OTHER_COLOR = "lyric_other_color"
    const val KEY_LOCKED = "locked"
    const val KEY_SHOW_LYRICS = "show_lyrics"
    private const val KEY_DEFAULTS_V2 = "defaults_v2"

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun load(context: Context): PlayerOverlayConfig {
        val p = prefs(context)
        val def = PlayerOverlayConfig()

        // 旧版本默认字号是 22sp；升级后一次性迁移到原车插件的 26sp，
        // 之后用户手动改过的值照常保留。
        var textSize = p.getFloat(KEY_TEXT_SIZE, def.textSizeSp)
        if (!p.getBoolean(KEY_DEFAULTS_V2, false)) {
            if (textSize == 22f) textSize = PlayerOverlayConfig.ORIGINAL_WIDGET_LYRIC_TEXT_SIZE
            p.edit {
                putBoolean(KEY_DEFAULTS_V2, true)
                putFloat(KEY_TEXT_SIZE, textSize)
            }
        }

        return PlayerOverlayConfig(
            enabled = p.getBoolean(KEY_ENABLED, def.enabled),
            x = p.getInt(KEY_X, def.x),
            y = p.getInt(KEY_Y, def.y),
            widthPx = p.getInt(KEY_WIDTH, def.widthPx),
            alignWidgetWidth = p.getBoolean(KEY_ALIGN_WIDGET_WIDTH, def.alignWidgetWidth),
            lineCount = p.getInt(KEY_LINE_COUNT, def.lineCount)
                .coerceIn(PlayerOverlayConfig.MIN_LINES, PlayerOverlayConfig.MAX_LINES),
            textSizeSp = textSize.coerceIn(
                PlayerOverlayConfig.MIN_TEXT_SIZE,
                PlayerOverlayConfig.MAX_TEXT_SIZE,
            ),
            lineSpacing = p.getFloat(KEY_LINE_SPACING, def.lineSpacing),
            darkTheme = p.getBoolean(KEY_DARK_THEME, def.darkTheme),
            followSystemTheme = p.getBoolean(KEY_FOLLOW_SYSTEM_THEME, def.followSystemTheme),
            bgAlpha = p.getInt(KEY_BG_ALPHA, def.bgAlpha).coerceIn(0, 255),
            lyricCurrentColor = p.getInt(KEY_LYRIC_CURRENT_COLOR, def.lyricCurrentColor),
            lyricOtherColor = p.getInt(KEY_LYRIC_OTHER_COLOR, def.lyricOtherColor),
            locked = p.getBoolean(KEY_LOCKED, def.locked),
            showLyrics = p.getBoolean(KEY_SHOW_LYRICS, def.showLyrics),
        )
    }

    fun save(context: Context, config: PlayerOverlayConfig) {
        prefs(context).edit {
            putBoolean(KEY_ENABLED, config.enabled)
            putInt(KEY_X, config.x)
            putInt(KEY_Y, config.y)
            putInt(KEY_WIDTH, config.widthPx)
            putBoolean(KEY_ALIGN_WIDGET_WIDTH, config.alignWidgetWidth)
            putInt(KEY_LINE_COUNT, config.lineCount)
            putFloat(KEY_TEXT_SIZE, config.textSizeSp)
            putFloat(KEY_LINE_SPACING, config.lineSpacing)
            putBoolean(KEY_DARK_THEME, config.darkTheme)
            putBoolean(KEY_FOLLOW_SYSTEM_THEME, config.followSystemTheme)
            putInt(KEY_BG_ALPHA, config.bgAlpha)
            putInt(KEY_LYRIC_CURRENT_COLOR, config.lyricCurrentColor)
            putInt(KEY_LYRIC_OTHER_COLOR, config.lyricOtherColor)
            putBoolean(KEY_LOCKED, config.locked)
            putBoolean(KEY_SHOW_LYRICS, config.showLyrics)
            putBoolean(KEY_DEFAULTS_V2, true)
        }
    }

    /**
     * 只更新位置。
     *
     * 拖动结束时每帧都走 [save] 会把十几个 key 全写一遍，进而让服务端的
     * SharedPreferences 监听触发一次完整的 applyConfig（重建窗口）。
     * 位置单独写、且服务端监听会忽略这两个 key，避免「松手瞬间窗口跳一下」。
     */
    fun savePosition(context: Context, x: Int, y: Int) {
        prefs(context).edit {
            putInt(KEY_X, x)
            putInt(KEY_Y, y)
        }
    }

    fun registerListener(
        context: Context,
        listener: SharedPreferences.OnSharedPreferenceChangeListener,
    ) {
        prefs(context).registerOnSharedPreferenceChangeListener(listener)
    }

    fun unregisterListener(
        context: Context,
        listener: SharedPreferences.OnSharedPreferenceChangeListener,
    ) {
        prefs(context).unregisterOnSharedPreferenceChangeListener(listener)
    }
}

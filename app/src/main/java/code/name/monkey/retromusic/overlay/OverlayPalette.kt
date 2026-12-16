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

import android.graphics.Color

/**
 * 悬浮窗配色。
 *
 * 两套颜色取自原车媒体中心（BigsurMediaCenter）的白天 / 夜间色板：
 * - 背景：`bg_color` 浅 `#FFFFFFFF` / 夜 `#FF2F3133`
 * - 主文字：`color/main` 浅 `#FF00031F` / 夜 `#FFFFFFFF`
 * - 歌词高亮/普通：`color_lyric_high` 浅 `#FF000000` / 夜 `#FFFFFFFF`，
 *   `text_disable`（`main_disable`）浅 `#4D00031F` / 夜 `#4DFFFFFF`
 * - 按钮选中态：`btn_selected` 浅 `#FF036CFF` / 夜 `#FFECFF4A`
 *
 * 是否用深色由 [PlayerOverlayConfig.followSystemTheme] 决定：
 * 跟随系统时与原车插件一样，走 Android 的 `uiMode`（夜里系统会切到 night 配置）。
 */
data class OverlayPalette(
    /** 卡片背景色（不含透明度） */
    val background: Int,
    /** 卡片描边 */
    val stroke: Int,
    /** 歌名 */
    val title: Int,
    /** 歌手 */
    val subtitle: Int,
    /** 当前歌词行 */
    val lyricCurrent: Int,
    /** 非当前歌词行 */
    val lyricOther: Int,
    /** 图标未激活 */
    val icon: Int,
    /** 图标激活（循环模式、锁定态） */
    val iconActive: Int,
    /** 控制条与歌词之间的分隔线 */
    val divider: Int,
) {
    companion object {

        val DARK = OverlayPalette(
            background = 0xFF2F3133.toInt(),
            stroke = 0x33FFFFFF,
            title = 0xFFFFFFFF.toInt(),
            subtitle = 0xB3FFFFFF.toInt(),
            // 原车 widget LyricView：lrcHighLightColor=color_lyric_high(#FFF)，
            // lrcNormalColor=text_disable(#4DFFFFFF)
            lyricCurrent = 0xFFFFFFFF.toInt(),
            lyricOther = 0x4DFFFFFF,
            // 原车控制按钮图标 primary_text_color(#FFF)
            icon = 0xFFFFFFFF.toInt(),
            // 原车选中态 icon_lyric_selected 使用 btn_selected(#ECFF4A)
            iconActive = 0xFFECFF4A.toInt(),
            divider = 0x1FFFFFFF,
        )

        val LIGHT = OverlayPalette(
            background = 0xFFFFFFFF.toInt(),
            stroke = 0x1F00031F,
            title = 0xFF00031F.toInt(),
            subtitle = 0x9900031F.toInt(),
            // color_lyric_high 浅色 #FF000000；text_disable = main_disable #4D00031F
            lyricCurrent = 0xFF000000.toInt(),
            lyricOther = 0x4D00031F,
            // primary_text_color 浅色 #FF000000
            icon = 0xFF000000.toInt(),
            // btn_selected 浅色 #FF036CFF
            iconActive = 0xFF036CFF.toInt(),
            divider = 0x1400031F,
        )

        fun of(dark: Boolean): OverlayPalette = if (dark) DARK else LIGHT
    }
}

/**
 * 按配置里的不透明度把背景色合成为实际绘制色。
 */
fun OverlayPalette.backgroundWithAlpha(alpha: Int): Int = Color.argb(
    alpha.coerceIn(0, 255),
    Color.red(background),
    Color.green(background),
    Color.blue(background),
)

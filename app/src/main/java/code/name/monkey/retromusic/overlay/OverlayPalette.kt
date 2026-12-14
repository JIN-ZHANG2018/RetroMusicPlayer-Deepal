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
 * 只做「浅色 / 深色」两套，不跟随 App 主题：
 * 悬浮窗是浮在**车机桌面**上的，背景可能是浅色地图也可能是深色壁纸，
 * 跟着 App 主题走反而会出现「深色 App 在浅色桌面上糊成一片」。
 * 用户按当时桌面的明暗自己选一套即可。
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
            background = 0xFF111417.toInt(),
            stroke = 0x33FFFFFF,
            title = 0xFFF5F5F5.toInt(),
            subtitle = 0xB3FFFFFF.toInt(),
            lyricCurrent = 0xFFFFD166.toInt(),
            lyricOther = 0x8AFFFFFF.toInt(),
            icon = 0xE6FFFFFF.toInt(),
            iconActive = 0xFFFFD166.toInt(),
            divider = 0x1FFFFFFF,
        )

        val LIGHT = OverlayPalette(
            background = 0xFFF7F8FA.toInt(),
            stroke = 0x1F000000,
            title = 0xFF1A1C1E.toInt(),
            subtitle = 0x991A1C1E.toInt(),
            lyricCurrent = 0xFF1565C0.toInt(),
            lyricOther = 0x991A1C1E.toInt(),
            icon = 0xDE1A1C1E.toInt(),
            iconActive = 0xFF1565C0.toInt(),
            divider = 0x1A000000,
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

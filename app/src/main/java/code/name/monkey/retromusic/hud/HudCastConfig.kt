/*
 * Copyright (c) 2020 Hemanth Savarla.
 *
 * Licensed under the GNU General Public License v3
 *
 * This is free software: you can redistribute it and/or modify it under the terms
 * of the GNU General Public License as published by the Free Software Foundation
 * either version 3 of the License, or (at your option) any later version.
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
 * 「HUD 歌词」总开关。
 *
 * 与 [HudConfigStore] 是两套完全独立的机制，不要混淆：
 * - [HudConfigStore]：在本机中控屏上画一个悬浮窗，位置/字号/颜色全部可调，但**进不了 HUD**；
 * - [HudCastConfigStore]：把歌词交给车机，由车机自己的 HUD 服务投影到挡风玻璃，样式完全由车机决定。
 *
 * 这里只剩一个开关，是因为实现方式已经定了：**直连 HUD 域的私有 TCP**。
 * 早期试过的两条路（复用歌名字段、整段 LRC 写进候选 key）在深蓝 OS 4.0 上实测都没有反应，
 * 因为车机 HUD 根本不读 MediaSession 的元数据——相关代码已整体删除，不留可切换的死路。
 */
object HudCastConfigStore {

    private const val PREF_NAME = "hud_cast_config"
    private const val KEY_ENABLED = "enabled"

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit { putBoolean(KEY_ENABLED, enabled) }
    }
}

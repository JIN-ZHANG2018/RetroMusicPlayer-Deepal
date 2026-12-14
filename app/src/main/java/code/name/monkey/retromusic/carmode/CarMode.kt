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
package code.name.monkey.retromusic.carmode

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.content.res.Resources
import androidx.core.content.edit
import kotlin.math.roundToInt

/**
 * 车机模式配置的持久化。
 *
 * 独立一份 SharedPreferences，因为它在 `Activity.attachBaseContext()` 里就要被读取，
 * 此时 Koin / PreferenceUtil 可能还没就绪，直接读裸 prefs 最安全。
 */
object CarModeStore {

    private const val PREF_NAME = "car_mode_config"

    private const val KEY_ENABLED = "enabled"
    private const val KEY_SCALE = "ui_scale"
    private const val KEY_PROMPT_ANSWERED = "prompt_answered"

    /** 默认缩放：1.3 倍在多数车机大屏上按钮尺寸比较合适，又不至于一屏只放得下两行 */
    const val DEFAULT_SCALE = 1.3f
    const val MIN_SCALE = 1.0f
    const val MAX_SCALE = 1.8f

    private fun prefs(context: Context) = context.applicationContext
        .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun isEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit { putBoolean(KEY_ENABLED, enabled) }
    }

    fun uiScale(context: Context): Float =
        prefs(context).getFloat(KEY_SCALE, DEFAULT_SCALE).coerceIn(MIN_SCALE, MAX_SCALE)

    fun setUiScale(context: Context, scale: Float) {
        prefs(context).edit { putFloat(KEY_SCALE, scale.coerceIn(MIN_SCALE, MAX_SCALE)) }
    }

    /** 是否已经问过用户「要不要开启车机模式」，避免每次启动都弹一次 */
    fun isPromptAnswered(context: Context): Boolean =
        prefs(context).getBoolean(KEY_PROMPT_ANSWERED, false)

    fun setPromptAnswered(context: Context) {
        prefs(context).edit { putBoolean(KEY_PROMPT_ANSWERED, true) }
    }
}

object CarModeHelper {

    /**
     * 判断当前是否运行在车机环境。
     *
     * 先看 UiModeManager 的当前模式（厂家定制 ROM 一般会把车机设成 UI_MODE_TYPE_CAR），
     * 再退回检查 Automotive 系统特性，两者取或，覆盖得更全。
     */
    fun isCarEnvironment(context: Context): Boolean {
        val uiMode = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
        if (uiMode != null && uiMode.currentModeType == Configuration.UI_MODE_TYPE_CAR) {
            return true
        }
        return context.packageManager.hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE)
    }

    /**
     * 按车机模式缩放包装 Context。
     *
     * 实现方式是覆盖 `densityDpi`，而不是给每个布局写大尺寸版本：
     * 所有 dp / sp 会等比放大，而布局逻辑（权重、约束、边距关系）完全不变，
     * 所以不会出现遮挡、错位、文字溢出这类重排问题。
     *
     * 悬浮窗（HudOverlayService）用的是 Service 自己的 Context，不受这里影响，
     * HUD 上的歌词尺寸仍由「车机 HUD 歌词适配」里的字号独立控制。
     */
    fun wrap(base: Context): Context {
        if (!CarModeStore.isEnabled(base)) return base

        val scale = CarModeStore.uiScale(base)
        if (scale <= 1.001f) return base

        return try {
            val config = Configuration(base.resources.configuration)
            val currentDpi = config.densityDpi
            if (currentDpi <= 0) return base

            // 防止被重复包装时累积放大：一旦已经大于系统默认密度就认为已经缩放过了
            val systemDpi = Resources.getSystem().displayMetrics.densityDpi
            if (systemDpi > 0 && currentDpi > systemDpi + 1) return base

            config.densityDpi = (currentDpi * scale).roundToInt()
            base.createConfigurationContext(config)
        } catch (t: Throwable) {
            base
        }
    }
}

/*
 * Copyright (c) 2020 Hemanth Savarla.
 *
 * Licensed under the GNU General Public License v3
 *
 * This is free software: you can redistribute it and/or modify it under the
 * terms of the GNU General Public License as published by the Free Software
 * Foundation, either version 3 of the License, or (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 */
package code.name.monkey.retromusic.service

/**
 * 导航播报时「压低到多少音量」的决策。
 *
 * 抽成纯函数是为了能单测：范围钳制的意义在于两头都防——
 * 压到 0 附近等于把音乐停了（和暂停没区别，还听不到恢复）、
 * 压到 0.6 以上又几乎等于没压，用户会以为设置没生效。
 */
internal object PlaybackDuck {

    /** 允许压低的下限：再低就基本听不见了 */
    const val MIN_LEVEL = 0.1f

    /** 允许压低的上限：再高就等于没压 */
    const val MAX_LEVEL = 0.6f

    /** 默认压低到正常音量的 30% */
    const val DEFAULT_LEVEL = 0.3f

    /** 关闭「导航压低」时退回旧行为（CAN_DUCK 的固定值） */
    const val LEGACY_DUCK = 0.2f

    /**
     * @param duckOnNavigation 用户是否打开了「导航播报时压低音量」
     * @param configured 用户拖出来的比例
     */
    fun targetVolume(duckOnNavigation: Boolean, configured: Float): Float =
        if (duckOnNavigation) configured.coerceIn(MIN_LEVEL, MAX_LEVEL) else LEGACY_DUCK
}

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

import code.name.monkey.retromusic.service.MusicService

/**
 * 悬浮窗循环按钮的四态。
 *
 * RetroMusic 内部是 `repeatMode × shuffleMode` 两个独立变量，原生播放页用两个按钮分别控制。
 * 车机上悬浮窗只有一个按钮位，所以把「随机」也收进来做第四档：
 *
 * 不循环 → 列表循环 → 单曲循环 → 随机播放 → 回到不循环
 *
 * 前三档与原生 `cycleRepeatMode()` 完全一致，随机只是追加在末尾，
 * 因此两边不会出现「同一个状态显示成两种图标」的错位。
 */
enum class OverlayPlayMode {
    /** 不循环：播完最后一首就停 */
    NONE,

    /** 列表循环：整张队列播完再从头来 */
    LIST,

    /** 单曲循环：一直重复当前这首 */
    ONE,

    /** 随机播放：打乱队列顺序（repeat 仍保持列表，避免播到最后一首就停） */
    SHUFFLE;

    fun next(): OverlayPlayMode = when (this) {
        NONE -> LIST
        LIST -> ONE
        ONE -> SHUFFLE
        SHUFFLE -> NONE
    }

    companion object {

        /**
         * 从播放器当前状态反推显示态。
         *
         * 优先级：随机 > 单曲 > 列表 > 不循环。
         * 随机和单曲在系统里能同时成立，但按钮只能显示一个图标，
         * 随机更能描述「下一首去哪」，所以优先显示随机。
         */
        fun from(shuffleOn: Boolean, repeatMode: Int): OverlayPlayMode = when {
            shuffleOn -> SHUFFLE
            repeatMode == MusicService.REPEAT_MODE_THIS -> ONE
            repeatMode == MusicService.REPEAT_MODE_ALL -> LIST
            else -> NONE
        }
    }
}

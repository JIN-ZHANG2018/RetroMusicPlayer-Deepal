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

/**
 * 悬浮窗上那个循环按钮的三态。
 *
 * RetroMusic 内部其实是「repeatMode × shuffleMode」两个独立变量，
 * 组合起来有五六种状态。车机上点一次按钮切六次没人受得了，
 * 所以这里收敛成用户真正会用的三种，按钮点一次轮换一个。
 */
enum class OverlayPlayMode {
    /** 列表循环：整张队列播完再从头来 */
    LIST,

    /** 单曲循环：一直重复当前这首 */
    ONE,

    /** 随机播放：打乱队列顺序 */
    SHUFFLE;

    fun next(): OverlayPlayMode = when (this) {
        LIST -> ONE
        ONE -> SHUFFLE
        SHUFFLE -> LIST
    }

    companion object {

        /**
         * 从播放器当前状态反推一个「最接近」的显示态。
         *
         * 优先级：随机 > 单曲 > 列表。随机和单曲在系统里可以同时成立，
         * 但按钮只能显示一个图标，此时随机更能描述「下一首去哪」，
         * 所以优先显示随机。
         */
        fun from(shuffleOn: Boolean, repeatMode: Int): OverlayPlayMode = when {
            shuffleOn -> SHUFFLE
            repeatMode == 2 -> ONE // MusicService.REPEAT_MODE_THIS
            else -> LIST
        }
    }
}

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

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 导航播报压低音量的取值规则。
 *
 * 重点是边界：压得太狠听不见、压得太轻等于没压，两种都等于这个开关白做。
 */
class PlaybackDuckTest {

    @Test
    fun `uses the configured level when enabled`() {
        assertEquals(0.35f, PlaybackDuck.targetVolume(true, 0.35f), 0.0001f)
    }

    @Test
    fun `clamps a too quiet level up to the minimum`() {
        // 用户把滑杆拖到最低也不会真的到 0：到 0 就是静音，和暂停没区别
        assertEquals(PlaybackDuck.MIN_LEVEL, PlaybackDuck.targetVolume(true, 0.01f), 0.0001f)
    }

    @Test
    fun `clamps a too loud level down to the maximum`() {
        assertEquals(PlaybackDuck.MAX_LEVEL, PlaybackDuck.targetVolume(true, 1f), 0.0001f)
    }

    @Test
    fun `falls back to the legacy duck value when disabled`() {
        // 关掉开关时保持改动前的行为（CAN_DUCK 固定 0.2），不要悄悄变成新数值
        assertEquals(
            PlaybackDuck.LEGACY_DUCK,
            PlaybackDuck.targetVolume(false, 0.3f),
            0.0001f
        )
    }
}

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
package code.name.monkey.retromusic.views

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 底部留白规则。
 *
 * 这些像素值对应的是「媒体中心那套底部浮层」，单位是 px 只是为了不受 density 影响：
 * 规则本身是线性的，乘不乘 density 结论一样。
 */
class BottomOverlayPadderTest {

    private val gap = 40
    private val minimum = 48
    private val fallback = 200

    @Test
    fun `overlay measured on a phone keeps the bar clear`() {
        // 手机：迷你播放条 56dp ≈ 112px（density 2），inset 24px → 量到 136px
        assertEquals(176, bottomPaddingPx(136, gap, minimum, fallback))
    }

    @Test
    fun `a tall car bar pushes the content further up than a phone would`() {
        // 车机：inset 大，实测常见 240px 以上——原来写死的 200px 就会差一截
        val pad = bottomPaddingPx(264, gap, minimum, fallback)
        assertEquals(304, pad)
        assert(pad > 264) { "留白必须大于遮挡高度，否则最后一个按钮仍会被盖住" }
    }

    @Test
    fun `nothing overlaps only keeps a small breathing space`() {
        // 队列为空时播放条是收起的，量到 0
        assertEquals(minimum, bottomPaddingPx(0, gap, minimum, fallback))
    }

    @Test
    fun `unmeasurable layout keeps the conservative padding instead of shrinking`() {
        // 这是最关键的一条：量不到时绝不能缩小，否则按钮会在布局未就绪的瞬间
        // 掉回播放条底下，而且只在真机上偶发
        assertEquals(fallback, bottomPaddingPx(-1, gap, minimum, fallback))
    }
}

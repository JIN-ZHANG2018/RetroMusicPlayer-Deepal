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

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 歌词缓存的状态机。
 *
 * 这一组用例盯着一个具体的事故：**队列放完停住、再重新开始播放后 HUD 不再出词**。
 * 根因是「歌词加载」当时只挂在媒体会话的元数据构建里，而同一首歌的元数据
 * 不会重建第二次，于是重播时永远等不到那次加载，TCP 一直连着却一个歌词帧都没有。
 *
 * 修法是把加载挪到每次轮询自检（见 MusicService.tickHudCast），
 * 而它依赖下面这几条缓存语义成立——所以单独锁死。
 */
class LyricCastCacheTest {

    private val lrc = """
        [00:01.00]第一句
        [00:05.00]第二句
        [00:09.00]第三句
    """.trimIndent()

    @After
    fun tearDown() {
        LyricCastCache.clock = System::currentTimeMillis
        LyricCastCache.reset()
    }

    @Test
    fun `lines are unavailable until the background load finishes`() {
        LyricCastCache.beginLoad(7L)

        // 正在读：这时候既不能当成「没有歌词」去发空帧，也不能拿到旧数据
        assertNull(LyricCastCache.linePairAt(7L, 1_000))
        assertNull(LyricCastCache.rawFor(7L))
        assertFalse(LyricCastCache.isLoaded(7L))

        LyricCastCache.finishLoad(7L, lrc)

        val pair = LyricCastCache.linePairAt(7L, 5_500)
        assertEquals("第二句" to "第三句", pair)
    }

    @Test
    fun `an empty lyric file still counts as loaded`() {
        LyricCastCache.beginLoad(8L)
        LyricCastCache.finishLoad(8L, "")

        // 「读过了、但确实没有词」必须能和「还没读」区分开：
        // 前者要发一帧空词让 HUD 清屏，后者应该继续等
        assertTrue(LyricCastCache.isLoaded(8L))
        assertEquals("", LyricCastCache.rawFor(8L))
        assertNull(LyricCastCache.linePairAt(8L, 3_000))
        assertEquals(0, LyricCastCache.lineCount(8L))
        assertFalse(LyricCastCache.needsLoad(8L))
    }

    @Test
    fun `replaying the same song does not trigger another load`() {
        LyricCastCache.beginLoad(9L)
        LyricCastCache.finishLoad(9L, lrc)

        // 这就是「停住之后重新开始播放」那条路：歌没变，缓存还在，
        // 轮询每拍问 needsLoad 都应当得到 false，直接推词就行
        assertFalse(LyricCastCache.needsLoad(9L))
        assertEquals("第一句" to "第二句", LyricCastCache.linePairAt(9L, 1_200))
    }

    @Test
    fun `prelude before the first timestamp shows the opening lines`() {
        LyricCastCache.beginLoad(30L)
        LyricCastCache.finishLoad(30L, lrc)

        // 第一句在 1s，开头 0.2s 时不能发空词，应直接给开头两句
        assertEquals("第一句" to "第二句", LyricCastCache.linePairAt(30L, 200))
        assertEquals("第一句", LyricCastCache.currentLineAt(30L, 200))
    }

    @Test
    fun `another song never inherits the previous lyrics`() {
        LyricCastCache.beginLoad(10L)
        LyricCastCache.finishLoad(10L, lrc)

        assertTrue(LyricCastCache.needsLoad(11L))
        assertNull(LyricCastCache.linePairAt(11L, 1_200))
        assertEquals(0, LyricCastCache.lineCount(11L))
    }

    @Test
    fun `reset forces the next song to be read again`() {
        LyricCastCache.beginLoad(12L)
        LyricCastCache.finishLoad(12L, lrc)
        assertEquals(3, LyricCastCache.lineCount(12L))

        LyricCastCache.reset()

        // 重新打开开关、或歌词文件后加进来的情况，都要靠这一步强制重读
        assertTrue(LyricCastCache.needsLoad(12L))
        assertNull(LyricCastCache.linePairAt(12L, 1_200))
    }

    @Test
    fun `a load that never finishes is retried after the timeout`() {
        var now = 0L
        LyricCastCache.clock = { now }

        LyricCastCache.beginLoad(20L)
        // 刚开始读，不该重复发起
        assertFalse(LyricCastCache.needsLoad(20L))

        // 服务被系统重建时加载协程会被取消，没有人来 finishLoad；
        // 过了超时就必须允许重来，否则这首歌到进程结束都没有歌词
        now += 8_000
        assertTrue(LyricCastCache.needsLoad(20L))
    }

    @Test
    fun `an abandoned load does not block the next attempt`() {
        LyricCastCache.beginLoad(21L)
        LyricCastCache.abandonLoad(21L)

        assertTrue(LyricCastCache.needsLoad(21L))
    }

    @Test
    fun `an empty result is retried a few times then gives up`() {
        var now = 0L
        LyricCastCache.clock = { now }

        LyricCastCache.beginLoad(22L)
        LyricCastCache.finishLoad(22L, "")
        // 刚读到空，先不急着再读（可能只是文件当时读不到）
        assertFalse(LyricCastCache.needsLoad(22L))

        repeat(3) {
            now += 15_000
            LyricCastCache.beginLoad(22L)
            LyricCastCache.finishLoad(22L, "")
        }

        // 重试次数用尽后不再反复 IO，真正无词的歌不该被反复折腾
        now += 60_000
        assertFalse(LyricCastCache.needsLoad(22L))
        assertTrue(LyricCastCache.isLoaded(22L))
    }
}

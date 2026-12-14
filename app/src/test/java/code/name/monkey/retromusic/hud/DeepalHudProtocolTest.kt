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
package code.name.monkey.retromusic.hud

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 深蓝 HUD 报文编码的字节级验证。
 *
 * 这些断言全部按逆向出来的结构手写，一个字节都不能差：
 * 车机侧是按固定偏移读的，长度字段少算 1 字节就会整包错位、静默丢弃，
 * 在车上表现为「什么都没发生」，完全没有报错可看。
 */
class DeepalHudProtocolTest {

    @Test
    fun `heartbeat matches the layout the car expects`() {
        val frame = DeepalHudProtocol.encodeHeartbeat()

        assertEquals(9, frame.size)
        assertArrayEquals(
            byteArrayOf(0x21, 0x2C, 0x37, 0x42, 0x00, 0x09, 0x00, 0x00, 0x00),
            frame,
        )
    }

    @Test
    fun `lyric frame carries a nine byte header and five ints`() {
        val frame = DeepalHudProtocol.encodeLyric(
            playState = 3,
            type = 4,
            songTitle = "A",
            currentLine = "B",
            nextLine = "C",
        )

        // 9 包头 + 20 定长 + 3 个单字节字符串
        assertEquals(32, frame.size)
        assertArrayEquals(
            byteArrayOf(
                0x21, 0x2C, 0x37, 0x42, // 魔数
                0x03,                   // headType = 歌词
                0x20, 0x00, 0x00, 0x00, // totalLen = 32，小端
                0x03, 0x00, 0x00, 0x00, // playState = PLAYING
                0x04, 0x00, 0x00, 0x00, // type = 蓝牙
                0x01, 0x00, 0x00, 0x00, // lyricNameLen
                0x01, 0x00, 0x00, 0x00, // curLyricLen
                0x01, 0x00, 0x00, 0x00, // nextLyricLen
                'A'.code.toByte(),
                'B'.code.toByte(),
                'C'.code.toByte(),
            ),
            frame,
        )
    }

    @Test
    fun `length fields count utf8 bytes rather than characters`() {
        val frame = DeepalHudProtocol.encodeLyric(
            playState = 3,
            type = 4,
            songTitle = "夜",
            currentLine = "乌兰巴托",
            nextLine = "",
        )

        // 「夜」3 字节 + 「乌兰巴托」12 字节 = 15
        val expected = 9 + 20 + 15
        assertEquals(expected, frame.size)
        assertEquals(expected, DeepalHudProtocol.totalLengthOf(frame))

        // totalLen 与真实字节数必须一致，否则车机会按错位去读
        assertEquals(frame.size, DeepalHudProtocol.totalLengthOf(frame))
    }

    @Test
    fun `head type and magic are readable back`() {
        val frame = DeepalHudProtocol.encodeLyric(2, 5, "", "", "")

        assertTrue(DeepalHudProtocol.looksLikeFrame(frame))
        assertEquals(DeepalHudProtocol.HEAD_LYRICS, DeepalHudProtocol.headTypeOf(frame))
        assertEquals(9 + 20, DeepalHudProtocol.totalLengthOf(frame))
    }

    @Test
    fun `random bytes are rejected as not being a frame`() {
        assertFalse(DeepalHudProtocol.looksLikeFrame(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9)))
        assertFalse(DeepalHudProtocol.looksLikeFrame(byteArrayOf(0x21, 0x2C, 0x37)))
    }
}

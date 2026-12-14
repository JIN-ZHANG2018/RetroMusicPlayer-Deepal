/*
 * Copyright (c) 2020 Hemanth Savarla.
 *
 * Licensed under the GNU General Public License v3
 *
 * This is free software: you can redistribute it and/or modify it under the terms
 * of the GNU General Public License as published by the Free Software Foundation
 * either version 3 of the License, or (at your option) any later version.
 *
 */
package code.name.monkey.retromusic.lyrics

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.charset.Charset

/**
 * 内嵌歌词兜底解析。
 *
 * 这一组用例来自车机上的真实文件：USLT 帧的结构「大致对、细节不对」，
 * jaudiotagger 会抛异常或读成乱码，于是明明有词却被当成没歌词。
 */
class EmbeddedTagLyricsTest {

    private val files = mutableListOf<File>()

    @After
    fun tearDown() {
        files.forEach { it.delete() }
        files.clear()
    }

    @Test
    fun `reads standard v2_3 uslt with utf16 text`() {
        val text = "[00:01.00]第一句\n[00:05.00]第二句"
        val body = uslt(1, emptyDescriptor = "00 00".toBytes(), text = utf16(text))
        assertEquals(text, EmbeddedTagLyrics.read(write(v23("USLT" to body))))
    }

    @Test
    fun `reads descriptor with a lone bom before the terminator`() {
        // 车机上这批文件就是这样：描述符写成 BOM + 0000，正文前面又有一个 BOM
        val text = "[00:00.000]一笑江湖（DJ 弹鼓版）-闻人听書_\n[00:00.087]作词Lyrics：祝何"
        val body = uslt(1, emptyDescriptor = "ff fe 00 00".toBytes(), text = utf16(text))
        assertEquals(text, EmbeddedTagLyrics.read(write(v23("USLT" to body))))
    }

    @Test
    fun `reads v2_4 frames whose size is syncsafe`() {
        val text = "[00:02.00]同步测试"
        val body = uslt(1, emptyDescriptor = "00 00".toBytes(), text = utf16(text))
        assertEquals(text, EmbeddedTagLyrics.read(write(v24("USLT" to body))))
    }

    @Test
    fun `reads gbk payload even when the encoding byte says latin1`() {
        // 编码字节写 0，但是 GBK 内容——中文歌曲标签里非常常见
        val text = "[00:03.00]月亮代表我的心"
        val body = uslt(0, emptyDescriptor = "00".toBytes(), text = text.toByteArray(Charset.forName("GBK")))
        assertEquals(text, EmbeddedTagLyrics.read(write(v23("USLT" to body))))
    }

    @Test
    fun `reads txxx lyrics when there is no uslt`() {
        val text = "[00:04.00]来自 TXXX"
        val desc = "LYRICS".toByteArray(Charsets.ISO_8859_1) + 0x00.toByte()
        val body = byteArrayOf(0) + "   ".toByteArray(Charsets.ISO_8859_1) + desc + text.toByteArray(Charsets.UTF_8)
        assertEquals(text, EmbeddedTagLyrics.read(write(v23("TXXX" to body))))
    }

    @Test
    fun `returns null when the file has no lyrics at all`() {
        assertNull(EmbeddedTagLyrics.read(write(v23("TIT2" to (byteArrayOf(0) + "歌名".toByteArray(Charsets.UTF_8))))))
    }

    @Test
    fun `returns null for a file that is not an mp3 tag`() {
        val file = File.createTempFile("plain", ".mp3")
        files += file
        file.writeBytes(ByteArray(64) { 0x11 })
        assertNull(EmbeddedTagLyrics.read(file))
    }

    @Test
    fun `keeps the frame with timestamps when both uslt and txxx exist`() {
        val plain = "没有时间轴的纯文本歌词"
        val synced = "[00:06.00]带时间轴的那一份"
        val usltBody = uslt(1, emptyDescriptor = "00 00".toBytes(), text = utf16(plain))
        val desc = "LYRICS".toByteArray(Charsets.ISO_8859_1) + 0x00.toByte()
        val txxxBody = byteArrayOf(0) + "   ".toByteArray(Charsets.ISO_8859_1) + desc +
            synced.toByteArray(Charsets.UTF_8)
        val tag = v23("USLT" to usltBody, "TXXX" to txxxBody)
        assertTrue(EmbeddedTagLyrics.read(write(tag)) == synced)
    }

    // ------------------------------------------------------------------

    private fun uslt(enc: Int, emptyDescriptor: ByteArray, text: ByteArray): ByteArray =
        byteArrayOf(enc.toByte()) + "   ".toByteArray(Charsets.ISO_8859_1) + emptyDescriptor + text

    private fun utf16(text: String): ByteArray =
        byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + text.toByteArray(Charsets.UTF_16LE)

    private fun v23(vararg frames: Pair<String, ByteArray>): ByteArray =
        buildTag(major = 3, headerSize = 10, frames = frames.toList())

    private fun v24(vararg frames: Pair<String, ByteArray>): ByteArray =
        buildTag(major = 4, headerSize = 10, frames = frames.toList())

    private fun buildTag(major: Int, headerSize: Int, frames: List<Pair<String, ByteArray>>): ByteArray {
        val body = frames.fold(ByteArray(0)) { acc, (id, content) ->
            val size = when (major) {
                4 -> syncSafe(content.size)
                else -> byteArrayOf(
                    (content.size ushr 24).toByte(),
                    (content.size ushr 16).toByte(),
                    (content.size ushr 8).toByte(),
                    content.size.toByte(),
                )
            }
            acc + id.toByteArray(Charsets.ISO_8859_1) + size +
                ByteArray(headerSize - 4 - size.size) { 0 } + content
        }
        val padded = body + ByteArray(32) { 0 }
        return "ID3".toByteArray(Charsets.ISO_8859_1) +
            byteArrayOf(major.toByte(), 0, 0) + syncSafe(padded.size) + padded
    }

    private fun syncSafe(value: Int): ByteArray = byteArrayOf(
        ((value ushr 21) and 0x7F).toByte(),
        ((value ushr 14) and 0x7F).toByte(),
        ((value ushr 7) and 0x7F).toByte(),
        (value and 0x7F).toByte(),
    )

    private fun String.toBytes(): ByteArray = split(" ").map { it.toInt(16).toByte() }.toByteArray()

    private fun write(tag: ByteArray): File {
        val file = File.createTempFile("embedded", ".mp3")
        files += file
        file.writeBytes(tag + ByteArray(16) { 0 })
        return file
    }
}

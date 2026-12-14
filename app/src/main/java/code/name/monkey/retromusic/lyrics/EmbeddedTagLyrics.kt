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

import java.io.File
import java.io.InputStream

/**
 * 直接从 ID3v2 标签里读歌词正文，不经过 jaudiotagger。
 *
 * 为什么需要这一层：jaudiotagger 对「不规范但常见」的中文标签相当挑剔。
 * 有的文件把 USLT 的描述符写成单个 0x00、有的把编码字节和 BOM 混在一起、
 * 有的 v2.3 帧长度按字符数而不是字节数写，jaudiotagger 会直接抛异常，
 * 上层 `runCatching` 吞掉之后就变成「这首歌没有歌词」——表现就是车机上
 * 同目录有 lrc、文件里也明明有词，却一句都投不出去。
 *
 * 这里只做一件事：把 USLT（v2.2 叫 ULT）和 TXXX:LYRICS 的正文捞出来。
 * 解析刻意写成宽松模式：字段长度越界就停下，任何一步异常都返回 null，
 * 绝不影响播放。
 */
object EmbeddedTagLyrics {

    /** 防御性上限：正常歌词标签只有几十 KB，避免被坏文件拖住 */
    private const val MAX_TAG_BYTES = 2 * 1024 * 1024

    fun read(file: File?): String? {
        if (file == null || !file.isFile || file.length() < 10L) return null
        return try {
            file.inputStream().buffered().use { input ->
                val header = ByteArray(10)
                if (!readFully(input, header)) return null
                if (header[0] != 'I'.code.toByte() ||
                    header[1] != 'D'.code.toByte() ||
                    header[2] != '3'.code.toByte()
                ) {
                    return null
                }

                val major = header[3].toInt() and 0xFF
                if (major < 2 || major > 4) return null
                val flags = header[5].toInt() and 0xFF
                val tagSize = syncSafe(header, 6)
                if (tagSize <= 0) return null

                val body = ByteArray(minOf(tagSize, MAX_TAG_BYTES))
                if (!readFully(input, body)) return null
                extract(body, major, flags)
            }
        } catch (t: Throwable) {
            null
        }
    }

    private fun extract(body: ByteArray, major: Int, flags: Int): String? {
        var pos = 0
        if (major >= 3 && (flags and 0x40) != 0) {
            if (body.size < 4) return null
            val extSize = if (major == 4) syncSafe(body, 0) else beInt(body, 0) + 4
            pos = extSize.coerceIn(0, body.size)
        }

        val headerSize = if (major == 2) 6 else 10
        var uslt: String? = null
        var txxx: String? = null

        while (pos + headerSize <= body.size) {
            val idLen = if (major == 2) 3 else 4
            val id = String(body, pos, idLen, Charsets.ISO_8859_1)
            // 全是 0 就是 padding，遇到非法 id 说明标签写坏了，都到此为止
            if (id[0] == '\u0000') break
            if (!id.all { it in 'A'..'Z' || it in '0'..'9' }) break

            val size = when {
                major == 2 -> be24(body, pos + 3)
                major == 4 -> syncSafe(body, pos + 4)
                else -> beInt(body, pos + 4)
            }
            if (size <= 0 || pos + headerSize + size > body.size) break

            val start = pos + headerSize
            val end = start + size
            when (id) {
                "USLT", "ULT" -> if (uslt == null) uslt = decodeFrame(body, start, end, false)
                "TXXX" -> if (txxx == null) txxx = decodeFrame(body, start, end, true)
            }
            pos = end
        }

        // 同时存在 USLT 和 TXXX:LYRICS 时优先带时间轴的那一份
        val candidates = listOfNotNull(uslt, txxx)
        if (candidates.isEmpty()) return null
        return candidates.firstOrNull { it.contains(TIMESTAMP_HINT) }
            ?: candidates.maxByOrNull { it.length }
    }

    private const val TIMESTAMP_HINT = "[0"

    /**
     * 解析 USLT / TXXX 的正文。
     *
     * 两者前 4 个字节结构一致（编码 + 3 字节语言 / 3 字节填充），
     * 区别只在 TXXX 带的描述字段需要判断是不是 LYRICS。
     */
    private fun decodeFrame(
        body: ByteArray,
        start: Int,
        end: Int,
        isTxxx: Boolean,
    ): String? {
        if (end - start < 5) return null
        val enc = body[start].toInt() and 0x03
        var pos = start + 4

        if (isTxxx) {
            val descEnd = skipTerminator(body, pos, end, enc)
            val desc = decodeText(body, pos, descEnd - if (enc == 1 || enc == 2) 2 else 1, enc)
            if (desc == null || !desc.contains("LYRIC", ignoreCase = true)) return null
            pos = descEnd
        } else {
            pos = skipTerminator(body, pos, end, enc)
        }
        if (pos >= end) return null

        val text = decodeText(body, pos, end, enc) ?: return null
        return text.trim('\u0000', '\uFEFF', '\uFFFE').trim().takeIf { it.isNotBlank() }
    }

    /** 跳过内容描述字段，返回正文起点 */
    private fun skipTerminator(body: ByteArray, from: Int, end: Int, enc: Int): Int {
        if (enc == 1 || enc == 2) {
            var i = from
            while (i + 1 < end) {
                if (body[i] == 0.toByte() && body[i + 1] == 0.toByte()) return i + 2
                i += 2
            }
        } else {
            for (i in from until end) {
                if (body[i] == 0.toByte()) return i + 1
            }
        }
        return end
    }

    private fun decodeText(body: ByteArray, from: Int, to: Int, enc: Int): String? {
        if (to <= from) return null
        val length = to - from
        return try {
            when (enc) {
                // 标称 UTF-16，但 BOM 缺失或写反的情况很常见，先看 BOM 再兜底
                1 -> when {
                    length >= 2 && body[from] == 0xFF.toByte() && body[from + 1] == 0xFE.toByte() ->
                        String(body, from + 2, length - 2, Charsets.UTF_16LE)

                    length >= 2 && body[from] == 0xFE.toByte() && body[from + 1] == 0xFF.toByte() ->
                        String(body, from + 2, length - 2, Charsets.UTF_16BE)

                    else -> String(body, from, length, Charsets.UTF_16LE)
                }

                2 -> String(body, from, length, Charsets.UTF_16BE)
                3 -> String(body, from, length, Charsets.UTF_8)
                // 编码 0 规范说是 Latin-1，但中文标签常直接塞 GBK，交给统一解码器判断
                else -> LrcCodec.decode(body.copyOfRange(from, to))
            }
        } catch (t: Throwable) {
            null
        }
    }

    private fun syncSafe(bytes: ByteArray, offset: Int): Int {
        if (offset + 4 > bytes.size) return -1
        return ((bytes[offset].toInt() and 0x7F) shl 21) or
            ((bytes[offset + 1].toInt() and 0x7F) shl 14) or
            ((bytes[offset + 2].toInt() and 0x7F) shl 7) or
            (bytes[offset + 3].toInt() and 0x7F)
    }

    private fun beInt(bytes: ByteArray, offset: Int): Int {
        if (offset + 4 > bytes.size) return -1
        return ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)
    }

    private fun be24(bytes: ByteArray, offset: Int): Int {
        if (offset + 3 > bytes.size) return -1
        return ((bytes[offset].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            (bytes[offset + 2].toInt() and 0xFF)
    }

    private fun readFully(input: InputStream, target: ByteArray): Boolean {
        var read = 0
        while (read < target.size) {
            val n = input.read(target, read, target.size - read)
            if (n <= 0) return false
            read += n
        }
        return true
    }
}

/*
 * Copyright (c) 2020 Hemanth Savarla.
 *
 * Licensed under the GNU General Public License v3
 *
 * This is free software: you can redistribute it and/or modify it under the
 * terms of the GNU General Public License as published by
 * the Free Software Foundation either version 3 of the License, or (at your option) any later version.
 *
 */
package code.name.monkey.retromusic.lyrics

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * .lrc 文本解码。
 *
 * 车机 U 盘里的歌词文件编码很杂：UTF-8 无 BOM、UTF-8 带 BOM、GBK 都有。
 * 统一按「BOM → 严格 UTF-8 → GBK → 兜底 UTF-8」的顺序解，避免中文变乱码。
 *
 * 独立成 object 是为了让 LyricUtil 与 LyricsResolver 都能用，不产生循环依赖。
 */
object LrcCodec {

    private val GBK: Charset? = runCatching { Charset.forName("GBK") }.getOrNull()

    fun decode(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""

        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()
        ) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        }

        decodeStrict(bytes, Charsets.UTF_8)?.let { return it }
        if (GBK != null) decodeStrict(bytes, GBK)?.let { return it }
        return String(bytes, Charsets.UTF_8)
    }

    private fun decodeStrict(bytes: ByteArray, charset: Charset): String? = try {
        charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (e: CharacterCodingException) {
        null
    }
}

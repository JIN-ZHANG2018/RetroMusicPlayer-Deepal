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

/**
 * 深蓝（Deepal）OS 4.0 车机 HUD 歌词报文编码。
 *
 * 这一层是从车机系统包里逆向出来的，**不是猜测**。协议实体在
 * `Lmega/bigsur/tcp/common/InetCommonData;` 与 `Lmega/bigsur/tcp/lyric/LyricInetData;`
 * 两个类里，服务端是 HUD 域（TCP 50050），客户端由 `com.mega.car` /
 * `com.mega.media` 发起。
 *
 * ## 报文结构
 *
 * 定长 9 字节包头 + 变长负载：
 *
 * ```
 * 偏移  长度  内容
 * 0     4     魔数 21 2C 37 42
 * 4     1     headType   (0=心跳, 1=小地图, 2=花瓣地图, 3=歌词)
 * 5     4     totalLen   整包长度 = 9 + 负载长度，小端
 * 9     ...   负载
 * ```
 *
 * 歌词负载（`LyricInetData`，偏移相对负载起点）：
 *
 * ```
 * 0     4    playState   android.support.v4.media.session.PlaybackStateCompat 的 state
 * 4     4    type        媒体来源类型
 * 8     4    lyricNameLen
 * 12    4    curLyricLen
 * 16    4    nextLyricLen
 * 20        lyricName    歌名，UTF-8
 * ...       curLyric     当前这一句
 * ...       nextLyric    下一句
 * ```
 *
 * 三个长度字段都是**字节数**（源码里是 `String.getBytes().length`），
 * 中文一句 3 字节/字，必须按字节算，否则车机侧偏移错位、整包丢弃。
 *
 * ## 为什么只发「当前句 + 下一句」
 *
 * 车机侧不做滚动动画，它拿到两句自己按时钟切换。所以 App 端
 * **必须在换行时立刻推一帧**，而不是发一次整段 LRC 让车机解析。
 *
 * ## 字节序
 *
 * 小端（`ByteUtil.toByteArray` 把最低字节写在 index 0），字符串走
 * `String.getBytes()` 即 UTF-8。整个协议里没有大端字段。
 */
object DeepalHudProtocol {

    /** 协议魔数，`TcpManager.getHeader` 里的 `fill-array-data` 常量 */
    val MAGIC: ByteArray = byteArrayOf(0x21, 0x2C, 0x37, 0x42)

    /** 心跳 */
    const val HEAD_HEART: Byte = 0

    /** 歌词 */
    const val HEAD_LYRICS: Byte = 3

    /** 包头定长 */
    const val HEAD_LENGTH = 9

    /** 歌词负载的定长前缀：5 个 int */
    private const val LYRIC_PREFIX = 20

    /** 媒体来源类型。
     *
     * 车机不校验具体取值（源码里只是把 `WidgetPlaybackManager.getCurrentSource()`
     * 原样塞进报文），但**蓝牙音乐**是这套 HUD 上实测能显示歌词的来源，
     * 所以默认沿用它，避免车机按来源类型过滤。
     */
    const val TYPE_BLUETOOTH = 4

    /** 来源类型：USB / 本地 */
    const val TYPE_USB = 5

    /** 来源类型：未指定 */
    const val TYPE_NONE = 0

    /**
     * 编码一帧歌词。
     *
     * 空字符串是合法的：车机侧 `decodeBytes` 会按长度 0 返回空串，
     * 当前还没到第一句时就应该发空串而不是等，否则 HUD 会一直停在上一首的残句上。
     */
    fun encodeLyric(
        playState: Int,
        type: Int,
        songTitle: String,
        currentLine: String,
        nextLine: String,
    ): ByteArray {
        val nameBytes = songTitle.toByteArray(Charsets.UTF_8)
        val curBytes = currentLine.toByteArray(Charsets.UTF_8)
        val nextBytes = nextLine.toByteArray(Charsets.UTF_8)

        val valueLen = LYRIC_PREFIX + nameBytes.size + curBytes.size + nextBytes.size
        val total = HEAD_LENGTH + valueLen
        val out = ByteArray(total)

        MAGIC.copyInto(out, 0)
        out[4] = HEAD_LYRICS
        putIntLe(out, 5, total)

        var p = HEAD_LENGTH
        putIntLe(out, p, playState); p += 4
        putIntLe(out, p, type); p += 4
        putIntLe(out, p, nameBytes.size); p += 4
        putIntLe(out, p, curBytes.size); p += 4
        putIntLe(out, p, nextBytes.size); p += 4
        nameBytes.copyInto(out, p); p += nameBytes.size
        curBytes.copyInto(out, p); p += curBytes.size
        nextBytes.copyInto(out, p)
        return out
    }

    /**
     * 心跳应答帧。
     *
     * 车机会主动下发心跳（headType = 0），客户端必须原样回一帧，
     * 否则连接会被判定为死链。帧内容是「魔数 + 0 + 长度 9」，负载为空。
     */
    fun encodeHeartbeat(): ByteArray {
        val out = ByteArray(HEAD_LENGTH)
        MAGIC.copyInto(out, 0)
        out[4] = HEAD_HEART
        putIntLe(out, 5, HEAD_LENGTH)
        return out
    }

    /**
     * 判断一段字节是否以协议魔数开头。
     * 心跳线程靠它确认对端发来的确实是本协议，而不是串了别的东西。
     */
    fun looksLikeFrame(buffer: ByteArray, length: Int = buffer.size): Boolean {
        if (length < HEAD_LENGTH) return false
        for (i in MAGIC.indices) {
            if (buffer[i] != MAGIC[i]) return false
        }
        return true
    }

    /** 读取包头里的 headType */
    fun headTypeOf(buffer: ByteArray): Byte = buffer[4]

    /** 读取包头里的整包长度 */
    fun totalLengthOf(buffer: ByteArray): Int = getIntLe(buffer, 5)

    private fun putIntLe(out: ByteArray, offset: Int, value: Int) {
        out[offset] = (value and 0xFF).toByte()
        out[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        out[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        out[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    private fun getIntLe(src: ByteArray, offset: Int): Int {
        return (src[offset].toInt() and 0xFF) or
            ((src[offset + 1].toInt() and 0xFF) shl 8) or
            ((src[offset + 2].toInt() and 0xFF) shl 16) or
            ((src[offset + 3].toInt() and 0xFF) shl 24)
    }
}

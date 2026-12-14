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

import android.content.Context
import android.net.Uri
import code.name.monkey.retromusic.model.Song
import code.name.monkey.retromusic.util.LyricUtil
import java.io.File

/**
 * 歌词原文的统一读取入口。
 *
 * 优先级（与用户预期一致：手动指定的最优先）：
 * 1. 手动关联的文件（SAF URI）
 * 2. 音频同目录同名 .lrc
 * 3. 在线匹配后缓存下来的歌词
 * 4. RetroMusic/lyrics/<歌名 - 歌手>.lrc
 * 5. 音频内嵌的同步歌词
 */
object LyricsResolver {

    fun loadRaw(context: Context, song: Song): String? {
        // 1. 手动关联
        LyricsBindingStore.boundUri(context, song.id)?.let { uri ->
            readUri(context, uri)?.let { return it }
        }
        if (song.data.isBlank()) return null

        // 2. 同目录同名
        LyricUtil.findLrcBeside(song.data)?.let { file ->
            readFile(file)?.let { return it }
        }

        // 3. 在线匹配缓存
        LyricsOnlineCache.read(context, song.id)?.let { return it }

        // 4. 旧版统一歌词目录
        LyricUtil.getLegacyLyricFile(song.title, song.artistName)?.let { file ->
            readFile(file)?.let { return it }
        }

        // 5. 内嵌
        return runCatching { LyricUtil.getEmbeddedSyncedLyrics(song.data) }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
    }

    /** 这首歌是否已经有「本地来源」的歌词（用于决定要不要联网） */
    fun hasLocalLyrics(context: Context, song: Song): Boolean {
        if (LyricsBindingStore.boundUri(context, song.id) != null) return true
        // 用实际读取而不是只看文件存在：缓存被写坏时应该允许重新联网
        if (LyricsOnlineCache.read(context, song.id) != null) return true
        if (song.data.isBlank()) return false
        if (LyricUtil.findLrcBeside(song.data) != null) return true
        if (LyricUtil.getLegacyLyricFile(song.title, song.artistName) != null) return true
        return runCatching { LyricUtil.getEmbeddedSyncedLyrics(song.data) }.getOrNull() != null
    }

    /** 手动关联文件的可读性自检 */
    fun canReadBound(context: Context, song: Song): Boolean {
        val uri = LyricsBindingStore.boundUri(context, song.id) ?: return false
        return readUri(context, uri) != null
    }

    fun readUri(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.openInputStream(uri)?.use { LrcCodec.decode(it.readBytes()) }
    }.getOrNull()?.takeIf { it.isNotBlank() }

    fun readFile(file: File): String? = runCatching {
        LrcCodec.decode(file.readBytes())
    }.getOrNull()?.takeIf { it.isNotBlank() }
}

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
import java.io.File

/**
 * 在线匹配到的歌词的本地缓存。
 *
 * 放在 App 私有外部目录（Android/data/<pkg>/files/lyrics），
 * 好处是不需要任何存储权限、卸载后自动清理、读写永远成功；
 * 用歌曲 id 命名，避免同名歌曲互相覆盖。
 */
object LyricsOnlineCache {

    private const val DIR = "lyrics"

    @Synchronized
    fun dir(context: Context): File {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        return File(base, DIR).apply { if (!exists()) mkdirs() }
    }

    @Synchronized
    fun fileFor(context: Context, songId: Long): File = File(dir(context), "$songId.lrc")

    fun has(context: Context, songId: Long): Boolean {
        if (songId <= 0L) return false
        val file = fileFor(context, songId)
        return file.isFile && file.length() > 0L
    }

    fun read(context: Context, songId: Long): String? {
        if (songId <= 0L) return null
        val file = fileFor(context, songId)
        if (!file.isFile || file.length() == 0L) return null
        return LyricsResolver.readFile(file)
    }

    /** 先写临时文件再改名，避免读到写了一半的内容 */
    fun write(context: Context, songId: Long, text: String): Boolean {
        if (songId <= 0L || text.isBlank()) return false
        return runCatching {
            val target = fileFor(context, songId)
            val temp = File(target.parentFile, "${target.name}.tmp")
            temp.writeText(text, Charsets.UTF_8)
            if (target.exists()) target.delete()
            temp.renameTo(target) || run {
                target.writeText(text, Charsets.UTF_8)
                temp.delete()
                true
            }
        }.getOrDefault(false)
    }

    fun delete(context: Context, songId: Long) {
        if (songId <= 0L) return
        runCatching { fileFor(context, songId).delete() }
    }

    /** 统计用/排查用 */
    fun count(context: Context): Int =
        runCatching { dir(context).listFiles()?.count { it.isFile && it.extension == "lrc" } ?: 0 }
            .getOrDefault(0)
}

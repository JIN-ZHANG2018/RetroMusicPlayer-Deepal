/*
 * Copyright (c) 2019 Hemanth Savarala.
 *
 * Licensed under the GNU General Public License v3
 *
 * This is free software: you can redistribute it and/or modify it under
 * the terms of the GNU General Public License as published by
 *  the Free Software Foundation either version 3 of the License, or (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 */
package code.name.monkey.retromusic.util

import android.util.Log
import code.name.monkey.retromusic.lyrics.EmbeddedTagLyrics
import code.name.monkey.retromusic.lyrics.LrcCodec
import code.name.monkey.retromusic.model.Song
import code.name.monkey.retromusic.model.lyrics.AbsSynchronizedLyrics
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import java.io.*

/**
 * Created by hefuyi on 2016/11/8.
 */
object LyricUtil {
    private val lrcRootPath =
        getExternalStorageDirectory().toString() + "/RetroMusic/lyrics/"
    private const val TAG = "LyricUtil"
    fun writeLrcToLoc(
        title: String, artist: String, lrcContext: String
    ): File? {
        var writer: FileWriter? = null
        return try {
            val file = File(getLrcPath(title, artist))
            if (file.parentFile?.exists() != true) {
                file.parentFile?.mkdirs()
            }
            writer = FileWriter(getLrcPath(title, artist))
            writer.write(lrcContext)
            file
        } catch (e: IOException) {
            e.printStackTrace()
            null
        } finally {
            try {
                writer?.close()
            } catch (e: IOException) {
                e.printStackTrace()
            }
        }
    }

    //So in Retro, Lrc file can be same folder as Music File or in RetroMusic Folder
    // In this case we pass location of the file and Contents to write to file
    fun writeLrc(song: Song, lrcContext: String) {
        var writer: FileWriter? = null
        val location: File?
        try {
            if (isLrcOriginalFileExist(song.data)) {
                location = getLocalLyricOriginalFile(song.data)
            } else if (isLrcFileExist(song.title, song.artistName)) {
                location = getLocalLyricFile(song.title, song.artistName)
            } else {
                location = File(getLrcPath(song.title, song.artistName))
                if (location.parentFile?.exists() != true) {
                    location.parentFile?.mkdirs()
                }
            }
            writer = FileWriter(location)
            writer.write(lrcContext)
        } catch (e: IOException) {
            e.printStackTrace()
        } finally {
            try {
                writer?.close()
            } catch (e: IOException) {
                e.printStackTrace()
            }
        }
    }

    fun deleteLrcFile(title: String, artist: String): Boolean {
        val file = File(getLrcPath(title, artist))
        return file.delete()
    }

    private fun isLrcFileExist(title: String, artist: String): Boolean {
        val file = File(getLrcPath(title, artist))
        return file.exists()
    }

    private fun isLrcOriginalFileExist(path: String): Boolean {
        val file = File(getLrcOriginalPath(path))
        return file.exists()
    }

    private fun getLocalLyricFile(title: String, artist: String): File? {
        val file = File(getLrcPath(title, artist))
        return if (file.exists()) {
            file
        } else {
            null
        }
    }

    private fun getLocalLyricOriginalFile(path: String): File? {
        val file = File(getLrcOriginalPath(path))
        return if (file.exists()) {
            file
        } else {
            null
        }
    }

    private fun getLrcPath(title: String, artist: String): String {
        return "$lrcRootPath$title - $artist.lrc"
    }

    private fun getLrcOriginalPath(filePath: String): String {
        val file = File(filePath)
        val lrcName = "${file.nameWithoutExtension}.lrc"
        return file.parentFile?.resolve(lrcName)?.path ?: lrcName
    }

    /**
     * 在音频文件同目录里找同名歌词。
     *
     * 车机上很多文件来自 U 盘（vfat），名字大小写不统一，`.LRC` / `.Lrc` 都很常见，
     * 只拼 `.lrc` 会漏掉一半。这里逐个变体试，命中非空文件就返回。
     */
    fun findLrcBeside(audioPath: String): File? {
        if (audioPath.isBlank()) return null
        val audio = File(audioPath)
        val dir = audio.parentFile ?: return null
        val base = audio.nameWithoutExtension
        if (base.isBlank()) return null

        for (ext in LRC_EXTENSIONS) {
            val candidate = File(dir, "$base.$ext")
            // isFile 对无读权限的文件也会返回 false（Android 11+ 的 scoped storage），
            // 这正是车机上「有歌词却加载不到」的典型表现。
            if (candidate.isFile && candidate.length() > 0L) return candidate
        }
        return null
    }

    /** 旧版统一歌词目录：RetroMusic/lyrics/<歌名 - 歌手>.lrc */
    fun getLegacyLyricFile(title: String, artist: String): File? {
        val file = File(getLrcPath(title, artist))
        return if (file.isFile && file.length() > 0L) file else null
    }

    private val LRC_EXTENSIONS = listOf("lrc", "LRC", "Lrc")

    @Throws(Exception::class)
    fun getStringFromFile(title: String, artist: String): String {
        val file = File(getLrcPath(title, artist))
        val fin = FileInputStream(file)
        val ret = LrcCodec.decode(fin.readBytes())
        fin.close()
        return ret
    }

    fun getStringFromLrc(file: File?): String {
        if (file == null) return ""
        return try {
            LrcCodec.decode(file.readBytes())
        } catch (e: Exception) {
            Log.i("Error", "Error Occurred")
            ""
        }
    }

    fun getSyncedLyricsFile(song: Song): File? {
        return findLrcBeside(song.data) ?: getLegacyLyricFile(song.title, song.artistName)
    }

    /**
     * 读取音频内嵌歌词正文（不管有没有时间轴）。
     *
     * 先走 jaudiotagger，读不到再用 [EmbeddedTagLyrics] 自己解 ID3。
     * 车机上相当一部分中文 mp3 的 USLT 帧写得不太规范：描述符只有一个 0x00、
     * BOM 位置古怪、帧长度按字符数写。jaudiotagger 遇到这些会抛异常，
     * 于是「文件里明明有词」也被当成没歌词。
     */
    fun getEmbeddedLyrics(data: String): String? {
        if (data.isBlank()) return null
        val file = File(data)

        val fromTag = try {
            AudioFileIO.read(file).tagOrCreateDefault.getFirst(FieldKey.LYRICS)
        } catch (e: Exception) {
            null
        }
        if (!fromTag.isNullOrBlank()) return fromTag

        return EmbeddedTagLyrics.read(file)
    }

    fun getEmbeddedSyncedLyrics(data: String): String? {
        val embeddedLyrics = getEmbeddedLyrics(data) ?: return null
        return if (AbsSynchronizedLyrics.isSynchronized(embeddedLyrics)) {
            embeddedLyrics
        } else {
            null
        }
    }
}
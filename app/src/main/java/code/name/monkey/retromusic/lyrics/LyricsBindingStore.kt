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
import android.content.Intent
import android.net.Uri
import androidx.core.content.edit

/**
 * 「手动关联歌词文件」的持久化记录。
 *
 * 存的是 SAF(content://) URI，而不是路径：Android 11 起直接读共享存储里
 * 非媒体文件（.lrc 就是）需要「所有文件访问权限」，用户用系统文件选择器
 * 授权单个文件后，这份授权可以跨进程重启长期有效。
 */
object LyricsBindingStore {

    private const val PREFS = "lyrics_binding"
    private const val KEY_URI = "uri_"
    private const val KEY_NAME = "name_"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun boundUri(context: Context, songId: Long): Uri? {
        if (songId <= 0L) return null
        val raw = prefs(context).getString(KEY_URI + songId, null)
        if (raw.isNullOrBlank()) return null
        return runCatching { Uri.parse(raw) }.getOrNull()
    }

    fun boundName(context: Context, songId: Long): String? {
        if (songId <= 0L) return null
        return prefs(context).getString(KEY_NAME + songId, null)
    }

    fun isBound(context: Context, songId: Long): Boolean = boundUri(context, songId) != null

    /**
     * 记录关联关系。
     *
     * @return 是否拿到了持久化读权限。少数 provider 不支持 persistable grant，
     *         此时关系仍会保存，但进程重启后可能失效——由调用方提示用户。
     */
    fun bind(context: Context, songId: Long, uri: Uri, displayName: String?): Boolean {
        if (songId <= 0L) return false
        val persisted = runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
            true
        }.getOrDefault(false)

        prefs(context).edit {
            putString(KEY_URI + songId, uri.toString())
            if (!displayName.isNullOrBlank()) {
                putString(KEY_NAME + songId, displayName)
            } else {
                remove(KEY_NAME + songId)
            }
        }
        return persisted
    }

    fun unbind(context: Context, songId: Long) {
        if (songId <= 0L) return
        val uri = boundUri(context, songId)
        prefs(context).edit {
            remove(KEY_URI + songId)
            remove(KEY_NAME + songId)
        }
        // 尽量把持久化授权也还回去，失败无所谓
        if (uri != null) {
            runCatching {
                context.contentResolver.releasePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
        }
    }
}

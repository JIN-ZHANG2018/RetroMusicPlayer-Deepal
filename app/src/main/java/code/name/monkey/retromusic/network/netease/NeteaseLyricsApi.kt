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
package code.name.monkey.retromusic.network.netease

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * 网易云歌词的匿名查询。
 *
 * 说明两点：
 * 1. 网易云没有面向第三方的公开歌词 API，官方开放平台需要注册应用换密钥，
 *    且不提供歌词内容接口。这里用的是网页端自用的 `/api/...` 读接口，
 *    **不需要登录、不需要 cookie、不需要加密参数**（实测可匿名访问）。
 * 2. 只用它取歌词文本，不涉及音频、付费内容或任何账号数据。
 *
 * 由于是非公开接口，随时可能变更或限流，所以整条链路必须能安静地失败，
 * 不影响本地播放。
 */
object NeteaseLyricsApi {

    private const val BASE = "https://music.163.com"
    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0 Safari/537.36"

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
        .build()

    /** 搜索候选歌曲。失败返回空列表，不抛异常。 */
    suspend fun search(keyword: String, limit: Int = 10): List<NeteaseSong> =
        withContext(Dispatchers.IO) {
            val trimmed = keyword.trim()
            if (trimmed.isEmpty()) return@withContext emptyList()

            val url = "$BASE/api/search/get".toHttpUrlOrNull()?.newBuilder()
                ?.addQueryParameter("s", trimmed)
                ?.addQueryParameter("type", "1")
                ?.addQueryParameter("limit", limit.toString())
                ?.addQueryParameter("offset", "0")
                ?.build() ?: return@withContext emptyList()

            val body = get(url.toString()) ?: return@withContext emptyList()
            runCatching { parseSearch(body) }.getOrDefault(emptyList())
        }

    /** 取某首歌的 LRC 文本。没有歌词返回 null。 */
    suspend fun lyric(songId: Long): String? = withContext(Dispatchers.IO) {
        if (songId <= 0L) return@withContext null
        val url = "$BASE/api/song/lyric".toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("id", songId.toString())
            ?.addQueryParameter("lv", "-1")
            ?.addQueryParameter("kv", "-1")
            ?.addQueryParameter("tv", "-1")
            ?.build()?.toString() ?: return@withContext null

        val body = get(url) ?: return@withContext null
        runCatching {
            val root = JSONObject(body)
            if (root.optBoolean("nolyric") || root.optBoolean("uncollected")) return@withContext null
            val lrc = root.optJSONObject("lrc")?.optString("lyric").orEmpty()
            if (lrc.isNotBlank()) return@withContext lrc
            // 少数纯音乐只有翻译层，聊胜于无
            root.optJSONObject("tlyric")?.optString("lyric").orEmpty().takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    private fun get(url: String): String? = runCatching {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", UA)
            .header("Referer", BASE)
            .header("Accept", "application/json, text/plain, */*")
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            response.body?.string()
        }
    }.getOrNull()

    private fun parseSearch(body: String): List<NeteaseSong> {
        val songs = JSONObject(body).optJSONObject("result")?.optJSONArray("songs")
            ?: return emptyList()
        val result = ArrayList<NeteaseSong>(songs.length())
        for (i in 0 until songs.length()) {
            val item = songs.optJSONObject(i) ?: continue
            val id = item.optLong("id")
            if (id <= 0L) continue

            val artists = ArrayList<String>()
            item.optJSONArray("artists")?.let { array ->
                for (j in 0 until array.length()) {
                    array.optJSONObject(j)?.optString("name")?.takeIf { it.isNotBlank() }
                        ?.let { artists.add(it) }
                }
            }
            // 部分返回里歌手在 ar 字段名下
            item.optJSONArray("ar")?.let { array ->
                for (j in 0 until array.length()) {
                    array.optJSONObject(j)?.optString("name")?.takeIf { it.isNotBlank() }
                        ?.let { if (artists.none { a -> a == it }) artists.add(it) }
                }
            }

            result.add(
                NeteaseSong(
                    id = id,
                    title = item.optString("name"),
                    artists = artists,
                    album = item.optJSONObject("album")?.optString("name")
                        ?: item.optJSONObject("al")?.optString("name")
                        ?: "",
                    durationMs = item.optLong("duration").takeIf { it > 0 }
                        ?: item.optLong("dt"),
                )
            )
        }
        return result
    }
}

/** 一条网易云搜索结果的精简表示 */
data class NeteaseSong(
    val id: Long,
    val title: String,
    val artists: List<String>,
    val album: String,
    val durationMs: Long,
)

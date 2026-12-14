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
import code.name.monkey.retromusic.hud.HudLyricLoader
import code.name.monkey.retromusic.model.Song
import code.name.monkey.retromusic.network.netease.NeteaseLyricsApi
import code.name.monkey.retromusic.network.netease.NeteaseMatcher
import code.name.monkey.retromusic.util.PreferenceUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * 「当前歌曲没有歌词」时自动去网易云找一份，下载后落盘。
 *
 * 设计约束：
 * - 只在**确实没有任何本地来源**时才联网，避免覆盖用户自己放的 lrc；
 * - 同一首歌只并发一次，失败后冷却一段时间再试，防止每次切歌都打网络；
 * - 全流程可失败：没网、接口改版、匹配分数不够，都只是「没有词」，不打扰播放；
 * - 匹配宁可失败也不将就，错配的歌词比没有歌词更影响体验。
 */
object OnlineLyricsFiller {

    /** 失败后的冷却时间，期间不再请求同一首歌 */
    private const val RETRY_COOLDOWN_MS = 6 * 60 * 60 * 1000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlight: MutableSet<Long> =
        java.util.Collections.newSetFromMap(ConcurrentHashMap<Long, Boolean>())
    private val lastAttemptAt = ConcurrentHashMap<Long, Long>()

    /**
     * 必要时联网补齐歌词。
     *
     * 所有检查都在后台线程完成；[onFinished] 在主线程回调，success 表示本次真的下载并保存了歌词。
     */
    fun fillIfMissing(
        context: Context,
        song: Song,
        force: Boolean = false,
        onFinished: ((Boolean) -> Unit)? = null,
    ) {
        if (song.id <= 0L) return
        if (!force && !PreferenceUtil.onlineLyricsMatch) return
        if (song.title.isBlank()) return

        val appContext = context.applicationContext
        // 快速路径：手动关联过、已有缓存，直接跳过
        if (LyricsBindingStore.isBound(appContext, song.id)) return
        if (LyricsOnlineCache.has(appContext, song.id)) return
        if (!inFlight.add(song.id)) return

        scope.launch {
            var success = false
            try {
                // 本地已经有词（同目录/统一目录/内嵌）就不联网
                if (!force && LyricsResolver.hasLocalLyrics(appContext, song)) return@launch

                val last = lastAttemptAt[song.id]
                val now = System.currentTimeMillis()
                if (!force && last != null && now - last < RETRY_COOLDOWN_MS) return@launch

                lastAttemptAt[song.id] = now
                success = fetchAndSave(appContext, song)
            } catch (t: Throwable) {
                // 网络/解析/磁盘任何错误都静默，最多就是没有歌词
                success = false
            } finally {
                inFlight.remove(song.id)
                if (success) {
                    withContext(Dispatchers.Main) { onFinished?.invoke(true) }
                }
            }
        }
    }

    private suspend fun fetchAndSave(context: Context, song: Song): Boolean {
        val keyword = NeteaseMatcher.searchKeyword(song.title, song.artistName)
        if (keyword.isBlank()) return false

        val songs = NeteaseLyricsApi.search(keyword, limit = 10)
        val match = NeteaseMatcher.pick(
            title = song.title,
            artist = song.artistName,
            durationMs = song.duration,
            candidates = songs,
        ) ?: return false

        val lyric = NeteaseLyricsApi.lyric(match.id) ?: return false
        val cleaned = cleanCredits(lyric)
        // 没有时间轴的纯文本词对 HUD/滚动歌词没意义，丢掉
        if (HudLyricLoader.parse(cleaned).isEmpty()) return false

        return LyricsOnlineCache.write(context, song.id, cleaned)
    }

    private val TIME_PREFIX = Regex("""^(\[\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?])+""")

    /** 在线歌词开头的制作信息（作词/作曲/编曲…）不是歌词，HUD 上会滚一堆人名 */
    private val CREDIT = Regex(
        "^\\s*(作词|作曲|编曲|制作人|和声|吉他|贝斯|鼓|录音|混音|母带|出品|监制|统筹|发行|词|曲)\\s*[:：]"
    )

    /**
     * 去掉制作信息行。只用于在线下载的词，用户本地的文件原样保留。
     */
    fun cleanCredits(raw: String): String = raw.lineSequence()
        .filterNot { line ->
            val content = TIME_PREFIX.replace(line, "").trim()
            content.isNotEmpty() && CREDIT.containsMatchIn(content)
        }
        .joinToString("\n")

    /** 手动重试时清掉冷却记录，让下一次请求立即发出 */
    fun clearCooldown(songId: Long) {
        lastAttemptAt.remove(songId)
    }
}

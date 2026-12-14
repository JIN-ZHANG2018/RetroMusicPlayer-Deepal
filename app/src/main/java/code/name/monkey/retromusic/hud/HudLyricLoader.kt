/*
 * Copyright (c) 2020 Hemanth Savarla.
 *
 * Licensed under the GNU General Public License v3
 *
 * This is free software: you can redistribute it and/or modify it under the
 * terms of the GNU General Public License as published by the Free Software
 * Foundation either version 3 of the License, or (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 */
package code.name.monkey.retromusic.hud

import android.content.Context
import code.name.monkey.retromusic.lyrics.LyricsResolver
import code.name.monkey.retromusic.model.Song
import java.util.regex.Pattern

/**
 * 一行同步歌词。
 */
data class HudLyricLine(
    val time: Long,
    val text: String,
)

/**
 * HUD 专用歌词加载与解析。
 *
 * 与播放界面的 LrcView 不同，HUD 只需要「按时间点取当前行」这一件事，
 * 因此这里保持极简：不复用 LrcView 的布局/动画管线，避免把整个视图体系拖进悬浮窗。
 *
 * 歌词来源由 [LyricsResolver] 统一决定（手动关联 > 同目录 > 统一目录 > 内嵌），
 * 保证 HUD 与播放页看到的是同一份词。
 */
object HudLyricLoader {

    /**
     * 匹配 [mm:ss.xx] / [mm:ss.xxx]，也兼容没有毫秒的 [mm:ss]
     * 和用冒号分隔毫秒的 [mm:ss:xx]。不同来源的 LRC 格式差别很大，
     * 只认最标准的那种会让一半歌「有词却不出」。
     */
    private val PATTERN_LINE =
        Pattern.compile("((\\[\\d{1,3}:\\d{1,2}(?:[.:]\\d{1,3})?])+)(.*)")
    private val PATTERN_TIME =
        Pattern.compile("\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?]")

    /**
     * 加载指定歌曲的同步歌词，失败返回空列表。
     * 注意：可能触发文件 IO，请在后台线程调用。
     */
    fun load(context: Context, song: Song): List<HudLyricLine> {
        val raw = loadRaw(context, song) ?: return emptyList()
        return parse(raw)
    }

    /**
     * 只取原始 LRC 文本，不做解析。
     *
     * 「HUD 歌词」走的是把整段 LRC 交给车机、由车机自己滚动的路子，
     * 所以需要未经处理的原文；用解析后的行列表反而会丢掉时间轴。
     * 注意：可能触发文件 IO，请在后台线程调用。
     */
    fun loadRaw(context: Context, song: Song): String? =
        LyricsResolver.loadRaw(context, song)

    /**
     * 解析 LRC 文本。同时间戳的多行（通常是翻译）会被合并成一行，
     * 因为 HUD 上希望一眼能读到双语对照。
     */
    fun parse(raw: String): List<HudLyricLine> {
        val text = raw.removePrefix("\uFEFF")
        val merged = LinkedHashMap<Long, StringBuilder>()

        for (line in text.split("\n")) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue

            val lineMatcher = PATTERN_LINE.matcher(trimmed)
            if (!lineMatcher.matches()) continue

            val times = lineMatcher.group(1) ?: continue
            val content = (lineMatcher.group(3) ?: "").trim()
            if (content.isEmpty()) continue

            val timeMatcher = PATTERN_TIME.matcher(times)
            while (timeMatcher.find()) {
                val min = timeMatcher.group(1)?.toLongOrNull() ?: continue
                val sec = timeMatcher.group(2)?.toLongOrNull() ?: continue
                val msRaw = timeMatcher.group(3) ?: ""
                var ms = msRaw.toLongOrNull() ?: 0L
                // 不同来源毫秒位数不一致，统一归一到毫秒
                when (msRaw.length) {
                    1 -> ms *= 100
                    2 -> ms *= 10
                }
                val time = min * 60_000L + sec * 1_000L + ms

                val builder = merged.getOrPut(time) { StringBuilder() }
                if (builder.isNotEmpty()) builder.append('\n')
                builder.append(content)
            }
        }

        if (merged.isEmpty()) return emptyList()

        return merged.entries
            .sortedBy { it.key }
            .map { HudLyricLine(it.key, it.value.toString()) }
    }

    /**
     * 根据播放进度找到当前应该显示的行下标，找不到返回 -1。
     */
    fun indexAt(lines: List<HudLyricLine>, positionMs: Long): Int {
        if (lines.isEmpty()) return -1
        var low = 0
        var high = lines.size - 1
        var result = -1
        while (low <= high) {
            val mid = (low + high) / 2
            if (lines[mid].time <= positionMs) {
                result = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return result
    }
}

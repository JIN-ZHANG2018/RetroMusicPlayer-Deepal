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

/**
 * 本地歌曲 → 网易云候选的匹配打分。
 *
 * 自动匹配最怕「差不多就贴上去」：同名翻唱、伴奏、live 版一旦错配，
 * 用户看到的是根本不搭的词，比没有词更糟。所以这里宁缺毋滥：
 * 标题必须高度一致，歌手对不上要重罚，时长差太大直接淘汰。
 */
object NeteaseMatcher {

    /** 低于这个分数就当没匹配到 */
    const val MIN_SCORE = 55

    private val BRACKETS = listOf(
        Regex("""\([^)]*\)"""),
        Regex("""（[^）]*）"""),
        Regex("""\[[^]]*]"""),
        Regex("""【[^】]*】"""),
    )

    /** 这些词出现在候选里而本地标题没有，多半是伴奏/纯音乐，别贴上去 */
    private val SUSPICIOUS_SUFFIX = listOf(
        "伴奏", "纯音乐", "instrumental", "karaoke", "off vocal", "无人声"
    )

    fun pick(
        title: String,
        artist: String,
        durationMs: Long,
        candidates: List<NeteaseSong>,
    ): NeteaseSong? = candidates
        .map { it to score(title, artist, durationMs, it) }
        .filter { it.second >= MIN_SCORE }
        .maxByOrNull { it.second }
        ?.first

    fun score(
        title: String,
        artist: String,
        durationMs: Long,
        candidate: NeteaseSong,
    ): Int {
        val localTitle = normalize(title)
        val remoteTitle = normalize(candidate.title)
        if (localTitle.isEmpty() || remoteTitle.isEmpty()) return 0

        var score = when {
            localTitle == remoteTitle -> 60
            // 互相包含但长度差太多时不可信（"夜曲" vs "夜曲 2020 重制版"）
            localTitle.contains(remoteTitle) || remoteTitle.contains(localTitle) -> 32
            else -> return 0
        }

        // 伴奏/纯音乐候选：本地标题没有同类标记就不认
        val localLower = title.lowercase()
        val remoteLower = candidate.title.lowercase()
        val hasSuspicious = SUSPICIOUS_SUFFIX.any { remoteLower.contains(it) }
        if (hasSuspicious && SUSPICIOUS_SUFFIX.none { localLower.contains(it) }) {
            score -= 45
        }

        // 歌手
        val localArtist = normalize(artist)
        if (localArtist.isNotEmpty() && candidate.artists.isNotEmpty()) {
            val hit = candidate.artists.any { remote ->
                val r = normalize(remote)
                r.isNotEmpty() && (r == localArtist || r.contains(localArtist) || localArtist.contains(r))
            }
            score += if (hit) 25 else -20
        }

        // 时长（毫秒）。差 2 秒内几乎可以确定是同一录音
        if (durationMs > 0 && candidate.durationMs > 0) {
            val diff = kotlin.math.abs(durationMs - candidate.durationMs)
            score += when {
                diff <= 2_000 -> 15
                diff <= 5_000 -> 8
                diff <= 10_000 -> 2
                diff >= 30_000 -> -25
                else -> 0
            }
        }

        return score
    }

    /** 去掉版本后缀、标点、空格，统一全角半角，便于比较 */
    fun normalize(raw: String): String {
        if (raw.isBlank()) return ""
        var s = raw.lowercase()
        BRACKETS.forEach { s = s.replace(it, " ") }

        // feat. / ft. 后面的合作歌手不算标题
        s = Regex("""\b(feat|ft)\.?\s.*$""").replace(s, " ")

        s = s.replace("＆", "&")
        s = s.replace(Regex("""[\s\-_·•.,，、/\\|'"“”‘’!！?？:：;；]"""), "")
        s = s.replace(Regex("""[（(][^）)]*[）)]"""), "")
        return s.trim()
    }

    /** 组合出搜索关键词：标题优先，歌手作为补充 */
    fun searchKeyword(title: String, artist: String): String {
        val t = title.trim()
        val a = artist.trim()
        return when {
            t.isEmpty() -> a
            a.isEmpty() -> t
            else -> "$t $a"
        }
    }
}

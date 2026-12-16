/*
 * Copyright (c) 2020 Hemanth Savarla.
 *
 * Licensed under the GNU General Public License v3
 *
 * This is free software: you can redistribute it and/or modify it under the terms
 * of the GNU General Public License as published by the Free Software Foundation
 * either version 3 of the License, or (at your option) any later version.
 *
 */
package code.name.monkey.retromusic.hud

/**
 * 歌词文本缓存。
 *
 * 读取歌词要做文件 IO，而推送线程每 250ms 就会问一次「现在该显示哪一句」，
 * 所以这里做一层状态机：同一首歌只读一次，读到后缓存解析结果。
 *
 * 但「只读一次」不能等于「一次失败就永远没有歌词」——车机上两种情况很容易发生：
 * 1. 服务正在被系统重建，加载协程被取消，`loading` 卡在 true 上永远不结束；
 * 2. U 盘/SD 卡刚挂载、曲库刚重扫完，第一次读的时候文件还读不到。
 * 两种都会让这首歌在本次运行期间再也等不到歌词帧（车机显示连接正常却没词）。
 * 因此这里给「加载中」加了超时、「读到空」加了有限次重试。
 */
object LyricCastCache {

    /** 一次加载最多等这么久，超时视为卡死，允许再发一次 */
    private const val LOAD_TIMEOUT_MS = 8_000L

    /** 读到空词后隔多久再试一次（可能只是文件当时读不到） */
    private const val EMPTY_RETRY_DELAY_MS = 15_000L

    /** 空词最多重试几次，避免真正无词的歌被反复 IO */
    private const val MAX_EMPTY_RETRIES = 3

    /** 便于单测注入时钟 */
    internal var clock: () -> Long = System::currentTimeMillis

    private var songId: Long = -1L
    private var raw: String? = null
    private var loaded = false
    private var loading = false
    private var loadingStartedAt = 0L
    private var emptyRetries = 0
    private var lastEmptyAt = 0L

    /**
     * 解析后的时间轴行。
     *
     * 逐句投递时每 300ms 就要查一次「当前是哪一句」，若每次都重新解析整段 LRC，
     * 一首 5 分钟的歌就是上千次正则匹配，完全没有必要——读到歌词时解析一次即可。
     */
    private var parsedLines: List<HudLyricLine> = emptyList()

    /** 已加载完成时返回歌词文本（无歌词返回空串），未加载返回 null */
    @Synchronized
    fun rawFor(id: Long): String? = if (loaded && songId == id) raw else null

    @Synchronized
    fun isLoaded(id: Long): Boolean = loaded && songId == id

    @Synchronized
    fun needsLoad(id: Long): Boolean {
        if (songId != id) return true
        if (loading) {
            // 协程被取消时不会有人来 finishLoad，只能靠超时把它判死
            return clock() - loadingStartedAt >= LOAD_TIMEOUT_MS
        }
        if (!loaded) return true
        if (!raw.isNullOrEmpty()) return false
        if (emptyRetries >= MAX_EMPTY_RETRIES) return false
        return clock() - lastEmptyAt >= EMPTY_RETRY_DELAY_MS
    }

    @Synchronized
    fun beginLoad(id: Long) {
        if (songId != id) {
            songId = id
            raw = null
            loaded = false
            emptyRetries = 0
            lastEmptyAt = 0L
            parsedLines = emptyList()
        }
        loading = true
        loadingStartedAt = clock()
    }

    @Synchronized
    fun finishLoad(id: Long, text: String) {
        if (songId != id) return
        loading = false
        loadingStartedAt = 0L
        raw = text
        // 解析放在这里做一次，后续逐句查询只做二分查找
        parsedLines = if (text.isEmpty()) emptyList() else HudLyricLoader.parse(text)
        loaded = true
        if (text.isEmpty()) {
            emptyRetries++
            lastEmptyAt = clock()
        } else {
            emptyRetries = 0
        }
    }

    /**
     * 加载被中断（协程取消、服务销毁）时调用，允许下一拍重来。
     * 不这么做的话 `loading` 会一直是 true，这首歌到进程结束都没有歌词。
     */
    @Synchronized
    fun abandonLoad(id: Long) {
        if (songId != id) return
        loading = false
        loadingStartedAt = 0L
    }

    /**
     * 取播放进度对应的那一句歌词，用于填进 MediaMetadata 的歌名字段。
     *
     * 返回 null 表示这首歌没有可用的同步歌词（或还没读出来），调用方应保留原始歌名。
     */
    @Synchronized
    fun currentLineAt(id: Long, positionMs: Long): String? {
        if (songId != id || !loaded) return null
        if (parsedLines.isEmpty()) return null
        val index = HudLyricLoader.indexAt(parsedLines, positionMs)
        // 前奏尚未到第一句时也返回开头第一句可视歌词，避免 HUD 开头无内容
        val effective = if (index >= 0 && isVisibleLyric(parsedLines[index].text)) {
            index
        } else {
            val from = if (index < 0) 0 else index + 1
            (from until parsedLines.size)
                .firstOrNull { isVisibleLyric(parsedLines[it].text) }
                ?: (0 until parsedLines.size)
                    .firstOrNull { isVisibleLyric(parsedLines[it].text) }
                ?: -1
        }
        if (effective < 0) return null
        return parsedLines[effective].text
    }

    /**
     * 取「当前句 + 下一句」。
     *
     * 深蓝车机的 HUD 协议一次要这两句：它自己不做滚动动画，
     * 拿到两句按自己的时钟切换。所以这里必须一起给。
     *
     * 返回 null 表示这首歌没有同步歌词（或还没读出来）。
     * 前奏尚未到第一句时返回开头两句（而不是把当前句给空串），
     * 避免车机 HUD 在开头几秒无歌词；最后一句之后第二句为空串。
     */
    @Synchronized
    fun linePairAt(id: Long, positionMs: Long): Pair<String, String>? {
        if (songId != id || !loaded) return null
        if (parsedLines.isEmpty()) return null

        val firstVisible = parsedLines.indexOfFirst { isVisibleLyric(it.text) }
        if (firstVisible < 0) return "" to ""

        val rawIndex = HudLyricLoader.indexAt(parsedLines, positionMs)
        val currentIndex = when {
            rawIndex < 0 -> firstVisible
            isVisibleLyric(parsedLines[rawIndex].text) -> rawIndex
            else -> (rawIndex + 1 until parsedLines.size)
                .firstOrNull { isVisibleLyric(parsedLines[it].text) }
                ?: (rawIndex - 1 downTo 0)
                    .firstOrNull { isVisibleLyric(parsedLines[it].text) }
                ?: firstVisible
        }
        val nextIndex = (currentIndex + 1 until parsedLines.size)
            .firstOrNull { isVisibleLyric(parsedLines[it].text) }
        return parsedLines[currentIndex].text to
            (nextIndex?.let { parsedLines[it].text } ?: "")
    }

    /** 一行歌词是否至少包含一段非空白文字（双语歌词用 \n 合并） */
    private fun isVisibleLyric(text: String): Boolean =
        text.split('\n').any { it.isNotBlank() }

    /** 设置页展示用：已解析出多少行同步歌词（未加载返回 0） */
    @Synchronized
    fun lineCount(id: Long): Int = if (songId == id && loaded) parsedLines.size else 0

    /** 开关被重新打开时清空，强制下一首歌重新读取 */
    @Synchronized
    fun reset() {
        songId = -1L
        raw = null
        parsedLines = emptyList()
        loaded = false
        loading = false
        loadingStartedAt = 0L
        emptyRetries = 0
        lastEmptyAt = 0L
    }
}

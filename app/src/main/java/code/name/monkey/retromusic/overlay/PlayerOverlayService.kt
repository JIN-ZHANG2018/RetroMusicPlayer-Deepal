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
package code.name.monkey.retromusic.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.hud.HudLyricLine
import code.name.monkey.retromusic.hud.HudLyricLoader
import code.name.monkey.retromusic.model.Song
import code.name.monkey.retromusic.service.MusicService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * 车机中控屏上的「播放控制悬浮窗」。
 *
 * 和 [code.name.monkey.retromusic.hud.HudOverlayService]（投 AR-HUD 的纯文字层）是两套东西：
 * 这一个要接收触摸、要有一排控制按钮，所以窗口**不能**是 NOT_TOUCHABLE，
 * 尺寸也必须贴着内容走——否则透明的窗口矩形会把车机桌面的点击全部吃掉。
 *
 * 数据来源就是自家的 [MusicService]（同一进程内绑定），不需要 MediaSession 全局监听。
 */
class PlayerOverlayService : Service(), PlayerOverlayRootView.Callbacks {

    companion object {
        private const val TAG = "PlayerOverlayService"

        const val ACTION_START = "code.name.monkey.retromusic.overlay.START"
        const val ACTION_STOP = "code.name.monkey.retromusic.overlay.STOP"
        const val ACTION_REFRESH = "code.name.monkey.retromusic.overlay.REFRESH"

        /** 进度与歌词的刷新间隔；200ms 对歌词换行足够，也不会明显耗电 */
        private const val TICK_MS = 200L

        /** 前奏尚未到第一句歌词时，预览开头几句且不高亮任何行 */
        private const val PRELUDE_INDEX = -2

        private const val CHANNEL_ID = "player_overlay"
        private const val NOTIFICATION_ID = 0x5057

        fun start(context: Context) {
            val intent = Intent(context, PlayerOverlayService::class.java).setAction(ACTION_START)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, PlayerOverlayService::class.java).setAction(ACTION_STOP)
            runCatching { context.startService(intent) }
        }

        fun refresh(context: Context) {
            val intent = Intent(context, PlayerOverlayService::class.java).setAction(ACTION_REFRESH)
            runCatching { ContextCompat.startForegroundService(context, intent) }
                .onFailure { runCatching { context.startService(intent) } }
        }

        fun canDrawOverlays(context: Context): Boolean = Settings.canDrawOverlays(context)

        /**
         * 冷启动恢复。与 HUD 那套同理：进程被回收后必须自己把窗口拉回来，
         * 否则用户开关明明是开的却看不到悬浮窗。
         */
        fun restoreIfEnabled(context: Context) {
            val cfg = PlayerOverlayConfigStore.load(context)
            if (!cfg.enabled) return
            if (!canDrawOverlays(context)) return
            runCatching { start(context) }
        }
    }

    private var windowManager: WindowManager? = null
    private var rootView: PlayerOverlayRootView? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private var config: PlayerOverlayConfig = PlayerOverlayConfig()
    private var palette: OverlayPalette = OverlayPalette.DARK

    private var lyrics: List<HudLyricLine> = emptyList()
    private var currentIndex = -1
    private var loadedSongId = Long.MIN_VALUE
    private var lyricsAvailable = false

    private var musicService: MusicService? = null
    private var isBound = false

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var loadJob: Job? = null

    private val handler = Handler(Looper.getMainLooper())

    private var dragging = false
    private var dragStartX = 0
    private var dragStartY = 0

    private val ticker = object : Runnable {
        override fun run() {
            syncContent()
            handler.postDelayed(this, TICK_MS)
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            musicService = (binder as? MusicService.MusicBinder)?.service
            isBound = true
            loadedSongId = Long.MIN_VALUE
            syncContent()
            refreshStaticState()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            musicService = null
            isBound = false
        }
    }

    private val applyConfigRunnable = Runnable { applyConfig(PlayerOverlayConfigStore.load(this)) }

    /**
     * 拖动结束会单独写 x/y，这里必须忽略：否则松手的瞬间会触发一次
     * 完整的 applyConfig → updateViewLayout，窗口会「弹」一下。
     */
    private val prefListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == PlayerOverlayConfigStore.KEY_X || key == PlayerOverlayConfigStore.KEY_Y) {
                return@OnSharedPreferenceChangeListener
            }
            handler.removeCallbacks(applyConfigRunnable)
            handler.post(applyConfigRunnable)
        }

    private val metaReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                MusicService.META_CHANGED -> syncContent(forceReload = true)
                MusicService.PLAY_STATE_CHANGED,
                MusicService.REPEAT_MODE_CHANGED,
                MusicService.SHUFFLE_MODE_CHANGED -> refreshStaticState()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        config = PlayerOverlayConfigStore.load(this)
        palette = resolvePalette()

        createNotificationChannel()
        PlayerOverlayConfigStore.registerListener(this, prefListener)

        val filter = IntentFilter().apply {
            addAction(MusicService.META_CHANGED)
            addAction(MusicService.PLAY_STATE_CHANGED)
            addAction(MusicService.REPEAT_MODE_CHANGED)
            addAction(MusicService.SHUFFLE_MODE_CHANGED)
        }
        LocalBroadcastManager.getInstance(this).registerReceiver(metaReceiver, filter)

        bindMusicService()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        runCatching { startForeground(NOTIFICATION_ID, buildNotification()) }

        when (intent?.action) {
            ACTION_STOP -> {
                hideOverlay()
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_REFRESH -> {
                applyConfig(PlayerOverlayConfigStore.load(this))
                syncContent(forceReload = true)
                if (!config.enabled) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                return START_STICKY
            }
        }

        config = PlayerOverlayConfigStore.load(this)
        palette = resolvePalette()
        if (config.enabled && canDrawOverlays(this)) {
            showOverlay()
            restartTicker()
        } else {
            hideOverlay()
            if (!config.enabled) {
                stopSelf()
                return START_NOT_STICKY
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ------------------------------------------------------------ 窗口

    private fun bindMusicService() {
        if (isBound) return
        runCatching {
            bindService(Intent(this, MusicService::class.java), connection, Context.BIND_AUTO_CREATE)
        }
    }

    private fun showOverlay() {
        if (rootView != null) return
        val wm = windowManager ?: return

        val view = PlayerOverlayRootView(this).apply {
            callbacks = this@PlayerOverlayService
            applyStyle(config, palette)
            setLyricsAvailable(lyricsAvailable)
        }
        val params = buildParams()

        runCatching {
            wm.addView(view, params)
            rootView = view
            layoutParams = params
            // 新视图需要重新填入标题/封面/歌词
            loadedSongId = Long.MIN_VALUE
            currentIndex = -1
        }.onFailure { t ->
            rootView = null
            layoutParams = null
            Log.e(TAG, "addView 失败，播放悬浮窗未能显示", t)
            handler.post {
                runCatching {
                    Toast.makeText(
                        applicationContext,
                        getString(R.string.player_overlay_failed, t.message ?: t.javaClass.simpleName),
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }
    }

    private fun hideOverlay() {
        handler.removeCallbacks(ticker)
        val wm = windowManager ?: return
        rootView?.let { runCatching { wm.removeView(it) } }
        rootView = null
        layoutParams = null
    }

    private fun buildParams(): WindowManager.LayoutParams {
        @Suppress("DEPRECATION")
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_PHONE
        }

        // 注意：这里**没有** FLAG_NOT_TOUCHABLE —— 按钮要能点。
        // FLAG_NOT_FOCUSABLE 仍然要有，否则悬浮窗会抢走输入法/按键焦点。
        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

        val width = resolveWidth()
        val maxX = (screenWidth() - width).coerceAtLeast(0)

        return WindowManager.LayoutParams(
            width,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            flags,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = config.x.coerceIn(0, maxX)
            y = config.y.coerceAtLeast(0)
        }
    }

    /**
     * 窗口宽度。
     *
     * 宽度必须是一个确定值：WRAP_CONTENT 会让 LinearLayout 撑到屏幕宽，
     * MATCH_PARENT 更是直接把整条横带变成触摸区。两者都会让桌面点不动。
     */
    private fun resolveWidth(): Int {
        val screen = screenWidth()
        if (config.alignWidgetWidth) {
            // 原车桌面音乐控件宽度：dimen/mega_slice_music_width = dp_580
            val widgetWidth = (PlayerOverlayConfig.ORIGINAL_WIDGET_WIDTH_DP *
                resources.displayMetrics.density).roundToInt()
            return widgetWidth.coerceIn(dp(PlayerOverlayConfig.MIN_WIDTH_DP), screen)
        }
        val configured = if (config.widthPx > 0) {
            config.widthPx
        } else {
            (screen * PlayerOverlayConfig.AUTO_WIDTH_RATIO).roundToInt()
        }
        return configured.coerceIn(dp(PlayerOverlayConfig.MIN_WIDTH_DP), screen)
    }

    private fun applyConfig(newConfig: PlayerOverlayConfig) {
        val previous = config
        config = newConfig
        palette = resolvePalette()

        if (!config.enabled || !canDrawOverlays(this)) {
            hideOverlay()
            if (!config.enabled) stopSelf()
            return
        }

        val view = rootView
        val wm = windowManager
        if (view == null || wm == null) {
            showOverlay()
            restartTicker()
            return
        }

        view.applyStyle(config, palette)

        // 拖动过程中不改窗口参数，否则会和手指抢位置
        if (!dragging) {
            val params = layoutParams ?: buildParams()
            val width = resolveWidth()
            params.width = width
            params.x = params.x.coerceIn(0, (screenWidth() - width).coerceAtLeast(0))
            params.y = params.y.coerceAtLeast(0)
            runCatching { wm.updateViewLayout(view, params) }
            layoutParams = params
        }

        if (previous.lineCount != config.lineCount) currentIndex = -1

        refreshStaticState()
        syncContent()
        restartTicker()
    }

    private fun restartTicker() {
        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }

    // ------------------------------------------------------------ 内容刷新

    /**
     * 每 200ms 调用一次：更新进度、播放图标、歌词窗口。
     */
    private fun syncContent(forceReload: Boolean = false) {
        val view = rootView ?: return
        val service = musicService

        if (service == null) {
            view.setTitle(getString(R.string.player_overlay_no_song))
            view.lyricsView.clear()
            view.setLyricsAvailable(false)
            lyrics = emptyList()
            lyricsAvailable = false
            currentIndex = -1
            return
        }

        val song = runCatching { service.currentSong }.getOrNull()
        if (song == null || song.id == -1L) {
            view.setTitle(getString(R.string.player_overlay_no_song))
            view.lyricsView.clear()
            view.setLyricsAvailable(false)
            lyrics = emptyList()
            lyricsAvailable = false
            currentIndex = -1
            val hadSong = loadedSongId != Long.MIN_VALUE
            loadedSongId = Long.MIN_VALUE
            if (hadSong) view.setCover(null)
            view.setProgress(0f)
            return
        }

        if (forceReload || song.id != loadedSongId) {
            loadedSongId = song.id
            view.setTitle(buildTitle(song))
            view.setCover(song)
            reloadLyrics(song)
        }

        val playing = runCatching { service.isPlaying }.getOrDefault(false)
        view.setPlayIcon(playing)

        val position = runCatching { service.songProgressMillis }.getOrDefault(0)
        val duration = runCatching { service.songDurationMillis }.getOrDefault(0)
        view.setProgress(if (duration > 0) position.toFloat() / duration else 0f)

        // 关闭歌词展示或当前歌曲没有可用歌词时，内容区由 RootView 显示「专辑封面 + 歌名」
        if (!config.showLyrics || !lyricsAvailable) return

        if (lyrics.isEmpty()) {
            view.lyricsView.clear()
            currentIndex = -1
            return
        }

        val index = HudLyricLoader.indexAt(lyrics, position.toLong())
        if (index < 0) {
            // 前奏阶段还没到第一句歌词（例如第一句在 00:16）：
            // 不要清空留白，先把开头几句歌词显示出来，但不提前高亮当前行。
            // currentIndex = -2 标记「当前正在显示前奏预览」，避免每 200ms 重设一遍
            if (currentIndex == PRELUDE_INDEX && view.lyricsView.hasContent()) return
            val firstVisible = lyrics.indexOfFirst { isVisibleLyric(it.text) }
            if (firstVisible < 0) {
                view.lyricsView.clear()
                currentIndex = -1
                return
            }
            val count = config.lineCount.coerceIn(
                PlayerOverlayConfig.MIN_LINES,
                PlayerOverlayConfig.MAX_LINES,
            )
            val start = if (isVisibleLyric(lyrics[0].text)) 0 else firstVisible
            val end = (start + count).coerceAtMost(lyrics.size)
            val window = ArrayList<String>(end - start)
            for (i in start until end) window.add(lyrics[i].text)
            if (window.none { isVisibleLyric(it) }) {
                view.lyricsView.clear()
                currentIndex = -1
                return
            }
            currentIndex = PRELUDE_INDEX
            view.lyricsView.setLines(window, -1)
            return
        }

        // 当前行是空行（LRC 里连续空行/间奏占位）时，向下跳到后面第一行非空歌词；
        // 后面没有就往前找，保证显示的窗口里至少有一行可见歌词
        val displayIndex = resolveVisibleLine(index)
        if (displayIndex < 0) {
            view.lyricsView.clear()
            currentIndex = -1
            return
        }
        if (displayIndex == currentIndex && view.lyricsView.hasContent()) return

        currentIndex = displayIndex
        val count = config.lineCount.coerceIn(
            PlayerOverlayConfig.MIN_LINES,
            PlayerOverlayConfig.MAX_LINES,
        )
        // 当前行尽量居中：奇数行严格居中，偶数行落在上半
        val start = (displayIndex - (count - 1) / 2)
            .coerceIn(0, (lyrics.size - count).coerceAtLeast(0))
        val end = (start + count).coerceAtMost(lyrics.size)
        if (start >= end) {
            view.lyricsView.clear()
            return
        }

        val window = ArrayList<String>(end - start)
        for (i in start until end) window.add(lyrics[i].text)
        if (window.none { isVisibleLyric(it) }) {
            view.lyricsView.clear()
            currentIndex = -1
            return
        }
        view.lyricsView.setLines(window, (displayIndex - start).coerceIn(0, window.size - 1))
    }

    /** 一行歌词是否至少包含一段非空白文字（双语歌词用 \n 合并） */
    private fun isVisibleLyric(text: String): Boolean =
        text.split('\n').any { it.isNotBlank() }

    /** 当前行是空行时跳到最近的非空歌词行，优先向后找（空行之后的歌词） */
    private fun resolveVisibleLine(index: Int): Int {
        if (index !in lyrics.indices) return -1
        if (isVisibleLyric(lyrics[index].text)) return index
        for (i in index + 1 until lyrics.size) {
            if (isVisibleLyric(lyrics[i].text)) return i
        }
        for (i in index - 1 downTo 0) {
            if (isVisibleLyric(lyrics[i].text)) return i
        }
        return -1
    }

    private fun buildTitle(song: Song): String {
        val artist = song.artistName.trim()
        return if (artist.isEmpty() || artist.equals("<unknown>", ignoreCase = true)) {
            song.title
        } else {
            "${song.title} - $artist"
        }
    }

    private fun reloadLyrics(song: Song) {
        loadJob?.cancel()
        lyrics = emptyList()
        lyricsAvailable = false
        currentIndex = -1
        rootView?.lyricsView?.clear()
        rootView?.setLyricsAvailable(false)

        loadJob = scope.launch {
            val parsed = withContext(Dispatchers.IO) { HudLyricLoader.load(this@PlayerOverlayService, song) }
            if (loadedSongId != song.id) return@launch
            lyrics = parsed
            currentIndex = -1
            val available = parsed.any { isVisibleLyric(it.text) }
            lyricsAvailable = available
            rootView?.setLyricsAvailable(available)
            syncContent()
        }
    }

    /**
     * 只跟播放器状态有关的那些「静态」元素：播放键图标、循环图标。
     */
    private fun refreshStaticState() {
        val view = rootView ?: return
        val service = musicService ?: return
        view.setPlayIcon(runCatching { service.isPlaying }.getOrDefault(false))
        view.setModeIcon(
            OverlayPlayMode.from(
                shuffleOn = runCatching { service.shuffleMode != 0 }.getOrDefault(false),
                repeatMode = runCatching { service.repeatMode }
                    .getOrDefault(MusicService.REPEAT_MODE_NONE),
            ),
            currentPalette = palette,
        )
    }

    // ------------------------------------------------------------ 交互

    override fun onLockClicked() {
        config = config.copy(locked = !config.locked)
        PlayerOverlayConfigStore.save(this, config)
        rootView?.applyStyle(config, palette)
        val message = if (config.locked) {
            R.string.player_overlay_locked
        } else {
            R.string.player_overlay_unlocked
        }
        runCatching { Toast.makeText(this, message, Toast.LENGTH_SHORT).show() }
    }

    override fun onPreviousClicked() {
        runCatching { musicService?.playPreviousSong(false) }
        handler.postDelayed({ refreshStaticState() }, 120L)
    }

    override fun onPlayPauseClicked() {
        val service = musicService ?: return
        runCatching {
            if (service.isPlaying) service.pause() else service.play()
        }
        rootView?.setPlayIcon(runCatching { service.isPlaying }.getOrDefault(false))
        handler.postDelayed({ refreshStaticState() }, 120L)
    }

    override fun onNextClicked() {
        runCatching { musicService?.playNextSong(false) }
        handler.postDelayed({ refreshStaticState() }, 120L)
    }

    /**
     * 循环按钮：四态轮换「不循环 → 列表 → 单曲 → 随机 → 不循环」。
     *
     * 前三档与原生 `cycleRepeatMode()` 完全一致，随机是悬浮窗多出来的一档
     * （原生把随机放在独立按钮上，车机悬浮窗只有一个按钮位，合并更省地方）。
     * 状态全部经 [MusicService.applyPlayMode] 下发，保证队列会被正确重建/还原。
     */
    override fun onModeClicked() {
        val service = musicService ?: return
        val current = OverlayPlayMode.from(
            shuffleOn = runCatching { service.shuffleMode != 0 }.getOrDefault(false),
            repeatMode = runCatching { service.repeatMode }
                .getOrDefault(MusicService.REPEAT_MODE_NONE),
        )
        val next = current.next()
        runCatching {
            when (next) {
                OverlayPlayMode.NONE -> service.applyPlayMode(
                    shuffle = false,
                    repeat = MusicService.REPEAT_MODE_NONE,
                )

                OverlayPlayMode.LIST -> service.applyPlayMode(
                    shuffle = false,
                    repeat = MusicService.REPEAT_MODE_ALL,
                )

                OverlayPlayMode.ONE -> service.applyPlayMode(
                    shuffle = false,
                    repeat = MusicService.REPEAT_MODE_THIS,
                )

                OverlayPlayMode.SHUFFLE -> service.applyPlayMode(
                    shuffle = true,
                    repeat = MusicService.REPEAT_MODE_ALL,
                )
            }
        }
        rootView?.setModeIcon(next, palette)
    }

    override fun onDrag(dx: Int, dy: Int) {
        val view = rootView ?: return
        val params = layoutParams ?: return
        if (!dragging) {
            dragging = true
            dragStartX = params.x
            dragStartY = params.y
        }
        val width = params.width
        val height = view.height.takeIf { it > 0 } ?: dp(180)
        val maxX = (screenWidth() - width).coerceAtLeast(0)
        val maxY = (screenHeight() - height).coerceAtLeast(0)

        params.x = (dragStartX + dx).coerceIn(0, maxX)
        params.y = (dragStartY + dy).coerceIn(0, maxY)
        runCatching { windowManager?.updateViewLayout(view, params) }
    }

    override fun onDragFinished() {
        val params = layoutParams ?: return
        dragging = false
        config = config.copy(x = params.x, y = params.y)
        PlayerOverlayConfigStore.savePosition(this, params.x, params.y)
    }

    override fun onCardClicked() {
        val intent = packageManager.getLaunchIntentForPackage(packageName) ?: return
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        runCatching { startActivity(intent) }
    }

    /**
     * 歌词 / 封面切换。
     *
     * 先就地改 UI 再落盘：落盘会触发配置监听，而监听是 post 到下一帧的，
     * 如果只等它，手指点下去会有一段「没反应」的空档。
     */
    override fun onContentModeClicked() {
        config = config.copy(showLyrics = !config.showLyrics)
        rootView?.applyStyle(config, palette)
        PlayerOverlayConfigStore.save(this, config)
        syncContent(forceReload = true)
    }

    // ------------------------------------------------------------ 通知与生命周期

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return

        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.player_overlay_notification_channel),
                NotificationManager.IMPORTANCE_MIN,
            ).apply {
                description = getString(R.string.player_overlay_notification_channel_desc)
                setShowBadge(false)
                enableLights(false)
                enableVibration(false)
            }
        )
    }

    private fun buildNotification(): Notification {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
            ?: Intent().setPackage(packageName)
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.player_overlay_notification_title))
            .setContentText(getString(R.string.player_overlay_notification_text))
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)

        // 跟随系统深浅色：与原车媒体插件一致，监听系统 uiMode（night 配置）的变化
        if (config.followSystemTheme) {
            val updated = resolvePalette(newConfig)
            if (updated != palette) {
                palette = updated
                rootView?.applyStyle(config, palette)
                refreshStaticState()
            }
        }

        // 车机横竖屏/分辨率切换后，原来的 x/y 可能已经在屏幕外
        handler.post {
            val view = rootView ?: return@post
            val params = layoutParams ?: return@post
            val width = resolveWidth()
            params.width = width
            params.x = params.x.coerceIn(0, (screenWidth() - width).coerceAtLeast(0))
            params.y = params.y.coerceIn(0, (screenHeight() - view.height).coerceAtLeast(0))
            runCatching { windowManager?.updateViewLayout(view, params) }
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        loadJob?.cancel()
        scope.cancel()
        hideOverlay()
        PlayerOverlayConfigStore.unregisterListener(this, prefListener)
        LocalBroadcastManager.getInstance(this).unregisterReceiver(metaReceiver)
        if (isBound) {
            runCatching { unbindService(connection) }
            isBound = false
        }
        musicService = null
        super.onDestroy()
    }

    // ------------------------------------------------------------ 尺寸与配色工具

    /**
     * 当前应使用的色板。
     *
     * 开启「跟随系统深浅色」时按系统 uiMode 的 night 标志选择，与原车媒体中心
     * （values / values-night 两套资源 + UiModeManager）的切色方式一致；
     * 关闭时退回用户手动选择的深/浅色。
     */
    private fun resolvePalette(configuration: Configuration = resources.configuration): OverlayPalette {
        val dark = if (config.followSystemTheme) {
            (configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
        } else {
            config.darkTheme
        }
        return OverlayPalette.of(dark)
    }

    private fun screenWidth(): Int = resources.displayMetrics.widthPixels

    private fun screenHeight(): Int = resources.displayMetrics.heightPixels

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).roundToInt()
}

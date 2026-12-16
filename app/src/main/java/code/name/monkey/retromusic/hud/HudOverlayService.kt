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
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.service.MusicService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * HUD 歌词悬浮层服务。
 *
 * 因为在同一个 App 内，这里**不需要** MediaSessionManager 全局监听：
 * 直接绑定到自家的 MusicService 拿歌名与播放进度，既准确又省电。
 *
 * 悬浮窗被放在「中控屏会被投影到 AR-HUD 的固定矩形区域」，
 * 位置 / 大小 / 字号 / 颜色全部由 [HudConfig] 决定，可在设置页实时调整。
 */
class HudOverlayService : Service() {

    companion object {
        private const val TAG = "HudOverlayService"

        const val ACTION_START = "code.name.monkey.retromusic.hud.START"
        const val ACTION_STOP = "code.name.monkey.retromusic.hud.STOP"
        const val ACTION_REFRESH = "code.name.monkey.retromusic.hud.REFRESH"

        /** 进度刷新间隔，HUD 上 200ms 足够顺滑且不费电 */
        private const val TICK_MS = 200L

        /** 前奏尚未到第一句歌词时，预览开头几句且不高亮任何行 */
        private const val PRELUDE_INDEX = -2

        private const val CHANNEL_ID = "hud_lyrics_overlay"
        private const val NOTIFICATION_ID = 0x4855

        fun start(context: Context) {
            val intent = Intent(context, HudOverlayService::class.java).setAction(ACTION_START)
            androidx.core.content.ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, HudOverlayService::class.java).setAction(ACTION_STOP)
            runCatching { context.startService(intent) }
        }

        fun refresh(context: Context) {
            val intent = Intent(context, HudOverlayService::class.java).setAction(ACTION_REFRESH)
            // 服务已在前台运行时用 startService 即可；否则走前台启动避免被拦
            runCatching {
                androidx.core.content.ContextCompat.startForegroundService(context, intent)
            }.onFailure {
                runCatching { context.startService(intent) }
            }
        }

        fun canDrawOverlays(context: Context): Boolean = Settings.canDrawOverlays(context)

        /**
         * 冷启动恢复。
         *
         * 用户开启过 HUD 且已授予悬浮窗权限时，把悬浮层重新拉起来。
         * 没有这一步的话，车机重启 / App 进程被回收后 HUD 永远不会自己出现，
         * 必须手动进设置页拨一次开关才行——这正是「装好了却看不到歌词」最常见的原因。
         */
        fun restoreIfEnabled(context: Context) {
            val cfg = HudConfigStore.load(context)
            if (!cfg.enabled) return
            if (!canDrawOverlays(context)) return
            runCatching {
                val intent = Intent(context, HudOverlayService::class.java)
                    .setAction(ACTION_START)
                androidx.core.content.ContextCompat.startForegroundService(context, intent)
            }
        }
    }

    private var windowManager: WindowManager? = null
    private var hudView: HudLyricsView? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private var config: HudConfig = HudConfig()
    private var lyrics: List<HudLyricLine> = emptyList()
    private var currentLineIndex = -1

    private var musicService: MusicService? = null
    private var isBound = false

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var loadJob: Job? = null

    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            syncLyricToProgress()
            handler.postDelayed(this, TICK_MS)
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            musicService = (binder as? MusicService.MusicBinder)?.service
            isBound = true
            reloadLyrics()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            musicService = null
            isBound = false
        }
    }

    /**
     * [HudConfigStore.save] 一次会写入十几个 key，SharedPreferences 的变更回调是
     * **逐 key 触发**的。如果每个回调都重新 applyConfig，拖动一格滑块就会重建十几次
     * 窗口布局。这里合并到下一帧统一处理。
     */
    private val applyConfigRunnable = Runnable {
        applyConfig(HudConfigStore.load(this))
    }

    private val prefListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            handler.removeCallbacks(applyConfigRunnable)
            handler.post(applyConfigRunnable)
        }

    private val metaReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            reloadLyrics()
        }
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        config = HudConfigStore.load(this)

        createNotificationChannel()
        HudConfigStore.registerListener(this, prefListener)

        val filter = IntentFilter().apply {
            addAction(MusicService.META_CHANGED)
            addAction(MusicService.PLAY_STATE_CHANGED)
        }
        LocalBroadcastManager.getInstance(this).registerReceiver(metaReceiver, filter)

        bindMusicService()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 先无条件进入前台，避免 startForegroundService 后未及时 startForeground 被系统判定超时
        runCatching { startForeground(NOTIFICATION_ID, buildNotification()) }

        when (intent?.action) {
            ACTION_STOP -> {
                hideOverlay()
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_REFRESH -> {
                applyConfig(HudConfigStore.load(this))
                reloadLyrics()
                if (!config.enabled) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                return START_STICKY
            }
        }

        config = HudConfigStore.load(this)
        if (config.enabled && canDrawOverlays(this)) {
            showOverlay()
            handler.removeCallbacks(ticker)
            handler.post(ticker)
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

    private fun bindMusicService() {
        if (isBound) return
        runCatching {
            val intent = Intent(this, MusicService::class.java)
            bindService(intent, connection, Context.BIND_AUTO_CREATE)
        }
    }

    private fun showOverlay() {
        if (hudView != null) return
        val wm = windowManager ?: return

        val view = HudLyricsView(this).apply { applyConfig(config) }
        val params = LayoutParamsBuilder.build(config)

        runCatching {
            wm.addView(view, params)
            hudView = view
            layoutParams = params
        }.onFailure { t ->
            hudView = null
            layoutParams = null
            // 这里原本是静默吞异常，导致「开了开关却什么都没出现」完全无从排查。
            // 车机上常见的失败原因：悬浮窗权限被 OEM 拦截、窗口类型不被允许。
            Log.e(TAG, "addView 失败，HUD 悬浮窗未能显示", t)
            handler.post {
                runCatching {
                    Toast.makeText(
                        applicationContext,
                        getString(
                            R.string.hud_overlay_failed,
                            t.message ?: t.javaClass.simpleName,
                        ),
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }
    }

    private fun hideOverlay() {
        val wm = windowManager ?: return
        hudView?.let { view ->
            runCatching { wm.removeView(view) }
        }
        hudView = null
        layoutParams = null
        handler.removeCallbacks(ticker)
    }

    /**
     * 应用新配置。
     *
     * 设置页拖动滑块时会高频触发，这里做**原地更新**而不是销毁重建，
     * 否则悬浮窗会持续闪烁。
     */
    private fun applyConfig(newConfig: HudConfig) {
        val lineCountChanged = newConfig.lineCount != config.lineCount
        config = newConfig

        if (!newConfig.enabled || !canDrawOverlays(this)) {
            hideOverlay()
            return
        }

        val view = hudView
        val wm = windowManager
        if (view == null || wm == null) {
            showOverlay()
        } else {
            view.applyConfig(newConfig)
            val params = LayoutParamsBuilder.build(newConfig)
            runCatching { wm.updateViewLayout(view, params) }
            layoutParams = params
        }

        // 行数/字号变化后需要重新截取显示窗口
        if (lineCountChanged) {
            currentLineIndex = -1
        }

        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }

    private fun reloadLyrics() {
        val service = musicService
        if (service == null) {
            // 未连上服务时也尝试用最近一次的快照，避免闪空
            return
        }
        val song = runCatching { service.currentSong }.getOrNull() ?: return

        loadJob?.cancel()
        loadJob = scope.launch {
            val parsed = withContext(Dispatchers.IO) { HudLyricLoader.load(this@HudOverlayService, song) }
            lyrics = parsed
            currentLineIndex = -1
            syncLyricToProgress()
        }
    }

    /**
     * 根据播放进度计算当前行，并刷新视图。
     */
    private fun syncLyricToProgress() {
        val view = hudView ?: return
        val service = musicService

        if (service == null || lyrics.isEmpty()) {
            if (view.hasContent()) {
                view.setLines(emptyList(), 0)
            }
            currentLineIndex = -1
            return
        }

        // 暂停 / 播放结束时清空。
        // 停在上一句上会让人误以为还在播放——HUD 上只看得到字，看不到播放按钮。
        val playing = runCatching { service.isPlaying }.getOrDefault(false)
        if (!playing) {
            if (view.hasContent()) {
                view.setLines(emptyList(), 0)
            }
            // 必须复位：否则恢复播放时行号与暂停前相同，会命中下面的提前返回而不刷新
            currentLineIndex = -1
            return
        }

        val position = runCatching { service.songProgressMillis.toLong() }.getOrDefault(-1L)
        if (position < 0) return

        val index = HudLyricLoader.indexAt(lyrics, position)
        if (index < 0) {
            // 前奏尚未到第一句歌词（例如第一句在 00:16）：不要清空留白，
            // 先展示开头几句（不高亮），避免 HUD 开头几秒什么都没有。
            if (currentLineIndex == PRELUDE_INDEX && view.hasContent()) return
            val firstVisible = lyrics.indexOfFirst { isVisibleLyric(it.text) }
            if (firstVisible < 0) {
                if (view.hasContent()) view.setLines(emptyList(), 0)
                currentLineIndex = -1
                return
            }
            val count = config.lineCount.coerceIn(1, 3)
            val start = if (isVisibleLyric(lyrics[0].text)) 0 else firstVisible
            val end = (start + count).coerceAtMost(lyrics.size)
            val prelude = ArrayList<String>(end - start)
            for (i in start until end) prelude.add(lyrics[i].text)
            if (prelude.none { isVisibleLyric(it) }) {
                if (view.hasContent()) view.setLines(emptyList(), 0)
                currentLineIndex = -1
                return
            }
            currentLineIndex = PRELUDE_INDEX
            view.setLines(prelude, -1)
            return
        }
        if (index == currentLineIndex) return

        currentLineIndex = index

        val count = config.lineCount.coerceIn(1, 3)
        // 1 行 / 2 行都从当前行开始往后取；3 行时窗口向上扩一行，把「上一行」也带进来
        val start = (if (count >= 3) index - 1 else index).coerceAtLeast(0)
        val end = (start + count).coerceAtMost(lyrics.size)
        if (start >= end) {
            view.setLines(emptyList(), 0)
            return
        }

        val window = ArrayList<String>(end - start)
        for (i in start until end) {
            window.add(lyrics[i].text)
        }
        // 高亮下标是「当前行在窗口里的相对位置」，3 行模式下就是 1（中间那行）
        val current = (index - start).coerceIn(0, window.size - 1)
        // 只在切行时打印，频率低；排查「高亮行错位」时这条日志最直接
        Log.d(TAG, "line: index=$index start=$start count=$count current=$current window=$window")
        view.setLines(window, current)
    }

    /** 一行歌词是否至少包含一段非空白文字（双语歌词用 \n 合并） */
    private fun isVisibleLyric(text: String): Boolean =
        text.split('\n').any { it.isNotBlank() }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return

        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.hud_notification_channel),
            NotificationManager.IMPORTANCE_MIN,
        ).apply {
            description = getString(R.string.hud_notification_channel_desc)
            setShowBadge(false)
            enableLights(false)
            enableVibration(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        // getLaunchIntentForPackage 可能返回 null（被禁用等情况），必须兜底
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
            .setContentTitle(getString(R.string.hud_notification_title))
            .setContentText(getString(R.string.hud_notification_text))
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        loadJob?.cancel()
        scope.cancel()
        hideOverlay()
        HudConfigStore.unregisterListener(this, prefListener)
        LocalBroadcastManager.getInstance(this).unregisterReceiver(metaReceiver)
        if (isBound) {
            runCatching { unbindService(connection) }
            isBound = false
        }
        musicService = null
        super.onDestroy()
    }

    /**
     * 构造悬浮窗参数。
     *
     * 关键点：
     * - TYPE_APPLICATION_OVERLAY 才能浮在其他应用之上（车机同理）；
     * - NOT_FOCUSABLE + NOT_TOUCHABLE 保证不干扰车机其它操作；
     * - LAYOUT_IN_SCREEN 避免被状态栏裁剪，投影区常常贴顶。
     */
    private object LayoutParamsBuilder {
        fun build(config: HudConfig): WindowManager.LayoutParams {
            val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

            // API 26 起 TYPE_APPLICATION_OVERLAY 才是合法类型，低版本回退到 TYPE_PHONE
            @Suppress("DEPRECATION")
            val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                WindowManager.LayoutParams.TYPE_PHONE
            }

            return WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                windowType,
                flags,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = config.x
                y = config.y
                if (config.width > 0) {
                    width = config.width
                }
            }
        }
    }
}

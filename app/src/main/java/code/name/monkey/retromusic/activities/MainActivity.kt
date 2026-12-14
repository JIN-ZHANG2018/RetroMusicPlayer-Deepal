/*
 * Copyright (c) 2020 Hemanth Savarla.
 *
 * Licensed under the GNU General Public License v3
 *
 * This is free software: you can redistribute it and/or modify it
 * under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 */
package code.name.monkey.retromusic.activities

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.contains
import androidx.navigation.ui.setupWithNavController
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.activities.base.AbsCastActivity
import code.name.monkey.retromusic.carmode.CarModeHelper
import code.name.monkey.retromusic.carmode.CarModeStore
import code.name.monkey.retromusic.extensions.*
import code.name.monkey.retromusic.helper.MusicPlayerRemote
import code.name.monkey.retromusic.helper.SearchQueryHelper.getSongs
import code.name.monkey.retromusic.interfaces.IScrollHelper
import code.name.monkey.retromusic.model.CategoryInfo
import code.name.monkey.retromusic.model.Song
import code.name.monkey.retromusic.repository.PlaylistSongsLoader
import code.name.monkey.retromusic.service.MusicService
import code.name.monkey.retromusic.util.AppRater
import code.name.monkey.retromusic.util.PreferenceUtil
import code.name.monkey.retromusic.util.logE
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.launch
import org.koin.android.ext.android.get

class MainActivity : AbsCastActivity() {
    companion object {
        const val TAG = "MainActivity"
        const val EXPAND_PANEL = "expand_panel"

        /** 续播开始到退回桌面的间隔，留给播放器把状态通知出去的时间 */
        private const val BACK_TO_HOME_DELAY_MS = 1000L
    }

    /** 自动续播每次进程只尝试一次，避免界面来回重建时重复触发 */
    private var resumeHandled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setTaskDescriptionColorAuto()
        hideStatusBar()
        updateTabs()
        AppRater.appLaunched(this)

        setupNavigationController()

        WhatsNewFragment.showChangeLog(this)

        // 只在冷启动时判断，旋转屏幕 / 界面重启不重复询问
        if (savedInstanceState == null) {
            maybeAskCarMode()
        }
    }

    /**
     * 车机环境首次启动时询问是否开启车机模式。
     *
     * 用户明确表达过意愿（开或不开）之后就记下来，不再打扰；设置页里随时可以改。
     */
    private fun maybeAskCarMode() {
        if (CarModeStore.isEnabled(this)) return
        if (CarModeStore.isPromptAnswered(this)) return
        if (!CarModeHelper.isCarEnvironment(this)) return

        // 延后一点，避免和「更新日志」的对话框叠在一起
        window.decorView.postDelayed({
            if (isFinishing || isDestroyed) return@postDelayed
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.car_mode_prompt_title)
                .setMessage(R.string.car_mode_prompt_message)
                .setCancelable(false)
                .setPositiveButton(R.string.car_mode_prompt_positive) { _, _ ->
                    CarModeStore.setPromptAnswered(this)
                    CarModeStore.setEnabled(this, true)
                    recreate()
                }
                .setNegativeButton(R.string.car_mode_prompt_negative) { _, _ ->
                    CarModeStore.setPromptAnswered(this)
                }
                .show()
        }, 600L)
    }

    private fun setupNavigationController() {
        val navController = findNavController(R.id.fragment_container)
        val navInflater = navController.navInflater
        val navGraph = navInflater.inflate(R.navigation.main_graph)

        val categoryInfo: CategoryInfo = PreferenceUtil.libraryCategory.first { it.visible }
        if (categoryInfo.visible) {
            if (!navGraph.contains(PreferenceUtil.lastTab)) PreferenceUtil.lastTab =
                categoryInfo.category.id
            navGraph.setStartDestination(
                if (PreferenceUtil.rememberLastTab) {
                    PreferenceUtil.lastTab.let {
                        if (it == 0) {
                            categoryInfo.category.id
                        } else {
                            it
                        }
                    }
                } else categoryInfo.category.id
            )
        }
        navController.graph = navGraph
        navigationView.setupWithNavController(navController)
        // Scroll Fragment to top
        navigationView.setOnItemReselectedListener {
            currentFragment(R.id.fragment_container).apply {
                if (this is IScrollHelper) {
                    scrollToTop()
                }
            }
        }
        navController.addOnDestinationChangedListener { _, destination, _ ->
            if (destination.id == navGraph.startDestinationId) {
                currentFragment(R.id.fragment_container)?.enterTransition = null
            }
            when (destination.id) {
                R.id.action_home, R.id.action_song, R.id.action_album, R.id.action_artist, R.id.action_folder, R.id.action_playlist, R.id.action_genre, R.id.action_search -> {
                    // Save the last tab
                    if (PreferenceUtil.rememberLastTab) {
                        saveTab(destination.id)
                    }
                    // Show Bottom Navigation Bar
                    setBottomNavVisibility(visible = true, animate = true)
                }
                R.id.playing_queue_fragment -> {
                    setBottomNavVisibility(visible = false, hideBottomSheet = true)
                }
                else -> setBottomNavVisibility(
                    visible = false,
                    animate = true
                ) // Hide Bottom Navigation Bar
            }
        }
    }

    private fun saveTab(id: Int) {
        if (PreferenceUtil.libraryCategory.firstOrNull { it.category.id == id }?.visible == true) {
            PreferenceUtil.lastTab = id
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        val expand = intent?.extra<Boolean>(EXPAND_PANEL)?.value ?: false
        if (expand && PreferenceUtil.isExpandPanel) {
            fromNotification = true
            slidingPanel.bringToFront()
            expandPanel()
            intent?.removeExtra(EXPAND_PANEL)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        maybeResumeLastPlayback()
        intent?.let { handlePlaybackIntent(it) }
    }

    /**
     * 从上次停止的位置继续播放。
     *
     * 队列、队列位置、歌曲内进度都由 MusicService 自己持久化
     * （MusicPlaybackQueueStore + SAVED_POSITION / SAVED_POSITION_IN_TRACK），
     * 这里只需要等它恢复完队列后再按一次播放。
     */
    private fun maybeResumeLastPlayback() {
        if (resumeHandled) return
        resumeHandled = true

        if (!PreferenceUtil.autoPlayOnLaunch) return

        // 从文件管理器、语音搜索等外部带过来的播放请求，交给 handlePlaybackIntent 处理，
        // 不能用上次的队列把它盖掉
        val launchIntent = intent
        if (launchIntent != null &&
            (launchIntent.data != null ||
                launchIntent.action == MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
        ) {
            return
        }

        val service = MusicPlayerRemote.musicService ?: return
        // 已经在放（例如从通知栏点进来）就不要打断
        if (service.isPlaying) return

        val backToHome = PreferenceUtil.autoPlayThenHome
        service.restoreState {
            // 队列可能为空（从未播放过，或清理过数据），此时 play() 会拿到空歌
            if (service.playingQueue.isNotEmpty() && !service.isPlaying) {
                runCatching { service.play() }
                if (backToHome) scheduleBackToHome()
            }
        }
    }

    /**
     * 冷启动续播后延时退回桌面。
     *
     * 用 moveTaskToBack 而不是 finish/kill：Activity 只是退到后台，MusicService
     * 照常在前台服务里放歌，HUD 推送也不受影响。
     */
    private fun scheduleBackToHome() {
        window.decorView.postDelayed({
            if (isFinishing || isDestroyed) return@postDelayed
            // 这一秒内用户已经切走或自己打开别的界面，就不再抢焦点
            if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@postDelayed
            goHome()
        }, BACK_TO_HOME_DELAY_MS)
    }

    /** 显式拉起桌面；某些车机 Launcher 异常时退回任务栈 */
    private fun goHome() {
        val home = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_HOME)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val ok = runCatching { startActivity(home) }.isSuccess
        if (!ok) moveTaskToBack(true)
    }

    @Suppress("deprecation")
    private fun handlePlaybackIntent(intent: Intent) {
        lifecycleScope.launch(IO) {
            val uri: Uri? = intent.data
            val mimeType: String? = intent.type
            var handled = false
            if (intent.action != null &&
                intent.action == MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH
            ) {
                val songs: List<Song> = getSongs(intent.extras!!)
                if (MusicPlayerRemote.shuffleMode == MusicService.SHUFFLE_MODE_SHUFFLE) {
                    MusicPlayerRemote.openAndShuffleQueue(songs, true)
                } else {
                    MusicPlayerRemote.openQueue(songs, 0, true)
                }
                handled = true
            }
            if (uri != null && uri.toString().isNotEmpty()) {
                MusicPlayerRemote.playFromUri(this@MainActivity, uri)
                handled = true
            } else if (MediaStore.Audio.Playlists.CONTENT_TYPE == mimeType) {
                val id = parseLongFromIntent(intent, "playlistId", "playlist")
                if (id >= 0L) {
                    val position: Int = intent.getIntExtra("position", 0)
                    val songs: List<Song> = PlaylistSongsLoader.getPlaylistSongList(get(), id)
                    MusicPlayerRemote.openQueue(songs, position, true)
                    handled = true
                }
            } else if (MediaStore.Audio.Albums.CONTENT_TYPE == mimeType) {
                val id = parseLongFromIntent(intent, "albumId", "album")
                if (id >= 0L) {
                    val position: Int = intent.getIntExtra("position", 0)
                    val songs = libraryViewModel.albumById(id).songs
                    MusicPlayerRemote.openQueue(
                        songs,
                        position,
                        true
                    )
                    handled = true
                }
            } else if (MediaStore.Audio.Artists.CONTENT_TYPE == mimeType) {
                val id = parseLongFromIntent(intent, "artistId", "artist")
                if (id >= 0L) {
                    val position: Int = intent.getIntExtra("position", 0)
                    val songs: List<Song> = libraryViewModel.artistById(id).songs
                    MusicPlayerRemote.openQueue(
                        songs,
                        position,
                        true
                    )
                    handled = true
                }
            }
            if (handled) {
                setIntent(Intent())
            }
        }
    }

    private fun parseLongFromIntent(
        intent: Intent,
        longKey: String,
        stringKey: String,
    ): Long {
        var id = intent.getLongExtra(longKey, -1)
        if (id < 0) {
            val idString = intent.getStringExtra(stringKey)
            if (idString != null) {
                try {
                    id = idString.toLong()
                } catch (e: NumberFormatException) {
                    logE(e)
                }
            }
        }
        return id
    }
}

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
package code.name.monkey.retromusic.fragments.lyrics

import android.annotation.SuppressLint
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.InputType
import android.view.*
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import androidx.navigation.fragment.findNavController
import androidx.transition.Fade
import code.name.monkey.appthemehelper.common.ATHToolbarActivity
import code.name.monkey.appthemehelper.util.ToolbarContentTintHelper
import code.name.monkey.appthemehelper.util.VersionUtils
import code.name.monkey.retromusic.ACTION_LYRICS_BINDING_CHANGED
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.activities.tageditor.TagWriter
import code.name.monkey.retromusic.databinding.FragmentLyricsBinding
import code.name.monkey.retromusic.extensions.accentColor
import code.name.monkey.retromusic.extensions.materialDialog
import code.name.monkey.retromusic.extensions.notifyLyricsBindingChanged
import code.name.monkey.retromusic.extensions.openUrl
import code.name.monkey.retromusic.extensions.showToast
import code.name.monkey.retromusic.extensions.uri
import code.name.monkey.retromusic.fragments.base.AbsMainActivityFragment
import code.name.monkey.retromusic.helper.MusicPlayerRemote
import code.name.monkey.retromusic.helper.MusicProgressViewUpdateHelper
import code.name.monkey.retromusic.hud.HudLyricLoader
import code.name.monkey.retromusic.lyrics.LrcView
import code.name.monkey.retromusic.lyrics.LyricsBindingStore
import code.name.monkey.retromusic.lyrics.LyricsResolver
import code.name.monkey.retromusic.lyrics.OnlineLyricsFiller
import code.name.monkey.retromusic.model.AudioTagInfo
import code.name.monkey.retromusic.model.Song
import code.name.monkey.retromusic.util.FileUtils
import code.name.monkey.retromusic.util.LyricUtil
import code.name.monkey.retromusic.util.PreferenceUtil
import code.name.monkey.retromusic.util.UriUtil
import com.afollestad.materialdialogs.input.input
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import java.io.File
import java.io.FileOutputStream
import java.util.*
import kotlin.collections.set

class LyricsFragment : AbsMainActivityFragment(R.layout.fragment_lyrics),
    MusicProgressViewUpdateHelper.Callback {

    private var _binding: FragmentLyricsBinding? = null
    private val binding get() = _binding!!
    private lateinit var song: Song

    private lateinit var normalLyricsLauncher: ActivityResultLauncher<IntentSenderRequest>
    private lateinit var editSyncedLyricsLauncher: ActivityResultLauncher<IntentSenderRequest>
    private lateinit var pickLyricsLauncher: ActivityResultLauncher<Array<String>>

    private lateinit var cacheFile: File
    private var syncedLyrics: String = ""
    private lateinit var syncedFileUri: Uri

    private var lyricsType: LyricsType = LyricsType.NORMAL_LYRICS

    private val googleSearchLrcUrl: String
        get() {
            var baseUrl = "http://www.google.com/search?"
            var query = song.title + "+" + song.artistName
            query = "q=" + query.replace(" ", "+") + " lyrics"
            baseUrl += query
            return baseUrl
        }

    private lateinit var updateHelper: MusicProgressViewUpdateHelper

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Normal lyrics launcher
        normalLyricsLauncher =
            registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
                if (it.resultCode == Activity.RESULT_OK) {
                    FileUtils.copyFileToUri(requireContext(), cacheFile, song.uri)
                }
            }
        editSyncedLyricsLauncher =
            registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
                if (it.resultCode == Activity.RESULT_OK) {
                    requireContext().contentResolver.openOutputStream(syncedFileUri)?.use { os ->
                        (os as FileOutputStream).channel.truncate(0)
                        os.write(syncedLyrics.toByteArray())
                        os.flush()
                    }
                }
            }
        // 手动关联歌词：系统文件选择器，选完由 SAF 持久授权，重启后依然可读
        pickLyricsLauncher =
            registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                if (uri != null) bindLyricsFile(uri)
            }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        enterTransition = Fade()
        exitTransition = Fade()
        _binding = FragmentLyricsBinding.bind(view)
        updateHelper = MusicProgressViewUpdateHelper(this, 500, 1000)
        updateTitleSong()
        setupLyricsView()
        loadLyrics()

        LocalBroadcastManager.getInstance(requireContext()).registerReceiver(
            lyricsChangedReceiver,
            IntentFilter(ACTION_LYRICS_BINDING_CHANGED)
        )

        setupWakelock()
        setupViews()
        setupToolbar()
    }

    /** 在线匹配完成 / 手动关联后，正在看的这一页立刻换词 */
    private val lyricsChangedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (_binding == null) return
            loadLyrics()
        }
    }

    private fun setupLyricsView() {
        binding.lyricsView.apply {
            setCurrentColor(accentColor())
            setTimeTextColor(accentColor())
            setTimelineColor(accentColor())
            setTimelineTextColor(accentColor())
            setDraggable(true, LrcView.OnPlayClickListener {
                MusicPlayerRemote.seekTo(it.toInt())
                return@OnPlayClickListener true
            })
        }
    }

    override fun onUpdateProgressViews(progress: Int, total: Int) {
        binding.lyricsView.updateTime(progress.toLong())
    }

    private fun setupViews() {
        binding.editButton.accentColor()
        binding.editButton.setOnClickListener {
            when (lyricsType) {
                LyricsType.SYNCED_LYRICS -> {
                    editSyncedLyrics()
                }
                LyricsType.NORMAL_LYRICS -> {
                    editNormalLyrics()
                }
            }
        }
        binding.bindLyricsButton.setOnClickListener { pickLyricsFile() }
    }

    override fun onPlayingMetaChanged() {
        super.onPlayingMetaChanged()
        updateTitleSong()
        loadLyrics()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        updateTitleSong()
        loadLyrics()
    }

    private fun updateTitleSong() {
        song = MusicPlayerRemote.currentSong
    }

    private fun setupToolbar() {
        mainActivity.setSupportActionBar(binding.toolbar)
        ToolbarContentTintHelper.colorBackButton(binding.toolbar)
        binding.toolbar.setNavigationOnClickListener {
            findNavController().navigateUp()
        }
    }

    private fun setupWakelock() {
        requireActivity().window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onCreateMenu(menu: Menu, inflater: MenuInflater) {
        inflater.inflate(R.menu.menu_lyrics, menu)
        // Android 11+ 想直接读歌曲同目录的 .lrc，需要「所有文件访问权限」。
        // 没有这项时同名歌词一律 File.exists() = false，这正是车机上「有 lrc 却不出词」的根本原因。
        menu.findItem(R.id.action_lyrics_file_access)?.isVisible = needsAllFilesAccess()
        ToolbarContentTintHelper.handleOnCreateOptionsMenu(
            requireContext(),
            binding.toolbar,
            menu,
            ATHToolbarActivity.getToolbarBackgroundColor(binding.toolbar)
        )
    }

    override fun onMenuItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_search -> openUrl(googleSearchLrcUrl)
            R.id.action_bind_lyrics -> pickLyricsFile()
            R.id.action_online_lyrics -> requestOnlineLyrics()
            R.id.action_lyrics_file_access -> requestAllFilesAccess()
        }
        return false
    }

    /** 手动触发在线匹配：绕过冷却，忽略已有缓存，成功后由广播回填界面 */
    private fun requestOnlineLyrics() {
        val current = song
        if (current.id == -1L) {
            showToast(R.string.no_song_playing)
            return
        }
        OnlineLyricsFiller.clearCooldown(current.id)
        showToast(R.string.online_lyrics_searching)
        OnlineLyricsFiller.fillIfMissing(requireContext(), current, force = true) { success ->
            if (isAdded && !success) showToast(R.string.online_lyrics_not_found)
        }
    }

    private fun needsAllFilesAccess(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()

    /** 跳到系统的「所有文件访问权限」页；车机设置若裁剪了该页，退回应用详情 */
    private fun requestAllFilesAccess() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val context = requireContext()
        val direct = Intent(
            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            Uri.parse("package:${context.packageName}")
        )
        val ok = runCatching { startActivity(direct) }.isSuccess ||
            runCatching {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }.isSuccess ||
            runCatching {
                startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:${context.packageName}")
                    )
                )
            }.isSuccess
        if (!ok) showToast(R.string.bind_lyrics_no_settings)
    }

    @SuppressLint("CheckResult")
    private fun editNormalLyrics(lyrics: String? = null) {
        val file = File(song.data)
        val content = lyrics ?: try {
            AudioFileIO.read(file).tagOrCreateDefault.getFirst(FieldKey.LYRICS)
        } catch (e: Exception) {
            e.printStackTrace()
            ""
        }

        val song = song

        materialDialog().show {
            title(res = R.string.edit_normal_lyrics)
            input(
                hintRes = R.string.paste_lyrics_here,
                prefill = content,
                inputType = InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_CLASS_TEXT
            ) { _, input ->
                val fieldKeyValueMap = EnumMap<FieldKey, String>(FieldKey::class.java)
                fieldKeyValueMap[FieldKey.LYRICS] = input.toString()
                viewLifecycleOwner.lifecycleScope.launch {
                    if (VersionUtils.hasR()) {
                        cacheFile = TagWriter.writeTagsToFilesR(
                            requireContext(), AudioTagInfo(
                                listOf(song.data), fieldKeyValueMap, null
                            )
                        )[0]
                        val pendingIntent =
                            MediaStore.createWriteRequest(
                                requireContext().contentResolver,
                                listOf(song.uri)
                            )

                        normalLyricsLauncher.launch(
                            IntentSenderRequest.Builder(pendingIntent).build()
                        )
                    } else {
                        TagWriter.writeTagsToFiles(
                            requireContext(), AudioTagInfo(
                                listOf(song.data), fieldKeyValueMap, null
                            )
                        )
                    }
                }
            }
            positiveButton(res = R.string.save) {
                loadNormalLyrics()
            }
            negativeButton(res = android.R.string.cancel)
        }
    }


    @SuppressLint("CheckResult")
    private fun editSyncedLyrics(lyrics: String? = null) {
        val content = lyrics ?: LyricUtil.getStringFromLrc(LyricUtil.getSyncedLyricsFile(song))

        val song = song
        materialDialog().show {
            title(res = R.string.edit_synced_lyrics)
            input(
                hintRes = R.string.paste_timeframe_lyrics_here,
                prefill = content,
                inputType = InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_CLASS_TEXT
            ) { _, input ->
                if (VersionUtils.hasR()) {
                    syncedLyrics = input.toString()
                    val lrcFile = LyricUtil.getSyncedLyricsFile(song)
                    if (lrcFile?.exists() == true) {
                        syncedFileUri =
                            UriUtil.getUriFromPath(requireContext(), lrcFile.absolutePath)
                        val pendingIntent =
                            MediaStore.createWriteRequest(
                                requireContext().contentResolver,
                                listOf(syncedFileUri)
                            )
                        editSyncedLyricsLauncher.launch(
                            IntentSenderRequest.Builder(pendingIntent).build()
                        )
                    } else {
                        val fieldKeyValueMap = EnumMap<FieldKey, String>(FieldKey::class.java)
                        fieldKeyValueMap[FieldKey.LYRICS] = input.toString()
                        viewLifecycleOwner.lifecycleScope.launch {
                            cacheFile = TagWriter.writeTagsToFilesR(
                                requireContext(),
                                AudioTagInfo(listOf(song.data), fieldKeyValueMap, null)
                            )[0]
                            val pendingIntent = MediaStore.createWriteRequest(
                                requireContext().contentResolver,
                                listOf(song.uri)
                            )

                            normalLyricsLauncher.launch(
                                IntentSenderRequest.Builder(pendingIntent).build()
                            )
                        }
                    }
                } else {
                    LyricUtil.writeLrc(song, input.toString())
                }
            }
            positiveButton(res = R.string.save) {
                loadLRCLyrics()
            }
            negativeButton(res = android.R.string.cancel)
        }
    }

    private fun loadNormalLyrics() {
        // 与同步歌词共用同一个读取入口，jaudiotagger 读不出的标签由 ID3 兜底解析补上
        val lyrics = LyricUtil.getEmbeddedLyrics(song.data)
        binding.normalLyrics.isVisible = !lyrics.isNullOrEmpty()
        binding.noLyricsGroup.isVisible = lyrics.isNullOrEmpty()
        binding.normalLyrics.text = lyrics
    }

    /**
     * @return success
     */
    private fun loadLRCLyrics(): Boolean {
        val text = LyricsResolver.loadRaw(requireContext(), song)
        if (!text.isNullOrBlank()) {
            binding.lyricsView.loadLrc(text)
        } else {
            binding.lyricsView.setLabel(getString(R.string.empty))
            return false
        }
        return true
    }

    private fun loadLyrics() {
        lyricsType = if (!loadLRCLyrics()) {
            binding.lyricsView.isVisible = false
            loadNormalLyrics()
            // 兜底：在线匹配通常已经在切歌时就发起了，这里补一次（内部会去重）
            if (PreferenceUtil.onlineLyricsMatch) {
                OnlineLyricsFiller.fillIfMissing(requireContext(), song)
            }
            LyricsType.NORMAL_LYRICS
        } else {
            binding.normalLyrics.isVisible = false
            binding.noLyricsGroup.isVisible = false
            binding.lyricsView.isVisible = true
            LyricsType.SYNCED_LYRICS
        }
    }

    // ------------------------------------------------------------------
    // 手动关联歌词文件
    // ------------------------------------------------------------------

    private fun pickLyricsFile() {
        val current = song
        if (current.id == -1L) {
            showToast(R.string.no_song_playing)
            return
        }
        if (!LyricsBindingStore.isBound(requireContext(), current.id)) {
            launchFilePicker()
            return
        }

        val name = LyricsBindingStore.boundName(requireContext(), current.id)
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.bind_lyrics_file)
            .setMessage(
                if (name.isNullOrBlank()) getString(R.string.bind_lyrics_bound_message)
                else getString(R.string.bind_lyrics_bound_message_named, name)
            )
            .setPositiveButton(R.string.bind_lyrics_replace) { _, _ -> launchFilePicker() }
            .setNeutralButton(R.string.bind_lyrics_clear) { _, _ ->
                LyricsBindingStore.unbind(requireContext(), current.id)
                MusicPlayerRemote.musicService?.onLyricsBindingChanged()
                requireContext().notifyLyricsBindingChanged()
                loadLyrics()
                showToast(R.string.bind_lyrics_cleared)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun launchFilePicker() {
        // .lrc 在各家文件管理器里的 MIME 不一（text/plain、octet-stream 甚至空），
        // 只能放开类型让用户自己指文件，选完再自己校验内容里有没有时间轴。
        runCatching { pickLyricsLauncher.launch(arrayOf("*/*")) }
            .onFailure { showToast(R.string.bind_lyrics_no_picker) }
    }

    private fun bindLyricsFile(uri: Uri) {
        val current = song
        if (current.id == -1L) return

        val text = LyricsResolver.readUri(requireContext(), uri)
        if (text.isNullOrBlank()) {
            showToast(R.string.bind_lyrics_unreadable)
            return
        }

        val persisted = LyricsBindingStore.bind(
            requireContext(),
            current.id,
            uri,
            displayNameOf(uri)
        )
        // 关联后立刻让正在播放的这一首重新取词（HUD 通道也一并刷新）
        MusicPlayerRemote.musicService?.onLyricsBindingChanged()
        requireContext().notifyLyricsBindingChanged()
        loadLyrics()

        if (!persisted) {
            showToast(R.string.bind_lyrics_ok_not_persisted)
        } else if (HudLyricLoader.parse(text).isEmpty()) {
            showToast(R.string.bind_lyrics_no_timeline)
        } else {
            showToast(R.string.bind_lyrics_ok)
        }
    }

    private fun displayNameOf(uri: Uri): String? = runCatching {
        requireContext().contentResolver
            .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
    }.getOrNull()

    override fun onResume() {
        super.onResume()
        updateHelper.start()
    }

    override fun onPause() {
        super.onPause()
        updateHelper.stop()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        runCatching {
            LocalBroadcastManager.getInstance(requireContext()).unregisterReceiver(lyricsChangedReceiver)
        }
        if (MusicPlayerRemote.playingQueue.isNotEmpty())
            mainActivity.expandPanel()
        _binding = null
    }

    enum class LyricsType {
        NORMAL_LYRICS,
        SYNCED_LYRICS
    }
}

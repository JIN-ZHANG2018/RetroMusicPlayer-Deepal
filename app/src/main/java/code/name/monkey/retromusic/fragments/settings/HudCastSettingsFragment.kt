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
package code.name.monkey.retromusic.fragments.settings

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.doOnLayout
import androidx.fragment.app.Fragment
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.databinding.FragmentHudCastSettingsBinding
import code.name.monkey.retromusic.helper.MusicPlayerRemote
import code.name.monkey.retromusic.hud.DeepalHudClient
import code.name.monkey.retromusic.hud.HudCastConfigStore
import code.name.monkey.retromusic.hud.LyricCastCache
import code.name.monkey.retromusic.views.BottomOverlayPadder

/**
 * 「HUD 歌词」设置页。
 *
 * 只有一个开关，因为实现方式已经定死了：直连 HUD 域的私有 TCP（见 [DeepalHudClient]）。
 * 早期试过的「复用歌名字段」「整段 LRC 写进候选 key」两条路在深蓝 OS 4.0 上实测无效——
 * 车机 HUD 根本不读 MediaSession，所以那两条连同 UI 一起删掉了，不再留可切换的死路。
 *
 * 页面上剩下的状态行不是装饰：这条链路的失败是**静默**的，车机不报错、只是不显示。
 * 所以把「歌词读到没有」「这一句是什么」「端口连上没有、推了几帧」摆出来，
 * 出问题时才能一眼分清是没歌词、没连上，还是连上了却没在推。
 */
class HudCastSettingsFragment : Fragment() {

    private var _binding: FragmentHudCastSettingsBinding? = null
    private val binding get() = _binding!!

    private val handler = Handler(Looper.getMainLooper())

    /** 绑定开关状态期间置 true，避免程序化赋值触发回调 */
    private var isBindingUi = false

    /** 负责把「底部播放条压住多少」换算成内容留白 */
    private var bottomPadder: BottomOverlayPadder? = null

    private val ticker = object : Runnable {
        override fun run() {
            refreshStatus()
            // 播放条的高度会随「有没有队列 / 导航栏显示与否 / 车机缩放」变，
            // 顺手跟一拍，比监听各种面板状态回调都省事，代价只是比一次 int
            bottomPadder?.update()
            handler.postDelayed(this, REFRESH_INTERVAL_MS)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentHudCastSettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.statusHeader.root.text = getString(R.string.hud_cast_section_status)

        isBindingUi = true
        binding.enableSwitch.isChecked = HudCastConfigStore.isEnabled(requireContext())
        isBindingUi = false

        binding.enableSwitch.setOnCheckedChangeListener { _, checked ->
            if (isBindingUi) return@setOnCheckedChangeListener
            HudCastConfigStore.setEnabled(requireContext(), checked)
            if (checked) {
                // 重新打开时强制重读歌词，避免沿用关闭前的旧缓存
                LyricCastCache.reset()
            }
            apply()
            refreshStatus()
        }

        refreshStatus()

        // 首帧就先算一次，别等 1.2 秒后的第一拍才纠正
        bottomPadder = BottomOverlayPadder(this, binding.content)
        binding.root.doOnLayout { bottomPadder?.update() }
    }

    override fun onResume() {
        super.onResume()
        handler.removeCallbacks(ticker)
        handler.post(ticker)
        // 从播放器退回来、或者底部栏刚显隐完，重新量一次
        bottomPadder?.update()
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(ticker)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        handler.removeCallbacks(ticker)
        _binding = null
    }

    // ---------------------------------------------------------------- 动作

    /**
     * 把配置变更推给播放服务：同步轮询状态，并立刻重连一次。
     *
     * 关掉开关时也要走这一趟，否则 TCP 连接会一直挂着，
     * 车机那边会以为还在投递。
     */
    private fun apply() {
        runCatching { MusicPlayerRemote.musicService?.refreshHudCast() }
    }

    // ---------------------------------------------------------------- 状态

    private fun refreshStatus() {
        val b = _binding ?: return
        val context = requireContext()

        if (!HudCastConfigStore.isEnabled(context)) {
            b.statusTitle.text = getString(R.string.hud_cast_status_off)
            b.statusDetail.text = getString(R.string.hud_cast_status_off_hint)
            b.statusLine.text = ""
            b.statusTcp.text = ""
            return
        }

        val service = MusicPlayerRemote.musicService
        if (service == null) {
            b.statusTitle.text = getString(R.string.hud_cast_status_no_service)
            b.statusDetail.text = getString(R.string.hud_cast_status_no_service_hint)
            b.statusLine.text = ""
            b.statusTcp.text = ""
            return
        }

        val song = runCatching { service.currentSong }.getOrNull()
        val songId = song?.id ?: -1L
        if (songId == -1L) {
            b.statusTitle.text = getString(R.string.hud_cast_status_idle)
            b.statusDetail.text = getString(R.string.hud_cast_status_idle_hint)
            b.statusLine.text = ""
            b.statusTcp.text = tcpStateText(runCatching { service.currentHudTcpStatus() }.getOrNull())
            return
        }

        b.statusTitle.text = song?.title ?: ""

        // 歌词读取状态：未读到 / 读到但没有同步歌词 / 读到几行。
        // 这三者必须分开显示——用户说的「没有歌词」经常只是还没读出来。
        b.statusDetail.text = when {
            !LyricCastCache.isLoaded(songId) -> getString(R.string.hud_cast_status_loading)
            (LyricCastCache.rawFor(songId) ?: "").isEmpty() ->
                getString(R.string.hud_cast_status_no_lyrics)

            else -> getString(
                R.string.hud_cast_status_ok,
                LyricCastCache.lineCount(songId),
            )
        }

        // 这一句是什么：与「读到几行」分开显示，是为了区分「没词」和「还没到第一句」
        val pair = runCatching { service.currentHudLinePair() }.getOrNull()
        b.statusLine.text = if (pair == null || pair.first.isBlank()) {
            getString(R.string.hud_cast_status_line_none)
        } else {
            getString(R.string.hud_cast_status_line, pair.first)
        }

        b.statusTcp.text = tcpStateText(runCatching { service.currentHudTcpStatus() }.getOrNull())
    }

    /**
     * 端口状态那一行。
     *
     * 刻意直接问客户端而不是看配置：连不上才是车上最需要一眼看清的事实，
     * 「开关开着」完全不代表车机收到了东西。
     */
    private fun tcpStateText(status: DeepalHudClient.Status?): String {
        val state = status ?: return getString(R.string.hud_cast_tcp_state_offline)
        val detail = when (state.state) {
            DeepalHudClient.State.OFF -> getString(R.string.hud_cast_tcp_state_off)
            DeepalHudClient.State.CONNECTING -> getString(R.string.hud_cast_tcp_state_connecting)
            DeepalHudClient.State.CONNECTED -> getString(
                R.string.hud_cast_tcp_state_connected,
                state.host ?: "?",
                DeepalHudClient.PORT,
                state.sentFrames,
            )

            DeepalHudClient.State.FAILED -> getString(R.string.hud_cast_tcp_state_failed)
        }
        return getString(R.string.hud_cast_status_tcp, detail)
    }

    private companion object {
        const val REFRESH_INTERVAL_MS = 1200L
    }
}

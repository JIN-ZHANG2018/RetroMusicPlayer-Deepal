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
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.doOnLayout
import androidx.fragment.app.Fragment
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.carmode.CarModeStore
import code.name.monkey.retromusic.databinding.FragmentCarModeSettingsBinding
import code.name.monkey.retromusic.overlay.PlayerOverlayConfigStore
import code.name.monkey.retromusic.overlay.PlayerOverlayService
import code.name.monkey.retromusic.util.PreferenceUtil
import code.name.monkey.retromusic.views.BottomOverlayPadder
import com.google.android.material.slider.Slider
import kotlin.math.roundToInt

/**
 * 「车机模式」设置页。
 *
 * 这里不做任何逐控件放大的事——真正的放大在 [CarModeHelper] 里通过覆盖 densityDpi 完成，
 * 所以本页只负责开关与倍率。改完统一 `recreate()` 让新的 density 生效。
 */
class CarModeSettingsFragment : Fragment() {

    private var _binding: FragmentCarModeSettingsBinding? = null
    private val binding get() = _binding!!

    /** 绑定 UI 期间置为 true，防止控件回调反向写配置造成递归 */
    private var isBindingUi = false

    /** 负责把「底部播放条压住多少」换算成内容留白 */
    private var bottomPadder: BottomOverlayPadder? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentCarModeSettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setupSectionTitles()
        setupSwitch()
        setupScaleSlider()
        setupAutoPlay()
        setupDucking()
        bindUi()

        bottomPadder = BottomOverlayPadder(this, binding.content)
        binding.root.doOnLayout { bottomPadder?.update() }
    }

    override fun onResume() {
        super.onResume()
        // 从播放器退回来、或者底部栏刚显隐完，重新量一次
        bottomPadder?.update()
    }

    private fun setupSectionTitles() {
        binding.uiHeader.root.text = getString(R.string.car_mode_section_ui)
        binding.playbackHeader.root.text = getString(R.string.car_mode_section_playback)
    }

    private fun setupSwitch() {
        binding.carModeSwitch.setOnCheckedChangeListener { _, checked ->
            if (isBindingUi) return@setOnCheckedChangeListener
            val context = context ?: return@setOnCheckedChangeListener
            if (CarModeStore.isEnabled(context) == checked) return@setOnCheckedChangeListener
            CarModeStore.setEnabled(context, checked)
            refreshPlayerOverlay(context)
            // 只有界面重启，新的 densityDpi 才会作用到整棵视图树
            restartUi()
        }
    }

    private fun setupScaleSlider() {
        binding.scaleSlider.addOnChangeListener { _, value, fromUser ->
            if (!fromUser) return@addOnChangeListener
            // 拖动过程中只刷标签，松手才重建界面，否则每格都会重启一次
            binding.scaleLabel.text = getString(R.string.car_mode_scale_label, value)
        }

        binding.scaleSlider.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) = Unit

            override fun onStopTrackingTouch(slider: Slider) {
                val context = context ?: return
                CarModeStore.setUiScale(context, slider.value)
                refreshPlayerOverlay(context)
                if (CarModeStore.isEnabled(context)) {
                    restartUi()
                }
            }
        })

        binding.resetScaleButton.setOnClickListener {
            val context = context ?: return@setOnClickListener
            CarModeStore.setUiScale(context, CarModeStore.DEFAULT_SCALE)
            refreshPlayerOverlay(context)
            if (CarModeStore.isEnabled(context)) {
                restartUi()
            } else {
                bindUi()
            }
        }
    }

    private fun setupAutoPlay() {
        binding.autoPlaySwitch.setOnCheckedChangeListener { _, checked ->
            if (isBindingUi) return@setOnCheckedChangeListener
            PreferenceUtil.autoPlayOnLaunch = checked
            // 关掉续播时下层选项已不可用，顺带把它复位，界面与持久化保持一致
            if (!checked) PreferenceUtil.autoPlayThenHome = false
            bindAutoHomeState()
        }

        binding.autoHomeSwitch.setOnCheckedChangeListener { _, checked ->
            if (isBindingUi) return@setOnCheckedChangeListener
            PreferenceUtil.autoPlayThenHome = checked
            bindAutoHomeState()
        }

        binding.onlineLyricsSwitch.setOnCheckedChangeListener { _, checked ->
            if (isBindingUi) return@setOnCheckedChangeListener
            PreferenceUtil.onlineLyricsMatch = checked
        }
    }

    /** 刷新「播放后返回桌面」的可用状态与勾选值 */
    private fun bindAutoHomeState() {
        val canUse = PreferenceUtil.autoPlayOnLaunch
        isBindingUi = true
        try {
            binding.autoHomeSwitch.isChecked = canUse && PreferenceUtil.autoPlayThenHome
            binding.autoHomeSwitch.isEnabled = canUse
            binding.autoHomeRow.alpha = if (canUse) 1f else 0.4f
        } finally {
            isBindingUi = false
        }
    }

    /**
     * 导航播报压低音量。
     *
     * 开关关掉时下面的滑块没有意义，整组置灰；拖动过程中只刷标签，松手才落盘，
     * 避免每 0.05 写一次配置。
     */
    private fun setupDucking() {
        binding.duckSwitch.setOnCheckedChangeListener { _, checked ->
            if (isBindingUi) return@setOnCheckedChangeListener
            PreferenceUtil.duckOnNavigation = checked
            bindDuckState()
        }

        binding.duckLevelSlider.addOnChangeListener { _, value, fromUser ->
            if (!fromUser) return@addOnChangeListener
            binding.duckLevelLabel.text = duckLevelText(value)
        }

        binding.duckLevelSlider.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) = Unit

            override fun onStopTrackingTouch(slider: Slider) {
                PreferenceUtil.duckLevel = slider.value
            }
        })
    }

    private fun bindDuckState() {
        val enabled = PreferenceUtil.duckOnNavigation
        binding.duckLevelSlider.isEnabled = enabled
        binding.duckLevelGroup.alpha = if (enabled) 1f else 0.4f
    }

    private fun duckLevelText(value: Float): String =
        getString(R.string.car_mode_duck_level_label, (value * 100).roundToInt())

    /** 存储值是任意 float，Slider 要求精确落在 stepSize 网格上 */
    private fun alignDuckToStep(value: Float): Float {
        val step = binding.duckLevelSlider.stepSize.takeIf { it > 0f } ?: return value
        val from = binding.duckLevelSlider.valueFrom
        val to = binding.duckLevelSlider.valueTo
        val steps = ((value - from) / step).roundToInt()
        return (from + steps * step).coerceIn(from, to)
    }

    private fun bindUi() {
        isBindingUi = true
        try {
            val context = requireContext()
            val enabled = CarModeStore.isEnabled(context)
            val scale = CarModeStore.uiScale(context)

            binding.carModeSwitch.isChecked = enabled
            binding.autoPlaySwitch.isChecked = PreferenceUtil.autoPlayOnLaunch
            binding.onlineLyricsSwitch.isChecked = PreferenceUtil.onlineLyricsMatch

            binding.duckSwitch.isChecked = PreferenceUtil.duckOnNavigation
            binding.duckLevelSlider.value = alignDuckToStep(PreferenceUtil.duckLevel)
            binding.duckLevelLabel.text = duckLevelText(PreferenceUtil.duckLevel)

            binding.scaleSlider.value = alignToStep(scale)
            binding.scaleLabel.text = getString(R.string.car_mode_scale_label, scale)

            // 未启用时倍率无意义，置灰避免误导
            binding.scaleSlider.isEnabled = enabled
            binding.resetScaleButton.isEnabled = enabled
        } finally {
            isBindingUi = false
        }
        bindAutoHomeState()
        bindDuckState()
    }

    /** Slider 要求 value 精确落在 stepSize 网格上，存储值可能是任意 float，先对齐 */
    private fun alignToStep(value: Float): Float {
        val step = binding.scaleSlider.stepSize.takeIf { it > 0f } ?: return value
        val steps = ((value - CarModeStore.MIN_SCALE) / step).roundToInt()
        return (CarModeStore.MIN_SCALE + steps * step)
            .coerceIn(CarModeStore.MIN_SCALE, CarModeStore.MAX_SCALE)
    }

    /**
     * 悬浮窗跑在 Service 里，不经过 CarModeHelper 的 density 包装，
     * 自己读取车机模式开关与倍率；这里变更后通知它立即重算按钮/歌名字号。
     */
    private fun refreshPlayerOverlay(context: android.content.Context) {
        val overlay = PlayerOverlayConfigStore.load(context)
        if (overlay.enabled && PlayerOverlayService.canDrawOverlays(context)) {
            PlayerOverlayService.refresh(context)
        }
    }

    private fun restartUi() {
        val activity = activity ?: return
        if (!activity.isFinishing && !activity.isDestroyed) {
            activity.recreate()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}

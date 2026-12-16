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

import android.content.Intent
import android.content.res.Resources
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.core.view.doOnLayout
import androidx.fragment.app.Fragment
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.databinding.FragmentPlayerOverlaySettingsBinding
import code.name.monkey.retromusic.overlay.PlayerOverlayConfig
import code.name.monkey.retromusic.overlay.PlayerOverlayConfigStore
import code.name.monkey.retromusic.overlay.PlayerOverlayService
import code.name.monkey.retromusic.views.BottomOverlayPadder
import java.util.Locale
import kotlin.math.roundToInt

/**
 * 「播放悬浮窗」设置页。
 *
 * 这一页刻意**不做预览**：悬浮窗本身就在屏幕上、可以拖、可以点，
 * 一边调一边看着它变，比在设置页里再画一个小样直观得多。
 */
class PlayerOverlaySettingsFragment : Fragment() {

    private var _binding: FragmentPlayerOverlaySettingsBinding? = null
    private val binding get() = _binding!!

    private var config: PlayerOverlayConfig = PlayerOverlayConfig()
    private var bottomPadder: BottomOverlayPadder? = null

    /** 绑定 UI 期间置 true，防止控件回调反向写配置造成递归 */
    private var isBindingUi = false

    /** 歌词颜色可选项：0 表示跟随主题（与原车深浅色一致） */
    private val lyricColorChoices = listOf(
        0,
        0xFFFFFFFF.toInt(),
        0xFF000000.toInt(),
        0xFF16C1B5.toInt(),
        0xFF036CFF.toInt(),
        0xFFECFF4A.toInt(),
        0xFFFF8A00.toInt(),
        0xFFFF5C8A.toInt(),
        0xFF9C6BFF.toInt(),
    )

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentPlayerOverlaySettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        config = PlayerOverlayConfigStore.load(requireContext())

        setupSliders()
        setupSwitches()
        setupButtons()
        bindConfigToUi()
        updatePermissionVisibility()

        bottomPadder = BottomOverlayPadder(this, binding.content)
        binding.root.doOnLayout { bottomPadder?.update() }
    }

    private fun setupSliders() {
        // 宽度用系统真实像素宽做上限：悬浮窗服务跑在系统 density 下，
        // 用 Activity 的 displayMetrics 在车机模式里会偏大。
        val screenWidth = Resources.getSystem().displayMetrics.widthPixels

        binding.widthSlider.apply {
            valueFrom = 0f
            valueTo = screenWidth.toFloat().coerceAtLeast(720f)
            stepSize = 1f
            addOnChangeListener { _, value, fromUser ->
                if (fromUser) {
                    config = config.copy(widthPx = value.roundToInt())
                    bindConfigToUi()
                    persist()
                }
            }
        }

        binding.lineCountSlider.addOnChangeListener { _, value, fromUser ->
            if (fromUser) {
                config = config.copy(
                    lineCount = value.roundToInt()
                        .coerceIn(PlayerOverlayConfig.MIN_LINES, PlayerOverlayConfig.MAX_LINES),
                )
                bindConfigToUi()
                persist()
            }
        }

        binding.textSizeSlider.addOnChangeListener { _, value, fromUser ->
            if (fromUser) {
                config = config.copy(textSizeSp = value)
                bindConfigToUi()
                persist()
            }
        }

        binding.lineSpacingSlider.addOnChangeListener { _, value, fromUser ->
            if (fromUser) {
                config = config.copy(lineSpacing = value)
                bindConfigToUi()
                persist()
            }
        }

        binding.bgAlphaSlider.addOnChangeListener { _, value, fromUser ->
            if (fromUser) {
                config = config.copy(bgAlpha = value.roundToInt())
                bindConfigToUi()
                persist()
            }
        }
    }

    private fun setupSwitches() {
        binding.enableSwitch.setOnCheckedChangeListener { _, checked ->
            if (isBindingUi) return@setOnCheckedChangeListener
            config = config.copy(enabled = checked)
            persist()
            if (checked) {
                if (PlayerOverlayService.canDrawOverlays(requireContext())) {
                    PlayerOverlayService.start(requireContext())
                } else {
                    updatePermissionVisibility()
                }
            } else {
                PlayerOverlayService.stop(requireContext())
            }
        }

        binding.alignWidthSwitch.setOnCheckedChangeListener { _, checked ->
            if (isBindingUi) return@setOnCheckedChangeListener
            config = config.copy(alignWidgetWidth = checked)
            bindConfigToUi()
            persist()
        }

        binding.followSystemSwitch.setOnCheckedChangeListener { _, checked ->
            if (isBindingUi) return@setOnCheckedChangeListener
            config = config.copy(followSystemTheme = checked)
            bindConfigToUi()
            persist()
        }

        binding.darkSwitch.setOnCheckedChangeListener { _, checked ->
            if (isBindingUi) return@setOnCheckedChangeListener
            config = config.copy(darkTheme = checked)
            bindConfigToUi()
            persist()
        }

        binding.lockSwitch.setOnCheckedChangeListener { _, checked ->
            if (isBindingUi) return@setOnCheckedChangeListener
            config = config.copy(locked = checked)
            bindConfigToUi()
            persist()
        }
    }

    private fun setupButtons() {
        binding.permissionButton.setOnClickListener { requestOverlayPermission() }

        binding.resetPositionButton.setOnClickListener {
            // 回到左上角偏下一点的位置，避开顶部的车机状态/空调浮条
            config = config.copy(x = 0, y = 120)
            bindConfigToUi()
            persist()
            if (config.enabled) PlayerOverlayService.refresh(requireContext())
        }

        binding.resetButton.setOnClickListener {
            config = PlayerOverlayConfig(enabled = config.enabled)
            bindConfigToUi()
            persist()
            if (config.enabled) PlayerOverlayService.refresh(requireContext())
        }
    }

    private fun requestOverlayPermission() {
        runCatching {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${requireContext().packageName}"),
                )
            )
        }
    }

    private fun updatePermissionVisibility() {
        val granted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PlayerOverlayService.canDrawOverlays(requireContext())
        } else {
            true
        }
        binding.permissionButton.isVisible = !granted
    }

    private fun bindConfigToUi() {
        isBindingUi = true
        try {
            val screenWidth = Resources.getSystem().displayMetrics.widthPixels

            binding.enableSwitch.isChecked = config.enabled
            binding.alignWidthSwitch.isChecked = config.alignWidgetWidth
            binding.widthSlider.isEnabled = !config.alignWidgetWidth
            binding.widthSlider.alpha = if (config.alignWidgetWidth) 0.4f else 1f
            binding.followSystemSwitch.isChecked = config.followSystemTheme
            binding.darkSwitch.isChecked = config.darkTheme
            // 跟随系统时手动深浅色不生效，置灰避免误解
            binding.darkSwitch.isEnabled = !config.followSystemTheme
            binding.darkSwitch.alpha = if (config.followSystemTheme) 0.45f else 1f
            binding.lockSwitch.isChecked = config.locked

            binding.widthSlider.setValueSafely(
                config.widthPx.toFloat(),
                screenWidth.toFloat().coerceAtLeast(720f),
            )
            binding.lineCountSlider.setValueSafely(config.lineCount.toFloat(), 7f)
            binding.textSizeSlider.setValueSafely(config.textSizeSp, 44f)
            binding.lineSpacingSlider.setValueSafely(config.lineSpacing, 2f)
            binding.bgAlphaSlider.setValueSafely(config.bgAlpha.toFloat(), 255f)

            binding.widthLabel.text = when {
                config.alignWidgetWidth -> getString(
                    R.string.player_overlay_width_widget,
                    PlayerOverlayConfig.ORIGINAL_WIDGET_WIDTH_DP,
                )

                config.widthPx <= 0 -> getString(R.string.player_overlay_width_auto)
                else -> getString(R.string.player_overlay_width, config.widthPx)
            }

            binding.lyricCurrentColorLabel.text = getString(
                R.string.player_overlay_lyric_color_current_label,
                colorLabel(config.lyricCurrentColor),
            )
            binding.lyricOtherColorLabel.text = getString(
                R.string.player_overlay_lyric_color_other_label,
                colorLabel(config.lyricOtherColor),
            )
            buildColorRow(binding.lyricCurrentColors, config.lyricCurrentColor) { color ->
                config = config.copy(lyricCurrentColor = color)
                bindConfigToUi()
                persist()
            }
            buildColorRow(binding.lyricOtherColors, config.lyricOtherColor) { color ->
                config = config.copy(lyricOtherColor = color)
                bindConfigToUi()
                persist()
            }
            binding.lineCountLabel.text =
                getString(R.string.player_overlay_lines, config.lineCount)
            binding.textSizeLabel.text =
                getString(R.string.player_overlay_text_size, config.textSizeSp)
            binding.lineSpacingLabel.text =
                getString(R.string.player_overlay_line_spacing, config.lineSpacing)
            binding.bgAlphaLabel.text =
                getString(R.string.player_overlay_bg_alpha, config.bgAlpha)
        } finally {
            isBindingUi = false
        }
    }

    private fun colorLabel(color: Int): String =
        if (color == 0) {
            getString(R.string.player_overlay_color_default)
        } else {
            String.format(Locale.US, "#%06X", color and 0xFFFFFF)
        }

    private fun buildColorRow(
        container: LinearLayout,
        selected: Int,
        onPick: (Int) -> Unit,
    ) {
        container.removeAllViews()
        val density = resources.displayMetrics.density
        fun px(value: Float): Int = (value * density).roundToInt()
        val accent = resolveThemeColor(android.R.attr.colorAccent, 0xFF16C1B5.toInt())
        val normalStroke = 0x55888888

        val defaultView = TextView(requireContext()).apply {
            text = getString(R.string.player_overlay_color_default)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(resolveThemeColor(android.R.attr.textColorPrimary, Color.BLACK))
            setPadding(px(10f), px(6f), px(10f), px(6f))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = px(18f).toFloat()
                setColor(Color.TRANSPARENT)
                setStroke(
                    px(if (selected == 0) 2f else 1f).coerceAtLeast(1),
                    if (selected == 0) accent else normalStroke,
                )
            }
            setOnClickListener { onPick(0) }
        }
        container.addView(defaultView)

        lyricColorChoices.filter { it != 0 }.forEach { color ->
            val size = px(34f)
            val swatch = View(requireContext()).apply {
                layoutParams = LinearLayout.LayoutParams(size, size).apply {
                    marginStart = px(8f)
                }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(color)
                    setStroke(
                        px(if (color == selected) 3f else 1f).coerceAtLeast(1),
                        if (color == selected) accent else normalStroke,
                    )
                }
                setOnClickListener { onPick(color) }
            }
            container.addView(swatch)
        }
    }

    private fun resolveThemeColor(attrRes: Int, fallback: Int): Int {
        val value = TypedValue()
        return if (requireContext().theme.resolveAttribute(attrRes, value, true)) {
            when {
                value.resourceId != 0 -> ContextCompat.getColor(requireContext(), value.resourceId)
                else -> value.data
            }
        } else {
            fallback
        }
    }

    /**
     * 带范围钳制的设值。
     *
     * 顺序很重要：先放宽上限 → 再设值 → 最后收紧，否则 Material Slider
     * 会因为「当前值 > 新上限」直接抛异常（屏幕尺寸变化时必触发）。
     */
    private fun com.google.android.material.slider.Slider.setValueSafely(
        value: Float,
        max: Float,
    ) {
        val upper = max.coerceAtLeast(valueFrom + 1f)
        if (valueTo < upper) valueTo = upper

        var target = value.coerceIn(valueFrom, upper)
        if (stepSize > 0f) {
            val steps = Math.round((target - valueFrom) / stepSize)
            target = (valueFrom + steps * stepSize).coerceIn(valueFrom, upper)
        }
        if (this.value != target) this.value = target
        if (valueTo != upper) valueTo = upper
    }

    private fun persist() {
        PlayerOverlayConfigStore.save(requireContext(), config)
        // 服务端监听了 SharedPreferences，会自己原地更新，不需要逐次 startService
    }

    override fun onResume() {
        super.onResume()
        bottomPadder?.update()
        updatePermissionVisibility()
        if (config.enabled && PlayerOverlayService.canDrawOverlays(requireContext())) {
            PlayerOverlayService.refresh(requireContext())
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}

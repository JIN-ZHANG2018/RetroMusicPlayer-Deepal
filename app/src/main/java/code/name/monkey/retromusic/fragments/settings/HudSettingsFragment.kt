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
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.view.isVisible
import androidx.core.view.doOnLayout
import androidx.fragment.app.Fragment
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.databinding.FragmentHudSettingsBinding
import code.name.monkey.retromusic.extensions.dipToPix
import code.name.monkey.retromusic.hud.HudConfig
import code.name.monkey.retromusic.hud.HudConfigStore
import code.name.monkey.retromusic.hud.HudLyricsView
import code.name.monkey.retromusic.hud.HudOverlayService
import code.name.monkey.retromusic.views.BottomOverlayPadder
import kotlin.math.roundToInt

/**
 * 「车机 HUD 歌词适配」设置页。
 *
 * 设计目标：让用户在**不离开当前页面**的情况下，把 HUD 歌词调到合适的位置和样式，
 * 所以这里放了一个按真实屏幕比例缩放的预览画布，并支持直接拖拽定位。
 */
class HudSettingsFragment : Fragment() {

    private var _binding: FragmentHudSettingsBinding? = null
    private val binding get() = _binding!!

    /** 负责把「底部播放条压住多少」换算成内容留白 */
    private var bottomPadder: BottomOverlayPadder? = null

    private lateinit var previewView: HudLyricsView
    private var config: HudConfig = HudConfig()

    /** 预览画布与真实屏幕的比例，用于把 px 配置映射到预览里 */
    private var previewScale = 1f

    /** 绑定 UI 期间置为 true，防止控件回调反向写配置造成递归 */
    private var isBindingUi = false

    /** 色板圆点缓存：view + 它代表的颜色 */
    private val textColorDots = mutableListOf<Pair<View, Int>>()
    private val otherColorDots = mutableListOf<Pair<View, Int>>()
    private val strokeColorDots = mutableListOf<Pair<View, Int>>()

    /** 上一次绘制选中圈用的颜色，用来跳过无意义的重复重绘 */
    private var lastTextColor = Int.MIN_VALUE
    private var lastOtherColor = Int.MIN_VALUE
    private var lastStrokeColor = Int.MIN_VALUE

    private val presetColors = intArrayOf(
        0xFFFFFFFF.toInt(), // 白
        0xFFBDBDBD.toInt(), // 浅灰（「其他行颜色」的默认值，放在第二格保证一眼可见）
        0xFFFFD54F.toInt(), // 琥珀
        0xFF80DEEA.toInt(), // 青
        0xFF81C784.toInt(), // 绿
        0xFFFF8A65.toInt(), // 橙
        0xFFF06292.toInt(), // 粉
        0xFF64B5F6.toInt(), // 蓝
        0xFFBA68C8.toInt(), // 紫
        0xFFFFEB3B.toInt(), // 黄
        0xFF616161.toInt(), // 深灰
        0xFF000000.toInt(), // 黑
    )

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentHudSettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        config = HudConfigStore.load(requireContext())

        setupSectionTitles()
        setupPreview()
        setupSliders()
        setupColorRows()
        setupAlignment()
        setupSwitchAndButtons()

        bindConfigToUi()
        updatePermissionVisibility()

        bottomPadder = BottomOverlayPadder(this, binding.content)
        binding.root.doOnLayout { bottomPadder?.update() }
    }

    private fun setupSectionTitles() {
        binding.positionHeader.root.text = getString(R.string.hud_section_position)
        binding.fontHeader.root.text = getString(R.string.hud_section_font)
        binding.colorHeader.root.text = getString(R.string.hud_section_color)
        binding.alignHeader.root.text = getString(R.string.hud_section_align)
    }

    // ---------------------------------------------------------------- 预览

    /** 预览用的假歌词：中间那句当作「当前行」，前后各留一句，方便看清多行关系 */
    private val previewLines = listOf(
        "穿过旷野的风 你慢些走",
        "我用沉默告诉你 我醉了酒",
        "乌兰巴托的夜 那么静 那么静",
    )

    private fun setupPreview() {
        previewView = HudLyricsView(requireContext()).apply {
            setLines(previewLines, 1)
        }

        val params = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
        )
        binding.previewLyricHost.addView(previewView, params)

        // 预览画布按屏幕宽度缩放：把真实 px 映射到预览宽度
        binding.previewContainer.post {
            // 视图可能在回调执行前被销毁，此时 _binding 已为 null
            val b = _binding ?: return@post
            val screenWidth = resources.displayMetrics.widthPixels
            val previewWidth = b.previewContainer.width
            previewScale = if (screenWidth > 0 && previewWidth > 0) {
                previewWidth.toFloat() / screenWidth
            } else {
                1f
            }
            refreshPreview()
        }

        setupDragToPosition()
    }

    /**
     * 在预览区拖动歌词块即可直接改位置，比拖滑块直观得多。
     */
    private fun setupDragToPosition() {
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        val screenWidthPx = resources.displayMetrics.widthPixels
        val screenHeightPx = resources.displayMetrics.heightPixels

        binding.previewLyricHost.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = config.x
                    startY = config.y
                    true
                }

                android.view.MotionEvent.ACTION_MOVE -> {
                    if (previewScale <= 0f) return@setOnTouchListener true
                    val dx = (event.rawX - downRawX) / previewScale
                    val dy = (event.rawY - downRawY) / previewScale
                    config = config.copy(
                        x = (startX + dx).roundToInt().coerceAtLeast(0),
                        y = (startY + dy).roundToInt().coerceAtLeast(0),
                    )
                    // 拖拽中只刷新必要的部分，避免每帧重建色板
                    binding.offsetXLabel.text =
                        getString(R.string.hud_label_offset_x, config.x)
                    binding.offsetYLabel.text =
                        getString(R.string.hud_label_offset_y, config.y)
                    binding.offsetXSlider.setValueSafely(config.x.toFloat(), screenWidthPx.toFloat())
                    binding.offsetYSlider.setValueSafely(config.y.toFloat(), screenHeightPx.toFloat())
                    refreshPreview()
                    persist()
                    true
                }

                else -> false
            }
        }
    }

    private fun refreshPreview() {
        val b = _binding ?: return
        previewView.applyConfig(config)

        // 按行数语义截取预览窗口，保证预览里的「上一行 / 当前行 / 下一行」与悬浮窗一致
        val count = config.lineCount.coerceIn(1, 3)
        val window = when (count) {
            1 -> listOf(previewLines[1])
            2 -> listOf(previewLines[1], previewLines[2])
            else -> previewLines
        }
        previewView.setLines(window, if (count >= 3) 1 else 0)

        val screenWidth = resources.displayMetrics.widthPixels
        val screenHeight = resources.displayMetrics.heightPixels
        val containerWidth = b.previewContainer.width.takeIf { it > 0 } ?: return
        val containerHeight = b.previewContainer.height.takeIf { it > 0 } ?: return
        if (screenWidth <= 0 || screenHeight <= 0) return

        // 按宽度缩放，保证字号/颜色所见即所得
        previewScale = containerWidth.toFloat() / screenWidth

        // 车机模式会放大 Activity 的 density，但悬浮窗跑在 Service 里、用的是系统 density，
        // 两者不一致会让预览的字号偏大 1.3 倍左右（调好的样子上车就对不上）。
        // 这里按比值补偿一次，让预览严格对齐悬浮窗的实际字号。
        val activityDensity = resources.displayMetrics.density
        val systemDensity = Resources.getSystem().displayMetrics.density
        val densityRatio = if (activityDensity > 0f) systemDensity / activityDensity else 1f

        // 字号也必须同比缩小，否则预览会比真机显示得更大
        previewView.renderScale = previewScale * densityRatio

        // 整屏在预览里的高度，通常远大于容器高度，需要「滑动窗口」跟随
        val scaledScreenHeight = screenHeight * previewScale
        val overflow = (scaledScreenHeight - containerHeight).coerceAtLeast(0f)

        val lyricTop = config.y * previewScale
        // 让歌词尽量停在容器垂直中部，同时不越界
        val canvasOffset = (lyricTop - containerHeight / 2f).coerceIn(0f, overflow)

        val lp = previewView.layoutParams as FrameLayout.LayoutParams
        lp.leftMargin = (config.x * previewScale).roundToInt()
        lp.topMargin = (lyricTop - canvasOffset).roundToInt().coerceAtLeast(0)
        lp.width = if (config.width > 0) {
            (config.width * previewScale).roundToInt().coerceAtLeast(1)
        } else {
            (containerWidth - lp.leftMargin).coerceAtLeast(0)
        }
        previewView.layoutParams = lp
        previewView.requestLayout()
    }

    // ---------------------------------------------------------------- 滑块

    private fun setupSliders() {
        val screenWidth = resources.displayMetrics.widthPixels
        val screenHeight = resources.displayMetrics.heightPixels

        binding.offsetXSlider.apply {
            valueFrom = 0f
            valueTo = screenWidth.toFloat()
            stepSize = 1f
            addOnChangeListener { _, value, fromUser ->
                if (fromUser) {
                    config = config.copy(x = value.roundToInt())
                    bindConfigToUi()
                    persist()
                }
            }
        }

        binding.offsetYSlider.apply {
            valueFrom = 0f
            valueTo = screenHeight.toFloat()
            stepSize = 1f
            addOnChangeListener { _, value, fromUser ->
                if (fromUser) {
                    config = config.copy(y = value.roundToInt())
                    bindConfigToUi()
                    persist()
                }
            }
        }

        binding.widthSlider.apply {
            valueFrom = 0f
            valueTo = screenWidth.toFloat()
            stepSize = 1f
            addOnChangeListener { _, value, fromUser ->
                if (fromUser) {
                    config = config.copy(width = value.roundToInt())
                    bindConfigToUi()
                    persist()
                }
            }
        }

        binding.textSizeSlider.apply {
            valueFrom = 12f
            valueTo = 96f
            stepSize = 1f
            addOnChangeListener { _, value, fromUser ->
                if (fromUser) {
                    config = config.copy(textSizeSp = value)
                    bindConfigToUi()
                    persist()
                }
            }
        }

        binding.lineSpacingSlider.addOnChangeListener { _, value, fromUser ->
            if (fromUser) {
                config = config.copy(lineSpacing = value)
                bindConfigToUi()
                persist()
            }
        }

        binding.lineCountSlider.addOnChangeListener { _, value, fromUser ->
            if (fromUser) {
                config = config.copy(lineCount = value.roundToInt().coerceIn(1, 3))
                bindConfigToUi()
                persist()
            }
        }

        binding.strokeWidthSlider.addOnChangeListener { _, value, fromUser ->
            if (fromUser) {
                config = config.copy(strokeWidth = value)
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

    // ---------------------------------------------------------------- 颜色

    private fun setupColorRows() {
        buildColorRow(binding.textColorRow, textColorDots) { color ->
            config = config.copy(textColor = color)
            bindConfigToUi()
            persist()
        }
        buildColorRow(binding.otherColorRow, otherColorDots) { color ->
            config = config.copy(otherTextColor = color)
            bindConfigToUi()
            persist()
        }
        buildColorRow(binding.strokeColorRow, strokeColorDots) { color ->
            config = config.copy(strokeColor = color)
            bindConfigToUi()
            persist()
        }
        refreshColorSelection(force = true)
    }

    private fun buildColorRow(
        container: android.widget.LinearLayout,
        out: MutableList<Pair<View, Int>>,
        onPick: (Int) -> Unit,
    ) {
        container.removeAllViews()
        out.clear()
        val size = dipToPix(40f).roundToInt()
        val margin = dipToPix(4f).roundToInt()

        presetColors.forEach { color ->
            val dot = View(requireContext())
            val lp = android.widget.LinearLayout.LayoutParams(size, size).apply {
                marginEnd = margin
            }
            dot.layoutParams = lp
            dot.setOnClickListener { onPick(color) }
            out.add(dot to color)
            container.addView(dot)
        }
    }

    /**
     * 只刷新选中圈，不重建圆点。
     *
     * 拖动滑块时 [bindConfigToUi] 会被高频调用，如果每次都重建 20 个 View 会明显掉帧。
     */
    private fun refreshColorSelection(force: Boolean = false) {
        if (!force &&
            lastTextColor == config.textColor &&
            lastOtherColor == config.otherTextColor &&
            lastStrokeColor == config.strokeColor
        ) {
            return
        }
        lastTextColor = config.textColor
        lastOtherColor = config.otherTextColor
        lastStrokeColor = config.strokeColor
        paintDots(textColorDots, config.textColor)
        paintDots(otherColorDots, config.otherTextColor)
        paintDots(strokeColorDots, config.strokeColor)
    }

    private fun paintDots(dots: List<Pair<View, Int>>, selected: Int) {
        val selectedStroke = dipToPix(3f).roundToInt()
        val normalStroke = dipToPix(1f).roundToInt()
        dots.forEach { (dot, color) ->
            dot.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
                if (color == selected) {
                    setStroke(selectedStroke, Color.parseColor("#FF4081"))
                } else {
                    setStroke(normalStroke, 0x33FFFFFF)
                }
            }
        }
    }

    // ---------------------------------------------------------------- 对齐

    private fun setupAlignment() {
        binding.alignGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            // 绑定 UI 期间会程序化 check()，此时不应反向写回配置
            if (isBindingUi) return@addOnButtonCheckedListener
            val alignment = when (checkedId) {
                R.id.alignLeft -> HudConfig.ALIGN_LEFT
                R.id.alignRight -> HudConfig.ALIGN_RIGHT
                else -> HudConfig.ALIGN_CENTER
            }
            config = config.copy(alignment = alignment)
            bindConfigToUi()
            persist()
        }
    }

    // ---------------------------------------------------------------- 开关

    private fun setupSwitchAndButtons() {
        binding.enableSwitch.setOnCheckedChangeListener { _, checked ->
            if (isBindingUi) return@setOnCheckedChangeListener
            config = config.copy(enabled = checked)
            persist()
            if (checked) {
                if (HudOverlayService.canDrawOverlays(requireContext())) {
                    HudOverlayService.start(requireContext())
                } else {
                    updatePermissionVisibility()
                }
            } else {
                HudOverlayService.stop(requireContext())
            }
        }

        binding.permissionButton.setOnClickListener {
            requestOverlayPermission()
        }

        binding.showFrameSwitch.setOnCheckedChangeListener { _, checked ->
            if (isBindingUi) return@setOnCheckedChangeListener
            config = config.copy(showFrame = checked)
            bindConfigToUi()
            persist()
        }

        binding.resetButton.setOnClickListener {
            config = HudConfig(enabled = config.enabled)
            bindConfigToUi()
            persist()
            if (config.enabled) {
                HudOverlayService.refresh(requireContext())
            }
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
            HudOverlayService.canDrawOverlays(requireContext())
        } else {
            true
        }
        binding.permissionButton.isVisible = !granted
    }

    // ---------------------------------------------------------------- 绑定

    /**
     * 把 [config] 的值刷到 UI 上。注意滑块要先临时摘掉监听再设值，
     * 否则会触发 onChange 造成递归重置。
     */
    private fun bindConfigToUi() {
        isBindingUi = true
        try {
            val screenWidth = resources.displayMetrics.widthPixels

            binding.enableSwitch.isChecked = config.enabled
            binding.showFrameSwitch.isChecked = config.showFrame

            binding.offsetXSlider.setValueSafely(config.x.toFloat(), screenWidth.toFloat())
            binding.offsetYSlider.setValueSafely(
                config.y.toFloat(),
                resources.displayMetrics.heightPixels.toFloat(),
            )
            binding.widthSlider.setValueSafely(config.width.toFloat(), screenWidth.toFloat())
            binding.textSizeSlider.setValueSafely(config.textSizeSp, 96f)
            binding.lineSpacingSlider.setValueSafely(config.lineSpacing, 2f)
            binding.lineCountSlider.setValueSafely(config.lineCount.toFloat(), 3f)
            binding.strokeWidthSlider.setValueSafely(config.strokeWidth, 8f)
            binding.bgAlphaSlider.setValueSafely(config.bgAlpha.toFloat(), 255f)

            binding.offsetXLabel.text = getString(R.string.hud_label_offset_x, config.x)
            binding.offsetYLabel.text = getString(R.string.hud_label_offset_y, config.y)
            binding.widthLabel.text = if (config.width <= 0) {
                getString(R.string.hud_label_width_auto)
            } else {
                getString(R.string.hud_label_width, config.width)
            }
            binding.textSizeLabel.text =
                getString(R.string.hud_label_text_size, config.textSizeSp)
            binding.lineSpacingLabel.text =
                getString(R.string.hud_label_line_spacing, config.lineSpacing)
            binding.lineCountLabel.text = when (config.lineCount.coerceIn(1, 3)) {
                1 -> getString(R.string.hud_line_count_1)
                3 -> getString(R.string.hud_line_count_3)
                else -> getString(R.string.hud_line_count_2)
            }
            // 只有 1 行时没有「其他行」，颜色设置没有意义，整块收起
            binding.otherColorBlock.isVisible = config.lineCount > 1
            binding.strokeWidthLabel.text =
                getString(R.string.hud_label_stroke_width, config.strokeWidth)
            binding.bgAlphaLabel.text = getString(R.string.hud_label_bg_alpha, config.bgAlpha)

            when (config.alignment) {
                HudConfig.ALIGN_LEFT -> binding.alignGroup.check(R.id.alignLeft)
                HudConfig.ALIGN_RIGHT -> binding.alignGroup.check(R.id.alignRight)
                else -> binding.alignGroup.check(R.id.alignCenter)
            }

            refreshColorSelection()
            refreshPreview()
        } finally {
            isBindingUi = false
        }
    }

    /**
     * 带范围钳制的设值。
     *
     * 注意顺序：如果先缩小 valueTo 再去设 value，Material Slider 的范围校验会因为
     * 「当前值 > 新上限」直接抛异常（横竖屏切换、屏幕尺寸变化时必然触发）。
     * 所以统一按「先放宽上限 → 再设值 → 最后收紧上限」的顺序处理。
     */
    private fun com.google.android.material.slider.Slider.setValueSafely(
        value: Float,
        max: Float,
    ) {
        val upper = max.coerceAtLeast(valueFrom + 1f)
        if (valueTo < upper) {
            valueTo = upper
        }
        var target = value.coerceIn(valueFrom, upper)
        // Slider 要求 value 必须精确落在 stepSize 网格上，否则抛 IllegalStateException。
        // 配置从 SharedPreferences 恢复，历史遗留值可能不在网格上，这里统一对齐一次。
        if (stepSize > 0f) {
            val steps = Math.round((target - valueFrom) / stepSize)
            target = (valueFrom + steps * stepSize).coerceIn(valueFrom, upper)
        }
        if (this.value != target) {
            this.value = target
        }
        if (valueTo != upper) {
            valueTo = upper
        }
    }

    private fun persist() {
        HudConfigStore.save(requireContext(), config)
        // 悬浮层服务注册了 SharedPreferences 监听，会自己实时拿到新配置并原地更新，
        // 所以这里不再逐次 startService，避免拖动滑块时高频拉起前台服务。
    }

    override fun onResume() {
        super.onResume()
        // 从播放器退回来、或者底部栏刚显隐完，重新量一次
        bottomPadder?.update()
        updatePermissionVisibility()
        if (config.enabled && HudOverlayService.canDrawOverlays(requireContext())) {
            HudOverlayService.refresh(requireContext())
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}

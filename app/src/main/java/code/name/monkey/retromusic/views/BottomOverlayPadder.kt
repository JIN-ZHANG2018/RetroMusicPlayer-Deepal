/*
 * Copyright (c) 2020 Hemanth Savarla.
 *
 * Licensed under the GNU General Public License v3
 *
 * This is free software: you can redistribute it and/or modify it under the terms
 * of the GNU General Public License as published by the Free Software Foundation
 * either version 3 of the License, or (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 */
package code.name.monkey.retromusic.views

import android.view.View
import androidx.fragment.app.Fragment
import com.google.android.material.bottomsheet.BottomSheetBehavior
import code.name.monkey.retromusic.R

/**
 * 给「整页滚动、底部有浮层压着」的设置页留出能被看见的底部空间。
 *
 * 迷你播放条不是页面的一部分，它是压在本页之上的一个底部面板浮层：
 * 面板的 peek 高度 = 迷你播放条 + 系统底部 inset，底部导航栏显示时还要再加一段。
 * 也就是说，**页面底部有多少被挡住，是运行时才算得出来的**——写死一个 dp 值
 * 必然有一类设备不对：手机上 56dp 够用，车机上 inset 大得多，写死 100dp 正好差一截，
 * 最后一个按钮就半截压在播放条底下，既点不到也看不清。
 *
 * 这里不读配置、不去猜，直接量「本页底边」和「浮层顶边」的屏幕上位置，差多少补多少。
 * 这个差值的额外好处是：底部导航栏、系统 inset、车机模式整体缩放，全都自动算进去了。
 */
class BottomOverlayPadder(
    private val host: Fragment,
    private val content: View,
    private val gapDp: Int = 20,
    private val minPaddingDp: Int = 24,
    private val fallbackDp: Int = 100,
) {

    /** 上一次量到的遮挡高度：播放器展开、布局未就绪时要沿用它，不能重算 */
    private var lastOverlayPx = -1

    /** 布局就绪后调用一次；之后播放条高度变化时（重连、清空队列）再调用 */
    fun update() {
        val context = content.context
        val root = host.view ?: return

        val density = context.resources.displayMetrics.density
        val gap = (gapDp * density).toInt()
        val minimum = (minPaddingDp * density).toInt()
        val fallback = (fallbackDp * density).toInt()

        val overlay = measureOverlay(root)
        val pad = bottomPaddingPx(overlay, gap, minimum, fallback)

        if (content.paddingBottom != pad) {
            content.setPaddingRelative(
                content.paddingStart,
                content.paddingTop,
                content.paddingEnd,
                pad,
            )
        }
    }

    /** 底部浮层压住本页的高度（px），量不到时返回 -1 */
    private fun measureOverlay(root: View): Int {
        val activity = host.activity ?: return lastOverlayPx
        val panel = activity.findViewById<View>(R.id.slidingPanel) ?: return -1

        val behavior = runCatching { BottomSheetBehavior.from(panel) }.getOrNull()

        // 播放器展开时面板盖住整屏，这时量出来的「重叠」等于整页高度，不能当真
        if (behavior != null && behavior.state != BottomSheetBehavior.STATE_COLLAPSED) {
            return lastOverlayPx
        }

        // 面板还没完成定位时 top 还是 0，这时候量出来的是整屏高度，同样是假数
        if (panel.height <= 0 || panel.top <= 0) return lastOverlayPx

        val rootLocation = IntArray(2).also { root.getLocationOnScreen(it) }
        val panelLocation = IntArray(2).also { panel.getLocationOnScreen(it) }
        val overlap = rootLocation[1] + root.height - panelLocation[1]

        // 布局抖动期这个差值可能离谱，夹一下再采信
        val sane = overlap.coerceIn(0, (root.height * 3) / 5)
        lastOverlayPx = sane
        return sane
    }
}

/**
 * 由「遮挡高度」算出内容该留多少底部空白。
 *
 * 抽成纯函数是为了能单测——这里最容易悄悄改坏的一条规则是：
 * **量不到（overlay < 0）时不许缩小留白**。若退化成 `maxOf(min, overlay + gap)`，
 * 布局未就绪的那一瞬间就会把 padding 压到最小值，按钮重新掉回播放条底下，
 * 而且只在真机上偶发，几十次单元测试都不会发现。
 *
 * @param overlayPx 底部浮层压住本页的高度；负数表示这次没量到
 * @param gapPx 浮层上方希望保留的空隙
 * @param minPx 没有任何浮层时的最小留白
 * @param fallbackPx 量不到时沿用的保守留白
 */
internal fun bottomPaddingPx(
    overlayPx: Int,
    gapPx: Int,
    minPx: Int,
    fallbackPx: Int,
): Int = if (overlayPx < 0) fallbackPx else maxOf(minPx, overlayPx + gapPx)

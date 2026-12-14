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
package code.name.monkey.retromusic.extensions

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.drawable.Drawable
import android.os.PowerManager
import android.widget.Toast
import androidx.annotation.*
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.content.getSystemService
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import androidx.navigation.fragment.NavHostFragment
import code.name.monkey.retromusic.ACTION_LYRICS_BINDING_CHANGED
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.activities.base.AbsSlidingMusicPanelActivity
import code.name.monkey.retromusic.misc.LibraryRescan
import code.name.monkey.retromusic.util.PreferenceUtil
import kotlinx.coroutines.launch
import com.google.android.material.appbar.MaterialToolbar

fun Fragment.getIntRes(@IntegerRes int: Int): Int {
    return resources.getInteger(int)
}

fun Context.getIntRes(@IntegerRes int: Int): Int {
    return resources.getInteger(int)
}

val Context.generalThemeValue
    get() = PreferenceUtil.getGeneralThemeValue(isSystemDarkModeEnabled())

fun Context.isSystemDarkModeEnabled(): Boolean {
    val isBatterySaverEnabled =
        (getSystemService<PowerManager>())?.isPowerSaveMode ?: false
    val isDarkModeEnabled =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    return isBatterySaverEnabled or isDarkModeEnabled
}

@Suppress("DEPRECATION")
inline fun <reified T : Any> Fragment.extra(key: String, default: T? = null) = lazy {
    val value = arguments?.get(key)
    if (value is T) value else default
}

@Suppress("DEPRECATION")
inline fun <reified T : Any> Fragment.extraNotNull(key: String, default: T? = null) = lazy {
    val value = arguments?.get(key)
    requireNotNull(if (value is T) value else default) { key }
}

fun AppCompatActivity.currentFragment(navHostId: Int): Fragment? {
    val navHostFragment: NavHostFragment =
        supportFragmentManager.findFragmentById(navHostId) as NavHostFragment
    return navHostFragment.childFragmentManager.fragments.firstOrNull()
}

@Suppress("UNCHECKED_CAST")
fun <T> AppCompatActivity.whichFragment(@IdRes id: Int): T {
    return supportFragmentManager.findFragmentById(id) as T
}

@Suppress("UNCHECKED_CAST")
fun <T> Fragment.whichFragment(@IdRes id: Int): T {
    return childFragmentManager.findFragmentById(id) as T
}

fun Fragment.showToast(@StringRes stringRes: Int, duration: Int = Toast.LENGTH_SHORT) {
    showToast(getString(stringRes), duration)
}

fun Fragment.showToast(message: String, duration: Int = Toast.LENGTH_SHORT) {
    Toast.makeText(requireContext(), message, duration).show()
}

fun Context.getDrawableCompat(@DrawableRes drawableRes: Int): Drawable {
    return AppCompatResources.getDrawable(this, drawableRes)!!
}

fun Fragment.getDrawableCompat(@DrawableRes drawableRes: Int): Drawable {
    return AppCompatResources.getDrawable(requireContext(), drawableRes)!!
}

fun Fragment.applyToolbar(toolbar: MaterialToolbar) {
    (requireActivity() as AppCompatActivity).applyToolbar(toolbar)
}

fun Fragment.dip(@DimenRes id: Int): Int {
    return resources.getDimensionPixelSize(id)
}

/**
 * 手动关联/取消关联歌词后广播一次，让正在显示的封面歌词等视图立刻换词。
 * HUD 通道的刷新由 MusicService 自己处理。
 */
fun Context.notifyLyricsBindingChanged() {
    LocalBroadcastManager.getInstance(applicationContext)
        .sendBroadcast(Intent(ACTION_LYRICS_BINDING_CHANGED))
}

/**
 * 重新扫描本地歌曲，扫完刷新曲库。
 *
 * 曲库读的是系统 MediaStore，所以「新拷进来的歌看不见」多半不是 App 没刷新，
 * 而是系统媒体库还不知道这些文件——先让系统扫一遍，再刷新界面才有意义。
 * 具体扫哪些目录见 [code.name.monkey.retromusic.misc.LibraryRescan]。
 */
fun Fragment.rescanLocalSongs() {
    val appContext = requireContext().applicationContext
    Toast.makeText(appContext, R.string.rescan_running, Toast.LENGTH_SHORT).show()

    viewLifecycleOwner.lifecycleScope.launch {
        LibraryRescan.run(appContext)
        (activity as? AbsSlidingMusicPanelActivity)?.refreshLibrary()
        Toast.makeText(appContext, R.string.rescan_done, Toast.LENGTH_SHORT).show()
    }
}

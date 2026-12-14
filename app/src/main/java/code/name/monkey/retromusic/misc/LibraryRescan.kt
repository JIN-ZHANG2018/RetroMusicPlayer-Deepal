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
package code.name.monkey.retromusic.misc

import android.content.Context
import android.media.MediaScannerConnection
import android.os.Environment
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * 重新扫描本地歌曲。
 *
 * 曲库读的是 MediaStore，不是自己维护的索引。所以「新拷进来的歌看不见」的原因
 * 通常不是 App 没刷新，而是**系统媒体库还不知道这些文件存在**——用 U 盘/SMB 拷进来、
 * 或者拷贝过程中没触发系统扫描，就会出现这种情况。刷新界面没用，必须先让系统扫一遍。
 *
 * 做法就是调用系统媒体扫描器：把一个目录交给它，它会递归扫下去、把结果写进 MediaStore。
 * 写完之后 MediaStore 的 ContentObserver 会通知 App，曲库自己就刷新了。
 */
object LibraryRescan {

    /** 等系统扫描起效的上限。超时不算失败：扫描仍在后台跑，只是不等了 */
    private const val TIMEOUT_MS = 30_000L

    /** 各卷上优先扫描的目录：绝大多数人把歌放在这几个地方 */
    private val LIKELY_DIRS = listOf("Music", "Download", "Documents", "Recordings")

    /**
     * 触发一次全盘重新扫描。
     *
     * 只扫「放歌的目录」而不是整个存储根目录：整根扫一遍在车机上可能跑几分钟，
     * 而扫描是同步写入 MediaStore 的，跑太久反而让用户以为卡死。
     * 如果某个卷上那几个目录都不存在，才退回到扫卷根。
     */
    suspend fun run(context: Context) {
        val targets = scanTargets(context)
        if (targets.isEmpty()) return

        withContext(Dispatchers.IO) {
            val firstCallback = CompletableDeferred<Unit>()
            MediaScannerConnection.scanFile(
                context.applicationContext,
                targets.toTypedArray(),
                null,
            ) { _, _ ->
                // 回调按文件逐个来；只要来了第一个，就说明扫描确实跑起来了
                if (!firstCallback.isCompleted) firstCallback.complete(Unit)
            }
            withTimeoutOrNull(TIMEOUT_MS) { firstCallback.await() }
        }
    }

    private fun scanTargets(context: Context): List<String> {
        val roots = volumeRoots(context)
        val targets = ArrayList<String>(roots.size)

        for (root in roots) {
            val existing = LIKELY_DIRS
                .map { File(root, it) }
                .filter { it.isDirectory }
            if (existing.isEmpty()) {
                // 这个卷上没有常见的放歌目录，就扫它本身
                if (File(root).isDirectory) targets.add(root)
            } else {
                existing.forEach { targets.add(it.absolutePath) }
            }
        }
        return targets
    }

    /**
     * 枚举所有外部存储卷。
     *
     * 用 `getExternalFilesDirs` 而不是写死 /storage/emulated/0：
     * 车机上经常插着 U 盘或 TF 卡，歌就在那儿，而主存储里一首都没有。
     * 该 API 会返回每个卷上的 App 私有目录，截掉 /Android/ 之后就是卷根。
     */
    private fun volumeRoots(context: Context): List<String> {
        val roots = LinkedHashSet<String>()

        context.getExternalFilesDirs(null).forEach { dir ->
            val path = dir?.absolutePath ?: return@forEach
            val cut = path.indexOf("/Android/")
            roots.add(if (cut > 0) path.substring(0, cut) else path)
        }
        roots.add(Environment.getExternalStorageDirectory().absolutePath)
        return roots.filter { File(it).isDirectory }
    }
}

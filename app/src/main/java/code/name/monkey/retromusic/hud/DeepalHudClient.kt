/*
 * Copyright (c) 2020 Hemanth Savarla.
 *
 * Licensed under the GNU General Public License v3
 *
 * This is free software: you can redistribute it and/or modify it under the
 * terms of the GNU General Public License as published by the Free Software
 * Foundation, either version 3 of the License, or (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 */
package code.name.monkey.retromusic.hud

import android.util.Log
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 直连车机 HUD 域的歌词推送客户端。
 *
 * 这是三条通道里**唯一被系统包证实的机制**：深蓝 OS 4.0 的 HUD 歌词
 * 不走 MediaSession，而是由 `com.mega.car` / `com.mega.media` 通过一条
 * 私有 TCP 连接（端口 50050）把「当前句 + 下一句」直接写进 HUD 域。
 * 报文格式见 [DeepalHudProtocol]。
 *
 * ## 为什么可以第三方直连
 *
 * 逆向出来的客户端流程里**没有握手、没有鉴权、没有设备号**：
 * `TcpManager.connect()` 只是 `new Socket()` + `connect()`，
 * 之后 `send()` 把编码好的字节 `write()` 出去。包头里也没有任何身份字段。
 * 所以只要能路由到那个 IP，任何进程都能发同样的帧。
 *
 * ## 三个候选地址
 *
 * 车机源码里按车型分支挑地址：
 * - `172.30.100.1` —— Andes 平台
 * - `192.168.0.16` —— 带独立 HUD 域控的车型
 * - `192.168.0.100` —— 默认
 *
 * SL03 属于哪一支无法从包名判断，所以这里按顺序逐个试连，第一个连通的就用。
 *
 * ## 心跳
 *
 * HUD 会主动下发 `headType = 0` 的心跳帧，客户端**必须原样回一帧**，
 * 否则对端会当作死链断开。这个行为在 `TcpManager$HeartThread` 里
 * 写得非常明确：读到魔数 `21 2C 37 42` + headType `0` 就回一个 9 字节空帧。
 * 不回心跳，歌词最多显示几秒就断。
 */
object DeepalHudClient {

    private const val TAG = "DeepalHud"

    /** 协议端口，来自 `TcpManager.DOMAIN_PORT` */
    const val PORT = 50050

    /** 三个候选地址，顺序与车机源码的分支顺序一致 */
    val CANDIDATE_HOSTS = listOf("192.168.0.100", "192.168.0.16", "172.30.100.1")

    private const val CONNECT_TIMEOUT_MS = 1500
    private const val RECONNECT_DELAY_MS = 4000L
    private const val SEND_QUEUE_IDLE_MS = 300L

    /** PlaybackStateCompat.STATE_NONE：车机收到这一帧就清空歌词显示 */
    private const val PLAY_STATE_NONE = 0

    enum class State {
        /** 通道关闭 */
        OFF,

        /** 正在逐个尝试候选地址 */
        CONNECTING,

        /** 已连通，正在推送 */
        CONNECTED,

        /** 三个地址都连不上——车机不在同一网段，或者 HUD 不接受额外连接 */
        FAILED,
    }

    data class Status(
        val state: State,
        val host: String? = null,
        val sentFrames: Int = 0,
        val heartbeats: Int = 0,
        val lastError: String? = null,
    ) {
        val summary: String
            get() = when (state) {
                State.OFF -> "off"
                State.CONNECTING -> "connecting"
                State.CONNECTED -> "connected to $host:$PORT · $sentFrames frames"
                State.FAILED -> "cannot reach HUD" + (lastError?.let { " ($it)" } ?: "")
            }
    }

    // ------------------------------------------------------------ 配置（随时可变）

    @Volatile
    private var enabled = false

    /** 空串表示自动挑选；否则固定用这个地址 */
    @Volatile
    private var hostOverride: String = ""

    /** 报文里的来源类型，见 [DeepalHudProtocol.TYPE_BLUETOOTH] */
    @Volatile
    private var sourceType: Int = DeepalHudProtocol.TYPE_BLUETOOTH

    // ------------------------------------------------------------ 运行时状态

    @Volatile
    private var status: Status = Status(State.OFF)

    @Volatile
    private var socket: Socket? = null

    @Volatile
    private var output: OutputStream? = null

    private val writeLock = Any()
    private val sentCounter = AtomicInteger(0)
    private val heartbeatCounter = AtomicInteger(0)

    /** 待发队列。容量很小：歌词只需要「最新一帧」，堆积说明链路已经卡死 */
    private val queue = LinkedBlockingQueue<ByteArray>(8)

    /**
     * 去重状态：上一帧的内容指纹 + 它是在第几条链路上发出去的。
     *
     * 只用内容指纹去重是不够的。链路断过之后，车机那边已经不知道当前是第几句了，
     * 必须把当前句补发一次；而「连接建立」发生在工作线程、`push` 发生在主线程，
     * 用「连接时把指纹清空」的写法会和 `push` 撞车——清空动作可能落在两次
     * `push` 之间，于是同一句被推两帧，也可能落在 `push` 之后，于是补发丢了。
     *
     * 记下链路序号之后这件事就没有竞态了：内容没变**且**链路没变才跳过，
     * 换了链路自然就会重发一次。
     */
    @Volatile
    private var lastFingerprint: String? = null

    @Volatile
    private var lastFingerprintLink: Int = -1

    /** 每成功建立一条链路递增一次，用来判断「要不要补发当前句」 */
    private val linkSerial = AtomicInteger(0)

    /** 当前工作线程，仅供诊断 */
    @Volatile
    private var worker: Thread? = null

    /** 每次 start/stop 递增，让旧线程自己退出，避免重复 start 出现两条链路 */
    private val generation = AtomicInteger(0)

    /** 置上后写线程会在发完当前队列（那条清空帧）之后自己断开 */
    private val clearBeforeStop = AtomicBoolean(false)

    // ------------------------------------------------------------ 对外 API

    fun status(): Status = status

    /**
     * 应用配置。可在任意线程调用：参数变化时会自动重新连接或断开。
     */
    fun configure(enabled: Boolean, hostOverride: String, sourceType: Int) {
        val changed = this.enabled != enabled ||
            this.hostOverride != hostOverride ||
            this.sourceType != sourceType
        this.enabled = enabled
        this.hostOverride = hostOverride
        this.sourceType = sourceType

        if (!enabled) {
            stop()
        } else if (changed) {
            restart()
        }
    }

    /**
     * 推一帧歌词。内容没变就不发，避免把链路刷爆。
     *
     * 可在主线程调用：真正的写 socket 发生在工作线程。
     */
    fun push(playState: Int, songTitle: String, currentLine: String, nextLine: String) {
        if (!enabled) return

        val fingerprint = "$playState\u0000$sourceType\u0000$songTitle\u0000$currentLine\u0000$nextLine"
        val link = linkSerial.get()
        if (fingerprint == lastFingerprint && link == lastFingerprintLink) return
        lastFingerprint = fingerprint
        lastFingerprintLink = link

        val frame = DeepalHudProtocol.encodeLyric(
            playState = playState,
            type = sourceType,
            songTitle = songTitle,
            currentLine = currentLine,
            nextLine = nextLine,
        )
        // 队列满了丢掉最旧的一帧：宁可少一帧，也不要让 HUD 显示落后好几秒的歌词
        if (!queue.offer(frame)) {
            queue.poll()
            queue.offer(frame)
        }
    }

    /** 停止并断开。设置页关闭开关、服务销毁时调用 */
    fun stop() {
        clearBeforeStop.set(false)
        enabled = false
        lastFingerprint = null
        queue.clear()
        closeSocket()
        status = Status(State.OFF)
        generation.incrementAndGet()
    }

    /**
     * 先给车机发一帧「什么都没有」，再断开。
     *
     * 熄火/关机时用：HUD 上最后一句歌词会一直挂着，下次上车看着像卡死。
     * 直接 [stop] 会清空发送队列，这一帧就丢在半路上了，所以要专门的路径：
     * 帧入队并打上标记，写线程把它写完才真正关 socket。
     */
    fun stopWithClear() {
        if (!enabled) {
            stop()
            return
        }
        val frame = DeepalHudProtocol.encodeLyric(
            playState = PLAY_STATE_NONE,
            type = sourceType,
            songTitle = "",
            currentLine = "",
            nextLine = "",
        )
        lastFingerprint = null
        queue.clear()
        clearBeforeStop.set(true)
        queue.offer(frame)
    }

    /**
     * 清掉去重指纹，让下一次 [push] 无论内容有没有变都真的发出去。
     * 设置页的「立即重新发送」用得到。
     */
    fun forceResend() {
        lastFingerprint = null
        lastFingerprintLink = -1
    }

    private fun restart() {
        stop()
        enabled = true
        start()
    }

    private fun start() {
        val gen = generation.incrementAndGet()
        status = Status(State.CONNECTING)
        // 不检查上一条线程是否还活着：它最多 300ms 后就会看到代际变化自行退出，
        // 而如果在这里 return，删除的是「新一代永远起不来」这条更严重的路径。
        // 旧线程在碰到 socket 之前都会先比对代际，所以重叠这一小段时间是安全的。
        val thread = Thread({ runLoop(gen) }, "DeepalHudClient")
        thread.isDaemon = true
        worker = thread
        thread.start()
    }

    // ------------------------------------------------------------ 工作线程

    private fun runLoop(gen: Int) {
        while (gen == generation.get()) {
            if (!enabled) return

            if (socket == null) {
                // 关机路径且根本还没连上：不必再花几秒去逐个探测地址，直接收工
                if (clearBeforeStop.get()) {
                    clearBeforeStop.set(false)
                    enabled = false
                    status = Status(State.OFF)
                    generation.incrementAndGet()
                    return
                }
                if (!connectAny(gen)) {
                    if (gen != generation.get()) return
                    status = Status(State.FAILED, null, sentCounter.get(), heartbeatCounter.get())
                    if (!sleepInterruptible(RECONNECT_DELAY_MS, gen)) return
                    continue
                }
            }

            val frame = try {
                queue.poll(SEND_QUEUE_IDLE_MS, TimeUnit.MILLISECONDS)
            } catch (e: InterruptedException) {
                return
            }
            if (gen != generation.get()) return
            if (frame != null && !writeFrame(frame, isLyric = true)) {
                // 写失败说明链路已经断了，下一轮重新连
                closeSocket()
                status = status.copy(state = State.CONNECTING, lastError = "write failed")
            }

            // 关机路径：清空帧写完（队列已空）才断开。
            // 先断开的话这一帧会丢在路上，HUD 就一直停在最后一句上。
            if (clearBeforeStop.get() && queue.isEmpty()) {
                clearBeforeStop.set(false)
                enabled = false
                closeSocket()
                status = Status(State.OFF)
                generation.incrementAndGet()
                return
            }
        }
    }

    private fun connectAny(gen: Int): Boolean {
        val hosts = if (hostOverride.isNotBlank()) listOf(hostOverride) else CANDIDATE_HOSTS
        for (host in hosts) {
            if (!enabled || gen != generation.get()) return false
            status = Status(State.CONNECTING, host, sentCounter.get(), heartbeatCounter.get())
            val candidate = Socket()
            try {
                candidate.tcpNoDelay = true
                candidate.connect(InetSocketAddress(host, PORT), CONNECT_TIMEOUT_MS)
                // 连上之后再看一眼代际：中途被 stop/restart 的话这个 socket 是野的，
                // 必须自己关掉，不能留给新一代（它的状态机里没有这个连接）。
                if (gen != generation.get()) {
                    runCatching { candidate.close() }
                    return false
                }
                synchronized(writeLock) {
                    socket = candidate
                    output = candidate.getOutputStream()
                }
                startReader(host, candidate)
                // 先递增链路序号，再对外宣布 CONNECTED。
                // 顺序反过来的话，外部看到「已连接」的那一刻去重状态可能还是上一条链路的，
                // 于是紧接着的一次 push 会被误判成重复而丢掉——正好丢掉重连后最该补发的那一帧。
                // 新链路：序号一变，下一次 push 无论内容有没有变都会真的发出去
                linkSerial.incrementAndGet()
                status = Status(State.CONNECTED, host, sentCounter.get(), heartbeatCounter.get())
                log { Log.i(TAG, "connected to HUD at $host:$PORT") }
                return true
            } catch (e: Exception) {
                runCatching { candidate.close() }
                status = Status(State.CONNECTING, host, sentCounter.get(), heartbeatCounter.get(), e.message)
                log { Log.d(TAG, "connect $host:$PORT failed: ${e.message}") }
            }
        }
        return false
    }

    /**
     * 读线程：只做两件事——应答心跳、把非歌词帧读掉。
     *
     * 不能偷懒只 close 不读：HUD 是持续发心跳的，不读会让接收缓冲塞满，
     * 之后连心跳都收不到，链路会被对端判死。
     */
    private fun startReader(host: String, socket: Socket) {
        val thread = Thread({
            val buffer = ByteArray(DeepalHudProtocol.HEAD_LENGTH)
            val input: InputStream = try {
                socket.getInputStream()
            } catch (e: IOException) {
                return@Thread
            }
            while (this.socket === socket && !socket.isClosed) {
                try {
                    if (!readFully(input, buffer, buffer.size)) break
                    if (!DeepalHudProtocol.looksLikeFrame(buffer)) {
                        log { Log.w(TAG, "unexpected bytes from HUD, dropping link") }
                        break
                    }
                    val total = DeepalHudProtocol.totalLengthOf(buffer)
                    val rest = total - DeepalHudProtocol.HEAD_LENGTH
                    if (rest > 0 && !skipFully(input, rest)) break

                    if (DeepalHudProtocol.headTypeOf(buffer) == DeepalHudProtocol.HEAD_HEART) {
                        // 心跳单独计数：它不代表歌词真的发出去了，
                        // 混在一起数会让人误判成「已经在推歌词了」
                        if (writeFrame(DeepalHudProtocol.encodeHeartbeat(), isLyric = false)) {
                            heartbeatCounter.incrementAndGet()
                        }
                    }
                } catch (e: IOException) {
                    log { Log.d(TAG, "reader of $host ended: ${e.message}") }
                    break
                }
            }
            // 对端断开或读出错：让工作线程下一轮重连
            if (this.socket === socket) closeSocket()
        }, "DeepalHudReader")
        thread.isDaemon = true
        thread.start()
    }

    private fun writeFrame(frame: ByteArray, isLyric: Boolean): Boolean {
        synchronized(writeLock) {
            val stream = output ?: return false
            return try {
                stream.write(frame)
                stream.flush()
                if (isLyric) sentCounter.incrementAndGet()
                status = status.copy(
                    state = State.CONNECTED,
                    sentFrames = sentCounter.get(),
                    heartbeats = heartbeatCounter.get(),
                )
                true
            } catch (e: IOException) {
                log { Log.w(TAG, "write failed: ${e.message}") }
                false
            }
        }
    }

    private fun closeSocket() {
        synchronized(writeLock) {
            val current = socket
            socket = null
            output = null
            runCatching { current?.close() }
        }
    }

    private fun sleepInterruptible(ms: Long, gen: Int): Boolean {
        var left = ms
        while (left > 0) {
            if (gen != generation.get() || !enabled) return false
            val step = minOf(left, 200L)
            try {
                Thread.sleep(step)
            } catch (e: InterruptedException) {
                return false
            }
            left -= step
        }
        return gen == generation.get() && enabled
    }

    private fun readFully(input: InputStream, buffer: ByteArray, length: Int): Boolean {
        var read = 0
        while (read < length) {
            val n = input.read(buffer, read, length - read)
            if (n < 0) return false
            read += n
        }
        return true
    }

    private fun skipFully(input: InputStream, length: Int): Boolean {
        var left = length
        val scratch = ByteArray(minOf(left, 512))
        while (left > 0) {
            val n = input.read(scratch, 0, minOf(left, scratch.size))
            if (n < 0) return false
            left -= n
        }
        return true
    }

    /**
     * 日志绝不能让推送线程挂掉。
     *
     * 这条链路的失败是**静默**的——车机不会报错，只是不显示。
     * 如果某个日志调用本身抛异常（混淆后的构建、被裁剪的 Log 实现、
     * 单测环境里的 android.jar 桩），工作线程会当场死掉，
     * 而用户只会看到「歌词又不动了」，没有任何线索。
     */
    private inline fun log(block: () -> Unit) {
        try {
            block()
        } catch (ignored: Throwable) {
            // 故意吞掉：日志失败不影响协议本身
        }
    }
}

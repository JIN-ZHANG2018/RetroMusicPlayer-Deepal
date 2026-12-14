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

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.fail
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 用真实 socket 端到端验证 [DeepalHudClient]。
 *
 * 这里不是模拟协议，而是**当一次假 HUD**：在本机 50050 端口起一个服务器，
 * 让真实客户端去连，收到的字节按逆向出来的结构解析，心跳也照发。
 *
 * 之所以值得写这么重的测试：这条链路在车上失败时是完全静默的——
 * 车机不会报错，只会「什么都不显示」。线程没起来、连接没发出、
 * 心跳没回、报文长度算错，这几种故障在现场表现一模一样，
 * 只有在这里把它们逐个钉死，才能把「装到车上没用」的概率压下来。
 */
class DeepalHudClientTest {

    private lateinit var server: ServerSocket
    private var serverThread: Thread? = null

    /** 服务器侧收到的第一个连接，测试方法直接在上面读写 */
    @Volatile
    private var accepted: Socket? = null

    private val acceptedLatch = CountDownLatch(1)

    @Before
    fun setUp() {
        // 客户端是全局单例，上一个用例的线程可能还卡在 connect 里。
        // 不把它彻底停干净就开始监听，那个残留连接会先一步落进新 ServerSocket
        // 的 backlog，accept 拿到的就是一条已经半死的链路——现象是「客户端连上了
        // 却一个字节都收不到」，和真实的协议 bug 长得一模一样。
        DeepalHudClient.stop()
        Thread.sleep(QUIESCE_MS)

        server = ServerSocket(DeepalHudClient.PORT, 4, InetAddress.getByName("127.0.0.1"))
        serverThread = Thread({
            try {
                accepted = server.accept()
                acceptedLatch.countDown()
            } catch (ignored: Exception) {
                // 测试结束时关闭 server 会让 accept 抛异常，属正常
            }
        }, "FakeHudAccept")
        serverThread?.isDaemon = true
        serverThread?.start()
    }

    @After
    fun tearDown() {
        DeepalHudClient.stop()
        runCatching { accepted?.close() }
        runCatching { server.close() }
        serverThread?.interrupt()
        // 让工作线程退出并释放端口，避免影响下一个用例
        Thread.sleep(QUIESCE_MS)
    }

    // ---------------------------------------------------------------- 用例

    @Test
    fun `client connects and sends the lyric frame byte for byte`() {
        DeepalHudClient.configure(
            enabled = true,
            hostOverride = "127.0.0.1",
            sourceType = DeepalHudProtocol.TYPE_BLUETOOTH,
        )
        DeepalHudClient.forceResend()
        DeepalHudClient.push(
            playState = 3,
            songTitle = "夜",
            currentLine = "乌兰巴托",
            nextLine = "下一句",
        )

        val socket = awaitConnection()
        val frame = readFrame(socket)

        assertNotNull(frame)
        // 包头：魔数 + 歌词类型 + 总长（小端）
        assertTrue(DeepalHudProtocol.looksLikeFrame(frame!!))
        assertEquals(DeepalHudProtocol.HEAD_LYRICS, DeepalHudProtocol.headTypeOf(frame))
        assertEquals(frame.size, DeepalHudProtocol.totalLengthOf(frame))

        val parsed = parseLyric(frame)
        assertEquals(3, parsed.playState)
        assertEquals(DeepalHudProtocol.TYPE_BLUETOOTH, parsed.type)
        assertEquals("夜", parsed.name)
        assertEquals("乌兰巴托", parsed.current)
        assertEquals("下一句", parsed.next)
    }

    @Test
    fun `repeating the same line does not flood the link`() {
        DeepalHudClient.configure(
            enabled = true,
            hostOverride = "127.0.0.1",
            sourceType = DeepalHudProtocol.TYPE_BLUETOOTH,
        )
        DeepalHudClient.forceResend()

        // 等客户端把链路账记完再推，否则测的是时序竞态
        val socket = awaitConnected()
        DeepalHudClient.push(3, "歌", "第一句", "第二句")
        assertNotNull(readFrame(socket))

        // 轮询每 250ms 跑一次；若不去重，同一句会在整首歌里被推上千次
        repeat(5) { DeepalHudClient.push(3, "歌", "第一句", "第二句") }
        assertEquals(null, readFrame(socket, timeoutMs = 700))

        // 换了下一句就必须立刻发出去
        DeepalHudClient.push(3, "歌", "第二句", "第三句")
        val frame = readFrame(socket)
        assertNotNull(frame)
        assertEquals("第二句", parseLyric(frame!!).current)
    }

    @Test
    fun `heartbeat from the hud is answered`() {
        DeepalHudClient.configure(
            enabled = true,
            hostOverride = "127.0.0.1",
            sourceType = DeepalHudProtocol.TYPE_BLUETOOTH,
        )
        DeepalHudClient.forceResend()

        val socket = awaitConnection()
        val out = socket.getOutputStream()
        out.write(DeepalHudProtocol.encodeHeartbeat())
        out.flush()

        val reply = readFrame(socket)
        assertNotNull(reply)
        assertEquals(DeepalHudProtocol.HEAD_HEART, DeepalHudProtocol.headTypeOf(reply!!))
        assertEquals(9, reply.size)
        assertTrue(DeepalHudProtocol.looksLikeFrame(reply))
    }

    @Test
    fun `stopWithClear sends a blank frame then closes the link`() {
        DeepalHudClient.configure(
            enabled = true,
            hostOverride = "127.0.0.1",
            sourceType = DeepalHudProtocol.TYPE_BLUETOOTH,
        )
        DeepalHudClient.forceResend()

        val socket = awaitConnected()
        DeepalHudClient.push(3, "歌", "最后一句", "下一句")
        val lyric = readFrame(socket)
        assertNotNull(lyric)
        assertEquals("最后一句", parseLyric(lyric!!).current)

        // 熄火路径：先发一帧「什么都没有」，车机才会把 HUD 清掉
        DeepalHudClient.stopWithClear()

        val blank = readFrame(socket)
        assertNotNull("清空帧没有发出去", blank)
        val parsed = parseLyric(blank!!)
        assertEquals(0, parsed.playState)
        assertEquals("", parsed.name)
        assertEquals("", parsed.current)
        assertEquals("", parsed.next)

        // 清空帧之后必须断开，而不是继续挂着一条空链路
        assertEquals(null, readFrame(socket, timeoutMs = 3_000))
        assertTrue(
            "断开后状态应回到 OFF，实际是 ${DeepalHudClient.status().state}",
            waitForOff()
        )
    }

    @Test
    fun `status reports the live connection`() {
        DeepalHudClient.configure(
            enabled = true,
            hostOverride = "127.0.0.1",
            sourceType = DeepalHudProtocol.TYPE_NONE,
        )
        DeepalHudClient.forceResend()
        DeepalHudClient.push(3, "歌", "句", "")

        val socket = awaitConnection()
        assertNotNull(readFrame(socket))

        val status = DeepalHudClient.status()
        assertEquals(DeepalHudClient.State.CONNECTED, status.state)
        assertEquals("127.0.0.1", status.host)
        assertTrue(status.sentFrames >= 1)
    }

    // ---------------------------------------------------------------- 工具

    private fun awaitConnection(): Socket {
        assertTrue("客户端没有连上", acceptedLatch.await(5, TimeUnit.SECONDS))
        return accepted!!
    }

    /**
     * 等到客户端自己也认为「连上了」。
     *
     * 只等 accept() 是不够的：accept 只代表内核握手完成，客户端那边还要装好输出流、
     * 递增链路序号、再对外宣布 CONNECTED。这几步没走完就往 queue 里塞歌词，
     * 塞进去的那一帧会被记在上一条链路的账上，接着的一次 push 就被当成「换链路了」
     * 而多补发一帧——测出来是竞态，不是去重逻辑有问题。
     */
    private fun awaitConnected(): Socket {
        val socket = awaitConnection()
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            if (DeepalHudClient.status().state == DeepalHudClient.State.CONNECTED) return socket
            Thread.sleep(10)
        }
        fail("socket 已 accept，但客户端迟迟没有进入 CONNECTED")
        return socket
    }

    /** 等客户端把链路真正收掉（清空帧已经写出、socket 已关） */
    private fun waitForOff(timeoutMs: Long = 3_000): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (DeepalHudClient.status().state == DeepalHudClient.State.OFF) return true
            Thread.sleep(10)
        }
        return false
    }

    /** 读一整帧（9 字节头 + 负载）；超时或对流关闭返回 null */
    private fun readFrame(socket: Socket, timeoutMs: Int = 5000): ByteArray? {
        socket.soTimeout = timeoutMs
        val input: InputStream = socket.getInputStream()
        return try {
            val head = ByteArray(9)
            if (!readFully(input, head)) return null
            if (!DeepalHudProtocol.looksLikeFrame(head)) return null
            val total = DeepalHudProtocol.totalLengthOf(head)
            val rest = total - 9
            if (rest < 0) return null
            val body = ByteArray(rest)
            if (rest > 0 && !readFully(input, body)) return null
            head + body
        } catch (timeout: SocketTimeoutException) {
            null
        }
    }

    private fun readFully(input: InputStream, buffer: ByteArray): Boolean {
        var read = 0
        while (read < buffer.size) {
            val n = input.read(buffer, read, buffer.size - read)
            if (n < 0) return false
            read += n
        }
        return true
    }

    private data class ParsedLyric(
        val playState: Int,
        val type: Int,
        val name: String,
        val current: String,
        val next: String,
    )

    private fun parseLyric(frame: ByteArray): ParsedLyric {
        fun int(at: Int): Int =
            (frame[at].toInt() and 0xFF) or
                ((frame[at + 1].toInt() and 0xFF) shl 8) or
                ((frame[at + 2].toInt() and 0xFF) shl 16) or
                ((frame[at + 3].toInt() and 0xFF) shl 24)

        val playState = int(9)
        val type = int(13)
        val nameLen = int(17)
        val curLen = int(21)
        val nextLen = int(25)

        // 长度字段必须与真实字节数一致：少算 1 字节，车机侧就会整包错位
        assertEquals(frame.size, 29 + nameLen + curLen + nextLen)

        var p = 29
        val name = String(frame, p, nameLen, Charsets.UTF_8); p += nameLen
        val cur = String(frame, p, curLen, Charsets.UTF_8); p += curLen
        val next = String(frame, p, nextLen, Charsets.UTF_8)
        return ParsedLyric(playState, type, name, cur, next)
    }

    private companion object {
        /** 比客户端 connect 超时（1.5s）略长，保证上一轮连接一定已经结束 */
        const val QUIESCE_MS = 1800L
    }
}

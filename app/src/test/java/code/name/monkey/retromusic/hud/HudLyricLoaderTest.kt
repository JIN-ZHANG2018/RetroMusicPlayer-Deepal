package code.name.monkey.retromusic.hud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * HUD 歌词解析的单元测试。
 *
 * 覆盖真实 LRC 里最容易踩坑的几种写法：
 * 多时间戳、毫秒 2/3 位、BOM、同时间戳双语、元数据标签、空行。
 */
class HudLyricLoaderTest {

    @Test
    fun `parses basic timestamped lines`() {
        val lrc = """
            [00:01.00]第一行
            [00:05.50]第二行
        """.trimIndent()

        val lines = HudLyricLoader.parse(lrc)

        assertEquals(2, lines.size)
        assertEquals(1000L, lines[0].time)
        assertEquals("第一行", lines[0].text)
        assertEquals(5500L, lines[1].time)
        assertEquals("第二行", lines[1].text)
    }

    @Test
    fun `handles three digit milliseconds`() {
        val lines = HudLyricLoader.parse("[00:01.234]测试")
        assertEquals(1, lines.size)
        assertEquals(1234L, lines[0].time)
    }

    @Test
    fun `handles two digit milliseconds as centiseconds`() {
        // [00:01.23] 是 1.23 秒，不是 1.023 秒
        val lines = HudLyricLoader.parse("[00:01.23]测试")
        assertEquals(1230L, lines[0].time)
    }

    @Test
    fun `supports multiple timestamps on one line`() {
        val lines = HudLyricLoader.parse("[00:01.00][00:10.00]重复的一句")
        assertEquals(2, lines.size)
        assertEquals(1000L, lines[0].time)
        assertEquals(10000L, lines[1].time)
        assertTrue(lines.all { it.text == "重复的一句" })
    }

    @Test
    fun `merges same timestamp lines as bilingual`() {
        val lrc = """
            [00:01.00]Hello world
            [00:01.00]你好世界
        """.trimIndent()

        val lines = HudLyricLoader.parse(lrc)

        assertEquals(1, lines.size)
        assertEquals("Hello world\n你好世界", lines[0].text)
    }

    @Test
    fun `strips byte order mark`() {
        val lines = HudLyricLoader.parse("\uFEFF[00:01.00]测试")
        assertEquals(1, lines.size)
        assertEquals("测试", lines[0].text)
    }

    @Test
    fun `ignores metadata tags and blank lines`() {
        val lrc = """
            [ar:某歌手]
            [ti:某歌名]
            [by:某人]

            [00:01.00]真正的歌词
            [00:02.00]
        """.trimIndent()

        val lines = HudLyricLoader.parse(lrc)

        assertEquals(1, lines.size)
        assertEquals("真正的歌词", lines[0].text)
    }

    @Test
    fun `returns empty for plain lyrics without timestamps`() {
        val lines = HudLyricLoader.parse("这是一段没有时间轴的歌词\n第二行")
        assertTrue(lines.isEmpty())
    }

    @Test
    fun `supports timestamps without milliseconds`() {
        // 车机上不少 lrc 是 [mm:ss] 这种最简写法
        val lines = HudLyricLoader.parse("[00:01]第一行\n[01:05]第二行")
        assertEquals(2, lines.size)
        assertEquals(1000L, lines[0].time)
        assertEquals(65000L, lines[1].time)
    }

    @Test
    fun `supports colon separated milliseconds`() {
        // [mm:ss:xx] 变体
        val lines = HudLyricLoader.parse("[00:01:50]测试")
        assertEquals(1, lines.size)
        assertEquals(1500L, lines[0].time)
        assertEquals("测试", lines[0].text)
    }

    @Test
    fun `sorts entries by time`() {
        val lrc = """
            [00:05.00]后面的
            [00:01.00]前面的
        """.trimIndent()

        val lines = HudLyricLoader.parse(lrc)

        assertEquals(1000L, lines[0].time)
        assertEquals(5000L, lines[1].time)
    }

    @Test
    fun `indexAt finds the correct line`() {
        val lines = listOf(
            HudLyricLine(1000, "a"),
            HudLyricLine(3000, "b"),
            HudLyricLine(6000, "c"),
        )

        assertEquals(-1, HudLyricLoader.indexAt(lines, 500))
        assertEquals(0, HudLyricLoader.indexAt(lines, 1000))
        assertEquals(0, HudLyricLoader.indexAt(lines, 2999))
        assertEquals(1, HudLyricLoader.indexAt(lines, 3000))
        assertEquals(2, HudLyricLoader.indexAt(lines, 99999))
    }

    @Test
    fun `indexAt on empty list returns minus one`() {
        assertEquals(-1, HudLyricLoader.indexAt(emptyList(), 1000))
    }
}

package code.name.monkey.retromusic.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset

/**
 * 车机 U 盘里的 .lrc 编码很杂，这里锁死几种常见情形，
 * 避免再出现「时间轴在、中文全是乱码」这种看起来像没歌词的问题。
 */
class LrcCodecTest {

    private val lrc = "[00:01.00]第一句\n[00:05.50]第二句"

    @Test
    fun `plain utf8 decodes`() {
        assertEquals(lrc, LrcCodec.decode(lrc.toByteArray(Charsets.UTF_8)))
    }

    @Test
    fun `utf8 with bom decodes without bom char`() {
        val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) +
            lrc.toByteArray(Charsets.UTF_8)
        val text = LrcCodec.decode(bytes)
        assertEquals(lrc, text)
        assertTrue(!text.startsWith("\uFEFF"))
    }

    @Test
    fun `gbk decodes to chinese instead of mojibake`() {
        val gbk = Charset.forName("GBK")
        assertEquals(lrc, LrcCodec.decode(lrc.toByteArray(gbk)))
    }

    @Test
    fun `utf16le with bom decodes`() {
        val bytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) +
            lrc.toByteArray(Charsets.UTF_16LE)
        assertEquals(lrc, LrcCodec.decode(bytes))
    }

    @Test
    fun `empty bytes returns empty string`() {
        assertEquals("", LrcCodec.decode(ByteArray(0)))
    }
}

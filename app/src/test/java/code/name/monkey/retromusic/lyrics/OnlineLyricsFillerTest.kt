package code.name.monkey.retromusic.lyrics

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnlineLyricsFillerTest {

    @Test
    fun `removes production credits but keeps real lyrics`() {
        val raw = """
            [00:00.000] 作词 : 周杰伦
            [00:01.000] 作曲 : 周杰伦
            [00:02.000] 编曲 : 周杰伦
            [00:28.950]故事的小黄花
            [00:32.380]从出生那年就飘着
        """.trimIndent()

        val cleaned = OnlineLyricsFiller.cleanCredits(raw)

        assertFalse(cleaned.contains("作词"))
        assertFalse(cleaned.contains("编曲"))
        assertTrue(cleaned.contains("故事的小黄花"))
        assertTrue(cleaned.contains("从出生那年就飘着"))
    }

    @Test
    fun `keeps lines that merely mention a credit word inside the lyric`() {
        val raw = """
            [00:10.000]你写的那首曲
            [00:12.000]作词的人是谁
        """.trimIndent()

        val cleaned = OnlineLyricsFiller.cleanCredits(raw)

        // 不是「词 : xxx」这种标签形式，不能被误删
        assertTrue(cleaned.contains("你写的那首曲"))
        assertTrue(cleaned.contains("作词的人是谁"))
    }
}

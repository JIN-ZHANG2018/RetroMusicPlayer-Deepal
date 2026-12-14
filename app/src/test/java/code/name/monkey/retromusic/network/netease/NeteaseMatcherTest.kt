package code.name.monkey.retromusic.network.netease

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 自动匹配的关键是「宁可没有，也别贴错」。
 * 这里锁死几种最容易错配的情形：同名翻唱、伴奏、live 版。
 */
class NeteaseMatcherTest {

    private fun song(
        id: Long,
        title: String,
        artists: List<String>,
        durationMs: Long,
        album: String = "",
    ) = NeteaseSong(id, title, artists, album, durationMs)

    @Test
    fun `picks exact title and artist with close duration`() {
        val candidates = listOf(
            song(1, "晴天", listOf("周杰伦"), 269_000),
            song(2, "晴天", listOf("某翻唱歌手"), 240_000),
        )

        val picked = NeteaseMatcher.pick("晴天", "周杰伦", 270_000, candidates)

        assertNotNull(picked)
        assertEquals(1L, picked!!.id)
    }

    @Test
    fun `rejects candidate with wrong artist and very different duration`() {
        val candidates = listOf(
            song(9, "夜曲", listOf("张三"), 200_000),
        )

        assertNull(NeteaseMatcher.pick("夜曲", "周杰伦", 227_000, candidates))
    }

    @Test
    fun `rejects unrelated title`() {
        val candidates = listOf(
            song(3, "完全不同的歌", listOf("周杰伦"), 227_000),
        )

        assertNull(NeteaseMatcher.pick("夜曲", "周杰伦", 227_000, candidates))
    }

    @Test
    fun `rejects instrumental version when local title has no such mark`() {
        val candidates = listOf(
            song(4, "夜曲 伴奏", listOf("周杰伦"), 227_000),
        )

        assertNull(NeteaseMatcher.pick("夜曲", "周杰伦", 227_000, candidates))
    }

    @Test
    fun `accepts live version when title normalized same and duration matches`() {
        // 括号里的版本标记在归一化时会被去掉，live 版歌词通常一致
        val candidates = listOf(
            song(5, "夜曲 (Live)", listOf("周杰伦"), 228_000),
        )

        assertNotNull(NeteaseMatcher.pick("夜曲", "周杰伦", 227_000, candidates))
    }

    @Test
    fun `prefers closest duration among same title`() {
        val candidates = listOf(
            song(6, "稻香", listOf("周杰伦"), 200_000),
            song(7, "稻香", listOf("周杰伦"), 223_500),
            song(8, "稻香", listOf("周杰伦"), 300_000),
        )

        val picked = NeteaseMatcher.pick("稻香", "周杰伦", 223_000, candidates)
        assertEquals(7L, picked!!.id)
    }

    @Test
    fun `normalize removes brackets feats and punctuation`() {
        assertEquals("晴天", NeteaseMatcher.normalize("晴天 (feat. 某人)"))
        assertEquals("tiktok", NeteaseMatcher.normalize("Tik-Tok！"))
        assertEquals("夜曲", NeteaseMatcher.normalize("夜曲【重制版】"))
    }

    @Test
    fun `search keyword combines title and artist`() {
        assertEquals("晴天 周杰伦", NeteaseMatcher.searchKeyword("晴天", "周杰伦"))
        assertEquals("晴天", NeteaseMatcher.searchKeyword("晴天", ""))
    }
}

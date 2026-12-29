package io.github.lemur9.lemurtv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CommentEpisodeTest {
    @Test fun distinguishesSeasonFromEpisode() {
        for (n in 1..142) {
            assertEquals(n, commentEpisode("【qq】 哆啦A梦 第1季 第${n}话", 1))
        }
        assertEquals(12, commentEpisode("第二季 第12集", 2))
        assertEquals(3, commentEpisode("S01E03", 1))
        assertEquals(4, commentEpisode("EP04", 1))
        assertEquals(5, commentEpisode("第05话", 1))
        assertEquals(6, commentEpisode("06", 1))
        assertEquals(7, commentEpisode("第7集 独裁按钮", 1))
    }

    @Test fun rejectsWrongSeasonAndAmbiguousNumbers() {
        for (title in listOf("第2季 第1话", "S02E01", "第1季", "2005", "2005 哆啦A梦",
            "第1集 第2集", "EP2.5", "【qq】 第1季 预告")) {
            assertNull(title, commentEpisode(title, 1))
        }
    }

    @Test fun waitsForNinetyPercentAndEnoughPlaybackBuffer() {
        assertEquals(false, commentPreloadReady(89999, 100000, 100000, 1f))
        assertEquals(true, commentPreloadReady(90000, 100000, 100000, 1f))
        assertEquals(false, commentPreloadReady(900000, 1000000, 915000, 2f))
        assertEquals(true, commentPreloadReady(900000, 1000000, 930000, 2f))
        assertEquals(false, commentPreloadReady(0, 0, 0, 1f))
    }
}

package io.github.lemur9.lemurtv

import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class SearchRecommendationsTest {
    private fun film(id: String) = Film(id, "", "2026", "", id = id, poster = "poster")

    @Test fun balancedAndFresh() {
        val groups = listOf("热门电影", "热门剧集", "热门动漫", "热门综艺", "纪录片")
        val catalog = Catalog(groups.associateWith { name -> List(12) { film("$name$it") } })
        val first = catalog.recommend(emptyList(), Random(1))
        val next = catalog.recommend(first, Random(2))
        for (batch in listOf(first, next)) {
            assertEquals(14, batch.size)
            assertEquals(listOf(4,4,3,2,1), groups.map { name -> batch.count { it.name.startsWith(name) } })
        }
        assertTrue(first.intersect(next.toSet()).isEmpty())
    }

    @Test fun fillsMissingCategoriesAndSkipsHistoryAndDuplicates() {
        val rows = List(15) { film("电影$it") }
        val catalog = Catalog(mapOf("热门电影" to rows + rows[1].copy(id = "duplicate") +
            film("无图").copy(poster = null), "继续观看" to listOf(rows[0].copy(id = "record"))))
        val result = catalog.recommend(emptyList(), Random(3))
        assertEquals(rows.drop(1).map { it.name }.toSet(), result.map { it.name }.toSet())
        assertEquals(14, result.size)
        assertTrue(Catalog(mapOf("继续观看" to rows)).recommend(emptyList()).isEmpty())
    }
}

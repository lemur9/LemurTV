package io.github.lemur9.lemurtv

import io.github.lemur9.lemurtv.data.libraryKey
import kotlin.random.Random

private val quotas = linkedMapOf("热门电影" to 4, "热门剧集" to 4, "热门动漫" to 3, "热门综艺" to 2, "纪录片" to 1)

internal fun Catalog.recommend(previous: List<Film>, random: Random = Random.Default): List<Film> {
    val watched = rows["继续观看"].orEmpty().map { it.libraryKey() }.toSet()
    val old = previous.map { it.libraryKey() }.toSet()
    val pool = rows.filterKeys { it != "继续观看" }.flatMap { (category, films) ->
        films.map { category to it }
    }.shuffled(random).sortedBy { (_, film) ->
        val key = film.libraryKey()
        (if (key in watched) 4 else 0) + (if (key in old) 2 else 0) +
            (if (film.poster.isNullOrBlank()) 1 else 0)
    }
    val result = mutableListOf<Film>()
    val remaining = quotas.toMutableMap()
    val seen = mutableSetOf<Pair<String, String>>()
    val ids = mutableSetOf<String>()
    // Fill from fresh candidates before repeating any of the previous batch.
    for (freshOnly in listOf(true, false)) {
        for (respectQuota in listOf(true, false)) {
            for ((category, film) in pool) {
                val key = film.libraryKey()
                if (freshOnly && (key in old || key in watched)) continue
                if (respectQuota && remaining.getOrDefault(category, 0) <= 0) continue
                if (film.id in ids || key in seen) continue
                result.add(film)
                seen.add(key)
                ids.add(film.id)
                remaining[category] = remaining.getOrDefault(category, 0) - 1
                if (result.size == 14) return result.shuffled(random)
            }
        }
    }
    return result.shuffled(random)
}

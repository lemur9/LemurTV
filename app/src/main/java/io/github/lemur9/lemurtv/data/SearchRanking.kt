package io.github.lemur9.lemurtv.data

import io.github.lemur9.lemurtv.Film

// Match the site's default search filter against the original title before grouping.
internal fun String.containsQuery(query: String) = lowercase().contains(query.trim().lowercase())

private val edition = Regex("""[\s（(【\[]*(?:国语版?|普通话版?|粤语版?|原声版?|中英双字|中文字幕|高清版?|蓝光版?|1080[pP]|4[kK])[）)】\]]*$""")

private fun Source.searchName(): String {
    val name = film.name.trim().replace(edition, "").normalTitle()
    return name.removeSuffix(film.year()).ifEmpty { film.titleKey() }
}

private val episodeLabel = Regex("第[0-9]+[集话]|EP?[0-9]+", RegexOption.IGNORE_CASE)

private fun Source.searchType(): String = when {
    kind != "电影" -> "剧集"
    film.info.contains("电影") || film.info.endsWith("片") -> "电影"
    episodeLabel.containsMatchIn(episodes.firstOrNull().orEmpty()) -> "剧集"
    else -> "电影"
}

internal fun Source.searchGroup() = listOf(searchName(), film.year(), searchType()).joinToString("|")

private data class RankedCard(val film: Film, val score: Int, val length: Int, val count: Int)

internal fun Results.ranked(query: String): List<Film> {
    val needle = query.normalTitle()
    val matches = sources.filter { it.film.name.containsQuery(query) && it.urls.any(String::isNotBlank) }
    return matches.groupBy { it.searchName() to it.searchType() }.flatMap { (identity, items) ->
        val years = items.groupBy { it.film.year() }
        val known = years.keys - ""
        years.mapNotNull { (year, versions) ->
            if (year.isEmpty() && known.size == 1) return@mapNotNull null
            val group = if (year.isNotEmpty() && known.size == 1) versions + years[""].orEmpty() else versions
            val title = identity.first
            val kinds = versions.groupingBy { it.kind }.eachCount()
            val best = versions.minWith(compareBy<Source> { it.film.name.normalTitle() != title }
                .thenByDescending { kinds[it.kind] ?: 0 }
                .thenBy { it.film.poster.isNullOrBlank() }.thenBy { it.film.name.length }.thenBy { it.key })
            val score = when {
                title == needle || versions.any { it.film.name.equals(query,true) } -> 0
                title.startsWith(needle) -> 1
                else -> 2
            }
            val hint = listOf(year, best.kind, "${group.size} 个来源").filter(String::isNotEmpty).joinToString(" · ")
            val card = best.film.copy(id = "search:${best.searchGroup()}", resultHint = hint,
                searchSourceKeys = group.mapTo(mutableSetOf()) { it.key },
                poster = best.film.poster?.takeIf(String::isNotBlank)
                    ?: group.firstNotNullOfOrNull { it.film.poster?.takeIf(String::isNotBlank) })
            RankedCard(card,score,title.length,group.size)
        }
    }.sortedWith(compareBy<RankedCard> { it.score }.thenBy { it.length }
        .thenByDescending { it.film.year() }.thenByDescending { it.count }
        .thenBy { it.film.id }).map { it.film }
}

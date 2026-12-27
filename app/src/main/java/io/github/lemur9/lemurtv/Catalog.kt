package io.github.lemur9.lemurtv

import io.github.lemur9.lemurtv.data.EpisodePoint

// Only advance beyond completed episodes. Never infer that earlier episodes were watched.
internal fun nextEpisode(number: Int, total: Int, finished: (Int) -> Boolean): Int {
    if (number >= total || !finished(number)) return number
    return ((number + 1)..total).firstOrNull { !finished(it) } ?: number
}

internal data class Film(
    val name: String,
    val rating: String,
    val info: String,
    val intro: String,
    val progress: Float = 0f,
    val watched: String = "",
    val episode: Int? = null,
    val id: String,
    val poster: String? = null,
    val searchTitle: String = name,
    val resultHint: String = "",
    val searchSourceKeys: Set<String> = emptySet(),
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val savedAt: Long = 0,
    val episodePoints: Map<Int, EpisodePoint> = emptyMap(),
    val episodeCount: Int = 1
) {
    private fun point(number: Int) = episodePoints[number] ?: if (number == (episode ?: 1))
        EpisodePoint(positionMs, durationMs, savedAt) else null
    val completed get() = point(episode ?: 1)?.finished == true
    private val following get() = episode?.let { current ->
        nextEpisode(current, episodeCount) { point(it)?.finished == true }.takeIf { it != current }
    }
    val fullyWatched get() = completed && following == null
    val action get() = when {
        following != null -> "播放第 $following 集"
        completed -> "重新播放"
        episode != null -> "续播第 $episode 集"
        progress > 0 -> "继续播放"
        else -> "查看详情"
    }
}

internal data class Catalog(
    val rows: Map<String, List<Film>>,
    val missing: List<String> = emptyList()
) {
    val all = rows.values.flatten().distinctBy { it.id }
    val featured = rows.filterKeys { it != "继续观看" }.values.let { shelves ->
        shelves.mapNotNull { it.firstOrNull() } + shelves.flatten()
    }
        .distinctBy { it.name to it.info }.take(4)
    val visible = rows.mapValues { (title, cards) ->
        if (title != "继续观看") cards else cards.sortedWith(compareBy<Film> {
            it.fullyWatched
        }.thenByDescending { it.savedAt })
    }.entries.sortedBy { it.key != "继续观看" }.associate { it.toPair() }.filterValues { it.isNotEmpty() }.mapValues { (name, items) ->
        items.take(if (name == "继续观看") 20 else 25)
    }
}

package io.github.lemur9.lemurtv.player

import io.github.lemur9.lemurtv.data.seasonTitle

private val seasonMarker = Regex("""第\s*[一二三四五六七八九十两\d]+\s*季|\b(?:season\s*|s)\d{1,2}(?=\b|e\d)""", RegexOption.IGNORE_CASE)
private val episodeMarker = Regex(
    """第\s*(\d+)\s*[集话話回]|(?:\bEP\s*|\bS\d{1,2}E)(\d+)(?![\d.]\d|\d)""",
    RegexOption.IGNORE_CASE
)
private val plainEpisode = Regex("""(?:【[^】]+】\s*)?(?:第\s*)?(\d{1,3})""")

internal fun commentEpisode(title: String, season: Int): Int? {
    // A season label can precede every episode, e.g. 第1季 第2话.
    if (seasonMarker.findAll(title).any { seasonTitle(it.value).second != season }) return null
    val numbers = episodeMarker.findAll(title).map {
        it.groupValues[1].ifEmpty { it.groupValues[2] }.toIntOrNull()
    }.distinct().toList()
    if (numbers.isNotEmpty()) return numbers.singleOrNull()
    return plainEpisode.matchEntire(title.trim())?.groupValues?.get(1)?.toIntOrNull()
}

internal fun commentPreloadReady(position: Long, duration: Long, buffered: Long, speed: Float): Boolean {
    if (duration <= 0 || position < duration * 0.9 || position >= duration) return false
    return buffered >= duration - 500 || buffered - position >= 15_000L * speed
}

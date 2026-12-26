package io.github.lemur9.lemurtv

internal data class Film(
    val tile: Int,
    val name: String,
    val rating: String,
    val info: String,
    val intro: String,
    val progress: Float = 0f,
    val watched: String = "",
    val episode: Int? = null,
    val id: String = "preview:$tile",
    val poster: String? = null,
    val searchTitle: String = name,
    val resultHint: String = "",
    val searchSourceKeys: Set<String> = emptySet(),
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val savedAt: Long = 0,
    val episodePoints: Map<Int, io.github.lemur9.lemurtv.data.EpisodePoint> = emptyMap()
) {
    val action get() = when {
        episode != null -> "续播第 $episode 集"
        progress > 0 -> "继续播放"
        else -> "查看详情"
    }
}

internal val films = listOf(
    Film(-1, "雾港来信", "8.9", "2026    ·    悬疑犯罪    ·    全 24 集",
        "一封迟到十七年的信，让他重回大雾深处的故乡。", .41f, "第 8 集 · 已看 18 分钟", 8),
    Film(0, "雾港外传", "8.5", "2024    ·    悬疑    ·    电影",
        "霓虹灯下，她在追查一通从旧码头打来的电话。", .72f, "电影 · 剩余 28 分钟"),
    Film(1, "赤星计划", "9.1", "2025    ·    科幻    ·    电影",
        "失联的第七天，荒原尽头升起一道陌生的信号。", .49f, "电影 · 剩余 58 分钟"),
    Film(2, "夏日骑行", "8.7", "2026    ·    青春    ·    全 12 集",
        "两辆单车，一张旧地图，还有最后一个暑假。", .23f, "第 5 集 · 剩余 35 分钟", 5),
    Film(3, "孤山雪", "8.8", "2025    ·    武侠    ·    全 16 集",
        "大雪封山，故人的剑却出现在客栈门前。", .82f, "第 9 集 · 剩余 8 分钟", 9),
    Film(4, "回家的路", "8.6", "2025    ·    剧情    ·    电影", "一桌家常菜，让久别的家人再次相聚。"),
    Film(5, "深海回声", "9.3", "2026    ·    自然    ·    纪录片", "跟随鲸群，穿过幽蓝的海底峡谷。")
)
internal val history = films.filter { it.progress > 0 }
internal val movies = films.filter { it.info.endsWith("电影") }
internal val shows = films.filter { it.episode != null }

internal data class Catalog(
    val rows: Map<String, List<Film>>,
    val missing: List<String> = emptyList(),
    val preview: Boolean = false
) {
    val all = rows.values.flatten().distinctBy { it.id }
    val featured = if (preview) films.take(4) else rows.filterKeys { it != "继续观看" }.values.let { shelves ->
        shelves.mapNotNull { it.firstOrNull() } + shelves.flatten()
    }
        .distinctBy { it.name to it.info }.take(4)
    val visible = rows.mapValues { (title, cards) ->
        if (title != "继续观看") cards else cards.sortedWith(compareBy<Film> {
            it.durationMs > 0 && it.durationMs - it.positionMs <= 5000
        }.thenByDescending { it.savedAt })
    }.entries.sortedBy { it.key != "继续观看" }.associate { it.toPair() }.filterValues { it.isNotEmpty() }.mapValues { it.value.take(5) }
}

internal val samples = Catalog(linkedMapOf(
    "继续观看" to history, "热门电影" to movies, "热门剧集" to shows, "纪录片" to films.takeLast(1)
), preview = true)

package io.github.lemur9.lemurtv.data

import java.time.LocalDate

internal val channels = listOf("电影", "剧集", "动漫", "综艺")
internal val weekdays = listOf("周一","周二","周三","周四","周五","周六","周日")
private val tvTypes = mapOf("全部" to "tv", "国产" to "tv_domestic", "欧美" to "tv_american",
    "日本" to "tv_japanese", "韩国" to "tv_korean", "动漫" to "tv_animation", "纪录片" to "tv_documentary")
private val shows = mapOf("全部" to "show", "国内" to "show_domestic", "国外" to "show_foreign")
private val charts = mapOf("热门电影" to "热门", "最新电影" to "最新", "豆瓣高分" to "豆瓣高分", "冷门佳片" to "冷门佳片")

internal fun sectionsFor(channel: String) = when (channel) {
    "电影" -> listOf("全部") + charts.keys + if (Tmdb.chartsReady) listOf("TMDB") else emptyList()
    "剧集" -> if (Tmdb.chartsReady) listOf("全部","最近热门","TMDB") else listOf("全部","最近热门")
    "动漫" -> listOf("每日放送","番剧","剧场版")
    else -> listOf("全部","最近热门")
}

private fun options(text: String) = listOf("全部") + text.split(" ")
private val years = buildList {
    add("全部")
    val year = LocalDate.now().year
    for (decade in year / 10 * 10 downTo 1960 step 10) {
        add("${decade}年代")
        if (decade >= 2000) for (y in minOf(year,decade+9) downTo decade) add(y.toString())
    }
    add("更早")
}

internal data class Discovery(
    val channel: String,
    val section: String = sectionsFor(channel)[if (channel == "动漫") 0 else 1],
    val quick: String = if (section == "TMDB") "热门" else if (section == "每日放送") weekdays[LocalDate.now().dayOfWeek.value-1] else "全部",
    val filters: Map<String,String> = emptyMap()
) {
    val calendar get() = section == "每日放送"
    val advanced get() = section == "全部" || channel == "动漫" && !calendar
    val movie get() = channel == "电影" || section == "剧场版"
    val kind get() = if (movie) "movie" else "tv"
    val quickOptions get() = if (section=="TMDB") listOf("热门","高分榜","为你推荐") else when (channel) {
        "动漫" -> weekdays
        "电影" -> options("华语 欧美 韩国 日本")
        "剧集" -> tvTypes.keys.toList()
        else -> shows.keys.toList()
    }
    val group get() = charts[section] ?: if (channel=="综艺") "show" else "tv"
    val type get() = when (channel) {
        "电影" -> quick
        "综艺" -> shows.getValue(quick)
        else -> tvTypes.getValue(quick)
    }
    val fields by lazy {
        val genres = when (channel) {
            "电影" -> "剧情 喜剧 爱情 动作 科幻 悬疑 犯罪 惊悚 冒险 音乐 历史 奇幻 恐怖 战争 传记 歌舞 武侠 灾难 西部 纪录片 短片 动画"
            "剧集" -> "剧情 喜剧 爱情 悬疑 武侠 古装 家庭 犯罪 科幻 恐怖 历史 战争 动作 冒险 传记 奇幻 惊悚 灾难 歌舞 音乐"
            "综艺" -> "真人秀 脱口秀 音乐 歌舞"
            else -> "热血 搞笑 治愈 恋爱 奇幻 科幻 悬疑 冒险 运动 历史 励志 恶搞 魔幻 黑色幽默 人性 歌舞 后宫 情色 " +
                if (movie) "定格动画 传记 美国动画 爱情 儿童 二次元 动物 青春" else "国漫"
        }
        buildMap {
            put("类型", options(genres))
            put("地区", options("华语 欧美 韩国 日本 中国大陆 美国 中国香港 中国台湾 英国 法国 德国 意大利 西班牙 印度 泰国 俄罗斯 加拿大 澳大利亚 爱尔兰 瑞典 巴西 丹麦" + if (movie) "" else " 国外"))
            put("年代", years)
            if (!movie) put("平台", options("腾讯视频 爱奇艺 优酷 湖南卫视 Netflix HBO BBC NHK CBS NBC tvN"))
            put("排序", listOf("综合排序","近期热度",if (movie) "首映时间" else "首播时间","高分优先"))
        }
    }
    fun value(field: String) = filters[field] ?: fields.getValue(field).first()
    fun params(): Map<String,String> {
        fun read(field: String) = filters[field].orEmpty().takeUnless { it=="全部" }.orEmpty()
        val anime = channel == "动漫"
        return mapOf(
            "category" to if (anime) "动画" else read("类型"),
            "label" to if (anime) read("类型") else "",
            "format" to when { movie -> ""; channel == "综艺" -> "综艺"; else -> "电视剧" },
            "region" to read("地区"), "year" to read("年代"), "platform" to read("平台"),
            "sort" to listOf("","U","R","S")[fields.getValue("排序").indexOf(value("排序"))]
        )
    }
}

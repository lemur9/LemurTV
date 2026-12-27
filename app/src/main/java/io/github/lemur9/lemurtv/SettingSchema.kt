package io.github.lemur9.lemurtv

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal fun validateInput(key: String, value: String): String? {
    if (value.isBlank()) return null
    ranges[key]?.let { return if (value.toIntOrNull() in it) null else "请输入 ${it.first} 到 ${it.last} 之间的整数" }
    if (key=="token" && value in listOf(".","..")) return "令牌无效"
    if (key !in urls) return null
    val url = value.toHttpUrlOrNull() ?: return "请输入完整的 HTTPS 地址"
    if (!url.isHttps || url.username.isNotBlank() || url.password.isNotBlank() || url.fragment != null ||
        (key!="proxy" && url.query != null)) return "请使用 HTTPS 地址，不含账号、密码或片段"
    if (key=="proxy" && value.contains("{url}") && !value.substringAfter("://").substringAfter("/", "").contains("{url}")
        && !url.query.orEmpty().contains("{url}")) return "请将 {url} 放在路径或参数中"
    return null
}

internal const val FOLLOW_SITE = "跟随登录站点"
internal const val CUSTOM_TMDB = "自定义服务"
internal const val CUSTOM_SITE = "自定义兼容站点"

internal val sections = linkedMapOf(
    "播放与快进" to listOf("seekSeconds","accelerate","prefetch","adFilter","decoder","proxy"),
    "手机配置" to emptyList(),
    "视频缓冲" to listOf("buffer","ahead","behind"),
    "片头与片尾" to listOf("intro","introApi","segments","season"),
    "弹幕" to listOf("danMode","danSite","dan","token"),
    "片单与海报" to listOf("dataRoute","douban","direct","imageRoute","image","cdn"),
    "影片资料" to listOf("tmdbMode","tmdb","key","tmdbImage"),
    "动漫与放送" to listOf("scheduleMode","schedule","bgm","bgmRoute","bgmImage","bgmCdn"),
    "清理缓存" to emptyList(),
    "账户与设备" to emptyList(),
    "关于与更新" to emptyList()
)
internal val labels = mapOf(
    "dataRoute" to "豆瓣片单来源", "douban" to "片单服务地址", "direct" to "豆瓣接口地址",
    "imageRoute" to "海报加载方式", "image" to "海报地址", "cdn" to "备用海报地址",
    "tmdbMode" to "TMDB 来源", "tmdb" to "TMDB 服务地址 · 包含接口版本路径", "key" to "TMDB 密钥 · API Key 或读取令牌",
    "tmdbImage" to "背景图地址 · 包含图片尺寸路径",
    "scheduleMode" to "每日放送来源", "schedule" to "放送站点地址", "bgm" to "Bangumi 服务地址", "bgmRoute" to "动漫海报",
    "bgmImage" to "动漫图片地址", "bgmCdn" to "备用图片地址", "decoder" to "视频解码方式",
    "buffer" to "缓冲方案", "ahead" to "提前加载 · 5–180 秒", "behind" to "保留已播画面 · 0–120 秒",
    "seekSeconds" to "单次快进或快退 · 1–300 秒",
    "accelerate" to "按住快进或快退", "prefetch" to "提前加载下一集", "adFilter" to "过滤插播广告",
    "proxy" to "播放代理 · 完整播放链接会发给该地址，支持 {url}",
    "intro" to "自动识别片头片尾", "introApi" to "识别服务地址 · 使用 TMDB 影片编号",
    "segments" to "备用识别地址 · 使用 IMDb 影片编号", "season" to "未标明季数时按第几季识别 · 1–99",
    "danMode" to "弹幕来源", "danSite" to "弹幕站点地址", "dan" to "独立弹幕服务地址", "token" to "访问令牌 · danmu_api 路径令牌"
)
internal val choices = mapOf(
    "dataRoute" to listOf(FOLLOW_SITE,CUSTOM_SITE,"原生接口","关闭"),
    "imageRoute" to listOf("直连","自定义","站点代理","封面替换","指定 CDN"),
    "bgmRoute" to listOf("关闭","直连","站点代理","自定义","指定 CDN"),
    "danMode" to listOf(FOLLOW_SITE,CUSTOM_SITE,"独立接口"),
    "scheduleMode" to listOf(FOLLOW_SITE,CUSTOM_SITE,"Bangumi 直连"),
    "decoder" to listOf("系统","硬解","软解"), "buffer" to listOf("智能","中","高","超高","自定义","低"),
    "accelerate" to listOf("开启","关闭"), "prefetch" to listOf("开启","关闭"), "adFilter" to listOf("开启","关闭"), "intro" to listOf("开启","关闭"),
    "tmdbMode" to listOf("关闭",FOLLOW_SITE,CUSTOM_TMDB)
)
internal val defaults = mapOf("ahead" to "50", "behind" to "30", "seekSeconds" to "10", "season" to "1")
internal val ranges = mapOf("season" to 1..99, "ahead" to 5..180, "behind" to 0..120, "seekSeconds" to 1..300)
internal val urls = labels.keys - choices.keys - ranges.keys - setOf("key","token")
internal fun condition(k: String): Pair<String,List<String>>? = when (k) {
    "ahead","behind" -> "buffer" to listOf("自定义")
    "tmdb","key","tmdbImage" -> "tmdbMode" to listOf(CUSTOM_TMDB)
    "direct" -> "dataRoute" to listOf("原生接口")
    "douban" -> "dataRoute" to listOf(CUSTOM_SITE)
    "danSite" -> "danMode" to listOf(CUSTOM_SITE)
    "schedule" -> "scheduleMode" to listOf(CUSTOM_SITE)
    "bgm" -> "scheduleMode" to listOf("Bangumi 直连")
    "image" -> "imageRoute" to listOf("自定义")
    "cdn" -> "imageRoute" to listOf("封面替换","指定 CDN")
    "bgmImage" -> "bgmRoute" to listOf("自定义")
    "bgmCdn" -> "bgmRoute" to listOf("指定 CDN")
    "dan","token" -> "danMode" to listOf("独立接口")
    "introApi","segments","season" -> "intro" to listOf("开启")
    else -> null
}
internal fun visible(k: String, options: Map<String,String>) =
    when {
        Services.usesOfficialAddress(k) -> false
        else -> condition(k)?.let { (key,values) -> options[key] in values } ?: true
    }

internal fun display(k: String, value: String, seconds: Int): String = when (value) {
    "开启","关闭" -> if (k == "accelerate") {
        if (value == "开启") "逐步增加到 ${seconds * 5} 秒" else "每次固定 $seconds 秒"
    } else value
    "硬解" -> "优先用硬件"
    "软解" -> "优先用软件"
    "系统" -> "自动选择"
    "低" -> "节省内存 · 提前 15 秒 / 保留 15 秒"
    "中" -> "标准 · 提前 30 秒 / 保留 30 秒"
    "高" -> "较多 · 提前 60 秒 / 保留 40 秒"
    "超高" -> "最多 · 提前 120 秒 / 保留 60 秒"
    "智能" -> "根据内存调整"
    "原生接口" -> "豆瓣直连"
    "独立接口" -> "独立弹幕服务"
    "指定 CDN" -> "替换全部图片"
    "封面替换" -> "仅替换部分封面"
    "站点代理" -> FOLLOW_SITE
    "直连" -> "使用原图"
    else -> value
}

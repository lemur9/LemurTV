package io.github.lemur9.lemurtv

import android.content.Context
import io.github.lemur9.lemurtv.data.*
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.util.concurrent.TimeUnit

internal object Services {
    private lateinit var vault: SessionStore
    private val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .readTimeout(35, TimeUnit.SECONDS).callTimeout(40, TimeUnit.SECONDS).build()
    @Volatile private var config = JSONObject()
    @Synchronized fun init(context: Context) {
        vault = SessionStore(context,"service-settings")
        config = vault.read()?.let { JSONObject(it.cookie) } ?: JSONObject()
    }
    operator fun get(key: String) = config.optString(key, "")
    // Convert legacy modes once. Keep every saved URL and credential in its original slot.
    @Synchronized fun migrateRoutes(server: String) {
        if (config.has("scheduleMode")) return
        fun route(key: String) = if (get(key).trimEnd('/').let { it.isEmpty() || it == server })
            FOLLOW_SITE else CUSTOM_SITE
        val values = mutableMapOf<String,String>()
        if (get("dataRoute") in listOf("", "兼容接口")) values["dataRoute"] = route("douban")
        if (get("danMode") == "兼容接口") {
            values["danMode"] = route("dan")
            if (get("dan").isNotBlank()) values["danSite"] = get("dan")
        } else if (get("dan").isBlank()) values["danMode"] = FOLLOW_SITE
        else if (get("danMode").isBlank()) values["danMode"] = "独立接口"
        values["scheduleMode"] = if (get("schedule").isBlank() && get("bgm").isNotBlank())
            "Bangumi 直连" else route("schedule")
        update(values)
    }

    fun station(mode: String, address: String, server: String) = when (get(mode)) {
        FOLLOW_SITE -> server
        CUSTOM_SITE -> get(address)
        else -> ""
    }

    fun comments(server: String) = if (get("danMode") == "独立接口") get("dan")
        else station("danMode", "danSite", server)

    val artwork = android.util.LruCache<String,String>(80)
    fun update(key: String, value: String) = update(mapOf(key to value))
    @Synchronized fun update(values: Map<String,String>) {
        val data = JSONObject(config.toString())
        values.forEach { (key,value) -> data.put(key,value) }
        vault.save(Session("services",data.toString(),""))
        config = data
        if (values.keys.any { it in setOf("tmdb","tmdbImage","key","bgm","bgmRoute","bgmImage","bgmCdn") }) artwork.evictAll()
        if (values.keys.any { it in setOf("dan","danSite","danMode","token") }) io.github.lemur9.lemurtv.player.commentCache.evictAll()
    }
    suspend fun fetch(root: String, path: String, args: Map<String,String>, token: String = "") =
        withContext(Dispatchers.IO) {
            val url = requireNotNull(root.trimEnd('/').toHttpUrlOrNull()).newBuilder().addEncodedPathSegments(path)
                .apply { args.forEach { (k,v) -> addQueryParameter(k,v) } }.build()
            require(url.isHttps && url.username.isBlank() && url.password.isBlank())
            val request = Request.Builder().url(url).apply {
                header("User-Agent","LemurTV/0.1 AndroidTV")
                if (path.startsWith("rexxar/") && get("referer").isNotBlank()) header("Referer",get("referer") + "/")
                if (token.isNotEmpty()) header("Authorization","Bearer $token")
            }.build()
            suspendCancellableCoroutine<JSONObject> { result ->
                val call = http.newCall(request)
                result.invokeOnCancellation { call.cancel() }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: java.io.IOException) {
                        result.resumeWith(Result.failure(e))
                    }
                    override fun onResponse(call: Call, response: Response) {
                        result.resumeWith(runCatching {
                            response.use {
                                if (!it.isSuccessful) throw ApiFailure("服务返回 HTTP ${it.code}", it.code)
                                val body = it.body.source()
                                require(!body.request(12L*1024*1024))
                                val json = body.readUtf8().trimStart()
                                if (path == "calendar" && json.startsWith("[")) {
                                    JSONObject().put("items",org.json.JSONArray(json))
                                } else JSONObject(json)
                            }
                        })
                    }
                })
            }
        }

    suspend fun match(film: Film, tv: Boolean = false): JSONObject? {
        val key = get("key")
        if (key.isBlank() || get("tmdb").isBlank()) return null
        val title = film.name.withoutYear(film.year()).let { if (tv) seasonTitle(it).first else it }
        val args = mapOf("query" to title, "language" to "zh-CN") +
            if (key.length < 60) mapOf("api_key" to key) else emptyMap()
        val list = fetch(get("tmdb"),
            "search/multi", args, if (key.length >= 60) key else "").getJSONArray("results")
        for (i in 0 until list.length()) {
            val item = list.getJSONObject(i)
            if (item.optString("title",item.optString("name")).normalTitle() != title.normalTitle()) continue
            val year = item.optString("release_date",item.optString("first_air_date")).take(4)
            if (film.year().isNotEmpty() && year != film.year()) continue
            if (!tv || item.optString("media_type") == "tv") return item

        }
        return null
    }
}


internal fun Services.picture(raw:String, server:String, anime:Boolean):String {
    val url=raw.toHttpUrlOrNull() ?: return ""
    if (!url.isHttps || url.username!="" || url.password!="") return ""
    if (if (anime) url.host!="lain.bgm.tv" else !url.host.endsWith(".doubanio.com")) return raw
    val root=when(get(if (anime) "bgmRoute" else "imageRoute")) {
        "站点代理" -> return if (server.isBlank()) raw else "$server/api/image-proxy?url="+android.net.Uri.encode(raw)
        "指定 CDN" -> get(if (anime) "bgmCdn" else "cdn")
        "封面替换" -> if (url.host=="img3.doubanio.com" && url.encodedPath.startsWith("/view/photo/")) get("cdn") else return raw
        "自定义" -> get(if (anime) "bgmImage" else "image")
        else -> return raw
    }
    if (root.isBlank()) return raw
    return root+url.encodedPath
}

internal suspend fun Services.backdrop(film:Film,server:String):String? {
    val id="$server|${film.titleKey()}|${film.year()}"
    artwork.get(id)?.let { return it }
    val path=try { match(film)?.optString("backdrop_path") }
        catch (e:CancellationException) { throw e } catch (_:Exception) { null }
    if (get("tmdbImage").isNotBlank() && path!=null && path.startsWith("/") && !path.startsWith("//")) return (get("tmdbImage") + path).also { artwork.put(id,it) }
    if (get("bgm").isBlank() || get("bgmRoute") in listOf("","关闭")) return null
    val title=film.name.withoutYear(film.year())
    val list=fetch(get("bgm"),"search/subject/"+android.net.Uri.encode(title),
        mapOf("type" to "2","responseGroup" to "small")).optJSONArray("list") ?: return null
    for (i in 0 until list.length()) {
        val item=list.getJSONObject(i)
        if (listOf("name","name_cn").none { item.optString(it).normalTitle()==title.normalTitle() }) continue
        val year=item.optString("air_date").take(4)
        if (year.toIntOrNull()!=null && film.year().isNotEmpty() && year!=film.year()) continue
        val image=item.optJSONObject("images")?.optString("large") ?: continue
        if (image.toHttpUrlOrNull()?.host=="lain.bgm.tv") return picture(image,server,true).also { artwork.put(id,it) }
    }
    return null
}

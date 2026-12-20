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
    fun init(context: Context) {
        vault = SessionStore(context,"service-settings")
        config = vault.read()?.let { JSONObject(it.cookie) } ?: JSONObject()
    }
    operator fun get(key: String) = config.optString(key, if (key == "dan") "https://example.invalid" else "")
    val artwork = android.util.LruCache<String,String>(80)
    fun save(data: JSONObject) {
        vault.save(Session("services",data.toString(),""))
        config = data
        artwork.evictAll()
        io.github.lemur9.lemurtv.player.commentCache.evictAll()
    }
    suspend fun fetch(root: String, path: String, args: Map<String,String>, token: String = "") =
        withContext(Dispatchers.IO) {
            val url = requireNotNull(root.trimEnd('/').toHttpUrlOrNull()).newBuilder().addEncodedPathSegments(path)
                .apply { args.forEach { (k,v) -> addQueryParameter(k,v) } }.build()
            require(url.isHttps && url.username.isBlank() && url.password.isBlank())
            val request = Request.Builder().url(url).apply {
                header("User-Agent","LemurTV/0.1 AndroidTV")
                if (path.startsWith("rexxar/")) header("Referer","https://movie.douban.com/")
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
                                JSONObject(body.readUtf8())
                            }
                        })
                    }
                })
            }
        }

    suspend fun match(film: Film, tv: Boolean = false): JSONObject? {
        val key = get("key")
        if (key.isBlank()) return null
        val title = film.name.withoutYear(film.year()).let { if (tv) seasonTitle(it).first else it }
        val args = mapOf("query" to title, "language" to "zh-CN") +
            if (key.length < 60) mapOf("api_key" to key) else emptyMap()
        val list = fetch(get("tmdb").ifEmpty { "https://api.themoviedb.org/3" },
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
    val prefix=if (anime) "lain.bgm" else "img.doubanio"
    val root=when(get(if (anime) "bgmRoute" else "imageRoute")) {
        "本站代理" -> return if (server.isBlank()) raw else "$server/api/image-proxy?url="+android.net.Uri.encode(raw)
        "腾讯云" -> "https://$prefix.cmliussss.net"
        "阿里云" -> "https://$prefix.cmliussss.com"
        "Shinya" -> "https://lain.bgm.shinya.click"
        "官方 CDN" -> "https://img3.doubanio.com"
        "直连" -> return raw
        else -> get(if (anime) "bgmImage" else "image").ifBlank {
            if (url.host=="img3.doubanio.com" && url.encodedPath.startsWith("/view/photo/")) "https://img9.doubanio.com"
            else return raw
        }
    }
    return root+url.encodedPath
}

internal suspend fun Services.backdrop(film:Film,server:String):String? {
    val id="$server|${film.titleKey()}|${film.year()}"
    artwork.get(id)?.let { return it }
    val path=try { match(film)?.optString("backdrop_path") }
        catch (e:CancellationException) { throw e } catch (_:Exception) { null }
    if (path!=null && path.startsWith("/")) return "https://image.tmdb.org/t/p/w1280$path".also { artwork.put(id,it) }
    if (get("bgmRoute") in listOf("","关闭")) return null
    val title=film.name.withoutYear(film.year())
    val list=fetch(get("bgm").ifBlank { "https://api.bgm.tv" },"search/subject/"+android.net.Uri.encode(title),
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

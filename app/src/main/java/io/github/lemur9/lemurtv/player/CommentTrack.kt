package io.github.lemur9.lemurtv.player

import androidx.compose.runtime.*
import io.github.lemur9.lemurtv.Services
import io.github.lemur9.lemurtv.data.*
import kotlinx.coroutines.*
import org.json.JSONObject

internal data class Line(val ms: Long, val text: String, val lane: Int, val pixels: Float = 0f, val color: Int = -1)
private fun JSONObject.entries(key: String): List<JSONObject> {
    val a = optJSONArray(key) ?: return emptyList()
    return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
}

internal data class LineKey(val session: Any,val group:String,val episode:Int,val id:Long)
// Limit by retained lines as well as episode count, especially for feature-length films.
internal val commentCache = object : android.util.LruCache<LineKey,List<Line>>(120000) {
    override fun sizeOf(key: LineKey, value: List<Line>) = maxOf(30000, value.size)
}

internal class CommentTrack(val api:MoonApi,val source:Source,val number:Int,
    private val prefs:android.content.SharedPreferences) {
    private val root = Services.comments(api.server)
    private val independent = Services["danMode"] == "独立接口"
    private val token = if (independent) Services["token"] else ""
    private val identity=listOf(api.server,root,token,source.group,source.key,number).joinToString("|")
    private val key=android.util.Base64.encodeToString(java.security.MessageDigest.getInstance("SHA-256")
        .digest(identity.toByteArray()),android.util.Base64.NO_WRAP)
    var selected by mutableLongStateOf(prefs.getLong(key,0))
    var label by mutableStateOf(prefs.getString("title$key","").orEmpty())
    var offset by mutableIntStateOf(prefs.getInt("delay$key",0))
    private val autoKey = "auto:$key"
    private val autoTime = "autoTime:$key"
    val offsetLabel get() = secondsLabel(offset)
    var revision by mutableIntStateOf(0)
    var status by mutableStateOf("")
    var notice by mutableStateOf("")
    private var savedOffset = offset
    fun adjust(ms:Int) {
        offset=ms.coerceIn(-86400000,86400000)
    }
    fun flushOffset() {
        if (offset == savedOffset) return
        prefs.edit().putInt("delay$key",offset).apply()
        savedOffset = offset
    }
    fun choose(id:Long,title:String) {
        selected=id
        label=title
        prefs.edit().remove(autoKey).remove(autoTime).putLong(key,id).putString("title$key",title).apply()
        revision++
    }
    suspend fun search(word:String)=query("search","keyword",word,"search/anime").entries("animes")
        .filter { it.optLong("animeId")>0 }
    suspend fun episodes(id:Long)=query("episodes","animeId","$id","bangumi/$id")
        .optJSONObject("bangumi")?.entries("episodes").orEmpty().filter { it.optLong("episodeId")>0 }
    private suspend fun query(name: String, key: String, value: String, path: String): JSONObject {
        val args = mapOf(key to value)
        android.util.Log.d("LemurPlayback", "comments request $name")
        if (root.isBlank()) throw ApiFailure("未设置弹幕地址")
        return if (!independent) {
            if (root == api.server) try {
                api.get("danmaku/$name", args)
            } catch (error: java.io.IOException) {
                val temporary = error is java.net.SocketTimeoutException ||
                    (error is ApiFailure && error.status in listOf(500, 502, 503, 504))
                if (!temporary) throw error
                delay(1200)
                api.get("danmaku/$name", args)
            }
            else Services.fetch(root,"api/danmaku/$name",args)
        }
        else {
            val prefix = if (token.isEmpty()) "" else android.net.Uri.encode(token) + "/"
            val params = when (name) {
                "search" -> args
                "comment" -> mapOf("format" to "json")
                else -> emptyMap()
            }
            val endpoint = "${prefix}api/v2/$path"
            try {
                Services.fetch(root,endpoint,params)
            } catch (e:java.io.IOException) {
                currentCoroutineContext().ensureActive()
                if (e is ApiFailure || e is javax.net.ssl.SSLPeerUnverifiedException || e.cause is java.security.cert.CertificateException) throw e
                delay(600)
                Services.fetch(root,endpoint,params)
            }
        }
    }
    private fun ApiFailure.canRematch() = status in listOf(404, 410, 500)

    suspend fun load(automatic:Boolean,manual:Long):List<Line> {
        if (manual>0) return lines(manual)
        if (!automatic) return emptyList()
        val matchedId = prefs.getLong(autoKey, 0L)
        val age = System.currentTimeMillis() - prefs.getLong(autoTime, 0L)
        if (matchedId > 0 && age in 0L..86_400_000L) {
            val cached = try {
                lines(matchedId)
            } catch (e: ApiFailure) {
                if (!e.canRematch()) throw e
                android.util.Log.i("LemurPlayback", "refresh expired comment match")
                emptyList()
            }
            if (cached.isNotEmpty()) {
                android.util.Log.i("LemurPlayback", "comments match reused")
                return cached
            }
            prefs.edit().remove(autoKey).remove(autoTime).apply()
        }
        val title = source.film.name.withoutYear(source.film.year())
        val year = source.film.year()
        val (base,season)=seasonTitle(title)
        val candidates = search(base)
            .filter {
                val date = it.optString("startDate").take(4)
                val name = it.optString("animeTitle").substringBefore("【").substringBefore("〖")
                val clean=name.replace(Regex("""[（(](?:19|20)\d{2}[）)]"""),"").trim()
                val (other,index)=seasonTitle(clean)
                other.normalTitle().removeSuffix(year)==base.normalTitle() && (season ?: 1)==(index ?: 1) &&
                    (year.isEmpty() || date.toIntOrNull()==null || date==year)
            }.sortedByDescending {
                val platform=it.optString("animeTitle").substringAfterLast("from ","").trim()
                (if (it.optString("startDate").startsWith(year)) 2 else 0) +
                    (if (platform.isNotBlank() && source.name.contains(platform,true)) 1 else 0)
            }
        val episodeNumber = Regex("""(?:第\s*|^|EP)(\d+)(?:\D|$)""", RegexOption.IGNORE_CASE)
        var failure: ApiFailure? = null
        val attempted = mutableSetOf<Long>()
        for (show in candidates.take(4)) {
            val id = show.optLong("animeId")
            if (id <= 0) continue
            val episodes = try {
                episodes(id)
            } catch (e: ApiFailure) {
                if (!e.canRematch()) throw e
                failure = e
                continue
            }
            val entry = episodes.firstOrNull {
                episodeNumber.find(it.optString("episodeTitle"))?.groupValues?.get(1)?.toIntOrNull()==number
            } ?: episodes.singleOrNull()?.takeIf { number==1 && source.episodes.size==1 } ?: continue
            val eid = entry.optLong("episodeId")
            if (eid <= 0 || !attempted.add(eid)) continue
            val result = try {
                lines(eid)
            } catch (e: ApiFailure) {
                if (!e.canRematch()) throw e
                failure = e
                continue
            }
            if (result.isNotEmpty()) {
                prefs.edit().putLong(autoKey, eid)
                    .putLong(autoTime, System.currentTimeMillis()).apply()
                return result
            }
        }
        failure?.let { throw it }
        return emptyList()
    }
    private suspend fun lines(eid:Long):List<Line> {
        val tag=LineKey(api.cacheIdentity, key, number, eid)
        commentCache.get(tag)?.let { return it }
        val raw = query("comment","episodeId","$eid","comment/$eid").entries("comments")
        if (raw.isEmpty()) {
            android.util.Log.d("LemurPlayback", "comments empty response episode=$number")
            return emptyList()
        }
        return raw.mapNotNull {
            val fields = it.optString("p").split(',', limit = 5)
            val time = fields.first().toDoubleOrNull() ?: return@mapNotNull null
            val text = it.optString("m").trim().replace('\n',' ').take(32)
            // Compact comments omit the font field; extended comments include it.
            val rgb = fields.getOrNull(if (fields.size >= 5) 3 else 2)?.toIntOrNull()
                ?.takeIf { n -> n in 1..0xffffff } ?: 0xffffff
            if (text.isBlank() || !time.isFinite() || time < 0) null else Line((time*1000).toLong(),text,0,color = rgb or -0x100000)
        }.sortedBy { it.ms }.also { commentCache.put(tag,it) }
    }
}

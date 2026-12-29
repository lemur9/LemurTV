package io.github.lemur9.lemurtv.data

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal class ApiFailure(val reason: String, val status: Int = 0) : IOException(reason)
internal class Expired : IOException()
internal class Reply(val json: JSONObject, val cookie: String?)
// QR sessions may wrap an already percent-encoded auth cookie once more.
internal fun cookieUsername(cookie: String): String {
    var value = cookie
    repeat(3) {
        val json = runCatching { JSONObject(value) }.getOrNull()
        if (json != null) return (json.opt("username") as? String)?.trim().orEmpty()
        if ('%' !in value) return ""
        value = runCatching { java.net.URLDecoder.decode(value.replace("+", "%2B"), "UTF-8") }
            .getOrNull() ?: return ""
    }
    return ""
}

internal class MoonApi(address: String, private val store: SessionStore, restored: Session? = null) {
    private val root = address.trim().trimEnd('/').toHttpUrlOrNull()?.takeIf {
        it.isHttps && it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null
    } ?: throw ApiFailure("请输入完整的 HTTPS 服务地址，不含账号、参数或片段")
    val server = root.toString().trimEnd('/')
    val cacheIdentity = Any()
    val chartRequests = ChartRequests()
    val tmdb = SiteTmdb(this)
    private val refresh = Mutex()
    @Volatile private var session = restored
    internal val commentAccount get() = session?.account.orEmpty()
    private val client = OkHttpClient.Builder()
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .callTimeout(16, TimeUnit.SECONDS).build()

    private val commentsClient by lazy {
        client.newBuilder().readTimeout(28, TimeUnit.SECONDS).callTimeout(35, TimeUnit.SECONDS).build()
    }

    private val covers = object : android.util.LruCache<String,ByteArray>(6 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ByteArray) = value.size
    }

    // Only the site's own image endpoint sees its cookie. Never follow a redirect or
    // pass the authenticated request to Coil, even when a poster URL came from the site.
    suspend fun siteCover(image: HttpUrl): ByteArray? {
        val allowed = (image.host == "image.tmdb.org" &&
            image.encodedPath.matches(Regex("/t/p/(w185|w500|w1280)/[a-zA-Z0-9_-]+[.](jpg|png|webp)"))) ||
            (image.host == "lain.bgm.tv" && image.encodedPath.startsWith("/pic/cover/")) ||
            (image.host.endsWith(".doubanio.com") && image.encodedPath.startsWith("/view/"))
        if (!allowed || !image.isHttps || image.port != 443 ||
            image.username.isNotEmpty() || image.password.isNotEmpty() || image.query != null ||
            image.fragment != null) return null
        val url = image.toString()
        covers.get(url)?.let { return it }
        val auth = session?.takeIf { it.server == server } ?: return null
        val endpoint = root.newBuilder().addPathSegments("api/image-proxy").addQueryParameter("url",url).build()
        val req = Request.Builder().url(endpoint).header("Cookie","auth=${auth.cookie}").build()
        return suspendCancellableCoroutine { cont ->
            val call = client.newCall(req)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = cont.resume(null)
                override fun onResponse(call: Call, response: Response) {
                    val bytes = try {
                        response.use {
                            val body = it.body
                            if (!it.isSuccessful || body.contentType()?.type != "image" ||
                                body.source().request(3L*1024*1024)) null else body.bytes()
                        }
                    } catch (_: IOException) { null }
                    if (bytes != null) covers.put(url,bytes)
                    cont.resume(bytes)
                }
            })
        }
    }

    private suspend fun request(path: String, args: Map<String, String> = emptyMap(),
                                post: JSONObject? = null, delete: Boolean = false, auth: Session? = null, event: ((JSONObject) -> Unit)? = null): Reply {
        val url = root.newBuilder().addPathSegments("api/$path").apply {
            args.forEach { (name, value) -> addQueryParameter(name, value) }
        }.build()
        val req = Request.Builder().url(url).header("Accept", if (event == null) "application/json" else "text/event-stream").apply {
            if (auth != null) {
                check(auth.server == server)
                header("Cookie", "auth=${auth.cookie}")
            }
            if (delete) delete()
            else if (post != null) post(post.toString().toRequestBody("application/json".toMediaType()))
        }.build()
        return suspendCancellableCoroutine { cont ->
            val call = (if (path.startsWith("danmaku/")) commentsClient else client).newCall(req)
            if (event != null || path == "search") call.timeout().timeout(40, TimeUnit.SECONDS)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
                override fun onResponse(call: Call, response: Response) {
                    try {
                        response.use {
                            if (!it.isSuccessful) {
                                val reason = when (it.code) {
                                    400 -> if (path != "login") "请求参数无效" else "请检查登录信息，若需人机验证请使用扫码登录"
                                    401 -> "账号或密码错误"
                                    403 -> "服务端拒绝访问，请检查账户权限"
                                    429 -> "请求过于频繁，请稍后再试"
                                    in 300..399 -> "地址发生跳转，请填写最终 HTTPS 地址"
                                    else -> "服务请求失败（HTTP ${it.code}）"
                                }
                                throw ApiFailure(reason, it.code)
                            }
                            val json = if (path == "bangumi/schedule" || path == "bangumi/calendar") {
                                val raw = it.body.string().trimStart()
                                if (raw.startsWith("[")) JSONObject().put("items",org.json.JSONArray(raw)) else JSONObject(raw)
                            } else if (path == "searchhistory") {
                                JSONObject().put("items", org.json.JSONArray(it.body.string()))
                            } else if (event == null) JSONObject(it.body.string()) else {
                                if (it.body.contentType()?.subtype != "event-stream") {
                                    throw ApiFailure("站点未启用流式搜索", 415)
                                }
                                val input = it.body.source()
                                while (cont.isActive) {
                                    val line = input.readUtf8Line() ?: throw IOException("搜索连接中断")
                                    if (!line.startsWith("data:")) continue
                                    val message = JSONObject(line.substringAfter(':').trim())
                                    event(message)
                                    if (message.optString("type") == "complete") break
                                }
                                JSONObject()
                            }
                            val cookie = Cookie.parseAll(url, it.headers)
                                .firstOrNull { c -> c.name == "auth" && c.value.isNotBlank() }?.value
                            cont.resume(Reply(json, cookie))
                        }
                    } catch (e: Exception) {
                        cont.resumeWithException(e)
                    }
                }
            })
        }
    }

    private suspend fun accept(reply: Reply, fallback: String) {
        val auth = reply.cookie ?: throw ApiFailure("服务未返回 auth 会话，请确认站点已开启认证")
        val user = reply.json.optJSONObject("auth")?.optString("username").orEmpty().ifBlank {
            cookieUsername(auth).ifBlank { fallback.ifBlank { java.util.UUID.randomUUID().toString() } }
        }
        val next = Session(server, auth, user)
        withContext(Dispatchers.IO) { store.save(next) }
        session = next
    }

    suspend fun login(name: String, password: String) {
        val body = JSONObject().put("username", name.trim()).put("password", password)
        accept(request("login", post = body), name.trim())
    }

    suspend fun scan(show: (String) -> Unit) {
        val token = request("auth/qr/create", post = JSONObject()).json.getString("token")
        show(root.newBuilder().addPathSegment("qr-login").addQueryParameter("token", token).build().toString())
        try {
            repeat(60) {
                delay(2000)
                val reply = request("auth/qr/status", mapOf("token" to token))
                when (reply.json.optString("status")) {
                    "confirmed" -> {
                        show("")
                        accept(reply, "")
                        return
                    }
                    "expired", "used", "cancelled" -> throw ApiFailure("二维码已失效，请重新扫码")
                }
            }
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                withTimeoutOrNull(2000) {
                    try {
                        request("auth/qr/cancel", post = JSONObject().put("token", token))
                    } catch (_: IOException) {
                        // The server also expires unconfirmed requests.
                    } catch (_: org.json.JSONException) {
                        // Older servers may not return JSON for cancellation.
                    }
                }
            }
            throw cancelled
        }
        throw ApiFailure("二维码已过期，请重新生成")
    }

    suspend fun writeLibrary(path: String, key: String, value: JSONObject?) {
        require(path == "playrecords" || path == "favorites")
        require(key.isNotBlank() && '+' in key)
        val reply = if (value == null) {
            authorized(path, mapOf("key" to key), null, null, delete = true)
        } else {
            val field = if (path == "favorites") "favorite" else "record"
            authorized(path, emptyMap(), null, JSONObject().put("key", key).put(field, value))
        }
        if (!reply.optBoolean("success")) throw ApiFailure("同步失败")
    }

    suspend fun get(path: String, args: Map<String, String> = emptyMap(),
                    event: ((JSONObject) -> Unit)? = null): JSONObject = authorized(path, args, event, null)

    private suspend fun authorized(path: String, args: Map<String, String>,
                                   event: ((JSONObject) -> Unit)?, body: JSONObject?, delete: Boolean = false): JSONObject {
        val original = session ?: throw Expired()
        try {
            return request(path, args, post = body, delete = delete, auth = original, event = event).json
        } catch (e: ApiFailure) {
            if (e.status != 401) throw e
        }
        try {
            refresh.withLock {
                if (session === original) {
                    val reply = request("auth/refresh", post = JSONObject(), auth = original)
                    if (reply.cookie == null) throw Expired()
                    accept(reply, original.account)
                }
            }
            return request(path, args, post = body, delete = delete, auth = session ?: throw Expired(), event = event).json
        } catch (e: ApiFailure) {
            if (e.status in listOf(401, 403)) throw Expired()
            throw e
        }
    }
}

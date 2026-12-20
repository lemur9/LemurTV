package io.github.lemur9.lemurtv

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.focus.*
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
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
    fun save(data: JSONObject) {
        vault.save(Session("services",data.toString(),""))
        config = data
    }
    suspend fun fetch(root: String, path: String, args: Map<String,String>, token: String = "") =
        withContext(Dispatchers.IO) {
            val url = requireNotNull(root.trimEnd('/').toHttpUrlOrNull()).newBuilder().addPathSegments(path)
                .apply { args.forEach { (k,v) -> addQueryParameter(k,v) } }.build()
            require(url.isHttps && url.username.isBlank() && url.password.isBlank())
            val request = Request.Builder().url(url).apply {
                if (token.isNotEmpty()) header("Authorization","Bearer $token")
            }.build()
            http.newCall(request).execute().use {
                if (!it.isSuccessful) throw ApiFailure("服务返回 HTTP ${it.code}", it.code)
                val body = it.body.source()
                require(!body.request(12L*1024*1024))
                JSONObject(body.readUtf8())
            }
        }

    suspend fun backdrop(film: Film): String? {
        val key = get("key")
        if (key.isBlank()) return null
        val title = film.name.withoutYear(film.year())
        val args = mapOf("query" to title, "language" to "zh-CN") +
            if (key.length < 60) mapOf("api_key" to key) else emptyMap()
        val list = fetch(get("tmdb").ifEmpty { "https://api.themoviedb.org/3" },
            "search/multi", args, if (key.length >= 60) key else "").getJSONArray("results")
        for (i in 0 until list.length()) {
            val item = list.getJSONObject(i)
            if (item.optString("title",item.optString("name")).normalTitle() != title.normalTitle()) continue
            val year = item.optString("release_date",item.optString("first_air_date")).take(4)
            if (film.year().isNotEmpty() && year != film.year()) continue
            val image = item.optString("backdrop_path")
            if (image.startsWith("/")) return "https://image.tmdb.org/t/p/w1280$image"
        }
        return null
    }
}

@Composable
internal fun ServiceSettings(close: () -> Unit) {
    val labels = linkedMapOf("douban" to "豆瓣数据 · 兼容 MoonTV 的根地址（留空用本站）",
        "image" to "豆瓣图片 · 替换图片域名的 HTTPS 根地址",
        "tmdb" to "TMDB API 根地址 · 默认 api.themoviedb.org/3",
        "key" to "TMDB API Key 或读令牌",
        "dan" to "弹幕服务 · 兼容弹弹play 的 API 根地址（留空用本站）",
        "token" to "弹幕服务令牌 · danmu_api 路径令牌",
        "offset" to "弹幕延迟 · 毫秒，可输入负数",
        "size" to "弹幕字号 · 16–48，默认 26",
        "alpha" to "弹幕不透明度 · 10–100，默认 90",
        "travel" to "弹幕滚动时长 · 4–20 秒，默认 8",
        "lanes" to "弹幕行数 · 1–10，默认 5")
    val fields = remember { labels.keys.associateWith { TextFieldState(Services[it]) } }
    val first = remember { FocusRequester() }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    BackHandler { close() }
    Column(Modifier.fillMaxSize().padding(64.dp),verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Label("数据源与弹幕",42,bold=true)
        Label(error.ifEmpty { "仅填写可信 HTTPS 服务，密钥会发送给对应地址。保存后刷新首页。" },22,Mint)
        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(48.dp)) {
        Column(Modifier.width(720.dp).verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(14.dp)) {
            labels.forEach { (k,name) ->
                Label(name,22,Muted)
                Field("留空使用默认值",fields.getValue(k),
                    if (k=="key" || k=="token") KeyboardType.Password else KeyboardType.Text,
                    if (k=="douban") Modifier.focusRequester(first) else Modifier)
            }
        }
        Column(Modifier.weight(1f).background(Color(0xff14222b), RoundedCornerShape(22.dp)).padding(32.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Label("连接说明",30,bold=true)
            Label("豆瓣片单",23,Mint)
            Label("可填写兼容 MoonTV 的免登录服务根地址。",21)
            Label("TMDB 详情背景",23,Mint)
            Label("反代地址需包含 /3，密钥留空则使用原图。",21)
            Label("弹幕服务",23,Mint)
            Label("支持 danmu_api，地址和令牌分开填写。",21)
            Label("留空地址使用本站。在播放器控制栏开启弹幕。",21)
            Label("按确认键输入，按返回键放弃未保存的修改。",20,Muted)
        }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Action("保存设置") {
                val values = fields.mapValues { it.value.text.toString().trim().trimEndIfUrl(it.key) }
                for (k in listOf("douban","image","tmdb","dan")) {
                    val raw = values.getValue(k)
                    if (raw.isEmpty()) continue
                    val u = raw.toHttpUrlOrNull()
                    if (u == null || !u.isHttps || u.username.isNotEmpty() || u.password.isNotEmpty() ||
                        u.query != null || u.fragment != null) {
                        error = "请检查地址 · " + labels[k]
                        return@Action
                    }
                }
                for ((k,r) in mapOf("travel" to 4..20,"size" to 16..48,"alpha" to 10..100,"lanes" to 1..10,"offset" to -86400000..86400000)) {
                    val v = values.getValue(k)
                    if (v.isNotEmpty() && v.toIntOrNull() !in r) {
                        error = "请检查数值 · " + labels[k]
                        return@Action
                    }
                }
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { Services.save(JSONObject(values)) }
                        close()
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { error = "设置保存失败" }
                }
            }
            Action("取消",onClick=close)
        }
    }
    LaunchedEffect(Unit) { first.requestFocus() }
}

private fun String.trimEndIfUrl(key: String) =
    if (key in listOf("douban","image","tmdb","dan")) trimEnd('/') else this

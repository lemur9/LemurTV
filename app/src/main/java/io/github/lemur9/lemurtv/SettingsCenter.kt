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

private val sections = linkedMapOf(
    "账户与设备" to emptyList(),
    "豆瓣与图片" to listOf("dataRoute","douban","imageRoute","image"),
    "TMDB 与 Bangumi" to listOf("tmdb","key","bgm","bgmRoute","bgmImage"),
    "播放与跳过" to listOf("decoder","buffer","proxy","ads","intro","season"),
    "弹幕服务" to listOf("mode","dan","token","offset"),
    "弹幕样式" to listOf("area","density","overlap","size","alpha","travel","lanes","block"),
    "缓存与广告指纹" to emptyList()
)
private val labels = mapOf(
    "dataRoute" to "豆瓣数据源", "douban" to "自定义 MoonTV 根地址 · 留空用本站",
    "imageRoute" to "豆瓣图片源", "image" to "自定义图片根地址",
    "tmdb" to "TMDB 反代 · 默认 api.themoviedb.org/3", "key" to "TMDB API Key 或读取令牌",
    "bgm" to "Bangumi API 反代 · 留空使用官方接口", "bgmRoute" to "Bangumi 图片源与详情补图",
    "bgmImage" to "Bangumi 自定义图片反代", "decoder" to "ExoPlayer 解码优先级",
    "buffer" to "点播预加载", "proxy" to "M3U8 代理 · 完整播放链接将发给此地址（支持 {url}）",
    "ads" to "自动跳过已标记广告", "intro" to "在线片头片尾 · 需 TMDB 密钥，向 IntroDB 发送影片 ID",
    "season" to "未标明季数时使用第几季 · 1–99，默认 1",
    "mode" to "弹幕模式","dan" to "弹幕服务地址 · 留空用本站", "token" to "danmu_api 路径令牌",
    "offset" to "全局延迟 · 毫秒，支持负数", "area" to "显示区域", "density" to "密度",
    "overlap" to "防重叠","size" to "字号 · 16–48，默认 26","alpha" to "不透明度 · 10–100，默认 90",
    "travel" to "横穿屏幕秒数 · 4–20，默认 8","lanes" to "最大行数 · 1–10，默认 5",
    "block" to "屏蔽词 · 以逗号分隔"
)
private val choices = mapOf(
    "dataRoute" to listOf("本站或自定义","直连","Zwei","腾讯云","阿里云"),
    "imageRoute" to listOf("自动或自定义","直连","本站代理","官方 CDN","腾讯云","阿里云"),
    "bgmRoute" to listOf("关闭","直连","本站代理","自定义反代","腾讯云","阿里云","Shinya"),
    "decoder" to listOf("系统","硬解","软解"), "buffer" to listOf("默认","智能","低内存"),
    "ads" to listOf("开启","关闭"), "intro" to listOf("关闭","开启"),
    "mode" to listOf("关闭","自动","手动"),"area" to listOf("全屏","上三分之一","上半屏","上四分之三"),
    "density" to listOf("标准","稀疏","密集"),"overlap" to listOf("开启","关闭")
)
private val defaults = mapOf(
    "size" to "26", "alpha" to "90%", "travel" to "8 秒", "lanes" to "5", "offset" to "0 ms",
    "block" to "未设置", "season" to "1", "key" to "未设置", "token" to "未设置", "proxy" to "关闭",
    "dan" to "本站", "douban" to "本站", "tmdb" to "官方接口", "bgm" to "官方接口"
)
private val ranges = mapOf("season" to 1..99,"travel" to 4..20,"size" to 16..48,"alpha" to 10..100,
    "lanes" to 1..10,"offset" to -86400000..86400000)
private val urls = setOf("douban","image","tmdb","bgm","bgmImage","proxy","dan")

@Composable
internal fun SettingsCenter(account: Account, catalog: Catalog, search: SearchState, back: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val ads = remember { context.getSharedPreferences("hls-ads",0) }
    val comments = remember { context.getSharedPreferences("comments",0) }
    val fields = remember { (labels.keys - choices.keys).associateWith { TextFieldState(Services[it]) } }
    val options = remember {
        mutableStateMapOf<String,String>().apply {
            choices.forEach { (key,list) -> put(key,Services[key].takeIf { it in list } ?: list.first()) }
            put("ads",if (ads.getBoolean("enabled",true)) "开启" else "关闭")
            put("mode",if (!comments.getBoolean("enabled",false)) "关闭" else if (Services["mode"]=="手动") "手动" else "自动")
        }
    }
    val scope = rememberCoroutineScope()
    val first = remember { FocusRequester() }
    val content = remember { FocusRequester() }
    var page by remember { mutableStateOf(sections.keys.first()) }
    var message by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    BackHandler { if (!saving) back() }
    Column(Modifier.fillMaxSize().padding(76.dp,48.dp),verticalArrangement=Arrangement.spacedBy(20.dp)) {
        Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
            Label("设置",44,bold=true,modifier=Modifier.weight(1f))
            Label("LemurTV",26,Mint,true)
        }
        Row(Modifier.weight(1f),horizontalArrangement=Arrangement.spacedBy(54.dp)) {
            Column(Modifier.width(340.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                sections.keys.forEachIndexed { i,name ->
                    SettingRow(name,modifier=Modifier.fillMaxWidth().then(if (i==0) Modifier.focusRequester(first) else Modifier)
                        .onFocusChanged { if (it.isFocused) page=name },section=true,current=page==name) { content.requestFocus() }
                }
            }
            key(page) {
                Column(Modifier.weight(1f).fillMaxHeight().background(Color(0xff111e25),RoundedCornerShape(22.dp))
                    .padding(32.dp).verticalScroll(rememberScrollState()).focusRequester(content),
                    verticalArrangement=Arrangement.spacedBy(14.dp)) {
                    Label(page,29,bold=true,modifier=Modifier.padding(bottom=8.dp))
                    when (page) {
                        "账户与设备" -> DeviceSettings(account,catalog)
                        "缓存与广告指纹" -> CacheSettings(search,ads) { message=it }
                        else -> sections.getValue(page).forEach { k ->
                            val list = choices[k]
                            val name=labels.getValue(k)
                            if (list!=null) SettingRow(name.substringBefore(" ·"),options.getValue(k)) {
                                options[k] = list[(list.indexOf(options[k])+1)%list.size]
                            } else SettingInput(name,fields.getValue(k),k in setOf("key","token","proxy"),defaults[k] ?: "默认")
                        }
                    }
                }
            }
        }
        Row(horizontalArrangement=Arrangement.spacedBy(22.dp)) {
            Action(if (saving) "保存中…" else "保存设置") {
                if (saving) return@Action
                val values = fields.mapValues { (k,f) ->
                    val raw=f.text.toString().trim()
                    if (k in urls && k!="proxy") raw.trimEnd('/') else raw
                } + options
                val bad = values.keys.firstOrNull { k ->
                    val v=values.getValue(k)
                    v.isNotEmpty() && when (k) {
                        in urls -> v.toHttpUrlOrNull()?.let { !it.isHttps || it.username!="" || it.password!="" ||
                            (k!="proxy" && it.query!=null) || it.fragment!=null ||
                            (k=="proxy" && v.contains("{url}") && !v.substringAfter("://").substringAfter("/", "").contains("{url}") && !it.query.orEmpty().contains("{url}")) } ?: true
                        in ranges -> v.toIntOrNull() !in ranges.getValue(k)
                        "token" -> v=="." || v==".."
                        else -> false
                    }
                }
                if (bad!=null) { message="请检查 · "+labels[bad]; return@Action }
                if (values["bgmRoute"]=="自定义反代" && values["bgmImage"].isNullOrBlank()) {
                    message="请填写 Bangumi 自定义图片反代"; return@Action
                }
                saving=true
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { Services.save(JSONObject(values)) }
                        ads.edit().putBoolean("enabled",values["ads"]=="开启").apply()
                        comments.edit().putBoolean("enabled",values["mode"]!="关闭").apply()
                        search.reset()
                        back()
                        if (!catalog.preview) account.retry()
                    } catch (e: CancellationException) { throw e }
                    catch (_:Exception) { message="设置保存失败" }
                    finally { saving=false }
                }
            }
            Action("取消") { if (!saving) back() }
            Label(message.ifBlank {
                when (page) {
                    "播放与跳过" -> "在线跳过需 TMDB 密钥，会向 IntroDB 发送影片 ID"
                    "TMDB 与 Bangumi","弹幕服务","豆瓣与图片" -> "仅填写可信 HTTPS 地址，密钥将发给对应服务"
                    "缓存与广告指纹" -> "清理操作立即生效"
                    else -> "确认键修改选项，保存后生效"
                }
            },20,if (message.isBlank()) Muted else Mint,modifier=Modifier.align(androidx.compose.ui.Alignment.CenterVertically))
        }
    }
    LaunchedEffect(Unit) { first.requestFocus() }
}

@Composable
private fun DeviceSettings(account: Account,catalog: Catalog) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val version = remember { context.packageManager.getPackageInfo(context.packageName,0).versionName }
    val remote=(context as MainActivity).remote
    Row(horizontalArrangement=Arrangement.spacedBy(18.dp)) {
        Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(14.dp)) {
            Label(if (catalog.preview) "离线预览" else account.scope.substringAfter('|'),36,Mint,true)
            Label("${android.os.Build.MODEL}     ·     LemurTV  v$version",21,Muted)
            if (!catalog.preview) Label("登录实例    ${account.address}",22)
            val address=remember { lanAddress() }
            Label("局域网 IP    ${address ?: "未连接"}",23)
            if (address!=null) SettingRow("Web 遥控器",if (remote.link.isEmpty()) "仅限可信局域网" else "关闭") {
                if (remote.link.isEmpty()) remote.start(address) else remote.stop()
            }
            if (remote.message.isNotEmpty()) Label(remote.message,20,Mint)
        }
        if (remote.link.isNotEmpty()) ScanCode(remote.link)
    }
    if (catalog.missing.isNotEmpty()) Label("加载失败：${catalog.missing.joinToString()}",22)
    if (account.error.isNotEmpty()) Label(account.error,22)
    if (!catalog.preview) SettingRow("刷新首页") { account.retry() }
    var confirm by remember { mutableStateOf(false) }
    SettingRow(if (catalog.preview) "连接服务" else if (confirm) "再次确认退出登录" else "退出本机登录") {
        if (catalog.preview || confirm) { remote.stop(); account.signOut() } else confirm=true
    }
}

private fun lanAddress() = runCatching {
    java.net.NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }
        .firstOrNull { it is java.net.Inet4Address && it.isSiteLocalAddress }?.hostAddress
}.getOrNull()

@Composable
private fun CacheSettings(search: SearchState,ads: android.content.SharedPreferences,report: (String)->Unit) {
    val loader=loaderKey.current
    val scope=rememberCoroutineScope()
    var marks by remember { mutableStateOf(ads.getStringSet("marks",null).orEmpty().sorted()) }
    var confirm by remember { mutableStateOf("") }
    SettingRow("清空图片缓存 · 豆瓣、TMDB 与 Bangumi") {
        scope.launch {
            loader?.memoryCache?.clear()
            withContext(Dispatchers.IO) { loader?.diskCache?.clear() }
            report("图片缓存已清空")
        }
    }
    SettingRow("清空 TMDB 与 Bangumi 匹配缓存") { Services.artwork.evictAll(); report("匹配缓存已清空") }
    SettingRow("清空搜索结果 · 保留搜索历史") { search.reset(); report("搜索缓存已清空") }
    SettingRow("清空弹幕缓存 · 保留手动匹配与校准") {
        io.github.lemur9.lemurtv.player.commentCache.evictAll()
        report("弹幕缓存已清空")
    }
    Label("本机广告指纹   ·   ${marks.size} 条",22,Mint)
    marks.forEachIndexed { i,mark ->
        SettingRow(if (confirm==mark) "确认删除这条指纹？" else "删除   #${i+1}    ${mark.take(16)}…") {
            if (confirm==mark) {
                marks=marks-mark
                ads.edit().putStringSet("marks",marks.toSet()).apply()
                confirm=""
            } else confirm=mark
        }
    }
}

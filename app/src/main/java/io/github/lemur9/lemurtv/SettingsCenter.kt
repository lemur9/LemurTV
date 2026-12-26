package io.github.lemur9.lemurtv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.*
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.focus.*
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.lemur9.lemurtv.data.*
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit

private fun homeSettings(): List<String> {
    val route = Services["dataRoute"].ifBlank { "关闭" }
    val image = Services["imageRoute"].ifBlank { "直连" }
    return listOf(route, when (route) {
        "原生接口" -> Services["direct"]
        CUSTOM_SITE -> Services["douban"]
        else -> ""
    },image,when (image) {
        "自定义" -> Services["image"]
        "指定 CDN","封面替换" -> Services["cdn"]
        else -> ""
    },Services["referer"])
}

@Composable
internal fun SettingsCenter(account: Account, catalog: Catalog, search: SearchState, back: () -> Unit, navigate: (String) -> Unit) {
    val remote = (androidx.activity.compose.LocalActivity.current as MainActivity).remote
    val fields = remember(remote.revision) { (labels.keys - choices.keys).associateWith { TextFieldState(Services[it]) } }
    val options = remember(remote.revision) {
        mutableStateMapOf<String,String>().apply {
            choices.forEach { (key,list) ->
                val old = Services[key]
                put(key, if (key == "buffer" && old == "低内存") "低" else old.takeIf { it in list } ?: list.first())
            }
        }
    }
    val scope = rememberCoroutineScope()
    val menus = remember { sections.keys.associateWith { FocusRequester() } }
    val first = menus.values.first()
    val header = remember { FocusRequester() }
    val content = remember { FocusRequester() }
    var page by remember { mutableStateOf(sections.keys.first()) }
    var message by remember { mutableStateOf("") }
    var inside by remember { mutableStateOf(false) }
    val seconds = fields.getValue("seekSeconds").text.toString().toIntOrNull()?.takeIf { it in 1..300 } ?: 10
    val initialHome = remember { homeSettings() }
    val writes = remember { kotlinx.coroutines.sync.Mutex() }
    var queued by remember { mutableIntStateOf(0) }
    var status by remember(remote.revision) { mutableStateOf(if (remote.revision > 0 && page=="手机配置") "手机配置已生效" else "") }
    fun update(key: String, value: String) {
        fun render(v: String) {
            if (key in choices) options[key] = v.ifBlank { choices.getValue(key).first() }
            else fields.getValue(key).edit { replace(0,length,v) }
        }
        render(value)
        queued++
        status = "保存中…"
        scope.launch {
            writes.withLock {
                try {
                    withContext(Dispatchers.IO + NonCancellable) { Services.update(key,value) }
                    if (queued == 1) status = "已保存"
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) {
                    render(Services[key])
                    status = "保存失败，已恢复"
                } finally { queued-- }
            }
        }
    }
    fun leave(tab: String?) {
        if (queued == 0) {
            val reload = initialHome != homeSettings()
            if (tab == null) back() else navigate(tab)
            if (reload) {
                search.reset()
                account.retry()
            }
        }
    }
    BackHandler {
        if (inside) menus.getValue(page).requestFocus() else leave(null)
    }
    Column(Modifier.fillMaxSize()) {
        Header({ tag ->
            val target = if (tag == "tab:设置") Modifier.focusRequester(header) else Modifier
            target.focusProperties { down = menus.getValue(page) }
        }, "设置") { if (it == "设置") menus.getValue(page).requestFocus() else leave(it) }
        Row(Modifier.weight(1f).padding(horizontal=80.dp),horizontalArrangement=Arrangement.spacedBy(40.dp)) {
            Column(Modifier.width(320.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                sections.keys.forEach { name ->
                    SettingRow(name,modifier=Modifier.fillMaxWidth().focusRequester(menus.getValue(name))
                        .focusProperties { right = content; left = FocusRequester.Cancel; if (name == sections.keys.first()) up = header }
                        .onFocusChanged { if (it.isFocused) { page=name; message="" } },section=true,current=page==name) { content.requestFocus() }
                }
            }
            key(page) {
                Column(Modifier.weight(1f).fillMaxHeight().background(Color(0xff101b24),RoundedCornerShape(22.dp))
                    .padding(32.dp).verticalScroll(rememberScrollState()).focusRequester(content)
                    .onFocusChanged { inside = it.hasFocus }.focusGroup(),
                    verticalArrangement=Arrangement.spacedBy(14.dp)) {
                    Row(Modifier.fillMaxWidth().height(54.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        ShelfTitle(page,29)
                        Spacer(Modifier.weight(1f))
                        if (status.isNotEmpty()) Label(status,21,Mint)
                    }
                    when (page) {
                        "手机配置" -> PhoneSettings(remote)
                        "账户与设备" -> DeviceSettings(account,catalog)
                        "关于与更新" -> UpdateSettings()
                        "清理缓存" -> CacheSettings(search) { message=it }
                        else -> sections.getValue(page).forEach { k ->
                            if (!visible(k,options)) return@forEach
                            val list = choices[k]
                            val name=labels.getValue(k)
                            if (list!=null) {
                                fun change(delta:Int) {
                                    val i = list.indexOf(options[k])
                                    update(k,list[(i+delta+list.size)%list.size])
                                    message = ""
                                }
                                SettingRow(name,display(k,options.getValue(k),seconds),Modifier.onPreviewKeyEvent { e ->
                                    if (e.key != Key.DirectionLeft && e.key != Key.DirectionRight) false
                                    else {
                                        if (e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0)
                                            change(if(e.key == Key.DirectionLeft) -1 else 1)
                                        true
                                    }
                                },arrow=false) { change(1) }
                            } else SettingInput(name,fields.getValue(k),k in setOf("key","token","proxy"),defaults[k] ?: "未设置", numeric = k in ranges,
                                validate = { validateInput(k,it.trim()) }) { raw ->
                                val value = if (k in urls && k!="proxy") raw.trim().trimEnd('/') else raw.trim()
                                if (value != fields.getValue(k).text.toString()) update(k,value)
                            }
                        }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(start=472.dp,end=80.dp).height(72.dp)) {
            Label(message.ifBlank {
                when (page) {
                    "视频缓冲" -> when (options["buffer"]) {
                        "低" -> "提前加载 15 秒，保留已播画面 15 秒"
                        "高" -> "提前加载 60 秒，保留已播画面 40 秒"
                        "超高" -> "提前加载 120 秒，保留已播画面 60 秒"
                        "自定义" -> ""
                        "智能" -> "设备内存较小时会减少缓冲"
                        else -> "提前加载 30 秒，保留已播画面 30 秒"
                    }
                    "片头与片尾" -> if (options["intro"]=="开启") "需要在影片资料中配置 TMDB，识别服务将收到影片编号" else ""
                    "弹幕","片单与海报","动漫与放送" -> {
                        val mode = when (page) {
                            "弹幕" -> "danMode"
                            "片单与海报" -> "dataRoute"
                            else -> "scheduleMode"
                        }
                        when (options[mode]) {
                            FOLLOW_SITE -> "使用 ${account.address}"
                            CUSTOM_SITE -> "填写兼容站点的 HTTPS 根地址"
                            "关闭" -> ""
                            else -> "仅填写可信的 HTTPS 地址"
                        }
                    }
                    "影片资料" -> "仅填写可信的 HTTPS 地址，留空不连接"
                    "清理缓存" -> "不会删除观看历史或收藏"
                    else -> ""
                }
            },20,if (message.isBlank()) Muted else Mint,modifier=Modifier.align(androidx.compose.ui.Alignment.CenterVertically))
        }
    }
    LaunchedEffect(Unit) { first.requestFocus() }
}

@Composable
private fun DeviceSettings(account: Account,catalog: Catalog) {
    val activity = androidx.activity.compose.LocalActivity.current as MainActivity
    val name = account.scope.substringAfter('|')
    val address = remember { lanAddress() }
    Row(Modifier.fillMaxWidth().background(Mint.copy(.07f),RoundedCornerShape(18.dp)).padding(24.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Box(Modifier.size(76.dp).background(Mint, RoundedCornerShape(22.dp)),
            contentAlignment = androidx.compose.ui.Alignment.Center) {
            Label(name.take(1).uppercase(),32,Night,true)
        }
        Spacer(Modifier.width(22.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Label(name,30,Color.White,true)
            Label(account.address,20,Muted)
        }
        Label("已登录",21,Mint)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        DeviceInfo("设备型号", android.os.Build.MODEL)
        DeviceInfo("系统版本", "Android " + android.os.Build.VERSION.RELEASE)
        DeviceInfo("局域网 IP", address ?: "未连接")
    }
    if (catalog.missing.isNotEmpty()) FailureNotice("暂不可用 · ${catalog.missing.joinToString()}")
    if (account.error.isNotEmpty()) Label(account.error,22)
    Spacer(Modifier.height(12.dp))
    var confirm by remember { mutableStateOf(false) }
    LaunchedEffect(confirm) { if (confirm) { delay(4000); confirm = false } }
    SettingRow(if (confirm) "再次确认退出登录" else "退出本机登录", modifier = Modifier.onFocusChanged {
        if (!it.hasFocus) confirm = false
    }) {
        if (confirm) { activity.remote.stop(); account.signOut() } else confirm=true
    }
}

@Composable
private fun RowScope.DeviceInfo(name: String, value: String) {
    Column(Modifier.weight(1f).background(Color.White.copy(.045f),RoundedCornerShape(16.dp)).padding(22.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Label(name,20,Muted)
        Label(value,24,Color.White,true)
    }
}

@Composable
private fun UpdateSettings() {
    val activity = androidx.activity.compose.LocalActivity.current as MainActivity
    val updates = activity.updates
    Row(Modifier.fillMaxWidth().background(Night,RoundedCornerShape(18.dp)).padding(26.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Image(androidx.compose.ui.res.painterResource(R.drawable.lemur), null, Modifier.size(92.dp))
        Spacer(Modifier.width(20.dp))
        Column(Modifier.weight(1f),verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Label("LemurTV",34,Color.White,true)
            Label("v${updates.version}    ·    " + if (updates.debug) "调试版" else "正式版",21,Muted)
        }
        Label(updates.status,21,Mint,modifier=Modifier.widthIn(max=465.dp))
    }
    SettingRow(updates.action) { updates.activate(activity) }
    SettingRow("自动下载新版本", if (updates.automatic) "开启" else "关闭",
        Modifier.onPreviewKeyEvent { e ->
            if (e.key != Key.DirectionLeft && e.key != Key.DirectionRight) false
            else {
                if (e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0) updates.toggle()
                true
            }
        }, arrow=false) { updates.toggle() }
    Label(if (updates.automatic) "打开应用时检查更新，下载后由你确认安装。" else "仅在手动检查时查询新版本。",20,Muted)
}

internal fun lanAddress() = runCatching {
    java.net.NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }
        .firstOrNull { it is java.net.Inet4Address && it.isSiteLocalAddress }?.hostAddress
}.getOrNull()

@Composable
private fun CacheSettings(search: SearchState,report: (String)->Unit) {
    val loader=loaderKey.current
    val scope=rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    var size by remember { mutableStateOf("正在统计") }
    var clearing by remember { mutableStateOf(false) }
    suspend fun refresh(clear: Boolean) {
        try {
            val bytes = io.github.lemur9.lemurtv.player.SeekCache.storage(context, clear)
            size = when {
                bytes == 0L -> "0 MB"
                bytes < 1048576 -> "不足 1 MB"
                else -> "${bytes / 1048576} MB"
            }
            if (clear) report(if (bytes == 0L) "视频缓存已清空" else "部分视频缓存仍在使用")
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            size = "暂不可用"
            if (clear) report("视频缓存清理失败")
        } finally {
            if (clear) clearing = false
        }
    }
    LaunchedEffect(context) { refresh(false) }
    SettingRow("清理视频缓存", if (clearing) "正在清理" else size, arrow = false) {
        if (!clearing) {
            clearing = true
            scope.launch { refresh(true) }
        }
    }
    SettingRow("清理海报和背景图") {
        scope.launch {
            loader?.memoryCache?.clear()
            withContext(Dispatchers.IO) { loader?.diskCache?.clear() }
            report("图片缓存已清空")
        }
    }
    SettingRow("清理影片匹配结果") { Services.artwork.evictAll(); Tmdb.clear(); report("匹配缓存已清空") }
    SettingRow("清理搜索结果") { search.reset(); report("搜索缓存已清空") }
    SettingRow("清理已加载的弹幕") {
        io.github.lemur9.lemurtv.player.commentCache.evictAll()
        report("弹幕缓存已清空")
    }
}

@Composable
private fun PhoneSettings(remote: WebRemote) {
    val address = remember { lanAddress() }
    DisposableEffect(remote) {
        remote.configOpen = true
        onDispose { remote.configOpen = false }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(32.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(22.dp)) {
            Label("手机配置与遥控", 32, bold = true)
            Label("手机和电视需连接同一个可信局域网", 22, Muted)
            SettingRow(if (remote.link.isEmpty()) "显示二维码" else "关闭连接", arrow = true) {
                if (remote.link.isNotEmpty()) remote.stop()
                else if (address != null) remote.start(address)
            }
            if (address == null) Label("未连接局域网", 21, Muted)
            if (remote.message.isNotEmpty()) Label(remote.message, 21, Mint)
            if (remote.link.isNotEmpty()) {
                Label("离开此页后，仅保留遥控功能", 21, Muted)
                Label("切到后台或 30 分钟后断开", 21, Muted)
            }
        }
        if (remote.link.isNotEmpty()) ScanCode(remote.link)
    }
}

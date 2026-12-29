package io.github.lemur9.lemurtv

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.*
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import io.github.lemur9.lemurtv.data.*
import kotlinx.coroutines.*

@Composable
internal fun ColumnScope.DeviceSettings(account: Account) {
    val activity = androidx.activity.compose.LocalActivity.current as MainActivity
    val name = account.displayName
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
    }
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        DeviceInfo("设备型号", android.os.Build.MODEL)
        DeviceInfo("系统版本", "Android " + android.os.Build.VERSION.RELEASE)
        DeviceInfo("局域网 IP", address ?: "未连接")
    }
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ConnectionPanel(account)
        if (account.error.isNotEmpty()) Label(account.error,22)
    }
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
internal fun ColumnScope.UpdateSettings() {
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
    Spacer(Modifier.weight(1f))
    SettingRow(updates.action) { updates.activate(activity) }
    SettingRow("自动下载新版本", if (updates.automatic) "开启 · 安装前确认" else "关闭",
        Modifier.onPreviewKeyEvent { e ->
            if (e.key != Key.DirectionLeft && e.key != Key.DirectionRight) false
            else {
                if (e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0) updates.toggle()
                true
            }
        }, arrow=false) { updates.toggle() }
}

internal fun lanAddress() = runCatching {
    java.net.NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }
        .firstOrNull { it is java.net.Inet4Address && it.isSiteLocalAddress }?.hostAddress
}.getOrNull()

@Composable
internal fun CacheSettings(search: SearchState, cards: HomeCache,report: (String)->Unit) {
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
    SettingRow("清理首页和分类片单") {
        scope.launch {
            withContext(Dispatchers.IO) { cards.clear() }
            report("片单缓存已清空")
        }
    }
    SettingRow("清理影片匹配结果") { Services.artwork.evictAll(); Tmdb.clear(); report("匹配缓存已清空") }
    SettingRow("清理搜索结果") { search.reset(); report("搜索缓存已清空") }
    SettingRow("清理已加载的弹幕") {
        scope.launch {
            val cleared = io.github.lemur9.lemurtv.player.clearComments(context)
            report(if (cleared) "弹幕缓存已清空" else "弹幕缓存清理不完整")
        }
    }
}

@Composable
internal fun PhoneSettings(remote: WebRemote) {
    val address = remember { lanAddress() }
    DisposableEffect(remote) {
        remote.configOpen = true
        onDispose { remote.configOpen = false }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(32.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(22.dp)) {
            Label("手机配置与遥控", 32, bold = true)
            Label("请连接同一可信局域网", 22, Muted)
            SettingRow(if (remote.link.isEmpty()) "显示二维码" else "关闭连接", arrow = true) {
                if (remote.link.isNotEmpty()) remote.stop()
                else if (address != null) remote.start(address)
            }
            if (address == null) Label("未连接局域网", 21, Muted)
            if (remote.message.isNotEmpty()) Label(remote.message, 21, Mint)
            if (remote.link.isNotEmpty()) {
                Label("离开后仅可遥控", 21, Muted)
                Label("切到后台或 30 分钟后断开", 21, Muted)
            }
        }
        if (remote.link.isNotEmpty()) ScanCode(remote.link)
    }
}

package io.github.lemur9.lemurtv

import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import io.github.lemur9.lemurtv.data.*
import kotlinx.coroutines.*
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

private fun connectionIssue(e: Exception) = when (e) {
    is UnknownHostException -> "域名解析失败"
    is SSLException -> "安全连接失败"
    is ConnectException -> "无法连接"
    is InterruptedIOException -> "请求超时"
    is Expired -> "登录已失效"
    is ApiFailure -> when (e.status) {
        0 -> e.reason
        401 -> "登录已失效"
        403 -> "访问被拒绝"
        429 -> "请求过于频繁"
        else -> "服务异常 HTTP ${e.status}"
    }
    is org.json.JSONException -> "返回格式异常"
    else -> "请求失败"
}

internal suspend fun checkHomeServices(
    client: MoonApi, report: (String, String) -> Unit
): Map<String, List<Film>> = coroutineScope {
    val charts = HomeRepository(client).charts()
    val site = "登录站点"
    if (charts.isEmpty()) report("首页片单", if (Services["dataRoute"] in listOf("", "关闭")) "已关闭" else "未配置地址")
    val probes = (listOf(site) + charts.keys).map { name ->
        report(name, "检测中…")
        async {
            val started = SystemClock.elapsedRealtime()
            try {
                val films = withTimeoutOrNull(8000) {
                    withContext(Dispatchers.IO) {
                        if (name == site) {
                            client.get("favorites")
                            emptyList()
                        } else charts.getValue(name)()
                    }
                }
                when {
                    films == null -> report(name, "请求超时")
                    name != site && films.isEmpty() -> report(name, "没有返回影片")
                    else -> {
                        report(name, "正常 · ${SystemClock.elapsedRealtime() - started} ms")
                        if (name != site) return@async name to films
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                report(name, connectionIssue(e))
            }
            null
        }
    }
    probes.awaitAll().filterNotNull().toMap()
}

@Composable
internal fun ConnectionPanel(account: Account) {
    val scope = rememberCoroutineScope()
    val results = remember { mutableStateMapOf<String, String>() }
    var running by remember { mutableStateOf(false) }
    SettingRow("检测连接", when {
        running -> "检测中…"
        results.isEmpty() -> ""
        else -> "重新检测"
    }) {
        if (!running) {
            running = true
            results.clear()
            scope.launch {
                try {
                    account.checkConnection { name, result -> results[name] = result }
                } finally {
                    running = false
                }
            }
        }
    }
    val order = listOf("登录站点", "首页片单", "热门电影", "热门剧集", "热门综艺", "热门动漫", "纪录片")
    order.filter { it in results }.chunked(2).forEach { pair ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(30.dp)) {
            pair.forEach { name ->
                val result = results.getValue(name)
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.SpaceBetween) {
                    Label(name, 20, Color.White)
                    Label(result, 20, when {
                        result.startsWith("正常") -> Mint
                        result == "检测中…" || result == "已关闭" -> Muted
                        else -> Color(0xffffb58a)
                    })
                }
            }
        }
    }
}

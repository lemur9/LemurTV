package io.github.lemur9.lemurtv

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.lemur9.lemurtv.data.*
import kotlinx.coroutines.CancellationException

@Composable
internal fun PhoneSearch(service: VideoSearch, expired: () -> Unit, close: () -> Unit, pick: (String) -> Unit) {
    val density = LocalDensity.current
    var attempt by remember { mutableIntStateOf(0) }
    var names by remember { mutableStateOf(emptyList<String>()) }
    var message by remember { mutableStateOf("") }
    LaunchedEffect(attempt) {
        message = "正在读取…"
        try {
            names = service.recent()
            message = if (names.isEmpty()) "站点暂无搜索记录" else "选择片名在电视上搜索"
        } catch (e: CancellationException) {
            throw e
        } catch (_: Expired) {
            expired()
        } catch (_: Exception) {
            message = "无法读取站点记录，请稍后重试"
        }
    }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        CompositionLocalProvider(LocalDensity provides density) {
            val first = remember { FocusRequester() }
            Row(Modifier.width(1360.dp).height(820.dp).background(Night).padding(60.dp),
                horizontalArrangement = Arrangement.spacedBy(80.dp)) {
                Column(Modifier.width(500.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(22.dp)) {
                    Label("手机输入", 36, bold = true)
                    ScanCode(service.searchLink)
                    Label("扫码打开站点，用同一账号搜索片名", 23)
                    Label("然后在电视上刷新站点记录", 23, Muted)
                }
                Column {
                    Row {
                        Action("刷新站点记录", Modifier.focusRequester(first)) { attempt++ }
                        Action("返回", onClick = close)
                    }
                    Label(message, 22, Mint, modifier = Modifier.padding(vertical = 18.dp))
                    names.forEach { name ->
                        Action(name, Modifier.widthIn(max = 640.dp), compact = true) { pick(name) }
                    }
                }
            }
            LaunchedEffect(Unit) { first.requestFocus() }
        }
    }
}

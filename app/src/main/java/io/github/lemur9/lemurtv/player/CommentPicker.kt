package io.github.lemur9.lemurtv.player

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.*
import io.github.lemur9.lemurtv.*
import io.github.lemur9.lemurtv.data.*
import kotlinx.coroutines.*
import org.json.JSONObject

@Composable
internal fun CommentPicker(track:CommentTrack, close:()->Unit, matched:()->Unit) {
    val density=LocalDensity.current
    val film=track.source.film
    val word=remember { TextFieldState(film.name.withoutYear(film.year())) }
    val first=remember { FocusRequester() }
    var keyword by remember { mutableStateOf(word.text.toString()) }
    var id by remember { mutableLongStateOf(0) }
    var title by remember { mutableStateOf("") }
    var retry by remember { mutableIntStateOf(0) }
    var rows by remember { mutableStateOf(emptyList<JSONObject>()) }
    var message by remember { mutableStateOf("") }
    val scroll=rememberLazyListState()
    fun back() { if (id==0L) close() else { id=0; rows=emptyList(); first.requestFocus() } }
    Dialog(onDismissRequest=::back,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        CompositionLocalProvider(LocalDensity provides density) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterEnd) {
                Column(Modifier.width(700.dp).fillMaxHeight().background(Night.copy(.98f)).padding(34.dp),
                    verticalArrangement=Arrangement.spacedBy(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Label(if (id == 0L) "选择作品" else "选择集数", 32, bold = true, modifier = Modifier.weight(1f))
                        Label("正在播放 · 第 ${track.number} 集", 19, Muted)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.weight(1f)) { Field("输入片名",word,KeyboardType.Text, search = true) }
                        Action("搜索",Modifier.focusRequester(first), compact = true, keycap = true) {
                            keyword=word.text.toString().trim()
                            id=0
                            rows=emptyList()
                            retry++
                        }
                    }
                    Label(message, 19, Muted, modifier = Modifier.padding(horizontal = 8.dp))
                    LazyColumn(state=scroll,modifier=Modifier.weight(1f)) {
                        items(rows) { row ->
                            val name=row.optString(if (id==0L) "animeTitle" else "episodeTitle")
                            var focused by remember { mutableStateOf(false) }
                            val selected = id != 0L && row.optLong("episodeId") == track.selected
                            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)
                                .background(if (focused) Mint else Color.White.copy(.055f), RoundedCornerShape(11.dp))
                                .onFocusChanged { focused = it.isFocused }
                                .clickable {
                                    if (id==0L) {
                                        first.requestFocus()
                                        id=row.optLong("animeId")
                                        title=name
                                        rows=emptyList()
                                    } else {
                                        track.choose(row.optLong("episodeId"),"$title · $name")
                                        matched()
                                    }
                                }.height(58.dp).padding(horizontal = 16.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Label(name, 21, if (focused) Night else if (selected) Mint else Color.White,
                                    focused, Modifier.weight(1f))
                                Label(if (selected) "当前" else if (id == 0L) "选集" else "匹配",
                                    17, if (focused) Night else Muted, modifier = Modifier.padding(start = 14.dp))
                            }
                        }
                    }
                    Label(if (id == 0L) "返回键回到弹幕设置" else "返回键重新选择作品", 17, Muted)
                }
            }
            LaunchedEffect(Unit) { first.requestFocus() }
            LaunchedEffect(id,keyword,retry) {
                message="加载中…"
                try {
                    rows=when {
                        keyword.isBlank() -> emptyList()
                        id==0L -> track.search(keyword)
                        else -> track.episodes(id)
                    }
                    message=when {
                        rows.isEmpty() -> "没有结果，试试其他片名"
                        id==0L -> "选择作品与平台   ·   ${rows.size} 个结果"
                        else -> "$title   ·   选择对应集数"
                    }
                    scroll.scrollToItem(0)
                } catch (e:CancellationException) { throw e }
                catch (_:Exception) { message="加载失败，请检查弹幕服务后重试" }
            }
        }
    }
}

package io.github.lemur9.lemurtv.player

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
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
            Column(Modifier.width(1200.dp).height(800.dp).background(Night).padding(46.dp),
                verticalArrangement=Arrangement.spacedBy(14.dp)) {
                Label("手动匹配弹幕    ·    第${track.number}集",32,Mint,true)
                Row(horizontalArrangement=Arrangement.spacedBy(16.dp)) {
                    Box(Modifier.weight(1f)) { Field("输入片名",word,KeyboardType.Text) }
                    Action("搜索",Modifier.focusRequester(first)) {
                        keyword=word.text.toString().trim()
                        id=0
                        rows=emptyList()
                        retry++
                    }
                    Action(if (id==0L) "关闭" else "返回片单",onClick=::back)
                }
                Label(message,21,Muted)
                LazyColumn(state=scroll,modifier=Modifier.weight(1f)) {
                    items(rows) { row ->
                        val name=row.optString(if (id==0L) "animeTitle" else "episodeTitle")
                        Action(name,Modifier.fillMaxWidth(),compact=true) {
                            if (id==0L) {
                                first.requestFocus()
                                id=row.optLong("animeId")
                                title=name
                                rows=emptyList()
                            } else {
                                track.choose(row.optLong("episodeId"),"$title · $name")
                                matched()
                            }
                        }
                    }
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

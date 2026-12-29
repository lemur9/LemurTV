package io.github.lemur9.lemurtv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import io.github.lemur9.lemurtv.data.*
import kotlinx.coroutines.*

internal suspend fun <T> metadata(block: suspend () -> T): T? = try {
    withTimeoutOrNull(14000) { block() }
} catch (e:CancellationException) { throw e }
catch (e:Exception) {
    diagnostic { android.util.Log.d("LemurMeta","unavailable=${e.javaClass.simpleName}") }
    null
}

@Composable
private fun GuideImage(url:String?, modifier:Modifier) {
    Box(modifier.clip(RoundedCornerShape(14.dp)).background(Color(0xff15262e)),contentAlignment=Alignment.Center) {
        if (url != null) AsyncImage(model=imageModel(url),contentDescription=null, imageLoader=checkNotNull(loaderKey.current),
            modifier=Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
    }
}

@Composable
internal fun FilmGuide(film:Film, info:Credits, initial:Int, summary:String, close:()->Unit, open:(Film)->Unit) {
    BackHandler { close() }
    val tabs = listOf("简介") + listOfNotNull("演职员".takeIf { info.people.isNotEmpty() },
        "分季资料".takeIf { info.seasons.isNotEmpty() }, "相似推荐".takeIf { info.related.isNotEmpty() })
    var tab by remember { mutableStateOf(tabs.first()) }
    val start = remember { FocusRequester() }
    var season by remember { mutableIntStateOf(initial.takeIf { it in info.seasons } ?: info.seasons.firstOrNull() ?: 1) }
    Column(Modifier.fillMaxSize().background(Night).padding(horizontal=80.dp,vertical=42.dp),
        verticalArrangement=Arrangement.spacedBy(24.dp)) {
        Label(film.name,38,bold=true)
        Row {
            tabs.forEachIndexed { i,name ->
                Action(name,(if(i==0) Modifier.focusRequester(start) else Modifier).onFocusChanged {
                    if (it.isFocused) tab=name
                },selected=tab==name,keycap=true) { tab=name }
            }
        }
        when (tab) {
            "简介" -> Row(horizontalArrangement=Arrangement.spacedBy(48.dp)) {
                GuideImage(info.poster ?: film.poster,Modifier.width(350.dp).height(515.dp))
                Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(18.dp)) {
                    Label(info.facts,24,Mint,true)
                    summary.ifBlank { "暂无简介" }.chunked(200).forEach {
                        Text(it,color=Color.White,fontSize=26.sp,lineHeight=43.sp,modifier=Modifier.focusable())
                    }
                }
            }
            "演职员" -> LazyColumn(verticalArrangement=Arrangement.spacedBy(24.dp)) {
                items(info.people.chunked(5)) { line ->
                    Row(horizontalArrangement=Arrangement.spacedBy(20.dp)) {
                        for(person in line) {
                            var focused by remember { mutableStateOf(false) }
                            Column(Modifier.width(266.dp).onFocusChanged { focused=it.isFocused }.focusable(),
                                verticalArrangement=Arrangement.spacedBy(8.dp)) {
                                GuideImage(person.image,Modifier.fillMaxWidth().height(306.dp)
                                    .border(3.dp,if(focused) Mint else Color.Transparent,RoundedCornerShape(14.dp)))
                                Label(person.name,23,if(focused) Mint else Color.White,true)
                                Label(person.role,20,Muted)
                            }
                        }
                    }
                }
            }
            "分季资料" -> {
                LazyRow {
                    item {
                        Action("查找第 $season 季片源",compact=true,keycap=true) {
                            val title = seasonTitle(film.name.withoutYear(film.year())).first
                            val year = info.seasonYears[season].orEmpty()
                            val seasonFilm = film.copy(name="$title 第${season}季",searchTitle=title,
                                info=listOf(year,"剧集").filter { it.isNotBlank() }.joinToString("    ·    "),
                                id="tmdb:${info.ref}:season:$season",poster=info.poster ?: film.poster,
                                episode=null,progress=0f,watched="",positionMs=0,durationMs=0,episodePoints=emptyMap())
                            if (film.id == seasonFilm.id) close() else open(seasonFilm)
                        }
                    }
                    items(info.seasons) { n ->
                        Action("第 $n 季", compact=true,selected=season==n,keycap=true) { season=n }
                    }
                }
                key(season) {
                    val episodes by produceState<Map<Int,EpisodeInfo>?>(null,season) {
                        value=metadata { Tmdb.episodes(info.ref,season) }.orEmpty()
                    }
                    if (episodes.isNullOrEmpty()) EmptyState(if(episodes==null) "正在加载分集资料…" else "暂无分集资料")
                    else LazyColumn(verticalArrangement=Arrangement.spacedBy(16.dp)) {
                        items(episodes.orEmpty().toList()) { (number,ep) ->
                            var focused by remember { mutableStateOf(false) }
                            Row(Modifier.fillMaxWidth().onFocusChanged { focused=it.isFocused }.focusable()
                                .background(if(focused) Mint.copy(.12f) else Color(0xff101b24),RoundedCornerShape(17.dp)).padding(16.dp),
                                horizontalArrangement=Arrangement.spacedBy(24.dp)) {
                                GuideImage(ep.image,Modifier.width(256.dp).height(144.dp))
                                Column(verticalArrangement=Arrangement.spacedBy(10.dp)) {
                                    Label("第 $number 集    ${ep.title}",25,if(focused) Mint else Color.White,true)
                                    Text(ep.overview.ifBlank { "暂无分集简介" },color=Muted,fontSize=22.sp,lineHeight=31.sp,
                                        maxLines=3,overflow=TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }
            else -> LazyColumn(verticalArrangement=Arrangement.spacedBy(20.dp)) {
                items(info.related.chunked(6)) { row ->
                    Row(horizontalArrangement=Arrangement.spacedBy(22.dp)) {
                        for (item in row) {
                            var focused by remember { mutableStateOf(false) }
                            Cover(item,focused,Modifier.width(218.dp).onFocusChanged { focused=it.isFocused }.clickable { open(item) })
                        }
                    }
                }
            }
        }
    }
    LaunchedEffect(Unit) { start.requestFocus() }
}

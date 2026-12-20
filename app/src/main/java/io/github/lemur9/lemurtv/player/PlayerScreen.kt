package io.github.lemur9.lemurtv.player

import android.view.KeyEvent as K
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.*
import io.github.lemur9.lemurtv.*
import io.github.lemur9.lemurtv.data.*
import kotlinx.coroutines.delay

internal fun clock(ms: Long): String {
    val s = ms.coerceAtLeast(0) / 1000
    return (if (s >= 3600) "${s / 3600}:" else "") + "%02d:%02d".format(s / 60 % 60, s % 60)
}

private val speeds = listOf(.5f, .75f, 1f, 1.25f, 1.5f, 1.75f, 2f)

@Composable
internal fun PlayerScreen(
    initial: Source, episode: Int, start: Long, sources: List<Source>, timing: SourceTiming, sync: HistorySync, api: MoonApi?,
    changed: (Source, Int) -> Unit, close: () -> Unit
) {
    val context = LocalContext.current
    val focus = remember { FocusRequester() }
    val p = remember { Playback(context, initial, episode, start, sync, changed) }
    val available = (listOf(p.source) + sources).distinctBy { it.key }
    val latest by rememberUpdatedState(available)
    LaunchedEffect(p.source.key, p.episode, p.engine, p.error, p.duration > 0) {
        if (p.engine is Media3Engine) {
            if (p.error.isNotBlank()) timing.report(p.source, p.episode, false)
            else if (p.duration > 0) timing.report(p.source, p.episode, true)
        }
    }
    if (p.engine is Media3Engine && (p.panel == "换源" || p.error.isNotEmpty())) {
        ProbeSources(timing, available, p.episode)
    }
    val order = remember(p.panel, p.episode, p.source.key) {
        available.sortedBy { if (it.key == p.source.key) -2L else timing.score(it,p.episode) }.map { it.key }
    }
    val options = available.sortedBy { order.indexOf(it.key).takeIf { n -> n >= 0 } ?: Int.MAX_VALUE }
    var cursor by remember { mutableIntStateOf(0) }
    var seeking by remember { mutableStateOf(false) }
    val ads = (p.engine as? Media3Engine)?.ads
    val prefs = remember { context.getSharedPreferences("comments",0) }
    var show by remember { mutableStateOf(prefs.getBoolean("enabled",false)) }
    val ranges=rememberRanges(p,api?.server.orEmpty())
    val track=remember(api,p.source.key,p.episode) { api?.let { CommentTrack(it,p.source,p.episode,prefs) } }
    var picking by remember(track) { mutableStateOf(false) }
    fun enable(value:Boolean) {
        show=value
        prefs.edit().putBoolean("enabled",value).apply()
    }
    val commands = listOf(if (p.error.isNotEmpty()) "重试" else if (p.playing) "暂停" else "播放",
        "下一集","选集","换源","${p.speed}×","弹幕","更多")
    val items = when (p.panel) {
        "更多" -> listOf("片头片尾","标记广告","播放信息",if (p.engine is Media3Engine) "切换到 MPV" else "切换到 ExoPlayer","退出播放")
        "片头片尾" -> ranges.menu(p.duration)
        "弹幕" -> if (track==null) emptyList() else listOf(
            "显示弹幕    "+if (show) "开" else "关","手动搜索与选集",
            "本集延迟    ${track.offset} ms","清除本集手动匹配","重新加载",
            track.label.ifEmpty { if (Services["mode"]=="手动") "等待手动选择" else "自动匹配" },
            track.status.ifEmpty { "尚未加载" })
        "标记广告" -> ads?.menu().orEmpty()
        "选集" -> p.source.episodes
        "换源" -> options.map {
            val badge = if (it.key == p.source.key) "当前" else if (p.engine is Media3Engine) timing.label(it,p.episode) else "${it.episodes.size} 集"
            "${it.name.take(13)}    ·    $badge"
        }
        "倍速" -> speeds.map { "$it ×" }
        else -> emptyList()
    }
    fun open(name: String) {
        seeking = false
        p.panel = name
        cursor = when (name) {
            "选集" -> p.episode - 1
            "倍速" -> speeds.indexOf(p.speed).coerceAtLeast(0)
            else -> 0
        }
    }
    fun execute() {
        when (p.panel) {
            "更多" -> when (cursor) {
                0 -> if (p.engine is Media3Engine) open("片头片尾") else p.notice="请切到 ExoPlayer"
                1 -> if (ads == null) p.notice = "请切到 ExoPlayer 标记广告" else {
                    p.engine.pause()
                    ads.open(p.engine.currentPosition)
                    open("标记广告")
                }
                2 -> { p.panel=""; p.stats = !p.stats }
                3 -> { p.panel=""; p.switchEngine() }
                4 -> close()
            }
            "片头片尾" -> ranges.change(cursor,0,p)
            "弹幕" -> if (track!=null) when (cursor) {
                0 -> enable(!show)
                1 -> picking=true
                2 -> track.adjust(0)
                3 -> track.choose(0,"")
                4 -> { enable(true); track.reload() }
            }
            "标记广告" -> {
                ads?.select(cursor)
                cursor = cursor.coerceAtMost((ads?.menu()?.lastIndex ?: 0).coerceAtLeast(0))
            }
            "选集" -> p.switchEpisode(cursor + 1)
            "换源" -> options.getOrNull(cursor)?.let { p.load(it, p.episode, if (p.duration > 0) p.engine.currentPosition else p.position, p.engine.playWhenReady || p.error.isNotEmpty()) }
            "倍速" -> {
                p.speed = speeds[cursor]
                p.engine.setPlaybackSpeed(p.speed)
                p.panel = ""
            }
            else -> when (p.selected) {
                0 -> p.toggle()
                1 -> if (p.next) p.switchEpisode(p.episode + 1) else p.notice = "已经是最后一集"
                2 -> open("选集")
                3 -> open("换源")
                4 -> open("倍速")
                5 -> if (track!=null) open("弹幕")
                6 -> open("更多")
            }
        }
    }
    fun input(event: K): Boolean {
        val key = event.keyCode
        if (key !in listOf(K.KEYCODE_DPAD_LEFT, K.KEYCODE_DPAD_RIGHT, K.KEYCODE_DPAD_UP,
                K.KEYCODE_DPAD_DOWN, K.KEYCODE_ENTER, K.KEYCODE_DPAD_CENTER, K.KEYCODE_MENU,
                K.KEYCODE_MEDIA_PLAY_PAUSE, K.KEYCODE_MEDIA_NEXT, K.KEYCODE_MEDIA_PREVIOUS,
                K.KEYCODE_MEDIA_FAST_FORWARD, K.KEYCODE_MEDIA_REWIND, K.KEYCODE_MEDIA_PLAY, K.KEYCODE_MEDIA_PAUSE)) return false
        if (event.action != K.ACTION_DOWN) return true
        val visible = p.visible
        if (!visible) { seeking = false; p.selected = 0 }
        p.reveal()
        val direction = if (key == K.KEYCODE_DPAD_LEFT || key == K.KEYCODE_DPAD_UP) -1 else 1
        when (key) {
            K.KEYCODE_DPAD_LEFT, K.KEYCODE_DPAD_RIGHT -> when {
                p.panel == "片头片尾" -> ranges.change(cursor,direction,p)
                p.panel == "弹幕" -> if (cursor==2 && track!=null) track.adjust(track.offset+direction*(if (event.repeatCount>4) 1000 else 100))
                p.panel == "标记广告" -> ads?.adjust(cursor,direction)
                items.isNotEmpty() -> cursor = (cursor + direction * 8).coerceIn(items.indices)
                !visible || seeking -> { seeking = true; p.seek(direction * 10000L) }
                else -> p.selected = (p.selected + direction).coerceIn(commands.indices)
            }
            K.KEYCODE_DPAD_UP, K.KEYCODE_DPAD_DOWN -> when {
                items.isNotEmpty() -> cursor = (cursor + direction).coerceIn(items.indices)
                !visible && direction > 0 -> open("选集")
                else -> { seeking = direction < 0; p.selected = 0 }
            }
            else -> if (event.repeatCount == 0) when (key) {
                K.KEYCODE_MENU -> open("换源")
                K.KEYCODE_MEDIA_PLAY_PAUSE -> p.toggle()
                K.KEYCODE_MEDIA_PLAY -> p.engine.play()
                K.KEYCODE_MEDIA_PAUSE -> p.pause()
                K.KEYCODE_MEDIA_NEXT -> if (p.next) p.switchEpisode(p.episode + 1)
                K.KEYCODE_MEDIA_PREVIOUS -> if (p.episode > 1) p.switchEpisode(p.episode - 1)
                K.KEYCODE_MEDIA_FAST_FORWARD -> p.seek(10000)
                K.KEYCODE_MEDIA_REWIND -> p.seek(-10000)
                else -> { seeking = false; execute() }
            }
        }
        return true
    }
    BackHandler {
        when {
            p.panel.isNotEmpty() -> { p.panel = ""; p.reveal() }
            p.stats -> p.stats = false
            p.visible && p.playing -> p.visible = false
            else -> close()
        }
    }
    LaunchedEffect(p.notice) {
        if (p.notice.startsWith("已切换至")) {
            delay(2400)
            p.notice = ""
        }
    }
    DisposableEffect(p) {
        val owner = context as LifecycleOwner
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) { p.pause(); p.save() }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            p.release()
        }
    }
    LaunchedEffect(p) {
        focus.requestFocus()
        while (true) {
            if ((context as LifecycleOwner).lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) p.tick(latest, timing)
            delay(400)
        }
    }
    Box(Modifier.fillMaxSize().background(Color.Black).focusRequester(focus)
        .onPreviewKeyEvent { input(it.nativeKeyEvent) }.focusable()) {
        key(p.engine) {
            AndroidView(factory = { ctx ->
                p.engine.view(ctx).apply {
                    isFocusable = false
                    keepScreenOn = true
                }
            }, modifier = Modifier.fillMaxSize())
        }
        if (show && track != null && p.error.isEmpty() && p.duration > 0) Comments(p,track)
        if (picking && track!=null) CommentPicker(track,{ picking=false }) {
            picking=false
            enable(true)
        }
        if (p.visible && p.panel.isEmpty()) PlaybackBar(p, commands, seeking, show)
        val message = if (p.recovering) "" else p.error
        if (p.recovering && p.panel.isEmpty()) {
            Label("正在切换线路", 21, Mint, modifier = Modifier.align(Alignment.BottomEnd)
                .padding(end = 74.dp, bottom = 244.dp))
        }
        if (p.loading && message.isEmpty() && p.panel.isEmpty() && !p.visible) {
            BufferIndicator(Modifier.align(Alignment.BottomStart).padding(start = 74.dp, bottom = 64.dp))
        }
        if (!p.loading && !p.recovering && message.isEmpty() && p.notice.isNotEmpty() && p.panel.isEmpty()) {
            Label(p.notice, 21, modifier = Modifier.align(Alignment.BottomCenter)
                .padding(bottom = if (p.visible) 245.dp else 68.dp)
                .background(Night.copy(.82f), RoundedCornerShape(24.dp)).padding(22.dp, 10.dp))
        }
        if (message.isNotEmpty() && p.panel.isEmpty()) Label(message, 22, modifier = Modifier.align(Alignment.BottomCenter)
            .padding(bottom = 245.dp)
            .background(Night.copy(.9f), RoundedCornerShape(12.dp)).padding(24.dp))
        if (p.stats && p.panel.isEmpty()) {
            Column(Modifier.padding(72.dp, 130.dp).background(Night.copy(.9f)).padding(24.dp)) {
                Label("${p.engine.name}   ·   缓冲 ${(p.buffered - p.position).coerceAtLeast(0) / 1000} 秒", 23)
                p.engine.diagnostics.forEach { Label(it, 23) }
            }
        }
        if (items.isNotEmpty()) {
            val scroll = rememberLazyListState()
            LaunchedEffect(cursor) { scroll.scrollToItem((cursor - 3).coerceAtLeast(0)) }
            Column(Modifier.align(Alignment.CenterEnd).width(514.dp).fillMaxHeight().background(Night.copy(.96f)).padding(36.dp,52.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Label(p.panel,32,bold=true,modifier=Modifier.weight(1f))
                    Label("${cursor + 1} / ${items.size}",20,Muted)
                }
                Spacer(Modifier.height(24.dp))
                LazyColumn(Modifier.weight(1f), state = scroll, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    itemsIndexed(items) { i, item -> Control(item, i == cursor) }
                }
                if (p.panel=="片头片尾") {
                    Label("确认标记当前时间   ← → 微调 1 秒",21,Mint)
                    Label("同线路各集共用，片尾按剩余时间计",20,Muted)
                } else if (p.panel=="弹幕") Label("延迟：← → 调整 100 ms，确认归零",21,Mint)
                else if (p.panel=="更多") Label(p.notice.ifBlank { "返回控制栏" },20,Muted)
                else Label(if (p.panel == "标记广告") "↑ ↓ 选择   ← → 微调   确认执行" else p.notice.ifBlank { "↑ ↓ 选择     ← → 翻页     返回关闭" }, 21, Mint)
            }
        }
    }
}

@Composable
private fun Control(text: String, selected: Boolean) {
    Label(text, 20, if (selected) Night else Color.White, true,
        Modifier.fillMaxWidth().background(if (selected) Mint else Color.Transparent, RoundedCornerShape(12.dp))
            .padding(horizontal = 13.dp, vertical = 16.dp))
}

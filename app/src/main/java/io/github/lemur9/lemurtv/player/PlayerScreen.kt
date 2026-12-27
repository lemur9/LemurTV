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
    initial: Source, episode: Int, start: Long, sources: List<Source>, timing: SourceTiming, sync: HistorySync, progress: EpisodeProgress, api: MoonApi?,
    episodeData: Map<Int, EpisodeInfo>, changed: (Source, Int) -> Unit, close: () -> Unit
) {
    val context = LocalContext.current
    val focus = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    val p = remember { Playback(context, initial, episode, start, sync, progress, changed) }
    val available = (listOf(p.source) + sources).distinctBy { it.key }
    LaunchedEffect(p.source.key, p.episode, p.engine, p.error, p.duration > 0) {
        if (p.engine is Media3Engine) {
            if (p.error.isNotBlank()) timing.report(p.source, p.episode, false)
            else if (p.duration > 0) timing.report(p.source, p.episode, true)
        }
    }
    if (p.engine is Media3Engine && p.panel == "换源") {
        ProbeSources(timing, available, p.episode)
    }
    var cursor by remember { mutableIntStateOf(0) }
    var seeking by remember { mutableStateOf(false) }
    val prefs = remember { context.getSharedPreferences("comments",0) }
    var show by remember { mutableStateOf(prefs.getBoolean("enabled",false)) }
    val style = remember(prefs) { CommentStyle(prefs) }
    var editingWords by remember { mutableStateOf(false) }
    var exitStarted by remember(p.source.key,p.episode) { mutableLongStateOf(-1L) }
    LaunchedEffect(exitStarted) {
        if (exitStarted >= 0) {
            delay(500)
            exitStarted = -1L
        }
    }
    val ranges=rememberRanges(p,api?.server.orEmpty())
    var resumeAfterRanges by remember(ranges) { mutableStateOf(false) }
    val controls = remember(ranges, p.panel) { RangeControls(ranges, p) }
    DisposableEffect(controls) {
        onDispose { controls.flush() }
    }
    val track=remember(api,p.source.key,p.episode) { api?.takeIf { Services.comments(it.server).isNotBlank() }?.let { CommentTrack(it,p.source,p.episode,prefs) } }
    var picking by remember(track) { mutableStateOf(false) }
    fun enable(value:Boolean) {
        show=value
        prefs.edit().putBoolean("enabled",value).apply()
    }
    val commands = listOf(if (p.error.isNotEmpty()) "重试" else if (p.pauseAvailable) "暂停" else "播放",
        "下一集","选集","换源","${p.speed}×","弹幕","更多")
    val items = when (p.panel) {
        "更多" -> listOf("片头片尾","播放信息",if (p.engine is Media3Engine) "切换到 MPV" else "切换到 ExoPlayer")
        "弹幕" -> if (track==null) emptyList() else listOf(
            "显示弹幕    "+if (show) "开" else "关","弹幕设置",
            "偏移    ${track.offsetLabel}","手动搜索与选集","清除本集手动匹配")
        "弹幕设置" -> style.menu()
        "选集" -> p.source.episodes
        "倍速" -> speeds.map { "$it ×" }
        else -> emptyList()
    }
    fun open(name: String) {
        seeking = false
        if (name == "片头片尾") {
            resumeAfterRanges = p.engine.playWhenReady && !p.engine.ended && p.error.isBlank()
            if (resumeAfterRanges) p.pause()
        } else if (p.panel == "片头片尾") {
            if (resumeAfterRanges && p.error.isBlank() && !p.engine.ended) p.engine.play()
            resumeAfterRanges = false
        }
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
                1 -> { p.panel=""; p.stats = !p.stats }
                2 -> { p.panel=""; p.switchEngine() }
            }
            "弹幕" -> if (track!=null) when (cursor) {
                0 -> enable(!show)
                1 -> open("弹幕设置")
                2 -> track.adjust(0)
                3 -> picking=true
                4 -> track.choose(0,"")
            }
            "弹幕设置" -> when (style.key(cursor)) {
                "block" -> editingWords = true
                "offset" -> style.save("offset","0")
                else -> { open("弹幕"); cursor = 1 }
            }
            "选集" -> p.switchEpisode(cursor + 1)
            "倍速" -> {
                p.speed = speeds[cursor]
                p.engine.setPlaybackSpeed(p.speed)
                p.panel = ""
            }
            else -> when (val command = commands.getOrNull(p.selected)) {
                null -> p.selected = 0
                "重试", "暂停", "播放" -> p.retryCurrent(scope,api)
                "下一集" -> if (p.next) p.switchEpisode(p.episode + 1) else p.notice = "已经是最后一集"
                "选集", "换源", "更多" -> open(command)
                "弹幕" -> if (track != null) open("弹幕") else p.notice = "请先在设置中填写弹幕服务地址"
                "${p.speed}×" -> open("倍速")
            }
        }
    }
    fun handleBack(now: Long) {
        android.util.Log.d("LemurBack","time=$now visible=${p.visible} panel=${p.panel} last=$exitStarted")
        when {
            p.panel == "片头片尾" -> if (controls.editing) controls.finishEdit() else open("更多")
            p.panel == "弹幕设置" -> { open("弹幕"); cursor = 1 }
            p.panel.isNotEmpty() -> { p.panel = ""; p.reveal() }
            p.stats -> p.stats = false
            p.visible || p.preview.target != null -> {
                exitStarted = -1L
                p.preview.finish()
                seeking = false
                p.selected = 0
                p.visible = false
            }
            else -> {
                if (exitStarted >= 0 && now - exitStarted in 0L..500L) close()
                else exitStarted = now
            }
        }
    }
    fun input(event: K): Boolean {
        if (event.keyCode == K.KEYCODE_BACK && !picking && !editingWords) {
            if (event.action == K.ACTION_UP && !event.isCanceled) handleBack(event.eventTime)
            return true
        }
        val key = event.keyCode
        if (key !in listOf(K.KEYCODE_DPAD_LEFT, K.KEYCODE_DPAD_RIGHT, K.KEYCODE_DPAD_UP,
                K.KEYCODE_DPAD_DOWN, K.KEYCODE_ENTER, K.KEYCODE_DPAD_CENTER, K.KEYCODE_MENU,
                K.KEYCODE_MEDIA_PLAY_PAUSE, K.KEYCODE_MEDIA_NEXT, K.KEYCODE_MEDIA_PREVIOUS,
                K.KEYCODE_MEDIA_FAST_FORWARD, K.KEYCODE_MEDIA_REWIND, K.KEYCODE_MEDIA_PLAY, K.KEYCODE_MEDIA_PAUSE)) return false
        val jumpKey = key == K.KEYCODE_DPAD_LEFT || key == K.KEYCODE_DPAD_RIGHT ||
            key == K.KEYCODE_MEDIA_FAST_FORWARD || key == K.KEYCODE_MEDIA_REWIND
        if (event.action != K.ACTION_DOWN) {
            if (jumpKey && event.action == K.ACTION_UP) {
                if (p.panel == "片头片尾") controls.release(key) else p.preview.up()
            }
            return true
        }
        if (!jumpKey) p.preview.finish()
        exitStarted = -1L
        val visible = p.visible
        if (!visible) { seeking = false; p.selected = 0 }
        p.reveal()
        val direction = if (key == K.KEYCODE_DPAD_LEFT || key == K.KEYCODE_DPAD_UP) -1 else 1
        if (p.panel == "片头片尾" && key in listOf(K.KEYCODE_DPAD_UP, K.KEYCODE_DPAD_DOWN,
                K.KEYCODE_DPAD_LEFT, K.KEYCODE_DPAD_RIGHT, K.KEYCODE_DPAD_CENTER, K.KEYCODE_ENTER)) {
            controls.input(event)
            return true
        }
        if (p.panel == "片头片尾" && key in listOf(K.KEYCODE_MEDIA_PLAY_PAUSE,
                K.KEYCODE_MEDIA_PLAY, K.KEYCODE_MEDIA_PAUSE)) resumeAfterRanges = false
        when (key) {
            K.KEYCODE_DPAD_LEFT, K.KEYCODE_DPAD_RIGHT -> when {
                p.panel == "弹幕" -> if (cursor==2 && track!=null) track.adjust(track.offset+direction*1000)
                p.panel == "弹幕设置" -> cursor = (cursor + direction).coerceIn(items.indices)
                items.isNotEmpty() -> cursor = (cursor + direction * 8).coerceIn(items.indices)
                !visible || seeking -> { seeking = true; p.move(event, direction) }
                else -> p.selected = (p.selected + direction).coerceIn(commands.indices)
            }
            K.KEYCODE_DPAD_UP, K.KEYCODE_DPAD_DOWN -> when {
                p.panel == "弹幕设置" -> style.adjust(cursor, if (key == K.KEYCODE_DPAD_UP) 1 else -1)
                items.isNotEmpty() -> cursor = (cursor + direction).coerceIn(items.indices)
                else -> { seeking = direction < 0; p.selected = 0 }
            }
            K.KEYCODE_MEDIA_FAST_FORWARD -> { seeking = true; p.move(event, 1) }
            K.KEYCODE_MEDIA_REWIND -> { seeking = true; p.move(event, -1) }
            else -> if (event.repeatCount == 0) when (key) {
                K.KEYCODE_MENU -> open("换源")
                K.KEYCODE_MEDIA_PLAY_PAUSE -> p.retryCurrent(scope,api)
                K.KEYCODE_MEDIA_PLAY -> if (p.error.isNotEmpty()) p.retryCurrent(scope,api) else p.engine.play()
                K.KEYCODE_MEDIA_PAUSE -> p.pause()
                K.KEYCODE_MEDIA_NEXT -> if (p.next) p.switchEpisode(p.episode + 1)
                K.KEYCODE_MEDIA_PREVIOUS -> if (p.episode > 1) p.switchEpisode(p.episode - 1)
                else -> { seeking = false; execute() }
            }
        }
        return true
    }
    BackHandler { handleBack(android.os.SystemClock.uptimeMillis()) }
    val pauseRanges by rememberUpdatedState {
        resumeAfterRanges = false
        controls.flush()
    }
    DisposableEffect(p) {
        val owner = context as LifecycleOwner
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                exitStarted = -1L
                pauseRanges()
                p.preview.finish()
                p.pause()
                p.save()
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            p.release()
        }
    }
    LaunchedEffect(p) {
        focus.requestFocus()
        val lifecycle = (context as LifecycleOwner).lifecycle
        while (true) {
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) p.tick()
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
        if (show && track != null && p.error.isEmpty() && p.duration > 0) Comments(p,track,style)
        if (picking && track!=null) CommentPicker(track,{ picking=false }) {
            picking=false
            enable(true)
        }
        if (p.visible && p.panel.isEmpty()) PlaybackBar(p, commands, seeking, show && track != null)
        if (editingWords) {
            SettingEditor("屏蔽词 · 以逗号分隔",style["block"],false,{ editingWords = false }) {
                style.save("block",it.trim())
            }
        }
        val message = p.error
        val hint = p.notice
        CommentNotice(
            if (show && message.isEmpty() && p.panel.isEmpty()) track?.notice.orEmpty() else "",
            Modifier.align(Alignment.TopEnd).padding(top = 116.dp)
        )
        if (p.loading && message.isEmpty() && p.panel.isEmpty() && !p.visible) {
            BufferIndicator(Modifier.align(Alignment.BottomStart).padding(start = 74.dp, bottom = 64.dp))
        }
        val exitHint = exitStarted >= 0L
        LaunchedEffect(exitHint) { android.util.Log.d("LemurBack", "hint=$exitHint") }
        if (exitHint || (!p.loading && message.isEmpty() && hint.isNotEmpty() && p.panel.isEmpty())) {
            Label(if (exitHint) "再按一次返回键退出播放" else hint, 21, modifier = Modifier.align(Alignment.BottomCenter)
                .padding(bottom = if (p.visible) 245.dp else 68.dp)
                .background(if (exitHint) Color.Black.copy(.82f) else Night.copy(.82f), androidx.compose.foundation.shape.CircleShape).padding(22.dp, 10.dp))
        }
        if (message.isNotEmpty() && p.panel.isEmpty()) FailureNotice(message, Modifier.align(Alignment.BottomStart)
            .padding(start = 74.dp, bottom = 245.dp).widthIn(max = 980.dp))
        if (p.stats && p.panel.isEmpty()) {
            Column(Modifier.padding(72.dp, 130.dp).background(Night.copy(.9f)).padding(24.dp)) {
                Label("${p.engine.name}   ·   缓冲 ${(p.buffered - p.position).coerceAtLeast(0) / 1000} 秒", 23)
                p.engine.diagnostics.forEach { Label(it, 23) }
            }
        }
        if (p.panel == "片头片尾") {
            key(ranges) { RangePanel(p, ranges, controls) }
        } else if (p.panel == "换源") {
            SourcePanel(available, p.source.key, p.episode, timing, dismiss = {
                p.panel = ""
                p.reveal()
            }) { source ->
                if (source.key == p.source.key) {
                    p.panel = ""
                    p.reveal()
                } else if (p.episode in 1..source.urls.size) p.switchSource(source)
            }
        } else if (p.panel == "弹幕设置" && cursor in items.indices) {
            Column(Modifier.align(Alignment.BottomCenter).padding(bottom = 48.dp)
                .background(Night.copy(.9f), RoundedCornerShape(20.dp)).padding(28.dp,14.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Label("${cursor+1} / ${items.size}    ${items[cursor]}", 26, Mint, true)
                if (!show) Label("弹幕已关闭", 20)
            }
        } else if (items.isNotEmpty()) {
            val scroll = rememberLazyListState()
            LaunchedEffect(cursor) { scroll.scrollToItem((cursor - 3).coerceAtLeast(0)) }
            Column(Modifier.align(Alignment.CenterEnd).width(514.dp).fillMaxHeight().background(Night.copy(.96f)).padding(36.dp,52.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Label(p.panel,32,bold=true,modifier=Modifier.weight(1f))
                    Label("${cursor + 1} / ${items.size}",20,Muted)
                }
                Spacer(Modifier.height(24.dp))
                LazyColumn(Modifier.weight(1f), state = scroll, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    itemsIndexed(items) { i, item ->
                        Box {
                            val label = if (p.panel == "选集") episodeData.episodeCaption(i + 1, item) else item
                            Control(label, i == cursor)
                            if (p.panel == "选集" && i + 1 != p.episode && progress.watched(i + 1)) {
                                WatchedDot(Modifier.align(Alignment.TopEnd).padding(top = 8.dp, end = 10.dp), progress.finished(i + 1))
                            }
                        }
                    }
                }
                if (p.panel == "选集" && progress.watched(cursor + 1)) {
                    Label(if (progress.finished(cursor + 1)) "已看完" else "观看中  ${clock(progress.resume(cursor + 1))}", 21, Mint)
                } else {
                    val status = if (p.panel == "弹幕") track?.label?.ifBlank { track.status }.orEmpty() else p.notice
                    if (status.isNotBlank()) Label(status, 21, Mint)
                }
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

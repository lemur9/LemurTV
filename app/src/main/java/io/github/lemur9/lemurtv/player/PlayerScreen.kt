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
    scans: AdPreparation, changed: (Source, Int) -> Unit, close: () -> Unit
) {
    val context = LocalContext.current
    val focus = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    val p = remember { Playback(context, initial, episode, start, sync, scans, changed) }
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
    val order = remember(p.panel, p.episode, p.source.key) {
        available.sortedBy { if (it.key == p.source.key) -2L else timing.score(it,p.episode) }.map { it.key }
    }
    val options = available.sortedBy { order.indexOf(it.key).takeIf { n -> n >= 0 } ?: Int.MAX_VALUE }
    var cursor by remember { mutableIntStateOf(0) }
    var seeking by remember { mutableStateOf(false) }
    val ads = (p.engine as? Media3Engine)?.ads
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
    val track=remember(api,p.source.key,p.episode) { api?.let { CommentTrack(it,p.source,p.episode,prefs) } }
    var picking by remember(track) { mutableStateOf(false) }
    fun enable(value:Boolean) {
        show=value
        prefs.edit().putBoolean("enabled",value).apply()
    }
    val canMark = ads != null && !p.playing && !p.engine.playWhenReady && !p.loading && p.error.isEmpty() && p.duration > 0
    val commands = listOf(if (p.error.isNotEmpty()) "重试" else if (p.playing) "暂停" else "播放",
        "下一集","选集","换源","${p.speed}×","弹幕","更多").toMutableList()
    if (canMark) commands.add(1, ads.action)
    val items = when (p.panel) {
        "更多" -> listOf("片头片尾","广告管理","播放信息",if (p.engine is Media3Engine) "切换到 MPV" else "切换到 ExoPlayer")
        "片头片尾" -> ranges.menu(p)
        "弹幕" -> if (track==null) emptyList() else listOf(
            "显示弹幕    "+if (show) "开" else "关","弹幕设置",
            "偏移    ${track.offsetLabel}","手动搜索与选集","清除本集手动匹配")
        "弹幕设置" -> style.menu()
        "广告管理" -> ads?.menu().orEmpty()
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
                    ads.dismissConfirmation()
                    open("广告管理")
                }
                2 -> { p.panel=""; p.stats = !p.stats }
                3 -> { p.panel=""; p.switchEngine() }
            }
            "片头片尾" -> ranges.change(cursor,0,p)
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
            "广告管理" -> {
                ads?.select(cursor)
                cursor = cursor.coerceAtMost((ads?.menu()?.lastIndex ?: 0).coerceAtLeast(0))
            }
            "选集" -> p.switchEpisode(cursor + 1)
            "换源" -> options.getOrNull(cursor)?.let(p::switchSource)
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
                "弹幕" -> if (track != null) open("弹幕")
                "${p.speed}×" -> open("倍速")
                ads?.action -> {
                    if (ads.mark(p.engine.currentPosition)) {
                        p.selected = 0
                        p.engine.play()
                        p.visible = false
                    }
                }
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
        exitStarted = -1L
        val visible = p.visible
        if (!visible) { seeking = false; p.selected = 0 }
        p.reveal()
        val direction = if (key == K.KEYCODE_DPAD_LEFT || key == K.KEYCODE_DPAD_UP) -1 else 1
        when (key) {
            K.KEYCODE_DPAD_LEFT, K.KEYCODE_DPAD_RIGHT -> when {
                p.panel == "片头片尾" -> ranges.change(cursor,direction,p)
                p.panel == "弹幕" -> if (cursor==2 && track!=null) track.adjust(track.offset+direction*1000)
                p.panel == "弹幕设置" -> style.adjust(cursor,direction)
                p.panel == "广告管理" -> Unit
                items.isNotEmpty() -> cursor = (cursor + direction * 8).coerceIn(items.indices)
                !visible || seeking -> { seeking = true; p.seek(direction * 10000L) }
                else -> p.selected = (p.selected + direction).coerceIn(commands.indices)
            }
            K.KEYCODE_DPAD_UP, K.KEYCODE_DPAD_DOWN -> when {
                items.isNotEmpty() -> cursor = (cursor + direction).coerceIn(items.indices)
                else -> { seeking = direction < 0; p.selected = 0 }
            }
            else -> if (event.repeatCount == 0) when (key) {
                K.KEYCODE_MENU -> open("换源")
                K.KEYCODE_MEDIA_PLAY_PAUSE -> p.retryCurrent(scope,api)
                K.KEYCODE_MEDIA_PLAY -> if (p.error.isNotEmpty()) p.retryCurrent(scope,api) else p.engine.play()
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
            p.panel == "弹幕设置" -> { open("弹幕"); cursor = 1 }
            p.panel.isNotEmpty() -> { p.panel = ""; p.reveal() }
            p.stats -> p.stats = false
            else -> {
                val now = android.os.SystemClock.elapsedRealtime()
                if (exitStarted >= 0 && now - exitStarted <= 500L) close()
                else {
                    exitStarted = now
                    if (p.playing) p.visible = false
                }
            }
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
        val lifecycle = (context as LifecycleOwner).lifecycle
        while (true) {
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) p.tick()
            delay(400)
        }
    }
    LaunchedEffect(ads, ads?.feedback) {
        if (!ads?.feedback.isNullOrEmpty()) {
            delay(3000)
            ads.clearFeedback()
        }
    }
    LaunchedEffect(canMark) {
        if (p.panel.isEmpty()) p.selected = 0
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
        if (p.visible && p.panel.isEmpty()) PlaybackBar(p, commands, seeking, show)
        if (editingWords) {
            SettingEditor("屏蔽词 · 以逗号分隔",style["block"],false,{ editingWords = false }) {
                style.save("block",it.trim())
            }
        }
        val message = p.error
        val hint = ads?.feedback.orEmpty().ifEmpty { p.notice }
        if (p.loading && message.isEmpty() && p.panel.isEmpty() && !p.visible) {
            BufferIndicator(Modifier.align(Alignment.BottomStart).padding(start = 74.dp, bottom = 64.dp))
        }
        if (!p.loading && message.isEmpty() && hint.isNotEmpty() && p.panel.isEmpty()) {
            Label(hint, 21, modifier = Modifier.align(Alignment.BottomCenter)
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
        if (exitStarted >= 0) {
            Label("再按一次返回退出播放", 21, modifier = Modifier.align(Alignment.BottomCenter)
                .padding(bottom = if (p.visible) 320.dp else 100.dp)
                .background(Night.copy(.9f), RoundedCornerShape(20.dp)).padding(24.dp,12.dp))
        }
        if (p.panel == "弹幕设置" && cursor in items.indices) {
            Column(Modifier.align(Alignment.BottomCenter).padding(bottom = 48.dp)
                .background(Night.copy(.9f), RoundedCornerShape(20.dp)).padding(28.dp,14.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Label("${cursor+1} / ${items.size}    ${items[cursor]}", 26, Mint, true)
                val tip = when (style.key(cursor)) {
                    "block" -> "确认编辑"
                    "offset" -> "← → 调整 1 秒    确认归零"
                    else -> "← → 调整"
                }
                Label("↑ ↓ 切换项目    $tip    返回保存" + if (show) "" else "    弹幕已关闭", 20)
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
                    itemsIndexed(items) { i, item -> Control(item, i == cursor) }
                }
                if (p.panel=="片头片尾") {
                    Label("确认标记当前时间   ← → 微调 1 秒",21,Mint)
                    Label("同线路各集共用，片尾按剩余时间计",20,Muted)
                } else if (p.panel=="弹幕") Label(if (cursor == 2) "← 提前 1 秒   → 延后 1 秒   确认归零" else track?.label?.ifBlank { track.status }?.ifBlank { "↑ ↓ 选择    确认进入" } ?: "",21,Mint)
                else if (p.panel=="更多") Label(p.notice.ifBlank { "返回控制栏" },20,Muted)
                else Label(if (p.panel == "广告管理") "更改在下次加载时生效" else p.notice.ifBlank { "↑ ↓ 选择     ← → 翻页     返回关闭" }, 21, Mint)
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

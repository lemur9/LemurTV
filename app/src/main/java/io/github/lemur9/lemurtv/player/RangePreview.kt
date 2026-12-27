package io.github.lemur9.lemurtv.player

import android.view.TextureView
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.*
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.*
import androidx.media3.exoplayer.hls.*
import androidx.media3.exoplayer.hls.playlist.*
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.ParsingLoadable
import io.github.lemur9.lemurtv.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import android.os.SystemClock

// Reuse the actual, possibly ad-trimmed VOD timeline. Never seek the main player.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun previewSource(engine: Media3Engine): androidx.media3.exoplayer.source.MediaSource? {
    val item = engine.rangeItem() ?: return null
    val upstream = OkHttpDataSource.Factory(playbackClient).setUserAgent("LemurTV/1.0 Media3")
    val media = engine.cache.preloadFactory(item.mediaId, upstream) ?: upstream
    val list = engine.rangeManifest()?.mediaPlaylist
    if (list == null) {
        if (item.localConfiguration?.mimeType == MimeTypes.APPLICATION_M3U8) return null
        return DefaultMediaSourceFactory(media).createMediaSource(item)
    }
    if (!list.hasEndTag) return null
    val parser = ParsingLoadable.Parser<HlsPlaylist> { _, _ -> list }
    return HlsMediaSource.Factory(HlsDataSourceFactory { type ->
        when (type) {
            C.DATA_TYPE_MANIFEST -> ByteArrayDataSource(byteArrayOf(0))
            C.DATA_TYPE_MEDIA -> media.createDataSource()
            else -> upstream.createDataSource()
        }
    }).setPlaylistParserFactory(object : HlsPlaylistParserFactory {
        override fun createPlaylistParser() = parser
        override fun createPlaylistParser(master: HlsMultivariantPlaylist, previous: HlsMediaPlaylist?) = parser
    }).createMediaSource(item.buildUpon().setUri(list.baseUri).build())
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun RangePreview(engine: Media3Engine, time: Long, bounds: LongRange, scrubbing: Boolean, modifier: Modifier) {
    val context = LocalContext.current
    // The cache only lives as long as this preview. A frame is at most 225 KiB.
    val frames = remember(engine) { android.util.LruCache<Long, android.graphics.Bitmap>(16) }
    val texture = remember(engine) { TextureView(context) }
    var cached by remember(engine) { mutableStateOf<Long?>(null) }
    var ready by remember(engine) { mutableStateOf(false) }
    var failed by remember(engine) { mutableStateOf(false) }
    val player = remember(engine) {
        val buffers = DefaultLoadControl.Builder().setBufferDurationsMs(300, 900, 100, 100).build()
        ExoPlayer.Builder(context, DefaultRenderersFactory(context).setEnableDecoderFallback(true))
            .setLoadControl(buffers).build().apply {
                volume = 0f
                setSeekParameters(SeekParameters.EXACT)
                playWhenReady = false
                trackSelectionParameters = trackSelectionParameters.buildUpon()
                    .setMaxVideoSize(854, 480)
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
            }
    }
    DisposableEffect(player) {
        onDispose {
            player.clearVideoTextureView(texture)
            player.release()
            frames.evictAll()
        }
    }
    val requested by rememberUpdatedState(time)
    val moving by rememberUpdatedState(scrubbing)
    var shown by remember(engine) { mutableStateOf<Long?>(null) }
    LaunchedEffect(player) {
        var lastTarget = -1L
        var lastRequest = 0L
        var waiting = false
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                waiting = false
                ready = true
                failed = false
                shown = player.currentPosition
            }
            override fun onPlayerError(error: PlaybackException) {
                waiting = false
                failed = true
                android.util.Log.w("LemurRange", error.errorCodeName)
            }
        }
        player.addListener(listener)
        try {
            // Coalesce taps. While held, sample at most twice a second and give
            // slow reads time to finish. Releasing bypasses the sampling interval.
            snapshotFlow { requested to moving }.collectLatest { (at, held) ->
                if (frames.get(at) != null) {
                    cached = at
                    failed = false
                    return@collectLatest
                }
                if (held) {
                    val interval = if (waiting) 1300L else 500L
                    val elapsed = SystemClock.elapsedRealtime() - lastRequest
                    delay((interval - elapsed).coerceAtLeast(0L))
                } else {
                    delay(75)
                }
                cached = null
                if (at == lastTarget && !failed) return@collectLatest
                lastTarget = at
                lastRequest = SystemClock.elapsedRealtime()
                waiting = true
                failed = false
                if (player.playbackState == Player.STATE_IDLE) {
                    val source = previewSource(engine)
                    if (source == null) { waiting = false; failed = true; return@collectLatest }
                    player.setMediaSource(source, at)
                    player.prepare()
                } else {
                    player.seekTo(at)
                }
            }
        } finally { player.removeListener(listener) }
    }
    LaunchedEffect(shown, scrubbing, time, cached) {
        if (cached != null || scrubbing || shown != time || !ready || failed) return@LaunchedEffect
        delay(180)
        if (texture.isAvailable && player.currentPosition == time && frames.get(time) == null) {
            texture.getBitmap(320, 180)?.let { frames.put(time, it) }
        }
    }
    LaunchedEffect(time) {
        delay(6500)
        if (cached != time && (!ready || shown?.let { it !in bounds || kotlin.math.abs(it - time) > 500 } == true)) failed = true
    }
    Box(modifier.clip(RoundedCornerShape(12.dp)).background(Color(0xff152428))) {
        AndroidView(factory = { texture.also(player::setVideoTextureView) }, modifier = Modifier.fillMaxSize())
        val image = cached?.takeIf { it in bounds }?.let { frames.get(it) }
        if (image != null) Image(image.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
        val visible = image != null || (!failed && ready && shown?.let { it in bounds } == true)
        if (!visible) Box(Modifier.fillMaxSize().background(Color(0xff152428)), contentAlignment = Alignment.Center) {
            if (failed) Label("预览暂不可用", 18, Muted) else BufferIndicator(Modifier.size(26.dp))
        }
        Label(if (visible) clock(cached ?: shown ?: time) else clock(time), 17, modifier = Modifier.align(Alignment.BottomEnd)
            .padding(8.dp).background(Color.Black.copy(.75f), RoundedCornerShape(4.dp)).padding(8.dp, 2.dp))
    }
}

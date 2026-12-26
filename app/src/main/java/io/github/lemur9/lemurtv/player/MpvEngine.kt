package io.github.lemur9.lemurtv.player

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.SurfaceHolder
import android.view.SurfaceView
import dev.jdtech.mpv.MPVLib
import okhttp3.HttpUrl
import java.io.File
import java.security.KeyStore
import java.util.concurrent.Executors

internal class MpvEngine(context: Context, private val events: VideoEngine.Events) :
    VideoEngine, SurfaceHolder.Callback, MPVLib.EventObserver {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val audio = app.getSystemService(AudioManager::class.java)
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
        .setOnAudioFocusChangeListener { if (it < 0 && !closed) pause() }.build()
    private var mpv: MPVLib? = null
    private var surface: SurfaceHolder? = null
    private var closed = false
    private var loaded = false
    private var ready = false
    private var pending: (() -> Unit)? = null
    private var wanted = false
    private var startMs = 0L
    private var rate = 1f
    @Volatile private var serial = 0
    override val name = "MPV"
    override var ended = false
        private set
    override val playWhenReady get() = wanted
    override val seekable get() = ready && mpv?.getPropertyBoolean("seekable") != false
    private fun millis(key: String) = mpv?.getPropertyDouble(key)?.times(1000)?.toLong()
    override val currentPosition get() = if (ready) millis("time-pos") ?: startMs else startMs
    override val duration get() = millis("duration") ?: 0L
    override val bufferedPosition get() = currentPosition + (millis("demuxer-cache-duration") ?: 0L)
    override val diagnostics get() = listOf(
        "视频  ${prop("video-format")}   ${prop("width")} × ${prop("height")}",
        "音频  ${prop("audio-codec-name")}    解码  ${prop("hwdec-current")}",
        "丢帧  ${prop("frame-drop-count")}"
    )
    private fun prop(key: String) = mpv?.getPropertyString(key) ?: "—"

    override fun view(context: Context) = SurfaceView(context).also { it.holder.addCallback(this) }

    override fun surfaceCreated(holder: SurfaceHolder) {
        if (closed) return
        surface = holder
        if (mpv != null) {
            mpv?.attachSurface(holder.surface)
            mpv?.setPropertyString("vo", "mediacodec_embed")
            mpv?.setPropertyString("vid", "auto")
            return
        }
        worker.execute {
            val certs = runCatching { caBundle(app) }.getOrNull()
            main.post {
                if (closed || surface !== holder || mpv != null) return@post
                if (certs == null) return@post events.failed("无法加载系统证书")
                try {
                    val lib = checkNotNull(MPVLib.create(app))
                    mpv = lib
                    fun option(key: String, value: String) {
                        check(lib.setOptionString(key, value) >= 0) { key }
                    }
                    option("config", "no")
                    option("msg-level", "all=no")
                    option("idle", "yes")
                    option("vo", "mediacodec_embed")
                    option("hwdec", "mediacodec")
                    option("ao", "audiotrack,opensles")
                    option("tls-verify", "yes")
                    option("tls-ca-file", certs.absolutePath)
                    option("demuxer-lavf-o", "protocol_whitelist=[https,tls,tcp,crypto,data]")
                    option("network-timeout", "16")
                    option("demuxer-max-bytes", "32MiB")
                    option("keep-open", "yes")
                    option("user-agent", "LemurTV/0.1 MPV")
                    lib.init()
                    lib.addObserver(this)
                    lib.attachSurface(holder.surface)
                    updateSurfaceSize(holder.surfaceFrame.width(), holder.surfaceFrame.height())
                    pending?.invoke()
                    pending = null
                } catch (e: Exception) {
                    events.failed("MPV 初始化失败 " + if (e is IllegalStateException) e.message.orEmpty() else "")
                } catch (_: LinkageError) {
                    events.failed("设备缺少 MPV 原生库")
                }
            }
        }
    }
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        updateSurfaceSize(width, height)
    }
    private fun updateSurfaceSize(width: Int, height: Int) {
        mpv?.setPropertyString("android-surface-size", "${width}x$height")
    }
    override fun surfaceDestroyed(holder: SurfaceHolder) {
        if (surface !== holder) return
        surface = null
        mpv?.setPropertyString("vid", "no")
        mpv?.setPropertyString("vo", "null")
        mpv?.detachSurface()
    }

    override fun load(url: HttpUrl, start: Long, autoplay: Boolean, speed: Float) {
        serial++
        loaded = false
        ready = false
        ended = false
        startMs = start
        rate = speed
        wanted = autoplay
        val open = {
            val lib = checkNotNull(mpv)
            lib.setPropertyBoolean("pause", !wanted)
            lib.setPropertyDouble("speed", rate.toDouble())
            lib.command(arrayOf("loadfile", url.toString(), "replace", "-1", "start=${startMs / 1000.0}"))
        }
        if (mpv == null) pending = open else open()
    }

    override fun event(eventId: Int) {
        val generation = serial
        main.post {
            if (closed || generation != serial) return@post
            when (eventId) {
                MPVLib.MpvEvent.MPV_EVENT_FILE_LOADED -> loaded = true
                MPVLib.MpvEvent.MPV_EVENT_PLAYBACK_RESTART -> if (loaded && !ready) {
                    ready = true
                    if (wanted) play()
                    events.firstFrame()
                    poll()
                }
            }
        }
    }
    override fun eventEndFile(reason: Int, error: Int) {
        val generation = serial
        main.post {
            if (!closed && generation == serial && reason == MPVLib.MpvEndFileReason.MPV_END_FILE_REASON_ERROR) {
                events.failed("MPV $error")
            }
        }
    }
    override fun poll() {
        val lib = mpv ?: return
        if (!ready || ended) return
        if (lib.getPropertyBoolean("eof-reached") == true) {
            ended = true
            wanted = false
            events.playingChanged(false)
            events.finished()
            return
        }
        val stalled = lib.getPropertyBoolean("paused-for-cache") == true || lib.getPropertyBoolean("seeking") == true
        events.buffering(stalled)
        events.playingChanged(wanted && !stalled)
    }
    override fun play() {
        wanted = audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        mpv?.setPropertyBoolean("pause", !wanted)
    }
    override fun pause() {
        wanted = false
        mpv?.setPropertyBoolean("pause", true)
        events.playingChanged(false)
    }
    override fun seekTo(ms: Long) {
        ended = false
        mpv?.command(arrayOf("seek", (ms / 1000.0).toString(), "absolute+exact"))
    }
    override fun setPlaybackSpeed(speed: Float) {
        rate = speed
        mpv?.setPropertyDouble("speed", speed.toDouble())
    }
    override fun release() {
        closed = true
        surface?.removeCallback(this)
        surface = null
        pending = null
        audio.abandonAudioFocusRequest(focus)
        mpv?.let { lib ->
            lib.removeObserver(this)
            lib.setPropertyBoolean("pause", true)
            lib.command(arrayOf("stop"))
            lib.setPropertyString("vo", "null")
            lib.detachSurface()
            worker.execute { lib.destroy() }
        }
        mpv = null
    }
    companion object {
        private val worker = Executors.newSingleThreadExecutor()
        private var cached: File? = null
        private fun caBundle(context: Context): File {
            cached?.takeIf { it.exists() }?.let { return it }
            val store = KeyStore.getInstance("AndroidCAStore").apply { load(null) }
            val file = File(context.cacheDir, "mpv-roots.pem")
            file.bufferedWriter().use { writer ->
                for (alias in store.aliases()) {
                    if (!alias.startsWith("system:")) continue
                    val cert = store.getCertificate(alias) ?: continue
                    writer.appendLine("-----BEGIN CERTIFICATE-----")
                    writer.append(Base64.encodeToString(cert.encoded, Base64.DEFAULT))
                    writer.appendLine("-----END CERTIFICATE-----")
                }
            }
            check(file.length() > 0)
            cached = file
            return file
        }
    }
}

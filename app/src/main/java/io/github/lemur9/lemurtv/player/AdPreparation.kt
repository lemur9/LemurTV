package io.github.lemur9.lemurtv.player

import android.content.Context
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.*
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** One short-lived, single-use result scoped to a detail screen. No playback or account cookies. */
internal class AdPreparation(private val scope: CoroutineScope) {
    private val client = mediaClient().build()
    private data class Scan(
        val target: HttpUrl, val rules: List<AdPattern>, val started: Long,
        val result: Deferred<Pair<EditedPlaylist, AdIndex>>
    )
    private var pending: Scan? = null

    fun warm(context: Context, raw: String?) {
        pending?.result?.cancel()
        pending = null
        val url = raw?.toHttpUrlOrNull()?.takeIf { it.isHttps && isPlaylist(it) } ?: return
        val prefs = context.getSharedPreferences("hls-ads", 0)
        if (!prefs.getBoolean("enabled", true)) return
        val rules = prefs.getStringSet("marks", null).orEmpty().sorted().mapNotNull(AdPattern::parse)
        if (rules.isEmpty()) return
        val target = mediaTarget(url)
        pending = Scan(target, rules, SystemClock.elapsedRealtime(), scope.async {
            val playlist = EditedPlaylist()
            val index = playlist.prepare(client, target, rules, 10_000L) { client.downloadHash(it) }
            playlist to index
        })
    }

    suspend fun take(target: HttpUrl, rules: List<AdPattern>, destination: EditedPlaylist): AdIndex {
        val start = SystemClock.elapsedRealtime()
        val scan = pending
        pending = null
        if (scan != null && target == scan.target && rules == scan.rules &&
            start - scan.started < 45_000L && !scan.result.isCancelled) {
            val ready = try {
                withTimeoutOrNull(1200L) { scan.result.await() }
            } finally {
                scan.result.cancel()
            }
            Log.i("LemurAds", "warm waitMs=${SystemClock.elapsedRealtime()-start} ready=${ready!=null}")
            if (ready == null) return AdIndex()
            destination.adopt(ready.first)
            return ready.second
        }
        scan?.result?.cancel()
        val result = destination.prepare(client, target, rules, 1800L) { client.downloadHash(it) }
        Log.i("LemurAds", "cold waitMs=${SystemClock.elapsedRealtime()-start}")
        return result
    }
}

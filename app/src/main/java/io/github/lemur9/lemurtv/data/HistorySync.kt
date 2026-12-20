package io.github.lemur9.lemurtv.data

import android.content.Context
import androidx.compose.runtime.*
import io.github.lemur9.lemurtv.Film
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.security.MessageDigest

internal class HistorySync(
    context: Context, account: String, private val api: MoonApi, private val scope: CoroutineScope,
    private val publish: (List<Film>, Boolean) -> Unit
) {
    private val bucket = MessageDigest.getInstance("SHA-256").digest(account.toByteArray())
        .joinToString("") { "%02x".format(it) }
    private val pending = context.getSharedPreferences("progress-$bucket", 0)
    private val home = HomeRepository(api)
    private val lock = Mutex()
    private var writer: Job? = null
    private var closed = false
    var status by mutableStateOf("")
        private set

    fun save(source: Source, episode: Int, position: Long, duration: Long) {
        if (closed || duration <= 0 || position < 1000) return
        val film = source.film
        val title = film.name.withoutYear(film.year())
        val record = JSONObject()
            .put("title", title).put("year", film.year()).put("cover", film.poster)
            .put("source_name", source.name).put("search_title", film.searchTitle.withoutYear(film.year()))
            .put("index", episode).put("total_episodes", source.episodes.size)
            .put("play_time", position.coerceAtMost(duration) / 1000).put("total_time", duration / 1000)
            .put("save_time", System.currentTimeMillis()).put("origin", "vod")
        pending.edit().putString(source.key, record.toString()).apply()
        publish(home.parseRecords(JSONObject().put(source.key, record)), false)
        status = "同步中"
        flush()
    }

    private fun flush() {
        if (writer?.isActive == true || closed) return
        writer = scope.launch {
            lock.withLock {
                try {
                    while (!closed) {
                        val (key, raw) = pending.all.entries.firstOrNull() ?: break
                        api.saveRecord(key, JSONObject(raw as String))
                        if (pending.getString(key, null) == raw) pending.edit().remove(key).apply()
                    }
                    status = "已同步"
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    status = "本地已保存 · 待同步"
                }
            }
        }
    }

    fun hasPending() = pending.all.isNotEmpty()

    fun refresh() {
        if (closed || lock.isLocked) return
        scope.launch {
            lock.withLock {
                try {
                    val records = api.get("playrecords")
                    if (closed) return@launch
                    for ((key, raw) in pending.all) {
                        val local = JSONObject(raw as String)
                        val remote = records.optJSONObject(key)
                        if (remote != null && remote.optLong("save_time") >= local.optLong("save_time")) {
                            pending.edit().remove(key).apply()
                        } else records.put(key, local)
                    }
                    publish(home.parseRecords(records), true)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    return@launch
                }
            }
            if (pending.all.isNotEmpty()) flush()
        }
    }

    fun close() {
        closed = true
        writer?.cancel()
    }
}

package io.github.lemur9.lemurtv.data

import android.content.SharedPreferences
import androidx.compose.runtime.mutableStateMapOf
import io.github.lemur9.lemurtv.Film
import org.json.JSONObject

internal const val EPISODES = "lemur_episodes"

internal const val WATCHED_MS = 30_000L

internal data class EpisodePoint(val time: Long, val duration: Long, val saved: Long, val credits: Boolean = false) {
    val finished get() = time > 0 && duration > 0 && (credits || time >= duration - duration / 20)
    val watched get() = time >= WATCHED_MS || finished
}

// The ordinary play record remains usable by other clients. Zero time is a dated deletion.
internal fun JSONObject.episodePoints(): Map<Int, EpisodePoint> = buildMap {
    val ledger = optJSONObject(EPISODES)
    if (ledger != null) for (id in ledger.keys()) {
        val number = id.toIntOrNull()?.takeIf { it > 0 } ?: continue
        val item = ledger.optJSONObject(id) ?: continue
        val saved = item.optLong("saved")
        if (saved > 0) put(number, EpisodePoint(item.optLong("time").coerceAtLeast(0),
            item.optLong("duration").coerceAtLeast(0), saved, item.optBoolean("credits")))
    }
    val number = optInt("index")
    val saved = optLong("save_time")
    if (number > 0 && optLong("play_time") > 0 && saved > (get(number)?.saved ?: -1L)) {
        put(number, EpisodePoint(optLong("play_time") * 1000, optLong("total_time") * 1000, saved))
    }
}

internal fun Map<Int, EpisodePoint>.encodePoints() = JSONObject().also { out ->
    for ((number, point) in this) out.put(number.toString(), JSONObject().put("time", point.time)
        .put("duration", point.duration).put("saved", point.saved).put("credits", point.credits))
}

internal fun JSONObject.withPoints(points: Map<Int, EpisodePoint>): JSONObject {
    put(EPISODES, points.encodePoints())
    val latest = points.entries.filter { it.value.time > 0 && it.key <= optInt("total_episodes", 1) }
        .maxByOrNull { it.value.saved } ?: return put("_removed", true).put("save_time", System.currentTimeMillis())
    return put("index", latest.key).put("play_time", latest.value.time / 1000)
        .put("total_time", latest.value.duration / 1000).put("save_time", latest.value.saved)
}

internal class EpisodeProgress(private val prefs: SharedPreferences, slot: String) {
    private val key = "episodes:$slot"
    private val points = mutableStateMapOf<Int, EpisodePoint>()

    init {
        val json = runCatching { JSONObject(prefs.getString(key, "{}") ?: "{}") }.getOrDefault(JSONObject())
        points.putAll(JSONObject().put(EPISODES, json).episodePoints())
    }

    fun watched(number: Int) = points[number]?.watched == true
    fun finished(number: Int) = points[number]?.finished == true
    fun resume(number: Int) = points[number]?.takeUnless { it.finished }?.time ?: 0L
    fun snapshot() = points.toMap()
    fun latest() = points.entries.filter { it.value.time > 0 }.maxByOrNull { it.value.saved }?.key

    fun merge(records: List<Film>) {
        var changed = false
        fun accept(number: Int, point: EpisodePoint) {
            if ((points[number]?.saved ?: -1L) >= point.saved) return
            points[number] = point
            changed = true
        }
        for (record in records) {
            record.episodePoints.forEach { (number, point) -> accept(number, point) }
            if (record.positionMs >= 1000) accept(record.episode ?: 1,
                EpisodePoint(record.positionMs, record.durationMs, record.savedAt))
        }
        if (changed) persist()
    }

    fun save(number: Int, time: Long, duration: Long, savedAt: Long = System.currentTimeMillis(), credits: Boolean = false) {
        if (number < 1 || duration <= 0 || time <= 1000) return
        points[number] = EpisodePoint(time.coerceAtMost(duration), duration, savedAt, credits)
        persist()
    }

    private fun persist() {
        prefs.edit().putString(key, points.encodePoints().toString()).apply()
    }
}

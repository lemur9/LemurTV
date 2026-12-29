package io.github.lemur9.lemurtv.data

import io.github.lemur9.lemurtv.diagnostic
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

private const val EXTENSION = "lemurtv/tmdb"

// Each authenticated client owns its own capability result. Ordinary sites still
// provide search, details, credits and episodes without this optional route.
internal class SiteTmdb(private val api: MoonApi) {
    private val lock = Mutex()
    private var retryAfter = 0L
    var extended by mutableStateOf(false)
        private set

    suspend fun detect(): Boolean = lock.withLock {
        if (extended || android.os.SystemClock.elapsedRealtime() < retryAfter) return@withLock extended
        extended = try {
            withTimeoutOrNull(4000) {
                api.get(EXTENSION, mapOf("action" to "capabilities")).optInt("version") >= 1
            } == true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        retryAfter = android.os.SystemClock.elapsedRealtime() + 60_000
        extended
    }

    suspend fun request(path: String, params: Map<String, String>): JSONObject {
        if (path == "search/multi") return api.get("tmdb/search", mapOf("query" to params.getValue("query")))
        val match = Regex("(movie|tv)/(popular|top_rated|[1-9][0-9]*)(?:/(credits|recommendations|similar|external_ids|season/([0-9]+)))?")
            .matchEntire(path) ?: throw ApiFailure("登录站点不支持此资料")
        val (type, id, extra, season) = match.destructured
        val args = mapOf("type" to type, "id" to id)
        val chart = id == "popular" || id == "top_rated"
        if (season.isNotEmpty()) return api.get("tmdb/episodes", mapOf("id" to id, "season" to season))
        if (extra == "credits") return api.get("tmdb/credits", args)
        if (!chart && extra.isEmpty() && ("append_to_response" !in params || !detect())) {
            return api.get("tmdb/detail", args)
        }
        if (!detect()) throw ApiFailure("登录站点未提供 TMDB 扩展")
        val action = if (chart) id else extra.ifEmpty { "detail" }
        val query = if (chart) mapOf("type" to type, "page" to params.getValue("page")) else args
        val data = api.get(EXTENSION, query + ("action" to action))
        if (action == "detail") {
            diagnostic { android.util.Log.d("LemurMeta", "site detail imdb=${data.optJSONObject("external_ids")?.optString("imdb_id")?.startsWith("tt") == true}") }
        }
        return data
    }
}

package io.github.lemur9.lemurtv.data

import android.content.Context
import io.github.lemur9.lemurtv.*
import org.json.JSONArray
import org.json.JSONObject

/** Only recommendation cards. History, cookies and playback URLs never enter this cache. */
internal class HomeCache(context: Context) {
    private val store = SessionStore(context, "home-cards")
    private fun identity(scope: String) = JSONArray(listOf(scope, Services["dataRoute"], Services["douban"],
        Services["imageRoute"], Services["image"], Services["direct"], Services["cdn"], Services["referer"])).toString()

    fun read(scope: String): Map<String,List<Film>> = runCatching {
        val saved = store.read() ?: return emptyMap()
        if (saved.account != identity(scope)) return emptyMap()
        val data = JSONObject(saved.cookie)
        if (System.currentTimeMillis() - data.getLong("at") !in 0L..86400000L) return emptyMap()
        val rows = data.getJSONObject("rows")
        rows.keys().asSequence().associateWith { name ->
            val list = rows.getJSONArray(name)
            List(list.length()) { i ->
                val f = list.getJSONObject(i)
                Film(0, f.getString("name"), f.optString("rating"), f.optString("info"), f.optString("intro"),
                    id = f.getString("id"), poster = f.optString("poster"))
            }
        }
    }.getOrDefault(emptyMap())

    fun save(scope: String, rows: Map<String,List<Film>>) {
        val output = JSONObject()
        rows.forEach { (name, films) ->
            if (name != "继续观看" && films.isNotEmpty()) output.put(name, JSONArray(films.take(15).map { f ->
                JSONObject().put("id", f.id).put("name", f.name).put("info", f.info)
                    .put("rating", f.rating).put("intro", f.intro).put("poster", f.poster)
            }))
        }
        val data = JSONObject().put("at", System.currentTimeMillis()).put("rows", output)
        store.save(Session("recommendations", data.toString(), identity(scope)))
    }

    fun clear() { store.clear() }
}

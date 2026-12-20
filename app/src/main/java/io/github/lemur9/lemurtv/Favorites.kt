package io.github.lemur9.lemurtv

import android.content.SharedPreferences
import org.json.JSONObject

internal fun saveCard(prefs: SharedPreferences, item: Film, saved: Boolean) {
    val key = "card:${item.id}"
    if (!saved) {
        prefs.edit().remove(key).apply()
        return
    }
    val card = JSONObject().put("id", item.id).put("title", item.name)
        .put("info", item.info).put("rating", item.rating).put("poster", item.poster)
        .put("query", item.searchTitle).put("intro", item.intro.take(2000))
    prefs.edit().putString(key, card.toString()).apply()
}

internal fun savedCards(prefs: SharedPreferences, ids: Set<String>): List<Film> = ids.mapNotNull { id ->
    val raw = prefs.getString("card:$id", null) ?: return@mapNotNull null
    val obj = JSONObject(raw)
    Film(0, obj.getString("title"), obj.optString("rating"), obj.optString("info"),
        obj.optString("intro"), id = id, poster = obj.optString("poster"), searchTitle = obj.getString("query"))
}

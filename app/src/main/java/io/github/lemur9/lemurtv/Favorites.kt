package io.github.lemur9.lemurtv

import android.content.SharedPreferences
import org.json.JSONObject

// Local snapshots from versions predating cloud favorites.
internal fun savedCards(prefs: SharedPreferences, ids: Set<String>): List<Film> = ids.mapNotNull { id ->
    val raw = prefs.getString("card:$id", null) ?: return@mapNotNull null
    val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return@mapNotNull null
    Film(0, obj.getString("title"), obj.optString("rating"), obj.optString("info"),
        obj.optString("intro"), id = id, poster = obj.optString("poster"), searchTitle = obj.optString("query", obj.optString("title")))
}

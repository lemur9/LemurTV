package io.github.lemur9.lemurtv

import android.content.SharedPreferences
import io.github.lemur9.lemurtv.data.Source

/** Different entry cards for one title share a slot in the account's browse preferences. */
internal class SourceChoice(
    private val prefs: SharedPreferences,
    private val film: Film,
    private val history: Film?
) {
    private val slot = prefs.getString("choiceSlot:${film.id}", null)
        ?: history?.let { prefs.getString("choiceSlot:${it.id}", null) }
        ?: film.id
    val progress = io.github.lemur9.lemurtv.data.EpisodeProgress(prefs, slot)
    private val key = "choice:$slot"
    val selected get() = prefs.getString(key, null)
    val episode get() = prefs.getInt("episode:$key", 1)

    fun save(source: Source, number: Int) {
        prefs.edit().apply {
            putString("choiceSlot:${film.id}", slot)
            if (history != null && history.id.startsWith("record:")) putString("choiceSlot:${history.id}", slot)
            putString("choiceSlot:record:${source.key}", slot)
            putString("choiceSlot:favorite:${source.key}", slot)
            putString("choiceSlot:search:${source.group}", slot)
            if (source.douban.isNotBlank()) putString("choiceSlot:douban:${source.douban}", slot)
            putString(key, source.key)
            putInt("episode:$key", number)
        }.apply()
    }
}

package io.github.lemur9.lemurtv

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal object Diagnostics {
    var enabled by mutableStateOf(false)
        private set

    private fun prefs(context: Context) = context.getSharedPreferences("diagnostics", Context.MODE_PRIVATE)

    fun load(context: Context) {
        enabled = prefs(context).getBoolean("enabled", false)
    }

    fun toggle(context: Context) {
        enabled = !enabled
        prefs(context).edit().putBoolean("enabled", enabled).apply()
        diagnostic { android.util.Log.i("LemurSettings", "Diagnostics enabled") }
    }
}

internal inline fun diagnostic(write: () -> Unit) {
    if (Diagnostics.enabled) write()
}

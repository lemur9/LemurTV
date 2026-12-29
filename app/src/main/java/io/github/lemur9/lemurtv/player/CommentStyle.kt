package io.github.lemur9.lemurtv.player

import android.content.SharedPreferences
import androidx.compose.runtime.mutableStateMapOf
import io.github.lemur9.lemurtv.Services

private data class Option(val key: String, val title: String, val choices: List<String>, val default: String)

internal fun secondsLabel(ms: Int): String {
    val seconds = java.math.BigDecimal.valueOf(kotlin.math.abs(ms.toLong()), 3).stripTrailingZeros().toPlainString()
    return when {
        ms < 0 -> "提前 $seconds 秒"
        ms > 0 -> "延后 $seconds 秒"
        else -> "0 秒"
    }
}

internal class CommentStyle(private val prefs: SharedPreferences) {
    private val options = listOf(
        Option("size","字号",(16..48).map { "$it" },"26"),
        Option("alpha","不透明度",(10..100 step 5).map { "$it" },"90"),
        Option("travel","滚动时长",(4..20).map { "$it" },"8"),
        Option("area","显示区域",listOf("上三分之一","上半屏","上四分之三","全屏"),"全屏"),
        Option("density","弹幕密度",listOf("稀疏","标准","密集"),"标准"),
        Option("overlap","防止重叠",listOf("关闭","开启"),"开启"),
        Option("offset","全局偏移",emptyList(),"0"),
    )
    private val values = mutableStateMapOf<String,String>().apply {
        for (o in options) {
            val saved = prefs.getString("style."+o.key, null) ?: Services[o.key]
            put(o.key, saved.ifBlank { o.default })
        }
    }
    operator fun get(key: String) = values.getValue(key)
    val keys = options.map { it.key }
    private val pending = mutableSetOf<String>()
    fun flush() {
        if (pending.isEmpty()) return
        val editor = prefs.edit()
        pending.forEach { editor.putString("style.$it", this[it]) }
        editor.apply()
        pending.clear()
    }
    private fun option(key: String) = options.first { it.key == key }
    fun title(key: String) = option(key).title
    fun choices(key: String) = option(key).choices
    fun label(key: String): String {
        val raw = this[key]
        return when (key) {
            "alpha" -> "$raw%"
            "travel" -> "$raw 秒"
            "offset" -> secondsLabel(raw.toInt())
            else -> raw
        }
    }
    fun adjust(key: String, direction: Int) {
        val o = option(key)
        val current = this[key]
        val next = when (key) {
            "offset" -> (current.toInt()+direction*1000).coerceIn(-86400000,86400000).toString()
            "alpha" -> (current.toInt()+direction*5).coerceIn(10,100).toString()
            else -> o.choices[(o.choices.indexOf(current)+direction).coerceIn(o.choices.indices)]
        }
        if (next != current) {
            values[key] = next
            pending.add(key)
        }
    }
}

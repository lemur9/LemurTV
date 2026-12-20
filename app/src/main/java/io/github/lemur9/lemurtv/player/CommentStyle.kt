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
        else -> "同步 0 秒"
    }
}

internal class CommentStyle(private val prefs: SharedPreferences) {
    private val options = listOf(
        Option("size","字号",(16..48).map { "$it" },"26"),
        Option("alpha","不透明度",(10..100 step 5).map { "$it" },"90"),
        Option("travel","横穿时间",(4..20).map { "$it" },"8"),
        Option("area","区域",listOf("上三分之一","上半屏","上四分之三","全屏"),"全屏"),
        Option("lanes","最大行数",(1..10).map { "$it" },"5"),
        Option("density","密度",listOf("稀疏","标准","密集"),"标准"),
        Option("overlap","防重叠",listOf("关闭","开启"),"开启"),
        Option("offset","全局偏移",emptyList(),"0"),
        Option("mode","匹配方式",listOf("自动","手动"),"自动"),
        Option("block","屏蔽词",emptyList(),"")
    )
    private val values = mutableStateMapOf<String,String>().apply {
        for (o in options) {
            val saved = prefs.getString("style."+o.key, null) ?: Services[o.key]
            put(o.key, saved.ifBlank { o.default })
        }
    }
    operator fun get(key: String) = values.getValue(key)
    fun save(key: String, value: String) {
        values[key] = value
        prefs.edit().putString("style.$key",value).apply()
    }
    fun key(row: Int) = options[row].key
    fun menu() = options.map {
        val raw = this[it.key]
        val label = when (it.key) {
            "alpha" -> "$raw%"
            "travel" -> "$raw 秒"
            "offset" -> secondsLabel(raw.toInt())
            "block" -> raw.ifBlank { "未设置" }
            else -> raw
        }
        "${it.title}     $label"
    }
    fun adjust(row: Int, direction: Int) {
        val o = options[row]
        val current = this[o.key]
        val next = when (o.key) {
            "block" -> return
            "offset" -> (current.toInt()+direction*1000).coerceIn(-86400000,86400000).toString()
            "alpha" -> (current.toInt()+direction*5).coerceIn(10,100).toString()
            else -> o.choices[(o.choices.indexOf(current)+direction).coerceIn(o.choices.indices)]
        }
        save(o.key,next)
    }
}

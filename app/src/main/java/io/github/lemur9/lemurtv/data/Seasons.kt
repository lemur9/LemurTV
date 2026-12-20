package io.github.lemur9.lemurtv.data

private val seasonSuffix = Regex("""(?:第\s*([一二三四五六七八九十两\d]+)\s*季|(?:season\s*|s)(\d{1,2}))\s*$""", RegexOption.IGNORE_CASE)

internal fun seasonTitle(raw:String):Pair<String,Int?> {
    val match=seasonSuffix.find(raw) ?: return raw to null
    val text=match.groupValues[1].ifEmpty { match.groupValues[2] }.replace('两','二')
    fun digit(s:String)="零一二三四五六七八九".indexOf(s).takeIf { it>=0 }
    val n=text.toIntOrNull() ?: if ('十' in text) {
        val tens=text.substringBefore("十").ifEmpty { "一" }
        val ones=text.substringAfter("十").ifEmpty { "零" }
        (digit(tens) ?: return raw to null)*10+(digit(ones) ?: return raw to null)
    } else digit(text)
    if (n==null || n !in 1..99) return raw to null
    return raw.take(match.range.first).trim() to n
}

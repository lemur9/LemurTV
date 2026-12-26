package io.github.lemur9.lemurtv.player

import okhttp3.HttpUrl
import java.security.MessageDigest

internal data class AdGroup(val start: Long, val end: Long, val lastStart: Long,
                            val first: HttpUrl, val last: HttpUrl, val priority: Boolean)

internal class AdPlaylist private constructor(
    private val header: String, private val blocks: List<String>,
    val groups: List<AdGroup>, val id: String
) {
    fun render(drop: Set<Int>) = header + blocks.filterIndexed { i, _ -> i !in drop }
        .joinToString("") + "#EXT-X-ENDLIST\n"

    fun valid(drop: Set<Int>): Boolean = drop.all { i ->
        i in 1 until groups.lastIndex && groups[i].end - groups[i].start in 3000..60000
    } && drop.sumOf { groups[it].end - groups[it].start } <= groups.last().end / 10

    companion object {
        private const val boundary = "#EXT-X-DISCONTINUITY"
        private val allowed = setOf("#EXTM3U", "#EXT-X-PLAYLIST-TYPE", "#EXT-X-VERSION",
            "#EXT-X-MEDIA-SEQUENCE", "#EXT-X-TARGETDURATION", boundary, "#EXTINF", "#EXT-X-ENDLIST")

        // Reject anything whose keys, byte offsets, side tracks or timeline tags would need rewriting.
        fun read(base: HttpUrl, text: String): AdPlaylist? {
            if (!text.contains(boundary) || !text.trimEnd().endsWith("#EXT-X-ENDLIST")) return null
            val header = StringBuilder()
            val blocks = mutableListOf<String>()
            val groups = mutableListOf<AdGroup>()
            val part = StringBuilder()
            var start = 0L
            var time = 0L
            var lastStart = 0L
            var duration = 0L
            var first: HttpUrl? = null
            var last: HttpUrl? = null
            val lengths = mutableListOf<Long>()
            fun finish() {
                // Even slices followed by a short tail only affect probe order, never authorize a cut.
                val priority = lengths.size >= 4 && lengths.last() < lengths.first() &&
                    lengths.dropLast(1).all { it == lengths.first() }
                lengths.clear()
                groups.add(AdGroup(start, time, lastStart, requireNotNull(first), requireNotNull(last), priority))
                blocks.add(part.toString())
                part.clear()
                first = null
                start = time
            }
            for (line in text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }) {
                val tag = line.substringBefore(':')
                if (line.startsWith('#') && tag !in allowed) return null
                when (tag) {
                    boundary -> {
                        if (duration != 0L) return null
                        if (first != null) finish()
                        if (part.isNotEmpty()) return null
                    }
                    "#EXTINF" -> {
                        if (duration != 0L) return null
                        val sec = line.substringAfter(':').substringBefore(',').toDoubleOrNull() ?: return null
                        if (sec !in 0.001..120.0) return null
                        duration = kotlin.math.round(sec * 1000).toLong()
                    }
                    "#EXT-X-ENDLIST" -> {
                        if (first == null || duration != 0L) return null
                        finish()
                        break
                    }
                    else -> {
                        if (line.startsWith('#')) {
                            if (time != 0L || part.isNotEmpty()) return null
                            header.appendLine(line)
                            continue
                        }
                        if (duration == 0L) return null
                        val uri = base.resolve(line) ?: return null
                        if (!uri.isHttps || uri.username.isNotEmpty() || uri.password.isNotEmpty()) return null
                        if (first == null) first = uri
                        last = uri
                        lastStart = time
                        lengths.add(duration)
                        time += duration
                        duration = 0
                    }
                }
                part.appendLine(line)
            }
            if (groups.size !in 3..1500 || time < 90000) return null
            val hash = MessageDigest.getInstance("SHA-256").digest("v1|$base|$text".toByteArray())
            return AdPlaylist(header.toString(), blocks, groups, android.util.Base64.encodeToString(hash, 11))
        }
    }
}

// UI and seek cache use the shortened timeline. Cloud records always use original timestamps.
internal class AdTimes(groups: List<AdGroup> = emptyList()) {
    private val cuts = groups.sortedBy { it.start }
    fun original(ms: Long): Long {
        var value = ms
        for (cut in cuts) if (value >= cut.start) value += cut.end - cut.start
        return value
    }
    fun playback(ms: Long): Long {
        var value = ms
        for (cut in cuts) value -= (ms - cut.start).coerceIn(0L, cut.end - cut.start)
        return value
    }
}

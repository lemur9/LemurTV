package io.github.lemur9.lemurtv.player

import okhttp3.HttpUrl
import java.security.MessageDigest

internal enum class AdPolicy { OFF, TIMESTAMPS, REPEATED_SEGMENTS, IKUN }

internal fun adPolicy(key: String, name: String): AdPolicy {
    val id = key.substringBefore('+')
    return when (id) {
        "ikunzy.com" -> AdPolicy.IKUN
        "www.moduzy.net", "caiji.moduapi.cc", "360zy.com", "www.maoyanzy.com" -> AdPolicy.REPEATED_SEGMENTS
        "ffzyapi.com", "rycj", "dyttzy" -> AdPolicy.TIMESTAMPS
        else -> if (name.contains("如意") || name.contains("电影天堂")) AdPolicy.TIMESTAMPS else AdPolicy.OFF
    }
}

internal data class AdGroup(val start: Long, val end: Long, val lastStart: Long,
                            val first: HttpUrl, val last: HttpUrl, val priority: Boolean)

internal class AdPlaylist private constructor(
    private val header: String, private val blocks: List<String>,
    val groups: List<AdGroup>, val id: String, private val policy: AdPolicy
) {
    fun render(drop: Set<Int>) = header + blocks.filterIndexed { i, _ -> i !in drop }
        .joinToString("") + "#EXT-X-ENDLIST\n"

    // iKun also repeats unmarked blocks. Require byte-for-byte equality of the
    // trimmed playlist lines, not just a matching length or a shared host.
    private fun content(index: Int) = blocks[index].removePrefix("#EXT-X-DISCONTINUITY\n")

    private val ikunCopies by lazy {
        blocks.indices.filter { i ->
            groups[i].first != groups[i].last && groups[i].end - groups[i].start in 8000..60000
        }.groupBy(::content).filterValues { copies ->
            copies.size > 1 && copies.any { it in 1 until groups.lastIndex }
        }
    }

    fun repeatedWindow(): List<Int>? {
        if (policy != AdPolicy.IKUN) return null
        return ikunCopies.values.take(4).flatMap { copies ->
            val i = copies.first { it in 1 until groups.lastIndex }
            listOf(i, i - 1, i + 1)
        }.distinct()
    }

    // Compare entire blocks including ordered URIs, query strings and EXTINF values.
    // Only interior groups verified by AdProbe may authorize a repeated ending.
    private val repeated by lazy {
        if (policy != AdPolicy.REPEATED_SEGMENTS) emptySet() else {
            val tail = blocks.last()
            if (!tail.startsWith("$boundary\n$clearKey\n") || groups.last().first == groups.last().last)
                emptySet()
            else blocks.indices.filterTo(mutableSetOf()) { it > 0 && blocks[it] == tail }
        }
    }

    fun confirmed(verified: Set<Int>): Set<Int> {
        if (policy == AdPolicy.IKUN) {
            // Only a PTS-verified interior insertion can authorize copies at either edge.
            val copies = verified.filter { it in 1 until groups.lastIndex }
                .flatMap { ikunCopies[content(it)].orEmpty() }.toSet()
            return copies.takeIf(::valid).orEmpty()
        }
        if (!valid(verified)) return emptySet()
        if (policy != AdPolicy.REPEATED_SEGMENTS || verified.none { it in repeated }) return verified
        return (verified + repeated).takeIf(::valid) ?: verified
    }

    fun valid(drop: Set<Int>): Boolean {
        if (drop.any { it !in groups.indices || groups[it].end - groups[it].start !in 3000..60000 }) return false
        if (policy == AdPolicy.IKUN) {
            if (drop.any { i ->
                ikunCopies[content(i)]?.any { it in 1 until groups.lastIndex && it in drop } != true
            }) return false
        } else {
            if (0 in drop) return false
            if (groups.lastIndex in drop && (groups.lastIndex !in repeated ||
                    drop.none { it != groups.lastIndex && it in repeated })) return false
        }
        return drop.sumOf { groups[it].end - groups[it].start } <= groups.last().end / 10
    }

    companion object {
        private const val clearKey = "#EXT-X-KEY:METHOD=NONE"
        private const val boundary = "#EXT-X-DISCONTINUITY"
        private val allowed = setOf("#EXTM3U", "#EXT-X-PLAYLIST-TYPE", "#EXT-X-VERSION",
            "#EXT-X-MEDIA-SEQUENCE", "#EXT-X-TARGETDURATION", boundary, "#EXTINF", "#EXT-X-ENDLIST")

        fun cacheId(base: HttpUrl, text: String, policy: AdPolicy): String {
            // Keep existing plans isolated by policy.
            val version = when (policy) {
                AdPolicy.IKUN -> "ikun2"
                AdPolicy.REPEATED_SEGMENTS -> "modu1"
                else -> "v2"
            }
            val hash = MessageDigest.getInstance("SHA-256").digest("$version|$base|$text".toByteArray())
            return android.util.Base64.encodeToString(hash, 11)
        }

        // Reject keys, byte offsets and timeline tags that would require rewriting.
        fun read(base: HttpUrl, text: String, policy: AdPolicy, id: String? = null): AdPlaylist? {
            if (policy == AdPolicy.OFF) return null
            val ikun = policy == AdPolicy.IKUN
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
                // No active key can be inherited: all other KEY tags are rejected.
                if (ikun && line == clearKey && duration == 0L) continue
                if (policy == AdPolicy.REPEATED_SEGMENTS && line == clearKey && part.length == boundary.length + 1 && part.startsWith(boundary)) {
                    part.appendLine(line)
                    continue
                }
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
                        // A single trailing discontinuity contains no media. Keep every
                        // preceding segment, and reject empty interior or partial groups.
                        if (ikun && first == null && duration == 0L && part.toString() == "$boundary\n") break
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
            return AdPlaylist(header.toString(), blocks, groups, id ?: cacheId(base, text, policy), policy)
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

package io.github.lemur9.lemurtv.player

/** Times in the UI refer to the edited video. Server history refers to the original stream. */
internal class AdIndex(private val removed: List<LongRange> = emptyList()) {
    fun display(original: Long): Long {
        var result = original
        for (span in removed) {
            if (original <= span.first) break
            result -= minOf(original,span.last+1) - span.first
        }
        return result
    }

    fun original(display: Long): Long {
        var result = display
        for (span in removed) {
            if (result < span.first) break
            result += span.last - span.first + 1
        }
        return result
    }

    val removedMs = removed.sumOf { it.last - it.first + 1 }
}

internal data class AdPattern(val lengths: List<Long>, val hashes: List<String>) {
    companion object {
        fun parse(value: String): AdPattern? {
            val lengths = value.substringBefore('|').split(',').map { it.toLongOrNull() ?: return null }
            val hashes = value.substringAfter('|').split(':')
            if (lengths.size !in 1..30 || lengths.size != hashes.size || hashes.any { it.length != 64 }) return null
            return AdPattern(lengths,hashes)
        }
    }
}

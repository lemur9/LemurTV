package io.github.lemur9.lemurtv.player

/** A confirmed mark may recur at a different position or with different neighbouring segments. */
internal class AdIndex(rules: List<String>) {
    private val durations = mutableMapOf<String, MutableSet<Long>>()

    init {
        for (rule in rules) {
            val times = rule.substringBefore('|').split(',')
            val hashes = rule.substringAfter('|').split(':')
            if (times.size != hashes.size || times.size !in 1..30) continue
            hashes.forEachIndexed { i, hash ->
                val duration = times[i].toLongOrNull() ?: return@forEachIndexed
                if (duration > 0 && hash.length == 64) {
                    durations.getOrPut(hash) { mutableSetOf() }.add(duration)
                }
            }
        }
    }

    fun matches(hash: String?, duration: Long) = hash != null && durations[hash]?.contains(duration) == true
}

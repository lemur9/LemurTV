package io.github.lemur9.lemurtv.player

import androidx.media3.container.NalUnitUtil

// Look for AVC/HEVC sequence parameter sets in the bounded Annex B sample.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun videoHeight(bytes: ByteArray): Int? {
    var attempts = 0
    for (i in 3 until bytes.size - 12) {
        if (bytes[i - 1].toInt() != 1 || bytes[i - 2].toInt() != 0 || bytes[i - 3].toInt() != 0) continue
        val header = bytes[i].toInt() and 255
        if (header !in 0x27..0x67 || (header and 31 != 7 && header != 0x42)) continue
        if (++attempts > 4) break
        val end = minOf(bytes.size, i + 512)
        val height = try {
            if (header == 0x42) NalUnitUtil.parseH265SpsNalUnit(bytes, i, end, null).height
            else NalUnitUtil.parseSpsNalUnit(bytes, i, end).height
        } catch (_: RuntimeException) { continue }
        if (height in 100..8640) return height
    }
    return null
}

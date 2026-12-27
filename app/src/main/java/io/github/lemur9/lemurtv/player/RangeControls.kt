package io.github.lemur9.lemurtv.player

import android.os.Handler
import android.os.Looper
import android.view.KeyEvent as K
import androidx.compose.runtime.*

internal class RangeControls(private val ranges: SkipRanges, private val p: Playback) {
    var focus by mutableIntStateOf(0)
    var field by mutableIntStateOf(-1)
    var start by mutableStateOf<Long?>(null)
    var end by mutableStateOf<Long?>(null)
    var remaining by mutableStateOf(false)
    var saved by mutableStateOf<Mark?>(null)
    var message by mutableStateOf("")
    private var requested by mutableStateOf<Long?>(null)
    val previewBounds: LongRange
        get() {
            val segment = if (editing) null else rows.getOrNull(focus - 1)?.segment
            val left = (if (editing) start else segment?.start) ?: 0L
            val right = (if (editing) end else segment?.end) ?: total
            if (left < 0 || right > total || left >= right) return LongRange.EMPTY
            // The end belongs to the following scene. Leave room for a decoded frame.
            return left..maxOf(left, right - 80L)
        }

    var preview: Long?
        get() = requested?.let { at ->
            val bounds = previewBounds
            if (bounds.isEmpty()) null else at.coerceIn(bounds)
        }
        private set(value) { requested = value }
    var disabled by mutableStateOf(false)
    val canRemove get() = saved != null || disabled
    var origin by mutableStateOf("")
    private val total get() = p.duration
    private val rows get() = ranges.rows(total)
    val editing get() = field >= 0

    private fun select(index: Int) {
        focus = index.coerceIn(0, rows.size + 1)
        origin = ""
        field = -1
        preview = rows.getOrNull(focus - 1)?.segment?.start
        message = ""
    }

    private fun edit(row: RangeRow?) {
        saved = row?.mark
        disabled = row?.disabled == true
        start = if (disabled) null else row?.segment?.start
        end = if (disabled) null else row?.segment?.end
        remaining = saved?.remaining ?: (row?.segment?.name in listOf("片尾", "预告") || (start ?: p.position) > total * 5 / 6)
        field = 1
        preview = if (row == null) preview else start
        origin = row?.origin.orEmpty()
        message = ""
    }

    private val handler = Handler(Looper.getMainLooper())
    private val saveTask = Runnable { flush() }
    private var dirty = false
    private var heldKey by mutableIntStateOf(0)
    val scrubbing get() = heldKey != 0
    private var lastStep = 0L

    fun release(key: Int) {
        if (key != heldKey) return
        heldKey = 0
        if (dirty) handler.postDelayed(saveTask, 800L)
    }

    fun flush() {
        handler.removeCallbacks(saveTask)
        heldKey = 0
        if (!dirty) return
        dirty = false
        commit()
    }

    private fun step(e: K): Long {
        if (e.repeatCount == 0) return 1000L
        return when (e.eventTime - e.downTime) {
            in 0L..899L -> 1000L
            in 900L..1799L -> 5000L
            in 1800L..2999L -> 15000L
            else -> 60000L
        }
    }

    private fun commit() {
        if (start == null && end == null) {
            if (saved != null || origin.isNotEmpty()) {
                ranges.replace(saved, null, total, origin, disable = true)
                saved = null
                disabled = origin.isNotEmpty()
                message = if (disabled) "已关闭" else "已删除区间"
            }
            return
        }
        val a = start ?: return
        val b = end ?: return
        if (a >= b || b - a >= total / 2) {
            message = if (a >= b) "结束须晚于开始" else "区间不能超过半集"
            return
        }
        val next = if (remaining) Mark(true, total - a, total - b, origin) else Mark(false, a, b, origin)
        if (next == saved) return
        if (ranges.replace(saved, next, total)) {
            disabled = false
            saved = next
            message = "时长  ·  " + clock(b - a)
        } else message = "与已有区间重叠"
    }

    fun input(e: K) {
        val key = e.keyCode
        val ok = key == K.KEYCODE_DPAD_CENTER || key == K.KEYCODE_ENTER
        val vertical = key == K.KEYCODE_DPAD_DOWN || key == K.KEYCODE_DPAD_UP
        val horizontal = key == K.KEYCODE_DPAD_LEFT || key == K.KEYCODE_DPAD_RIGHT
        val sign = if (key == K.KEYCODE_DPAD_LEFT || key == K.KEYCODE_DPAD_UP) -1 else 1
        if ((ok || (horizontal && field == 0)) && e.repeatCount != 0) return
        if (!ok && !vertical && !horizontal) return
        if (horizontal && (!editing || field in 1..2)) {
            handler.removeCallbacks(saveTask)
            if (e.repeatCount > 0 && heldKey == key && e.eventTime - lastStep < 140L) return
            heldKey = key
            lastStep = e.eventTime
        } else flush()
        val row = rows.getOrNull(focus - 1)
        message = ""
        if (!editing) {
            when {
                !ranges.enabled && !(ok && focus == 0) -> return
                vertical -> select(focus + sign)
                horizontal && focus != 0 -> {
                    val step = step(e)
                    val bounds = previewBounds
                    if (!bounds.isEmpty()) preview = ((preview ?: p.position) + step * sign).coerceIn(bounds)
                }
                ok && focus == 0 -> ranges.toggle()
                ok && total <= 0 -> message = "正在读取时长"
                ok -> {
                    val at = preview
                    edit(row)
                    if (row == null && at != null) {
                        start = at.coerceAtMost((total - 1000L).coerceAtLeast(0L))
                        remaining = at > total * 5 / 6
                        preview = start
                        field = 2
                    }
                }
            }
            return
        }
        if (vertical) {
            field = (field + sign).coerceIn(0, if (canRemove) 3 else 2)
            preview = when (field) { 1 -> start; 2 -> end; else -> null }
            return
        }
        when (field) {
            0 -> {
                remaining = !remaining
                commit()
            }
            1, 2 -> {
                val first = field == 1
                val old = if (first) start else end
                val low = if (first) 0L else (start ?: 0L) + 1000L
                val high = if (first) (end ?: total) - 1000L else total
                val value = when {
                    ok && old != null -> null
                    low > high -> { message = "请先调整另一端"; return }
                    // Anchor an unset endpoint one second from its counterpart,
                    // regardless of the playhead or the displayed counting direction.
                    old == null && first && end != null -> high
                    old == null && !first && start != null -> low
                    ok -> p.engine.currentPosition.coerceIn(low, high)
                    else -> ((old ?: p.engine.currentPosition) + sign * step(e)).coerceIn(low, high)
                }
                if (first) start = value else end = value
                preview = value
                if (horizontal) {
                    if (value != old) dirty = true
                    val a = start
                    val b = end
                    if (a != null && b != null) message = "时长  ·  " + clock(b - a)
                } else commit()
                if (ok && first && value != null && end == null) field = 2
            }
            3 -> if (ok) {
                ranges.replace(saved, null, total, origin)
                saved = null
                start = null
                end = null
                finishEdit()
            }
        }
    }

    fun finishEdit() {
        flush()
        val incomplete = (start == null) != (end == null)
        val changed = start != null && end != null && (
            saved?.resolve(total)?.start != start || saved?.resolve(total)?.end != end
        )
        val unsaved = when {
            incomplete -> "时间不完整，未保存"
            changed -> "区间无效，未保存"
            else -> ""
        }
        val index = when {
            saved != null -> rows.indexOfFirst { it.mark == saved }
            origin.isNotEmpty() -> rows.indexOfFirst { it.origin == origin }
            else -> -1
        }
        select(if (index >= 0) index + 1 else focus)
        message = unsaved
    }
}

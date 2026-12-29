package io.github.lemur9.lemurtv

import org.junit.Assert.*
import org.junit.Test

class ContinueWatchingTest {
    @Test fun releaseAfterHoldCannotDelete() {
        val press = RecentPress()
        press.down(0, false)
        press.down(650, true)
        assertEquals(RecentClick.IGNORE, press.release(720, true, false))
        press.down(810, true)
        assertEquals(RecentClick.EXECUTE, press.release(890, true, false))
        assertEquals(RecentClick.IGNORE, press.release(900, true, false))
    }

    @Test fun shortPressLateTimerAndCancellation() {
        val press = RecentPress()
        press.down(0, false)
        assertEquals(RecentClick.OPEN, press.release(599, false, false))
        press.down(1000, false)
        assertEquals(RecentClick.MENU, press.release(1600, false, false))
        press.down(1700, true)
        press.cancel()
        assertEquals(RecentClick.IGNORE, press.release(1800, false, false))
        press.down(1900, true)
        assertEquals(RecentClick.IGNORE, press.release(2000, true, true))
    }

    @Test fun batchHidesHistoryOnlyAndUndoRestoresOrder() {
        val rows = List(23) { Film("影片$it", "", "2026", "", id = "record:$it", savedAt = 100L - it) }
        val catalog = Catalog(mapOf("继续观看" to rows, "推荐" to rows))
        val deleted = listOf(rows[1], rows[2])
        val visible = catalog.withoutPending(deleted).visible
        assertEquals((rows - deleted).take(20), visible.getValue("继续观看"))
        assertEquals(rows, visible["推荐"])
        assertEquals(rows.take(20), catalog.withoutPending(emptyList()).visible["继续观看"])
        assertFalse("继续观看" in catalog.withoutPending(rows).visible)
        val batch = HistoryBatch(deleted, 5000)
        assertEquals(listOf(rows[1]), batch.unchanged(listOf(rows[1], rows[2].copy(savedAt = 400))))
    }

    @Test fun profileManagesOnlyItsOwnList() {
        assertEquals(listOf(CardOption.UNSAVE), profileOptions(false))
        assertEquals(listOf(CardOption.DELETE), profileOptions(true))
        assertEquals(listOf(CardOption.DELETE, CardOption.SAVE), homeOptions(false))
        assertEquals(listOf(CardOption.DELETE, CardOption.UNSAVE), homeOptions(true))
    }

    @Test fun undoDoesNotAffectOtherListOrNewerFavorites() {
        val record = Film("影片", "", "2026", "", id = "record:a", savedAt = 10)
        val favorite = record.copy(id = "favorite:b", savedAt = 11)
        val history = HistoryBatch(listOf(record), 5000)
        val favorites = HistoryBatch(listOf(favorite), 7000, favorites = true)
        assertTrue(favorites.unchanged(listOf(favorite.copy(savedAt = 20))).isEmpty())
        assertNull(favorites.restoreFavorite(record))
        assertEquals(listOf(record), history.unchanged(listOf(record)))
        assertEquals(5000L, history.deadline)
    }
}

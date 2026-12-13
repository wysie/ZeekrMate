package com.openzeekr.app.net.model

import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class JourneyHistoryTest {
    private fun page(body: String, requested: Int? = null) =
        Journey.parseTripsPage(Json.parseToJsonElement(body), requested)

    @Test fun missingPageCountUsesDistinctRowsAndRemembersTheTotal() {
        val history = JourneyHistory()
        history.append(page("""{"total":3,"records":[{"tripId":101}]}"""))
        assertTrue(history.hasMore)
        history.append(page("""{"records":[{"tripId":101},{"tripId":102}]}""", 2))
        assertTrue(history.hasMore)
        history.append(page("""{"records":[{"tripId":103}]}""", 3))
        assertFalse(history.hasMore)
        assertFalse(history.incomplete)
        assertEquals(listOf(101, 102, 103), history.trips.map { it.tripId })
    }

    @Test fun repeatedPagesAndShortFinalPagesArePartial() {
        val first = page("""{"total":3,"records":[{"tripId":101}]}""")
        for (last in listOf(first, page("""{"current":2,"pages":2,"records":[{"tripId":102}]}"""))) {
            val history = JourneyHistory()
            history.append(first)
            history.append(last)
            assertFalse(history.hasMore)
            assertTrue(history.incomplete)
        }
        assertTrue(runCatching { page("""{"current":2,"pages":2,"total":11,"records":[]}""") }.isFailure)
        assertTrue(page("""{"total":0,"records":[]}""").trips.isEmpty())
    }

    @Test fun anonymousTripsDoNotShareANullKey() {
        val history = JourneyHistory()
        history.append(page("""{"total":2,"records":[{"startTime":10,"endTime":20},{"startTime":30,"endTime":40}]}"""))
        assertEquals(2, history.size)
        assertFalse(history.incomplete)
        assertFalse(history.hasMore)
    }
}

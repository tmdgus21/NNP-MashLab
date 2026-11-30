package com.potatomeet.app.ui.face

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AvailabilityGridTest {
    @Test
    fun pages_followThreeDayChunksWithoutEmptyDays() {
        assertTrue(AvailabilityGrid.pages(emptyList()).isEmpty())
        assertEquals(listOf(listOf("d1")), AvailabilityGrid.pages(listOf("d1")))
        assertEquals(listOf(listOf("d1", "d2")), AvailabilityGrid.pages(listOf("d1", "d2")))
        assertEquals(listOf(listOf("d1", "d2", "d3")), AvailabilityGrid.pages(days(3)))
        assertEquals(listOf(days(3), listOf("d4")), AvailabilityGrid.pages(days(4)))
        assertEquals(listOf(days(3), listOf("d4", "d5")), AvailabilityGrid.pages(days(5)))
        assertEquals(
            listOf(days(3), listOf("d4", "d5", "d6"), listOf("d7")),
            AvailabilityGrid.pages(days(7)),
        )
    }

    @Test
    fun pages_neverExceedThreeAndLastPageHasOnlyRealDates() {
        val pages = AvailabilityGrid.pages(days(7))
        assertTrue(pages.all { it.size in 1..AvailabilityGrid.DAYS_PER_PAGE })
        assertEquals(1, pages.last().size)
        assertEquals("d7", pages.last().single())
    }

    @Test
    fun hourMarks_cover0800Through2400AndHalfHoursAreTicksOnly() {
        val hours = AvailabilityGrid.hourBoundaries()
        val ticks = AvailabilityGrid.halfHourTicks()
        assertEquals(listOf(0, 2, 4, 6, 8, 10, 12, 14, 16, 18, 20, 22, 24, 26, 28, 30, 32), hours)
        assertEquals(8, AvailabilityGrid.hourForBoundary(hours.first()))
        assertEquals(24, AvailabilityGrid.hourForBoundary(hours.last()))
        assertEquals(16, ticks.size)
        assertTrue(ticks.none { it in hours })
        assertEquals(1, ticks.first())
        assertEquals(31, ticks.last())
    }

    private fun days(count: Int): List<String> = (1..count).map { "d$it" }
}

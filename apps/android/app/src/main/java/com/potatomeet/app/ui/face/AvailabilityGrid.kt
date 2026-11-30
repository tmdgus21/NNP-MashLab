package com.potatomeet.app.ui.face

/** How the editor lays out dates and hour marks. Selection stays 30 minutes. */
object AvailabilityGrid {
    const val DAYS_PER_PAGE = 3
    const val SLOTS_PER_DAY = 32

    /** Split meeting dates into pages of at most [DAYS_PER_PAGE]. No empty trailing day. */
    fun pages(dates: List<String>): List<List<String>> {
        if (dates.isEmpty()) return emptyList()
        return dates.chunked(DAYS_PER_PAGE)
    }

    /**
     * Slot-row index of each hour line from 08:00 through 24:00.
     * 24:00 is index 32, the bottom edge of the last slot.
     */
    fun hourBoundaries(): List<Int> = (0..(SLOTS_PER_DAY / 2)).map { it * 2 }

    /** Slot-row index of each :30 tick. These are not text labels. */
    fun halfHourTicks(): List<Int> = (0 until SLOTS_PER_DAY / 2).map { it * 2 + 1 }

    fun hourForBoundary(boundary: Int): Int = EDITOR_START_HOUR + boundary / 2
}

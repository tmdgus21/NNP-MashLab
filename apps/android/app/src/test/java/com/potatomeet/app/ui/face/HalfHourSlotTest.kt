package com.potatomeet.app.ui.face

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HalfHourSlotTest {
    @Test
    fun halfHourSlots_coverFullDayAs48IndependentCells() {
        val slots = halfHourSlotsForDate("2026-11-21")
        assertEquals(48, slots.size)
        assertEquals(0, slots.first().startHour)
        assertEquals(0, slots.first().startMin)
        assertEquals(23, slots[46].startHour)
        assertEquals(0, slots[46].startMin)
        assertEquals(23, slots[47].startHour)
        assertEquals(30, slots[47].startMin)
        assertEquals(24, slots.last().endHour)
        assertEquals(0, slots.last().endMin)
        assertEquals("09:00 ~ 09:30", slots[18].timeLabel())
        assertEquals("09:30 ~ 10:00", slots[19].timeLabel())
        assertTrue(slots[18].matches(HalfHourSlot("2026-11-21", 9, 0, 9, 30)))
        assertTrue(!slots[18].matches(slots[19]))
    }

    @Test
    fun visibleSlots_runFrom0800Through2330() {
        val slots = visibleHalfHourSlotsForDate("2026-11-21")
        assertEquals(32, slots.size)
        assertEquals(8, slots.first().startHour)
        assertEquals(0, slots.first().startMin)
        assertEquals(23, slots.last().startHour)
        assertEquals(30, slots.last().startMin)
        assertEquals(24, slots.last().endHour)
        assertTrue(slots.none { it.startHour < 8 })
    }
}

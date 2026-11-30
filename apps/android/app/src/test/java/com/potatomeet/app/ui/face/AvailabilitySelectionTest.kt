package com.potatomeet.app.ui.face

import com.potatomeet.app.core.TimeFmt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZonedDateTime

class AvailabilitySelectionTest {
    private val scopeStart = "2026-11-26T00:00:00+09:00"
    private val scopeEnd = "2026-11-28T00:00:00+09:00"

    @Test
    fun selectable_coversEveryValidSlotOnAllDates() {
        val now = ZonedDateTime.of(2026, 11, 26, 12, 0, 0, 0, TimeFmt.SEOUL)
        val slots =
            AvailabilitySelection.selectable(
                dates = listOf("2026-11-26", "2026-11-27"),
                scopeStartsAt = scopeStart,
                scopeEndsAt = scopeEnd,
                now = now,
            )
        assertEquals(56, slots.size)
        assertTrue(slots.none { it.startHour < 8 })
        assertTrue(slots.none { it.dateIso == "2026-11-26" && it.startHour < 12 })
        assertEquals(32, slots.count { it.dateIso == "2026-11-27" })
    }

    @Test
    fun apply_selectsThenClearsOnlyTheTargets() {
        val now = ZonedDateTime.of(2026, 11, 26, 0, 0, 0, 0, TimeFmt.SEOUL)
        val targets =
            AvailabilitySelection.selectable(
                dates = listOf("2026-11-26"),
                scopeStartsAt = scopeStart,
                scopeEndsAt = "2026-11-27T00:00:00+09:00",
                now = now,
            )
        val outsider = HalfHourSlot("2026-11-27", 9, 0, 9, 30)
        val selected = AvailabilitySelection.apply(listOf(outsider), targets, select = true)
        assertEquals(33, selected.size)
        val cleared = AvailabilitySelection.apply(selected, targets, select = false)
        assertEquals(listOf(outsider), cleared)
    }

    @Test
    fun drag_fromSelectedCell_clearsTheWholePath() {
        val start = HalfHourSlot("2026-11-26", 10, 0, 10, 30)
        val middle = HalfHourSlot("2026-11-26", 10, 30, 11, 0)
        val end = HalfHourSlot("2026-11-26", 11, 0, 11, 30)
        val current = listOf(start, end)
        val next = AvailabilitySelection.applyDrag(current, listOf(start, middle, end))
        assertTrue(next.isEmpty())
        assertFalse(AvailabilitySelection.paintOn(startSelected = true))
    }

    @Test
    fun drag_fromUnselectedCell_selectsTheWholePath() {
        val start = HalfHourSlot("2026-11-26", 10, 0, 10, 30)
        val middle = HalfHourSlot("2026-11-26", 10, 30, 11, 0)
        val end = HalfHourSlot("2026-11-26", 11, 0, 11, 30)
        val next = AvailabilitySelection.applyDrag(listOf(middle), listOf(start, middle, end))
        assertEquals(3, next.size)
        assertTrue(next.any { it.matches(start) })
        assertTrue(next.any { it.matches(end) })
        assertTrue(AvailabilitySelection.paintOn(startSelected = false))
    }

    @Test
    fun selectedMinutes_ignoresDawnSlots() {
        val minutes =
            AvailabilitySelection.selectedMinutes(
                listOf(
                    HalfHourSlot("2026-11-26", 7, 30, 8, 0),
                    HalfHourSlot("2026-11-26", 8, 0, 8, 30),
                    HalfHourSlot("2026-11-26", 8, 30, 9, 0),
                ),
            )
        assertEquals(60, minutes)
    }
}

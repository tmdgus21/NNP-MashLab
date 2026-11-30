package com.potatomeet.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TimeFmtTest {
    @Test
    fun slotLabel_keepsEndClockOnTheSameDay() {
        val label = TimeFmt.slotLabel("2026-12-03T18:00:00+09:00", "2026-12-03T20:00:00+09:00")
        assertEquals(1, "12월 3일".toRegex().findAll(label).count())
        assertTrue(label.contains("18:00"))
        assertTrue(label.contains("20:00"))
    }

    @Test
    fun slotLabel_includesEndDateWhenTheRangeCrossesMidnight() {
        val label = TimeFmt.slotLabel("2026-12-03T22:00:00+09:00", "2026-12-04T01:00:00+09:00")
        assertTrue(label.contains("12월 3일"))
        assertTrue(label.contains("12월 4일"))
        assertTrue(label.contains("22:00"))
        assertTrue(label.contains("01:00"))
    }

    @Test
    fun deadlineLabel_usesSeoulWallClock() {
        assertEquals("12월 3일(목) 18:00", TimeFmt.deadlineLabel("2026-12-03T09:00:00Z"))
        assertEquals("12월 3일(목) 18:00", TimeFmt.deadlineLabel("2026-12-03T18:00:00+09:00"))
    }

    @Test
    fun durationLabel_usesTheSlotLength() {
        assertEquals("2시간", TimeFmt.durationLabel("2026-12-03T10:00:00+09:00", "2026-12-03T12:00:00+09:00"))
        assertEquals("1시간 30분", TimeFmt.durationLabel("2026-12-03T10:00:00+09:00", "2026-12-03T11:30:00+09:00"))
        assertEquals("", TimeFmt.durationLabel("bad", "also-bad"))
    }

    @Test
    fun deadlineLabel_blankWhenTheTimestampIsInvalid() {
        assertEquals(null, TimeFmt.deadlineLabel("not-a-time"))
        assertFalse(TimeFmt.slotLabel("bad", "also-bad").isBlank())
    }
}

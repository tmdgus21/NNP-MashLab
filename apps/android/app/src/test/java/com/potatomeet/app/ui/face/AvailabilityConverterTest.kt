package com.potatomeet.app.ui.face

import com.potatomeet.app.core.TimeFmt
import com.potatomeet.app.data.remote.dto.TimeRangeDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZonedDateTime

class AvailabilityConverterTest {
    private val nowAtScope = ZonedDateTime.of(2026, 11, 21, 14, 30, 0, 0, TimeFmt.SEOUL)

    @Test
    fun selectedRange_mergesConsecutiveSlots() {
        val payload =
            AvailabilityConverter.toAvailablePayload(
                selectedIsoDates = listOf("2026-11-21"),
                available =
                    listOf(
                        HalfHourSlot("2026-11-21", 9, 0, 9, 30),
                        HalfHourSlot("2026-11-21", 9, 30, 10, 0),
                    ),
                scopeStartsAt = "2026-11-21T00:00:00+09:00",
                scopeEndsAt = "2026-11-22T00:00:00+09:00",
                now = ZonedDateTime.of(2026, 11, 21, 0, 0, 0, 0, TimeFmt.SEOUL),
            )
        assertFalse(payload.allUnavailable)
        assertEquals(1, payload.ranges.size)
        assertTrue(payload.ranges.single().first.contains("T09:00"))
        assertTrue(payload.ranges.single().second.contains("T10:00"))
        assertTrue(payload.ranges.single().first.contains("+09:00"))
    }

    @Test
    fun selectedGap_staysTwoRanges() {
        val payload =
            AvailabilityConverter.toAvailablePayload(
                selectedIsoDates = listOf("2026-11-21"),
                available =
                    listOf(
                        HalfHourSlot("2026-11-21", 9, 0, 9, 30),
                        HalfHourSlot("2026-11-21", 10, 0, 10, 30),
                    ),
                scopeStartsAt = "2026-11-21T00:00:00+09:00",
                scopeEndsAt = "2026-11-22T00:00:00+09:00",
                now = ZonedDateTime.of(2026, 11, 21, 0, 0, 0, 0, TimeFmt.SEOUL),
            )
        assertEquals(2, payload.ranges.size)
        assertTrue(payload.ranges.any { it.second.contains("T09:30") })
        assertTrue(payload.ranges.any { it.first.contains("T10:00") && it.second.contains("T10:30") })
    }

    @Test
    fun emptySelection_isAllUnavailable() {
        val payload =
            AvailabilityConverter.toAvailablePayload(
                selectedIsoDates = listOf("2026-11-21"),
                available = emptyList(),
                scopeStartsAt = "2026-11-21T14:30:00+09:00",
                scopeEndsAt = "2026-11-22T00:00:00+09:00",
                now = nowAtScope,
            )
        assertTrue(payload.allUnavailable)
        assertTrue(payload.ranges.isEmpty())
    }

    @Test
    fun allInScopeSelected_submitsRangeWithoutFlag() {
        val now = ZonedDateTime.of(2026, 11, 21, 12, 0, 0, 0, TimeFmt.SEOUL)
        val scopeStart = "2026-11-21T12:00:00+09:00"
        val scopeEnd = "2026-11-22T00:00:00+09:00"
        val slots =
            halfHourSlotsForDate("2026-11-21").filter {
                AvailabilityConverter.isSlotInScope(it, scopeStart, scopeEnd, now)
            }
        val payload =
            AvailabilityConverter.toAvailablePayload(
                selectedIsoDates = listOf("2026-11-21"),
                available = slots,
                scopeStartsAt = scopeStart,
                scopeEndsAt = scopeEnd,
                now = now,
            )
        assertFalse(payload.allUnavailable)
        assertEquals(1, payload.ranges.size)
        assertTrue(payload.ranges.single().first.contains("T12:00"))
        assertTrue(payload.ranges.single().second.startsWith("2026-11-22"))
    }

    @Test
    fun pastSelectedDate_onlySubmitsFutureSelection() {
        val payload =
            AvailabilityConverter.toAvailablePayload(
                selectedIsoDates = listOf("2026-11-20", "2026-11-25"),
                available =
                    listOf(
                        HalfHourSlot("2026-11-25", 10, 0, 10, 30),
                        HalfHourSlot("2026-11-25", 10, 30, 11, 0),
                        HalfHourSlot("2026-11-20", 10, 0, 10, 30),
                    ),
                scopeStartsAt = "2026-11-20T00:00:00+09:00",
                scopeEndsAt = "2026-11-26T00:00:00+09:00",
                now = ZonedDateTime.of(2026, 11, 23, 15, 0, 0, 0, TimeFmt.SEOUL),
            )
        assertFalse(payload.allUnavailable)
        assertEquals(1, payload.ranges.size)
        assertTrue(payload.ranges.single().first.startsWith("2026-11-25"))
        assertTrue(payload.ranges.single().first.contains("T10:00"))
        assertTrue(payload.ranges.single().second.contains("T11:00"))
        assertFalse(payload.ranges.any { it.first.startsWith("2026-11-20") })
    }

    @Test
    fun futureDate_keepsFullDayWhenEverySlotSelected() {
        val payload =
            AvailabilityConverter.toAvailablePayload(
                selectedIsoDates = listOf("2026-11-25"),
                available = visibleHalfHourSlotsForDate("2026-11-25"),
                scopeStartsAt = "2026-11-21T14:30:00+09:00",
                scopeEndsAt = "2026-11-26T00:00:00+09:00",
                now = nowAtScope,
            )
        assertFalse(payload.allUnavailable)
        assertEquals(1, payload.ranges.size)
        assertTrue(payload.ranges.single().first.startsWith("2026-11-25") && payload.ranges.single().first.contains("T08:00"))
        assertTrue(payload.ranges.single().second.startsWith("2026-11-26") && payload.ranges.single().second.contains("T00:00"))
    }

    @Test
    fun multiDate_submitsOnlySelectedSlots() {
        val payload =
            AvailabilityConverter.toAvailablePayload(
                selectedIsoDates = listOf("2026-11-21", "2026-11-23"),
                available =
                    listOf(
                        HalfHourSlot("2026-11-21", 18, 0, 18, 30),
                        HalfHourSlot("2026-11-23", 10, 0, 10, 30),
                    ),
                scopeStartsAt = "2026-11-21T18:00:00+09:00",
                scopeEndsAt = "2026-11-24T00:00:00+09:00",
                now = ZonedDateTime.of(2026, 11, 21, 18, 0, 0, 0, TimeFmt.SEOUL),
            )
        assertFalse(payload.allUnavailable)
        assertEquals(2, payload.ranges.size)
        assertTrue(payload.ranges.any { it.first.contains("2026-11-21T18:00") && it.second.contains("T18:30") })
        assertTrue(payload.ranges.any { it.first.contains("2026-11-23T10:00") && it.second.contains("T10:30") })
    }

    @Test
    fun midnightBoundary_endUsesNextDay() {
        val payload =
            AvailabilityConverter.toAvailablePayload(
                selectedIsoDates = listOf("2026-11-22"),
                available = listOf(HalfHourSlot("2026-11-22", 23, 30, 24, 0)),
                scopeStartsAt = "2026-11-22T00:00:00+09:00",
                scopeEndsAt = "2026-11-23T00:00:00+09:00",
                now = ZonedDateTime.of(2026, 11, 22, 0, 0, 0, 0, TimeFmt.SEOUL),
            )
        assertEquals(1, payload.ranges.size)
        assertTrue(payload.ranges.single().first.contains("T23:30"))
        assertTrue(payload.ranges.single().second.startsWith("2026-11-23"))
        assertTrue(payload.ranges.single().second.contains("T00:00"))
    }

    @Test
    fun pastSelection_isDroppedAndBecomesAllUnavailable() {
        val payload =
            AvailabilityConverter.toAvailablePayload(
                selectedIsoDates = listOf("2026-11-21"),
                available = listOf(HalfHourSlot("2026-11-21", 10, 0, 10, 30)),
                scopeStartsAt = "2026-11-21T14:30:00+09:00",
                scopeEndsAt = "2026-11-22T00:00:00+09:00",
                now = nowAtScope,
            )
        assertTrue(payload.allUnavailable)
        assertTrue(payload.ranges.isEmpty())
    }

    @Test
    fun restore_submittedNone_selectsNothing() {
        val slots =
            AvailabilityConverter.toAvailableSlots(
                selectedIsoDates = listOf("2026-11-21"),
                myAvailable = emptyList(),
                mySubmitted = true,
                scopeStartsAt = "2026-11-21T20:00:00+09:00",
                scopeEndsAt = "2026-11-22T00:00:00+09:00",
                now = ZonedDateTime.of(2026, 11, 21, 20, 0, 0, 0, TimeFmt.SEOUL),
            )
        assertTrue(slots.isEmpty())
    }

    @Test
    fun restore_readjustPrefill_restoresBeforeThisCycleSubmit() {
        val slots =
            AvailabilityConverter.toAvailableSlots(
                selectedIsoDates = listOf("2026-11-21"),
                myAvailable =
                    listOf(
                        TimeRangeDto(
                            start = "2026-11-21T14:00:00+09:00",
                            end = "2026-11-21T15:00:00+09:00",
                        ),
                    ),
                mySubmitted = false,
                scopeStartsAt = "2026-11-21T14:00:00+09:00",
                scopeEndsAt = "2026-11-22T00:00:00+09:00",
                now = nowAtScope,
            )
        assertEquals(1, slots.size)
        assertEquals(14, slots.single().startHour)
        assertEquals(30, slots.single().startMin)
    }

    @Test
    fun restore_partialAvailable_selectsThoseSlots() {
        val slots =
            AvailabilityConverter.toAvailableSlots(
                selectedIsoDates = listOf("2026-11-21"),
                myAvailable =
                    listOf(
                        TimeRangeDto(
                            start = "2026-11-21T14:00:00+09:00",
                            end = "2026-11-21T15:00:00+09:00",
                        ),
                        TimeRangeDto(
                            start = "2026-11-21T16:00:00+09:00",
                            end = "2026-11-22T00:00:00+09:00",
                        ),
                    ),
                mySubmitted = true,
                scopeStartsAt = "2026-11-21T14:00:00+09:00",
                scopeEndsAt = "2026-11-22T00:00:00+09:00",
                now = ZonedDateTime.of(2026, 11, 21, 14, 0, 0, 0, TimeFmt.SEOUL),
            )
        assertEquals(18, slots.size)
        assertTrue(slots.any { it.startHour == 14 && it.startMin == 0 })
        assertTrue(slots.any { it.startHour == 14 && it.startMin == 30 })
        assertTrue(slots.none { it.startHour == 15 })
        assertTrue(slots.any { it.startHour == 16 && it.startMin == 0 })
        assertTrue(slots.any { it.startHour == 23 && it.startMin == 30 })
    }

    @Test
    fun restore_dropsPastAndKeepsLaterAvailable() {
        val slots =
            AvailabilityConverter.toAvailableSlots(
                selectedIsoDates = listOf("2026-11-21"),
                myAvailable =
                    listOf(
                        TimeRangeDto(
                            start = "2026-11-21T10:00:00+09:00",
                            end = "2026-11-21T12:00:00+09:00",
                        ),
                        TimeRangeDto(
                            start = "2026-11-21T16:00:00+09:00",
                            end = "2026-11-21T17:00:00+09:00",
                        ),
                    ),
                mySubmitted = true,
                scopeStartsAt = "2026-11-21T14:00:00+09:00",
                scopeEndsAt = "2026-11-22T00:00:00+09:00",
                now = ZonedDateTime.of(2026, 11, 21, 14, 0, 0, 0, TimeFmt.SEOUL),
            )
        assertEquals(2, slots.size)
        assertTrue(slots.all { it.startHour == 16 })
    }

    @Test
    fun display_mergesAvailableRanges() {
        val lines =
            AvailabilityConverter.formatAvailableDisplay(
                selectedIsoDates = listOf("2026-11-21"),
                myAvailable =
                    listOf(
                        TimeRangeDto(
                            start = "2026-11-21T00:00:00+09:00",
                            end = "2026-11-21T14:00:00+09:00",
                        ),
                        TimeRangeDto(
                            start = "2026-11-21T16:00:00+09:00",
                            end = "2026-11-22T00:00:00+09:00",
                        ),
                    ),
                mySubmitted = true,
                scopeStartsAt = "2026-11-21T00:00:00+09:00",
                scopeEndsAt = "2026-11-22T00:00:00+09:00",
                now = ZonedDateTime.of(2026, 11, 21, 0, 0, 0, 0, TimeFmt.SEOUL),
            )
        assertEquals(2, lines.size)
        assertTrue(lines[0].rangeLabel.contains("08:00"))
        assertTrue(lines[0].rangeLabel.contains("14:00"))
        assertFalse(lines[0].rangeLabel.contains("00:00"))
        assertTrue(lines[1].rangeLabel.contains("16:00"))
        assertTrue(lines[1].rangeLabel.contains("24:00"))
    }

    @Test
    fun dawnSlots_areDroppedFromThePayload() {
        val payload =
            AvailabilityConverter.toAvailablePayload(
                selectedIsoDates = listOf("2026-11-21"),
                available =
                    listOf(
                        HalfHourSlot("2026-11-21", 6, 0, 6, 30),
                        HalfHourSlot("2026-11-21", 6, 30, 7, 0),
                        HalfHourSlot("2026-11-21", 7, 0, 7, 30),
                        HalfHourSlot("2026-11-21", 7, 30, 8, 0),
                        HalfHourSlot("2026-11-21", 8, 0, 8, 30),
                        HalfHourSlot("2026-11-21", 8, 30, 9, 0),
                    ),
                scopeStartsAt = "2026-11-21T00:00:00+09:00",
                scopeEndsAt = "2026-11-22T00:00:00+09:00",
                now = ZonedDateTime.of(2026, 11, 21, 0, 0, 0, 0, TimeFmt.SEOUL),
            )
        assertFalse(payload.allUnavailable)
        assertEquals(1, payload.ranges.size)
        assertTrue(payload.ranges.single().first.contains("T08:00"))
        assertTrue(payload.ranges.single().second.contains("T09:00"))
        assertFalse(payload.ranges.single().first.contains("T06:00"))
        val dawnOnly =
            AvailabilityConverter.toAvailablePayload(
                selectedIsoDates = listOf("2026-11-21"),
                available =
                    listOf(
                        HalfHourSlot("2026-11-21", 6, 0, 6, 30),
                        HalfHourSlot("2026-11-21", 7, 30, 8, 0),
                    ),
                scopeStartsAt = "2026-11-21T00:00:00+09:00",
                scopeEndsAt = "2026-11-22T00:00:00+09:00",
                now = ZonedDateTime.of(2026, 11, 21, 0, 0, 0, 0, TimeFmt.SEOUL),
            )
        assertTrue(dawnOnly.allUnavailable)
        assertTrue(dawnOnly.ranges.isEmpty())
    }

    @Test
    fun emptyVisibleSelection_isAllUnavailable() {
        val payload =
            AvailabilityConverter.toAvailablePayload(
                selectedIsoDates = listOf("2026-11-21"),
                available = emptyList(),
                scopeStartsAt = "2026-11-21T00:00:00+09:00",
                scopeEndsAt = "2026-11-22T00:00:00+09:00",
                now = ZonedDateTime.of(2026, 11, 21, 0, 0, 0, 0, TimeFmt.SEOUL),
            )
        assertTrue(payload.allUnavailable)
        assertTrue(payload.ranges.isEmpty())
    }

    @Test
    fun restore_dropsDawnAndKeepsFrom0800() {
        val args =
            listOf(
                TimeRangeDto(
                    start = "2026-11-21T06:00:00+09:00",
                    end = "2026-11-21T10:00:00+09:00",
                ),
            )
        val now = ZonedDateTime.of(2026, 11, 21, 0, 0, 0, 0, TimeFmt.SEOUL)
        val slots =
            AvailabilityConverter.toAvailableSlots(
                selectedIsoDates = listOf("2026-11-21"),
                myAvailable = args,
                mySubmitted = true,
                scopeStartsAt = "2026-11-21T00:00:00+09:00",
                scopeEndsAt = "2026-11-22T00:00:00+09:00",
                now = now,
            )
        val lines =
            AvailabilityConverter.formatAvailableDisplay(
                selectedIsoDates = listOf("2026-11-21"),
                myAvailable = args,
                mySubmitted = false,
                scopeStartsAt = "2026-11-21T00:00:00+09:00",
                scopeEndsAt = "2026-11-22T00:00:00+09:00",
                now = now,
            )
        assertEquals(4, slots.size)
        assertTrue(slots.none { it.startHour < 8 })
        assertEquals(8, slots.first().startHour)
        assertEquals(1, lines.size)
        assertTrue(lines.single().rangeLabel.contains("08:00"))
        assertTrue(lines.single().rangeLabel.contains("10:00"))
    }

    @Test
    fun pastSlot_isNotSelectable() {
        val past = HalfHourSlot("2026-11-21", 10, 0, 10, 30)
        val future = HalfHourSlot("2026-11-21", 15, 0, 15, 30)
        assertFalse(
            AvailabilityConverter.isSlotInScope(
                past,
                "2026-11-21T14:30:00+09:00",
                "2026-11-22T00:00:00+09:00",
                now = nowAtScope,
            ),
        )
        assertTrue(
            AvailabilityConverter.isSlotInScope(
                future,
                "2026-11-21T14:30:00+09:00",
                "2026-11-22T00:00:00+09:00",
                now = nowAtScope,
            ),
        )
    }
}

package com.potatomeet.app.ui.feature.meeting

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SchedulePhaseTest {
    private val sampleAt = 1_000_000L

    @Test
    fun graceNull_hidesCountdown() {
        assertNull(
            SchedulePhase.graceRemainingMillis(
                graceUntil = null,
                serverTime = "2026-11-29T01:00:00+09:00",
                sampledAtDeviceMillis = sampleAt,
                nowDeviceMillis = sampleAt,
            ),
        )
    }

    @Test
    fun graceUsesServerClockOffset() {
        val remaining =
            SchedulePhase.graceRemainingMillis(
                graceUntil = "2026-11-29T01:03:00+09:00",
                serverTime = "2026-11-29T01:00:00+09:00",
                sampledAtDeviceMillis = sampleAt,
                nowDeviceMillis = sampleAt + 30_000,
            )
        assertEquals(150_000L, remaining)
    }

    @Test
    fun graceExpired_isNotPositive() {
        val remaining =
            SchedulePhase.graceRemainingMillis(
                graceUntil = "2026-11-29T01:00:00+09:00",
                serverTime = "2026-11-29T01:03:00+09:00",
                sampledAtDeviceMillis = sampleAt,
                nowDeviceMillis = sampleAt,
            )
        assertTrue(remaining != null && remaining <= 0L)
    }

    @Test
    fun formatCountdown_roundsUpPartialSecond() {
        assertEquals("3:00", SchedulePhase.formatCountdown(180_000))
        assertEquals("0:01", SchedulePhase.formatCountdown(1))
        assertEquals("03:00", SchedulePhase.formatMinuteCountdown(180_000))
        assertEquals("00:00:01", SchedulePhase.formatHourCountdown(1))
        assertEquals("02:14:35", SchedulePhase.formatHourCountdown((2 * 3600 + 14 * 60 + 35) * 1000L))
    }

    @Test
    fun resultStep_followsServerStatusWithoutInventingAPhase() {
        assertEquals(
            ResultStep.INPUT,
            SchedulePhase.resultStep("COLLECTING", "OPEN", false, null, 0),
        )
        assertEquals(
            ResultStep.GRACE,
            SchedulePhase.resultStep("COLLECTING", "OPEN", true, 10_000, 0),
        )
        assertEquals(
            ResultStep.CALCULATING,
            SchedulePhase.resultStep("COLLECTING", "OPEN", true, 0, 0),
        )
        assertEquals(
            ResultStep.CALCULATING,
            SchedulePhase.resultStep("COLLECTING", "CLOSED", false, null, 0),
        )
        assertEquals(
            ResultStep.VOTE,
            SchedulePhase.resultStep("VOTING", "CLOSED", false, null, 2),
        )
        assertEquals(
            ResultStep.CONFIRMED,
            SchedulePhase.resultStep("CONFIRMED", "CLOSED", false, null, 1),
        )
        assertNull(SchedulePhase.resultStep("FAILED", "CLOSED", false, null, 0))
    }

    @Test
    fun coordinating_onlyAfterGraceEndsWithoutCandidates() {
        assertFalse(
            SchedulePhase.isCoordinating(
                meetingStatus = "COLLECTING",
                collectionStatus = "OPEN",
                graceUntilPresent = true,
                graceRemainingMillis = 10_000,
                candidateCount = 0,
            ),
        )
        assertTrue(
            SchedulePhase.isCoordinating(
                meetingStatus = "COLLECTING",
                collectionStatus = "OPEN",
                graceUntilPresent = true,
                graceRemainingMillis = 0,
                candidateCount = 0,
            ),
        )
        assertFalse(
            SchedulePhase.isCoordinating(
                meetingStatus = "COLLECTING",
                collectionStatus = "OPEN",
                graceUntilPresent = false,
                graceRemainingMillis = null,
                candidateCount = 0,
            ),
        )
        assertFalse(
            SchedulePhase.isCoordinating(
                meetingStatus = "VOTING",
                collectionStatus = "CLOSED",
                graceUntilPresent = true,
                graceRemainingMillis = 0,
                candidateCount = 2,
            ),
        )
        assertFalse(
            SchedulePhase.isCoordinating(
                meetingStatus = "FAILED",
                collectionStatus = "CLOSED",
                graceUntilPresent = true,
                graceRemainingMillis = 0,
                candidateCount = 0,
            ),
        )
    }

    @Test
    fun clockSample_survivesReentryUntilServerWindowChanges() {
        assertEquals(
            10L,
            SchedulePhase.clockSampleAt(
                previousGraceUntil = "g",
                previousServerTime = "s",
                previousSampleAt = 10L,
                nextGraceUntil = "g",
                nextServerTime = "s",
                now = 99L,
            ),
        )
        assertEquals(
            99L,
            SchedulePhase.clockSampleAt(
                previousGraceUntil = "g",
                previousServerTime = "s",
                previousSampleAt = 10L,
                nextGraceUntil = null,
                nextServerTime = "s2",
                now = 99L,
            ),
        )
    }

    @Test
    fun collectionCycleChange_resetsOnlyAfterAPreviousCollection() {
        assertFalse(SchedulePhase.collectionCycleChanged(null, null, "c2", 1))
        assertFalse(SchedulePhase.collectionCycleChanged("c1", 0, "c1", 0))
        assertTrue(SchedulePhase.collectionCycleChanged("c1", 0, "c2", 1))
        assertTrue(SchedulePhase.collectionCycleChanged("c1", 0, "c1", 1))
    }

    @Test
    fun coordinationSpinner_stopsForEmptyCandidatesAfterWait() {
        assertEquals(5L, SchedulePhase.coordinationWaitStartedAt(null, true, 5L))
        assertEquals(5L, SchedulePhase.coordinationWaitStartedAt(5L, true, 50L))
        assertNull(SchedulePhase.coordinationWaitStartedAt(5L, false, 50L))
        assertTrue(SchedulePhase.isCoordinationVisible(5L, 5L + 1_000))
        assertFalse(
            SchedulePhase.isCoordinationVisible(
                5L,
                5L + SchedulePhase.COORDINATION_WAIT_MS,
            ),
        )
    }

    @Test
    fun aiWait_stopsWhenSummaryArrivesOrCandidatesMissingOrTimedOut() {
        assertEquals(50L, SchedulePhase.aiWaitStartedAt(null, null, 2, 50L))
        assertEquals(50L, SchedulePhase.aiWaitStartedAt(50L, null, 2, 9_000L))
        assertNull(SchedulePhase.aiWaitStartedAt(50L, "요약", 2, 9_000L))
        assertNull(SchedulePhase.aiWaitStartedAt(50L, null, 0, 9_000L))

        assertTrue(SchedulePhase.isAiComparing(50L, 50L + 1_000, null, 2))
        assertFalse(SchedulePhase.isAiComparing(50L, 50L + 1_000, "요약", 2))
        assertFalse(SchedulePhase.isAiComparing(50L, 50L + 1_000, null, 0))
        assertFalse(
            SchedulePhase.isAiComparing(
                50L,
                50L + SchedulePhase.AI_SUMMARY_WAIT_MS,
                null,
                2,
            ),
        )
        assertNull(SchedulePhase.aiWaitStartedAt(50L, "늦은 요약", 2, 50L + SchedulePhase.AI_SUMMARY_WAIT_MS))
        assertFalse(
            SchedulePhase.isAiComparing(
                null,
                50L + SchedulePhase.AI_SUMMARY_WAIT_MS,
                "늦은 요약",
                2,
            ),
        )
    }

    @Test
    fun resultActions_followTheVisibleState() {
        assertEquals(ResultAction.VOTE, SchedulePhase.resultAction(true, false, false, ResultStep.VOTE))
        assertEquals(ResultAction.OPEN_RESULT, SchedulePhase.resultAction(false, true, false, ResultStep.CONFIRMED))
        assertEquals(ResultAction.READJUST, SchedulePhase.resultAction(false, false, true, null))
        assertEquals(ResultAction.WAIT_GRACE, SchedulePhase.resultAction(false, false, false, ResultStep.GRACE))
        assertEquals(ResultAction.CALCULATING, SchedulePhase.resultAction(false, false, false, ResultStep.CALCULATING))
        assertEquals(ResultAction.WAIT_INPUT, SchedulePhase.resultAction(false, false, false, ResultStep.INPUT))
        assertTrue(SchedulePhase.resultButtonEnabled(false, true, false, 2))
        assertFalse(SchedulePhase.resultButtonEnabled(true, true, false, 2))
        assertFalse(SchedulePhase.resultButtonEnabled(false, false, false, 0))
        assertEquals(ConsDisplay.NONE, SchedulePhase.consDisplay(true, 0))
        assertEquals(ConsDisplay.LINES, SchedulePhase.consDisplay(true, 2))
        assertEquals(ConsDisplay.HIDDEN, SchedulePhase.consDisplay(false, 0))
    }
}

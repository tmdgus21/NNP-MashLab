package com.potatomeet.app.ui.feature.meeting

import com.potatomeet.app.core.TimeFmt

/**
 * Display rules for the 3-minute grace window and the post-close wait.
 * Times come from collection.graceUntil / serverTime. The 3-minute length stays on the server.
 */
enum class ResultStep {
    INPUT,
    GRACE,
    CALCULATING,
    VOTE,
    CONFIRMED,
}

enum class ResultAction {
    VOTE,
    OPEN_RESULT,
    WAIT_INPUT,
    WAIT_GRACE,
    CALCULATING,
    READJUST,
}

enum class ConsDisplay {
    HIDDEN,
    NONE,
    LINES,
}

object SchedulePhase {
    /** Qwen overall timeout is 65s. A still-empty summary after this is treated as failed or skipped. */
    const val AI_SUMMARY_WAIT_MS = 70_000L

    /** Server sweep runs every 60s. Stop the empty-candidate spinner after one sweep plus slack. */
    const val COORDINATION_WAIT_MS = 90_000L

    fun graceRemainingMillis(
        graceUntil: String?,
        serverTime: String?,
        sampledAtDeviceMillis: Long,
        nowDeviceMillis: Long,
    ): Long? {
        if (graceUntil.isNullOrBlank()) return null
        val graceMillis = parseMillis(graceUntil) ?: return null
        val nowServer =
            if (serverTime.isNullOrBlank()) {
                nowDeviceMillis
            } else {
                val serverMillis = parseMillis(serverTime) ?: return graceMillis - nowDeviceMillis
                serverMillis + (nowDeviceMillis - sampledAtDeviceMillis)
            }
        return graceMillis - nowServer
    }

    fun collectionCycleChanged(
        previousId: String?,
        previousCycle: Int?,
        nextId: String,
        nextCycle: Int,
    ): Boolean {
        if (previousId == null) return false
        return previousId != nextId || previousCycle != nextCycle
    }

    fun clockSampleAt(
        previousGraceUntil: String?,
        previousServerTime: String?,
        previousSampleAt: Long?,
        nextGraceUntil: String?,
        nextServerTime: String?,
        now: Long,
    ): Long {
        val sameWindow =
            previousSampleAt != null &&
                previousGraceUntil == nextGraceUntil &&
                previousServerTime == nextServerTime
        return if (sameWindow) previousSampleAt else now
    }

    fun formatCountdown(remainingMillis: Long): String {
        val seconds = ((remainingMillis + 999) / 1000).coerceAtLeast(0)
        val minutes = seconds / 60
        val rest = seconds % 60
        return "%d:%02d".format(minutes, rest)
    }

    /** Grace copy uses two-digit minutes. The 3-minute length stays on the server. */
    fun formatMinuteCountdown(remainingMillis: Long): String {
        val seconds = ((remainingMillis + 999) / 1000).coerceAtLeast(0)
        val minutes = seconds / 60
        val rest = seconds % 60
        return "%02d:%02d".format(minutes, rest)
    }

    /** Input and vote windows can run for hours. Hours are not capped at 24. */
    fun formatHourCountdown(remainingMillis: Long): String {
        val seconds = ((remainingMillis + 999) / 1000).coerceAtLeast(0)
        val hours = seconds / 3600
        val minutes = (seconds % 3600) / 60
        val rest = seconds % 60
        return "%02d:%02d:%02d".format(hours, minutes, rest)
    }

    /**
     * Display step for the result screen. FAILED and DELETED stay unhighlighted.
     * This does not decide coordination or voting.
     */
    fun resultStep(
        meetingStatus: String,
        collectionStatus: String?,
        graceUntilPresent: Boolean,
        graceRemainingMillis: Long?,
        candidateCount: Int,
    ): ResultStep? {
        val status = meetingStatus.uppercase()
        if (status == "CONFIRMED") return ResultStep.CONFIRMED
        if (status == "VOTING") return ResultStep.VOTE
        if (status == "FAILED" || status == "DELETED") return null
        val inGrace = graceUntilPresent && graceRemainingMillis != null && graceRemainingMillis > 0L
        if (inGrace) return ResultStep.GRACE
        if (
            isCoordinating(
                meetingStatus = status,
                collectionStatus = collectionStatus,
                graceUntilPresent = graceUntilPresent,
                graceRemainingMillis = graceRemainingMillis,
                candidateCount = candidateCount,
            )
        ) {
            return ResultStep.CALCULATING
        }
        return ResultStep.INPUT
    }

    fun isCoordinating(
        meetingStatus: String,
        collectionStatus: String?,
        graceUntilPresent: Boolean,
        graceRemainingMillis: Long?,
        candidateCount: Int,
    ): Boolean {
        if (candidateCount > 0) return false
        val status = meetingStatus.uppercase()
        if (status == "VOTING" || status == "CONFIRMED" || status == "FAILED" || status == "DELETED") {
            return false
        }
        if (collectionStatus.equals("CLOSED", ignoreCase = true)) return true
        return graceUntilPresent && graceRemainingMillis != null && graceRemainingMillis <= 0L
    }

    fun coordinationWaitStartedAt(
        previous: Long?,
        waiting: Boolean,
        now: Long,
    ): Long? = if (!waiting) null else previous ?: now

    fun isCoordinationVisible(
        startedAt: Long?,
        now: Long,
        limitMs: Long = COORDINATION_WAIT_MS,
    ): Boolean = startedAt != null && now - startedAt < limitMs

    fun aiWaitStartedAt(
        previous: Long?,
        summary: String?,
        candidateCount: Int,
        now: Long,
    ): Long? {
        if (!summary.isNullOrBlank() || candidateCount == 0) return null
        return previous ?: now
    }

    fun isAiComparing(
        startedAt: Long?,
        now: Long,
        summary: String?,
        candidateCount: Int,
        limitMs: Long = AI_SUMMARY_WAIT_MS,
    ): Boolean {
        if (candidateCount == 0 || !summary.isNullOrBlank() || startedAt == null) return false
        return now - startedAt < limitMs
    }

    fun resultAction(
        voting: Boolean,
        canOpenResult: Boolean,
        failed: Boolean,
        step: ResultStep?,
    ): ResultAction =
        when {
            voting -> ResultAction.VOTE
            canOpenResult -> ResultAction.OPEN_RESULT
            failed -> ResultAction.READJUST
            step == ResultStep.GRACE -> ResultAction.WAIT_GRACE
            step == ResultStep.CALCULATING -> ResultAction.CALCULATING
            else -> ResultAction.WAIT_INPUT
        }

    fun resultButtonEnabled(
        loading: Boolean,
        voting: Boolean,
        canOpenResult: Boolean,
        candidateCount: Int,
    ): Boolean = !loading && ((voting && candidateCount > 0) || canOpenResult)

    fun consDisplay(
        hasComparison: Boolean,
        consCount: Int,
    ): ConsDisplay =
        when {
            !hasComparison -> ConsDisplay.HIDDEN
            consCount == 0 -> ConsDisplay.NONE
            else -> ConsDisplay.LINES
        }

    private fun parseMillis(iso: String): Long? =
        try {
            TimeFmt.parse(iso).toInstant().toEpochMilli()
        } catch (_: Exception) {
            null
        }
}

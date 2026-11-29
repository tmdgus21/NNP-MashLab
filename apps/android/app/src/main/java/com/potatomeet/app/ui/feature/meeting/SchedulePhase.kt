package com.potatomeet.app.ui.feature.meeting

import com.potatomeet.app.core.TimeFmt

/**
 * Display rules for the 3-minute grace window and the post-close wait.
 * Times come from collection.graceUntil / serverTime. The 3-minute length stays on the server.
 */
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

    private fun parseMillis(iso: String): Long? =
        try {
            TimeFmt.parse(iso).toInstant().toEpochMilli()
        } catch (_: Exception) {
            null
        }
}

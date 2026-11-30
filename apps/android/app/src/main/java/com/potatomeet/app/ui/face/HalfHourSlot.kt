package com.potatomeet.app.ui.face

/** One 30-minute cell on the availability grid. Selected cells are available time. */
data class HalfHourSlot(
    val dateIso: String,
    val startHour: Int,
    val startMin: Int = 0,
    val endHour: Int,
    val endMin: Int = 0,
) {
    fun matches(other: HalfHourSlot): Boolean =
        dateIso == other.dateIso &&
            startHour == other.startHour &&
            startMin == other.startMin
}

/** Editor grid starts at 08:00. Earlier slots stay off the grid. */
const val EDITOR_START_HOUR = 8

fun HalfHourSlot.isInEditorWindow(): Boolean = startHour >= EDITOR_START_HOUR

/** 00:00–24:00 as 48 independent 30-minute slots. Used to read stored ranges. */
fun halfHourSlotsForDate(dateIso: String): List<HalfHourSlot> =
    (0 until 48).map { index ->
        val startTotal = index * 30
        val endTotal = startTotal + 30
        HalfHourSlot(
            dateIso = dateIso,
            startHour = startTotal / 60,
            startMin = startTotal % 60,
            endHour = endTotal / 60,
            endMin = endTotal % 60,
        )
    }

/** 08:00–24:00 as 32 slots. This is the grid the editor draws. */
fun visibleHalfHourSlotsForDate(dateIso: String): List<HalfHourSlot> =
    halfHourSlotsForDate(dateIso).filter { it.isInEditorWindow() }

fun HalfHourSlot.timeLabel(): String {
    val endLabel =
        if (endHour == 24 && endMin == 0) {
            "24:00"
        } else {
            String.format("%02d:%02d", endHour, endMin)
        }
    return String.format("%02d:%02d ~ %s", startHour, startMin, endLabel)
}

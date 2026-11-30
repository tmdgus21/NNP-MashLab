package com.potatomeet.app.ui.face

import com.potatomeet.app.core.TimeFmt
import java.time.ZonedDateTime

/** Select or clear in-scope half-hour cells. A selected cell is available time. */
object AvailabilitySelection {
    /** Every valid slot on every meeting date. Past and out-of-scope cells are omitted. */
    fun selectable(
        dates: List<String>,
        scopeStartsAt: String?,
        scopeEndsAt: String?,
        now: ZonedDateTime = ZonedDateTime.now(TimeFmt.SEOUL),
    ): List<HalfHourSlot> =
        dates
            .map { it.take(10) }
            .filter { it.isNotBlank() }
            .distinct()
            .sorted()
            .flatMap { date ->
                visibleHalfHourSlotsForDate(date).filter { slot ->
                    AvailabilityConverter.isSlotInScope(slot, scopeStartsAt, scopeEndsAt, now)
                }
            }

    /** Minutes selected on the 08:00–24:00 grid. Dawn slots are not counted. */
    fun selectedMinutes(slots: List<HalfHourSlot>): Int =
        slots.filter { it.isInEditorWindow() }.map(::key).distinct().size * 30

    /**
     * Drag keeps one direction for the whole path.
     * A selected start cell clears the path. An unselected start cell selects it.
     */
    fun paintOn(startSelected: Boolean): Boolean = !startSelected

    fun applyDrag(
        current: List<HalfHourSlot>,
        path: List<HalfHourSlot>,
    ): List<HalfHourSlot> {
        if (path.isEmpty()) return current
        val select = paintOn(current.any { it.matches(path.first()) })
        var next = current
        for (slot in path) {
            next = apply(next, listOf(slot), select)
        }
        return next
    }

    /** Add or remove [targets] without rewriting cells outside that set. */
    fun apply(
        current: List<HalfHourSlot>,
        targets: List<HalfHourSlot>,
        select: Boolean,
    ): List<HalfHourSlot> {
        if (targets.isEmpty()) return current
        val targetKeys = targets.map(::key).toSet()
        val kept = current.filter { key(it) !in targetKeys }
        return if (select) kept + targets else kept
    }

    private fun key(slot: HalfHourSlot): String = "${slot.dateIso.take(10)}|${slot.startHour}|${slot.startMin}"
}

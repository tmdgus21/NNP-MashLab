package com.potatomeet.app.ui.face.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.potatomeet.app.R
import com.potatomeet.app.ui.face.AvailabilityConverter
import com.potatomeet.app.ui.face.AvailabilitySelection
import com.potatomeet.app.ui.face.HalfHourSlot
import com.potatomeet.app.ui.face.components.GraceCountdownCard
import com.potatomeet.app.ui.face.components.TopLogoHeader
import com.potatomeet.app.ui.face.visibleHalfHourSlotsForDate
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

private val TimeColumnWidth = 52.dp
private val HeaderHeight = 48.dp
private val CellWidth = 56.dp
private val CellHeight = 28.dp

private val AvailableColor = Color(0xFFFFD54F)
private val EmptyCellColor = Color.White
private val BlockedColor = Color(0xFFEEEEEE)
private val GridLine = Color(0xFFFFE0B2)
private val Ink = Color(0xFF3C1E1E)
private val Muted = Color(0xFF777777)

@Composable
fun EditAvailabilityScreen(
    selectedIsoDates: List<String>,
    availableSlots: List<HalfHourSlot>,
    scopeStartsAt: String?,
    scopeEndsAt: String?,
    graceRemainingMillis: Long?,
    saving: Boolean,
    ready: Boolean,
    onPaint: (HalfHourSlot, Boolean) -> Unit,
    onSetSlots: (List<HalfHourSlot>) -> Unit,
    onBackClick: () -> Unit,
    onSaveClick: () -> Unit,
) {
    val dates = remember(selectedIsoDates) { selectedIsoDates.map { it.take(10) }.distinct().sorted() }
    val columns = remember(dates) { dates.map { visibleHalfHourSlotsForDate(it) } }
    val selectedKeys =
        remember(availableSlots) {
            availableSlots.map { "${it.dateIso.take(10)}|${it.startHour}|${it.startMin}" }.toSet()
        }
    var askEmpty by remember { mutableStateOf(false) }
    val canEdit = ready && !saving && dates.isNotEmpty()
    val vScroll = rememberScrollState()
    val hScroll = rememberScrollState()
    val blockUserScroll = remember { mutableStateOf(false) }
    val blockScroll =
        remember {
            object : NestedScrollConnection {
                override fun onPreScroll(
                    available: Offset,
                    source: NestedScrollSource,
                ): Offset {
                    if (blockUserScroll.value && source == NestedScrollSource.UserInput) return available
                    return Offset.Zero
                }

                override suspend fun onPreFling(available: Velocity): Velocity {
                    if (blockUserScroll.value) return available
                    return Velocity.Zero
                }
            }
        }
    val density = LocalDensity.current
    val cellWidthPx = with(density) { CellWidth.toPx() }
    val cellHeightPx = with(density) { CellHeight.toPx() }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val columnsState = rememberUpdatedState(columns)
    val slotsState = rememberUpdatedState(availableSlots)
    val paintState = rememberUpdatedState(onPaint)
    val readyState = rememberUpdatedState(canEdit)
    val viewportState = rememberUpdatedState(viewport)

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .background(Color(0xFFFFFCF3)),
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .background(Color(0xFFFFFCF3))
                    .padding(horizontal = 20.dp, vertical = 12.dp),
        ) {
            TopLogoHeader(onBackClick = onBackClick)
        }
        Column(
            modifier =
                Modifier
                    .weight(1f)
                    .padding(horizontal = 16.dp),
        ) {
            Text(
                text = stringResource(R.string.availability_title),
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = Ink,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.availability_hint),
                fontSize = 12.sp,
                color = Muted,
            )
            graceRemainingMillis?.let { remaining ->
                Spacer(modifier = Modifier.height(12.dp))
                GraceCountdownCard(remaining)
            }
            Spacer(modifier = Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row {
                    TextButton(
                        onClick = {
                            onSetSlots(
                                AvailabilitySelection.selectable(
                                    dates = dates,
                                    scopeStartsAt = scopeStartsAt,
                                    scopeEndsAt = scopeEndsAt,
                                ),
                            )
                        },
                        enabled = canEdit,
                    ) {
                        Text(
                            text = stringResource(R.string.availability_select_all),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFFFF8F00),
                        )
                    }
                    TextButton(
                        onClick = { onSetSlots(emptyList()) },
                        enabled = canEdit,
                    ) {
                        Text(
                            text = stringResource(R.string.availability_clear),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = Muted,
                        )
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LegendChip(AvailableColor, GridLine, stringResource(R.string.availability_legend_available))
                LegendChip(EmptyCellColor, GridLine, stringResource(R.string.availability_legend_empty))
                LegendChip(BlockedColor, Color(0xFFE0E0E0), stringResource(R.string.availability_legend_blocked))
            }
            if (ready) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text =
                        stringResource(
                            R.string.availability_selected_total,
                            selectedDurationLabel(AvailabilitySelection.selectedMinutes(availableSlots)),
                        ),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = Ink,
                )
            }
            if (!ready) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.availability_loading),
                    fontSize = 12.sp,
                    color = Muted,
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            if (dates.isEmpty()) {
                Text(
                    text = stringResource(R.string.availability_no_dates),
                    fontSize = 14.sp,
                    color = Muted,
                )
            } else {
                Column(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    Row(
                        modifier =
                            Modifier
                                .height(HeaderHeight)
                                .fillMaxWidth()
                                .clipToBounds()
                                .pointerInput(Unit) {
                                    detectHorizontalDragGestures { _, dragAmount ->
                                        hScroll.dispatchRawDelta(-dragAmount)
                                    }
                                },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Spacer(modifier = Modifier.width(TimeColumnWidth))
                        Row(
                            modifier =
                                Modifier.offset {
                                    IntOffset(x = -hScroll.value, y = 0)
                                },
                        ) {
                            dates.forEach { iso ->
                                Box(
                                    modifier = Modifier.width(CellWidth).fillMaxHeight(),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = dateHeader(iso),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Ink,
                                        textAlign = TextAlign.Center,
                                        lineHeight = 13.sp,
                                    )
                                }
                            }
                        }
                    }
                    Row(
                        modifier =
                            Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .nestedScroll(blockScroll),
                    ) {
                        Column(
                            modifier =
                                Modifier
                                    .width(TimeColumnWidth)
                                    .fillMaxHeight()
                                    .clipToBounds()
                                    .pointerInput(Unit) {
                                        detectVerticalDragGestures { _, dragAmount ->
                                            vScroll.dispatchRawDelta(-dragAmount)
                                        }
                                    },
                        ) {
                            Column(
                                modifier =
                                    Modifier.offset {
                                        IntOffset(x = 0, y = -vScroll.value)
                                    },
                            ) {
                                columns.first().forEach { slot ->
                                    Box(
                                        modifier = Modifier.height(CellHeight).fillMaxWidth(),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = "%02d:%02d".format(slot.startHour, slot.startMin),
                                            fontSize = 10.sp,
                                            color = Muted,
                                        )
                                    }
                                }
                            }
                        }
                        Box(
                            modifier =
                                Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .onSizeChanged { viewport = it },
                        ) {
                            Column(modifier = Modifier.verticalScroll(vScroll)) {
                                Row(
                                    modifier =
                                        Modifier
                                            .horizontalScroll(hScroll)
                                            .pointerInput(cellWidthPx, cellHeightPx, scopeStartsAt, scopeEndsAt) {
                                                fun hit(position: Offset): HalfHourSlot? {
                                                    if (cellWidthPx <= 0f || cellHeightPx <= 0f) return null
                                                    val col = (position.x / cellWidthPx).toInt()
                                                    val row = (position.y / cellHeightPx).toInt()
                                                    return columnsState.value.getOrNull(col)?.getOrNull(row)
                                                }
                                                awaitEachGesture {
                                                    val down = awaitFirstDown(requireUnconsumed = false)
                                                    val start = hit(down.position)
                                                    if (
                                                        start == null ||
                                                        !readyState.value ||
                                                        !AvailabilityConverter.isSlotInScope(
                                                            start,
                                                            scopeStartsAt,
                                                            scopeEndsAt,
                                                        )
                                                    ) {
                                                        blockUserScroll.value = false
                                                        return@awaitEachGesture
                                                    }
                                                    blockUserScroll.value = true
                                                    val paintOn =
                                                        AvailabilitySelection.paintOn(
                                                            slotsState.value.any { it.matches(start) },
                                                        )
                                                    paintState.value(start, paintOn)
                                                    while (true) {
                                                        val event = awaitPointerEvent()
                                                        val next = event.changes.firstOrNull { it.id == down.id } ?: break
                                                        if (!next.pressed) break
                                                        val slot = hit(next.position)
                                                        if (
                                                            slot != null &&
                                                            AvailabilityConverter.isSlotInScope(
                                                                slot,
                                                                scopeStartsAt,
                                                                scopeEndsAt,
                                                            )
                                                        ) {
                                                            paintState.value(slot, paintOn)
                                                        }
                                                        val view = viewportState.value
                                                        val yInView = next.position.y - vScroll.value
                                                        if (view.height > 0) {
                                                            if (yInView < cellHeightPx) {
                                                                vScroll.dispatchRawDelta(-cellHeightPx)
                                                            } else if (yInView > view.height - cellHeightPx) {
                                                                vScroll.dispatchRawDelta(cellHeightPx)
                                                            }
                                                        }
                                                        val xInView = next.position.x - hScroll.value
                                                        if (view.width > 0) {
                                                            if (xInView < cellWidthPx) {
                                                                hScroll.dispatchRawDelta(-cellWidthPx)
                                                            } else if (xInView > view.width - cellWidthPx) {
                                                                hScroll.dispatchRawDelta(cellWidthPx)
                                                            }
                                                        }
                                                        next.consume()
                                                    }
                                                }
                                            },
                                ) {
                                    columns.forEach { day ->
                                        Column {
                                            day.forEach { slot ->
                                                val key = "${slot.dateIso.take(10)}|${slot.startHour}|${slot.startMin}"
                                                val inScope =
                                                    AvailabilityConverter.isSlotInScope(
                                                        slot,
                                                        scopeStartsAt,
                                                        scopeEndsAt,
                                                    )
                                                val color =
                                                    when {
                                                        !inScope -> BlockedColor
                                                        key in selectedKeys -> AvailableColor
                                                        else -> EmptyCellColor
                                                    }
                                                Box(
                                                    modifier =
                                                        Modifier
                                                            .size(CellWidth, CellHeight)
                                                            .background(color)
                                                            .border(0.5.dp, GridLine),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        Button(
            onClick = {
                if (availableSlots.isEmpty()) askEmpty = true else onSaveClick()
            },
            enabled = canEdit,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp)
                    .height(52.dp),
            colors =
                ButtonDefaults.buttonColors(
                    containerColor = AvailableColor,
                    disabledContainerColor = Color(0xFFFFE082),
                ),
            shape = RoundedCornerShape(26.dp),
        ) {
            Text(
                text =
                    when {
                        saving -> stringResource(R.string.availability_saving)
                        !ready -> stringResource(R.string.availability_loading)
                        else -> stringResource(R.string.availability_save)
                    },
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                color = Ink,
            )
        }
    }
    if (askEmpty) {
        AlertDialog(
            onDismissRequest = { askEmpty = false },
            title = { Text(stringResource(R.string.availability_empty_title)) },
            text = { Text(stringResource(R.string.availability_empty_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        askEmpty = false
                        onSaveClick()
                    },
                ) {
                    Text(stringResource(R.string.availability_empty_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { askEmpty = false }) {
                    Text(stringResource(R.string.availability_empty_cancel))
                }
            },
        )
    }
}

@Composable
private fun LegendChip(
    color: Color,
    border: Color,
    label: String,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier =
                Modifier
                    .size(14.dp)
                    .background(color, RoundedCornerShape(3.dp))
                    .border(1.dp, border, RoundedCornerShape(3.dp)),
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(text = label, fontSize = 11.sp, color = Muted)
    }
}

@Composable
private fun selectedDurationLabel(minutes: Int): String {
    val hours = minutes / 60
    val rest = minutes % 60
    return when {
        hours > 0 && rest > 0 -> stringResource(R.string.availability_duration_hours_minutes, hours, rest)
        hours > 0 -> stringResource(R.string.availability_duration_hours, hours)
        else -> stringResource(R.string.availability_duration_minutes, rest)
    }
}

private fun dateHeader(iso: String): String {
    val day = LocalDate.parse(iso.take(10))
    val dow = day.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.KOREAN)
    return "${day.monthValue}.${day.dayOfMonth}\n$dow"
}

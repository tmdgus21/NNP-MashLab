package com.potatomeet.app.ui.face.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.potatomeet.app.R
import com.potatomeet.app.ui.face.AvailabilityConverter
import com.potatomeet.app.ui.face.AvailabilityGrid
import com.potatomeet.app.ui.face.AvailabilitySelection
import com.potatomeet.app.ui.face.HalfHourSlot
import com.potatomeet.app.ui.face.components.GraceCountdownCard
import com.potatomeet.app.ui.face.components.TopLogoHeader
import com.potatomeet.app.ui.face.visibleHalfHourSlotsForDate
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

private val CellHeight = 28.dp
private val DateHeaderHeight = 44.dp

private val AvailableColor = Color(0xFFFFD54F)
private val EmptyCellColor = Color.White
private val BlockedColor = Color(0xFFEEEEEE)
private val HourLine = Color(0xFFB7A48C)
private val HalfLine = Color(0xFFD9CBB6)
private val EdgeLine = Color(0xFFCDBFA8)
private val Ink = Color(0xFF3C1E1E)
private val Muted = Color(0xFF777777)
private val Emphasis = Color(0xFFE65100)
private val TickColor = Color(0xFF8C7B66)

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
    val pages = remember(dates) { AvailabilityGrid.pages(dates) }
    var page by remember(dates) { mutableIntStateOf(0) }
    val pageIndex = page.coerceIn(0, (pages.size - 1).coerceAtLeast(0))
    val pageDates = pages.getOrNull(pageIndex).orEmpty()
    val pageColumns = remember(pageDates) { pageDates.map { visibleHalfHourSlotsForDate(it) } }
    val selectedKeys =
        remember(availableSlots) {
            availableSlots.map { "${it.dateIso.take(10)}|${it.startHour}|${it.startMin}" }.toSet()
        }
    var askEmpty by remember { mutableStateOf(false) }
    val canEdit = ready && !saving && dates.isNotEmpty()
    val vScroll = rememberScrollState()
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
    val fontScale = density.fontScale.coerceIn(1f, 1.6f)
    val timeColumnWidth = 52.dp * fontScale
    val labelPad = 22.dp * fontScale
    val cellHeightPx = with(density) { CellHeight.toPx() }
    val labelPadPx = with(density) { labelPad.toPx() }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val columnsState = rememberUpdatedState(pageColumns)
    val slotsState = rememberUpdatedState(availableSlots)
    val paintState = rememberUpdatedState(onPaint)
    val readyState = rememberUpdatedState(canEdit)
    val viewportState = rememberUpdatedState(viewport)
    val contentHeight = labelPad * 2 + CellHeight * AvailabilityGrid.SLOTS_PER_DAY
    val showArrows = pages.size > 1
    val canGoPrev = showArrows && pageIndex > 0 && canEdit
    val canGoNext = showArrows && pageIndex < pages.lastIndex && canEdit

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
                    .padding(horizontal = 20.dp, vertical = 4.dp),
        ) {
            TopLogoHeader(onBackClick = onBackClick)
        }
        Column(
            modifier =
                Modifier
                    .weight(1f)
                    .padding(horizontal = 8.dp),
        ) {
            Text(
                text = stringResource(R.string.availability_title),
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = Ink,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier =
                        Modifier
                            .size(10.dp)
                            .background(AvailableColor, RoundedCornerShape(2.dp)),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.availability_hint),
                    fontSize = 13.sp,
                    color = Ink,
                )
            }
            graceRemainingMillis?.let { remaining ->
                Spacer(modifier = Modifier.height(4.dp))
                GraceCountdownCard(remaining)
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (ready) {
                    Text(
                        text =
                            emphasizeDigits(
                                stringResource(
                                    R.string.availability_selected_total,
                                    selectedDurationLabel(
                                        AvailabilitySelection.selectedMinutes(availableSlots),
                                    ),
                                ),
                            ),
                        fontSize = 13.sp,
                        color = Ink,
                    )
                } else {
                    Text(
                        text = stringResource(R.string.availability_loading),
                        fontSize = 12.sp,
                        color = Muted,
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                Row(
                    modifier =
                        Modifier.clickable(enabled = canEdit) { onSetSlots(emptyList()) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = null,
                        tint = if (canEdit) Muted else Color(0xFFD0D0D0),
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(2.dp))
                    Text(
                        text = stringResource(R.string.availability_reset),
                        fontSize = 12.sp,
                        color = if (canEdit) Muted else Color(0xFFD0D0D0),
                    )
                }
            }
            if (dates.isEmpty()) {
                Text(
                    text = stringResource(R.string.availability_no_dates),
                    fontSize = 14.sp,
                    color = Muted,
                )
            } else {
                Column(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        val leftGutter = timeColumnWidth
                        val rightGutter = leftGutter
                        val columnWidth =
                            (
                                (maxWidth - leftGutter - rightGutter) /
                                    AvailabilityGrid.DAYS_PER_PAGE
                            ).coerceAtLeast(28.dp)
                        val columnWidthPx = with(density) { columnWidth.toPx() }
                        Column(modifier = Modifier.fillMaxSize()) {
                            Row(
                                modifier = Modifier.height(DateHeaderHeight).fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier.width(leftGutter).fillMaxHeight(),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (showArrows) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                                            contentDescription =
                                                stringResource(R.string.availability_page_prev),
                                            tint = if (canGoPrev) Ink else Color(0xFFD0D0D0),
                                            modifier =
                                                Modifier
                                                    .size(32.dp)
                                                    .clickable(enabled = canGoPrev) {
                                                        page = (pageIndex - 1).coerceAtLeast(0)
                                                    },
                                        )
                                    }
                                }
                                pageDates.forEach { iso ->
                                    Box(
                                        modifier = Modifier.width(columnWidth).fillMaxHeight(),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = dateHeader(iso),
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Ink,
                                            textAlign = TextAlign.Center,
                                            lineHeight = 13.sp,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.weight(1f))
                                Box(
                                    modifier = Modifier.width(rightGutter).fillMaxHeight(),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (showArrows) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                            contentDescription =
                                                stringResource(R.string.availability_page_next),
                                            tint = if (canGoNext) Ink else Color(0xFFD0D0D0),
                                            modifier =
                                                Modifier
                                                    .size(32.dp)
                                                    .clickable(enabled = canGoNext) {
                                                        page = (pageIndex + 1).coerceAtMost(pages.lastIndex)
                                                    },
                                        )
                                    }
                                }
                            }
                            Box(
                                modifier =
                                    Modifier
                                        .weight(1f)
                                        .fillMaxWidth()
                                        .nestedScroll(blockScroll)
                                        .onSizeChanged { viewport = it },
                            ) {
                                Column(
                                    modifier =
                                        Modifier
                                            .fillMaxWidth()
                                            .verticalScroll(vScroll),
                                ) {
                                    Row(
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .height(contentHeight),
                                    ) {
                                        TimeAxis(
                                            width = leftGutter,
                                            height = contentHeight,
                                            pad = labelPad,
                                            cell = CellHeight,
                                        )
                                        Row(
                                            modifier =
                                                Modifier.pointerInput(
                                                    pageIndex,
                                                    columnWidthPx,
                                                    cellHeightPx,
                                                    labelPadPx,
                                                    scopeStartsAt,
                                                    scopeEndsAt,
                                                ) {
                                                    fun hit(position: Offset): HalfHourSlot? {
                                                        if (columnWidthPx <= 0f || cellHeightPx <= 0f) return null
                                                        val y = position.y - labelPadPx
                                                        if (y < 0f) return null
                                                        val row = (y / cellHeightPx).toInt()
                                                        val col = (position.x / columnWidthPx).toInt()
                                                        val cols = columnsState.value
                                                        if (col < 0 || col >= cols.size) return null
                                                        return cols.getOrNull(col)?.getOrNull(row)
                                                    }

                                                    fun inScope(slot: HalfHourSlot): Boolean =
                                                        AvailabilityConverter.isSlotInScope(
                                                            slot,
                                                            scopeStartsAt,
                                                            scopeEndsAt,
                                                        )
                                                    awaitEachGesture {
                                                        val down = awaitFirstDown(requireUnconsumed = false)
                                                        val start = hit(down.position)
                                                        if (
                                                            start == null ||
                                                            !readyState.value ||
                                                            !inScope(start)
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
                                                        try {
                                                            while (true) {
                                                                val event = awaitPointerEvent()
                                                                val next =
                                                                    event.changes.firstOrNull { it.id == down.id }
                                                                        ?: break
                                                                if (!next.pressed) break
                                                                val slot = hit(next.position)
                                                                if (slot != null && inScope(slot)) {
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
                                                                next.consume()
                                                            }
                                                        } finally {
                                                            blockUserScroll.value = false
                                                        }
                                                    }
                                                },
                                        ) {
                                            pageColumns.forEachIndexed { columnIndex, day ->
                                                Column(
                                                    modifier =
                                                        Modifier
                                                            .width(columnWidth)
                                                            .padding(top = labelPad, bottom = labelPad),
                                                ) {
                                                    day.forEach { slot ->
                                                        SlotCell(
                                                            slot = slot,
                                                            columnIndex = columnIndex,
                                                            columnCount = pageColumns.size,
                                                            selected = slotKey(slot) in selectedKeys,
                                                            scopeStartsAt = scopeStartsAt,
                                                            scopeEndsAt = scopeEndsAt,
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                        Spacer(modifier = Modifier.weight(1f).fillMaxHeight())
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
                    .padding(horizontal = 20.dp, vertical = 8.dp)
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
private fun SlotCell(
    slot: HalfHourSlot,
    columnIndex: Int,
    columnCount: Int,
    selected: Boolean,
    scopeStartsAt: String?,
    scopeEndsAt: String?,
) {
    val inScope = AvailabilityConverter.isSlotInScope(slot, scopeStartsAt, scopeEndsAt)
    val color =
        when {
            !inScope -> BlockedColor
            selected -> AvailableColor
            else -> EmptyCellColor
        }
    val hourBoundary = slot.startMin == 0
    val lastRow = slot.endHour == 24 && slot.endMin == 0
    val lastColumn = columnIndex == columnCount - 1
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(CellHeight)
                .background(color)
                .drawBehind {
                    val hourPx = 1.5.dp.toPx()
                    val halfPx = 1.dp.toPx()
                    val topWidth = if (hourBoundary) hourPx else halfPx
                    val topColor = if (hourBoundary) HourLine else HalfLine
                    drawLine(
                        topColor,
                        Offset(0f, topWidth / 2f),
                        Offset(size.width, topWidth / 2f),
                        topWidth,
                    )
                    drawLine(EdgeLine, Offset(0f, 0f), Offset(0f, size.height), halfPx)
                    if (lastColumn) {
                        drawLine(
                            EdgeLine,
                            Offset(size.width, 0f),
                            Offset(size.width, size.height),
                            halfPx,
                        )
                    }
                    if (lastRow) {
                        drawLine(
                            HourLine,
                            Offset(0f, size.height - hourPx / 2f),
                            Offset(size.width, size.height - hourPx / 2f),
                            hourPx,
                        )
                    }
                },
    )
}

@Composable
private fun TimeAxis(
    width: Dp,
    height: Dp,
    pad: Dp,
    cell: Dp,
) {
    val ticks = remember { AvailabilityGrid.halfHourTicks() }
    val hours = remember { AvailabilityGrid.hourBoundaries() }
    Box(modifier = Modifier.width(width).height(height)) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val padPx = pad.toPx()
            val cellPx = cell.toPx()
            val tick = 16.dp.toPx()
            val stroke = 2.dp.toPx()
            ticks.forEach { row ->
                val y = padPx + row * cellPx
                drawLine(
                    color = TickColor,
                    start = Offset(size.width - tick, y),
                    end = Offset(size.width, y),
                    strokeWidth = stroke,
                )
            }
        }
        hours.forEach { boundary ->
            BoundaryLabel(
                text = "%02d:00".format(AvailabilityGrid.hourForBoundary(boundary)),
                y = pad + cell * boundary,
            )
        }
    }
}

@Composable
private fun BoundaryLabel(
    text: String,
    y: Dp,
) {
    Text(
        text = text,
        fontSize = 10.sp,
        fontWeight = FontWeight.Medium,
        color = Muted,
        textAlign = TextAlign.End,
        maxLines = 1,
        modifier =
            Modifier
                .offset(y = y)
                .layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints)
                    val width = if (constraints.hasBoundedWidth) constraints.maxWidth else placeable.width
                    layout(width, 0) {
                        placeable.place(0, -placeable.height / 2)
                    }
                }
                .fillMaxWidth()
                .padding(end = 18.dp),
    )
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

private fun emphasizeDigits(text: String) =
    buildAnnotatedString {
        var index = 0
        while (index < text.length) {
            if (text[index].isDigit()) {
                val start = index
                while (index < text.length && text[index].isDigit()) index++
                withStyle(SpanStyle(color = Emphasis, fontWeight = FontWeight.Bold)) {
                    append(text.substring(start, index))
                }
            } else {
                append(text[index])
                index++
            }
        }
    }

private fun slotKey(slot: HalfHourSlot): String = "${slot.dateIso.take(10)}|${slot.startHour}|${slot.startMin}"

private fun dateHeader(iso: String): String {
    val day = LocalDate.parse(iso.take(10))
    val dow = day.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.KOREAN)
    return "${day.monthValue}.${day.dayOfMonth}\n$dow"
}

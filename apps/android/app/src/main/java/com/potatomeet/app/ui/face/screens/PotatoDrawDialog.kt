package com.potatomeet.app.ui.face.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.potatomeet.app.data.remote.dto.MeetingMemberDto
import com.potatomeet.app.data.remote.dto.PotatoDrawAssignmentDto
import com.potatomeet.app.data.remote.dto.PotatoDrawDto
import com.potatomeet.app.ui.theme.PotatoMeetTheme
import kotlinx.coroutines.delay

private val Ink = Color(0xFF443529)
private val Muted = Color(0xFF686159)
private val Gold = Color(0xFFFFD54F)
private val Cream = Color(0xFFFFFCF3)
private val ChipCream = Color(0xFFFFE9AA)
private val ChipGray = Color(0xFFF1F0EC)

@Composable
fun PotatoDrawDialog(
    members: List<MeetingMemberDto>,
    myMemberId: String?,
    draw: PotatoDrawDto?,
    loading: Boolean,
    submitting: Boolean,
    error: String?,
    onRetry: () -> Unit,
    onDraw: (List<String>, List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        PotatoDrawPanel(members, myMemberId, draw, loading, submitting, error, onRetry, onDraw, onDismiss)
    }
}

@Composable
internal fun PotatoDrawPanel(
    members: List<MeetingMemberDto>,
    myMemberId: String?,
    draw: PotatoDrawDto?,
    loading: Boolean,
    submitting: Boolean,
    error: String?,
    onRetry: () -> Unit,
    onDraw: (List<String>, List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val selectable = members.filter { !it.id.isNullOrBlank() }.distinctBy { it.id }
    var excluded by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var countLimit by rememberSaveable { mutableStateOf<Int?>(null) }
    var notes by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var editingDrawId by rememberSaveable { mutableStateOf<String?>(null) }
    var animating by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(animating, error) {
        if (animating) {
            if (error == null) delay(950)
            animating = false
        }
    }
    val selectedIds = selectable.mapNotNull { it.id }.filterNot { it in excluded }
    val count = minOf(countLimit ?: selectedIds.size, selectedIds.size)
    val labels = List(count) { notes.getOrNull(it) ?: "" }
    val busy = (submitting || animating) && error == null
    val result = draw?.takeUnless { editingDrawId == it.id }
    val showingResult = result != null && !busy
    val scroll = rememberScrollState()
    LaunchedEffect(busy, showingResult) { scroll.scrollTo(0) }
    Surface(
        color = Cream,
        shape = RoundedCornerShape(24.dp),
        modifier = Modifier.widthIn(max = 460.dp).fillMaxWidth().heightIn(max = 700.dp),
    ) {
        Column(Modifier.padding(horizontal = 18.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (showingResult) "감자 뽑기 결과" else "감자 뽑기",
                    Modifier.weight(1f).semantics { heading() },
                    color = Ink, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold,
                )
                IconButton(onClick = onDismiss, modifier = Modifier.semantics { contentDescription = "닫기" }) {
                    Text("×", color = Muted, fontSize = 27.sp)
                }
            }
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(scroll).padding(vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (showingResult) {
                        ResultBubble(result!!.assignments.find { it.memberId == myMemberId }?.label)
                    }
                    PotatoFarm(Modifier.fillMaxWidth().height(98.dp), harvesting = busy, harvested = showingResult)
                }
                if (error != null) {
                    Text(error, color = MaterialTheme.colorScheme.error, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    TextButton(onClick = onRetry) { Text("다시 불러오기") }
                }
                when {
                    busy -> Box(Modifier.fillMaxWidth().padding(vertical = 20.dp), contentAlignment = Alignment.Center) {
                        DrawingStatus()
                    }
                    loading -> Row(Modifier.padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), color = Ink, strokeWidth = 2.dp)
                        Text("모임의 감자밭을 불러오는 중…", color = Muted)
                    }
                    result != null -> PotatoResults(selectable, result)
                    else -> {
                        Participants(selectable, excluded, selectedIds.size) { id ->
                            excluded = ArrayList(if (id in excluded) excluded - id else excluded + id)
                        }
                        PotatoCount(count, selectedIds.size) { n ->
                            countLimit = n.takeIf { it < selectedIds.size }
                        }
                        if (count > 0) {
                            Column {
                                Text("감자 속 쪽지", color = Ink, fontWeight = FontWeight.Bold)
                                Text("내용을 작성해주세요. 예 : 꽝", color = Muted, fontSize = 13.sp)
                            }
                            labels.forEachIndexed { index, note ->
                                OutlinedTextField(
                                    value = note,
                                    onValueChange = { next ->
                                        if (next.length <= 80) {
                                            val updated = ArrayList(notes)
                                            while (updated.size <= index) updated.add(labels[updated.size])
                                            updated[index] = next
                                            notes = updated
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    label = { Text("감자 ${index + 1}") },
                                    placeholder = { Text("역할이나 벌칙 입력") },
                                    singleLine = true,
                                    shape = RoundedCornerShape(14.dp),
                                )
                            }
                        }
                    }
                }
            }
            if (!loading && !busy) {
                Button(
                    onClick = {
                        if (result != null) {
                            editingDrawId = result.id
                        } else {
                            animating = true
                            onDraw(selectedIds, labels.map { it.trim() })
                        }
                    },
                    enabled = error == null && (result != null || (count > 0 && labels.all { it.isNotBlank() })),
                    modifier = Modifier.padding(top = 8.dp).fillMaxWidth().heightIn(min = 50.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Ink),
                ) {
                    Text(if (result == null) "감자 뽑기" else "다시 뽑기", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Participants(members: List<MeetingMemberDto>, excluded: List<String>, selected: Int, onToggle: (String) -> Unit) {
    Column {
        Text("참가자 · ${selected}명", color = Ink, fontWeight = FontWeight.Bold)
        if (members.isEmpty()) {
            Text("선택할 수 있는 참가자가 없어요.", color = Muted)
        } else if (selected == 0) {
            Text("이름을 눌러 한 명 이상 선택해 주세요.", color = Muted)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            members.forEach { member ->
                val id = member.id ?: return@forEach
                val active = id !in excluded
                FilterChip(
                    selected = active,
                    onClick = { onToggle(id) },
                    label = { Text(if (active) "✓ ${member.nickname}" else member.nickname) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = ChipCream, selectedLabelColor = Ink,
                        containerColor = ChipGray, labelColor = Muted,
                    ),
                    border = null,
                    shape = RoundedCornerShape(18.dp),
                )
            }
        }
    }
}

@Composable
private fun PotatoCount(count: Int, max: Int, onChange: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().background(Color.White, RoundedCornerShape(14.dp)).padding(horizontal = 12.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("감자 수", color = Ink, fontWeight = FontWeight.Bold)
                Text("최대 ${max}개", color = Muted, fontSize = 13.sp)
            }
            IconButton(onClick = { onChange(count - 1) }, enabled = count > 1, modifier = Modifier.semantics { contentDescription = "감자 수 줄이기" }) {
                Text("−", fontSize = 22.sp)
            }
            Text("$count", color = Ink, fontWeight = FontWeight.Bold)
            IconButton(onClick = { onChange(count + 1) }, enabled = count < max, modifier = Modifier.semantics { contentDescription = "감자 수 늘리기" }) {
                Text("+", fontSize = 22.sp)
            }
        }
    }
}

@Composable
private fun DrawingStatus() {
    var dots by remember { mutableStateOf(1) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(400)
            dots = dots % 3 + 1
        }
    }
    Row(Modifier.semantics(mergeDescendants = true) { contentDescription = "감자를 뽑는 중" }) {
        Text("감자를 뽑는 중", color = Ink)
        Text(".".repeat(dots), modifier = Modifier.widthIn(min = 24.dp), color = Ink)
    }
}

@Composable
private fun ResultBubble(label: String?) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp)
            .background(ChipCream, RoundedCornerShape(18.dp)).padding(14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text("내 감자", color = Ink, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        Text(label ?: "이번 뽑기에 참여하지 않았어요.", color = Ink, fontSize = 20.sp,
            fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
    }
    Canvas(Modifier.size(22.dp, 12.dp)) {
        drawPath(Path().apply {
            moveTo(0f, 0f)
            lineTo(size.width, 0f)
            lineTo(size.width / 2, size.height)
            close()
        }, ChipCream)
    }
}

@Composable
private fun PotatoResults(members: List<MeetingMemberDto>, draw: PotatoDrawDto) {
    val names = members.associate { it.id to it.nickname }
    Text("참가자별 결과", color = Ink, fontWeight = FontWeight.Bold)
    draw.assignments.forEach { assignment ->
        Row(
            Modifier.fillMaxWidth().background(Color.White, RoundedCornerShape(12.dp)).padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(names[assignment.memberId] ?: "이전 참가자", modifier = Modifier.weight(1f), color = Muted)
            Text(assignment.label, modifier = Modifier.weight(1f), color = Ink, fontWeight = FontWeight.Bold)
        }
    }
}

private val previewMembers = listOf("수미", "두백", "홍영", "자영", "대지").mapIndexed { index, name ->
    MeetingMemberDto(id = index.toString(), nickname = name)
}

@Preview(name = "감자 뽑기 설정", widthDp = 360, showBackground = true)
@Composable
private fun DrawSetupPreview() {
    PotatoMeetTheme { PotatoDrawPanel(previewMembers, "0", null, false, false, null, {}, { _, _ -> }, {}) }
}

@Preview(name = "감자 뽑기 결과", widthDp = 360, showBackground = true)
@Composable
private fun DrawResultPreview() {
    val draw = PotatoDrawDto("preview", previewMembers.mapIndexed { index, m -> PotatoDrawAssignmentDto(m.id!!, if (index % 2 == 0) "1호차" else "2호차") })
    PotatoMeetTheme { PotatoDrawPanel(previewMembers, "0", draw, false, false, null, {}, { _, _ -> }, {}) }
}

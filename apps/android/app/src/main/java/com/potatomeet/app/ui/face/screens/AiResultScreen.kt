package com.potatomeet.app.ui.face.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.potatomeet.app.R
import com.potatomeet.app.ui.face.RecommendationOption
import com.potatomeet.app.ui.face.components.GraceCountdownCard
import com.potatomeet.app.ui.face.components.TopLogoHeader
import com.potatomeet.app.ui.face.components.WaitStatusCard
import com.potatomeet.app.ui.feature.meeting.ConsDisplay
import com.potatomeet.app.ui.feature.meeting.ResultAction
import com.potatomeet.app.ui.feature.meeting.ResultStep
import com.potatomeet.app.ui.feature.meeting.SchedulePhase
import com.potatomeet.app.ui.theme.PotatoMeetTheme

@Composable
fun AiResultScreen(
    meetingTitle: String,
    step: ResultStep?,
    candidates: List<RecommendationOption>,
    aiSummary: String? = null,
    doneCount: Int = 0,
    memberCount: Int = 0,
    showCollection: Boolean = false,
    inputDeadlineText: String? = null,
    inputRemainingText: String? = null,
    graceRemainingText: String? = null,
    voteDeadlineText: String? = null,
    voteRemainingText: String? = null,
    excludedSoonCount: Int = 0,
    multiSelectIds: Set<String> = emptySet(),
    onToggleCandidateId: ((String) -> Unit)? = null,
    voting: Boolean = false,
    canOpenResult: Boolean = false,
    aiComparing: Boolean = false,
    failed: Boolean = false,
    isLoading: Boolean = false,
    onBackClick: () -> Unit,
    onConfirmFinal: (selectedTimeText: String) -> Unit,
) {
    var selectedIndex by remember(candidates) { mutableStateOf(0) }
    val action = SchedulePhase.resultAction(voting, canOpenResult, failed, step)
    val confirmLabel =
        when (action) {
            ResultAction.VOTE -> stringResource(R.string.ai_result_confirm_vote, multiSelectIds.size)
            ResultAction.OPEN_RESULT -> stringResource(R.string.ai_result_confirm_result)
            ResultAction.READJUST -> stringResource(R.string.ai_result_readjust)
            ResultAction.WAIT_GRACE -> stringResource(R.string.ai_result_button_grace)
            ResultAction.CALCULATING -> stringResource(R.string.ai_result_button_calculating)
            ResultAction.WAIT_INPUT -> stringResource(R.string.ai_result_button_input)
        }
    val confirmEnabled =
        SchedulePhase.resultButtonEnabled(isLoading, voting, canOpenResult, candidates.size)

    Column(modifier = Modifier.fillMaxSize()) {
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
                    .padding(horizontal = 20.dp)
                    .verticalScroll(rememberScrollState()),
        ) {
            Text(
                text = stringResource(R.string.ai_result_title),
                fontSize = 22.sp,
                fontWeight = FontWeight.ExtraBold,
                color = Color(0xFF333333),
            )
            Text(
                text =
                    if (meetingTitle.isNotBlank()) {
                        stringResource(R.string.ai_result_subtitle_named, meetingTitle)
                    } else {
                        stringResource(R.string.ai_result_subtitle)
                    },
                fontSize = 13.sp,
                color = Color(0xFF777777),
            )
            Spacer(modifier = Modifier.height(12.dp))
            ResultStepRow(current = step)
            Spacer(modifier = Modifier.height(16.dp))

            when {
                isLoading && candidates.isEmpty() && !showCollection -> {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 40.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(color = Color(0xFFFF9800))
                    }
                }
                failed && candidates.isEmpty() -> {
                    Text(
                        text = stringResource(R.string.ai_result_readjust),
                        fontSize = 14.sp,
                        color = Color(0xFF888888),
                        modifier = Modifier.padding(vertical = 24.dp),
                    )
                }
                step == ResultStep.GRACE && !graceRemainingText.isNullOrBlank() -> {
                    GraceCountdownCard(
                        remainingMillis = 0L,
                        title = stringResource(R.string.ai_result_grace_done),
                        subtitle = stringResource(R.string.ai_result_grace_edit),
                        countdownText = stringResource(R.string.ai_result_grace_left, graceRemainingText),
                        compact = true,
                    )
                }
                step == ResultStep.CALCULATING && candidates.isEmpty() -> {
                    WaitStatusCard(stringResource(R.string.ai_result_calculating))
                }
                step == ResultStep.INPUT && candidates.isEmpty() -> {
                    InputWaitingCard(
                        showCounts = showCollection && memberCount > 0,
                        doneCount = doneCount,
                        memberCount = memberCount,
                        inputDeadlineText = inputDeadlineText,
                        inputRemainingText = inputRemainingText,
                    )
                }
                candidates.isEmpty() -> {
                    Text(
                        text = stringResource(R.string.ai_result_waiting_input),
                        fontSize = 14.sp,
                        color = Color(0xFF888888),
                        modifier = Modifier.padding(vertical = 24.dp),
                    )
                }
            }

            if (!aiSummary.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(12.dp))
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFFFFFDF9)),
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, Color(0xFFFFE082)),
                ) {
                    Text(
                        text = aiSummary,
                        fontSize = 13.sp,
                        color = Color(0xFF333333),
                        softWrap = true,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    )
                }
            }
            if (excludedSoonCount > 0 && candidates.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.ai_result_excluded, excludedSoonCount),
                    fontSize = 12.sp,
                    color = Color(0xFF888888),
                    softWrap = true,
                )
            }
            if (voting && (voteDeadlineText != null || voteRemainingText != null)) {
                Spacer(modifier = Modifier.height(12.dp))
                VoteDeadlineCard(
                    deadlineText = voteDeadlineText,
                    remainingText = voteRemainingText,
                )
            }
            if (aiComparing && candidates.isNotEmpty()) {
                Spacer(modifier = Modifier.height(12.dp))
                WaitStatusCard(stringResource(R.string.ai_result_ai_comparing))
            }
            if (candidates.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                candidates.forEachIndexed { index, option ->
                    CandidateCard(
                        index = index,
                        option = option,
                        multiSelectIds = multiSelectIds,
                        onToggleCandidateId = onToggleCandidateId,
                        selectedIndex = selectedIndex,
                        onSelectIndex = { selectedIndex = it },
                    )
                }
                Spacer(modifier = Modifier.height(16.dp))
            }
        }

        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .background(Color(0xFFFFFCF3))
                    .padding(20.dp),
        ) {
            Button(
                onClick = {
                    val text =
                        when {
                            onToggleCandidateId != null -> {
                                candidates
                                    .filter { multiSelectIds.contains(it.candidateId) }
                                    .joinToString(", ") { it.timeText }
                                    .ifBlank { candidates.getOrNull(selectedIndex)?.timeText.orEmpty() }
                            }
                            else -> candidates.getOrNull(selectedIndex)?.timeText.orEmpty()
                        }
                    onConfirmFinal(text)
                },
                enabled = confirmEnabled,
                modifier = Modifier.fillMaxWidth().height(52.dp),
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = Color(0xFFFFD54F),
                        contentColor = Color(0xFF3C1E1E),
                        disabledContainerColor = Color(0xFFFFE082),
                        disabledContentColor = Color(0xFF8D6E63),
                    ),
                shape = RoundedCornerShape(26.dp),
            ) {
                Text(
                    text = confirmLabel,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ResultStepRow(current: ResultStep?) {
    val steps =
        listOf(
            ResultStep.INPUT to R.string.ai_result_step_input,
            ResultStep.GRACE to R.string.ai_result_step_grace,
            ResultStep.CALCULATING to R.string.ai_result_step_calc,
            ResultStep.VOTE to R.string.ai_result_step_vote,
            ResultStep.CONFIRMED to R.string.ai_result_step_confirm,
        )
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        steps.forEachIndexed { index, (step, label) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (index > 0) {
                    Text(text = " → ", fontSize = 11.sp, color = Color(0xFFD7CCC8))
                }
                val done = current != null && step.ordinal < current.ordinal
                val active = step == current
                Text(
                    text = (if (done) "✓ " else "") + stringResource(label),
                    fontSize = 12.sp,
                    maxLines = 1,
                    fontWeight = if (active || done) FontWeight.Bold else FontWeight.Normal,
                    color =
                        when {
                            active -> Color(0xFFFF8F00)
                            done -> Color(0xFF8D6E63)
                            else -> Color(0xFFB0A090)
                        },
                )
            }
        }
    }
}

@Composable
private fun InputWaitingCard(
    showCounts: Boolean,
    doneCount: Int,
    memberCount: Int,
    inputDeadlineText: String?,
    inputRemainingText: String?,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Color(0xFFFFFDF9)),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, Color(0xFFFFE082)),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            if (showCounts) {
                Text(
                    text = stringResource(R.string.ai_result_done_count, doneCount, memberCount),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF333333),
                )
            }
            if (inputDeadlineText != null) {
                Text(
                    text = stringResource(R.string.ai_result_input_deadline, inputDeadlineText),
                    fontSize = 13.sp,
                    color = Color(0xFF333333),
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            if (inputRemainingText != null) {
                Text(
                    text = stringResource(R.string.ai_result_remaining, inputRemainingText),
                    fontSize = 16.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFFFF8F00),
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            Text(
                text = stringResource(R.string.ai_result_waiting_input),
                fontSize = 12.sp,
                color = Color(0xFF888888),
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}

@Composable
private fun VoteDeadlineCard(
    deadlineText: String?,
    remainingText: String?,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Color(0xFFFFFDF9)),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, Color(0xFFFFE082)),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            if (deadlineText != null) {
                Text(
                    text = stringResource(R.string.ai_result_vote_deadline, deadlineText),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF333333),
                )
            }
            if (remainingText != null) {
                Text(
                    text = stringResource(R.string.ai_result_remaining, remainingText),
                    fontSize = 16.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFFFF8F00),
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun CandidateCard(
    index: Int,
    option: RecommendationOption,
    multiSelectIds: Set<String>,
    onToggleCandidateId: ((String) -> Unit)?,
    selectedIndex: Int,
    onSelectIndex: (Int) -> Unit,
) {
    val candidateId = option.candidateId.orEmpty()
    val multiOn = onToggleCandidateId != null && candidateId.isNotBlank()
    val isSelected =
        if (multiOn) {
            multiSelectIds.contains(candidateId)
        } else {
            index == selectedIndex
        }
    val rankLabel =
        when (index) {
            0 -> "1위 (최적 추천)"
            else -> "${index + 1}위"
        }
    Card(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(vertical = 6.dp)
                .clickable {
                    if (multiOn) {
                        onToggleCandidateId?.invoke(candidateId)
                    } else {
                        onSelectIndex(index)
                    }
                },
        colors = CardDefaults.cardColors(containerColor = Color.White),
        shape = RoundedCornerShape(16.dp),
        border =
            BorderStroke(
                width = if (isSelected) 2.dp else 1.dp,
                color = if (isSelected) Color(0xFFFF8F00) else Color(0xFFE0E0E0),
            ),
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = option.rank.ifBlank { rankLabel },
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (index == 0) Color(0xFFFF8F00) else Color.Gray,
                )
                if (multiOn && isSelected) {
                    Text(
                        text = "✓",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFFFF8F00),
                    )
                }
            }
            Text(
                text = option.timeText,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFF333333),
                softWrap = true,
                modifier = Modifier.padding(top = 4.dp),
            )
            Text(
                text = option.infoText,
                fontSize = 13.sp,
                color = Color(0xFF333333),
                softWrap = true,
                modifier = Modifier.padding(top = 2.dp),
            )
            if (option.nicknameText.isNotBlank()) {
                Text(
                    text = option.nicknameText,
                    fontSize = 12.sp,
                    color = Color(0xFF666666),
                    softWrap = true,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            val consDisplay = SchedulePhase.consDisplay(option.hasComparison, option.cons.size)
            if (option.hasComparison) {
                Text(
                    text = stringResource(R.string.ai_result_pros),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF333333),
                    modifier = Modifier.padding(top = 8.dp),
                )
                option.pros.forEach { line ->
                    Text(
                        text = line,
                        fontSize = 12.sp,
                        color = Color(0xFF666666),
                        softWrap = true,
                    )
                }
            }
            if (consDisplay != ConsDisplay.HIDDEN) {
                Text(
                    text = stringResource(R.string.ai_result_cons),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF333333),
                    modifier = Modifier.padding(top = 6.dp),
                )
                if (consDisplay == ConsDisplay.NONE) {
                    Text(
                        text = stringResource(R.string.ai_result_no_cons),
                        fontSize = 12.sp,
                        color = Color(0xFF666666),
                        softWrap = true,
                    )
                } else {
                    option.cons.forEach { line ->
                        Text(
                            text = line,
                            fontSize = 12.sp,
                            color = Color(0xFF666666),
                            softWrap = true,
                        )
                    }
                }
            }
        }
    }
}

@Preview(name = "투표 중", widthDp = 360, showBackground = true)
@Composable
private fun AiResultVotingPreview() {
    PotatoMeetTheme {
        AiResultScreen(
            meetingTitle = "감자 모임",
            step = ResultStep.VOTE,
            aiSummary = "1위는 저녁에 가장 많은 사람이 겹칩니다.",
            voting = true,
            voteDeadlineText = "12월 3일(목) 18:00",
            voteRemainingText = "02:14:35",
            candidates =
                listOf(
                    RecommendationOption(
                        rank = "1위 (최적 추천)",
                        rankColor = Color(0xFFFFB300),
                        timeText = "12월 4일 (금) 19:00 ~ 21:00",
                        infoText = "3명 가능 · 득표 2\n감자, 고구마",
                        fitRate = "3",
                        candidateId = "c1",
                        pros = listOf("저녁 시간", "참여 인원이 많음"),
                        cons = listOf("다음 날 일정과 이어짐"),
                    ),
                ),
            onBackClick = {},
            onConfirmFinal = {},
        )
    }
}

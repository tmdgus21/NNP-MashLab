package com.potatomeet.app.ui.face.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.potatomeet.app.ui.feature.meeting.SchedulePhase
import kotlinx.coroutines.delay

@Composable
fun rememberGraceRemainingMillis(
    graceUntil: String?,
    serverTime: String?,
    sampledAtDeviceMillis: Long?,
): Long? {
    val sampleAt = sampledAtDeviceMillis ?: System.currentTimeMillis()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(graceUntil, serverTime, sampleAt) {
        while (true) {
            now = System.currentTimeMillis()
            val left =
                SchedulePhase.graceRemainingMillis(
                    graceUntil,
                    serverTime,
                    sampleAt,
                    now,
                )
            if (left == null || left <= 0L) break
            delay(1_000)
        }
    }
    return SchedulePhase.graceRemainingMillis(graceUntil, serverTime, sampleAt, now)
}

@Composable
fun rememberAiClock(ticking: Boolean): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(ticking) {
        if (!ticking) return@LaunchedEffect
        while (true) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }
    return now
}

@Composable
fun GraceCountdownCard(
    remainingMillis: Long,
    title: String = "모든 참여자가 입력을 완료했습니다.",
    subtitle: String = "남은 시간 동안 일정을 수정할 수 있습니다.",
    countdownText: String? = null,
    compact: Boolean = false,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Color(0xFFFFFDF9)),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, Color(0xFFFFE082)),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = title,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFF333333),
            )
            Text(
                text = subtitle,
                fontSize = 12.sp,
                color = Color(0xFF888888),
            )
            Text(
                text = countdownText ?: SchedulePhase.formatCountdown(remainingMillis),
                fontSize = if (compact) 16.sp else 22.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                color = Color(0xFFFF8F00),
                modifier = Modifier.padding(top = if (compact) 4.dp else 8.dp),
            )
        }
    }
}

@Composable
fun WaitStatusCard(message: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, Color(0xFFFFE082)),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(22.dp),
                color = Color(0xFFFF9800),
                strokeWidth = 2.dp,
            )
            Text(
                text = message,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFF333333),
            )
        }
    }
}

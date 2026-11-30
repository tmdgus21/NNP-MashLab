package com.potatomeet.app.ui.face

import android.app.Activity
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.potatomeet.app.core.TimeFmt
import com.potatomeet.app.ui.face.components.rememberAiClock
import com.potatomeet.app.ui.face.components.rememberGraceRemainingMillis
import com.potatomeet.app.ui.feature.meeting.SchedulePhase
import kotlinx.coroutines.delay
import com.potatomeet.app.data.remote.dto.MeetingDto
import com.potatomeet.app.ui.face.screens.AiResultScreen
import com.potatomeet.app.ui.face.screens.CreateRoomScreen
import com.potatomeet.app.ui.face.screens.EditUnavailableScreen
import com.potatomeet.app.ui.face.screens.FriendsScreen
import com.potatomeet.app.core.InviteLinkParser
import com.potatomeet.app.ui.face.screens.HomeScreen
import com.potatomeet.app.ui.face.screens.InviteConfirmScreen
import com.potatomeet.app.ui.face.screens.LoginScreen
import com.potatomeet.app.ui.face.screens.PasswordResetScreen
import com.potatomeet.app.ui.face.screens.MyPageScreen
import com.potatomeet.app.ui.face.screens.PotatoDrawDialog
import com.potatomeet.app.ui.feature.meeting.PotatoDrawViewModel
import com.potatomeet.app.ui.face.screens.ResultScreen
import com.potatomeet.app.ui.face.screens.RoomDetailScreen
import com.potatomeet.app.ui.face.screens.SignUpScreen
// Legacy step screens + CreateAppointmentStep3TimeScreen + submitAvailability are kept on disk
// for later restore; FaceRoot no longer routes to them.
import com.potatomeet.app.ui.feature.auth.AuthEvent
import com.potatomeet.app.ui.feature.auth.AuthViewModel
import com.potatomeet.app.ui.feature.meeting.MeetingEvent
import com.potatomeet.app.ui.feature.meeting.MeetingViewModel

/**
 * Face navigation: Home → CreateRoom → RoomDetail → EditUnavailable / AiResult.
 * Auth OTP + schedule APIs wired; EditUnavailable submits 30-min availability.
 */
@Composable
fun FaceRoot(
    deepLinkInviteCode: String? = null,
    onDeepLinkInviteConsumed: () -> Unit = {},
    authViewModel: AuthViewModel = hiltViewModel(),
    meetingViewModel: MeetingViewModel = hiltViewModel(),
) {
    val activity = LocalContext.current as? Activity
    val context = LocalContext.current
    val authState by authViewModel.uiState.collectAsStateWithLifecycle()
    val meetingState by meetingViewModel.uiState.collectAsStateWithLifecycle()

    val currentScreen = remember { mutableStateOf("login") }
    val loggedInNickname = remember { mutableStateOf("") }
    val loggedInId = remember { mutableStateOf("") }
    val pendingInviteCode = remember { mutableStateOf<String?>(null) }

    val roomTitle = remember { mutableStateOf("") }
    val roomDesc = remember { mutableStateOf("") }
    val selectedDates = remember { mutableStateListOf<String>() }
    val localUnavailable = remember { mutableStateListOf<UnavailableSlot>() }
    val detailAppointment = remember { mutableStateOf<Appointment?>(null) }

    val appointmentsList = meetingState.meetings.map { it.toAppointment() }
    val graceUntil = meetingState.collection?.graceUntil
    val collectionServerTime = meetingState.collection?.serverTime
    val graceRemaining =
        rememberGraceRemainingMillis(
            graceUntil,
            collectionServerTime,
            meetingState.collectionObservedAtMillis,
        )
    val graceLeft = graceRemaining?.takeIf { it > 0L }
    val inputDeadlineRemaining =
        rememberGraceRemainingMillis(
            meetingState.collection?.closesAt,
            collectionServerTime,
            meetingState.collectionObservedAtMillis,
        )
    val voteRemaining =
        rememberGraceRemainingMillis(
            meetingState.votingEndsAt,
            meetingState.candidatesServerTime,
            meetingState.candidatesObservedAtMillis,
        )
    val resultStep =
        SchedulePhase.resultStep(
            meetingStatus = meetingState.activeMeeting?.status.orEmpty(),
            collectionStatus = meetingState.collection?.status,
            graceUntilPresent = !graceUntil.isNullOrBlank(),
            graceRemainingMillis = graceRemaining,
            candidateCount = meetingState.candidates.size,
        )
    var watchAiClose by remember { mutableStateOf(false) }
    val voteDeadlineDue = voteRemaining != null && voteRemaining <= 0L
    val inputDeadlineDue = inputDeadlineRemaining != null && inputDeadlineRemaining <= 0L
    val waitingForClose =
        SchedulePhase.isCoordinating(
            meetingStatus = meetingState.activeMeeting?.status.orEmpty(),
            collectionStatus = meetingState.collection?.status,
            graceUntilPresent = !graceUntil.isNullOrBlank(),
            graceRemainingMillis = graceRemaining,
            candidateCount = meetingState.candidates.size,
        )
    val phaseTicking =
        waitingForClose ||
            (meetingState.candidates.isNotEmpty() && meetingState.aiSummary.isNullOrBlank())
    val phaseNow = rememberAiClock(phaseTicking)
    val coordinating =
        SchedulePhase.isCoordinationVisible(
            meetingState.coordinationWaitStartedAtMillis,
            phaseNow,
        )
    val aiComparing =
        SchedulePhase.isAiComparing(
            meetingState.aiWaitStartedAtMillis,
            phaseNow,
            meetingState.aiSummary,
            meetingState.candidates.size,
        )
    LaunchedEffect(waitingForClose) {
        meetingViewModel.noteCoordinationWait(waitingForClose)
    }
    LaunchedEffect(graceUntil, waitingForClose) {
        if (graceUntil.isNullOrBlank() || !waitingForClose) return@LaunchedEffect
        while (true) {
            val state = meetingViewModel.uiState.value
            val stillWaiting =
                SchedulePhase.isCoordinating(
                    meetingStatus = state.activeMeeting?.status.orEmpty(),
                    collectionStatus = state.collection?.status,
                    graceUntilPresent = state.collection?.graceUntil == graceUntil,
                    graceRemainingMillis = 0L,
                    candidateCount = state.candidates.size,
                )
            if (!stillWaiting) return@LaunchedEffect
            val started = state.coordinationWaitStartedAtMillis
            if (started != null &&
                System.currentTimeMillis() - started >= SchedulePhase.COORDINATION_WAIT_MS
            ) {
                return@LaunchedEffect
            }
            meetingViewModel.refreshActive()
            delay(15_000)
        }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME && currentScreen.value == "ai_result") {
                    meetingViewModel.refreshActive()
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(currentScreen.value) {
        if (currentScreen.value == "ai_result") {
            meetingViewModel.refreshActive()
        }
    }
    LaunchedEffect(
        currentScreen.value,
        meetingState.activeMeeting?.status,
        meetingState.candidatesStatus,
    ) {
        val onAi = currentScreen.value == "ai_result"
        val confirmed =
            meetingState.activeMeeting?.status.equals("CONFIRMED", ignoreCase = true) ||
                meetingState.candidatesStatus.equals("CONFIRMED", ignoreCase = true)
        if (!onAi) {
            watchAiClose = false
            return@LaunchedEffect
        }
        if (!confirmed) {
            watchAiClose = true
            return@LaunchedEffect
        }
        if (watchAiClose) {
            watchAiClose = false
            currentScreen.value = "result"
        }
    }
    LaunchedEffect(currentScreen.value, meetingState.votingEndsAt, voteDeadlineDue, meetingState.candidatesStatus) {
        val voting =
            currentScreen.value == "ai_result" &&
                voteDeadlineDue &&
                meetingState.candidatesStatus.equals("VOTING", ignoreCase = true)
        if (!voting) return@LaunchedEffect
        val started = System.currentTimeMillis()
        while (System.currentTimeMillis() - started < SchedulePhase.COORDINATION_WAIT_MS) {
            val state = meetingViewModel.uiState.value
            val stillVoting =
                state.candidatesStatus.equals("VOTING", ignoreCase = true) &&
                    !state.activeMeeting?.status.equals("CONFIRMED", ignoreCase = true)
            if (!stillVoting) return@LaunchedEffect
            meetingViewModel.refreshActive()
            delay(15_000)
        }
    }
    LaunchedEffect(
        currentScreen.value,
        meetingState.collection?.closesAt,
        inputDeadlineDue,
        meetingState.collection?.status,
        meetingState.activeMeeting?.status,
    ) {
        val due =
            currentScreen.value == "ai_result" &&
                inputDeadlineDue &&
                meetingState.activeMeeting?.status.equals("COLLECTING", ignoreCase = true) &&
                meetingState.collection?.status.equals("OPEN", ignoreCase = true)
        if (!due) return@LaunchedEffect
        val started = System.currentTimeMillis()
        while (System.currentTimeMillis() - started < SchedulePhase.COORDINATION_WAIT_MS) {
            val state = meetingViewModel.uiState.value
            val stillOpen =
                state.activeMeeting?.status.equals("COLLECTING", ignoreCase = true) &&
                    state.collection?.status.equals("OPEN", ignoreCase = true)
            if (!stillOpen) return@LaunchedEffect
            meetingViewModel.refreshActive()
            delay(15_000)
        }
    }

    fun goInviteConfirm(code: String) {
        pendingInviteCode.value = code
        if (authState.isLoggedIn && !authState.checkingSession) {
            currentScreen.value = "invite_confirm"
        } else if (!authState.checkingSession) {
            currentScreen.value = "login"
        }
    }

    LaunchedEffect(deepLinkInviteCode) {
        val code = InviteLinkParser.normalize(deepLinkInviteCode) ?: return@LaunchedEffect
        onDeepLinkInviteConsumed()
        goInviteConfirm(code)
    }

    LaunchedEffect(Unit) {
        authViewModel.events.collect { event ->
            when (event) {
                is AuthEvent.Toast -> Toast.makeText(context, event.message, Toast.LENGTH_SHORT).show()
                AuthEvent.PasswordResetCompleted -> {
                    Toast.makeText(context, "비밀번호를 변경했습니다. 다시 로그인해 주세요.", Toast.LENGTH_SHORT).show()
                    currentScreen.value = "login"
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        meetingViewModel.events.collect { event ->
            when (event) {
                is MeetingEvent.Toast -> Toast.makeText(context, event.message, Toast.LENGTH_SHORT).show()
                is MeetingEvent.Navigate -> {
                    val route =
                        when (event.route) {
                            "create_step2", "create_step3", "create_step4" -> "room_detail"
                            "create_ai_recommendation" -> "ai_result"
                            else -> event.route
                        }
                    if (route == "room_detail") {
                        pendingInviteCode.value = null
                        meetingViewModel.uiState.value.activeMeeting
                            ?.toAppointment()
                            ?.let { detailAppointment.value = it }
                    }
                    currentScreen.value = route
                }
            }
        }
    }

    LaunchedEffect(authState.isLoggedIn, authState.checkingSession) {
        if (authState.checkingSession) return@LaunchedEffect
        if (authState.isLoggedIn) {
            val email = authState.email.orEmpty()
            loggedInId.value = email
            loggedInNickname.value =
                authState.nickname?.takeIf { it.isNotBlank() }
                    ?: email.substringBefore('@').ifBlank { "사용자" }
            if (currentScreen.value == "login" || currentScreen.value == "signup") {
                currentScreen.value =
                    if (!pendingInviteCode.value.isNullOrBlank()) {
                        "invite_confirm"
                    } else {
                        "home"
                    }
            }
            meetingViewModel.refreshList()
            meetingViewModel.loadServerBounds()
        } else if (currentScreen.value !in setOf("login", "signup", "password_reset")) {
            meetingViewModel.clearActive()
            // Keep pendingInviteCode so login/OTP can return to invite confirm.
            currentScreen.value = "login"
            loggedInNickname.value = ""
            loggedInId.value = ""
        }
    }

    BackHandler(enabled = currentScreen.value != "login") {
        when (currentScreen.value) {
            "signup" -> currentScreen.value = "login"
            "password_reset" -> {
                authViewModel.clearPasswordReset()
                currentScreen.value = "login"
            }
            "invite_confirm" -> {
                pendingInviteCode.value = null
                currentScreen.value = if (authState.isLoggedIn) "home" else "login"
            }
            "home" -> activity?.finish()
            "friends", "mypage" -> currentScreen.value = "home"
            "create_room" -> currentScreen.value = "home"
            "room_detail" -> currentScreen.value = "home"
            "edit_unavailable" -> currentScreen.value = "room_detail"
            "ai_result" -> currentScreen.value = "room_detail"
            "result" -> currentScreen.value = "home"
            else -> currentScreen.value = "home"
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize().imePadding(),
        color = Color(0xFFFFFCF3),
    ) {
        when {
            authState.checkingSession -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = Color(0xFFFF9800))
                }
            }
            currentScreen.value == "login" -> {
                LoginScreen(
                    isLoading = authState.loginLoading,
                    otpPending = authState.otpPurpose == "LOGIN" && authState.pendingChallenge != null,
                    onRequestOtp = { email, password -> authViewModel.login(email, password) },
                    onVerifyOtp = { code -> authViewModel.verifyOtp(code) },
                    onResendOtp = { authViewModel.resendOtp() },
                    onSignUpClick = {
                        authViewModel.clearPendingOtp()
                        currentScreen.value = "signup"
                    },
                    onPasswordResetClick = {
                        authViewModel.clearPasswordReset()
                        currentScreen.value = "password_reset"
                    },
                )
            }
            currentScreen.value == "password_reset" -> {
                PasswordResetScreen(
                    isLoading = authState.resetLoading,
                    otpPending = authState.otpPurpose == "RESET" && authState.pendingChallenge != null,
                    passwordStep = !authState.resetToken.isNullOrBlank(),
                    serverError = authState.errorMessage,
                    onRequestOtp = { email -> authViewModel.requestPasswordReset(email) },
                    onVerifyOtp = { code -> authViewModel.verifyPasswordReset(code) },
                    onResendOtp = { email -> authViewModel.requestPasswordReset(email) },
                    onConfirm = { password, confirm ->
                        authViewModel.confirmPasswordReset(password, confirm)
                    },
                    onBackClick = {
                        authViewModel.clearPasswordReset()
                        currentScreen.value = "login"
                    },
                )
            }
            currentScreen.value == "signup" -> {
                SignUpScreen(
                    isLoading = authState.registerLoading,
                    otpPending = authState.otpPurpose == "REGISTER" && authState.pendingChallenge != null,
                    onRequestOtp = { email, password, passwordConfirm ->
                        authViewModel.register(email, password, passwordConfirm)
                    },
                    onVerifyOtp = { code -> authViewModel.verifyOtp(code) },
                    onResendOtp = { authViewModel.resendOtp() },
                    onBackClick = {
                        authViewModel.clearPendingOtp()
                        currentScreen.value = "login"
                    },
                )
            }
            currentScreen.value == "invite_confirm" -> {
                if (!authState.isLoggedIn) {
                    LaunchedEffect(Unit) { currentScreen.value = "login" }
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = Color(0xFFFF9800))
                    }
                } else {
                    val code = pendingInviteCode.value.orEmpty()
                    if (code.isBlank()) {
                        LaunchedEffect(Unit) { currentScreen.value = "home" }
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = Color(0xFFFF9800))
                        }
                    } else {
                        InviteConfirmScreen(
                            inviteCode = code,
                            isLoading = meetingState.mutating,
                            errorMessage = meetingState.errorMessage,
                            onJoinClick = {
                                meetingViewModel.joinMeeting(code, fromInviteConfirm = true)
                            },
                            onCancelClick = {
                                pendingInviteCode.value = null
                                meetingViewModel.clearError()
                                currentScreen.value = "home"
                            },
                        )
                    }
                }
            }
            currentScreen.value in
                setOf(
                    "home",
                    "friends",
                    "mypage",
                    "create_room",
                    "room_detail",
                    "edit_unavailable",
                    "ai_result",
                    "result",
                )
            -> {
                // Home header links to My. Friends has no home entry. No bottom bar.
                Scaffold(
                    containerColor = Color(0xFFFFFCF3),
                ) { innerPadding ->
                    Box(modifier = Modifier.padding(innerPadding).fillMaxSize()) {
                        when (currentScreen.value) {
                            "home" -> {
                                HomeScreen(
                                    appointmentsList = appointmentsList,
                                    onCreateAppointmentClick = {
                                        meetingViewModel.clearActive()
                                        roomTitle.value = ""
                                        roomDesc.value = ""
                                        selectedDates.clear()
                                        localUnavailable.clear()
                                        currentScreen.value = "create_room"
                                    },
                                    onDeleteAppointment = { appt ->
                                        if (appt.meetingId.isNotBlank()) {
                                            meetingViewModel.deleteMeeting(appt.toMeetingStub())
                                        }
                                    },
                                    onOpenAppointment = { appt ->
                                        detailAppointment.value = appt
                                        localUnavailable.clear()
                                        if (appt.meetingId.isNotBlank()) {
                                            meetingViewModel.openMeetingById(appt.meetingId)
                                        }
                                        currentScreen.value = "room_detail"
                                    },
                                    onMyPageClick = { currentScreen.value = "mypage" },
                                    onJoinClick = { code ->
                                        meetingViewModel.joinMeeting(code)
                                    },
                                    isMutating = meetingState.mutating || meetingState.loading,
                                )
                            }
                            "create_room" -> {
                                val today = java.time.LocalDate.now()
                                val maxEnd =
                                    meetingState.maxEndDate
                                        ?.takeIf { it.isNotBlank() }
                                        ?.let {
                                            runCatching { java.time.LocalDate.parse(it.take(10)) }.getOrNull()
                                        }
                                        ?: today.plusMonths(1)
                                CreateRoomScreen(
                                    roomTitle = roomTitle.value,
                                    onRoomTitleChange = { roomTitle.value = it },
                                    roomDesc = roomDesc.value,
                                    onRoomDescChange = { roomDesc.value = it },
                                    selectedDates = selectedDates.toList(),
                                    onToggleSelectedDate = { iso ->
                                        if (selectedDates.contains(iso)) {
                                            selectedDates.remove(iso)
                                        } else {
                                            selectedDates.add(iso)
                                        }
                                    },
                                    onClearSelectedDates = { selectedDates.clear() },
                                    minSelectableDate = today,
                                    maxSelectableDate = maxEnd,
                                    accountNickname = loggedInNickname.value.takeIf { it.isNotBlank() },
                                    isLoading = meetingState.mutating,
                                    onBackClick = { currentScreen.value = "home" },
                                    onCreateClick = {
                                        meetingViewModel.createMeeting(
                                            title = roomTitle.value,
                                            selectedDates = selectedDates.toList(),
                                        )
                                    },
                                )
                            }
                            "room_detail" -> {
                                val appt =
                                    detailAppointment.value
                                        ?: meetingState.activeMeeting?.toAppointment()
                                if (appt == null) {
                                    currentScreen.value = "home"
                                } else {
                                    val merged =
                                        appt.copy(
                                            selectedDates =
                                                meetingState.activeMeeting?.selectedDates
                                                    ?.takeIf { it.isNotEmpty() }
                                                    ?: appt.selectedDates,
                                            invitedFriends =
                                                meetingState.activeMeeting?.members
                                                    ?.map { it.nickname }
                                                    ?.takeIf { it.isNotEmpty() }
                                                    ?: appt.invitedFriends,
                                            code =
                                                meetingState.activeMeeting?.code
                                                    ?.takeIf { it.isNotBlank() }
                                                    ?: appt.code,
                                        )
                                    detailAppointment.value = merged
                                    LaunchedEffect(merged.meetingId, currentScreen.value) {
                                        if (merged.meetingId.isNotBlank()) {
                                            meetingViewModel.refreshCollection(merged.meetingId)
                                        }
                                    }
                                    val col = meetingState.collection
                                    val unavailableLines =
                                        AvailabilityConverter.formatUnavailableDisplay(
                                            selectedIsoDates = merged.selectedDates,
                                            myAvailable = col?.myAvailable.orEmpty(),
                                            mySubmitted = col?.mySubmitted == true,
                                            scopeStartsAt = col?.scopeStartsAt,
                                            scopeEndsAt = col?.scopeEndsAt,
                                        )
                                    RoomDetailScreen(
                                        appointment = merged,
                                        mySubmitted = col?.mySubmitted == true,
                                        myAvailableLines = unavailableLines,
                                        graceRemainingMillis = graceLeft,
                                        coordinating = coordinating,
                                        canInvite =
                                            meetingState.activeMeeting?.status.equals("COLLECTING", ignoreCase = true) &&
                                                !col?.status.equals("CLOSED", ignoreCase = true) &&
                                                !coordinating,
                                        onBackClick = { currentScreen.value = "home" },
                                        onEditAvailabilityClick = {
                                            currentScreen.value = "edit_unavailable"
                                        },
                                        onAiResultClick = {
                                            if (merged.meetingId.isNotBlank()) {
                                                meetingViewModel.openMeetingById(merged.meetingId, navigate = false)
                                                meetingViewModel.refreshCandidates(merged.meetingId)
                                            }
                                            currentScreen.value = "ai_result"
                                        },
                                        onInviteClick = {
                                            val code = merged.code
                                            if (code.isNotBlank()) {
                                                val send =
                                                    Intent(Intent.ACTION_SEND).apply {
                                                        type = "text/plain"
                                                        putExtra(
                                                            Intent.EXTRA_TEXT,
                                                            "Potato Meet 초대 코드: $code\nhttps://oranganman.site/join?code=$code",
                                                        )
                                                    }
                                                context.startActivity(Intent.createChooser(send, "초대 공유"))
                                            }
                                        },
                                    )
                                }
                            }
                            "edit_unavailable" -> {
                                val dates =
                                    meetingState.activeMeeting?.selectedDates
                                        ?.takeIf { it.isNotEmpty() }
                                        ?: detailAppointment.value?.selectedDates.orEmpty()
                                            .ifEmpty { selectedDates.toList() }
                                val meetingId = meetingState.activeMeeting?.id
                                var hydrated by remember(meetingId, currentScreen.value) {
                                    mutableStateOf(false)
                                }
                                LaunchedEffect(meetingId, currentScreen.value) {
                                    hydrated = false
                                    if (meetingId.isNullOrBlank()) return@LaunchedEffect
                                    meetingViewModel.refreshCollection(meetingId)
                                }
                                val scopeStartsAt = meetingState.collection?.scopeStartsAt
                                val scopeEndsAt = meetingState.collection?.scopeEndsAt
                                LaunchedEffect(
                                    meetingState.collection?.id,
                                    meetingState.collection?.mySubmitted,
                                    meetingState.collection?.revision,
                                    meetingState.collection?.scopeStartsAt,
                                    meetingState.collection?.scopeEndsAt,
                                    dates,
                                    hydrated,
                                ) {
                                    if (hydrated) return@LaunchedEffect
                                    val col = meetingState.collection ?: return@LaunchedEffect
                                    if (meetingId != null && col.id.isNotBlank()) {
                                        val restored =
                                            AvailabilityConverter.toUnavailableSlots(
                                                selectedIsoDates = dates,
                                                myAvailable = col.myAvailable,
                                                mySubmitted = col.mySubmitted,
                                                scopeStartsAt = col.scopeStartsAt,
                                                scopeEndsAt = col.scopeEndsAt,
                                            )
                                        localUnavailable.clear()
                                        localUnavailable.addAll(restored)
                                        hydrated = true
                                    }
                                }
                                EditUnavailableScreen(
                                    selectedIsoDates = dates,
                                    unavailableSlots = localUnavailable.toList(),
                                    scopeStartsAt = scopeStartsAt,
                                    scopeEndsAt = scopeEndsAt,
                                    graceRemainingMillis = graceLeft,
                                    saving = meetingState.mutating,
                                    onToggleSlot = { slot ->
                                        if (meetingState.mutating) return@EditUnavailableScreen
                                        if (!AvailabilityConverter.isSlotInScope(
                                                slot,
                                                scopeStartsAt,
                                                scopeEndsAt,
                                            )
                                        ) {
                                            return@EditUnavailableScreen
                                        }
                                        val idx =
                                            localUnavailable.indexOfFirst { it.matches(slot) }
                                        if (idx >= 0) {
                                            localUnavailable.removeAt(idx)
                                        } else {
                                            localUnavailable.add(slot)
                                        }
                                    },
                                    onBulkSetSlots = { slots, markUnavailable ->
                                        if (meetingState.mutating) return@EditUnavailableScreen
                                        val selectable =
                                            slots.filter {
                                                AvailabilityConverter.isSlotInScope(
                                                    it,
                                                    scopeStartsAt,
                                                    scopeEndsAt,
                                                )
                                            }
                                        if (selectable.isEmpty()) return@EditUnavailableScreen
                                        val next =
                                            UnavailableBulkToggle.apply(
                                                current = localUnavailable.toList(),
                                                selectable = selectable,
                                                markUnavailable = markUnavailable,
                                            )
                                        localUnavailable.clear()
                                        localUnavailable.addAll(next)
                                    },
                                    onBackClick = { currentScreen.value = "room_detail" },
                                    onSaveClick = {
                                        if (meetingState.mutating) return@EditUnavailableScreen
                                        val payload =
                                            AvailabilityConverter.toAvailablePayload(
                                                selectedIsoDates = dates,
                                                unavailable = localUnavailable.toList(),
                                                scopeStartsAt = scopeStartsAt,
                                                scopeEndsAt = scopeEndsAt,
                                            )
                                        meetingViewModel.submitAvailability(
                                            payload.ranges,
                                            allUnavailable = payload.allUnavailable,
                                        )
                                    },
                                )
                            }
                            "ai_result" -> {
                                val comparisonByOrder = meetingState.aiComparison.associateBy { it.sortOrder }
                                val apiOptions =
                                    meetingState.candidates.mapIndexed { index, c ->
                                        val comparison = comparisonByOrder[c.sortOrder]
                                        RecommendationOption(
                                            rank =
                                                when (index) {
                                                    0 -> "1위 (최적 추천)"
                                                    else -> "${index + 1}위"
                                                },
                                            rankColor =
                                                when (index) {
                                                    0 -> Color(0xFFFFB300)
                                                    1 -> Color(0xFFB0BEC5)
                                                    else -> Color(0xFFA1887F)
                                                },
                                            timeText = TimeFmt.slotLabel(c.startsAt, c.endsAt),
                                            infoText =
                                                "${c.availableCount}명 가능 · " +
                                                    TimeFmt.durationLabel(c.startsAt, c.endsAt) +
                                                    " · 득표 ${c.voteCount}",
                                            nicknameText = c.memberNicknames.joinToString(", "),
                                            fitRate = "${c.availableCount}",
                                            candidateId = c.id,
                                            pros = comparison?.pros.orEmpty(),
                                            cons = comparison?.cons.orEmpty(),
                                            hasComparison = comparison != null,
                                        )
                                    }
                                val voting = meetingState.candidatesStatus.equals("VOTING", ignoreCase = true)
                                val failed = meetingState.activeMeeting?.status.equals("FAILED", ignoreCase = true)
                                val confirmed =
                                    meetingState.activeMeeting?.status.equals("CONFIRMED", ignoreCase = true) ||
                                        meetingState.candidatesStatus.equals("CONFIRMED", ignoreCase = true)
                                val canOpenResult = confirmed || (apiOptions.size == 1 && !voting && !failed)
                                val inputDeadlineText =
                                    meetingState.collection?.closesAt?.let(TimeFmt::deadlineLabel)
                                val inputRemainingText =
                                    inputDeadlineRemaining
                                        ?.takeIf { it > 0L }
                                        ?.let(SchedulePhase::formatHourCountdown)
                                val graceRemainingText = graceLeft?.let(SchedulePhase::formatMinuteCountdown)
                                val voteDeadlineText = meetingState.votingEndsAt?.let(TimeFmt::deadlineLabel)
                                val voteRemainingText =
                                    voteRemaining?.let { SchedulePhase.formatHourCountdown(it.coerceAtLeast(0L)) }
                                AiResultScreen(
                                    meetingTitle =
                                        meetingState.activeMeeting?.title
                                            ?: detailAppointment.value?.title.orEmpty(),
                                    step = resultStep,
                                    candidates = apiOptions,
                                    aiSummary = meetingState.aiSummary,
                                    doneCount = meetingState.collection?.doneCount ?: 0,
                                    memberCount = meetingState.collection?.memberCount ?: 0,
                                    showCollection = meetingState.collection != null,
                                    inputDeadlineText = inputDeadlineText,
                                    inputRemainingText = inputRemainingText,
                                    graceRemainingText = graceRemainingText,
                                    voteDeadlineText = voteDeadlineText,
                                    voteRemainingText = if (voting) voteRemainingText else null,
                                    excludedSoonCount = meetingState.excludedSoonCount,
                                    multiSelectIds = meetingState.selectedCandidateIds,
                                    onToggleCandidateId =
                                        if (voting) {
                                            { id -> meetingViewModel.toggleCandidate(id) }
                                        } else {
                                            null
                                        },
                                    voting = voting,
                                    canOpenResult = canOpenResult,
                                    aiComparing = aiComparing,
                                    failed = failed,
                                    isLoading = meetingState.mutating || meetingState.loading,
                                    onBackClick = { currentScreen.value = "room_detail" },
                                    onConfirmFinal = {
                                        when {
                                            voting -> meetingViewModel.submitVotes()
                                            canOpenResult -> {
                                                meetingViewModel.refreshResult()
                                                currentScreen.value = "result"
                                            }
                                            else -> {
                                                Toast
                                                    .makeText(
                                                        context,
                                                        "후보가 없거나 투표 중이 아닙니다.",
                                                        Toast.LENGTH_SHORT,
                                                    ).show()
                                            }
                                        }
                                    },
                                )
                            }
                            "friends" ->
                                FriendsScreen(
                                    isAdmin = false,
                                    onBackClick = { currentScreen.value = "home" },
                                )
                            "mypage" -> {
                                MyPageScreen(
                                    nickname =
                                        authState.nickname?.takeIf { it.isNotBlank() }
                                            ?: loggedInNickname.value.ifBlank { "사용자" },
                                    userId =
                                        authState.email?.takeIf { it.isNotBlank() }
                                            ?: loggedInId.value.ifBlank { "user@example.com" },
                                    deletingAccount = authState.deletingAccount,
                                    onLogoutClick = { authViewModel.logout() },
                                    onNicknameChanged = { newNick ->
                                        authViewModel.updateNickname(newNick)
                                    },
                                    onDeleteAccountClick = { password ->
                                        authViewModel.deleteAccount(password)
                                    },
                                    onBackClick = { currentScreen.value = "home" },
                                )
                            }
                            "result" -> {
                                val result = meetingState.result
                                val cand = result?.candidate
                                val meeting = meetingState.activeMeeting
                                var drawing by androidx.compose.runtime.saveable.rememberSaveable(meeting?.id) { mutableStateOf(false) }
                                if (drawing && meeting != null && meeting.status == "CONFIRMED") {
                                    val drawModel: PotatoDrawViewModel = hiltViewModel(key = "potato-draw-" + meeting.id)
                                    val game by drawModel.state.collectAsStateWithLifecycle()
                                    LaunchedEffect(meeting.id, meeting.revision) { drawModel.refresh(meeting.id) }
                                    PotatoDrawDialog(
                                        members = meeting.members,
                                        myMemberId = meeting.myMemberId,
                                        draw = game.draw,
                                        loading = game.loading,
                                        submitting = game.submitting,
                                        error = game.error,
                                        onRetry = { drawModel.refresh(meeting.id) },
                                        onDraw = { ids, labels -> drawModel.submit(meeting.id, ids, labels) },
                                        onDismiss = { drawing = false },
                                    )
                                }
                                ResultScreen(
                                    title = meetingState.activeMeeting?.title ?: "확정된 모임",
                                    timeText =
                                        if (cand != null) {
                                            TimeFmt.slotLabel(cand.startsAt, cand.endsAt)
                                        } else {
                                            "결과 로딩 중…"
                                        },
                                    methodText =
                                        when (result?.method) {
                                            "AUTO" -> "자동 확정"
                                            "VOTE" -> "투표 확정"
                                            else -> result?.method ?: "-"
                                        },
                                    memberText =
                                        meetingState.activeMeeting?.members
                                            ?.joinToString(", ") { it.nickname }
                                            ?: "-",
                                    tieBroken = result?.tieBroken == true,
                                    onPotatoDrawClick = if (meeting?.status == "CONFIRMED") ({ drawing = true }) else null,
                                    onBackClick = { currentScreen.value = "home" },
                                    onHomeClick = {
                                        meetingViewModel.refreshList()
                                        currentScreen.value = "home"
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun MeetingDto.toAppointment(): Appointment =
    Appointment(
        id = id.hashCode().toLong(),
        title = title,
        category = status,
        duration = "-",
        location = if (legacy == true) "이전 앱 모임" else "Potato Meet",
        timeInfo = TimeFmt.rangeLabel(startsAt, endsAt),
        invitedFriends = members.map { it.nickname },
        meetingId = id,
        code = code,
        status = status,
        revision = revision,
        isOwner = members.any { it.id == myMemberId && it.role.equals("OWNER", true) },
        collectionId = collectionId,
        selectedDates = selectedDates,
    )

private fun Appointment.toMeetingStub(): MeetingDto =
    MeetingDto(
        id = meetingId,
        code = code,
        title = title,
        status = status,
        revision = revision,
        collectionId = collectionId,
    )

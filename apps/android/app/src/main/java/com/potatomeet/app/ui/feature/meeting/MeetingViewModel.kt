package com.potatomeet.app.ui.feature.meeting

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.potatomeet.app.core.ApiError
import com.potatomeet.app.core.TimeFmt
import com.potatomeet.app.data.remote.dto.CandidatesResponse
import com.potatomeet.app.data.remote.dto.CollectionResponse
import com.potatomeet.app.data.remote.dto.MeetingDto
import com.potatomeet.app.data.repository.MeetingRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import retrofit2.HttpException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject

sealed interface MeetingEvent {
    data class Toast(val message: String) : MeetingEvent

    data class Navigate(
        val route: String,
    ) : MeetingEvent
}

@HiltViewModel
class MeetingViewModel
    @Inject
    constructor(
        private val meetingRepository: MeetingRepository,
    ) : ViewModel() {
        private val _uiState = MutableStateFlow(MeetingUiState())
        val uiState: StateFlow<MeetingUiState> = _uiState.asStateFlow()

        private val _events = MutableSharedFlow<MeetingEvent>(extraBufferCapacity = 4)
        val events: SharedFlow<MeetingEvent> = _events.asSharedFlow()

        private var sseJob: Job? = null
        private val reloadMutex = Mutex()
        private var reloadRunning = false
        private var reloadPending = false
        private var pendingOnlyIfChanged = true
        private var viewGeneration = 0

        fun refreshList() {
            viewModelScope.launch {
                _uiState.update { it.copy(loading = true, errorMessage = null) }
                runCatching {
                    meetingRepository.list()
                }.onSuccess { meetings ->
                    _uiState.update {
                        it.copy(loading = false, meetings = meetings)
                    }
                }.onFailure { e ->
                    val msg = ApiError.messageOf(e)
                    _uiState.update { it.copy(loading = false, errorMessage = msg) }
                    _events.tryEmit(MeetingEvent.Toast(msg))
                }
            }
        }

        fun loadServerBounds() {
            viewModelScope.launch {
                runCatching { meetingRepository.serverTime() }
                    .onSuccess { time ->
                        _uiState.update { it.copy(maxEndDate = time.maxEndDate) }
                    }
            }
        }

        fun createMeeting(
            title: String,
            selectedDates: List<String>,
        ) {
            viewModelScope.launch {
                val t = title.trim()
                val dates = selectedDates.map { it.trim() }.filter { it.isNotEmpty() }.distinct().sorted()
                when {
                    t.isBlank() -> {
                        _events.tryEmit(MeetingEvent.Toast("모임 이름을 입력해 주세요."))
                        return@launch
                    }
                    dates.isEmpty() -> {
                        _events.tryEmit(MeetingEvent.Toast("날짜를 1개 이상 선택해 주세요."))
                        return@launch
                    }
                }
                _uiState.update { it.copy(mutating = true, errorMessage = null) }
                runCatching {
                    meetingRepository.create(t, dates)
                }.onSuccess { meeting ->
                    _uiState.update {
                        it.copy(
                            mutating = false,
                            activeMeeting = meeting,
                            inviteCode = meeting.code,
                            meetings = listOf(meeting) + it.meetings.filterNot { m -> m.id == meeting.id },
                        )
                    }
                    attachSse(meeting.id)
                    _events.tryEmit(MeetingEvent.Toast("모임이 만들어졌습니다. 초대 코드: ${meeting.code}"))
                    _events.tryEmit(MeetingEvent.Navigate("room_detail"))
                }.onFailure { e ->
                    val base = ApiError.messageOf(e)
                    val msg =
                        if (base.contains("selectedDates", ignoreCase = true) ||
                            base.contains("422") ||
                            base.contains("404")
                        ) {
                            "복수 날짜 모임 생성 실패: $base"
                        } else {
                            base
                        }
                    _uiState.update { it.copy(mutating = false, loading = false, errorMessage = msg) }
                    _events.tryEmit(MeetingEvent.Toast(msg))
                }
            }
        }

        fun joinMeeting(
            code: String,
            @Suppress("UNUSED_PARAMETER") fromInviteConfirm: Boolean = false,
        ) {
            viewModelScope.launch {
                val c = code.trim().uppercase()
                if (c.length != 8) {
                    val msg = "초대 코드 8자리를 입력해 주세요."
                    _uiState.update { it.copy(errorMessage = msg) }
                    _events.tryEmit(MeetingEvent.Toast(msg))
                    return@launch
                }
                val alreadyMember =
                    _uiState.value.meetings.any { it.code.equals(c, ignoreCase = true) }
                _uiState.update { it.copy(mutating = true, errorMessage = null) }
                runCatching {
                    meetingRepository.join(c)
                }.onSuccess { meeting ->
                    openMeeting(meeting, navigate = true)
                    val toast =
                        if (alreadyMember) {
                            "이미 참여 중인 모임입니다."
                        } else {
                            "모임에 참여했습니다."
                        }
                    _events.tryEmit(MeetingEvent.Toast(toast))
                }.onFailure { e ->
                    // 409 closed / forbidden re-entry: errorMessage stays for invite confirm UI.
                    fail(e)
                }
            }
        }

        fun clearError() {
            _uiState.update { it.copy(errorMessage = null) }
        }

        fun openMeetingById(
            meetingId: String,
            navigate: Boolean = true,
        ) {
            viewModelScope.launch {
                _uiState.update { it.copy(loading = true, errorMessage = null) }
                runCatching { meetingRepository.get(meetingId) }
                    .onSuccess { meeting -> openMeeting(meeting, navigate = navigate) }
                    .onFailure { e -> fail(e) }
            }
        }

        private suspend fun openMeeting(
            meeting: MeetingDto,
            navigate: Boolean,
        ) {
            val sameMeeting = _uiState.value.activeMeeting?.id == meeting.id
            if (!sameMeeting) viewGeneration += 1
            _uiState.update {
                it.copy(
                    loading = false,
                    mutating = false,
                    activeMeeting = meeting,
                    inviteCode = meeting.code,
                    collection = if (sameMeeting) it.collection else null,
                    collectionObservedAtMillis = if (sameMeeting) it.collectionObservedAtMillis else null,
                    coordinationWaitStartedAtMillis = if (sameMeeting) it.coordinationWaitStartedAtMillis else null,
                    candidates = if (sameMeeting) it.candidates else emptyList(),
                    candidatesStatus = if (sameMeeting) it.candidatesStatus else "",
                    aiSummary = if (sameMeeting) it.aiSummary else null,
                    aiComparison = if (sameMeeting) it.aiComparison else emptyList(),
                    aiWaitStartedAtMillis = if (sameMeeting) it.aiWaitStartedAtMillis else null,
                    votingEndsAt = if (sameMeeting) it.votingEndsAt else null,
                    excludedSoonCount = if (sameMeeting) it.excludedSoonCount else 0,
                    candidatesServerTime = if (sameMeeting) it.candidatesServerTime else null,
                    candidatesObservedAtMillis = if (sameMeeting) it.candidatesObservedAtMillis else null,
                    myBallotSubmitted = if (sameMeeting) it.myBallotSubmitted else false,
                    result = if (sameMeeting) it.result else null,
                    selectedCandidateIds = if (sameMeeting) it.selectedCandidateIds else emptySet(),
                    meetings = listOf(meeting) + it.meetings.filterNot { m -> m.id == meeting.id },
                )
            }
            attachSse(meeting.id)
            when (meeting.status.uppercase()) {
                "COLLECTING" -> {
                    refreshCollection(meeting.id)
                    if (navigate) _events.tryEmit(MeetingEvent.Navigate("room_detail"))
                }
                "VOTING" -> {
                    refreshCandidates(meeting.id)
                    if (navigate) _events.tryEmit(MeetingEvent.Navigate("ai_result"))
                }
                "CONFIRMED" -> {
                    refreshResult(meeting.id)
                    if (navigate) _events.tryEmit(MeetingEvent.Navigate("result"))
                }
                else -> {
                    refreshCollection(meeting.id)
                    if (navigate) _events.tryEmit(MeetingEvent.Navigate("room_detail"))
                }
            }
        }

        fun refreshActive(onlyIfChanged: Boolean = false) {
            if (_uiState.value.activeMeeting?.id == null) return
            scheduleReload(onlyIfChanged)
        }

        fun refreshCollection(meetingId: String? = _uiState.value.activeMeeting?.id) {
            if (meetingId == null) return
            scheduleReload()
        }

        fun refreshCandidates(meetingId: String? = _uiState.value.activeMeeting?.id) {
            if (meetingId == null) return
            scheduleReload()
        }

        fun refreshResult(meetingId: String? = _uiState.value.activeMeeting?.id) {
            if (meetingId == null) return
            scheduleReload()
        }

        private fun scheduleReload(onlyIfChanged: Boolean = false) {
            viewModelScope.launch {
                val start =
                    reloadMutex.withLock {
                        if (reloadRunning) {
                            reloadPending = true
                            if (!onlyIfChanged) pendingOnlyIfChanged = false
                            false
                        } else {
                            reloadRunning = true
                            pendingOnlyIfChanged = onlyIfChanged
                            true
                        }
                    }
                if (!start) return@launch
                var finished = false
                try {
                    while (true) {
                        val onlyChanged =
                            reloadMutex.withLock {
                                val flag = pendingOnlyIfChanged
                                reloadPending = false
                                pendingOnlyIfChanged = true
                                flag
                            }
                        reloadActive(onlyChanged)
                        val again =
                            reloadMutex.withLock {
                                if (reloadPending) {
                                    true
                                } else {
                                    reloadRunning = false
                                    false
                                }
                            }
                        if (!again) {
                            finished = true
                            break
                        }
                    }
                } finally {
                    if (!finished) {
                        withContext(NonCancellable) {
                            reloadMutex.withLock {
                                reloadRunning = false
                                reloadPending = false
                            }
                        }
                    }
                }
            }
        }

        private suspend fun reloadActive(onlyIfChanged: Boolean) {
            val id = _uiState.value.activeMeeting?.id ?: return
            val epoch = viewGeneration
            runCatching { meetingRepository.get(id) }
                .onSuccess { meeting ->
                    if (!isCurrent(id, epoch)) return@onSuccess
                    val active = _uiState.value.activeMeeting
                    if (active?.id != id || active.revision > meeting.revision) return@onSuccess
                    val unchanged =
                        onlyIfChanged &&
                            active.revision == meeting.revision &&
                            active.status.equals(meeting.status, ignoreCase = true)
                    if (!unchanged) {
                        _uiState.update { state ->
                            val current = state.activeMeeting
                            if (!isCurrent(id, epoch) || current?.id != id || current.revision > meeting.revision) {
                                state
                            } else {
                                state.copy(activeMeeting = meeting, inviteCode = meeting.code)
                            }
                        }
                    }
                    if (!isCurrent(id, epoch)) return@onSuccess
                    when (meeting.status.uppercase()) {
                        "VOTING" -> loadCandidates(id)
                        "CONFIRMED" -> {
                            loadResult(id)
                            if (_uiState.value.aiSummary.isNullOrBlank()) loadCandidates(id)
                        }
                        else -> if (!unchanged) loadCollection(id)
                    }
                }.onFailure { e ->
                    if (isCurrent(id, epoch)) {
                        _events.tryEmit(MeetingEvent.Toast(ApiError.messageOf(e)))
                    }
                }
        }

        private suspend fun loadCollection(id: String) {
            val epoch = viewGeneration
            runCatching { meetingRepository.collection(id) }
                .onSuccess { col ->
                    val now = System.currentTimeMillis()
                    _uiState.update { state ->
                        val currentCycle = state.collection?.cycle
                        val olderCycle = currentCycle != null && currentCycle > col.cycle
                        val currentRevision = state.activeMeeting?.revision
                        val olderRevision = currentRevision != null && col.revision < currentRevision
                        if (!isCurrent(id, epoch) || state.activeMeeting?.id != id || olderCycle || olderRevision) {
                            state
                        } else {
                            state.withCollection(col, now).withMeetingRevision(col.revision)
                        }
                    }
                }.onFailure { e ->
                    if (!isCurrent(id, epoch)) return@onFailure
                    if (e.message?.contains("404") == true || ApiError.messageOf(e).contains("입력")) {
                        loadCandidates(id)
                    } else {
                        _events.tryEmit(MeetingEvent.Toast(ApiError.messageOf(e)))
                    }
                }
        }

        private fun isCurrent(
            meetingId: String,
            epoch: Int,
        ): Boolean = viewGeneration == epoch && _uiState.value.activeMeeting?.id == meetingId

        fun submitAvailability(
            ranges: List<Pair<String, String>>,
            allUnavailable: Boolean = false,
        ) {
            val meeting = _uiState.value.activeMeeting ?: return
            if (_uiState.value.mutating) return
            val collectionId = meeting.collectionId ?: _uiState.value.collection?.id
            if (collectionId.isNullOrBlank()) {
                _events.tryEmit(MeetingEvent.Toast("입력 기간을 불러오지 못했습니다."))
                return
            }
            viewModelScope.launch {
                _uiState.update { it.copy(mutating = true) }
                runCatching {
                    meetingRepository.submitAvailability(
                        meeting.id,
                        collectionId,
                        ranges,
                        allUnavailable = allUnavailable,
                    )
                }.onSuccess { col ->
                    val now = System.currentTimeMillis()
                    if (_uiState.value.activeMeeting?.id != meeting.id) {
                        _uiState.update { it.copy(mutating = false) }
                        return@onSuccess
                    }
                    viewGeneration += 1
                    _uiState.update { state ->
                        if (state.activeMeeting?.id != meeting.id) {
                            state.copy(mutating = false)
                        } else {
                            state.withCollection(col, now).withMeetingRevision(col.revision).copy(mutating = false)
                        }
                    }
                    _events.tryEmit(MeetingEvent.Toast("가능 시간을 저장했습니다."))
                    refreshActive()
                    _events.tryEmit(MeetingEvent.Navigate("room_detail"))
                }.onFailure { e ->
                    fail(e)
                }
            }
        }

        private suspend fun loadCandidates(id: String) {
            val epoch = viewGeneration
            runCatching { meetingRepository.candidates(id) }
                .onSuccess { res ->
                    val now = System.currentTimeMillis()
                    _uiState.update { state ->
                        val currentRevision = state.activeMeeting?.revision
                        val olderRevision = currentRevision != null && res.revision < currentRevision
                        if (!isCurrent(id, epoch) || state.activeMeeting?.id != id || olderRevision) {
                            state
                        } else {
                            state
                                .withCandidateView(res, now)
                                .copy(
                                    selectedCandidateIds =
                                        if (res.myBallotSubmitted) {
                                            state.selectedCandidateIds
                                        } else {
                                            state.selectedCandidateIds.intersect(res.candidates.map { c -> c.id }.toSet())
                                        },
                                )
                        }
                    }
                    if (res.status.uppercase() == "CONFIRMED" && isCurrent(id, epoch)) {
                        loadResult(id)
                    }
                }.onFailure { e ->
                    if (isCurrent(id, epoch)) {
                        _events.tryEmit(MeetingEvent.Toast(ApiError.messageOf(e)))
                    }
                }
        }

        private suspend fun loadResult(id: String) {
            val epoch = viewGeneration
            runCatching { meetingRepository.result(id) }
                .onSuccess { result ->
                    _uiState.update { state ->
                        val currentRevision = state.activeMeeting?.revision
                        val olderRevision =
                            result.revision != null && currentRevision != null && result.revision < currentRevision
                        if (!isCurrent(id, epoch) || state.activeMeeting?.id != id || olderRevision) {
                            state
                        } else {
                            state
                                .copy(result = result)
                                .withConfirmedStatus(result.status)
                                .withMeetingRevision(result.revision)
                        }
                    }
                }.onFailure { e ->
                    if (isCurrent(id, epoch)) {
                        _events.tryEmit(MeetingEvent.Toast(ApiError.messageOf(e)))
                    }
                }
        }

        fun toggleCandidate(id: String) {
            _uiState.update { state ->
                val next =
                    if (id in state.selectedCandidateIds) {
                        state.selectedCandidateIds - id
                    } else {
                        state.selectedCandidateIds + id
                    }
                state.copy(selectedCandidateIds = next)
            }
        }

        fun submitVotes() {
            val meeting = _uiState.value.activeMeeting ?: return
            val ids = _uiState.value.selectedCandidateIds.toList()
            viewModelScope.launch {
                _uiState.update { it.copy(mutating = true) }
                runCatching {
                    meetingRepository.vote(meeting.id, ids)
                }.onSuccess { res ->
                    val now = System.currentTimeMillis()
                    if (_uiState.value.activeMeeting?.id != meeting.id) {
                        _uiState.update { it.copy(mutating = false) }
                        return@onSuccess
                    }
                    viewGeneration += 1
                    _uiState.update { state ->
                        if (state.activeMeeting?.id != meeting.id) {
                            state.copy(mutating = false)
                        } else {
                            state.withCandidateView(res, now).copy(mutating = false)
                        }
                    }
                    _events.tryEmit(MeetingEvent.Toast(if (ids.isEmpty()) "빈 투표를 제출했습니다." else "투표를 저장했습니다."))
                    if (res.status.uppercase() == "CONFIRMED") {
                        refreshResult(meeting.id)
                        _events.tryEmit(MeetingEvent.Navigate("result"))
                    }
                }.onFailure { e ->
                    fail(e)
                }
            }
        }

        fun deleteActiveMeeting() {
            val meeting = _uiState.value.activeMeeting ?: return
            viewModelScope.launch {
                _uiState.update { it.copy(mutating = true) }
                deleteWithLatestRevision(meeting.id, meeting.revision, clearActive = true)
            }
        }

        fun deleteMeeting(meeting: MeetingDto) {
            viewModelScope.launch {
                deleteWithLatestRevision(meeting.id, meeting.revision, clearActive = false)
            }
        }

        private suspend fun deleteWithLatestRevision(
            id: String,
            fallbackRevision: Int,
            clearActive: Boolean,
        ) {
            val latest = runCatching { meetingRepository.get(id) }.getOrNull()
            if (latest != null) rememberMeeting(latest)
            val current =
                latest
                    ?: _uiState.value.activeMeeting?.takeIf { it.id == id }
                    ?: _uiState.value.meetings.find { it.id == id }
            if (current == null) {
                _uiState.update { it.copy(mutating = false) }
                _events.tryEmit(MeetingEvent.Toast("모임을 다시 확인한 뒤 삭제해 주세요."))
                return
            }
            if (current.callerIsOwner() == false) {
                _uiState.update { it.copy(mutating = false) }
                _events.tryEmit(MeetingEvent.Toast("모임을 삭제할 수 있는 방장이 아닙니다."))
                return
            }
            val revision = if (latest != null) latest.revision else fallbackRevision
            runCatching { meetingRepository.delete(id, revision) }
                .onSuccess {
                    if (clearActive) {
                        viewGeneration += 1
                        detachSse()
                        _uiState.update {
                            it.copy(
                                mutating = false,
                                activeMeeting = null,
                                collection = null,
                                collectionObservedAtMillis = null,
                                coordinationWaitStartedAtMillis = null,
                                candidates = emptyList(),
                                aiSummary = null,
                                aiWaitStartedAtMillis = null,
                                result = null,
                                selectedCandidateIds = emptySet(),
                                meetings = it.meetings.filterNot { m -> m.id == id },
                            )
                        }
                        _events.tryEmit(MeetingEvent.Navigate("home"))
                    } else {
                        _uiState.update {
                            it.copy(
                                mutating = false,
                                meetings = it.meetings.filterNot { m -> m.id == id },
                            )
                        }
                    }
                    _events.tryEmit(MeetingEvent.Toast("모임을 삭제했습니다."))
                }.onFailure { e ->
                    val http = e as? HttpException
                    if (http?.code() == 409) {
                        val message = ApiError.messageOf(e)
                        if (message.contains("revision")) {
                            runCatching { meetingRepository.get(id) }.onSuccess { fresh -> rememberMeeting(fresh) }
                            _uiState.update { it.copy(mutating = false) }
                            _events.tryEmit(
                                MeetingEvent.Toast("모임 정보가 바뀌었습니다. 최신 상태를 불러왔습니다. 다시 삭제해 주세요."),
                            )
                            return@onFailure
                        }
                        _uiState.update { it.copy(mutating = false, errorMessage = message) }
                        _events.tryEmit(MeetingEvent.Toast(message))
                    } else {
                        fail(e)
                    }
                }
        }

        private fun rememberMeeting(meeting: MeetingDto) {
            _uiState.update { state ->
                val meetings = state.meetings.map { if (it.id == meeting.id) meeting else it }
                if (state.activeMeeting?.id == meeting.id) {
                    state.copy(activeMeeting = meeting, inviteCode = meeting.code, meetings = meetings)
                } else {
                    state.copy(meetings = meetings)
                }
            }
        }

        private fun MeetingDto.callerIsOwner(): Boolean? {
            val me = members.find { it.id != null && it.id == myMemberId } ?: return null
            val role = me.role ?: return null
            return role.equals("OWNER", ignoreCase = true)
        }

        fun clearActive() {
            viewGeneration += 1
            detachSse()
            _uiState.update {
                it.copy(
                    activeMeeting = null,
                    collection = null,
                    collectionObservedAtMillis = null,
                    coordinationWaitStartedAtMillis = null,
                    candidates = emptyList(),
                    candidatesStatus = "",
                    aiSummary = null,
                    aiComparison = emptyList(),
                    aiWaitStartedAtMillis = null,
                    votingEndsAt = null,
                    excludedSoonCount = 0,
                    candidatesServerTime = null,
                    candidatesObservedAtMillis = null,
                    myBallotSubmitted = false,
                    result = null,
                    selectedCandidateIds = emptySet(),
                    inviteCode = null,
                )
            }
        }

        private fun attachSse(meetingId: String) {
            sseJob?.cancel()
            sseJob =
                viewModelScope.launch {
                    meetingRepository.events(meetingId).collect { event ->
                        when (event.name) {
                            "connected" -> refreshActive(onlyIfChanged = true)
                            "meeting_deleted" -> {
                                _events.tryEmit(MeetingEvent.Toast("모임이 삭제되었습니다."))
                                clearActive()
                                refreshList()
                                _events.tryEmit(MeetingEvent.Navigate("home"))
                            }
                            else -> refreshActive()
                        }
                    }
                }
        }

        private fun MeetingUiState.withCandidateView(
            res: CandidatesResponse,
            now: Long,
        ): MeetingUiState =
            copy(
                candidates = res.candidates,
                candidatesStatus = res.status,
                aiSummary = res.aiSummary,
                aiComparison = res.aiComparison.orEmpty(),
                aiWaitStartedAtMillis =
                    SchedulePhase.aiWaitStartedAt(
                        aiWaitStartedAtMillis,
                        res.aiSummary,
                        res.candidates.size,
                        now,
                    ),
                votingEndsAt = res.votingEndsAt,
                excludedSoonCount = res.excludedSoonCount,
                candidatesServerTime = res.serverTime,
                candidatesObservedAtMillis =
                    SchedulePhase.clockSampleAt(
                        previousGraceUntil = votingEndsAt,
                        previousServerTime = candidatesServerTime,
                        previousSampleAt = candidatesObservedAtMillis,
                        nextGraceUntil = res.votingEndsAt,
                        nextServerTime = res.serverTime,
                        now = now,
                    ),
                myBallotSubmitted = res.myBallotSubmitted,
            ).withConfirmedStatus(res.status)
                .withMeetingRevision(res.revision)

        private fun MeetingUiState.withMeetingRevision(revision: Int?): MeetingUiState {
            val meeting = activeMeeting ?: return this
            if (revision == null || revision <= meeting.revision) return this
            return copy(activeMeeting = meeting.copy(revision = revision))
        }

        private fun MeetingUiState.withConfirmedStatus(status: String?): MeetingUiState {
            val meeting = activeMeeting ?: return this
            if (!status.equals("CONFIRMED", ignoreCase = true) || meeting.status.equals("CONFIRMED", ignoreCase = true)) {
                return this
            }
            return copy(activeMeeting = meeting.copy(status = "CONFIRMED"))
        }

        private fun MeetingUiState.withCollection(
            col: CollectionResponse,
            now: Long,
        ): MeetingUiState {
            val cycleChanged =
                SchedulePhase.collectionCycleChanged(
                    previousId = collection?.id,
                    previousCycle = collection?.cycle,
                    nextId = col.id,
                    nextCycle = col.cycle,
                )
            return copy(
                collection = col,
                collectionLoadId = collectionLoadId + 1,
                collectionObservedAtMillis = clockSample(col, now),
                candidates = if (cycleChanged) emptyList() else candidates,
                candidatesStatus = if (cycleChanged) "" else candidatesStatus,
                aiSummary = if (cycleChanged) null else aiSummary,
                aiComparison = if (cycleChanged) emptyList() else aiComparison,
                aiWaitStartedAtMillis = if (cycleChanged) null else aiWaitStartedAtMillis,
                votingEndsAt = if (cycleChanged) null else votingEndsAt,
                excludedSoonCount = if (cycleChanged) 0 else excludedSoonCount,
                candidatesServerTime = if (cycleChanged) null else candidatesServerTime,
                candidatesObservedAtMillis = if (cycleChanged) null else candidatesObservedAtMillis,
                selectedCandidateIds = if (cycleChanged) emptySet() else selectedCandidateIds,
                coordinationWaitStartedAtMillis =
                    if (cycleChanged) null else coordinationWaitStartedAtMillis,
            )
        }

        private fun MeetingUiState.clockSample(
            col: CollectionResponse,
            now: Long,
        ): Long =
            SchedulePhase.clockSampleAt(
                previousGraceUntil = collection?.graceUntil,
                previousServerTime = collection?.serverTime,
                previousSampleAt = collectionObservedAtMillis,
                nextGraceUntil = col.graceUntil,
                nextServerTime = col.serverTime,
                now = now,
            )

        fun noteCoordinationWait(waiting: Boolean) {
            val now = System.currentTimeMillis()
            _uiState.update {
                val started =
                    SchedulePhase.coordinationWaitStartedAt(
                        it.coordinationWaitStartedAtMillis,
                        waiting,
                        now,
                    )
                if (started == it.coordinationWaitStartedAtMillis) {
                    it
                } else {
                    it.copy(coordinationWaitStartedAtMillis = started)
                }
            }
        }

        private fun detachSse() {
            sseJob?.cancel()
            sseJob = null
        }

        private fun fail(e: Throwable) {
            val msg = ApiError.messageOf(e)
            _uiState.update { it.copy(mutating = false, loading = false, errorMessage = msg) }
            _events.tryEmit(MeetingEvent.Toast(msg))
        }

        fun defaultDateRange(): Pair<String, String> {
            val start = TimeFmt.todaySeoul()
            val end = start.plusDays(6)
            return TimeFmt.isoDate(start) to TimeFmt.isoDate(end)
        }
    }

package com.potatomeet.app.ui.feature.meeting

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.potatomeet.app.core.ApiError
import com.potatomeet.app.data.remote.dto.PotatoDrawDto
import com.potatomeet.app.data.repository.MeetingRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

data class PotatoDrawUiState(
    val draw: PotatoDrawDto? = null,
    val loading: Boolean = true,
    val submitting: Boolean = false,
    val error: String? = null,
)

@HiltViewModel
class PotatoDrawViewModel @Inject constructor(private val meetings: MeetingRepository) : ViewModel() {
    private val current = MutableStateFlow(PotatoDrawUiState())
    val state = current.asStateFlow()
    private var action: Job? = null
    private var roomId: String? = null

    fun refresh(id: String) {
        if (roomId == id && current.value.submitting) return
        action?.cancel()
        val previous = current.value.draw.takeIf { roomId == id }
        roomId = id
        current.value = PotatoDrawUiState(draw = previous, loading = previous == null)
        action = viewModelScope.launch {
            try {
                current.value = PotatoDrawUiState(draw = meetings.potatoDraw(id), loading = false)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: Exception) {
                current.value = PotatoDrawUiState(previous, loading = false, error = ApiError.messageOf(e))
            }
        }
    }

    fun submit(id: String, members: List<String>, labels: List<String>) {
        val before = current.value
        if (roomId != id || before.loading || before.submitting || before.error != null) return
        action?.cancel()
        current.value = before.copy(submitting = true)
        action = viewModelScope.launch {
            try {
                val draw = meetings.createPotatoDraw(id, members, labels, before.draw?.id)
                current.value = PotatoDrawUiState(draw = draw, loading = false)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: Exception) {
                current.value = before.copy(error = ApiError.messageOf(e))
            }
        }
    }
}

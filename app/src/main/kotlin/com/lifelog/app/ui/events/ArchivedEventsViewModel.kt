package com.lifelog.app.ui.events

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lifelog.app.data.repository.EventRepository
import com.lifelog.app.domain.model.EventType
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

@HiltViewModel
class ArchivedEventsViewModel @Inject constructor(
    repository: EventRepository
) : ViewModel() {

    /** The archived events, most recently archived first; null until they are loaded. */
    val events: StateFlow<List<EventType>?> = repository.observeArchivedEventTypes()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
}

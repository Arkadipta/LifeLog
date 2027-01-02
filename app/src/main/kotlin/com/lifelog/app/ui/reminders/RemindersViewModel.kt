package com.lifelog.app.ui.reminders

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lifelog.app.data.repository.ReminderRepository
import com.lifelog.app.domain.model.Reminder
import com.lifelog.app.notifications.ReminderCoordinator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Why a reminder linked to the archived event [eventName] is off and cannot be turned on. */
internal fun archivedReminderMessage(eventName: String): String =
    "“$eventName” is archived. Unarchive it to turn this reminder on."

@HiltViewModel
class RemindersViewModel @Inject constructor(
    private val repository: ReminderRepository,
    private val reminderCoordinator: ReminderCoordinator
) : ViewModel() {

    val reminders: StateFlow<List<Reminder>> = repository.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _messages = Channel<String>(Channel.BUFFERED)
    /** One-shot snackbar texts. */
    val messages: Flow<String> = _messages.receiveAsFlow()

    fun toggleActive(reminder: Reminder) {
        viewModelScope.launch {
            val changed = reminderCoordinator.setActive(reminder, isActive = !reminder.isActive)
            if (!changed) {
                _messages.trySend(archivedReminderMessage(reminder.eventTypeName.orEmpty()))
            }
        }
    }

    fun delete(reminder: Reminder) {
        viewModelScope.launch {
            reminderCoordinator.delete(reminder.id)
        }
    }
}

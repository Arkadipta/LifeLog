package com.lifelog.app.ui.events

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lifelog.app.data.repository.EventRepository
import com.lifelog.app.domain.compute.FormulaEdits
import com.lifelog.app.domain.compute.FormulaError
import com.lifelog.app.domain.compute.PreviewResult
import com.lifelog.app.domain.compute.isFormulaInput
import com.lifelog.app.domain.model.EventField
import com.lifelog.app.domain.model.EventType
import com.lifelog.app.domain.model.FieldType
import com.lifelog.app.widget.WidgetUpdater
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

data class CreateEventUiState(
    val name: String = "",
    val description: String = "",
    val category: String = "",
    val colorArgb: Int = EventType.DEFAULT_COLOR,
    val iconName: String = "star",
    /** Each has an id of its own, so that formulas can refer to it; see [nextFieldId]. */
    val fields: List<EventField> = emptyList(),
    /** The temporary id of the next field to be added. Saving the event replaces it. */
    val nextFieldId: Long = -1L,
    val isLoading: Boolean = false,
    val isSaved: Boolean = false,
    val nameError: String? = null,
    /** True while the field-type-change confirmation dialog should be shown. */
    val showTypeChangeWarning: Boolean = false,
    /** Why the last edit or save was refused, until the user has seen it. */
    val blocked: EditBlock? = null
)

/** An edit or a save that would leave the event with a formula that does not work. */
sealed interface EditBlock {
    /** The formulas of the fields [usedBy] need the field that was to be deleted or retyped. */
    data class FieldInUse(val fieldName: String, val usedBy: List<String>) : EditBlock

    data class BrokenFormula(val fieldName: String, val error: FormulaError) : EditBlock
}

/** Event metadata collected by [CreateEventScreen] in draft mode (CSV import). */
data class EventDraft(
    val name: String,
    val description: String,
    val category: String,
    val colorArgb: Int,
    val iconName: String
)

/**
 * Configures [CreateEventScreen] for the CSV-import "Configure Event" step: it
 * collects metadata and hands back an [EventDraft] via [onConfirm] instead of
 * persisting an event. The Fields section is hidden because fields are derived
 * from the CSV columns later in the wizard.
 */
data class EventDraftConfig(
    val initialName: String = "",
    val initialColorArgb: Int = EventType.DEFAULT_COLOR,
    val initialIconName: String = "star",
    val onConfirm: (EventDraft) -> Unit
)

@HiltViewModel
class CreateEventViewModel @Inject constructor(
    private val repository: EventRepository,
    private val widgetUpdater: WidgetUpdater
) : ViewModel() {

    private val _state = MutableStateFlow(CreateEventUiState())
    val state: StateFlow<CreateEventUiState> = _state.asStateFlow()

    /** Declared types of the fields as originally loaded, keyed by field id. */
    private var originalFieldTypes: Map<Long, FieldType> = emptyMap()

    /** Number of entries the event had when loaded — gates the type-change warning. */
    private var entryCount: Int = 0

    /** Guards one-time seeding so returning to the draft step keeps user edits. */
    private var draftSeeded = false

    /** Guards one-time loading so a config change (e.g. rotation) doesn't clobber in-progress edits. */
    private var eventLoaded = false

    /** The event being edited, or 0 for a new one. */
    private var loadedEventId = 0L

    /** The event's entries, read when a formula is first previewed. */
    private val entries = viewModelScope.async(Dispatchers.Default, CoroutineStart.LAZY) {
        if (loadedEventId == 0L) emptyList() else repository.getAllEntriesForEventType(loadedEventId)
    }

    /** Pre-fill the draft form once with import-suggested metadata. */
    fun seedDraftOnce(config: EventDraftConfig) {
        if (draftSeeded) return
        draftSeeded = true
        _state.update {
            it.copy(
                name = config.initialName,
                colorArgb = config.initialColorArgb,
                iconName = config.initialIconName
            )
        }
    }

    /** Validate the name and hand the collected metadata back to the import wizard. */
    fun confirmDraft(onConfirm: (EventDraft) -> Unit) {
        val s = _state.value
        val name = s.name.trim()
        if (name.isBlank()) {
            _state.update { it.copy(nameError = "Name is required") }
            return
        }
        onConfirm(
            EventDraft(
                name = name,
                description = s.description.trim(),
                category = s.category.trim(),
                colorArgb = s.colorArgb,
                iconName = s.iconName
            )
        )
    }

    fun loadEvent(eventId: Long) {
        if (eventLoaded) return
        eventLoaded = true
        loadedEventId = eventId
        viewModelScope.launch {
            _state.update { it.copy(isLoading = true) }
            val event = repository.getEventType(eventId)
            if (event != null) {
                originalFieldTypes = event.fields.associate { it.id to it.type }
                entryCount = event.entryCount
                _state.update {
                    it.copy(
                        name = event.name,
                        description = event.description,
                        category = event.category,
                        colorArgb = event.colorArgb,
                        iconName = event.iconName,
                        fields = event.fields,
                        isLoading = false
                    )
                }
            } else {
                _state.update { it.copy(isLoading = false) }
            }
        }
    }

    fun setName(value: String) = _state.update { it.copy(name = value, nameError = null) }
    fun setDescription(value: String) = _state.update { it.copy(description = value) }
    fun setCategory(value: String) = _state.update { it.copy(category = value) }
    fun setColor(color: Int) = _state.update { it.copy(colorArgb = color) }
    fun setIcon(name: String) = _state.update { it.copy(iconName = name) }

    fun addField(field: EventField) = _state.update {
        it.copy(fields = it.fields + field.copy(id = it.nextFieldId), nextFieldId = it.nextFieldId - 1)
    }

    /** False if the edit was refused because a formula needs the field as it is. */
    fun updateField(index: Int, field: EventField): Boolean {
        val old = _state.value.fields[index]
        if (old.type.isFormulaInput && !field.type.isFormulaInput && blockIfUsed(old)) return false
        _state.update {
            val updated = it.fields.toMutableList().also { list -> list[index] = field }
            it.copy(fields = updated)
        }
        return true
    }

    fun removeField(index: Int) {
        if (blockIfUsed(_state.value.fields[index])) return
        _state.update {
            it.copy(fields = it.fields.filterIndexed { i, _ -> i != index })
        }
    }

    private fun blockIfUsed(field: EventField): Boolean {
        val usedBy = FormulaEdits.dependentsOf(field.id, _state.value.fields)
        if (usedBy.isEmpty()) return false
        _state.update { it.copy(blocked = EditBlock.FieldInUse(field.name, usedBy.map { user -> user.name })) }
        return true
    }

    fun dismissBlocked() = _state.update { it.copy(blocked = null) }

    /** What the formula of [field], which may not have been added yet, gives for the newest entry. */
    suspend fun preview(field: EventField): PreviewResult {
        val fields = _state.value.fields.filter { it.id != field.id } + field
        val entries = entries.await()
        return withContext(Dispatchers.Default) { FormulaEdits.preview(field.id, fields, entries) }
    }

    fun moveFieldUp(index: Int) {
        if (index <= 0) return
        _state.update {
            val list = it.fields.toMutableList()
            val tmp = list[index]
            list[index] = list[index - 1]
            list[index - 1] = tmp
            it.copy(fields = list)
        }
    }

    fun moveFieldDown(index: Int) {
        _state.update {
            if (index >= it.fields.size - 1) return@update it
            val list = it.fields.toMutableList()
            val tmp = list[index]
            list[index] = list[index + 1]
            list[index + 1] = tmp
            it.copy(fields = list)
        }
    }

    fun save(existingId: Long = 0L) {
        val name = _state.value.name.trim()
        if (name.isBlank()) {
            _state.update { it.copy(nameError = "Name is required") }
            return
        }
        val fields = _state.value.fields
        val broken = FormulaEdits.brokenFormulas(fields)
        fields.firstOrNull { it.id in broken }?.let { field ->
            _state.update { it.copy(blocked = EditBlock.BrokenFormula(field.name, broken.getValue(field.id))) }
            return
        }
        // Editing an existing event that already has entries, where a previously
        // existing field's type was changed: warn first. Existing values are not
        // converted and become legacy mismatches, so the user must opt in.
        if (existingId != 0L && entryCount > 0 && hasChangedFieldTypes()) {
            _state.update { it.copy(showTypeChangeWarning = true) }
            return
        }
        persist(existingId)
    }

    /** Proceed with the save after the user acknowledged the type-change warning. */
    fun confirmTypeChangeAndSave(existingId: Long) {
        _state.update { it.copy(showTypeChangeWarning = false) }
        persist(existingId)
    }

    fun dismissTypeChangeWarning() = _state.update { it.copy(showTypeChangeWarning = false) }

    /**
     * True when at least one field that existed before this edit (matched by id)
     * now has a different declared type. Brand-new fields (id <= 0) are ignored.
     */
    private fun hasChangedFieldTypes(): Boolean =
        _state.value.fields.any { field ->
            field.id > 0L && originalFieldTypes[field.id].let { it != null && it != field.type }
        }

    private fun persist(existingId: Long) {
        viewModelScope.launch {
            _state.update { it.copy(isLoading = true) }
            val eventType = EventType(
                id = existingId,
                name = _state.value.name.trim(),
                description = _state.value.description.trim(),
                category = _state.value.category.trim(),
                colorArgb = _state.value.colorArgb,
                iconName = _state.value.iconName,
                fields = _state.value.fields
            )
            repository.saveEventType(eventType)
            // Event type name/category may be displayed in widget headers and
            // the QuickAddWidget label — refresh all widget types.
            widgetUpdater.refreshAll()
            _state.update { it.copy(isLoading = false, isSaved = true) }
        }
    }
}

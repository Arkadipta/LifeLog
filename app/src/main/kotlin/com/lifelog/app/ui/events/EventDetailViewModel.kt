package com.lifelog.app.ui.events

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lifelog.app.csv.CsvManager
import com.lifelog.app.data.repository.ChartRepository
import com.lifelog.app.data.repository.EventRepository
import com.lifelog.app.data.repository.ReminderRepository
import com.lifelog.app.domain.ChartDataProcessor
import com.lifelog.app.domain.model.ChartConfig
import com.lifelog.app.domain.model.ChartData
import com.lifelog.app.domain.EntryQueryEngine
import com.lifelog.app.domain.FieldValueFormat
import com.lifelog.app.domain.model.EventEntry
import com.lifelog.app.domain.model.EventField
import com.lifelog.app.domain.model.EventType
import com.lifelog.app.domain.model.StoredChartConfig
import com.lifelog.app.domain.query.EntryQuery
import com.lifelog.app.domain.query.SortField
import com.lifelog.app.notifications.ReminderCoordinator
import com.lifelog.app.widget.WidgetUpdater
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Something that happened once and is shown once, whatever the screen recomposes or rotates into. */
sealed interface EventDetailUiEvent {
    /** The event was archived, turning off the reminders in [reminderIds]. */
    data class Archived(val name: String, val reminderIds: List<Long>) : EventDetailUiEvent
}

/** The snackbar shown after archiving: “Blood Pressure” archived · 2 reminders turned off. */
internal fun archivedMessage(eventName: String, remindersTurnedOff: Int): String = buildString {
    append("“$eventName” archived")
    when {
        remindersTurnedOff == 1 -> append(" · 1 reminder turned off")
        remindersTurnedOff > 1 -> append(" · $remindersTurnedOff reminders turned off")
    }
}

/**
 * The entries with [query] in their note or in a value as it is shown, unit included. A value
 * of a field that is not among [fields], such as a deleted one, is matched without its unit.
 */
internal fun List<EventEntry>.matching(query: String, fields: List<EventField>): List<EventEntry> {
    if (query.isBlank()) return this
    val fieldsById = fields.associateBy { it.id }
    val decimals = FieldValueFormat.decimalsFor(fields)
    return filter { entry ->
        entry.note.contains(query, ignoreCase = true) ||
            entry.fieldValues.any { (id, value) ->
                val shown = fieldsById[id]?.let { FieldValueFormat.display(it, value, decimals[id]) }
                    ?: value.displayString()
                shown.contains(query, ignoreCase = true)
            }
    }
}

@HiltViewModel
class EventDetailViewModel @Inject constructor(
    private val repository: EventRepository,
    private val chartRepository: ChartRepository,
    private val csvManager: CsvManager,
    private val widgetUpdater: WidgetUpdater,
    private val reminderRepository: ReminderRepository,
    private val reminderCoordinator: ReminderCoordinator
) : ViewModel() {

    private val eventIdFlow = MutableStateFlow<Long>(0)
    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _entryQuery = MutableStateFlow(EntryQuery.Empty)
    val entryQuery: StateFlow<EntryQuery> = _entryQuery.asStateFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    val eventType: StateFlow<EventType?> = eventIdFlow
        .filter { it != 0L }
        .flatMapLatest { repository.observeEventType(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /**
     * The event's entries, decoded once per change and shared by both consumers.
     * Cold, this flow ran its query and re-decoded every row once per collector,
     * and the list and the charts below are two collectors.
     *
     * [flowOn] has to sit upstream of [shareIn]: `shareIn` collects in the
     * sharing scope, and `viewModelScope` dispatches on the main thread.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val _allEntries: Flow<List<EventEntry>> = eventIdFlow
        .filter { it != 0L }
        .flatMapLatest { repository.observeEntriesForEventType(it) }
        .flowOn(Dispatchers.Default)
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), replay = 1)

    /**
     * The searched, filtered, sorted entries, laid out for the list. Sticky day
     * headers only make sense while the list is chronological — a field-value
     * sort interleaves dates, so the cards carry their own date instead.
     *
     * [flowOn] keeps the search scan, the query engine, and the day grouping off
     * the main thread, which is where a `stateIn(viewModelScope, …)` collector
     * would otherwise run all three.
     */
    val entryList: StateFlow<EntryListModel> = combine(
        _allEntries,
        eventType.filterNotNull().map { it.fields }.distinctUntilChanged(),
        _searchQuery,
        _entryQuery
    ) { all, fields, q, query ->
        val sortField = query.sort?.field
        entryListModel(
            rows = EntryQueryEngine.apply(all.matching(q, fields), query),
            groupByDate = sortField == null || sortField is SortField.Timestamp
        )
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), EntryListModel())

    @OptIn(ExperimentalCoroutinesApi::class)
    val charts: StateFlow<List<StoredChartConfig>> = eventIdFlow
        .filter { it != 0L }
        .flatMapLatest { chartRepository.observeCharts(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    // Drives the delete dialog's "N linked reminders will be turned off" line.
    @OptIn(ExperimentalCoroutinesApi::class)
    val linkedActiveReminderCount: StateFlow<Int> = eventIdFlow
        .filter { it != 0L }
        .flatMapLatest { reminderRepository.observeActiveCountForEventType(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    /**
     * Data for every readable chart on the screen. Rebuilt whenever the entries,
     * the fields or the chart list change — each of those feeds every chart, so
     * there is no finer thing to invalidate. What that leans on instead is that
     * the inputs re-emit only when they really differ (see
     * [EventRepository.observeEntriesForEventType]) and that one rebuild costs a
     * pass over the entries, not a pass per bucket (see [ChartDataProcessor]).
     *
     * Empty for an archived event, which shows no charts, and until the event is
     * loaded, when it is not yet known whether it is archived.
     */
    val chartDataMap: StateFlow<Map<String, ChartData>> = combine(
        charts, eventType, _allEntries
    ) { stored, type, entries ->
        if (type == null || type.isArchived) emptyMap()
        else stored.filterIsInstance<StoredChartConfig.Readable>().associate {
            it.config.id to ChartDataProcessor.process(it.config, entries, type.fields)
        }
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    private val _uiEvents = Channel<EventDetailUiEvent>(Channel.BUFFERED)
    val uiEvents: Flow<EventDetailUiEvent> = _uiEvents.receiveAsFlow()

    fun loadEvent(id: Long) {
        eventIdFlow.value = id
    }

    fun setSearchQuery(q: String) { _searchQuery.value = q }

    fun setEntryQuery(query: EntryQuery) { _entryQuery.value = query }

    fun clearEntryQuery() { _entryQuery.value = EntryQuery.Empty }

    fun deleteEntry(id: Long) {
        viewModelScope.launch {
            repository.deleteEntry(id)
            widgetUpdater.refreshTimeline()
        }
    }

    fun deleteEventType(id: Long) {
        viewModelScope.launch {
            // Reminders have no FK to event_types — detach them (unlink, deactivate,
            // cancel alarms) before the row goes, so none ever holds a dead id.
            reminderCoordinator.detachFromEventType(id)
            repository.deleteEventType(id)
            // Unbind any QuickAddWidget for this event (it re-renders as part of
            // the clear), then refresh timelines that showed its entries.
            widgetUpdater.clearQuickAddForEvent(id)
            widgetUpdater.refreshTimeline()
        }
    }

    fun archiveEvent() {
        val event = eventType.value ?: return
        viewModelScope.launch {
            val reminderIds = reminderCoordinator.deactivateForEventType(event.id)
            repository.archiveEventType(event.id)
            widgetUpdater.refreshTimeline()
            _uiEvents.trySend(EventDetailUiEvent.Archived(event.name, reminderIds))
        }
    }

    /** Unarchives the event and turns back on [reminderIds], the reminders archiving turned off. */
    fun undoArchive(reminderIds: List<Long>) {
        val id = eventIdFlow.value
        viewModelScope.launch {
            // Unarchive first: the coordinator refuses to turn on an archived event's reminder.
            repository.unarchiveEventType(id)
            reminderIds.forEach { reminderId ->
                reminderRepository.getById(reminderId)?.let {
                    reminderCoordinator.setActive(it, isActive = true)
                }
            }
            widgetUpdater.refreshTimeline()
        }
    }

    /** Unarchives the event. Its reminders stay off. */
    fun unarchiveEvent() {
        val id = eventIdFlow.value
        viewModelScope.launch {
            repository.unarchiveEventType(id)
            widgetUpdater.refreshTimeline()
        }
    }

    fun saveChart(config: ChartConfig) {
        viewModelScope.launch { chartRepository.saveChart(config) }
    }

    fun deleteChart(id: String) {
        viewModelScope.launch { chartRepository.deleteChart(id) }
    }

    fun exportCsv(uri: Uri, onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            try {
                val et = eventType.value ?: return@launch
                val allEntries = repository.getAllEntriesForEventType(et.id)
                csvManager.exportToCsv(uri, et, allEntries)
                onResult(true)
            } catch (e: Exception) {
                onResult(false)
            }
        }
    }
}

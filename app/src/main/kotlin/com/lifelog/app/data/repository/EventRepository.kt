package com.lifelog.app.data.repository

import androidx.room.withTransaction
import com.lifelog.app.data.db.LifeLogDatabase
import com.lifelog.app.data.db.toDomain
import com.lifelog.app.data.db.toEntity
import com.lifelog.app.data.db.toRow
import com.lifelog.app.data.db.dao.EventEntryDao
import com.lifelog.app.data.db.dao.EventFieldDao
import com.lifelog.app.data.db.dao.EventTypeDao
import com.lifelog.app.data.db.entity.EventFieldEntity
import com.lifelog.app.data.db.entity.EventTypeEntity
import com.lifelog.app.domain.compute.ComputedFields
import com.lifelog.app.domain.compute.ComputedSpecCodec
import com.lifelog.app.domain.compute.FormulaText
import com.lifelog.app.domain.compute.SpecState
import com.lifelog.app.domain.model.EntryRow
import com.lifelog.app.domain.model.EventEntry
import com.lifelog.app.domain.model.EventField
import com.lifelog.app.domain.model.EventType
import com.lifelog.app.domain.model.isComputed
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class EventRepository @Inject constructor(
    private val db: LifeLogDatabase,
    private val eventTypeDao: EventTypeDao,
    private val eventFieldDao: EventFieldDao,
    private val eventEntryDao: EventEntryDao
) {

    /**
     * The active events, live: archived ones are left out. Four whole-table reads
     * combined and joined in memory — deliberately not one field query per event type inside the transform, which
     * is what this used to do: that ran N queries on every emission of any of the
     * other flows, on a path six screens/widgets subscribe to (twice each on the
     * Events and Timeline screens).
     *
     * Observing `event_fields` rather than reading it one-shot also fixes what the
     * query count hid: with only the three flows below, an edit that touched just
     * a field definition — [addFieldOption] adding a choice mid-entry — changed no
     * observed table, so the list kept serving stale fields until an unrelated
     * write woke it.
     */
    fun observeActiveEventTypes(): Flow<List<EventType>> =
        observeWithDetails(eventTypeDao.observeActive())

    /** The archived events, most recently archived first. */
    fun observeArchivedEventTypes(): Flow<List<EventType>> =
        observeWithDetails(eventTypeDao.observeArchived())

    fun observeArchivedEventCount(): Flow<Int> =
        eventTypeDao.observeArchivedCount().distinctUntilChanged()

    /** Joins fields, entry counts and latest entry times onto the events of [eventTypes]. */
    private fun observeWithDetails(eventTypes: Flow<List<EventTypeEntity>>): Flow<List<EventType>> =
        combine(
            eventTypes,
            // Observed (not a one-shot getEntryCount) so adding/importing/deleting an
            // entry re-emits the list with a fresh count without an event-type edit.
            eventTypeDao.observeEntryCounts(),
            // Drives "Recent activity" sorting; re-emits on any entry change too.
            eventTypeDao.observeLatestEntryTimes(),
            eventFieldDao.observeAll()
        ) { entities, counts, latestTimes, fields ->
            val countByType = counts.associate { it.eventTypeId to it.count }
            val latestByType = latestTimes.associate { it.eventTypeId to it.latestAt }
            val fieldsByType = fields.groupByEventType()
            entities.map { entity ->
                entity.toDomain(
                    fields = fieldsByType[entity.id].orEmpty(),
                    entryCount = countByType[entity.id] ?: 0,
                    lastEntryAt = latestByType[entity.id]
                )
            }
        }

    /**
     * One event type with its fields, live.
     *
     * [distinctUntilChanged] because Room invalidates per *table*, not per row:
     * without it every write anywhere in `event_types` re-emitted this row
     * unchanged, and each of those re-emissions tore down and re-subscribed the
     * inner fields query as well.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeEventType(id: Long): Flow<EventType?> =
        eventTypeDao.observeById(id).distinctUntilChanged().flatMapLatest { entity ->
            eventFieldDao.observeByEventType(id).map { fieldEntities ->
                entity?.toDomain(fieldEntities.map { it.toDomain() })
            }
        }

    suspend fun getEventType(id: Long): EventType? {
        val entity = eventTypeDao.getById(id) ?: return null
        val fields = eventFieldDao.getByEventType(id).map { it.toDomain() }
        val count = eventTypeDao.getEntryCount(id)
        return entity.toDomain(fields, count)
    }

    /**
     * Persists an event type and its fields atomically. The field set is
     * replaced (delete-all then re-insert), so the whole operation runs inside a
     * single Room transaction — an interrupted save can never leave the event
     * with a partially-updated or missing set of field definitions.
     *
     * Editing an existing event is a targeted write: it never touches columns the
     * editor does not own, such as `createdAt`, whatever [eventType] holds for them.
     *
     * A new field has id 0, or a negative id by which formulas in [eventType] can refer to it.
     * It is stored under a generated id, and so are the references to it.
     */
    suspend fun saveEventType(eventType: EventType): Long = db.withTransaction {
        val id = if (eventType.id == 0L) {
            eventTypeDao.insert(eventType.toEntity())
        } else {
            eventTypeDao.updateDetails(
                id = eventType.id,
                name = eventType.name,
                description = eventType.description,
                category = eventType.category,
                colorArgb = eventType.colorArgb,
                iconName = eventType.iconName,
                updatedAt = System.currentTimeMillis()
            )
            eventType.id
        }
        eventFieldDao.deleteAllForEventType(id)
        val fields = eventType.fields.mapIndexed { index, field ->
            field.copy(id = maxOf(field.id, 0L), eventTypeId = id, sortOrder = index).toEntity()
        }
        val rowIds = eventFieldDao.insertAll(fields)
        val newIds = eventType.fields.zip(rowIds) { field, rowId -> field.id to rowId }
            .filter { (temporaryId, _) -> temporaryId < 0 }
            .toMap()
        if (newIds.isNotEmpty()) {
            fields.zip(rowIds) { field, rowId -> field.copy(id = rowId) }
                .mapNotNull { it.withFormulaIds(newIds) }
                .forEach { eventFieldDao.update(it) }
        }
        id
    }

    suspend fun deleteEventType(id: Long) {
        eventTypeDao.deleteById(id)
    }

    /**
     * Hides the event and its entries from every list until [unarchiveEventType].
     * Only the event's row changes; its entries, fields and charts stay as they are.
     */
    suspend fun archiveEventType(id: Long) {
        eventTypeDao.setArchivedAt(id, System.currentTimeMillis())
    }

    suspend fun unarchiveEventType(id: Long) {
        eventTypeDao.setArchivedAt(id, null)
    }

    /**
     * Appends [option] to a Choice/MultiSelect field's stored definition — a
     * targeted single-row update rather than [saveEventType]'s wholesale field
     * replacement, so an option added mid-entry can't race a concurrent edit of
     * the other fields. Works from a fresh read of the row (not a caller-held
     * copy) and returns the field as now persisted, or null when the field no
     * longer exists. An already-present option is left as-is.
     */
    suspend fun addFieldOption(fieldId: Long, option: String): EventField? {
        val stored = eventFieldDao.getById(fieldId)?.toDomain() ?: return null
        if (option in stored.options) return stored
        val updated = stored.copy(options = stored.options + option)
        eventFieldDao.update(updated.toEntity())
        return updated
    }

    /**
     * One event type's entries, decoded, newest first — the event detail screen's
     * list and its charts. Computed fields are evaluated over the whole event.
     *
     * The inputs are [distinctUntilChanged] for the same reason as
     * [observeEventType]: Room re-runs and re-emits a query whenever *any* row of
     * a table it reads changes, so logging an entry under a different event type
     * used to re-decode this one's whole history (two JSON parses a row) and
     * re-process every chart on the screen with byte-identical input. For the
     * fields that is decided after compiling them, so that only an edit which can
     * change a computed value gets through, not a rename or a new option.
     */
    fun observeEntriesForEventType(eventTypeId: Long): Flow<List<EventEntry>> {
        val entityFlow = eventTypeDao.observeById(eventTypeId).distinctUntilChanged()
        val entriesFlow = eventEntryDao.observeByEventType(eventTypeId).distinctUntilChanged()
        val computedFlow = eventFieldDao.observeByEventType(eventTypeId)
            .map { it.compileComputed() }
            .distinctUntilChanged()
        return combine(entityFlow, entriesFlow, computedFlow) { entity, entries, computed ->
            entries.map { it.toDomain(entity) }.withComputedColumns(computed)
        }
    }

    /**
     * Every entry of every active event, newest first, as list rows with values
     * still encoded — the Timeline's source. Whole-table flows joined with
     * [combine] rather than the entries flow flat-mapping the types flow: flat-mapping tore down and
     * re-subscribed the type query (and re-ran it) on every single entry write,
     * and cancelled an in-flight type emission whenever the two raced. Same shape
     * P1 applied to [observeActiveEventTypes].
     *
     * The entries query alone decides what is listed. The types flow only supplies
     * names and colours, so it includes archived events: the two flows update one
     * after the other when an event is archived, and in between its rows would
     * otherwise be drawn without a name.
     *
     * Rows are mapped with [toRow], so an emission costs one pass of field copies
     * and no parsing of entry values at all; the values of a row are decoded, and its
     * event's formulas evaluated, only if a card for it is actually drawn. Mapping
     * the whole table eagerly here was the Timeline's dominant cost — it ran on the
     * collector's thread, which for a `stateIn(viewModelScope, …)` collector is the
     * main thread.
     */
    fun observeActiveEntryRows(): Flow<List<EntryRow>> =
        combine(
            eventEntryDao.observeForActiveEvents(),
            eventTypeDao.observeAllIncludingArchived(),
            eventFieldDao.observeAll().map { it.compileComputedByEventType() }.distinctUntilChanged()
        ) { entries, types, computedByType ->
            val typeMap = types.associateBy { it.id }
            entries.map { it.toRow(typeMap[it.eventTypeId], computedByType[it.eventTypeId]) }
        }

    /**
     * One entry, for editing. Unlike every other read here it has the stored values
     * only, without those of computed fields: they are not the user's to edit.
     */
    suspend fun getEntry(id: Long): EventEntry? {
        val entity = eventEntryDao.getById(id) ?: return null
        return entity.toDomain(eventTypeDao.getById(entity.eventTypeId))
    }

    /** Values [entry] holds for computed fields are left out: those are never stored. */
    suspend fun saveEntry(entry: EventEntry): Long {
        val computedIds = eventFieldDao.getByEventType(entry.eventTypeId)
            .map { it.toDomain() }
            .filter { it.isComputed }
            .map { it.id }
        val entered = entry.copy(fieldValues = entry.fieldValues - computedIds.toSet())
        return if (entry.id == 0L) {
            eventEntryDao.insert(entered.toEntity())
        } else {
            eventEntryDao.update(entered.copy(updatedAt = System.currentTimeMillis()).toEntity())
            entry.id
        }
    }

    suspend fun deleteEntry(id: Long) {
        eventEntryDao.deleteById(id)
    }

    suspend fun getRecentEntries(limit: Int = 10): List<EventEntry> {
        val entities = eventEntryDao.getRecent(limit)
        val typeIds = entities.map { it.eventTypeId }.distinct()
        val types = typeIds.mapNotNull { eventTypeDao.getById(it) }.associateBy { it.id }
        val computedByType = eventFieldDao.getAll().compileComputedByEventType()
        return entities.map {
            it.toDomain(types[it.eventTypeId]).withComputedRow(computedByType[it.eventTypeId])
        }
    }

    /** The events the ZIP-of-CSV export writes: active ones only. */
    suspend fun getActiveEventTypesForExport(): List<EventType> {
        // Same whole-table shape as observeActiveEventTypes: three reads for the
        // export, not the two-per-type (fields + count) this used to issue.
        val fieldsByType = eventFieldDao.getAll().groupByEventType()
        val countByType = eventTypeDao.getEntryCounts().associate { it.eventTypeId to it.count }
        return eventTypeDao.getAllActive().map { entity ->
            entity.toDomain(
                fields = fieldsByType[entity.id].orEmpty(),
                entryCount = countByType[entity.id] ?: 0
            )
        }
    }

    suspend fun getAllEntriesForEventType(eventTypeId: Long): List<EventEntry> {
        val type = eventTypeDao.getById(eventTypeId)
        val computed = eventFieldDao.getByEventType(eventTypeId).compileComputed()
        return eventEntryDao.getAllForExport(eventTypeId)
            .map { it.toDomain(type) }
            .withComputedColumns(computed)
    }

    suspend fun getRecentEntriesByEventType(eventTypeId: Long, limit: Int = 10): List<EventEntry> {
        val type = eventTypeDao.getById(eventTypeId)
        if (type?.archivedAt != null) return emptyList()
        val computed = eventFieldDao.getByEventType(eventTypeId).compileComputed()
        val entities = eventEntryDao.getRecentByEventType(eventTypeId, limit)
        return entities.map { it.toDomain(type).withComputedRow(computed) }
    }

    suspend fun getRecentEntriesByCategory(category: String, limit: Int = 10): List<EventEntry> {
        val matchingTypes = eventTypeDao.getAllActive().filter { it.category == category }
        if (matchingTypes.isEmpty()) return emptyList()
        val typeIds = matchingTypes.map { it.id }
        val typeMap = matchingTypes.associateBy { it.id }
        val computedByType = eventFieldDao.getAll().compileComputedByEventType()
        return eventEntryDao.getRecentByEventTypes(typeIds, limit).map {
            it.toDomain(typeMap[it.eventTypeId]).withComputedRow(computedByType[it.eventTypeId])
        }
    }

    /**
     * Field definitions for the given event types, keyed by event-type id with
     * each list ordered by sortOrder. The timeline widget needs these to label
     * every stored value — an [EventEntry] only carries field id → value, so the
     * names ("Systolic", "Pulse", …) and units live on the field definitions.
     *
     * Every requested id gets an entry, empty when the type defines no fields.
     */
    suspend fun getFieldsByEventType(eventTypeIds: List<Long>): Map<Long, List<EventField>> {
        if (eventTypeIds.isEmpty()) return emptyMap()
        // One read for the table beats one per requested id: the widget calls this
        // with the type of every entry it renders, on every widget update.
        val fieldsByType = eventFieldDao.getAll().groupByEventType()
        return eventTypeIds.distinct().associateWith { fieldsByType[it].orEmpty() }
    }

    /** Tags in use by at least one active event. */
    suspend fun getActiveCategories(): List<String> =
        eventTypeDao.getAllActive()
            .mapNotNull { it.category.takeIf { c -> c.isNotBlank() } }
            .distinct()
            .sorted()
}

/**
 * Groups a whole-table field read by owning event type, mapping each row to its
 * domain model.
 *
 * Both DAO reads behind this order by (eventTypeId, sortOrder) and [groupBy]
 * preserves encounter order, so each type's list arrives in sortOrder without a
 * second sort — a query that drops that ORDER BY silently scrambles field order
 * in every form built from it.
 */
private fun List<EventFieldEntity>.groupByEventType(): Map<Long, List<EventField>> =
    groupBy { it.eventTypeId }.mapValues { (_, rows) -> rows.map { it.toDomain() } }

/**
 * This field with the references in its formula replaced as [newIds] says, or null if that
 * changes nothing. A formula this version cannot read has no references it knows of.
 */
private fun EventFieldEntity.withFormulaIds(newIds: Map<Long, Long>): EventFieldEntity? {
    val spec = (computedSpecJson?.let(ComputedSpecCodec::decode) as? SpecState.Readable)?.spec ?: return null
    val source = FormulaText.remapIds(spec.source, newIds)
    if (source == spec.source) return null
    return copy(computedSpecJson = ComputedSpecCodec.encode(spec.copy(source = source)))
}

/** The computed fields of the one event these rows belong to, or null if it has none. */
private fun List<EventFieldEntity>.compileComputed(): ComputedFields? =
    if (none { it.computedSpecJson != null }) null
    else ComputedFields.compile(map { it.toDomain() }).takeUnless { it.isEmpty }

/** [compileComputed] for a whole-table field read. Events without computed fields are left out. */
private fun List<EventFieldEntity>.compileComputedByEventType(): Map<Long, ComputedFields> =
    groupBy { it.eventTypeId }
        .mapNotNull { (eventTypeId, fields) -> fields.compileComputed()?.let { eventTypeId to it } }
        .toMap()

/** Evaluates [computed] with all of an event's entries in hand. */
private fun List<EventEntry>.withComputedColumns(computed: ComputedFields?): List<EventEntry> {
    if (computed == null) return this
    val results = computed.evaluateTable(this)
    return map { it.copy(fieldValues = computed.merge(it.fieldValues, results[it.id].orEmpty())) }
}

/** Evaluates [computed] for an entry on its own. */
private fun EventEntry.withComputedRow(computed: ComputedFields?): EventEntry =
    if (computed == null) this
    else copy(fieldValues = computed.merge(fieldValues, computed.evaluateRow(fieldValues)))

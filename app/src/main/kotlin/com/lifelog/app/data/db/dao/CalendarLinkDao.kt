package com.lifelog.app.data.db.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import com.lifelog.app.data.db.entity.CalendarLinkEntity
import com.lifelog.app.domain.calendar.LinkState
import kotlinx.coroutines.flow.Flow

/**
 * A link's state as `linkState` reads it: text that names no state counts as PENDING.
 * Queries that select by state use this, or such a link would never be picked up.
 */
private const val EFFECTIVE_STATE =
    "CASE WHEN state IN ('SYNCED', 'STALE', 'PENDING_DELETE') THEN state ELSE 'PENDING' END"

/**
 * The links between entries and calendar events, which double as the queue of calendar work.
 *
 * Two sides write here at the same time without a shared lock: the hooks, inside the
 * transaction that saves or deletes an entry, and the drain, which talks to the calendar for
 * as long as it takes. `revision` keeps them apart:
 *
 *  - every hook-side operation adds 1 to the revision of **every** row it addresses, even one
 *    whose state it leaves alone;
 *  - the drain records a result with the revision it read, and [markSynced] and
 *    [deleteIfUnchanged] do nothing if that has moved. [recordCalendarEvent] is its one
 *    unconditional write;
 *  - no hook-side operation deletes a row. The drain may be creating that link's calendar
 *    event at this moment, and the row is where the new id has to land.
 *
 * Do not add a write that sets `state` outside these rules: it would silently lose an edit.
 */
@Dao
interface CalendarLinkDao {

    // ── Reading ───────────────────────────────────────────────────────────────

    @Query("SELECT * FROM calendar_links WHERE entryId = :entryId")
    suspend fun get(entryId: Long): CalendarLinkEntity?

    /**
     * The next [limit] links in any of [states] after [afterEntryId], in entry order. A null
     * [eventTypeId] means every event.
     */
    @Query(
        """
        SELECT * FROM calendar_links
        WHERE $EFFECTIVE_STATE IN (:states)
          AND (:eventTypeId IS NULL OR eventTypeId = :eventTypeId)
          AND entryId > :afterEntryId
        ORDER BY entryId ASC
        LIMIT :limit
        """
    )
    suspend fun getBatch(
        states: Set<LinkState>,
        eventTypeId: Long?,
        afterEntryId: Long,
        limit: Int
    ): List<CalendarLinkEntity>

    /** How many links are in any of [states]. A null [eventTypeId] means every event. */
    @Query(
        """
        SELECT COUNT(*) FROM calendar_links
        WHERE $EFFECTIVE_STATE IN (:states)
          AND (:eventTypeId IS NULL OR eventTypeId = :eventTypeId)
        """
    )
    fun observeCount(states: Set<LinkState>, eventTypeId: Long?): Flow<Int>

    /** The calendar events in [calendarId] that some link points to. */
    @Query(
        """
        SELECT calEventId FROM calendar_links
        WHERE calCalendarId = :calendarId AND calEventId IS NOT NULL
        """
    )
    suspend fun calEventIdsForCalendar(calendarId: Long): List<Long>

    // ── Hooks and settings: every row addressed gets a new revision ───────────

    /**
     * The entry was saved: its link must be pushed, and is created if there is none. A link
     * waiting to be deleted stays that way.
     */
    @Transaction
    suspend fun markPending(entryId: Long, eventTypeId: Long) {
        if (bumpToPending(entryId) == 0) insertPending(entryId, eventTypeId)
    }

    /** Use [markPending]. */
    @Query(
        """
        UPDATE calendar_links
        SET revision = revision + 1,
            state = CASE state WHEN 'PENDING_DELETE' THEN state ELSE 'PENDING' END
        WHERE entryId = :entryId
        """
    )
    suspend fun bumpToPending(entryId: Long): Int

    /** Use [markPending]. */
    @Query(
        """
        INSERT INTO calendar_links (entryId, eventTypeId, state, revision)
        VALUES (:entryId, :eventTypeId, 'PENDING', 0)
        """
    )
    suspend fun insertPending(entryId: Long, eventTypeId: Long)

    /** Link every entry of the event that has no link yet. Existing links are not touched. */
    @Query(
        """
        INSERT INTO calendar_links (entryId, eventTypeId, state, revision)
        SELECT id, eventTypeId, 'PENDING', 0 FROM event_entries
        WHERE eventTypeId = :eventTypeId AND id NOT IN (SELECT entryId FROM calendar_links)
        """
    )
    suspend fun addPendingForUnlinkedEntries(eventTypeId: Long)

    /** The entry is being deleted. A link that was never pushed is kept too; the drain removes it. */
    @Query(
        """
        UPDATE calendar_links SET state = 'PENDING_DELETE', revision = revision + 1
        WHERE entryId = :entryId
        """
    )
    suspend fun markPendingDelete(entryId: Long)

    /** [markPendingDelete] for every link of the event. */
    @Query(
        """
        UPDATE calendar_links SET state = 'PENDING_DELETE', revision = revision + 1
        WHERE eventTypeId = :eventTypeId
        """
    )
    suspend fun markPendingDeleteForEventType(eventTypeId: Long)

    /** Something every calendar event of this event shows has changed: SYNCED links become STALE. */
    @Query(
        """
        UPDATE calendar_links
        SET revision = revision + 1,
            state = CASE state WHEN 'SYNCED' THEN 'STALE' ELSE state END
        WHERE eventTypeId = :eventTypeId
        """
    )
    suspend fun markStaleForEventType(eventTypeId: Long)

    /** [markStaleForEventType] for every event: after a restore the calendar may no longer match. */
    @Query(
        """
        UPDATE calendar_links
        SET revision = revision + 1,
            state = CASE state WHEN 'SYNCED' THEN 'STALE' ELSE state END
        """
    )
    suspend fun markAllSyncedStale()

    /**
     * Sync was turned on again before the calendar events it had been told to remove were
     * gone: keep those whose entry still exists.
     */
    @Query(
        """
        UPDATE calendar_links SET state = 'PENDING', revision = revision + 1
        WHERE eventTypeId = :eventTypeId AND state = 'PENDING_DELETE'
          AND entryId IN (SELECT id FROM event_entries)
        """
    )
    suspend fun reviveForEventType(eventTypeId: Long)

    /** Stop managing the event's calendar events, leaving them in the calendar. */
    @Query("DELETE FROM calendar_links WHERE eventTypeId = :eventTypeId")
    suspend fun deleteForEventType(eventTypeId: Long)

    // ── The drain's results ───────────────────────────────────────────────────

    /**
     * Record a successful push. Returns 0, having changed nothing, if the link has been
     * touched since the drain read [expectedRevision]: it must then be pushed again.
     */
    @Query(
        """
        UPDATE calendar_links
        SET state = 'SYNCED', calEventId = :calEventId, calCalendarId = :calCalendarId
        WHERE entryId = :entryId AND revision = :expectedRevision
          AND $EFFECTIVE_STATE IN ('PENDING', 'STALE')
        """
    )
    suspend fun markSynced(
        entryId: Long,
        calEventId: Long,
        calCalendarId: Long,
        expectedRevision: Int
    ): Int

    /**
     * Record which calendar event the link now has (nulls: none), whatever has happened to
     * the link meanwhile. State and revision are left as they are.
     */
    @Query(
        """
        UPDATE calendar_links SET calEventId = :calEventId, calCalendarId = :calCalendarId
        WHERE entryId = :entryId
        """
    )
    suspend fun recordCalendarEvent(entryId: Long, calEventId: Long?, calCalendarId: Long?)

    /**
     * Drop a link whose calendar event is gone. Returns 0, having deleted nothing, if the
     * link has been touched since the drain read [expectedRevision].
     */
    @Query(
        """
        DELETE FROM calendar_links
        WHERE entryId = :entryId AND revision = :expectedRevision AND state = 'PENDING_DELETE'
        """
    )
    suspend fun deleteIfUnchanged(entryId: Long, expectedRevision: Int): Int
}

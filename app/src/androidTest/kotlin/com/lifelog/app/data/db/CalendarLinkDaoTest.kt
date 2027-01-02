package com.lifelog.app.data.db

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lifelog.app.data.db.dao.CalendarLinkDao
import com.lifelog.app.data.db.entity.CalendarLinkEntity
import com.lifelog.app.data.db.entity.EventEntryEntity
import com.lifelog.app.data.db.entity.EventTypeEntity
import com.lifelog.app.domain.calendar.LinkState
import com.lifelog.app.domain.calendar.LinkState.PENDING
import com.lifelog.app.domain.calendar.LinkState.PENDING_DELETE
import com.lifelog.app.domain.calendar.LinkState.STALE
import com.lifelog.app.domain.calendar.LinkState.SYNCED
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Every operation of [CalendarLinkDao], and the revision rule it documents: the hooks and the
 * drain share these rows without a lock, so what each operation leaves alone matters as much
 * as what it changes.
 */
@RunWith(AndroidJUnit4::class)
class CalendarLinkDaoTest {

    private lateinit var db: LifeLogDatabase
    private lateinit var dao: CalendarLinkDao

    private var event = 0L
    private var otherEvent = 0L

    @Before
    fun openDb() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            LifeLogDatabase::class.java
        ).build()
        dao = db.calendarLinkDao()
        event = db.eventTypeDao().insert(EventTypeEntity(name = "Walk", colorArgb = 1))
        otherEvent = db.eventTypeDao().insert(EventTypeEntity(name = "Sleep", colorArgb = 1))
    }

    @After
    fun closeDb() {
        db.close()
    }

    private suspend fun seedEntry(eventTypeId: Long = event): Long =
        db.eventEntryDao().insert(EventEntryEntity(eventTypeId = eventTypeId))

    /** Writes a row as given. The DAO deliberately has no such operation. */
    private fun seed(link: CalendarLinkEntity): CalendarLinkEntity {
        db.openHelper.writableDatabase.execSQL(
            "INSERT INTO calendar_links (entryId, eventTypeId, calEventId, calCalendarId, state, revision) " +
                "VALUES (?, ?, ?, ?, ?, ?)",
            arrayOf(link.entryId, link.eventTypeId, link.calEventId, link.calCalendarId, link.state, link.revision)
        )
        return link
    }

    private fun link(entryId: Long, state: LinkState, eventTypeId: Long = event) =
        pushed(entryId, state.name, eventTypeId)

    private fun pushed(entryId: Long, state: String, eventTypeId: Long = event) =
        CalendarLinkEntity(entryId, eventTypeId, calEventId = 1000 + entryId, calCalendarId = 7, state, revision = 5)

    /** Seeds one link per state, entries 1 to 4 in [LinkState] order, for [event]. */
    private fun seedEveryState(): List<CalendarLinkEntity> =
        LinkState.entries.mapIndexed { i, state -> seed(link(i + 1L, state)) }

    private suspend fun links(vararg entryIds: Long) = entryIds.map { dao.get(it) }

    private fun CalendarLinkEntity.bumped(state: LinkState = linkState) =
        copy(state = state.name, revision = revision + 1)

    // ── markPending ───────────────────────────────────────────────────────────

    @Test
    fun markPending_createsALink_atRevisionZero() = runBlocking {
        dao.markPending(1, event)

        assertEquals(CalendarLinkEntity(1, event, null, null, "PENDING", 0), dao.get(1))
    }

    @Test
    fun markPending_keepsTheCalendarIds_bumpsEveryState_andDoesNotResurrectADelete() = runBlocking {
        val (synced, pending, stale, deleting) = seedEveryState()

        for (entryId in 1L..4L) dao.markPending(entryId, event)

        assertEquals(
            listOf(synced.bumped(PENDING), pending.bumped(), stale.bumped(PENDING), deleting.bumped()),
            links(1, 2, 3, 4)
        )
    }

    // ── markPendingDelete ─────────────────────────────────────────────────────

    @Test
    fun markPendingDelete_marksAndBumpsEveryState_andOnlyThatEntry() = runBlocking {
        val seeded = seedEveryState()
        val bystander = seed(link(5, SYNCED))

        for (entryId in 1L..4L) dao.markPendingDelete(entryId)

        assertEquals(seeded.map { it.bumped(PENDING_DELETE) }, links(1, 2, 3, 4))
        assertEquals(bystander, dao.get(5))
    }

    @Test
    fun markPendingDelete_keepsALinkThatWasNeverPushed() = runBlocking {
        dao.markPending(1, event)
        dao.markPending(2, event)

        dao.markPendingDelete(1)
        assertEquals(CalendarLinkEntity(1, event, null, null, "PENDING_DELETE", 1), dao.get(1))

        dao.markPendingDeleteForEventType(event)
        assertEquals(CalendarLinkEntity(1, event, null, null, "PENDING_DELETE", 2), dao.get(1))
        assertEquals(CalendarLinkEntity(2, event, null, null, "PENDING_DELETE", 1), dao.get(2))
    }

    @Test
    fun markPendingDelete_withoutALink_createsNone() = runBlocking {
        dao.markPendingDelete(1)

        assertNull(dao.get(1))
    }

    @Test
    fun markPendingDeleteForEventType_marksAndBumpsEveryLinkOfThatEvent() = runBlocking {
        val seeded = seedEveryState()
        val other = seed(link(5, SYNCED, otherEvent))

        dao.markPendingDeleteForEventType(event)

        assertEquals(seeded.map { it.bumped(PENDING_DELETE) }, links(1, 2, 3, 4))
        assertEquals(other, dao.get(5))
    }

    // ── markStale ─────────────────────────────────────────────────────────────

    @Test
    fun markStaleForEventType_changesOnlySyncedLinks_butBumpsEveryLinkOfThatEvent() = runBlocking {
        val (synced, pending, stale, deleting) = seedEveryState()
        val other = seed(link(5, SYNCED, otherEvent))

        dao.markStaleForEventType(event)

        assertEquals(
            listOf(synced.bumped(STALE), pending.bumped(), stale.bumped(), deleting.bumped()),
            links(1, 2, 3, 4)
        )
        assertEquals(other, dao.get(5))
    }

    @Test
    fun markAllSyncedStale_doesTheSameForEveryEvent() = runBlocking {
        val (synced, pending, stale, deleting) = seedEveryState()
        val other = seed(link(5, SYNCED, otherEvent))

        dao.markAllSyncedStale()

        assertEquals(
            listOf(
                synced.bumped(STALE), pending.bumped(), stale.bumped(), deleting.bumped(),
                other.bumped(STALE)
            ),
            links(1, 2, 3, 4, 5)
        )
    }

    // ── Turning sync on and off ───────────────────────────────────────────────

    @Test
    fun revive_bringsBackOnlyPendingDeletesWhoseEntryExists() = runBlocking {
        val kept = seedEntry()
        val synced = seedEntry()
        val otherEntry = seedEntry(otherEvent)
        val deletedEntry = 99L
        val keptLink = seed(link(kept, PENDING_DELETE))
        val syncedLink = seed(link(synced, SYNCED))
        val otherLink = seed(link(otherEntry, PENDING_DELETE, otherEvent))
        val orphan = seed(link(deletedEntry, PENDING_DELETE))

        dao.reviveForEventType(event)

        assertEquals(
            listOf(keptLink.bumped(PENDING), syncedLink, otherLink, orphan),
            links(kept, synced, otherEntry, deletedEntry)
        )
    }

    @Test
    fun addPendingForUnlinkedEntries_linksOnlyWhatHasNoLink_andIsIdempotent() = runBlocking {
        val linked = seed(link(seedEntry(), SYNCED))
        val first = seedEntry()
        val second = seedEntry()
        val otherEntry = seedEntry(otherEvent)

        repeat(2) {
            dao.addPendingForUnlinkedEntries(event)

            assertEquals(
                listOf(
                    linked,
                    CalendarLinkEntity(first, event, null, null, "PENDING", 0),
                    CalendarLinkEntity(second, event, null, null, "PENDING", 0),
                    null
                ),
                links(linked.entryId, first, second, otherEntry)
            )
        }
    }

    @Test
    fun deleteForEventType_dropsEveryLinkOfThatEventOnly() = runBlocking {
        seedEveryState()
        val other = seed(link(5, PENDING, otherEvent))

        dao.deleteForEventType(event)

        assertEquals(listOf(null, null, null, null, other), links(1, 2, 3, 4, 5))
    }

    // ── The drain's results ───────────────────────────────────────────────────

    @Test
    fun markSynced_recordsTheIds_andKeepsTheRevision() = runBlocking {
        dao.markPending(1, event)
        val stale = seed(link(2, STALE))

        assertEquals(1, dao.markSynced(1, calEventId = 50, calCalendarId = 8, expectedRevision = 0))
        assertEquals(1, dao.markSynced(2, calEventId = 51, calCalendarId = 8, expectedRevision = 5))

        assertEquals(CalendarLinkEntity(1, event, 50, 8, "SYNCED", 0), dao.get(1))
        assertEquals(stale.copy(calEventId = 51, calCalendarId = 8, state = "SYNCED"), dao.get(2))
    }

    @Test
    fun markSynced_changesNothing_whenTheLinkWasTouchedSinceItWasRead() = runBlocking {
        val read = seed(link(1, PENDING))
        dao.markPending(1, event) // saved again while its push was in flight

        assertEquals(0, dao.markSynced(1, 50, 8, expectedRevision = read.revision))

        assertEquals(read.bumped(), dao.get(1))
    }

    @Test
    fun markSynced_changesNothing_onALinkThatIsNotWaitingToBePushed() = runBlocking {
        val deleting = seed(link(1, PENDING_DELETE))
        val synced = seed(link(2, SYNCED))

        assertEquals(0, dao.markSynced(1, 50, 8, expectedRevision = 5))
        assertEquals(0, dao.markSynced(2, 50, 8, expectedRevision = 5))

        assertEquals(listOf(deleting, synced), links(1, 2))
    }

    @Test
    fun recordCalendarEvent_setsOrClearsTheIds_andNothingElse() = runBlocking {
        val seeded = seedEveryState()

        for (entryId in 1L..4L) dao.recordCalendarEvent(entryId, 50, 8)
        assertEquals(seeded.map { it.copy(calEventId = 50, calCalendarId = 8) }, links(1, 2, 3, 4))

        for (entryId in 1L..4L) dao.recordCalendarEvent(entryId, null, null)
        assertEquals(seeded.map { it.copy(calEventId = null, calCalendarId = null) }, links(1, 2, 3, 4))
    }

    @Test
    fun deleteIfUnchanged_deletesOnlyAnUntouchedPendingDelete() = runBlocking {
        seed(link(1, PENDING_DELETE))
        val touched = seed(link(2, PENDING_DELETE))
        dao.markPendingDelete(2)
        val pending = seed(link(3, PENDING))

        assertEquals(1, dao.deleteIfUnchanged(1, expectedRevision = 5))
        assertEquals(0, dao.deleteIfUnchanged(2, expectedRevision = 5))
        assertEquals(0, dao.deleteIfUnchanged(3, expectedRevision = 5))

        assertEquals(listOf(null, touched.bumped(), pending), links(1, 2, 3))
    }

    // ── Reading ───────────────────────────────────────────────────────────────

    @Test
    fun getBatch_pagesInEntryOrder_withinTheStatesAndEventAsked() = runBlocking {
        listOf(9L, 2L, 7L, 4L).forEach { seed(link(it, PENDING)) }
        seed(link(3, PENDING_DELETE))
        seed(link(5, SYNCED))
        seed(link(6, PENDING, otherEvent))

        suspend fun page(states: Set<LinkState>, eventTypeId: Long?, after: Long) =
            dao.getBatch(states, eventTypeId, after, limit = 3).map { it.entryId }

        val waiting = setOf(PENDING, PENDING_DELETE)
        assertEquals(listOf(2L, 3L, 4L), page(waiting, null, after = 0))
        assertEquals(listOf(6L, 7L, 9L), page(waiting, null, after = 4))
        assertEquals(emptyList<Long>(), page(waiting, null, after = 9))
        assertEquals(listOf(4L, 7L, 9L), page(setOf(PENDING), event, after = 2))
        assertEquals(listOf(6L), page(waiting, otherEvent, after = 0))
    }

    @Test
    fun observeCount_countsTheStatesAndEventAsked() = runBlocking {
        seedEveryState()
        seed(link(5, PENDING, otherEvent))

        assertEquals(2, dao.observeCount(setOf(PENDING), null).first())
        assertEquals(1, dao.observeCount(setOf(PENDING), event).first())
        assertEquals(4, dao.observeCount(LinkState.entries.toSet() - SYNCED, null).first())
        assertEquals(0, dao.observeCount(setOf(STALE), otherEvent).first())
    }

    @Test
    fun calEventIdsForCalendar_listsTheEventsWrittenToIt() = runBlocking {
        seedEveryState()
        seed(link(5, SYNCED).copy(calCalendarId = 8))
        seed(link(6, PENDING).copy(calEventId = null))

        assertEquals(setOf(1001L, 1002L, 1003L, 1004L), dao.calEventIdsForCalendar(7).toSet())
        assertEquals(listOf(1005L), dao.calEventIdsForCalendar(8))
    }

    /** Otherwise it would sit unpushed for good, or be pushed again by every drain. */
    @Test
    fun aLinkInAnUnknownState_isPickedUpAsPending_andCanBecomeSynced() = runBlocking {
        seed(pushed(1, state = "FROM_THE_FUTURE"))

        assertEquals(PENDING, dao.get(1)?.linkState)
        assertEquals(1, dao.observeCount(setOf(PENDING), event).first())
        assertEquals(0, dao.observeCount(setOf(SYNCED, STALE, PENDING_DELETE), null).first())
        assertEquals(listOf(1L), dao.getBatch(setOf(PENDING), null, 0, 50).map { it.entryId })

        assertEquals(1, dao.markSynced(1, 50, 8, expectedRevision = 5))
        assertEquals(SYNCED, dao.get(1)?.linkState)
    }

    @Test
    fun entriesByIds_returnsThoseThatExist() = runBlocking {
        val first = seedEntry()
        seedEntry()
        val third = seedEntry(otherEvent)

        val found = db.eventEntryDao().getByIds(listOf(third, 99, first))

        assertEquals(setOf(first, third), found.map { it.id }.toSet())
    }
}

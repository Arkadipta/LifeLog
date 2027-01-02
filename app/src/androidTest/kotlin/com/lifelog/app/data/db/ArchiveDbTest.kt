package com.lifelog.app.data.db

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lifelog.app.data.db.entity.ChartConfigEntity
import com.lifelog.app.data.db.entity.EventEntryEntity
import com.lifelog.app.data.db.entity.EventFieldEntity
import com.lifelog.app.data.db.entity.EventTypeEntity
import com.lifelog.app.data.db.entity.ReminderEntity
import com.lifelog.app.data.repository.EventRepository
import com.lifelog.app.data.repository.ReminderRepository
import com.lifelog.app.domain.model.EventType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * What archiving an event hides and what it leaves alone. Every list an event or its
 * entries can appear in is read here with one active and one archived event present.
 */
@RunWith(AndroidJUnit4::class)
class ArchiveDbTest {

    private lateinit var db: LifeLogDatabase
    private lateinit var repo: EventRepository

    private var active = 0L
    private var archived = 0L

    @Before
    fun openDb() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            LifeLogDatabase::class.java
        ).build()
        repo = EventRepository(db, db.eventTypeDao(), db.eventFieldDao(), db.eventEntryDao())

        active = seedEvent("Walk", tag = "Health")
        archived = seedEvent("Blood Pressure", tag = "Medical", archivedAt = 500L)
        // The archived event holds the newest entries, so a limit applied too early shows.
        seedEntries(active, 1L, 2L, 3L)
        seedEntries(archived, 10L, 11L, 12L)
    }

    @After
    fun closeDb() {
        db.close()
    }

    private suspend fun seedEvent(name: String, tag: String, archivedAt: Long? = null): Long =
        db.eventTypeDao().insert(
            EventTypeEntity(name = name, category = tag, colorArgb = 1, archivedAt = archivedAt)
        )

    private suspend fun seedEntries(eventId: Long, vararg times: Long) = times.forEach {
        db.eventEntryDao().insert(EventEntryEntity(eventTypeId = eventId, createdAt = it, updatedAt = it))
    }

    // ── What is hidden ────────────────────────────────────────────────────────

    @Test
    fun activeEvents_leaveOutArchivedOnes() = runBlocking {
        assertEquals(listOf(active), repo.observeActiveEventTypes().first().map { it.id })
        assertEquals(listOf(active), db.eventTypeDao().getAllActive().map { it.id })
    }

    @Test
    fun timelineRows_leaveOutEntriesOfArchivedEvents() = runBlocking {
        val rows = repo.observeActiveEntryRows().first()
        assertEquals(listOf(3L, 2L, 1L), rows.map { it.createdAt })
        assertEquals(setOf("Walk"), rows.map { it.eventTypeName }.toSet())
    }

    @Test
    fun recentEntries_applyTheLimitAfterFiltering() = runBlocking {
        assertEquals(listOf(3L, 2L), repo.getRecentEntries(2).map { it.createdAt })
    }

    @Test
    fun recentEntriesOfOneEvent_areEmptyWhileItIsArchived() = runBlocking {
        assertTrue(repo.getRecentEntriesByEventType(archived, 10).isEmpty())
        assertEquals(3, repo.getRecentEntriesByEventType(active, 10).size)

        repo.unarchiveEventType(archived)
        assertEquals(3, repo.getRecentEntriesByEventType(archived, 10).size)
    }

    @Test
    fun recentEntriesOfATag_leaveOutArchivedEvents() = runBlocking {
        val alsoArchived = seedEvent("Run", tag = "Health", archivedAt = 600L)
        seedEntries(alsoArchived, 20L)

        assertEquals(listOf(3L, 2L, 1L), repo.getRecentEntriesByCategory("Health", 10).map { it.createdAt })
        assertTrue(repo.getRecentEntriesByCategory("Medical", 10).isEmpty())
    }

    @Test
    fun tagUsedOnlyByArchivedEvents_isNotOffered() = runBlocking {
        assertEquals(listOf("Health"), repo.getActiveCategories())
        repo.unarchiveEventType(archived)
        assertEquals(listOf("Health", "Medical"), repo.getActiveCategories())
    }

    @Test
    fun csvArchive_leavesOutArchivedEvents() = runBlocking {
        val exported = repo.getActiveEventTypesForExport()
        assertEquals(listOf(active), exported.map { it.id })
        assertEquals(3, exported.single().entryCount)
    }

    // ── What still sees archived events ───────────────────────────────────────

    @Test
    fun archivedEvents_areListedNewestArchivedFirst_withTheirCounts() = runBlocking {
        val later = seedEvent("Archived later", tag = "", archivedAt = 900L)

        val listed = repo.observeArchivedEventTypes().first()
        assertEquals(listOf(later, archived), listed.map { it.id })
        assertEquals(listOf(0, 3), listed.map { it.entryCount })
        assertEquals(500L, listed.last().archivedAt)
        assertEquals(2, repo.observeArchivedEventCount().first())
    }

    @Test
    fun readsById_andFullTableReads_includeArchivedEvents() = runBlocking {
        assertTrue(repo.getEventType(archived)!!.isArchived)
        assertTrue(repo.observeEventType(archived).first()!!.isArchived)
        assertEquals(3, repo.observeEntriesForEventType(archived).first().size)
        assertEquals(3, repo.getAllEntriesForEventType(archived).size)
        assertEquals(setOf(active, archived), db.eventTypeDao().getAll().map { it.id }.toSet())
        assertEquals(6, db.eventEntryDao().getAllEntries().size)
    }

    @Test
    fun reminderOfAnArchivedEvent_keepsItsEventName() = runBlocking {
        db.reminderDao().insert(ReminderEntity(eventTypeId = archived, title = "Take BP"))
        val reminders = ReminderRepository(db.reminderDao(), db.eventTypeDao()).observeAll().first()
        assertEquals("Blood Pressure", reminders.single().eventTypeName)
    }

    // ── Writes ────────────────────────────────────────────────────────────────

    @Test
    fun editingAnArchivedEvent_leavesItArchived() = runBlocking {
        // Built the way CreateEventViewModel.persist builds it: no archivedAt.
        repo.saveEventType(EventType(id = archived, name = "BP", category = "Medical"))

        val stored = db.eventTypeDao().getById(archived)!!
        assertEquals("BP", stored.name)
        assertEquals(500L, stored.archivedAt)
    }

    @Test
    fun archiving_isIdempotent_andTouchesOneEvent() = runBlocking {
        val before = System.currentTimeMillis()
        repo.archiveEventType(active)
        val first = db.eventTypeDao().getById(active)!!.archivedAt
        assertNotNull(first)
        assertTrue(first!! in before..System.currentTimeMillis())
        assertEquals(500L, db.eventTypeDao().getById(archived)!!.archivedAt)

        // Again, at a time that cannot be mistaken for the first.
        db.eventTypeDao().setArchivedAt(active, first + 60_000)
        assertEquals(first, db.eventTypeDao().getById(active)!!.archivedAt)

        repeat(2) {
            repo.unarchiveEventType(active)
            assertNull(db.eventTypeDao().getById(active)!!.archivedAt)
        }
        assertEquals(500L, db.eventTypeDao().getById(archived)!!.archivedAt)
    }

    @Test
    fun archiveThenUnarchive_restoresTheEventExactly() = runBlocking {
        db.eventFieldDao().insert(EventFieldEntity(eventTypeId = active, name = "Km", type = "NUMERIC"))
        db.chartConfigDao().upsert(ChartConfigEntity(id = "chart-1", eventTypeId = active, configJson = "{}"))
        suspend fun everything() = listOf(
            db.eventTypeDao().getAll(),
            db.eventFieldDao().getAll(),
            db.eventEntryDao().getAllEntries(),
            db.chartConfigDao().getAll()
        )
        val before = everything()

        repo.archiveEventType(active)
        assertEquals("only the event row changes", before.drop(1), everything().drop(1))
        repo.unarchiveEventType(active)

        assertEquals(before, everything())
        assertEquals(listOf(active), repo.observeActiveEventTypes().first().map { it.id })
    }
}

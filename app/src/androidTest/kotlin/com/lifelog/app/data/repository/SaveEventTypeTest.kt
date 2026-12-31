package com.lifelog.app.data.repository

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lifelog.app.data.db.LifeLogDatabase
import com.lifelog.app.data.db.entity.EventFieldEntity
import com.lifelog.app.data.db.entity.EventTypeEntity
import com.lifelog.app.domain.model.EventField
import com.lifelog.app.domain.model.EventType
import com.lifelog.app.domain.model.FieldType
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * ADH-01: saving an edited event must write only what the editor edits.
 *
 * The editor builds its [EventType] without `createdAt`, so the property holds
 * its default, the current time. A full-row update copied that into the table,
 * and every edited event jumped to the top of the "Newest created" sort.
 */
@RunWith(AndroidJUnit4::class)
class SaveEventTypeTest {

    private lateinit var db: LifeLogDatabase
    private lateinit var repo: EventRepository

    @Before
    fun openDb() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            LifeLogDatabase::class.java
        ).build()
        repo = EventRepository(db, db.eventTypeDao(), db.eventFieldDao(), db.eventEntryDao())
    }

    @After
    fun closeDb() {
        db.close()
    }

    @Test
    fun saveEventType_edit_keepsCreatedAt_advancesUpdatedAt() = runBlocking {
        val typeId = db.eventTypeDao().insert(
            EventTypeEntity(
                name = "Meal",
                colorArgb = 1,
                createdAt = OLD_TIMESTAMP,
                updatedAt = OLD_TIMESTAMP
            )
        )
        val otherId = db.eventTypeDao().insert(
            EventTypeEntity(
                name = "Walk",
                colorArgb = 2,
                createdAt = OLD_TIMESTAMP,
                updatedAt = OLD_TIMESTAMP
            )
        )
        val other = db.eventTypeDao().getById(otherId)
        val keptId = db.eventFieldDao().insert(
            EventFieldEntity(eventTypeId = typeId, name = "Calories", type = "NUMERIC", sortOrder = 0)
        )
        db.eventFieldDao().insert(
            EventFieldEntity(eventTypeId = typeId, name = "Removed", type = "TEXT", sortOrder = 1)
        )

        // Built the way CreateEventViewModel.persist builds it: no createdAt.
        val savedId = repo.saveEventType(
            EventType(
                id = typeId,
                name = "Dinner",
                description = "Evening meal",
                category = "Food",
                colorArgb = 3,
                iconName = "restaurant",
                fields = listOf(
                    EventField(name = "Notes", type = FieldType.TEXT),
                    EventField(id = keptId, eventTypeId = typeId, name = "Energy", type = FieldType.NUMERIC)
                )
            )
        )

        assertEquals(typeId, savedId)
        val stored = db.eventTypeDao().getById(typeId)!!
        assertEquals(OLD_TIMESTAMP, stored.createdAt)
        assertTrue("updatedAt should advance", stored.updatedAt > OLD_TIMESTAMP)
        assertEquals(
            EventTypeEntity(
                id = typeId,
                name = "Dinner",
                description = "Evening meal",
                category = "Food",
                colorArgb = 3,
                iconName = "restaurant",
                createdAt = OLD_TIMESTAMP,
                updatedAt = stored.updatedAt
            ),
            stored
        )

        val fields = db.eventFieldDao().getByEventType(typeId)
        assertEquals(listOf("Notes", "Energy"), fields.map { it.name })
        assertEquals("a surviving field keeps its id", keptId, fields[1].id)

        assertEquals("another event's row is untouched", other, db.eventTypeDao().getById(otherId))
    }

    @Test
    fun saveEventType_new_setsBothTimestampsToNow() = runBlocking {
        val before = System.currentTimeMillis()
        val id = repo.saveEventType(
            EventType(name = "Meal", fields = listOf(EventField(name = "Notes", type = FieldType.TEXT)))
        )
        val after = System.currentTimeMillis()

        val stored = db.eventTypeDao().getById(id)!!
        assertTrue(stored.createdAt in before..after)
        assertTrue(stored.updatedAt in before..after)
        assertEquals(listOf("Notes"), db.eventFieldDao().getByEventType(id).map { it.name })
    }

    private companion object {
        /** 2020-09-13: far enough back that no clock on a test device reaches it. */
        const val OLD_TIMESTAMP = 1_600_000_000_000L
    }
}

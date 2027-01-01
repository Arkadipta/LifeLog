package com.lifelog.app.notifications

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lifelog.app.data.db.LifeLogDatabase
import com.lifelog.app.data.db.entity.EventTypeEntity
import com.lifelog.app.data.db.toEntity
import com.lifelog.app.data.repository.ReminderRepository
import com.lifelog.app.domain.model.RecurrenceRule
import com.lifelog.app.domain.model.RecurrenceType
import com.lifelog.app.domain.model.Reminder
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The reminders of an archived event, against a real AlarmManager: archiving turns them off,
 * nothing turns one on while the event is archived, and unarchiving lifts that.
 *
 * Ids sit in their own block far above the app's, as in [ReminderCoordinatorTest].
 */
@RunWith(AndroidJUnit4::class)
class ArchivedEventRemindersTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: LifeLogDatabase
    private lateinit var scheduler: ReminderScheduler
    private lateinit var coordinator: ReminderCoordinator

    private val onA = 9_500_001L
    private val onB = 9_500_002L
    private val alreadyOff = 9_500_003L
    private val ofOtherEvent = 9_500_004L
    private val ids = listOf(onA, onB, alreadyOff, ofOtherEvent)

    private var event = 0L
    private var otherEvent = 0L

    @Before
    fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(context, LifeLogDatabase::class.java).build()
        scheduler = ReminderScheduler(context)
        coordinator = ReminderCoordinator(
            ReminderRepository(db.reminderDao(), db.eventTypeDao()),
            scheduler
        )
        event = db.eventTypeDao().insert(EventTypeEntity(name = "Blood Pressure", colorArgb = 1))
        otherEvent = db.eventTypeDao().insert(EventTypeEntity(name = "Walk", colorArgb = 2))
        seed(reminder(onA))
        seed(reminder(onB))
        seed(reminder(alreadyOff).copy(isActive = false))
        seed(reminder(ofOtherEvent).copy(eventTypeId = otherEvent))
    }

    @After
    fun tearDown() {
        ids.forEach { scheduler.cancel(it) }
        db.close()
    }

    private fun reminder(id: Long) = Reminder(
        id = id,
        eventTypeId = event,
        title = "Reminder $id",
        recurrenceRule = RecurrenceRule(type = RecurrenceType.DAILY, timeOfDayMinutes = 8 * 60),
        nextTriggerAt = System.currentTimeMillis() + HOUR
    )

    private suspend fun seed(reminder: Reminder) {
        db.reminderDao().insert(reminder.toEntity())
        if (reminder.isActive) scheduler.schedule(reminder)
    }

    private suspend fun archive() = db.eventTypeDao().setArchivedAt(event, 1_000L)
    private suspend fun unarchive() = db.eventTypeDao().setArchivedAt(event, null)

    private suspend fun assertOn(id: Long) {
        assertTrue("row of $id", db.reminderDao().getById(id)!!.isActive)
        assertTrue("alarm of $id", scheduler.hasAlarmToken(id))
    }

    private suspend fun assertOff(id: Long) {
        assertFalse("row of $id", db.reminderDao().getById(id)!!.isActive)
        assertFalse("alarm of $id", scheduler.hasAlarmToken(id))
    }

    @Test
    fun archiving_turnsOffOnlyTheEventsActiveReminders_andUndoRestoresExactlyThose() = runBlocking {
        val turnedOff = coordinator.deactivateForEventType(event)
        archive()

        assertEquals(setOf(onA, onB), turnedOff.toSet())
        listOf(onA, onB, alreadyOff).forEach {
            assertOff(it)
            assertEquals("still linked", event, db.reminderDao().getById(it)!!.eventTypeId)
        }
        assertOn(ofOtherEvent)

        unarchive()
        turnedOff.forEach { assertTrue(coordinator.setActive(reminder(it).copy(isActive = false), true)) }

        assertOn(onA)
        assertOn(onB)
        assertOff(alreadyOff)
    }

    @Test
    fun setActive_refusesWhileArchived_andWorksAgainAfterUnarchive() = runBlocking {
        archive()
        val before = db.reminderDao().getById(alreadyOff)

        assertFalse(coordinator.setActive(reminder(alreadyOff), isActive = true))
        assertEquals(before, db.reminderDao().getById(alreadyOff))
        assertOff(alreadyOff)

        // Turning one off is never refused.
        assertTrue(coordinator.setActive(reminder(onA), isActive = false))
        assertOff(onA)

        unarchive()
        assertTrue(coordinator.setActive(reminder(alreadyOff), isActive = true))
        assertOn(alreadyOff)
    }

    @Test
    fun save_storesTheReminderOffWhileArchived_andOnOtherwise() = runBlocking {
        archive()

        coordinator.save(reminder(onA).copy(title = "Edited"))
        assertOff(onA)
        assertEquals("Edited", db.reminderDao().getById(onA)!!.title)

        // Linked to an active event instead, or to none.
        coordinator.save(reminder(onA).copy(eventTypeId = otherEvent))
        assertOn(onA)
        coordinator.save(reminder(onB).copy(eventTypeId = null))
        assertOn(onB)

        unarchive()
        coordinator.save(reminder(alreadyOff))
        assertOn(alreadyOff)
    }

    /** The reminder was ringing when its event was archived, and then Snooze was tapped. */
    @Test
    fun snooze_doesNotTurnTheReminderBackOnWhileArchived() = runBlocking {
        coordinator.deactivateForEventType(event)
        archive()

        coordinator.snooze(onA)
        assertOff(onA)

        unarchive()
        coordinator.snooze(onA)
        assertOn(onA)
    }

    private companion object {
        const val HOUR = 3_600_000L
    }
}

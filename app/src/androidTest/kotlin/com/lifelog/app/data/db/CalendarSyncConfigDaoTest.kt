package com.lifelog.app.data.db

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lifelog.app.data.db.entity.CalendarSyncConfigEntity
import com.lifelog.app.data.db.entity.EventTypeEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CalendarSyncConfigDaoTest {

    @Test
    fun settingsAreStoredPerEvent_andKeptWhenTurnedOff() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            LifeLogDatabase::class.java
        ).build()
        try {
            val dao = db.calendarSyncConfigDao()
            val (walk, sleep) = listOf("Walk", "Sleep").map {
                db.eventTypeDao().insert(EventTypeEntity(name = it, colorArgb = 1))
            }
            assertNull(dao.get(walk))
            assertNull(dao.observe(walk).first())

            val walkSettings = CalendarSyncConfigEntity(
                eventTypeId = walk, enabled = true, calendarId = 3,
                accountName = "me", accountType = "local", calendarName = "Log",
                titleFieldId = 12, durationMinutes = 30, installId = "install"
            )
            val sleepSettings = walkSettings.copy(eventTypeId = sleep, titleFieldId = null)
            dao.upsert(walkSettings)
            dao.upsert(sleepSettings)
            assertEquals(listOf(walkSettings, sleepSettings), dao.getAll())

            val changed = walkSettings.copy(calendarId = 4, calendarName = "Other", durationMinutes = 60)
            dao.upsert(changed)
            dao.setEnabled(walk, false)

            assertEquals(changed.copy(enabled = false), dao.get(walk))
            assertEquals(changed.copy(enabled = false), dao.observe(walk).first())
            assertEquals(listOf(changed.copy(enabled = false), sleepSettings), dao.observeAll().first())
        } finally {
            db.close()
        }
    }
}

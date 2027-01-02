package com.lifelog.app.data.repository

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lifelog.app.data.db.LifeLogDatabase
import com.lifelog.app.data.db.entity.EventEntryEntity
import com.lifelog.app.data.db.entity.EventFieldEntity
import com.lifelog.app.data.db.entity.EventTypeEntity
import com.lifelog.app.domain.model.EntryRow
import com.lifelog.app.domain.model.FieldValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * CF-04: every read that shows entries includes the values of computed fields, the read
 * that edits one does not, and no write stores them.
 */
@RunWith(AndroidJUnit4::class)
class ComputedReadPathsTest {

    private lateinit var db: LifeLogDatabase
    private lateinit var repo: EventRepository

    private var eventId = 0L
    private var inputId = 0L
    private var computedId = 0L

    /** One event with a Number field and a field that doubles it, and two entries. */
    @Before
    fun seed() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            LifeLogDatabase::class.java
        ).build()
        repo = EventRepository(db, db.eventTypeDao(), db.eventFieldDao(), db.eventEntryDao())

        eventId = db.eventTypeDao().insert(EventTypeEntity(name = "Run", category = "Fitness", colorArgb = 1))
        inputId = db.eventFieldDao().insert(
            EventFieldEntity(eventTypeId = eventId, name = "Input", type = "NUMERIC")
        )
        computedId = db.eventFieldDao().insert(
            EventFieldEntity(
                eventTypeId = eventId, name = "Double", type = "NUMERIC", sortOrder = 1,
                computedSpecJson = spec("{$inputId} * 2")
            )
        )
        // The newer entry also holds a value under the computed field, which must never show.
        insertEntry(createdAt = 2, numeric(inputId, 20.0), numeric(computedId, 99.0))
        insertEntry(createdAt = 1, numeric(inputId, 10.0))
        Unit
    }

    @After
    fun closeDb() {
        db.close()
    }

    private fun spec(source: String) = """{"version":1,"source":"$source"}"""

    private fun numeric(fieldId: Long, value: Double) =
        """"$fieldId":{"type":"numeric","value":$value}"""

    private suspend fun insertEntry(createdAt: Long, vararg values: String): Long =
        db.eventEntryDao().insert(
            EventEntryEntity(
                eventTypeId = eventId, createdAt = createdAt,
                fieldValuesJson = values.joinToString(",", "{", "}")
            )
        )

    private suspend fun setFormula(specJson: String?) {
        val field = db.eventFieldDao().getById(computedId)!!
        db.eventFieldDao().update(field.copy(computedSpecJson = specJson))
    }

    /** The computed values of [rows], with null for an entry that has none. */
    private fun computedValues(rows: List<EntryRow>): List<Double?> =
        rows.map { (it.fieldValues[computedId] as FieldValue.Numeric?)?.value }

    /** Every path that reads entries to show them, newest entry first. */
    private suspend fun displayReads(): Map<String, List<EntryRow>> = mapOf(
        "event detail" to repo.observeEntriesForEventType(eventId).first(),
        "timeline" to repo.observeActiveEntryRows().first(),
        "export" to repo.getAllEntriesForEventType(eventId).reversed(),
        "widget, all" to repo.getRecentEntries(10),
        "widget, event" to repo.getRecentEntriesByEventType(eventId, 10),
        "widget, tag" to repo.getRecentEntriesByCategory("Fitness", 10)
    )

    @Test
    fun everyDisplayRead_hasTheComputedValues() = runBlocking {
        displayReads().forEach { (path, rows) ->
            assertEquals(path, listOf(40.0, 20.0), computedValues(rows))
            assertEquals(path, FieldValue.Numeric(20.0), rows[0].fieldValues[inputId])
        }
    }

    /** P-05. The older entry still has its number, from before the field was a Yes/No field. */
    @Test
    fun aYesNoInput_countsAsOneOrZeroOnEveryRead() = runBlocking {
        db.eventFieldDao().update(db.eventFieldDao().getById(inputId)!!.copy(type = "BOOLEAN"))
        db.eventEntryDao().deleteById(repo.getRecentEntries(1).single().id)
        insertEntry(createdAt = 2, """"$inputId":{"type":"boolean","value":false}""")
        insertEntry(createdAt = 3, """"$inputId":{"type":"boolean","value":true}""")
        displayReads().forEach { (path, rows) ->
            assertEquals(path, listOf(2.0, 0.0, null), computedValues(rows))
        }
    }

    @Test
    fun aBrokenFormula_givesNoValuesOnAnyRead() = runBlocking {
        val broken = listOf("not json", spec("{$inputId} +"), spec("[Input]"), spec("{$computedId}"))
        for (specJson in broken) {
            setFormula(specJson)
            displayReads().forEach { (path, rows) ->
                assertEquals("$path: $specJson", listOf(null, null), computedValues(rows))
            }
        }
    }

    @Test
    fun getEntry_hasStoredValuesOnly() = runBlocking {
        val id = insertEntry(createdAt = 3, numeric(inputId, 30.0))
        assertEquals(mapOf(inputId to FieldValue.Numeric(30.0)), repo.getEntry(id)!!.fieldValues)
    }

    @Test
    fun saveEntry_neverStoresAComputedValue() = runBlocking {
        val shown = repo.getRecentEntries(1).single()
        assertEquals(setOf(inputId, computedId), shown.fieldValues.keys)

        val newId = repo.saveEntry(shown.copy(id = 0))
        repo.saveEntry(shown)

        for (id in listOf(newId, shown.id)) {
            assertEquals(
                "{${numeric(inputId, 20.0)}}",
                db.eventEntryDao().getById(id)!!.fieldValuesJson
            )
        }
    }

    @Test
    fun aFormulaEdit_reEmitsEventDetail() = assertFormulaEditReEmits(
        repo.observeEntriesForEventType(eventId)
    )

    @Test
    fun aFormulaEdit_reEmitsTheTimeline() = assertFormulaEditReEmits(repo.observeActiveEntryRows())

    private fun assertFormulaEditReEmits(flow: Flow<List<EntryRow>>) = runBlocking {
        val emissions = Channel<List<EntryRow>>(Channel.UNLIMITED)
        val collector = launch(Dispatchers.IO) { flow.collect { emissions.send(it) } }
        try {
            assertEquals(listOf(40.0, 20.0), computedValues(withTimeout(TIMEOUT_MS) { emissions.receive() }))
            setFormula(spec("{$inputId} * 3"))
            assertEquals(listOf(60.0, 30.0), computedValues(withTimeout(TIMEOUT_MS) { emissions.receive() }))
            setFormula(null)
            // No longer computed: what is stored under its id is an ordinary value again.
            assertEquals(listOf(99.0, null), computedValues(withTimeout(TIMEOUT_MS) { emissions.receive() }))
        } finally {
            collector.cancel()
        }
    }

    private companion object {
        /** Generous: these wait on real device I/O, not on a scheduler we control. */
        const val TIMEOUT_MS = 5_000L
    }
}

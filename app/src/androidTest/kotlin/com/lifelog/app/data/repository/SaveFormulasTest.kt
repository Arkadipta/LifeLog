package com.lifelog.app.data.repository

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.lifelog.app.data.db.LifeLogDatabase
import com.lifelog.app.data.db.entity.EventFieldEntity
import com.lifelog.app.domain.compute.ComputedSpec
import com.lifelog.app.domain.compute.ComputedSpecCodec
import com.lifelog.app.domain.model.EventEntry
import com.lifelog.app.domain.model.EventField
import com.lifelog.app.domain.model.EventType
import com.lifelog.app.domain.model.FieldType
import com.lifelog.app.domain.model.FieldValue
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor

/**
 * CF-05: a formula can use a field that is created in the same save. Until then the field has
 * a temporary, negative id; what is stored has the id it was given.
 */
@RunWith(AndroidJUnit4::class)
class SaveFormulasTest {

    private lateinit var db: LifeLogDatabase
    private lateinit var repo: EventRepository

    private val queryLog = CopyOnWriteArrayList<String>()

    @Before
    fun openDb() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            LifeLogDatabase::class.java
        )
            .setQueryCallback({ sql, _ -> queryLog += sql }, Executor { it.run() })
            .build()
        repo = EventRepository(db, db.eventTypeDao(), db.eventFieldDao(), db.eventEntryDao())
    }

    @After
    fun closeDb() {
        db.close()
    }

    private fun number(id: Long, name: String) = EventField(id = id, name = name, type = FieldType.NUMERIC)

    private fun formula(id: Long, name: String, source: String, decimals: Int? = null) =
        number(id, name).copy(computedSpecJson = ComputedSpecCodec.encode(ComputedSpec(1, source, decimals)))

    private suspend fun save(vararg fields: EventField, id: Long = 0L): Long =
        repo.saveEventType(EventType(id = id, name = "Body", fields = fields.toList()))

    private suspend fun stored(eventId: Long): Map<String, EventFieldEntity> =
        db.eventFieldDao().getByEventType(eventId).associateBy { it.name }

    private fun spec(source: String) = """{"version":1,"source":"$source"}"""

    private fun fieldUpdates() = queryLog.filter { it.startsWith("UPDATE") && it.contains("event_fields") }

    /** What an entry with the value 10 in the field [inputId] shows for the field [computedId]. */
    private suspend fun evaluated(eventId: Long, inputId: Long, computedId: Long): FieldValue? {
        repo.saveEntry(EventEntry(eventTypeId = eventId, fieldValues = mapOf(inputId to FieldValue.Numeric(10.0))))
        return repo.getAllEntriesForEventType(eventId).single().fieldValues[computedId]
    }

    @Test
    fun newFormula_usingNewField() = runBlocking {
        // The formula comes first, so that it is inserted before the id it needs is known.
        val eventId = save(formula(-2, "Double", "{-1} * 2", decimals = 3), number(-1, "Input"))

        val fields = stored(eventId)
        assertEquals(listOf("Double", "Input"), fields.keys.toList())
        assertTrue(fields.values.all { it.id > 0 })
        val input = fields.getValue("Input")
        val double = fields.getValue("Double")
        assertEquals("""{"version":1,"source":"{${input.id}} * 2","decimals":3}""", double.computedSpecJson)
        assertEquals(1, fieldUpdates().size)
        assertEquals(FieldValue.Numeric(20.0), evaluated(eventId, input.id, double.id))
    }

    @Test
    fun newFormula_usingNewFormula() = runBlocking {
        val eventId = save(
            number(-1, "Input"), formula(-2, "Outer", "{-3} + {-1}"), formula(-3, "Inner", "{-1} * 2")
        )

        val fields = stored(eventId)
        val input = fields.getValue("Input").id
        val inner = fields.getValue("Inner").id
        val outer = fields.getValue("Outer")
        assertEquals(spec("{$inner} + {$input}"), outer.computedSpecJson)
        assertEquals(spec("{$input} * 2"), fields.getValue("Inner").computedSpecJson)
        assertEquals(FieldValue.Numeric(30.0), evaluated(eventId, input, outer.id))
    }

    @Test
    fun existingFormula_editedToUseNewField() = runBlocking {
        val eventId = save(number(0, "Old input"), formula(0, "Result", "1"))
        val before = stored(eventId)
        val oldInput = before.getValue("Old input").id
        val result = before.getValue("Result").id

        save(
            number(oldInput, "Old input"), formula(result, "Result", "coalesce({$oldInput}, 1) * {-1}"),
            number(-1, "New input"), id = eventId
        )

        val after = stored(eventId)
        val newInput = after.getValue("New input").id
        assertEquals(before.getValue("Old input"), after.getValue("Old input"))
        assertEquals(result, after.getValue("Result").id)
        assertEquals(spec("coalesce({$oldInput}, 1) * {$newInput}"), after.getValue("Result").computedSpecJson)
        assertEquals(FieldValue.Numeric(10.0), evaluated(eventId, newInput, result))
    }

    @Test
    fun noTemporaryIds_noExtraWrite() = runBlocking {
        val eventId = save(number(0, "Input"), number(0, "Other"))
        val input = stored(eventId).getValue("Input").id
        save(number(input, "Input"), formula(0, "Double", "{$input} * 2"), id = eventId)

        assertEquals(emptyList<String>(), fieldUpdates())
        assertEquals(spec("{$input} * 2"), stored(eventId).getValue("Double").computedSpecJson)
    }

    /** Only what has to change is rewritten: these would not come back the same from a decoder. */
    @Test
    fun otherFormulas_passThroughUntouched() = runBlocking {
        val newer = """{"version":99,"source":"future({-1})"}"""
        val unrelated = """{ "source": "2 * 3", "extra": [1], "version": 1 }"""

        val eventId = save(
            number(-1, "Input"),
            number(-2, "Newer").copy(computedSpecJson = newer),
            number(-3, "Unrelated").copy(computedSpecJson = unrelated)
        )

        val fields = stored(eventId)
        assertEquals(newer, fields.getValue("Newer").computedSpecJson)
        assertEquals(unrelated, fields.getValue("Unrelated").computedSpecJson)
        assertEquals(emptyList<String>(), fieldUpdates())
    }
}

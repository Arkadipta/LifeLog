package com.lifelog.app.data.db

import android.content.Context
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Runs [ALL_MIGRATIONS] over a real version-1 database and has Room validate the result.
 *
 * Every schema change adds a method here that seeds the previous version with data and
 * asserts that data after migrating (see the rules in Migrations.kt).
 */
@RunWith(AndroidJUnit4::class)
class MigrationTest {

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        LifeLogDatabase::class.java
    )

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    @After
    fun deleteTestDatabase() {
        context.deleteDatabase(DB)
    }

    @Test
    fun baseline_opensAndValidates() {
        helper.createDatabase(DB, 1).use { seedV1(it) }

        migrateToCurrent().use { assertSeededRowCounts(it) }
    }

    @Test
    fun migration1To2_addsArchivedAtAsNull_andChangesNothingElse() {
        val before = helper.createDatabase(DB, 1).use { db ->
            seedV1(db)
            db.dumpSeededTables()
        }

        val after = helper.runMigrationsAndValidate(DB, 2, true, *ALL_MIGRATIONS)
            .use { it.dumpSeededTables() }

        val expected = before + (
            "event_types" to before.getValue("event_types").map { it + ("archivedAt" to null) }
        )
        assertEquals(expected, after)
    }

    @Test
    fun migration2To3_addsComputedSpecAsNull_andChangesNothingElse() {
        val before = helper.createDatabase(DB, 2).use { db ->
            seedV1(db)
            db.execSQL("UPDATE event_types SET archivedAt = 4000 WHERE id = 1")
            db.dumpSeededTables()
        }

        helper.runMigrationsAndValidate(DB, 3, true, *ALL_MIGRATIONS).use { db ->
            val expected = before + (
                "event_fields" to before.getValue("event_fields").map { it + ("computedSpecJson" to null) }
            )
            assertEquals(expected, db.dumpSeededTables())

            val spec = """{"version":1,"source":"{1} * 2"}"""
            db.execSQL(
                "INSERT INTO event_fields (id, eventTypeId, name, type, optionsJson, unit, isRequired, sortOrder, computedSpecJson) " +
                    "VALUES (3, 1, 'Double', 'NUMERIC', '[]', 'km', 0, 2, ?)",
                arrayOf(spec)
            )
            assertEquals(
                listOf(null, null, spec),
                db.dumpSeededTables().getValue("event_fields").map { it["computedSpecJson"] }
            )
        }
    }

    @Test
    fun migration3To4_addsEmptyCalendarTables_andChangesNothingElse() {
        val before = helper.createDatabase(DB, 3).use { db ->
            seedV1(db)
            db.execSQL("UPDATE event_types SET archivedAt = 4000 WHERE id = 1")
            db.execSQL("UPDATE event_fields SET computedSpecJson = '{\"version\":1}' WHERE id = 1")
            db.dumpSeededTables()
        }

        helper.runMigrationsAndValidate(DB, 4, true, *ALL_MIGRATIONS).use { db ->
            assertEquals(before, db.dumpSeededTables())
            for (table in listOf("calendar_sync_configs", "calendar_links")) {
                val rows = db.query("SELECT COUNT(*) FROM `$table`").use { c -> c.moveToFirst(); c.getInt(0) }
                assertEquals(table, 0, rows)
            }
        }
    }

    @Test
    fun registryIsContiguous() {
        assertEquals(
            (1 until LifeLogDatabase.SCHEMA_VERSION).map { it to it + 1 },
            ALL_MIGRATIONS.map { it.startVersion to it.endVersion }
        )
    }

    /**
     * The helper validates against the exported schema JSON. Opening the same file as the app
     * does compares the hash it recorded with the one compiled from the entities, so this
     * fails if the committed JSON and the entities describe different schemas.
     */
    @Test
    fun opensThroughTheRealBuilder() {
        helper.createDatabase(DB, 1).use { seedV1(it) }
        migrateToCurrent().close()

        val db = Room.databaseBuilder(context, LifeLogDatabase::class.java, DB)
            .addMigrations(*ALL_MIGRATIONS)
            .build()
        try {
            assertSeededRowCounts(db.openHelper.writableDatabase)
        } finally {
            db.close()
        }
    }

    @Test
    fun knownHashesMatchExportedSchemas() {
        val exported = (1..LifeLogDatabase.SCHEMA_VERSION).associateWith { version ->
            val json = InstrumentationRegistry.getInstrumentation().context.assets
                .open("${LifeLogDatabase::class.java.name}/$version.json")
                .bufferedReader().use { it.readText() }
            JSONObject(json).getJSONObject("database").getString("identityHash")
        }
        assertEquals(exported, KNOWN_SCHEMA_HASHES)
    }

    private fun migrateToCurrent(): SupportSQLiteDatabase =
        helper.runMigrationsAndValidate(DB, LifeLogDatabase.SCHEMA_VERSION, true, *ALL_MIGRATIONS)

    /** Every row of every table, by column name. */
    private fun SupportSQLiteDatabase.dumpSeededTables(): Map<String, List<Map<String, String?>>> =
        SEEDED_V1_ROWS.mapValues { (table, _) ->
            query("SELECT * FROM `$table` ORDER BY id").use { c ->
                buildList {
                    while (c.moveToNext()) {
                        add((0 until c.columnCount).associate { c.getColumnName(it) to c.getString(it) })
                    }
                }
            }
        }

    private fun assertSeededRowCounts(db: SupportSQLiteDatabase) {
        val counts = SEEDED_V1_ROWS.mapValues { (table, _) ->
            db.query("SELECT COUNT(*) FROM `$table`").use { c -> c.moveToFirst(); c.getInt(0) }
        }
        assertEquals(SEEDED_V1_ROWS, counts)
    }

    private companion object {
        const val DB = "migration-test.db"
    }
}

/** What [seedV1] inserts, by table. */
internal val SEEDED_V1_ROWS = mapOf(
    "event_types" to 1,
    "event_fields" to 2,
    "event_entries" to 3,
    "reminders" to 1,
    "chart_configs" to 1
)

/**
 * One of everything, as version 1 stored it. Raw SQL on purpose: the entities describe the
 * current schema, and this must keep describing version 1.
 */
internal fun seedV1(db: SupportSQLiteDatabase) {
    db.execSQL(
        "INSERT INTO event_types (id, name, description, category, colorArgb, iconName, createdAt, updatedAt) " +
            "VALUES (1, 'Run', 'Morning run', 'Health', -16738680, 'DirectionsRun', 1000, 1000)"
    )
    db.execSQL(
        "INSERT INTO event_fields (id, eventTypeId, name, type, optionsJson, unit, isRequired, sortOrder) " +
            "VALUES (1, 1, 'Distance', 'NUMERIC', '[]', 'km', 1, 0), " +
            "(2, 1, 'Effort', 'CHOICE', '[\"Easy\",\"Hard\"]', '', 0, 1)"
    )
    listOf("5.2" to "Easy", "10.0" to "Hard", "7.5" to "Easy").forEachIndexed { i, (km, effort) ->
        val at = 2000L + i
        db.execSQL(
            "INSERT INTO event_entries (eventTypeId, fieldValuesJson, note, createdAt, updatedAt) " +
                "VALUES (1, ?, 'note $i', $at, $at)",
            arrayOf(
                """{"1":{"type":"numeric","value":$km},"2":{"type":"choice","value":"$effort"}}"""
            )
        )
    }
    db.execSQL(
        "INSERT INTO reminders (id, eventTypeId, title, message, deliveryType, recurrenceType, " +
            "recurrenceRuleJson, snoozeMinutes, nextTriggerAt, isActive) " +
            "VALUES (1, 1, 'Go for a run', '', 'NOTIFICATION', 'DAILY', '', 10, 3000, 1)"
    )
    db.execSQL(
        "INSERT INTO chart_configs (id, eventTypeId, configJson, sortOrder, createdAt) " +
            "VALUES ('chart-1', 1, ?, 0, 1000)",
        arrayOf(
            """{"id":"chart-1","eventTypeId":1,"title":"Distance","type":"LINE","numericFieldIds":[1],"createdAt":1000}"""
        )
    )
}

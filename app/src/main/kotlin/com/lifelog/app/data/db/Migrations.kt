package com.lifelog.app.data.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/*
 * The schema history since the 1.0 baseline. Rules for every change to it:
 *
 *  - One hand-written Migration(n, n + 1) per version step. Never an auto-migration, never
 *    a destructive one: there is no fallback, so a missing step is a crash on launch.
 *  - `ALTER TABLE … ADD COLUMN` for a nullable column carries no DEFAULT clause, so that the
 *    migrated table matches the one Room generates for the entity.
 *  - Bump @Database(version) and LifeLogDatabase.SCHEMA_VERSION together, and commit the
 *    exported app/schemas/…/<n+1>.json.
 *  - Add the new version's identity hash to KNOWN_SCHEMA_HASHES, copied from
 *    `database.identityHash` in that JSON. Until it is there, restore refuses backups made
 *    at the new version.
 *  - Add a test method to MigrationTest that seeds the previous version with data and
 *    asserts the data after migrating.
 *  - A migration is frozen once a build containing it has opened a real database (the
 *    owner's phone counts). A mistake found afterwards is fixed by a further version step,
 *    never by editing the migration: a device already at that version would be left with a
 *    shape no later build expects.
 */

/** Archiving: `event_types.archivedAt`, null for every existing event. */
private val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE event_types ADD COLUMN archivedAt INTEGER")
    }
}

/** Computed fields: `event_fields.computedSpecJson`, null for every existing field. */
private val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE event_fields ADD COLUMN computedSpecJson TEXT")
    }
}

/** Calendar sync: `calendar_sync_configs` and `calendar_links`, both empty. Copied from 4.json. */
private val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `calendar_sync_configs` (" +
                "`eventTypeId` INTEGER NOT NULL, `enabled` INTEGER NOT NULL, " +
                "`calendarId` INTEGER NOT NULL, `accountName` TEXT NOT NULL, " +
                "`accountType` TEXT NOT NULL, `calendarName` TEXT NOT NULL, " +
                "`titleFieldId` INTEGER, `durationMinutes` INTEGER NOT NULL, " +
                "`installId` TEXT NOT NULL, PRIMARY KEY(`eventTypeId`), " +
                "FOREIGN KEY(`eventTypeId`) REFERENCES `event_types`(`id`) " +
                "ON UPDATE NO ACTION ON DELETE CASCADE )"
        )
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `calendar_links` (" +
                "`entryId` INTEGER NOT NULL, `eventTypeId` INTEGER NOT NULL, " +
                "`calEventId` INTEGER, `calCalendarId` INTEGER, `state` TEXT NOT NULL, " +
                "`revision` INTEGER NOT NULL, PRIMARY KEY(`entryId`))"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_calendar_links_eventTypeId` ON `calendar_links` (`eventTypeId`)"
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_calendar_links_state` ON `calendar_links` (`state`)"
        )
    }
}

/** Every schema step since the 1.0 baseline, in order. See the rules above. */
val ALL_MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)

/**
 * Room's identity hash for every schema version this app has shipped, by version.
 *
 * The version number alone does not identify a schema: pre-1.0 builds used 2, 3 and 4 before
 * the 1.0 reset restarted numbering at 1. [com.lifelog.app.export.SqliteRestore] accepts a
 * backup only when both match.
 */
val KNOWN_SCHEMA_HASHES: Map<Int, String> = mapOf(
    1 to "2a727314c2739a8a814b461b6f56aebb",
    2 to "598dcec27d0ae7777df983254bcb37a7",
    3 to "37f59dcd66d6ee52098ffdd14ce160f1",
    4 to "d40169b6b5389184182da470f4ac0375"
)

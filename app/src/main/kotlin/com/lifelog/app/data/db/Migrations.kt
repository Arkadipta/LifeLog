package com.lifelog.app.data.db

import androidx.room.migration.Migration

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

/** Every schema step since the 1.0 baseline, in order. See the rules above. */
val ALL_MIGRATIONS: Array<Migration> = arrayOf()

/**
 * Room's identity hash for every schema version this app has shipped, by version.
 *
 * The version number alone does not identify a schema: pre-1.0 builds used 2, 3 and 4 before
 * the 1.0 reset restarted numbering at 1. [com.lifelog.app.export.SqliteRestore] accepts a
 * backup only when both match.
 */
val KNOWN_SCHEMA_HASHES: Map<Int, String> = mapOf(
    1 to "2a727314c2739a8a814b461b6f56aebb"
)

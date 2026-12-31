package com.lifelog.app.export

import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.util.Log
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.lifelog.app.data.db.ALL_MIGRATIONS
import com.lifelog.app.data.db.KNOWN_SCHEMA_HASHES
import com.lifelog.app.data.db.LifeLogDatabase
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.DataInputStream
import java.io.File
import java.io.IOException

/**
 * Full-database restore from a previously exported SQLite file.
 *
 * Room keeps an open handle on its database file, so the contents cannot be
 * hot-swapped while the app is running. The restore therefore happens in two
 * phases:
 *
 *  1. **Stage** (app running): the picked file is validated and, only if valid,
 *     copied to [STAGED_DB_NAME] in internal storage. The live database is left
 *     completely untouched. See [ImportEngine.restoreFromSqlite].
 *  2. **Apply** (next process start): [applyStagedRestoreIfPresent] first opens
 *     the staged copy through Room, which migrates it to the current schema and
 *     validates the result, and only then swaps it over the live database
 *     *before* the app opens that. [DatabaseSwap] keeps the previous database
 *     until the swap is complete, so a failed one never destroys existing data.
 *
 * The two-phase design is what guarantees the "current database must remain
 * untouched if any validation or restore step fails" requirement.
 */
object SqliteRestore {

    private const val TAG = "SqliteRestore"

    /** Schema versions we can restore: anything this app can open and migrate. */
    private const val CURRENT_SCHEMA_VERSION = LifeLogDatabase.SCHEMA_VERSION

    private const val STAGED_DB_NAME = "restore_staged.db"

    // Not the "restore_rollback.db" of 1.0: that build could leave a truncated copy there,
    // and a file under this name is trusted to be the whole previous database.
    private const val PREVIOUS_DB_NAME = "restore_previous.db"
    private const val OUTCOME_FILE_NAME = "restore_outcome.json"

    private const val PREVIOUS_DATA_KEPT =
        "The restore could not be completed. Your previous data was kept."

    /** ASCII prefix that opens the 16-byte header of every SQLite 3 file. */
    private val SQLITE_MAGIC = "SQLite format 3".toByteArray(Charsets.US_ASCII)

    /** Tables that must exist for the file to be a usable LifeLog backup. */
    private val REQUIRED_TABLES = listOf(
        "event_types", "event_fields", "event_entries", "reminders", "chart_configs"
    )

    private val json = Json { ignoreUnknownKeys = true }

    // ── Public types ────────────────────────────────────────────────────────────

    @Serializable
    data class EntityCounts(
        val eventTypes: Int = 0,
        val eventFields: Int = 0,
        val eventEntries: Int = 0,
        val reminders: Int = 0,
        val chartConfigs: Int = 0
    )

    sealed interface Validation {
        data class Valid(val counts: EntityCounts) : Validation
        data class Invalid(val reason: String) : Validation
    }

    /** Result of a restore, persisted across the app restart so it can be shown. */
    @Serializable
    data class Outcome(
        val success: Boolean,
        val counts: EntityCounts = EntityCounts(),
        val error: String? = null
    ) {
        companion object {
            fun success(counts: EntityCounts) = Outcome(success = true, counts = counts)
            fun failure(message: String) = Outcome(success = false, error = message)
        }
    }

    fun stagedFile(context: Context): File = File(context.filesDir, STAGED_DB_NAME)

    // ── Validation ────────────────────────────────────────────────────────────

    /**
     * Validate [file] as a restorable LifeLog SQLite database without modifying
     * anything. Checks, in order: SQLite signature, openability, integrity
     * (corruption), schema version and identity hash, and required-table presence.
     */
    fun validate(file: File): Validation {
        if (!file.exists() || file.length() == 0L) {
            return Validation.Invalid("The selected file is empty or could not be read.")
        }

        // Cheap signature check before handing the file to SQLite.
        val signatureOk = runCatching {
            DataInputStream(file.inputStream()).use { input ->
                val header = ByteArray(SQLITE_MAGIC.size)
                input.readFully(header)
                header.contentEquals(SQLITE_MAGIC)
            }
        }.getOrDefault(false)
        if (!signatureOk) {
            return Validation.Invalid("This file is not a valid SQLite database.")
        }

        var db: SQLiteDatabase? = null
        try {
            db = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY)

            // Corruption check.
            val integrity = db.rawQuery("PRAGMA integrity_check", null).use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
            if (!"ok".equals(integrity, ignoreCase = true)) {
                return Validation.Invalid("The database file is corrupted and cannot be restored.")
            }

            // Schema-version compatibility. Room stores its version in user_version.
            when (val version = db.version) {
                // The number alone doesn't identify a schema: the 1.0 reset restarted
                // numbering at 1, so pre-1.0 backups carry numbers that later releases
                // reuse. The hash Room wrote into the file says which schema it really is.
                // Older known versions are fine: the apply step migrates them.
                in 1..CURRENT_SCHEMA_VERSION -> {
                    val hash = db.roomIdentityHash()
                    if (hash == null || hash != KNOWN_SCHEMA_HASHES[version]) {
                        return unknownSchema(version)
                    }
                }
                in Int.MIN_VALUE..0 -> return Validation.Invalid(
                    "This file was not created by LifeLog (unrecognized schema)."
                )
                else -> return unknownSchema(version)
            }

            // Required tables.
            val tables = db.rawQuery(
                "SELECT name FROM sqlite_master WHERE type='table'", null
            ).use { c ->
                buildSet { while (c.moveToNext()) add(c.getString(0)) }
            }
            val missing = REQUIRED_TABLES.filterNot { it in tables }
            if (missing.isNotEmpty()) {
                return Validation.Invalid(
                    "The backup is missing required tables: ${missing.joinToString()}."
                )
            }

            val counts = EntityCounts(
                eventTypes = db.count("event_types"),
                eventFields = db.count("event_fields"),
                eventEntries = db.count("event_entries"),
                reminders = db.count("reminders"),
                chartConfigs = db.count("chart_configs")
            )
            return Validation.Valid(counts)
        } catch (e: SQLiteException) {
            return Validation.Invalid("This file is not a readable SQLite database.")
        } catch (e: Exception) {
            return Validation.Invalid("Could not validate the database: ${e.message}")
        } finally {
            runCatching { db?.close() }
        }
    }

    /**
     * A version above ours, or one of ours with a foreign hash. Either way the file may
     * come from a newer release or from a pre-1.0 build, and nothing in it says which, so
     * the message must claim neither.
     */
    private fun unknownSchema(version: Int) = Validation.Invalid(
        "This backup uses a database format (schema v$version) that this " +
            "version of LifeLog can't read. If it came from a newer version " +
            "of the app, update LifeLog and try again; backups from pre-1.0 " +
            "builds can no longer be restored."
    )

    /** The schema hash Room recorded in this file, or null if Room did not create it. */
    private fun SQLiteDatabase.roomIdentityHash(): String? {
        val hasMasterTable = rawQuery(
            "SELECT 1 FROM sqlite_master WHERE type='table' AND name='room_master_table'", null
        ).use { it.moveToFirst() }
        if (!hasMasterTable) return null
        // 42 is the fixed id of Room's single master row.
        return rawQuery("SELECT identity_hash FROM room_master_table WHERE id = 42", null)
            .use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }

    private fun SQLiteDatabase.count(table: String): Int =
        rawQuery("SELECT COUNT(*) FROM `$table`", null).use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
        }

    // ── Apply (startup) ─────────────────────────────────────────────────────────

    /** True if a validated restore is waiting to be applied on next launch. */
    fun hasStagedRestore(context: Context): Boolean = stagedFile(context).exists()

    /**
     * If a staged restore exists, swap it over the live database. Must be called
     * from [com.lifelog.app.LifeLogApp.onCreate] before Room opens the database.
     *
     * The staged file must first open through Room; if it does not, it is discarded
     * and the live database is not touched. The swap itself is undone if it fails, and
     * if the process died during one, this puts the live database back before trying
     * again — so an interrupted or failing restore never leaves the app without its data.
     *
     * @return true if a restore was applied successfully (so callers can re-arm
     *   alarms / refresh derived state for the freshly restored data).
     */
    fun applyStagedRestoreIfPresent(context: Context): Boolean {
        val staged = stagedFile(context)
        val swap = DatabaseSwap(
            live = context.getDatabasePath(LifeLogDatabase.DATABASE_NAME),
            staged = staged,
            previous = File(context.filesDir, PREVIOUS_DB_NAME)
        )

        // First finish or undo a swap that an earlier process did not live to complete.
        if (!swap.trySettle()) return false
        if (!staged.exists()) return false

        // Re-validate immediately before the destructive swap.
        val counts = when (val validation = validate(staged)) {
            is Validation.Invalid -> {
                Log.w(TAG, "Discarding staged restore: ${validation.reason}")
                writeOutcome(context, Outcome.failure("The staged backup was invalid and was discarded."))
                staged.deleteWithSidecars()
                return false
            }
            is Validation.Valid -> validation.counts
        }

        // Prove this build can open the file while the live database is still in place.
        try {
            openThroughRoom(context, staged)
        } catch (e: Exception) {
            Log.e(TAG, "Discarding staged restore: Room could not open it.", e)
            staged.deleteWithSidecars()
            writeOutcome(context, Outcome.failure(PREVIOUS_DATA_KEPT))
            return false
        }

        try {
            swap.replaceLive()
        } catch (e: Exception) {
            Log.e(TAG, "Restore failed; putting the previous database back.", e)
            // If even that fails, leave every file where it is: the staged file is what tells
            // the next launch that the previous database still has to be put back.
            if (!swap.trySettle()) return false
            staged.deleteWithSidecars()
            writeOutcome(context, Outcome.failure(PREVIOUS_DATA_KEPT))
            return false
        }
        swap.trySettle()
        writeOutcome(context, Outcome.success(counts))
        Log.i(TAG, "Database restore applied.")
        return true
    }

    private fun DatabaseSwap.trySettle(): Boolean =
        runCatching { settle() }
            .onFailure { Log.e(TAG, "Could not put the previous database back.", it) }
            .isSuccess

    /**
     * Open [file] the way the app will open the live database, leaving it migrated to the
     * current schema, validated against the entities, and complete without its WAL (so a
     * copy of the single file carries everything). Throws if any of that fails.
     *
     * [file] must be a disposable copy that has passed [validate]: this modifies it, and on
     * some failures the SQLite support library deletes it.
     */
    internal fun openThroughRoom(context: Context, file: File) {
        // Room compares the real tables with the entities only after a migration or when its
        // master table is absent; a matching hash is otherwise taken on trust. The hash has
        // done its job in validate(), so drop the table to force the comparison. Room writes
        // it back once the schema checks out.
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use {
            it.execSQL("DROP TABLE IF EXISTS room_master_table")
        }

        val probe = Room.databaseBuilder(context, LifeLogDatabase::class.java, file.absolutePath)
            .addMigrations(*ALL_MIGRATIONS)
            .addCallback(object : RoomDatabase.Callback() {
                // On corruption, or an SQLiteException while opening (a full disk, say), the
                // support library deletes the file and reports success on a new, empty
                // database. A backup is never at version 0, so being asked to create one
                // means exactly that, and an empty file must not reach the swap.
                override fun onCreate(db: SupportSQLiteDatabase) =
                    throw IOException("The staged database was lost while opening it")
            })
            .build()
        try {
            probe.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use { c ->
                // Reports failure in its `busy` column instead of throwing.
                if (!c.moveToFirst() || c.getInt(0) != 0) {
                    throw IOException("Could not flush the migrated database into its main file")
                }
            }
        } finally {
            probe.close()
        }
    }

    // ── Outcome persistence (survives the restart) ────────────────────────────────

    fun writeOutcome(context: Context, outcome: Outcome) {
        runCatching {
            File(context.filesDir, OUTCOME_FILE_NAME)
                .writeText(json.encodeToString(Outcome.serializer(), outcome))
        }.onFailure { Log.w(TAG, "Could not persist restore outcome", it) }
    }

    /** Read and delete the pending restore outcome, if any. */
    fun consumeOutcome(context: Context): Outcome? {
        val file = File(context.filesDir, OUTCOME_FILE_NAME)
        if (!file.exists()) return null
        val outcome = runCatching {
            json.decodeFromString(Outcome.serializer(), file.readText())
        }.getOrNull()
        file.delete()
        return outcome
    }

    // ── Restart ───────────────────────────────────────────────────────────────

    /**
     * Relaunch the app from scratch so the freshly restored database is opened by
     * a brand-new process — every repository, view model and cache is rebuilt.
     */
    fun triggerRestart(context: Context) {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
        if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            context.startActivity(launch)
        }
        Runtime.getRuntime().exit(0)
    }
}

/**
 * Delete this SQLite file together with its sidecars. Validation opens files
 * read-only, which can still spawn -wal/-shm next to them, so plain delete()
 * would leak those siblings.
 */
internal fun File.deleteWithSidecars() {
    delete()
    deleteSqliteSidecars()
}

/**
 * Delete this file's SQLite sidecars (-wal/-shm/-journal), if present — without
 * touching the file itself. [SqliteRestore.validate] opens files read-only,
 * which can still spawn -wal/-shm next to them.
 */
internal fun File.deleteSqliteSidecars() {
    File("$path-wal").delete()
    File("$path-shm").delete()
    File("$path-journal").delete()
}

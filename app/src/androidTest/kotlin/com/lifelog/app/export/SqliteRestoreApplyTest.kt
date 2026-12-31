package com.lifelog.app.export

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.lifelog.app.data.db.ALL_MIGRATIONS
import com.lifelog.app.data.db.LifeLogDatabase
import com.lifelog.app.data.db.SEEDED_V1_ROWS
import com.lifelog.app.data.db.seedV1
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException

/**
 * Pins [SqliteRestore.applyStagedRestoreIfPresent]: a staged file replaces the live database
 * only once Room has opened it. Runs against a sandboxed [Context], so the app's own
 * database and files are never involved.
 */
@RunWith(AndroidJUnit4::class)
class SqliteRestoreApplyTest {

    private class SandboxContext(base: Context, private val root: File) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = File(root, "files").apply { mkdirs() }
        override fun getCacheDir(): File = File(root, "cache").apply { mkdirs() }

        // Absolute paths pass through, as in the framework's own implementation.
        override fun getDatabasePath(name: String): File =
            if (name.startsWith("/")) File(name) else File(root, "databases/$name")
    }

    @get:Rule
    val migrationHelper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        LifeLogDatabase::class.java
    )

    private val realContext: Context = ApplicationProvider.getApplicationContext()
    private val root = File(realContext.cacheDir, "restore-apply-test")
    private lateinit var context: Context

    private val live get() = context.getDatabasePath(LifeLogDatabase.DATABASE_NAME)
    private val staged get() = SqliteRestore.stagedFile(context)

    @Before
    fun setUp() {
        root.deleteRecursively()
        context = SandboxContext(realContext, root)
        // The live database: one event, no entries.
        createDatabase(live) { it.execSQL(INSERT_LIVE_EVENT) }
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
        realContext.deleteDatabase(OLD_BACKUP)
    }

    @Test
    fun validStagedFile_replacesTheLiveDatabase() {
        stageSeededBackup()

        assertTrue(SqliteRestore.applyStagedRestoreIfPresent(context))

        openRaw(live) { db ->
            assertEquals(SEEDED_V1_ROWS, SEEDED_V1_ROWS.mapValues { (table, _) -> db.count(table) })
        }
        // What the app does next: Room opens the swapped-in file.
        withRoom(live) { }
        val outcome = SqliteRestore.consumeOutcome(context)!!
        assertTrue(outcome.success)
        assertEquals(3, outcome.counts.eventEntries)
        assertNoLeftovers()
    }

    /** A backup from before the first migration, opened by the current build. */
    @Test
    fun olderBackup_isMigratedBeforeItReplacesTheLiveDatabase() {
        migrationHelper.createDatabase(OLD_BACKUP, 1).use { seedV1(it) }
        val old = realContext.getDatabasePath(OLD_BACKUP)
        old.copyTo(staged)
        openRaw(staged) { assertEquals(1, it.version) }
        staged.deleteSqliteSidecars()

        assertTrue(SqliteRestore.applyStagedRestoreIfPresent(context))

        openRaw(live) { db ->
            assertEquals(LifeLogDatabase.SCHEMA_VERSION, db.version)
            assertEquals(SEEDED_V1_ROWS, SEEDED_V1_ROWS.mapValues { (table, _) -> db.count(table) })
            assertEquals(0, db.count("event_types WHERE archivedAt IS NOT NULL"))
        }
        assertTrue(SqliteRestore.consumeOutcome(context)!!.success)
        assertNoLeftovers()
    }

    @Test
    fun archivedEvent_isStillArchivedAfterARestore() {
        createDatabase(staged) {
            seedV1(it)
            it.execSQL("UPDATE event_types SET archivedAt = 4000 WHERE id = 1")
        }

        assertTrue(SqliteRestore.applyStagedRestoreIfPresent(context))

        openRaw(live) { assertEquals(1, it.count("event_types WHERE id = 1 AND archivedAt = 4000")) }
        assertEquals(1, SqliteRestore.consumeOutcome(context)!!.counts.eventTypes)
    }

    @Test
    fun fileRoomCannotOpen_isDiscardedWithTheLiveDatabaseUntouched() {
        stageSeededBackup()
        // Right version, right hash, all tables present — so it passes validate() — but one
        // table no longer has the shape the entities expect.
        openRaw(staged) { it.execSQL("ALTER TABLE event_entries ADD COLUMN stray TEXT") }
        assertTrue(SqliteRestore.validate(staged) is SqliteRestore.Validation.Valid)
        staged.deleteSqliteSidecars()
        val before = live.readBytes()

        assertFalse(SqliteRestore.applyStagedRestoreIfPresent(context))

        assertArrayEquals(before, live.readBytes())
        val outcome = SqliteRestore.consumeOutcome(context)!!
        assertFalse(outcome.success)
        assertTrue(outcome.error, "previous data was kept" in outcome.error!!)
        assertNoLeftovers()
    }

    /**
     * When the support library loses a file while opening it, it carries on with a new, empty
     * database. An empty file here stands in for one that was lost.
     */
    @Test
    fun databaseRecreatedWhileOpening_isAFailureNotAnEmptyRestore() {
        val lost = File(context.filesDir, "lost.db").apply { createNewFile() }
        assertThrows(Exception::class.java) { SqliteRestore.openThroughRoom(context, lost) }
    }

    /** The live database's latest change is still in its write-ahead log. */
    @Test
    fun failedSwap_keepsChangesThatAreOnlyInTheLog() {
        leaveAChangeInTheLiveLog()
        stageSeededBackup()

        val swap = swapThatStopsBeforeTheStagedFileMoves()
        assertThrows(IOException::class.java) { swap.replaceLive() }
        assertFalse(live.exists())
        swap.settle()

        openRaw(live) { assertEquals(2, it.count("event_types")) }
    }

    @Test
    fun swapInterruptedByProcessDeath_isCompletedOnTheNextStart() {
        leaveAChangeInTheLiveLog()
        stageSeededBackup()
        assertThrows(IOException::class.java) { swapThatStopsBeforeTheStagedFileMoves().replaceLive() }

        assertTrue(SqliteRestore.applyStagedRestoreIfPresent(context))

        openRaw(live) { assertEquals(3, it.count("event_entries")) }
        assertTrue(SqliteRestore.consumeOutcome(context)!!.success)
        assertNoLeftovers()
    }

    @Test
    fun swapInterruptedByProcessDeath_isUndoneIfTheStagedFileTurnsOutUnusable() {
        leaveAChangeInTheLiveLog()
        stageSeededBackup()
        assertThrows(IOException::class.java) { swapThatStopsBeforeTheStagedFileMoves().replaceLive() }
        staged.writeText("no longer a database")

        assertFalse(SqliteRestore.applyStagedRestoreIfPresent(context))

        openRaw(live) { assertEquals(2, it.count("event_types")) }
        assertFalse(SqliteRestore.consumeOutcome(context)!!.success)
        assertNoLeftovers()
    }

    @Test
    fun nothingStaged_doesNothing() {
        assertFalse(SqliteRestore.applyStagedRestoreIfPresent(context))
        assertEquals(null, SqliteRestore.consumeOutcome(context))
    }

    // ── Fixtures ──────────────────────────────────────────────────────────────

    /** Put a second event in the live database as a killed process leaves it: WAL not folded in. */
    private fun leaveAChangeInTheLiveLog() {
        val copy = File(root, "copy.db")
        withRoom(live) { db ->
            db.execSQL(INSERT_LIVE_EVENT.replace("99", "100"))
            live.copyTo(copy)
            File("$live-wal").copyTo(File("$copy-wal"))
        }
        live.deleteWithSidecars()
        copy.copyTo(live)
        File("$copy-wal").copyTo(File("$live-wal"))
        assertTrue(File("$live-wal").length() > 0)
    }

    private fun swapThatStopsBeforeTheStagedFileMoves() = DatabaseSwap(
        live = live,
        staged = staged,
        previous = File(context.filesDir, "restore_previous.db"),
        move = { from, to ->
            if (from == staged) throw IOException("stopped")
            if (!from.renameTo(to)) throw IOException("could not move $from")
        }
    )

    private fun stageSeededBackup() {
        createDatabase(staged) { seedV1(it) }
    }

    /** A database made by Room itself, closed with everything in the main file. */
    private fun createDatabase(
        file: File,
        fill: (SupportSQLiteDatabase) -> Unit
    ) = withRoom(file) { db ->
        fill(db)
        db.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
    }

    private fun withRoom(file: File, block: (SupportSQLiteDatabase) -> Unit) {
        val db = Room.databaseBuilder(context, LifeLogDatabase::class.java, file.absolutePath)
            .addMigrations(*ALL_MIGRATIONS)
            .build()
        try {
            block(db.openHelper.writableDatabase)
        } finally {
            db.close()
        }
    }

    private fun openRaw(file: File, block: (SQLiteDatabase) -> Unit) =
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use(block)

    /** [table] may carry a WHERE clause. */
    private fun SQLiteDatabase.count(table: String): Int =
        rawQuery("SELECT COUNT(*) FROM $table", null).use { c -> c.moveToFirst(); c.getInt(0) }

    private fun assertNoLeftovers() =
        assertEquals(emptyList<String>(), context.filesDir.list().orEmpty().toList())

    private companion object {
        const val OLD_BACKUP = "restore-apply-old-backup.db"
        const val INSERT_LIVE_EVENT =
            "INSERT INTO event_types (id, name, description, category, colorArgb, iconName, createdAt, updatedAt) " +
                "VALUES (99, 'Live', '', '', 0, 'Star', 1, 1)"
    }
}

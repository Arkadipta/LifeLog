package com.lifelog.app.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/**
 * Stops [DatabaseSwap] at every rename it makes and checks that the live database — main file
 * and log — is always either the complete old one or the complete new one afterwards.
 */
class DatabaseSwapTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val live get() = File(tmp.root, "databases/lifelog.db")
    private val staged get() = File(tmp.root, "files/staged.db")
    private val previous get() = File(tmp.root, "files/previous.db")

    private class Stopped : IOException("stopped")

    /** A swap that stops just before its rename number [stopAt] (0-based); null never stops. */
    private fun swap(stopAt: Int? = null): DatabaseSwap {
        var moves = 0
        return DatabaseSwap(live, staged, previous) { from, to ->
            if (moves++ == stopAt) throw Stopped()
            assertTrue("$from is missing", from.renameTo(to))
        }
    }

    private fun setUpFiles(log: String?) {
        tmp.root.listFiles().orEmpty().forEach { it.deleteRecursively() }
        live.parentFile!!.mkdirs()
        staged.parentFile!!.mkdirs()
        live.writeText("old")
        log?.let { File("$live$it").writeText("old log") }
        File("$live-shm").writeText("old index")
        staged.writeText("new")
    }

    private fun files(): Map<String, String> =
        tmp.root.walk().filter { it.isFile }.associate { it.name to it.readText() }

    private fun oldDatabase(log: String?) =
        mapOf("lifelog.db" to "old", "staged.db" to "new") +
            (log?.let { mapOf("lifelog.db$it" to "old log") } ?: emptyMap())

    private fun stops(block: () -> Unit): Boolean = try {
        block(); false
    } catch (e: Stopped) {
        true
    }

    @Test
    fun completedSwap_leavesOnlyTheNewDatabase() {
        for (log in LOGS) {
            setUpFiles(log)
            swap().replaceLive()
            swap().settle()
            assertEquals(mapOf("lifelog.db" to "new"), files())
        }
    }

    @Test
    fun swapStoppedAnywhere_isUndoneCompletely() {
        for (log in LOGS) {
            var stopAt = 0
            while (true) {
                setUpFiles(log)
                if (!stops { swap(stopAt).replaceLive() }) break
                swap().settle()
                // The index is rebuilt by SQLite, so it may or may not still be there.
                assertEquals("log $log, stopped at $stopAt", oldDatabase(log), files() - "lifelog.db-shm")
                stopAt++
            }
            // The log if there is one, the main file, the staged file.
            assertEquals(if (log == null) 2 else 3, stopAt)
        }
    }

    @Test
    fun undoStoppedAnywhere_isFinishedByTheNextOne() {
        for (log in LOGS) for (stopAt in 0..2) for (undoStopAt in 0..2) {
            setUpFiles(log)
            stops { swap(stopAt).replaceLive() }
            if (!staged.exists()) continue
            stops { swap(undoStopAt).settle() }
            swap().settle()
            assertEquals(
                "log $log, stopped at $stopAt, undo stopped at $undoStopAt",
                oldDatabase(log), files() - "lifelog.db-shm"
            )
        }
    }

    /** If the undo failed and the app ran anyway, Room will have made an empty live database. */
    @Test
    fun undo_replacesADatabaseCreatedInTheMeantime() {
        setUpFiles("-wal")
        assertTrue(stops { swap(stopAt = 2).replaceLive() })
        live.writeText("blank")
        File("$live-wal").writeText("blank log")
        File("$live-shm").writeText("blank index")

        swap().settle()

        assertEquals(oldDatabase("-wal"), files())
    }

    @Test
    fun noLiveDatabase_theStagedFileBecomesIt() {
        setUpFiles(null)
        live.deleteWithSidecars()
        swap().replaceLive()
        swap().settle()
        assertEquals(mapOf("lifelog.db" to "new"), files())
    }

    @Test
    fun settleWithNoSwapBegun_changesNothing() {
        setUpFiles("-wal")
        val before = files()
        swap().settle()
        assertEquals(before, files())
    }

    @Test
    fun realRename_replacesTheTargetAndReportsAMissingSource() {
        setUpFiles("-wal")
        val swap = DatabaseSwap(live, staged, previous)
        swap.replaceLive()
        assertEquals("new", live.readText())
        assertEquals("old log", File("$previous-wal").readText())
        try {
            swap.replaceLive() // The staged file is gone.
            fail("expected an IOException")
        } catch (e: IOException) {
            // expected
        }
    }

    private companion object {
        val LOGS = listOf(null, "-wal", "-journal")
    }
}

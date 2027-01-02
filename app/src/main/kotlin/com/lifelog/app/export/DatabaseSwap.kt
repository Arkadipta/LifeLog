package com.lifelog.app.export

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Replaces the [live] database file with the [staged] one, such that the live data survives a
 * failure — or the process dying — at any point.
 *
 * Nothing is copied. The live database is renamed to [previous] and the staged file renamed
 * into its place; a rename is atomic and needs no free space, so no step can leave a partial
 * file behind. All three paths must be on one filesystem, and nothing may have the live
 * database open.
 *
 * The live database is its main file *plus* its write-ahead log: recent changes may exist
 * only in the log, so the two are moved, and put back, together.
 *
 * The files themselves record how far a swap got. [staged] is consumed by the last rename,
 * so while it exists the swap has not happened and anything at [previous] belongs back at
 * [live]; once it is gone, [previous] is no longer needed.
 */
internal class DatabaseSwap(
    private val live: File,
    private val staged: File,
    private val previous: File,
    private val move: (from: File, to: File) -> Unit = ::renameAtomically
) {

    /** Swap the files. If this throws, [settle] puts the live database back. */
    fun replaceLive() {
        live.parentFile?.mkdirs()
        // The main file goes last: while `previous` lacks it, the main file at `live` is still
        // the original, which is how settle() tells whose sidecars it is looking at.
        // The -shm is only an index of the log, and SQLite rebuilds it.
        live.sidecar("-shm").delete()
        LOGS.forEach { moveIfPresent(live.sidecar(it), previous.sidecar(it)) }
        moveIfPresent(live, previous)

        staged.deleteSqliteSidecars()
        move(staged, live)
    }

    /**
     * Bring an earlier swap to rest: undo it if it did not complete, or discard the previous
     * database if it did. Does nothing when there was none. Safe to repeat, including after
     * being interrupted itself.
     */
    fun settle() {
        if (!staged.exists()) {
            previous.deleteWithSidecars()
            return
        }
        // The reverse order of replaceLive(), for the same reason.
        if (previous.exists()) {
            live.deleteSqliteSidecars()
            move(previous, live)
        }
        LOGS.forEach { moveIfPresent(previous.sidecar(it), live.sidecar(it)) }
    }

    private fun moveIfPresent(from: File, to: File) {
        if (from.exists()) move(from, to)
    }

    private fun File.sidecar(suffix: String) = File("$path$suffix")

    private companion object {
        /** The sidecars that hold data. */
        val LOGS = listOf("-wal", "-journal")
    }
}

private fun renameAtomically(from: File, to: File) {
    Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE)
}

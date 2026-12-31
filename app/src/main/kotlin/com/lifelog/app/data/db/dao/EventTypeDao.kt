package com.lifelog.app.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.lifelog.app.data.db.entity.EventTypeEntity
import kotlinx.coroutines.flow.Flow

/** Projection for [EventTypeDao.observeEntryCounts]: one row per event type that has entries. */
data class EntryCountByType(
    val eventTypeId: Long,
    val count: Int
)

/** Projection for [EventTypeDao.observeLatestEntryTimes]: most recent entry time per type that has entries. */
data class LatestEntryByType(
    val eventTypeId: Long,
    val latestAt: Long
)

@Dao
interface EventTypeDao {

    @Query("SELECT * FROM event_types WHERE archivedAt IS NULL ORDER BY name ASC")
    fun observeActive(): Flow<List<EventTypeEntity>>

    /** For resolving an event's name or colour by id. A list of events to show wants [observeActive]. */
    @Query("SELECT * FROM event_types ORDER BY name ASC")
    fun observeAllIncludingArchived(): Flow<List<EventTypeEntity>>

    @Query("SELECT * FROM event_types WHERE archivedAt IS NOT NULL ORDER BY archivedAt DESC")
    fun observeArchived(): Flow<List<EventTypeEntity>>

    @Query("SELECT COUNT(*) FROM event_types WHERE archivedAt IS NOT NULL")
    fun observeArchivedCount(): Flow<Int>

    @Query("SELECT * FROM event_types WHERE id = :id")
    suspend fun getById(id: Long): EventTypeEntity?

    @Query("SELECT * FROM event_types WHERE id = :id")
    fun observeById(id: Long): Flow<EventTypeEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: EventTypeEntity): Long

    /**
     * Writes the columns the event editor owns, and [updatedAt]. Every other
     * column of the row keeps its stored value.
     */
    @Query(
        """
        UPDATE event_types
        SET name = :name, description = :description, category = :category,
            colorArgb = :colorArgb, iconName = :iconName, updatedAt = :updatedAt
        WHERE id = :id
        """
    )
    suspend fun updateDetails(
        id: Long,
        name: String,
        description: String,
        category: String,
        colorArgb: Int,
        iconName: String,
        updatedAt: Long
    )

    /**
     * The only write to `archivedAt`. Null makes the event active again; archiving an
     * event that is already archived keeps the original time.
     */
    @Query(
        """
        UPDATE event_types SET archivedAt = :archivedAt
        WHERE id = :id AND (archivedAt IS NULL OR :archivedAt IS NULL)
        """
    )
    suspend fun setArchivedAt(id: Long, archivedAt: Long?)

    @Query("DELETE FROM event_types WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("SELECT COUNT(*) FROM event_entries WHERE eventTypeId = :eventTypeId")
    suspend fun getEntryCount(eventTypeId: Long): Int

    /**
     * Observable per-type entry counts. Reads the `event_entries` table so Room's
     * invalidation tracker re-emits whenever an entry is created, imported, edited,
     * or deleted — keeping the count on [EventsScreen] live. Types with zero entries
     * are absent (GROUP BY), so callers must default missing ids to 0.
     */
    @Query("SELECT eventTypeId, COUNT(*) AS count FROM event_entries GROUP BY eventTypeId")
    fun observeEntryCounts(): Flow<List<EntryCountByType>>

    /**
     * Observable most-recent entry time per type. Like [observeEntryCounts] this
     * reads `event_entries`, so Room re-emits when an entry is added, edited, or
     * deleted — keeping "Recent activity" sorting on [EventsScreen] live. Types
     * with zero entries are absent (GROUP BY), so callers default missing ids to null.
     */
    @Query("SELECT eventTypeId, MAX(createdAt) AS latestAt FROM event_entries GROUP BY eventTypeId")
    fun observeLatestEntryTimes(): Flow<List<LatestEntryByType>>

    /**
     * One-shot counterpart to [observeEntryCounts], for the export path — same
     * GROUP BY, so types with zero entries are absent and callers default to 0.
     * Reading all counts at once is what keeps
     * [com.lifelog.app.data.repository.EventRepository.getActiveEventTypesForExport]
     * off a per-type [getEntryCount] call.
     */
    @Query("SELECT eventTypeId, COUNT(*) AS count FROM event_entries GROUP BY eventTypeId")
    suspend fun getEntryCounts(): List<EntryCountByType>

    /** Every event, archived ones included: the full-table exports. */
    @Query("SELECT * FROM event_types ORDER BY id ASC")
    suspend fun getAll(): List<EventTypeEntity>

    @Query("SELECT * FROM event_types WHERE archivedAt IS NULL ORDER BY id ASC")
    suspend fun getAllActive(): List<EventTypeEntity>
}

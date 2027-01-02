package com.lifelog.app.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.lifelog.app.data.db.entity.EventEntryEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface EventEntryDao {

    @Query(
        """
        SELECT e.* FROM event_entries e
        JOIN event_types t ON t.id = e.eventTypeId
        WHERE t.archivedAt IS NULL
        ORDER BY e.createdAt DESC
        """
    )
    fun observeForActiveEvents(): Flow<List<EventEntryEntity>>

    @Query("SELECT * FROM event_entries WHERE eventTypeId = :eventTypeId ORDER BY createdAt DESC")
    fun observeByEventType(eventTypeId: Long): Flow<List<EventEntryEntity>>

    @Query("SELECT * FROM event_entries WHERE id = :id")
    suspend fun getById(id: Long): EventEntryEntity?

    /** Ids with no entry are absent from the result. SQLite limits bound arguments, so pass at most 50 ids. */
    @Query("SELECT * FROM event_entries WHERE id IN (:ids)")
    suspend fun getByIds(ids: List<Long>): List<EventEntryEntity>

    /** The newest [limit] entries of active events: archived events are left out before the limit applies. */
    @Query(
        """
        SELECT e.* FROM event_entries e
        JOIN event_types t ON t.id = e.eventTypeId
        WHERE t.archivedAt IS NULL
        ORDER BY e.createdAt DESC
        LIMIT :limit
        """
    )
    suspend fun getRecent(limit: Int): List<EventEntryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: EventEntryEntity): Long

    @Update
    suspend fun update(entity: EventEntryEntity)

    @Query("DELETE FROM event_entries WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("SELECT * FROM event_entries ORDER BY createdAt ASC")
    suspend fun getAllEntries(): List<EventEntryEntity>

    @Query("SELECT * FROM event_entries WHERE eventTypeId = :eventTypeId ORDER BY createdAt ASC")
    suspend fun getAllForExport(eventTypeId: Long): List<EventEntryEntity>

    @Query("SELECT * FROM event_entries WHERE eventTypeId = :eventTypeId ORDER BY createdAt DESC LIMIT :limit")
    suspend fun getRecentByEventType(eventTypeId: Long, limit: Int): List<EventEntryEntity>

    @Query("SELECT * FROM event_entries WHERE eventTypeId IN (:eventTypeIds) ORDER BY createdAt DESC LIMIT :limit")
    suspend fun getRecentByEventTypes(eventTypeIds: List<Long>, limit: Int): List<EventEntryEntity>
}

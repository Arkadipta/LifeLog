package com.lifelog.app.data.db.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.lifelog.app.data.db.entity.CalendarSyncConfigEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface CalendarSyncConfigDao {

    @Query("SELECT * FROM calendar_sync_configs WHERE eventTypeId = :eventTypeId")
    suspend fun get(eventTypeId: Long): CalendarSyncConfigEntity?

    @Query("SELECT * FROM calendar_sync_configs WHERE eventTypeId = :eventTypeId")
    fun observe(eventTypeId: Long): Flow<CalendarSyncConfigEntity?>

    @Query("SELECT * FROM calendar_sync_configs ORDER BY eventTypeId ASC")
    suspend fun getAll(): List<CalendarSyncConfigEntity>

    @Query("SELECT * FROM calendar_sync_configs ORDER BY eventTypeId ASC")
    fun observeAll(): Flow<List<CalendarSyncConfigEntity>>

    @Upsert
    suspend fun upsert(entity: CalendarSyncConfigEntity)

    @Query("UPDATE calendar_sync_configs SET enabled = :enabled WHERE eventTypeId = :eventTypeId")
    suspend fun setEnabled(eventTypeId: Long, enabled: Boolean)
}

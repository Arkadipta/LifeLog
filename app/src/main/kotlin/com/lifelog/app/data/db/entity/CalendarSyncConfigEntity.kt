package com.lifelog.app.data.db.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey

/** One event's calendar-sync settings. They are kept, with [enabled] off, when sync is turned off. */
@Entity(
    tableName = "calendar_sync_configs",
    foreignKeys = [ForeignKey(
        entity = EventTypeEntity::class,
        parentColumns = ["id"],
        childColumns = ["eventTypeId"],
        onDelete = ForeignKey.CASCADE
    )]
)
data class CalendarSyncConfigEntity(
    @PrimaryKey val eventTypeId: Long,
    val enabled: Boolean,
    /** The provider's id for the calendar, which means nothing outside the install [installId] names. */
    val calendarId: Long,
    // The calendar's identity, to check that calendarId still names the one the user chose.
    val accountName: String,
    val accountType: String,
    val calendarName: String,
    /** The field whose value titles the calendar event; null uses the event's name. */
    val titleFieldId: Long?,
    /** Length of a newly created calendar event. */
    val durationMinutes: Int,
    /** The install these settings were made on. */
    val installId: String
)

package com.lifelog.app.data.db.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Ties one entry to the calendar event made from it.
 *
 * Neither id is a foreign key: a link waiting to have its calendar event deleted must
 * outlive its entry, and the event type too.
 */
@Entity(
    tableName = "calendar_links",
    indices = [Index("eventTypeId"), Index("state")]
)
data class CalendarLinkEntity(
    @PrimaryKey val entryId: Long,
    val eventTypeId: Long,
    /** Null until the calendar event is first created. */
    val calEventId: Long? = null,
    /** The calendar [calEventId] was written to. */
    val calCalendarId: Long? = null,
    /** A [com.lifelog.app.domain.calendar.LinkState] name. Read it through `linkState`. */
    val state: String,
    /** Goes up by one each time LifeLog's own data touches the link; see `CalendarLinkDao`. */
    val revision: Int = 0
)

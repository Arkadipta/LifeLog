package com.lifelog.app.domain.calendar

/** Where an entry's calendar event stands. Stored by name in `calendar_links.state`. */
enum class LinkState {
    /** The calendar event shows what the entry says. */
    SYNCED,

    /** Must be pushed. Retried automatically. */
    PENDING,

    /** Out of date after an event-level change. Pushed when the user asks, or when the entry is next saved. */
    STALE,

    /** The calendar event must go. Retried automatically, and outlives the entry. */
    PENDING_DELETE
}

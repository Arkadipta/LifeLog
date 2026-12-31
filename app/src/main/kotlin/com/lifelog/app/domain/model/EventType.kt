package com.lifelog.app.domain.model

data class EventType(
    val id: Long = 0,
    val name: String,
    val description: String = "",
    val category: String = "",
    val colorArgb: Int = DEFAULT_COLOR,
    val iconName: String = "star",
    val fields: List<EventField> = emptyList(),
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    /** When the event was archived, or null while it is active. */
    val archivedAt: Long? = null,
    val entryCount: Int = 0,
    /** Most recent entry timestamp for this type, or null when it has no entries. */
    val lastEntryAt: Long? = null
) {
    val isArchived: Boolean get() = archivedAt != null

    companion object {
        // Soft Blue — the first swatch in EventColors. Keep these in sync.
        const val DEFAULT_COLOR = 0xFF7FB0F2.toInt()
    }
}

package com.lifelog.app.domain.model

data class EventField(
    val id: Long = 0,
    val eventTypeId: Long = 0,
    val name: String,
    val type: FieldType,
    val options: List<String> = emptyList(),
    val unit: String = "",
    val isRequired: Boolean = false,
    val sortOrder: Int = 0,
    /**
     * The field's formula exactly as stored, or null. Kept as text, not decoded, so that a
     * formula this version cannot read is still saved back unchanged with the rest of the event.
     */
    val computedSpecJson: String? = null
)

/** Whether the field's values come from a formula. One on any other type of field is ignored. */
val EventField.isComputed: Boolean
    get() = computedSpecJson != null && type == FieldType.NUMERIC

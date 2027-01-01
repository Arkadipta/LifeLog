package com.lifelog.app.domain.compute

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * A computed field's formula as it is stored with the field.
 *
 * [version] has no default on purpose. The encoder leaves defaults out, and a stored spec
 * without its version could not be told apart from one of a later version.
 */
@Serializable
data class ComputedSpec(
    val version: Int,
    /** The formula, with fields referenced by id only: `ln({12}) - ln({13})`. */
    val source: String,
    /** Decimal places to show, in [DECIMALS]. Null, which is not stored, means automatic. */
    val decimals: Int? = null
) {
    companion object {
        const val CURRENT_VERSION = 1
        val DECIMALS = 0..10
    }
}

sealed interface SpecState {
    data class Readable(val spec: ComputedSpec) : SpecState

    /** Damaged, or written by a newer version of the app. */
    data class Unreadable(val raw: String) : SpecState
}

object ComputedSpecCodec {
    private val json = Json { ignoreUnknownKeys = true }

    /** Never throws. */
    fun decode(raw: String): SpecState {
        val spec = runCatching { json.decodeFromString<ComputedSpec>(raw) }.getOrNull()
        if (spec == null || spec.version !in 1..ComputedSpec.CURRENT_VERSION) {
            return SpecState.Unreadable(raw)
        }
        return SpecState.Readable(spec.copy(decimals = spec.decimals?.coerceIn(ComputedSpec.DECIMALS)))
    }

    fun encode(spec: ComputedSpec): String = json.encodeToString(spec)
}

package io.openhue.kmp

import kotlinx.serialization.Serializable

/** One entry of a bridge response's `errors` array. */
@Serializable
public data class HueError(public val description: String)

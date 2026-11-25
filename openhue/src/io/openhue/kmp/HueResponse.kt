package io.openhue.kmp

import kotlinx.serialization.Serializable

/** The envelope every CLIP v2 response shares; either array may be absent on the wire. */
@Serializable
internal data class HueResponse<T>(val errors: List<HueError> = emptyList(), val data: List<T> = emptyList())

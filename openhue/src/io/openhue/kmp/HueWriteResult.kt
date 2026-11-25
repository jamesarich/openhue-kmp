package io.openhue.kmp

import io.openhue.kmp.model.ResourceIdentifier

/**
 * The outcome of a PUT, POST or DELETE the bridge accepted. [warnings] holds any `errors` entries the bridge
 * reported alongside [data], such as a command sent to a soft-off light.
 */
public data class HueWriteResult(public val data: List<ResourceIdentifier>, public val warnings: List<HueError>)

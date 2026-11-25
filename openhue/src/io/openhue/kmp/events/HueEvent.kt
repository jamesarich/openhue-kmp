package io.openhue.kmp.events

import io.openhue.kmp.model.EventType
import io.openhue.kmp.model.HueResource

/** An item of the bridge's eventstream, as emitted by [events]. */
public sealed interface HueEvent {
    /**
     * One batch the bridge sent. In an `update` batch each resource carries only the fields that changed, so
     * absent fields are `null`.
     */
    public data class Batch(
        public val id: String,
        public val type: EventType,
        public val creationTime: String,
        public val resources: List<HueResource>,
    ) : HueEvent

    /**
     * The stream was down longer than the bridge keeps events, so some may be lost: refetch the state you track.
     * Emitted on reconnect, before anything from the new connection.
     */
    public data object ResyncNeeded : HueEvent
}

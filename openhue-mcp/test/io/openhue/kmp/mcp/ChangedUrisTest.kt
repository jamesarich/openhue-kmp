package io.openhue.kmp.mcp

import io.openhue.kmp.events.HueEvent
import io.openhue.kmp.model.EventType
import io.openhue.kmp.model.HueResource
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals

class ChangedUrisTest {
    // Catches room subscribers missing a room turning on or dimming: hue://rooms carries each room's grouped light
    // state, and the bridge reports that change as a grouped_light event, not a room one.
    @Test
    fun groupedLightChangeUpdatesLightsAndRooms() {
        val event = HueEvent.Batch(
            id = "evt-1",
            type = EventType.Update,
            creationTime = "2026-02-06T02:09:14Z",
            resources = listOf(HueResource.Unknown("grouped-1", "grouped_light", JsonObject(emptyMap()))),
        )

        assertEquals(setOf(HueResources.LIGHTS, HueResources.ROOMS), changedUris(event))
    }
}

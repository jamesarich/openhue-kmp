@file:MustUseReturnValues

package io.openhue.kmp

import io.openhue.kmp.color.HueColor
import io.openhue.kmp.model.BridgeGet
import io.openhue.kmp.model.Color
import io.openhue.kmp.model.ColorTemperature
import io.openhue.kmp.model.DeviceGet
import io.openhue.kmp.model.Dimming
import io.openhue.kmp.model.GamutPosition
import io.openhue.kmp.model.GroupedLightGet
import io.openhue.kmp.model.GroupedLightPut
import io.openhue.kmp.model.LightGet
import io.openhue.kmp.model.LightPut
import io.openhue.kmp.model.On
import io.openhue.kmp.model.ResourceIdentifierRtype
import io.openhue.kmp.model.RoomGet
import io.openhue.kmp.model.SceneGet
import io.openhue.kmp.model.ScenePut
import io.openhue.kmp.model.SceneRecall
import io.openhue.kmp.model.SceneRecallAction
import io.openhue.kmp.model.SmartSceneGet

/**
 * A thin convenience layer over [client] for the common home resources. Nothing is cached: every call hits the
 * bridge.
 */
@Suppress("TooManyFunctions") // A facade: one small function per common home operation.
public class HueHome(public val client: HueClient) {
    public suspend fun lights(): List<LightGet> = client.lights.list()

    public suspend fun rooms(): List<RoomGet> = client.rooms.list()

    /** Zones share the room schema, but their children are lights rather than devices. */
    public suspend fun zones(): List<RoomGet> = client.zones.list()

    public suspend fun scenes(): List<SceneGet> = client.scenes.list()

    public suspend fun smartScenes(): List<SmartSceneGet> = client.smartScenes.list()

    public suspend fun devices(): List<DeviceGet> = client.devices.list()

    public suspend fun groupedLights(): List<GroupedLightGet> = client.groupedLights.list()

    /**
     * The bridge's own resource; every bridge has exactly one.
     *
     * @throws IllegalStateException when the bridge lists no bridge resource.
     */
    public suspend fun bridge(): BridgeGet =
        checkNotNull(client.bridges.list().firstOrNull()) { "the bridge listed no bridge resource" }

    /** Switches the light on. */
    @IgnorableReturnValue
    public suspend fun turnOn(lightId: String): HueWriteResult =
        client.lights.update(lightId, LightPut(on = On(on = true)))

    /** Switches the light off. */
    @IgnorableReturnValue
    public suspend fun turnOff(lightId: String): HueWriteResult =
        client.lights.update(lightId, LightPut(on = On(on = false)))

    /**
     * Reads the light's on state and writes its inverse.
     *
     * @throws IllegalStateException when the bridge reports no on state for the light.
     */
    @IgnorableReturnValue
    public suspend fun toggle(lightId: String): HueWriteResult {
        val on = checkNotNull(client.lights.get(lightId).on?.on) { "light $lightId reports no on state" }
        return client.lights.update(lightId, LightPut(on = On(on = !on)))
    }

    /**
     * Sets the light's brightness in percent. The bridge maps 0 to the lowest brightness it supports.
     *
     * @throws IllegalArgumentException when [percent] is outside 0..100.
     */
    @IgnorableReturnValue
    public suspend fun setBrightness(lightId: String, percent: Double): HueWriteResult {
        require(percent in 0.0..MAX_BRIGHTNESS) { "brightness must be within 0..100, was $percent" }
        return client.lights.update(lightId, LightPut(dimming = Dimming(brightness = percent)))
    }

    /** Sets the light's CIE 1931 `xy` chromaticity. */
    @IgnorableReturnValue
    public suspend fun setColor(lightId: String, xy: GamutPosition): HueWriteResult =
        client.lights.update(lightId, LightPut(color = Color(xy = xy)))

    /** Sets [light]'s CIE 1931 `xy` chromaticity, clamping [xy] to its gamut when known. */
    @IgnorableReturnValue
    public suspend fun setColor(light: LightGet, xy: GamutPosition): HueWriteResult {
        val clamped = light.color?.gamut?.let { HueColor.clampToGamut(xy, it) } ?: xy
        return setColor(light.id, clamped)
    }

    /**
     * Sets the light's color temperature from [kelvin].
     *
     * @throws IllegalArgumentException when [kelvin] is not positive.
     */
    @IgnorableReturnValue
    public suspend fun setColorTemperature(lightId: String, kelvin: Int): HueWriteResult {
        val mirek = HueColor.kelvinToMirek(kelvin)
        return client.lights.update(lightId, LightPut(colorTemperature = ColorTemperature(mirek = mirek)))
    }

    /** Recalls the scene with its own actions. */
    @IgnorableReturnValue
    public suspend fun activateScene(sceneId: String): HueWriteResult =
        client.scenes.update(sceneId, ScenePut(recall = SceneRecall(action = SceneRecallAction.Active)))

    /** The `grouped_light` service id for [room] (or zone), or `null` when it has none. */
    public fun groupedLightId(room: RoomGet): String? =
        room.services.orEmpty().firstOrNull { it.rtype == ResourceIdentifierRtype.GroupedLight }?.rid

    /**
     * Switches every light in [room] (or zone) on or off through its `grouped_light` service.
     *
     * @throws IllegalStateException when [room] has no `grouped_light` service.
     */
    @IgnorableReturnValue
    public suspend fun setRoomOn(room: RoomGet, on: Boolean): HueWriteResult =
        client.groupedLights.update(requireGroupedLightId(room), GroupedLightPut(on = On(on = on)))

    /**
     * Reads [room]'s `grouped_light` on state and writes its inverse.
     *
     * @throws IllegalStateException when [room] has no `grouped_light` service or reports no on state.
     */
    @IgnorableReturnValue
    public suspend fun toggleRoom(room: RoomGet): HueWriteResult {
        val id = requireGroupedLightId(room)
        val on = checkNotNull(client.groupedLights.get(id).on?.on) { "grouped light $id reports no on state" }
        return client.groupedLights.update(id, GroupedLightPut(on = On(on = !on)))
    }

    /**
     * Sets [room]'s brightness in percent through its `grouped_light` service.
     *
     * @throws IllegalArgumentException when [percent] is outside 0..100.
     * @throws IllegalStateException when [room] has no `grouped_light` service.
     */
    @IgnorableReturnValue
    public suspend fun setRoomBrightness(room: RoomGet, percent: Double): HueWriteResult {
        require(percent in 0.0..MAX_BRIGHTNESS) { "brightness must be within 0..100, was $percent" }
        val id = requireGroupedLightId(room)
        return client.groupedLights.update(id, GroupedLightPut(dimming = Dimming(brightness = percent)))
    }

    /** First light whose `metadata.name` matches [name] ignoring case, or `null`. */
    public suspend fun lightByName(name: String): LightGet? =
        lights().firstOrNull { it.metadata?.name.equals(name, ignoreCase = true) }

    /** First room whose `metadata.name` matches [name] ignoring case, or `null`. */
    public suspend fun roomByName(name: String): RoomGet? =
        rooms().firstOrNull { it.metadata?.name.equals(name, ignoreCase = true) }

    /** First zone whose `metadata.name` matches [name] ignoring case, or `null`. */
    public suspend fun zoneByName(name: String): RoomGet? =
        zones().firstOrNull { it.metadata?.name.equals(name, ignoreCase = true) }

    /** First scene whose `metadata.name` matches [name] ignoring case, or `null`. */
    public suspend fun sceneByName(name: String): SceneGet? =
        scenes().firstOrNull { it.metadata?.name.equals(name, ignoreCase = true) }

    /**
     * The lights in [room], in its child order. A room's children are devices, whose light services are resolved;
     * a zone's children are the lights themselves.
     */
    public suspend fun lightsIn(room: RoomGet): List<LightGet> {
        val devices = client.devices.list().associateBy { it.id }
        val lights = client.lights.list().associateBy { it.id }
        return room.children.orEmpty()
            .flatMap { child ->
                when (child.rtype) {
                    ResourceIdentifierRtype.Device -> devices[child.rid]?.services.orEmpty()
                    else -> listOf(child)
                }
            }
            .filter { it.rtype == ResourceIdentifierRtype.Light }
            .mapNotNull { lights[it.rid] }
    }

    private fun requireGroupedLightId(room: RoomGet): String =
        checkNotNull(groupedLightId(room)) { "room ${room.id} has no grouped_light service" }
}

private const val MAX_BRIGHTNESS = 100.0

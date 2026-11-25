@file:MustUseReturnValues

package io.openhue.kmp

import io.openhue.kmp.model.BridgeGet
import io.openhue.kmp.model.DeviceGet
import io.openhue.kmp.model.Dimming
import io.openhue.kmp.model.GroupedLightGet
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
        require(percent in 0.0..100.0) { "brightness must be within 0..100, was $percent" }
        return client.lights.update(lightId, LightPut(dimming = Dimming(brightness = percent)))
    }

    /** Recalls the scene with its own actions. */
    @IgnorableReturnValue
    public suspend fun activateScene(sceneId: String): HueWriteResult =
        client.scenes.update(sceneId, ScenePut(recall = SceneRecall(action = SceneRecallAction.Active)))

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
}

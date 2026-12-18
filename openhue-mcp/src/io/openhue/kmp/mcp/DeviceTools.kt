package io.openhue.kmp.mcp

import io.modelcontextprotocol.kotlin.sdk.server.Server
import io.openhue.kmp.HueClient
import io.openhue.kmp.HueJson
import io.openhue.kmp.model.BridgeGet
import io.openhue.kmp.model.DeviceIdentify
import io.openhue.kmp.model.DeviceIdentifyAction
import io.openhue.kmp.model.DeviceMetadata
import io.openhue.kmp.model.DevicePut
import io.openhue.kmp.model.ZigbeeDeviceDiscoveryActionActionType
import io.openhue.kmp.model.ZigbeeDeviceDiscoveryActionPut
import io.openhue.kmp.model.ZigbeeDeviceDiscoveryPut
import kotlinx.serialization.json.jsonObject

private const val MAX_DEVICE_NAME = 32

private val deviceRef = "device" to stringProp("The device's id or name, or one of its lights' id or name.")

internal fun registerDeviceTools(server: Server, client: HueClient, targets: Targets) {
    server.tool("get_bridge", "Get the bridge's details.", READ_ONLY) { _ ->
        val bridge = client.bridges.list().firstOrNull() ?: return@tool error("the bridge returned no bridge resource")
        result(HueJson.encodeToJsonElement(BridgeGet.serializer(), bridge).jsonObject)
    }
    server.tool(
        "list_devices",
        "List every device (bulbs, switches, sensors, plugs, the bridge) with its product, battery, connection " +
            "status and the lights and sensors it provides.",
        READ_ONLY,
    ) { _ ->
        val batteries = client.devicePowers.list().associate { it.owner?.rid to it.powerState }
        val connectivity = client.zigbeeConnectivity.list().associate { it.owner?.rid to it.status?.value }
        listResult("devices", client.devices.list().map { it.summary(batteries[it.id], connectivity[it.id]) })
    }
    registerDeviceActions(server, client, targets)
    registerDeviceRemoval(server, client, targets)
}

private fun registerDeviceActions(server: Server, client: HueClient, targets: Targets) {
    server.tool(
        "identify_device",
        "Make a device show itself: a light blinks briefly, a switch or sensor flashes its LED.",
        ACTION,
        properties = mapOf(deviceRef),
        required = listOf("device"),
    ) { args ->
        val device = targets.device(args.string("device"))
        written(
            client.devices.update(
                device.id,
                DevicePut(identify = DeviceIdentify(action = DeviceIdentifyAction.Identify))
            )
        )
    }
    server.tool(
        "rename_device",
        "Rename a device. A light's name is its device's name, so this renames lights too.",
        SETTING,
        properties = mapOf(deviceRef, "name" to stringProp("The new name, up to $MAX_DEVICE_NAME characters.")),
        required = listOf("device", "name"),
    ) { args ->
        val name = args.string("name")
        require(name.length <= MAX_DEVICE_NAME) { "a device name is at most $MAX_DEVICE_NAME characters" }
        val device = targets.device(args.string("device"))
        val metadata = DeviceMetadata(name = name, archetype = device.metadata?.archetype)
        written(client.devices.update(device.id, DevicePut(metadata = metadata)))
    }
}

private fun registerDeviceRemoval(server: Server, client: HueClient, targets: Targets) {
    server.tool(
        "delete_device",
        "Remove a device from the bridge: it must be paired again to come back. Requires confirm: true.",
        DESTRUCTIVE,
        properties = mapOf(deviceRef, confirmProp("the device is unpaired and must be set up again.")),
        required = listOf("device", "confirm"),
    ) { args ->
        args.requireConfirm("delete_device unpairs the device")
        written(client.devices.delete(targets.device(args.string("device")).id))
    }
    server.tool(
        "search_new_devices",
        "Open the bridge's Zigbee network to new lights and accessories for about a minute; then list_devices. " +
            "Requires confirm: true.",
        ACTION,
        properties = mapOf(confirmProp("the bridge accepts new devices while the search runs.")),
        required = listOf("confirm"),
    ) { args ->
        args.requireConfirm("search_new_devices lets new devices join the bridge")
        val discovery = client.zigbeeDeviceDiscovery.list().firstOrNull()
            ?: return@tool error("the bridge has no device discovery service")
        val search = ZigbeeDeviceDiscoveryActionPut(actionType = ZigbeeDeviceDiscoveryActionActionType.Search)
        written(client.zigbeeDeviceDiscovery.update(discovery.id, ZigbeeDeviceDiscoveryPut(action = search)))
    }
}

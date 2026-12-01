package io.openhue.kmp.syncbox

/**
 * Modeled on a real HSB2 (firmware 3.6.0, API level 15) `GET /api/v1` response with synthetic ids and addresses.
 */
internal object SyncBoxFixtures {
    const val STATE = """
{
  "device": {
    "name": "Sync Box",
    "deviceType": "HSB2",
    "uniqueId": "AABBCCDDEEFF",
    "apiLevel": 15,
    "firmwareVersion": "3.6.0",
    "ipAddress": "192.0.2.10",
    "wifiState": "wan",
    "wifi": { "ssid": "example-iot", "strength": 3 }
  },
  "hue": {
    "bridgeUniqueId": "0017880000abcdef",
    "bridgeIpAddress": "192.0.2.20",
    "groupId": "11111111-2222-3333-4444-555555555555",
    "groups": {
      "11111111-2222-3333-4444-555555555555": { "name": "Living room", "numLights": 5, "active": true },
      "22222222-3333-4444-5555-666666666666": { "name": "Desk", "numLights": 3, "active": false }
    },
    "connectionState": "connected",
    "operatingMode": "bridge"
  },
  "execution": {
    "syncActive": true,
    "hdmiActive": true,
    "mode": "game",
    "lastSyncMode": "video",
    "hdmiSource": "input2",
    "hueTarget": "11111111-2222-3333-4444-555555555555",
    "brightness": 200,
    "video": { "intensity": "high", "backgroundLighting": true },
    "game": { "intensity": "intense", "backgroundLighting": false },
    "music": { "intensity": "intense", "palette": "melancholicEnergetic" },
    "preset": null,
    "futureMode": { "intensity": "high" }
  },
  "hdmi": {
    "input1": { "name": "Apple TV", "type": "generic", "status": "unplugged", "lastSyncMode": "video" },
    "input2": { "name": "Console", "type": "game", "status": "linked", "lastSyncMode": "game" },
    "input3": { "name": "Media Box", "type": "generic", "status": "plugged", "lastSyncMode": "video" },
    "input4": { "name": "Handheld", "type": "generic", "status": "unplugged", "lastSyncMode": "video" },
    "output": { "name": "HDMI Out", "type": "generic", "status": "linked" },
    "contentSpecs": "1920 x 1080 @ 60000 - SDR",
    "videoSyncSupported": true,
    "audioSyncSupported": true,
    "futureCapability": 42
  },
  "somethingNew": true
}
"""

    const val STATE_INACTIVE = """{"execution":{"syncActive":false,"mode":"powersave"}}"""
    const val STATE_ACTIVE = """{"execution":{"syncActive":true,"mode":"video"}}"""
    const val REGISTRATION = """{"registrationId":"7","accessToken":"secret-token-value"}"""
    const val PENDING = """{"code":16,"message":"Invalid State"}"""
    const val UNAUTHORIZED = """{"code":1,"message":"Unauthorized"}"""
}

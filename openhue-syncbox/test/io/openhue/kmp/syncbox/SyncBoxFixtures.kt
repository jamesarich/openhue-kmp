package io.openhue.kmp.syncbox

/**
 * Hand-written from the field names of third-party clients (homebridge-philips-hue-sync-box, aiohuesyncbox). No real
 * box was recorded: replace these with recordings (scrubbed of ids and addresses) when one is available.
 */
internal object SyncBoxFixtures {
    const val STATE = """
{
  "device": {
    "name": "Hue Sync Box",
    "deviceType": "HSB1",
    "uniqueId": "AABBCCDDEEFF",
    "apiLevel": 4,
    "firmwareVersion": "1.0.0",
    "ipAddress": "192.0.2.10",
    "wifiState": "wan"
  },
  "hue": {
    "bridgeUniqueId": "0017880000abcdef",
    "bridgeIpAddress": "192.0.2.20",
    "groupId": "11111111-2222-3333-4444-555555555555",
    "groupName": "Living room",
    "connectionState": "connected"
  },
  "execution": {
    "syncActive": true,
    "hdmiActive": true,
    "mode": "game",
    "lastSyncMode": "video",
    "hdmiSource": "input2",
    "brightness": 100,
    "video": { "intensity": "high", "backgroundLighting": true },
    "game": { "intensity": "intense", "backgroundLighting": false },
    "futureMode": { "intensity": "high" }
  },
  "hdmi": {
    "input1": { "name": "Apple TV", "type": "generic", "status": "unplugged", "lastSyncMode": "video" },
    "input2": { "name": "Console", "type": "game", "status": "linked", "lastSyncMode": "game" },
    "output": { "name": "TV", "type": "video", "status": "linked" }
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

package io.openhue.kmp.mcp

/**
 * How much [hueMcpServer] lets a client do. [allowAdministration] permits writes to the resource types that can reset,
 * re-key or move the bridge or its network: Matter, HomeKit, Zigbee connectivity and firmware updates. The bridge,
 * Wi-Fi and ZGP resources are guarded too, should the bridge ever accept writes to them. Off by default.
 */
public data class HueMcpOptions(val allowAdministration: Boolean = false)

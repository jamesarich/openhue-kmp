package io.openhue.kmp.discovery

/** A bridge found on the network. [id] is the bridge id as the source reported it; compare it ignoring case. */
public data class DiscoveredBridge(
    public val id: String,
    public val host: String,
    public val port: Int,
    public val source: Source,
) {
    /** Where the bridge was found: an mDNS `_hue._tcp` answer on this network, or `discovery.meethue.com`. */
    public enum class Source { MDNS, CLOUD }
}

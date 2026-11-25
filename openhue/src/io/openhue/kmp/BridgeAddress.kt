package io.openhue.kmp

/**
 * Where a bridge listens. [bridgeId] is the id its certificate CN must match, compared ignoring case; when it is
 * `null` (an address typed in by hand), the client pins the id of the first bridge it reaches.
 */
public data class BridgeAddress(
    public val host: String,
    public val port: Int = 443,
    public val bridgeId: String? = null,
)

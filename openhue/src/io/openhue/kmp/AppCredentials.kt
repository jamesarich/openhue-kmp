package io.openhue.kmp

/**
 * What [pair] returns: [appKey] goes in the `hue-application-key` header, [clientKey] is the Entertainment API key
 * (absent on bridges too old to generate one). [toString] never prints either.
 */
public data class AppCredentials(public val appKey: String, public val clientKey: String?) {
    override fun toString(): String =
        "AppCredentials(appKey=<redacted>, clientKey=${if (clientKey == null) "null" else "<redacted>"})"
}

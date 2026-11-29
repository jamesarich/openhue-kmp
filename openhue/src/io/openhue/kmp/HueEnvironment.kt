package io.openhue.kmp

private const val DEFAULT_PORT = 443
private const val MAX_PORT = 65_535

/**
 * Bridge settings read from environment variables, for servers, CLIs and CI. Build one with [fromEnv].
 *
 * Keys can come from a file named by the `_FILE` variant of their variable, which keeps them out of the process
 * environment (`/proc/<pid>/environ`) and out of child processes. [toString] never prints the keys.
 */
public class HueEnvironment(
    public val host: String? = null,
    public val port: Int = DEFAULT_PORT,
    bridgeId: String? = null,
    public val appKey: String? = null,
    public val clientKey: String? = null,
) {
    /** The bridge id, lowercase. */
    public val bridgeId: String? = bridgeId?.let(::normalizeBridgeId)

    /** The bridge address, or `null` when no host is set. */
    public fun toBridgeAddress(): BridgeAddress? = host?.let { BridgeAddress(it, port, bridgeId) }

    /** The credentials, or `null` when no app key is set. */
    public fun toCredentials(): AppCredentials? = appKey?.let { AppCredentials(it, clientKey) }

    override fun toString(): String =
        "HueEnvironment(host=$host, port=$port, bridgeId=$bridgeId, appKey=${mask(appKey)}, clientKey=${mask(clientKey)})"

    public companion object {
        /**
         * Reads `<prefix>BRIDGE_HOST`, `BRIDGE_PORT`, `BRIDGE_ID`, `APP_KEY` or `APP_KEY_FILE`, and `CLIENT_KEY` or
         * `CLIENT_KEY_FILE`. Returns `null` when none of them is set.
         *
         * @throws IllegalArgumentException when the port is not a number from 1 to 65535, or when a key is set both
         *   directly and through its `_FILE` variant.
         */
        public fun fromEnv(prefix: String = "OPENHUE_"): HueEnvironment? = fromEnv(prefix, ::getenv, ::readTextFile)

        internal fun fromEnv(prefix: String, env: (String) -> String?, readFile: (String) -> String): HueEnvironment? {
            fun value(name: String) = env(prefix + name)?.takeIf { it.isNotBlank() }
            fun secret(name: String): String? {
                val direct = value(name)
                val file = value("${name}_FILE")
                require(direct == null || file == null) { "set ${prefix}$name or ${prefix}${name}_FILE, not both" }
                if (direct != null || file == null) return direct
                @Suppress("TooGenericExceptionCaught") // The platform readers throw different IO types.
                val text = try {
                    readFile(file).trim()
                } catch (e: Exception) {
                    throw IllegalArgumentException("cannot read the file named by ${prefix}${name}_FILE", e)
                }
                require(text.isNotEmpty()) { "the file named by ${prefix}${name}_FILE is empty" }
                return text
            }

            val names = listOf(
                "BRIDGE_HOST",
                "BRIDGE_PORT",
                "BRIDGE_ID",
                "APP_KEY",
                "APP_KEY_FILE",
                "CLIENT_KEY",
                "CLIENT_KEY_FILE"
            )
            if (names.none { value(it) != null }) return null
            val port = value("BRIDGE_PORT")?.let { raw ->
                raw.toIntOrNull()?.takeIf { it in 1..MAX_PORT }
                    ?: throw IllegalArgumentException("${prefix}BRIDGE_PORT must be a port number from 1 to $MAX_PORT")
            } ?: DEFAULT_PORT
            return HueEnvironment(
                host = value("BRIDGE_HOST"),
                port = port,
                bridgeId = value("BRIDGE_ID"),
                appKey = secret("APP_KEY"),
                clientKey = secret("CLIENT_KEY"),
            )
        }
    }
}

/**
 * A read-only store holding the bridge and credentials from [environment]. [save] and [delete] throw
 * [HueCredentialStoreException] with [HueCredentialStoreException.Reason.Denied], so a revoked key is reported
 * instead of being replaced by pairing again.
 *
 * Without `OPENHUE_BRIDGE_ID` the store does not know the id up front: [list] is empty and [load] answers for
 * whichever id is asked, and `connectToBridge` connects to the environment's host, asking it for its id, instead of
 * discovering bridges.
 */
public class EnvironmentCredentialStore(private val environment: HueEnvironment) : HueCredentialStore {
    private val stored: StoredBridge? = environment.bridgeId?.let(::entryFor)

    /** The configured host when `OPENHUE_BRIDGE_ID` is absent: the bridge to ask for its id, instead of discovering. */
    internal val unidentifiedAddress: BridgeAddress? = environment.takeIf { it.bridgeId == null }?.toBridgeAddress()

    override suspend fun list(): List<StoredBridge> = listOfNotNull(stored)

    override suspend fun load(bridgeId: String): StoredBridge? =
        if (environment.bridgeId == null) entryFor(bridgeId) else stored?.takeIf { it.bridgeId == bridgeId }

    private fun entryFor(bridgeId: String): StoredBridge? {
        val host = environment.host ?: return null
        val credentials = environment.toCredentials() ?: return null
        return StoredBridge(bridgeId, host, environment.port, credentials)
    }

    override suspend fun save(bridge: StoredBridge): Unit =
        throw HueCredentialStoreException(HueCredentialStoreException.Reason.Denied)

    override suspend fun delete(bridgeId: String): Unit =
        throw HueCredentialStoreException(HueCredentialStoreException.Reason.Denied)
}

private fun mask(secret: String?): String = if (secret == null) "null" else "<redacted>"

/** The value of the environment variable [name], or `null`. */
internal expect fun getenv(name: String): String?

/** The UTF-8 text of the file at [path]. */
internal expect fun readTextFile(path: String): String

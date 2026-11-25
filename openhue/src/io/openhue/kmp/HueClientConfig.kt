package io.openhue.kmp

import io.ktor.client.engine.HttpClientEngine
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Marks the library's configuration builders, so an inner block cannot reach an outer one by accident. */
@DslMarker
@Target(AnnotationTarget.CLASS)
public annotation class HueDsl

/**
 * Settings for [HueClient], [pair] and [resolveBridgeId], set in their trailing `configure` block.
 *
 * The event stream ignores both timeouts for its own request, which stays open for as long as it is collected.
 */
@HueDsl
public class HueClientConfig internal constructor() {
    /** How long to wait for a TCP and TLS connection to the bridge. */
    public var connectTimeout: Duration = 10.seconds

    /**
     * How long a whole request may take, or `null` for no limit. Apart from it, a [HueClient] request that receives
     * nothing for 30 s fails.
     */
    public var requestTimeout: Duration? = null

    /**
     * The Ktor engine to use instead of the platform one, for tests and fakes. With an engine set, the library
     * configures no TLS trust: supplying one opts out of pinning.
     */
    public var engine: HttpClientEngine? = null

    /** Receives the library's log lines. Nothing is logged without one. */
    public var logger: HueLogger? = null

    /**
     * How much to log. Every line has keys masked; bridge ids and hosts appear only at [HueLogLevel.HEADERS] and
     * above.
     */
    public var logLevel: HueLogLevel = HueLogLevel.NONE
}

/** How much the library logs. Each level includes the ones before it. */
public enum class HueLogLevel {
    /** Nothing. */
    NONE,

    /** One line per request with its method, path and status, and event stream connects and drops. */
    INFO,

    /** Adds full URLs and request and response headers, with the app key masked. */
    HEADERS,

    /** Adds request and response bodies, with keys masked. Event stream bodies are never logged. */
    BODY,
}

/** Receives log lines from the library. [level] is the level the line belongs to. */
public fun interface HueLogger {
    public fun log(level: HueLogLevel, message: String)
}

package io.openhue.kmp

import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.request
import io.ktor.http.Headers
import io.ktor.http.HttpMethod

private const val MASK = "<redacted>"
private val KEY_HEADER = Regex("""(?i)(hue-application-key\s*[:=]\s*)\S+""")
private val KEY_FIELDS = Regex("""("(?:username|clientkey|appKey|clientKey)"\s*:\s*)"(?:[^"\\]|\\.)*"""")

/**
 * The one place log text is cleaned: [secrets] (the client's known keys) are replaced wherever they appear, then the
 * `hue-application-key` header value and the JSON fields `username`, `clientkey`, `appKey` and `clientKey`.
 */
internal fun redact(text: String, secrets: Collection<String>): String {
    var out = text
    for (secret in secrets) if (secret.isNotEmpty()) out = out.replace(secret, MASK)
    out = KEY_HEADER.replace(out) { "${it.groupValues[1]}$MASK" }
    return KEY_FIELDS.replace(out) { "${it.groupValues[1]}\"$MASK\"" }
}

/** Library-owned logging: every line goes through [redact] before it reaches [logger]. */
internal class HueLog(
    private val logger: HueLogger?,
    private val level: HueLogLevel,
    secrets: List<String?> = emptyList(),
) {
    private val secrets = secrets.filterNotNull().filter { it.isNotEmpty() }

    fun enabled(at: HueLogLevel): Boolean = logger != null && level != HueLogLevel.NONE && at <= level

    fun log(at: HueLogLevel, message: () -> String) {
        if (enabled(at)) logger?.log(at, redact(message()))
    }

    fun redact(text: String): String = redact(text, secrets)

    /** Logs one finished exchange: the status line at INFO, URL and headers at HEADERS, bodies at BODY. */
    fun exchange(method: HttpMethod, path: String, response: HttpResponse, requestBody: String?, responseBody: String) {
        log(HueLogLevel.INFO) { "${method.value} $path -> ${response.status.value}" }
        if (!enabled(HueLogLevel.HEADERS)) return
        val url = response.request.url
        log(HueLogLevel.HEADERS) { "--> ${method.value} $url" }
        headers(response.request.headers)
        requestBody?.let { body -> log(HueLogLevel.BODY) { body } }
        log(HueLogLevel.HEADERS) { "<-- ${response.status.value} ${method.value} $url" }
        headers(response.headers)
        log(HueLogLevel.BODY) { responseBody }
    }

    /** Logs a request that ended in [failure], with its path only so that no host reaches INFO. */
    fun failure(method: HttpMethod, path: String, failure: Throwable) {
        log(HueLogLevel.INFO) { "${method.value} $path failed: ${failure::class.simpleName}: ${failure.message}" }
    }

    private fun headers(headers: Headers) {
        headers.forEach { name, values -> log(HueLogLevel.HEADERS) { "$name: ${values.joinToString(", ")}" } }
    }

    companion object {
        val Disabled: HueLog = HueLog(null, HueLogLevel.NONE)
    }
}

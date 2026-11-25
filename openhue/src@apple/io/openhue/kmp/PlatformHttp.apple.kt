@file:MustUseReturnValues
@file:OptIn(ExperimentalForeignApi::class)

package io.openhue.kmp

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.darwin.Darwin
import io.openhue.kmp.tls.handleBridgeChallenge
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.convert

internal actual fun platformHttpClient(
    pinnedId: PinnedBridgeId,
    anchorsPem: List<String>,
    configure: HttpClientConfig<*>.() -> Unit,
): HttpClient = HttpClient(Darwin) {
    engine {
        handleChallenge { _, _, challenge, completionHandler ->
            // Ktor's shared Apple metadata types the disposition as Int, the platform's as Long: convert, not pass.
            handleBridgeChallenge(challenge, { pinnedId.verify(it, anchorsPem) }) { disposition, credential ->
                completionHandler(disposition.convert(), credential)
            }
        }
    }
    configure()
}

package io.openhue.kmp.syncbox

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig

internal expect fun platformSyncBoxClient(pin: CertificatePin, configure: HttpClientConfig<*>.() -> Unit): HttpClient

internal expect fun sha256Hex(der: ByteArray): String

@file:MustUseReturnValues
@file:OptIn(ExperimentalForeignApi::class)

package io.openhue.kmp.discovery

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.toKString
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import platform.Network.nw_browse_descriptor_create_bonjour_service
import platform.Network.nw_browse_descriptor_set_include_txt_record
import platform.Network.nw_browse_result_change_result_added
import platform.Network.nw_browse_result_copy_endpoint
import platform.Network.nw_browse_result_copy_txt_record_object
import platform.Network.nw_browse_result_get_changes
import platform.Network.nw_browse_result_t
import platform.Network.nw_browser_cancel
import platform.Network.nw_browser_create
import platform.Network.nw_browser_set_browse_results_changed_handler
import platform.Network.nw_browser_set_queue
import platform.Network.nw_browser_set_state_changed_handler
import platform.Network.nw_browser_start
import platform.Network.nw_browser_state_failed
import platform.Network.nw_connection_cancel
import platform.Network.nw_connection_copy_current_path
import platform.Network.nw_connection_create
import platform.Network.nw_connection_set_queue
import platform.Network.nw_connection_set_state_changed_handler
import platform.Network.nw_connection_start
import platform.Network.nw_connection_state_failed
import platform.Network.nw_connection_state_ready
import platform.Network.nw_connection_state_waiting
import platform.Network.nw_connection_t
import platform.Network.nw_endpoint_copy_address_string
import platform.Network.nw_endpoint_get_port
import platform.Network.nw_endpoint_t
import platform.Network.nw_error_get_error_code
import platform.Network.nw_ip_options_set_version
import platform.Network.nw_ip_version_4
import platform.Network.nw_parameters_copy_default_protocol_stack
import platform.Network.nw_parameters_create
import platform.Network.nw_path_copy_effective_remote_endpoint
import platform.Network.nw_protocol_stack_copy_internet_protocol
import platform.Network.nw_protocol_stack_set_transport_protocol
import platform.Network.nw_tcp_create_options
import platform.Network.nw_txt_record_access_key
import platform.Network.nw_txt_record_find_key_non_empty_value
import platform.darwin.dispatch_async
import platform.darwin.dispatch_queue_create
import platform.darwin.dispatch_queue_t
import platform.posix.free
import kotlin.time.Duration

internal actual fun mdnsBridges(timeout: Duration): Flow<DiscoveredBridge> = callbackFlow {
    val queue = dispatch_queue_create("io.openhue.kmp.mdns", null)
    val descriptor = nw_browse_descriptor_create_bonjour_service(HUE_SERVICE_TYPE, "local.")
    nw_browse_descriptor_set_include_txt_record(descriptor, true)
    val browser = nw_browser_create(descriptor, nw_parameters_create())
    val connections = mutableListOf<nw_connection_t>() // touched only on queue
    nw_browser_set_queue(browser, queue)
    nw_browser_set_browse_results_changed_handler(browser) { old, new, _ ->
        val added = nw_browse_result_get_changes(old, new) and nw_browse_result_change_result_added.toULong() != 0uL
        val id = if (added) bridgeId(new) else null
        if (id != null) {
            connections += resolveAddress(nw_browse_result_copy_endpoint(new), queue) { host, port ->
                trySend(DiscoveredBridge(id, host, port, DiscoveredBridge.Source.MDNS))
            }
        }
    }
    nw_browser_set_state_changed_handler(browser) { state, error ->
        if (state == nw_browser_state_failed) {
            close(IllegalStateException("NWBrowser failed: error ${error?.let { nw_error_get_error_code(it) }}"))
        }
    }
    nw_browser_start(browser)
    launch {
        delay(timeout)
        close()
    }
    awaitClose {
        dispatch_async(queue) {
            nw_browser_cancel(browser)
            connections.forEach { nw_connection_cancel(it) }
        }
    }
}

private fun bridgeId(result: nw_browse_result_t): String? {
    val txt = nw_browse_result_copy_txt_record_object(result) ?: return null
    var id: String? = null
    nw_txt_record_access_key(txt, "bridgeid") { _, found, value, length ->
        if (found == nw_txt_record_find_key_non_empty_value && value != null) {
            id = value.reinterpret<ByteVar>().readBytes(length.toInt()).decodeToString()
        }
        true
    }
    return id
}

/**
 * A Bonjour endpoint names a service, not an address: open a plain TCP connection over IPv4 and read the address
 * it reached, then close it. Nothing is sent.
 */
private fun resolveAddress(
    endpoint: nw_endpoint_t,
    queue: dispatch_queue_t,
    onResolved: (host: String, port: Int) -> Unit,
): nw_connection_t {
    // Built up from empty parameters: the NW_PARAMETERS_DISABLE_PROTOCOL sentinel loses its identity crossing
    // Kotlin/Native's block bridging, so nw_parameters_create_secure_tcp would still run TLS.
    val parameters = nw_parameters_create()
    val stack = nw_parameters_copy_default_protocol_stack(parameters)
    nw_protocol_stack_set_transport_protocol(stack, nw_tcp_create_options())
    nw_ip_options_set_version(nw_protocol_stack_copy_internet_protocol(stack), nw_ip_version_4)
    val connection = nw_connection_create(endpoint, parameters)
    nw_connection_set_queue(connection, queue)
    nw_connection_set_state_changed_handler(connection) { state, _ ->
        when (state) {
            nw_connection_state_ready -> {
                val remote = nw_path_copy_effective_remote_endpoint(nw_connection_copy_current_path(connection))
                val address = nw_endpoint_copy_address_string(remote)
                if (address != null) {
                    onResolved(address.toKString(), nw_endpoint_get_port(remote).toInt())
                    free(address)
                }
                nw_connection_cancel(connection)
            }

            nw_connection_state_waiting, nw_connection_state_failed -> nw_connection_cancel(connection)
            else -> Unit
        }
    }
    nw_connection_start(connection)
    return connection
}

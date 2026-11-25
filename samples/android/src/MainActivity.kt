package io.openhue.kmp.sample

import android.app.Activity
import android.os.Bundle
import android.util.Log
import android.widget.TextView
import io.openhue.kmp.AppCredentials
import io.openhue.kmp.BridgeAddress
import io.openhue.kmp.BridgeTrustException
import io.openhue.kmp.HueApiException
import io.openhue.kmp.HueClient
import io.openhue.kmp.StoredBridge
import io.openhue.kmp.credentials.AndroidKeystoreCredentialStore
import io.openhue.kmp.resolveBridgeId
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import javax.net.ssl.SSLPeerUnverifiedException

/**
 * On-device check of the library's bridge TLS trust through the real OkHttp engine on Android.
 * Needs no app key: launch with `--es host <ip> --es bridgeId <id>`; results go to logcat tag `openhue-live`.
 */
class MainActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val view = TextView(this).also { setContentView(it) }
        when (intent.getStringExtra("mode")) {
            "store-save" -> {
                scope.launch { report(view, storeSave()) }
                return
            }

            "store-verify" -> {
                scope.launch { report(view, storeVerify()) }
                return
            }
        }
        val host = intent.getStringExtra("host")
        val bridgeId = intent.getStringExtra("bridgeId")
        if (host == null || bridgeId == null) {
            report(view, "LIVE-ANDROID-SKIPPED: launch with --es host <ip> --es bridgeId <id>")
            return
        }
        scope.launch { report(view, runChecks(host, bridgeId)) }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    // Two launches with a process kill in between: the first stores a dummy credential through the Android Keystore,
    // the second (a new process) must read it back, find no plaintext in the file, and delete it.
    private suspend fun storeSave(): String = runCatching {
        AndroidKeystoreCredentialStore(this).save(SELFTEST_BRIDGE)
        "STORE-SAVED"
    }.getOrElse { "LIVE-ANDROID-STORE-FAIL: save threw ${it::class.simpleName}" }

    private suspend fun storeVerify(): String = runCatching {
        val store = AndroidKeystoreCredentialStore(this)
        val loaded = store.load(SELFTEST_BRIDGE.bridgeId)
        val file = File(noBackupFilesDir, "openhue-credentials.json")
        val plaintext = file.exists() && SELFTEST_BRIDGE.credentials.appKey in file.readText()
        store.delete(SELFTEST_BRIDGE.bridgeId)
        when {
            loaded != SELFTEST_BRIDGE -> "LIVE-ANDROID-STORE-FAIL: stored entry did not survive the restart"
            plaintext -> "LIVE-ANDROID-STORE-FAIL: the key is in the file in the clear"
            store.load(SELFTEST_BRIDGE.bridgeId) != null -> "LIVE-ANDROID-STORE-FAIL: delete left the entry"
            else -> "LIVE-ANDROID-STORE-OK"
        }
    }.getOrElse { "LIVE-ANDROID-STORE-FAIL: verify threw ${it::class.simpleName}" }

    private suspend fun runChecks(host: String, bridgeId: String): String {
        val failures = mutableListOf<String>()

        val resolved = runCatching { resolveBridgeId(host) }
        val resolvedId = resolved.getOrNull()
        when {
            resolvedId == null -> failures += "resolveBridgeId threw ${resolved.exceptionOrNull()}"
            !resolvedId.equals(bridgeId, ignoreCase = true) -> failures += "resolveBridgeId returned a different id"
            else -> log("chain-only resolveBridgeId matched the expected bridge id")
        }

        // A bogus key still gets an HTTP answer from the bridge, which only happens after the pinned handshake passed.
        val pinned = runCatching {
            HueClient(BridgeAddress(host, bridgeId = bridgeId), "openhue-kmp-invalid-key").use { it.bridges.list() }
        }
        when (val error = pinned.exceptionOrNull()) {
            null -> log("pinned client got a bridge list with a bogus key (bridge accepted it)")
            is HueApiException -> log("pinned handshake ok; bridge answered HTTP ${error.status}")
            else -> failures += "pinned client failed before HTTP: $error"
        }

        val wrong = runCatching {
            HueClient(
                BridgeAddress(host, bridgeId = "0017880000000000"),
                "openhue-kmp-invalid-key"
            ).use { it.bridges.list() }
        }
        val wrongError = wrong.exceptionOrNull()
        when {
            wrongError == null || wrongError is HueApiException -> failures += "client pinned to a wrong bridge id reached HTTP"
            wrongError is BridgeTrustException && wrongError.causes().any { it is SSLPeerUnverifiedException } ->
                log("wrong bridge id rejected by the bridge-id check in the TLS handshake")

            else -> failures += "wrong bridge id failed, but not on the bridge-id check: $wrongError"
        }

        return if (failures.isEmpty()) "LIVE-ANDROID-OK" else "LIVE-ANDROID-FAIL: ${failures.joinToString("; ")}"
    }

    private fun Throwable.causes(): Sequence<Throwable> = generateSequence(this) { it.cause }

    private fun report(view: TextView, line: String) {
        log(line)
        runOnUiThread { view.text = line }
    }

    private fun log(line: String) {
        Log.i("openhue-live", line)
    }
}

private val SELFTEST_BRIDGE =
    StoredBridge(
        "0017880000abcdef",
        "192.0.2.10",
        443,
        AppCredentials("selftest-app-key-not-real", "selftest-client-key")
    )

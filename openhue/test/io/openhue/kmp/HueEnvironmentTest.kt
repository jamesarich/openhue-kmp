package io.openhue.kmp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull

class HueEnvironmentTest {
    private fun env(vararg pairs: Pair<String, String>, files: Map<String, String> = emptyMap()): HueEnvironment? {
        val map = pairs.toMap()
        return HueEnvironment.fromEnv("OPENHUE_", { map[it] }, { files.getValue(it) })
    }

    // Catches a configuration object built from an empty environment, which would shadow the credential store.
    @Test
    fun nothingSetGivesNull() {
        assertNull(env())
    }

    // Catches the defaults: a host alone means port 443, no key, and an id normalized the way stores expect it.
    @Test
    fun hostAndIdParseWithDefaults() {
        val parsed = env("OPENHUE_BRIDGE_HOST" to "192.0.2.10", "OPENHUE_BRIDGE_ID" to "0017880000ABCDEF")!!

        assertEquals(BridgeAddress("192.0.2.10", 443, "0017880000abcdef"), parsed.toBridgeAddress())
        assertNull(parsed.toCredentials())
    }

    // Catches a typo in the port silently falling back to 443 and connecting somewhere unintended.
    @Test
    fun badPortIsRejected() {
        assertFailsWith<IllegalArgumentException> { env("OPENHUE_BRIDGE_PORT" to "443x") }
        assertFailsWith<IllegalArgumentException> { env("OPENHUE_BRIDGE_PORT" to "70000") }
    }

    // Catches a key read from the environment instead of the file it points to, or kept with its trailing newline.
    @Test
    fun keyFileIsReadAndTrimmed() {
        val parsed = env(
            "OPENHUE_BRIDGE_HOST" to "192.0.2.10",
            "OPENHUE_APP_KEY_FILE" to "/run/secrets/app-key",
            files = mapOf("/run/secrets/app-key" to "file-app-key\n"),
        )!!

        assertEquals(AppCredentials("file-app-key", null), parsed.toCredentials())
    }

    // Catches an ambiguous configuration where one source silently wins over the other.
    @Test
    fun keyAndKeyFileTogetherAreRejected() {
        assertFailsWith<IllegalArgumentException> {
            env("OPENHUE_APP_KEY" to "a", "OPENHUE_APP_KEY_FILE" to "/run/secrets/app-key")
        }
    }

    // Catches keys printed in a log line or crash report through toString.
    @Test
    fun toStringRedactsKeys() {
        val text = env("OPENHUE_APP_KEY" to "secret-app-key", "OPENHUE_CLIENT_KEY" to "secret-client-key").toString()

        assertFalse("secret-app-key" in text)
        assertFalse("secret-client-key" in text)
    }
}

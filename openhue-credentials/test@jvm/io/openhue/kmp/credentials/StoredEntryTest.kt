package io.openhue.kmp.credentials

import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class StoredEntryTest {
    // Catches a decoding error that quotes the stored JSON: the store attaches it as the cause of the exception an
    // app logs, and the JSON holds the app key.
    @Test
    fun decodingErrorsNeverQuoteTheKeys() {
        val text = """[{"bridgeId":"0017880000abcdef","host":"192.0.2.10","port":"not-a-number","appKey":"SECRET-APP-KEY"}]"""

        val error = assertFailsWith<SerializationException> {
            StoreJson.decodeFromString(ListSerializer(StoredEntry.serializer()), text)
        }

        assertFalse(generateSequence<Throwable>(error) { it.cause }.any { "SECRET-APP-KEY" in it.message.orEmpty() })
    }
}

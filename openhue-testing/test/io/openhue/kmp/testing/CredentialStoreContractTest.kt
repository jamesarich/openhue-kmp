package io.openhue.kmp.testing

import io.openhue.kmp.AppCredentials
import io.openhue.kmp.EnvironmentCredentialStore
import io.openhue.kmp.HueCredentialStore
import io.openhue.kmp.HueCredentialStoreException
import io.openhue.kmp.HueEnvironment
import io.openhue.kmp.InMemoryCredentialStore
import io.openhue.kmp.StoredBridge
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class CredentialStoreContractTest {
    // Catches the in-memory store breaking the contract that connectToBridge and custom stores are written against.
    @Test
    fun inMemoryStoreMeetsContract() = runTest {
        verifyCredentialStoreContract(InMemoryCredentialStore())
    }

    // Catches the contract check passing a store that loses entries, which would make it worthless to custom stores.
    @Test
    fun contractRejectsStoreThatForgets() = runTest {
        val forgetful = object : HueCredentialStore by InMemoryCredentialStore() {
            override suspend fun save(bridge: StoredBridge) = Unit
        }

        assertFailsWith<AssertionError> { verifyCredentialStoreContract(forgetful) }
    }

    // Catches the environment store pairing over a revoked key: it must refuse writes and deletes.
    @Test
    fun environmentStoreIsReadOnly() = runTest {
        val environment = HueEnvironment(host = "192.0.2.10", bridgeId = "0017880000ABCDEF", appKey = "env-app-key")
        val store = EnvironmentCredentialStore(environment)

        assertEquals(
            listOf(StoredBridge("0017880000abcdef", "192.0.2.10", 443, AppCredentials("env-app-key", null))),
            store.list()
        )
        val denied = assertFailsWith<HueCredentialStoreException> { store.delete("0017880000abcdef") }
        assertEquals(HueCredentialStoreException.Reason.Denied, denied.reason)
        assertFailsWith<HueCredentialStoreException> { store.save(store.list().single()) }
    }

    // Catches an environment without a bridge id yielding no credentials, so connect would try to pair and fail.
    @Test
    fun environmentStoreWithoutIdAnswersForResolvedId() = runTest {
        val store = EnvironmentCredentialStore(HueEnvironment(host = "192.0.2.10", appKey = "env-app-key"))

        assertEquals(emptyList(), store.list())
        assertEquals("env-app-key", store.load("0017880000abcdef")?.credentials?.appKey)
    }
}


package io.openhue.kmp.credentials

import io.openhue.kmp.AppCredentials
import io.openhue.kmp.HueCredentialStoreException
import io.openhue.kmp.StoredBridge
import io.openhue.kmp.testing.verifyCredentialStoreContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assumptions.assumeFalse
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.createTempDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class FileCredentialStoreTest {
    private val root: Path = createTempDirectory("openhue-credentials")
    private val file: Path = root.resolve("config").resolve("credentials.json")
    private val bridge = StoredBridge("0017880000abcdef", "192.0.2.10", 443, AppCredentials("file-app-key", null))

    @AfterTest
    fun cleanUp() {
        root.toFile().deleteRecursively()
    }

    // Catches the file store breaking the contract connectToBridge relies on.
    @Test
    fun meetsContract() = runTest {
        verifyCredentialStoreContract(FileCredentialStore(file))
    }

    // Catches a store file or directory that other users on the machine can read.
    @Test
    fun fileIsOwnerOnlyInOwnerOnlyDirectory() = runTest {
        FileCredentialStore(file).save(bridge)

        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))
        assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file.parent)))
    }

    // Catches the store reading or overwriting a file other users can already read, instead of refusing.
    @Test
    fun refusesWorldReadableFile() = runTest {
        Files.createDirectories(file.parent)
        file.writeText("[]")
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r--r--"))

        val error = assertFailsWith<HueCredentialStoreException> { FileCredentialStore(file).save(bridge) }
        assertEquals(HueCredentialStoreException.Reason.Denied, error.reason)
    }

    // Catches the store following a symlink that points its writes somewhere else.
    @Test
    fun refusesSymlink() = runTest {
        Files.createDirectories(file.parent)
        val target = root.resolve("elsewhere.json").also { it.writeText("[]") }
        Files.createSymbolicLink(file, target)

        assertFailsWith<HueCredentialStoreException> { FileCredentialStore(file).list() }
    }

    // Catches a write that leaves a temporary copy of the keys next to the store. The empty lock file is the only
    // other file the store keeps.
    @Test
    fun writeLeavesNoTemporaryFile() = runTest {
        val store = FileCredentialStore(file)
        store.save(bridge)
        store.save(bridge.copy(host = "192.0.2.11"))

        val lock = file.resolveSibling(".credentials.json.lock")
        assertEquals(setOf(file, lock), file.parent.listDirectoryEntries().toSet())
        assertEquals(0L, Files.size(lock))
    }

    // Catches two stores on one file (two processes pairing different bridges) overwriting each other's entries:
    // each save reads the file, adds one bridge and replaces it, so unserialized writers lose updates.
    @Test
    fun concurrentStoresKeepEveryEntry() = runBlocking {
        val first = FileCredentialStore(file)
        val second = FileCredentialStore(file)

        coroutineScope {
            repeat(COUNT) { index ->
                launch(Dispatchers.IO) { first.save(bridge.copy(bridgeId = "a$index")) }
                launch(Dispatchers.IO) { second.save(bridge.copy(bridgeId = "b$index")) }
            }
        }

        assertEquals(2 * COUNT, FileCredentialStore(file).list().size)
    }

    // Catches a failed write destroying what was stored before it.
    @Test
    fun failedWriteKeepsOldContent() = runTest {
        val store = FileCredentialStore(file)
        store.save(bridge)
        val before = file.readText()
        file.parent.toFile().setWritable(false)
        try {
            // Root ignores directory permissions (some containers run as root), so the write can't fail there.
            assumeFalse(Files.isWritable(file.parent), "directory is still writable, likely running as root")
            assertFailsWith<HueCredentialStoreException> { store.save(bridge.copy(host = "192.0.2.11")) }
        } finally {
            file.parent.toFile().setWritable(true)
        }

        assertEquals(before, file.readText())
        assertTrue(store.load(bridge.bridgeId) == bridge)
    }

    // Catches unreadable store content being treated as an empty store, which would silently re-pair.
    @Test
    fun corruptFileIsReported() = runTest {
        FileCredentialStore(file).save(bridge)
        file.writeText("{not json")

        val error = assertFailsWith<HueCredentialStoreException> { FileCredentialStore(file).list() }
        assertEquals(HueCredentialStoreException.Reason.Corrupted, error.reason)
    }

    // Catches a corrupt file blocking recovery: deleting the entry and saving fresh credentials must replace it.
    @Test
    fun corruptFileIsReplacedOnWrite() = runTest {
        val store = FileCredentialStore(file)
        store.save(bridge)
        file.writeText("{not json")

        store.delete(bridge.bridgeId)
        store.save(bridge)
        assertEquals(listOf(bridge), store.list())
    }

    // Catches recovery destroying the keys a corrupt file still holds: connectToBridge deletes the entry on Corrupted,
    // and that rewrite would otherwise drop every stored bridge with no copy left to repair.
    @Test
    fun corruptFileIsKeptAsideOwnerOnly() = runTest {
        val store = FileCredentialStore(file)
        val aside = file.resolveSibling("credentials.json.corrupt")
        store.save(bridge)
        val first = """[{"bridgeId":"${bridge.bridgeId}","host":"192.0.2.10","port":"x","appKey":"file-app-key"}]"""
        file.writeText(first)

        store.delete(bridge.bridgeId)
        assertEquals(first, aside.readText())
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(aside)))
        assertEquals(emptyList(), store.list())

        file.writeText("{not json")
        store.save(bridge)
        assertEquals("{not json", aside.readText())
        assertEquals(listOf(bridge), store.list())
    }

    private companion object {
        const val COUNT = 20
    }
}

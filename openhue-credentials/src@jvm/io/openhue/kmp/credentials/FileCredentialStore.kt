package io.openhue.kmp.credentials

import io.openhue.kmp.HueCredentialStore
import io.openhue.kmp.HueCredentialStoreException
import io.openhue.kmp.HueCredentialStoreException.Reason
import io.openhue.kmp.StoredBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.AclEntry
import java.nio.file.attribute.AclEntryPermission
import java.nio.file.attribute.AclEntryType
import java.nio.file.attribute.AclFileAttributeView
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions

/**
 * Stores credentials in one JSON file that only the current user can read: mode `600` in a `700` directory on POSIX
 * systems, an owner-only ACL on Windows. The file is not encrypted; its protection is the file system's.
 *
 * Writes go to a temporary file in the same directory that is created owner-only, then replace the store atomically.
 * The store refuses a symlinked file or one that other users can read, with [Reason.Denied]. On a file system with
 * neither POSIX permissions nor ACLs it refuses to write unless [allowInsecurePermissions] is set. A file that does not
 * parse is reported as [Reason.Corrupted]; the next write keeps it beside the store as `<name>.corrupt`, replacing any
 * earlier one, so the keys it holds can still be recovered by hand.
 */
public class FileCredentialStore(
    private val path: Path = defaultCredentialsPath(),
    private val allowInsecurePermissions: Boolean = false,
) : HueCredentialStore {
    private val mutex = Mutex()

    override suspend fun list(): List<StoredBridge> = locked { read().map { it.toStoredBridge() } }

    override suspend fun load(bridgeId: String): StoredBridge? =
        locked { read().firstOrNull { it.bridgeId == bridgeId }?.toStoredBridge() }

    override suspend fun save(bridge: StoredBridge) {
        locked {
            val entries = readForWrite()
            if (entries == null) setAsideCorrupt()
            write(entries.orEmpty().filterNot { it.bridgeId == bridge.bridgeId } + StoredEntry.of(bridge))
        }
    }

    override suspend fun delete(bridgeId: String) {
        locked {
            val entries = readForWrite()
            if (entries == null || entries.any { it.bridgeId == bridgeId }) {
                if (entries == null) setAsideCorrupt()
                write(entries.orEmpty().filterNot { it.bridgeId == bridgeId })
            }
        }
    }

    /**
     * The entries to rewrite, or `null` when the file cannot be parsed: writing then replaces it, so recovery works,
     * after [setAsideCorrupt] keeps the old file.
     */
    private fun readForWrite(): List<StoredEntry>? = try {
        read()
    } catch (e: HueCredentialStoreException) {
        if (e.reason != Reason.Corrupted) throw e
        null
    }

    /** Renames the unparseable store to `<name>.corrupt`; a same-directory rename keeps its owner-only mode. */
    private fun setAsideCorrupt() {
        try {
            Files.move(
                path,
                path.resolveSibling("${path.fileName}.corrupt"),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (e: IOException) {
            throw HueCredentialStoreException(Reason.IO, cause = e)
        }
    }

    private suspend fun <T> locked(block: () -> T): T = withContext(Dispatchers.IO) { mutex.withLock { block() } }

    private fun read(): List<StoredEntry> {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return emptyList()
        checkSafe(path)
        val text = try {
            Files.readString(path)
        } catch (e: IOException) {
            throw HueCredentialStoreException(Reason.IO, cause = e)
        }
        return try {
            StoreJson.decodeFromString(ListSerializer(StoredEntry.serializer()), text)
        } catch (e: IllegalArgumentException) {
            // Includes SerializationException.
            throw HueCredentialStoreException(Reason.Corrupted, cause = e)
        }
    }

    private fun write(entries: List<StoredEntry>) {
        val directory = path.toAbsolutePath().parent
        val text = StoreJson.encodeToString(ListSerializer(StoredEntry.serializer()), entries)
        try {
            ensureDirectory(directory)
            if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) checkSafe(path)
            val temp = createOwnerOnlyFile(directory)
            try {
                FileChannel.open(temp, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING).use { channel ->
                    channel.write(java.nio.ByteBuffer.wrap(text.toByteArray(Charsets.UTF_8)))
                    channel.force(true)
                }
                Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } finally {
                Files.deleteIfExists(temp)
            }
        } catch (e: IOException) {
            throw HueCredentialStoreException(Reason.IO, cause = e)
        }
    }

    private fun ensureDirectory(directory: Path) {
        if (Files.isDirectory(directory)) return
        if (posix(directory)) {
            Files.createDirectories(directory, PosixFilePermissions.asFileAttribute(OWNER_DIRECTORY))
        } else {
            Files.createDirectories(directory)
            restrictWithAcl(directory)
        }
    }

    private fun createOwnerOnlyFile(directory: Path): Path {
        repeat(TEMP_ATTEMPTS) { attempt ->
            val candidate = directory.resolve(".${path.fileName}.${ProcessHandle.current().pid()}.$attempt.tmp")
            try {
                return if (posix(directory)) {
                    Files.createFile(candidate, PosixFilePermissions.asFileAttribute(OWNER_FILE))
                } else {
                    Files.createFile(candidate).also { restrictWithAcl(it) }
                }
            } catch (_: FileAlreadyExistsException) {
                // Another writer left a temp file with this name; try the next one.
            }
        }
        throw HueCredentialStoreException(Reason.IO)
    }

    private fun restrictWithAcl(target: Path) {
        val view = Files.getFileAttributeView(target, AclFileAttributeView::class.java)
        if (view == null) {
            if (!allowInsecurePermissions) throw HueCredentialStoreException(Reason.Denied)
            return
        }
        val owner = view.owner
        view.acl = listOf(
            AclEntry.newBuilder()
                .setType(AclEntryType.ALLOW)
                .setPrincipal(owner)
                .setPermissions(AclEntryPermission.entries.toSet())
                .build(),
        )
    }

    private fun checkSafe(file: Path) {
        val unsafe = Files.isSymbolicLink(file) || (posix(file) && permissionsOf(file).any { it in GROUP_OR_OTHER })
        if (unsafe) throw HueCredentialStoreException(Reason.Denied)
    }

    private fun permissionsOf(file: Path): Set<PosixFilePermission> = try {
        Files.getPosixFilePermissions(file, LinkOption.NOFOLLOW_LINKS)
    } catch (e: IOException) {
        throw HueCredentialStoreException(Reason.IO, cause = e)
    }

    private fun posix(target: Path): Boolean {
        val probe = generateSequence(target) { it.parent }.firstOrNull { Files.exists(it) } ?: target
        return Files.getFileAttributeView(probe, PosixFileAttributeView::class.java) != null
    }

    private companion object {
        const val TEMP_ATTEMPTS = 8
        val OWNER_FILE: Set<PosixFilePermission> = PosixFilePermissions.fromString("rw-------")
        val OWNER_DIRECTORY: Set<PosixFilePermission> = PosixFilePermissions.fromString("rwx------")
        val GROUP_OR_OTHER: Set<PosixFilePermission> = setOf(
            PosixFilePermission.GROUP_READ,
            PosixFilePermission.GROUP_WRITE,
            PosixFilePermission.GROUP_EXECUTE,
            PosixFilePermission.OTHERS_READ,
            PosixFilePermission.OTHERS_WRITE,
            PosixFilePermission.OTHERS_EXECUTE,
        )
    }
}

/** `$XDG_CONFIG_HOME/openhue-kmp/credentials.json`, falling back to `~/.config/openhue-kmp/credentials.json`. */
public fun defaultCredentialsPath(): Path {
    val base = System.getenv("XDG_CONFIG_HOME")?.takeIf { it.isNotBlank() }?.let { Paths.get(it) }
        ?: Paths.get(System.getProperty("user.home"), ".config")
    return base.resolve("openhue-kmp").resolve("credentials.json")
}

@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package io.openhue.kmp.credentials

import io.openhue.kmp.HueCredentialStoreException
import io.openhue.kmp.HueCredentialStoreException.Reason
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFRetain
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.CFTypeRef
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSData
import platform.Foundation.create
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.SecItemUpdate
import platform.Security.errSecDuplicateItem
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitAll
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecReturnAttributes
import platform.Security.kSecReturnData
import platform.Security.kSecValueData
import platform.posix.memcpy
import kotlin.experimental.ExperimentalNativeApi

/** [KeychainBackend] on the Security framework's `SecItem` calls. */
internal object SecItemKeychainBackend : KeychainBackend {
    override fun accounts(service: String): List<String> {
        val (status, result) = copyMatching(
            kSecClass to kSecClassGenericPassword,
            kSecAttrService to service,
            kSecMatchLimit to kSecMatchLimitAll,
            kSecReturnAttributes to kCFBooleanTrue,
        )
        if (status == errSecItemNotFound) return emptyList()
        check(status)
        val accountKey = CFBridgingRelease(CFRetain(kSecAttrAccount))
        return (result as? List<*>).orEmpty().mapNotNull { item -> (item as? Map<*, *>)?.get(accountKey) as? String }
    }

    override fun read(service: String, account: String): ByteArray? {
        val (status, result) = copyMatching(
            kSecClass to kSecClassGenericPassword,
            kSecAttrService to service,
            kSecAttrAccount to account,
            kSecMatchLimit to kSecMatchLimitOne,
            kSecReturnData to kCFBooleanTrue,
        )
        if (status == errSecItemNotFound) return null
        check(status)
        return (result as? NSData)?.toByteArray() ?: throw HueCredentialStoreException(Reason.Corrupted)
    }

    override fun write(service: String, account: String, data: ByteArray) {
        val value = data.toNSData()
        val item = mutableListOf<Pair<CFStringRef?, Any?>>(
            kSecClass to kSecClassGenericPassword,
            kSecAttrService to service,
            kSecAttrAccount to account,
            kSecValueData to value,
        )
        if (isIos()) item += kSecAttrAccessible to kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        val added = withQuery(item) { SecItemAdd(it, null) }
        if (added != errSecDuplicateItem) return check(added)
        val updated = withQuery(itemQuery(service, account)) { query ->
            withQuery(listOf(kSecValueData to value)) { changes -> SecItemUpdate(query, changes) }
        }
        check(updated)
    }

    override fun delete(service: String, account: String) {
        val status = withQuery(itemQuery(service, account)) { SecItemDelete(it) }
        if (status != errSecItemNotFound) check(status)
    }

    private fun itemQuery(service: String, account: String): List<Pair<CFStringRef?, Any?>> =
        listOf(kSecClass to kSecClassGenericPassword, kSecAttrService to service, kSecAttrAccount to account)

    private fun copyMatching(vararg pairs: Pair<CFStringRef?, Any?>): Pair<Int, Any?> =
        withQuery(pairs.toList()) { query ->
            memScoped {
                val out = alloc<CFTypeRefVar>().apply { value = null }
                val status = SecItemCopyMatching(query, out.ptr)
                status to CFBridgingRelease(out.value)
            }
        }

    /**
     * Builds a CF dictionary from [pairs], runs [block] with it, then releases it. Values are CF constants, Kotlin
     * strings or [NSData]; the dictionary retains what it holds, so the values bridged here are released afterwards.
     */
    private inline fun <T> withQuery(pairs: List<Pair<CFStringRef?, Any?>>, block: (CFMutableDictionaryRef?) -> T): T {
        val dictionary = CFDictionaryCreateMutable(
            null,
            pairs.size.toLong(),
            kCFTypeDictionaryKeyCallBacks.ptr,
            kCFTypeDictionaryValueCallBacks.ptr,
        )
        val bridged = mutableListOf<CFTypeRef?>()
        try {
            for ((key, value) in pairs) {
                val cfValue: CFTypeRef? = when (value) {
                    is CPointer<*> -> value
                    is String, is NSData -> CFBridgingRetain(value).also { bridged += it }
                    else -> throw IllegalArgumentException("unsupported keychain query value")
                }
                CFDictionaryAddValue(dictionary, key, cfValue)
            }
            return block(dictionary)
        } finally {
            bridged.forEach { CFRelease(it) }
            CFRelease(dictionary)
        }
    }

    private fun check(status: Int) {
        if (status != errSecSuccess) throw HueCredentialStoreException(Reason.Unavailable, osStatus = status)
    }

    @OptIn(ExperimentalNativeApi::class)
    private fun isIos(): Boolean = Platform.osFamily == OsFamily.IOS
}

private fun NSData.toByteArray(): ByteArray {
    val size = length.toInt()
    val bytes = ByteArray(size)
    if (size > 0) bytes.usePinned { memcpy(it.addressOf(0), this.bytes, length) }
    return bytes
}

private fun ByteArray.toNSData(): NSData =
    if (isEmpty()) NSData() else usePinned { NSData.create(bytes = it.addressOf(0), length = size.toULong()) }

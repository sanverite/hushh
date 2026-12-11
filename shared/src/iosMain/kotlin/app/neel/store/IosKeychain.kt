package app.neel.store

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.CFTypeRef
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanFalse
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
import platform.Security.SecRandomCopyBytes
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecAttrSynchronizable
import platform.Security.kSecAttrSynchronizableAny
import platform.Security.kSecClass
import platform.Security.kSecClassCertificate
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecClassIdentity
import platform.Security.kSecClassInternetPassword
import platform.Security.kSecClassKey
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecRandomDefault
import platform.Security.kSecReturnData
import platform.Security.kSecValueData
import platform.posix.memcpy

/**
 * The data key as a Keychain item (ADR-0006): readable after the first unlock, this device only,
 * never in iCloud or a backup, so relaying works with the screen locked. Before the first unlock
 * after a reboot it can't be read, and [load] says so.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
class IosKeychain : Keystore {
    override fun load(): KeyResult = memScoped {
        val result = alloc<CFTypeRefVar>()
        val status = withQuery(dataKey + listOf(kSecReturnData to kCFBooleanTrue, kSecMatchLimit to kSecMatchLimitOne)) {
            SecItemCopyMatching(it, result.ptr)
        }
        when (status) {
            errSecSuccess -> KeyResult.Present((CFBridgingRelease(result.value) as NSData).toByteArray())
            errSecItemNotFound -> KeyResult.Absent
            // errSecInteractionNotAllowed before the first unlock, or anything else: never treat as absent.
            else -> KeyResult.Unavailable
        }
    }

    override fun create(): ByteArray {
        withQuery(dataKey) { SecItemDelete(it) }
        val key = ByteArray(32)
        val random = key.usePinned { SecRandomCopyBytes(kSecRandomDefault, 32u, it.addressOf(0)) }
        check(random == errSecSuccess) { "No random bytes: $random" }
        val data = CFBridgingRetain(key.toNSData())
        val status = try {
            withQuery(
                dataKey + listOf(
                    kSecValueData to data,
                    kSecAttrAccessible to kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
                    kSecAttrSynchronizable to kCFBooleanFalse,
                ),
            ) { SecItemAdd(it, null) }
        } finally {
            CFRelease(data)
        }
        check(status == errSecSuccess) { "Could not save the data key: $status" }
        return key
    }

    /** Deletes every Keychain item the app can reach, of every class, synchronised or not. */
    override fun deleteAll() {
        for (itemClass in listOf(kSecClassGenericPassword, kSecClassInternetPassword, kSecClassKey, kSecClassCertificate, kSecClassIdentity)) {
            withQuery(listOf(kSecClass to itemClass, kSecAttrSynchronizable to kSecAttrSynchronizableAny)) { SecItemDelete(it) }
        }
    }

    /** The data key's item: a generic password, by service and account. */
    private val dataKey get() = listOf(kSecClass to kSecClassGenericPassword, kSecAttrService to SERVICE, kSecAttrAccount to ACCOUNT)

    /** Runs [block] with a CF dictionary of [pairs]; Kotlin strings become CF strings for the call. */
    private fun <T> withQuery(pairs: List<Pair<CFStringRef?, Any?>>, block: (CFDictionaryRef?) -> T): T {
        val query = CFDictionaryCreateMutable(null, pairs.size.toLong(), kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)
        val retained = mutableListOf<CFTypeRef?>()
        try {
            for ((key, value) in pairs) {
                @Suppress("UNCHECKED_CAST")
                val cfValue = if (value is String) CFBridgingRetain(value).also { retained += it } else value as CFTypeRef?
                CFDictionaryAddValue(query, key, cfValue)
            }
            return block(query)
        } finally {
            retained.forEach { CFRelease(it) }
            CFRelease(query)
        }
    }

    private companion object {
        const val SERVICE = "in.swsn.neel"
        const val ACCOUNT = "data-key"
    }
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
private fun ByteArray.toNSData(): NSData = usePinned { NSData.create(bytes = it.addressOf(0), length = size.toULong()) }

@OptIn(ExperimentalForeignApi::class)
private fun NSData.toByteArray(): ByteArray {
    val bytes = ByteArray(length.toInt())
    if (bytes.isNotEmpty()) bytes.usePinned { memcpy(it.addressOf(0), this.bytes, length) }
    return bytes
}

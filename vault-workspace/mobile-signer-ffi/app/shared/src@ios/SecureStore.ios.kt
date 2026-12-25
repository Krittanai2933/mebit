@file:OptIn(ExperimentalForeignApi::class)

package com.mebit.app

import androidx.compose.runtime.Composable
import cnames.structs.__CFArray
import cnames.structs.__CFData
import cnames.structs.__CFDictionary
import com.mebit.ffi.signer.KeyNetwork
import kotlin.coroutines.resume
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.MemScope
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import platform.CoreFoundation.CFArrayGetCount
import platform.CoreFoundation.CFArrayGetValueAtIndex
import platform.CoreFoundation.CFDataCreateWithBytesNoCopy
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionaryGetValue
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFRetain
import platform.CoreFoundation.CFStringCreateWithCString
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.CFTypeRef
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFAllocatorNull
import platform.CoreFoundation.kCFBooleanFalse
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSData
import platform.Foundation.NSDate
import platform.Foundation.NSFileManager
import platform.Foundation.NSLock
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSString
import platform.Foundation.NSThread
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSUserDomainMask
import platform.Foundation.dataWithBytes
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.writeToFile
import platform.LocalAuthentication.LAContext
import platform.LocalAuthentication.LAErrorAppCancel
import platform.LocalAuthentication.LAErrorAuthenticationFailed
import platform.LocalAuthentication.LAErrorBiometryLockout
import platform.LocalAuthentication.LAErrorPasscodeNotSet
import platform.LocalAuthentication.LAErrorSystemCancel
import platform.LocalAuthentication.LAErrorUserCancel
import platform.LocalAuthentication.LAPolicyDeviceOwnerAuthentication
import platform.Security.SecAccessControlCreateWithFlags
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.errSecAuthFailed
import platform.Security.errSecDuplicateItem
import platform.Security.errSecInteractionNotAllowed
import platform.Security.errSecItemNotFound
import platform.Security.errSecNotAvailable
import platform.Security.errSecParam
import platform.Security.errSecSuccess
import platform.Security.errSecUserCanceled
import platform.Security.kSecAccessControlUserPresence
import platform.Security.kSecAttrAccessControl
import platform.Security.kSecAttrAccessibleWhenPasscodeSetThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrCreationDate
import platform.Security.kSecAttrService
import platform.Security.kSecAttrSynchronizable
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitAll
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecReturnAttributes
import platform.Security.kSecReturnData
import platform.Security.kSecUseAuthenticationContext
import platform.Security.kSecValueData
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationState
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_sync

/** The Keychain service every item of testnet's wallet lives under, which stays as it was. */
private const val SERVICE = "com.mebit.app.wallet"

/** [network]'s service. Items are matched by service exactly, so mainnet's are outside an older build's probe, list and delete. */
internal fun walletService(network: KeyNetwork): String = network.alias(SERVICE)

/** The marker file's name under Application Support/mebit: mainnet's sits under `main/`. */
internal fun markerName(network: KeyNetwork): String = network.folder("wallet-marker")

/** What the marker file holds for each marker it can hold. No other marker is ever written. */
private val MARKER_CONTENT = mapOf(Marker.Empty to "empty", Marker.Kept to "kept")

/**
 * True: [KeychainShelf] asks for the owner with LocalAuthentication first and hands the passed context to the Keychain, so the
 * Face ID card shows and blocks on a simulator too, where the Keychain enforces no access control. Setting it to false returns
 * to the Keychain's own sheet, the fallback if an iPhone shows two sheets for one read.
 */
private const val EVALUATE_BEFORE_READ = true

/**
 * The wallets in the iOS Keychain, one place per wallet. Each write is a generic-password item under [SERVICE] in one of the
 * two accounts of [Slot] at its place ([account]), never synchronizable, protected by
 * `SecAccessControl(WhenPasscodeSetThisDeviceOnly, UserPresence)` and never also by `kSecAttrAccessible`, in the default access
 * group with no entitlements file. So the item never syncs, never enters a backup, never leaves this phone, is refused on a
 * phone without a passcode, and the OS owner check runs inside a read.
 *
 * On an iPhone no listing of these items is both silent and useful (2 Nov 2026): a list under a non-interactive LAContext answers
 * errSecInteractionNotAllowed and returns no item, and a list with no context is slow and likely shows a sheet. So every read
 * and write names its accounts and never lists. Only the probe lists, silently, and [probeOutcome] reads that refusal on an
 * unlocked phone as an item that needs its owner.
 *
 * This is the default arrangement. The simulator enforces no access control, so the iPhone decides whether it holds, and
 * each fallback plugs in here without changing anything above [SecureStore]:
 * - if an add or a delete of this item shows a sheet, the writes and reads move to an EC P-256 key pair (the private half
 *   under this access control, the public half in its own item with none) and an ECIES blob in a plain ThisDeviceOnly item;
 * - a read evaluates its LAContext before the Keychain read and hands it in, so the sheet shows on a simulator too; if that
 *   gives two sheets on the iPhone, not one, [EVALUATE_BEFORE_READ] returns to the Keychain's own sheet.
 *
 * One instance and one lock per network and process. Logs nothing.
 */
private class KeychainShelf(override val network: KeyNetwork, private val vaults: KeychainVaults) : SecureShelf {
    private val service = walletService(network)

    /**
     * Taken by every call, so a write's adds and deletes never interleave with another call. A read takes it for its Keychain
     * calls only, never while its owner check's card is up, so the card never blocks a probe or a flush on the main thread.
     */
    private val lock = NSLock()

    /** Which copy each place's two slots hold, as this process counts it. Guarded by [lock]. One per network, because each network has a shelf of its own. */
    private val copies: Map<Place, CopyCounter> = Place.all.associateWith { CopyCounter() }

    private val stores: Map<Place, SecureStore> = Place.all.associateWith { KeychainPlace(it) }

    private val newest: Map<Place, NewestCopy> = Place.all.associateWith { NewestCopy(network, "wallet-copy-${it.number}") }

    /** The slot this process last knew to hold each place's newest copy, so a Replace that finds both taken knows which one to free. Guarded by [lock]. */
    private val lastKnown = mutableMapOf<Place, Slot>()

    /** Application Support/mebit/wallet-marker (testnet) or mebit/main/wallet-marker. Application Support is in backups, which the reinstall rule needs. */
    private val markerFile =
        (NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, true).first() as String) + "/mebit/" + markerName(network)

    override fun store(place: Place): SecureStore = stores.getValue(place)

    /**
     * One owner check and one context for every place, read by name, so no listing is involved. An absent account answers
     * -25300 silently, so this is how the app learns which wallets exist, and it needs no list stored anywhere.
     */
    override suspend fun readEvery(reason: String): EveryRead {
        val context = LAContext().apply { localizedReason = reason }
        ownerPassed(context, reason)?.let { return EveryRead.Refused(it) }
        val read = offTheCaller(context) { Place.all.associateWith { place -> locked { readSlots(place, context) } } }
        return EveryRead.Found(read.filterValues { it != ReadResult.NotFound })
    }

    /** One SecItemDelete of the whole service, the call that already passed on the iPhone. */
    override fun eraseEvery(): Boolean = locked {
        copies.values.forEach { it.advance() }
        delete(service, null).let { it == errSecSuccess || it == errSecItemNotFound }.also { gone -> if (gone) newest.values.forEach { it.note(null) } }
    }

    /** Asks for the owner on [context] and gives the book the same context. Null when the owner passed, else what the read answers. */
    private suspend fun ownerPassed(context: LAContext, reason: String): ReadResult? {
        if (!EVALUATE_BEFORE_READ) return null
        if (!awaitActive()) return ReadResult.Cancelled
        ownerCheck(context, reason)?.let { return it }
        vaults.ownerPassed(context)
        return null
    }

    /** Runs [read] off the caller's thread, because a Keychain call blocks while the OS sheet is up. */
    private suspend fun <T> offTheCaller(context: LAContext, read: () -> T): T = coroutineScope {
        val reading = async(Dispatchers.Default) { read() }
        try {
            reading.await()
        } catch (e: CancellationException) {
            context.invalidate() // takes the sheet down, so the blocked call returns and frees the lock
            throw e
        }
    }

    /** Runs [block] holding the store's lock. It never suspends, so the lock is released on the thread that took it. */
    private inline fun <T> locked(block: () -> T): T {
        lock.lock()
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }

    /**
     * [place]'s bytes, read from each slot by name with [context], which carries the sheet's reason, so nothing is listed.
     * Blocks while a sheet is up. Every copy it does not return is zeroed.
     */
    private fun readSlots(place: Place, context: LAContext): ReadResult {
        val version = copies.getValue(place).current
        val reads = Slot.entries.associateWith { readData(service, place.account(it), context, version) }
        val result = slotsOutcome(reads) {
            // Two copies mean a write's delete did not happen, so the older copy is deleted here, best effort. The counter does not
            // advance: both copies are this process's own writer's, and advancing would give that writer a false Conflict.
            val slot = newest.getValue(place).slot() ?: pickNewest(Slot.entries.associateWith { creationDate(service, place.account(it), context) })
            slot.also {
                lastKnown[place] = it
                leftAlone(it, newest.getValue(place)::note) { older -> delete(service, place.account(older)) }
            }
        }
        // A copy beside an empty slot or a dead item is the only one that opens, so a Replace that finds both slots taken knows which it may free.
        val (opening, others) = reads.entries.partition { it.value is ReadResult.Bytes }
        if (opening.size == 1 && others.all { it.value == ReadResult.NotFound || it.value == ReadResult.KeyGone }) lastKnown[place] = opening.single().key
        reads.values.forEach { if (it !== result) (it as? ReadResult.Bytes)?.bytes?.fill(0) }
        return result
    }

    private inner class KeychainPlace(private val place: Place) : SecureStore {
        override val network get() = this@KeychainShelf.network
        override fun probe(): StoreProbe {
            val unlocked = protectedDataAvailable()
            return locked { silentProbe(service, unlocked) }
        }

        override suspend fun read(reason: String): ReadResult {
            val context = LAContext().apply { localizedReason = reason }
            ownerPassed(context, reason)?.let { return it }
            return offTheCaller(context) { locked { readSlots(place, context) } }
        }

        override fun write(bytes: ByteArray, mode: WriteMode): WriteResult = locked {
            val copy = copies.getValue(place)
            copy.refuse(mode)?.let { return@locked it } // a stale Replace makes no Keychain call
            val status = if (mode == WriteMode.Create) {
                createInBothSlots({ add(service, place.account(it), bytes) }, { delete(service, place.account(it)) })
                    .also { if (it == errSecSuccess) lastKnown[place] = Slot.A }
            } else {
                replaceInFreeSlot(
                    lastKnown[place],
                    add = { add(service, place.account(it), bytes) },
                    delete = { delete(service, place.account(it)) },
                    added = { lastKnown[place] = it },
                    note = newest.getValue(place)::note,
                )
            }
            // An add that succeeded advances even if its delete of the other slot failed, because the phone did change.
            writeRefusal(status, mode, passcodeSet()) ?: WriteResult.Written(copy.advance())
        }

        /** Deletes this place's two accounts by name, so the other places' items are not touched. */
        override fun erase(): EraseResult = locked {
            val version = copies.getValue(place).advance()
            val refused = Slot.entries.map { delete(service, place.account(it)) }.firstOrNull { it != errSecSuccess && it != errSecItemNotFound }
            if (refused == null) newest.getValue(place).note(null)
            eraseOutcome(refused ?: errSecSuccess, version)
        }

        override fun marker(): Marker = locked {
            if (!NSFileManager.defaultManager.fileExistsAtPath(markerFile)) {
                Marker.Absent
            } else {
                markerOf(NSString.stringWithContentsOfFile(markerFile, encoding = NSUTF8StringEncoding, error = null))
            }
        }

        override fun writeMarker(marker: Marker): Boolean = locked {
            val content = markerContent(marker)?.encodeToByteArray() ?: return@locked false
            val data = content.usePinned { NSData.dataWithBytes(it.addressOf(0), content.size.toULong()) }
            NSFileManager.defaultManager.createDirectoryAtPath(markerFile.substringBeforeLast('/'), withIntermediateDirectories = true, attributes = null, error = null) &&
                data.writeToFile(markerFile, atomically = true)
        }
    }
}

/** One shelf per network and process, so every caller of a network shares its lock. */
private val shelves: Map<KeyNetwork, KeychainShelf> = listOf(KeyNetwork.TEST, KeyNetwork.MAIN).associateWith { KeychainShelf(it, keychainVaults.getValue(it)) }

/** The Keychain shelf of [network]'s wallets. */
@Composable
internal actual fun rememberSecureShelf(network: KeyNetwork): SecureShelf = shelves.getValue(network)

/**
 * The status of a listing of every item under the service, and their accounts. Never prompts. A simulator lists the wallet's
 * item; an iPhone answers errSecInteractionNotAllowed and lists nothing while the item is there (2 Nov 2026).
 */
private fun list(service: String): Pair<Int, List<String>> = memScoped {
    val out = alloc<CFTypeRefVar>()
    val silent = LAContext().apply { interactionNotAllowed = true }
    val status = SecItemCopyMatching(
        query(service, null, kSecReturnAttributes to kCFBooleanTrue, kSecMatchLimit to kSecMatchLimitAll, kSecUseAuthenticationContext to owned(CFBridgingRetain(silent))),
        out.ptr,
    )
    val items = owned(out.value)?.reinterpret<__CFArray>() ?: return@memScoped status to emptyList()
    status to List(CFArrayGetCount(items).toInt()) { accountOf(CFArrayGetValueAtIndex(items, it.toLong())) }
}

/** An item's account, or "" when it has none, so it still counts as an item. */
private fun accountOf(item: COpaquePointer?): String =
    CFDictionaryGetValue(item?.reinterpret<__CFDictionary>(), kSecAttrAccount)?.let { CFBridgingRelease(CFRetain(it)) as? String } ?: ""

/**
 * What the silent [list] says the store holds. [unlocked] comes from [protectedDataAvailable]. Never prompts. The listing answers
 * errSecNotAvailable while any item can never be decrypted again, also beside items that still open, so each account is then asked by name.
 */
private fun silentProbe(service: String, unlocked: Boolean): StoreProbe {
    val (status, accounts) = list(service)
    if (status != errSecNotAvailable) return probeOutcome(status, accounts, passcodeSet(), unlocked)
    return namedProbeOutcome(Place.all.flatMap { place -> Slot.entries.map { silentStatus(service, place.account(it)) } }, passcodeSet(), unlocked)
}

/** The status of a silent attributes-only query of [account] alone. Never prompts. */
internal fun silentStatus(service: String, account: String): Int = memScoped {
    val out = alloc<CFTypeRefVar>()
    val silent = LAContext().apply { interactionNotAllowed = true }
    val status = SecItemCopyMatching(
        query(service, account, kSecReturnAttributes to kCFBooleanTrue, kSecMatchLimit to kSecMatchLimitOne, kSecUseAuthenticationContext to owned(CFBridgingRetain(silent))),
        out.ptr,
    )
    owned(out.value)
    status
}

/**
 * Whether the phone is unlocked, so that a refused [list] means an item that needs its owner rather than a locked Keychain.
 * UIKit wants the main thread, so a call from another thread waits for it. Read it before taking the store's lock, because
 * the main thread may itself be waiting for that lock.
 */
internal fun protectedDataAvailable(): Boolean {
    if (NSThread.isMainThread) return UIApplication.sharedApplication.protectedDataAvailable
    var available = false
    dispatch_sync(dispatch_get_main_queue()) { available = UIApplication.sharedApplication.protectedDataAvailable }
    return available
}

/** A data-only read of [account] with [context]: the query an iPhone answered with no second sheet once the context had passed. */
private fun readData(service: String, account: String, context: LAContext, version: StoreVersion): ReadResult = memScoped {
    val out = alloc<CFTypeRefVar>()
    val status = SecItemCopyMatching(
        query(service, account, kSecReturnData to kCFBooleanTrue, kSecMatchLimit to kSecMatchLimitOne, kSecUseAuthenticationContext to owned(CFBridgingRetain(context))),
        out.ptr,
    )
    val data = owned(out.value)?.reinterpret<__CFData>()
    readOutcome(status, data?.let { CFDataGetBytePtr(it)?.readBytes(CFDataGetLength(it).toInt()) ?: ByteArray(0) }, version)
}

/** When [account]'s item was added, in seconds from 1 Jan 2001, by an attributes-only read with [context], or null if unreadable. */
private fun creationDate(service: String, account: String, context: LAContext): Double? = memScoped {
    val out = alloc<CFTypeRefVar>()
    SecItemCopyMatching(
        query(service, account, kSecReturnAttributes to kCFBooleanTrue, kSecMatchLimit to kSecMatchLimitOne, kSecUseAuthenticationContext to owned(CFBridgingRetain(context))),
        out.ptr,
    )
    val item = owned(out.value)?.reinterpret<__CFDictionary>() ?: return@memScoped null
    CFDictionaryGetValue(item, kSecAttrCreationDate)?.let { (CFBridgingRelease(CFRetain(it)) as? NSDate)?.timeIntervalSinceReferenceDate }
}

/** Adds [bytes] as [account] under the access control, without copying them: the caller zeroes its array afterwards. */
private fun add(service: String, account: String, bytes: ByteArray): Int {
    if (bytes.isEmpty()) return errSecParam // pinning needs an element, and no wallet record is empty
    return bytes.usePinned { pinned ->
        memScoped {
            val access = owned(SecAccessControlCreateWithFlags(null, kSecAttrAccessibleWhenPasscodeSetThisDeviceOnly, kSecAccessControlUserPresence, null))
                ?: return@memScoped errSecParam
            val data = owned(CFDataCreateWithBytesNoCopy(null, pinned.addressOf(0).reinterpret(), bytes.size.toLong(), kCFAllocatorNull))
            SecItemAdd(query(service, account, kSecAttrAccessControl to access, kSecValueData to data), null)
        }
    }
}

/** Deletes [account], or every item under the service when it is null. */
private fun delete(service: String, account: String?): Int = memScoped { SecItemDelete(query(service, account)) }

/** Whether this phone has a passcode, without which an item of this class cannot exist. Never prompts. */
internal fun passcodeSet(): Boolean = LAContext().canEvaluatePolicy(LAPolicyDeviceOwnerAuthentication, null)

/**
 * Whether the app became active within 3 s, polled on the main queue every 100 ms, so the owner check is never asked from an
 * app that is not active, as at a cold start's first frame. iOS may cancel it there; the simulator does not.
 */
private suspend fun awaitActive(): Boolean = withTimeoutOrNull(3_000) {
    withContext(Dispatchers.Main) {
        while (UIApplication.sharedApplication.applicationState != UIApplicationState.UIApplicationStateActive) delay(100)
    }
    true
} ?: false

/**
 * Asks for the owner on [context], Face ID first and the passcode inside the same OS card. Null when the owner passed,
 * else what the read answers. Cancelling the caller takes the card down.
 */
private suspend fun ownerCheck(context: LAContext, reason: String): ReadResult? = suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { context.invalidate() }
    context.evaluatePolicy(LAPolicyDeviceOwnerAuthentication, localizedReason = reason) { ok, error ->
        // A refusal that names no error still refuses, and never goes on to the read.
        continuation.resume(if (ok) null else evaluateOutcome(error?.code) ?: ReadResult.Unavailable(Why.Other))
    }
}

/** A query with what every query carries (generic password, the service, never synchronizable), [account] when given, and [extra]. */
private fun MemScope.query(service: String, account: String?, vararg extra: Pair<CFStringRef?, CFTypeRef?>): CFDictionaryRef? {
    val query = owned(CFDictionaryCreateMutable(null, 0, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr))
    CFDictionaryAddValue(query, kSecClass, kSecClassGenericPassword)
    CFDictionaryAddValue(query, kSecAttrService, cfString(service))
    CFDictionaryAddValue(query, kSecAttrSynchronizable, kCFBooleanFalse)
    if (account != null) CFDictionaryAddValue(query, kSecAttrAccount, cfString(account))
    extra.forEach { (key, value) -> CFDictionaryAddValue(query, key, value) }
    return query
}

/** [text] as a CFString that this scope releases. */
private fun MemScope.cfString(text: String): CFStringRef? = owned(CFStringCreateWithCString(null, text, kCFStringEncodingUTF8))

/** Releases [ref] when this scope ends, so every CF object a call creates is freed on every path. */
private fun <T : CPointer<*>> MemScope.owned(ref: T?): T? = ref?.also { defer { CFRelease(it) } }

/**
 * What the probe makes of its silent listing. Any item listed is Present, as on a simulator. A refused listing with none is an
 * item that needs its owner while the phone is unlocked, which is how an iPhone answers for this access control, and TryLater
 * while it is locked, which answers the same. With nothing found, a phone without a passcode cannot hold a wallet.
 */
internal fun probeOutcome(status: Int, accounts: List<String>, passcodeSet: Boolean, protectedDataAvailable: Boolean): StoreProbe = when {
    accounts.isNotEmpty() -> StoreProbe.Present
    status == errSecSuccess || status == errSecItemNotFound -> if (passcodeSet) StoreProbe.Empty else StoreProbe.Unavailable(Why.NoScreenLock)
    status == errSecInteractionNotAllowed -> if (protectedDataAvailable) StoreProbe.Present else StoreProbe.Unavailable(Why.TryLater)
    status == errSecNotAvailable -> StoreProbe.Unavailable(Why.TryLater)
    else -> StoreProbe.Unavailable(Why.Other)
}

/**
 * What the probe makes of every account's own [silentStatus]. Turning the passcode off kills the class key of these items: they stay until the
 * phone restarts and answer errSecNotAvailable, while one that still opens answers errSecInteractionNotAllowed (iPhone 15, iOS 27.0.1,
 * 24 Dec 2026). So KeyGone means dead items and nothing else, read on an unlocked phone with a passcode. At least one account must answer
 * that it is empty, as a wallet's other slot does, because a Keychain that is out may answer errSecNotAvailable for every one. Anything less
 * sure is TryLater.
 */
internal fun namedProbeOutcome(statuses: List<Int>, passcodeSet: Boolean, unlocked: Boolean): StoreProbe = when {
    !passcodeSet || !unlocked -> StoreProbe.Unavailable(Why.TryLater)
    statuses.any { it == errSecSuccess || it == errSecInteractionNotAllowed } -> StoreProbe.Present
    statuses.any { it != errSecNotAvailable && it != errSecItemNotFound } -> StoreProbe.Unavailable(Why.TryLater)
    statuses.none { it == errSecNotAvailable } -> StoreProbe.Empty
    statuses.any { it == errSecItemNotFound } -> StoreProbe.KeyGone
    else -> StoreProbe.Unavailable(Why.TryLater)
}

/**
 * What a read's status means. [data] is the copy of the item's bytes, present only on success, and [version] the copy it came from. The owner
 * has passed by then, so errSecNotAvailable is an item whose class key went with the passcode ([namedProbeOutcome]), which no retry opens.
 */
internal fun readOutcome(status: Int, data: ByteArray?, version: StoreVersion): ReadResult = when (status) {
    errSecSuccess -> data?.let { ReadResult.Bytes(it, version) } ?: ReadResult.NotFound
    errSecItemNotFound -> ReadResult.NotFound
    errSecUserCanceled -> ReadResult.Cancelled
    errSecAuthFailed -> ReadResult.Denied
    errSecInteractionNotAllowed -> ReadResult.Unavailable(Why.TryLater)
    errSecNotAvailable -> ReadResult.KeyGone
    else -> ReadResult.Unavailable(Why.Other)
}

/** What the owner check's LocalAuthentication error code means for the read. Null is no error: the owner passed and the read goes on. */
internal fun evaluateOutcome(laErrorCode: Long?): ReadResult? = when (laErrorCode) {
    null -> null
    LAErrorUserCancel, LAErrorSystemCancel, LAErrorAppCancel -> ReadResult.Cancelled
    LAErrorAuthenticationFailed -> ReadResult.Denied
    LAErrorBiometryLockout -> ReadResult.LockedOut
    LAErrorPasscodeNotSet -> ReadResult.Unavailable(Why.NoScreenLock)
    else -> ReadResult.Unavailable(Why.Other)
}

/** What stops a write, from its add's status, or null when the add succeeded. Only a Create can meet a wallet that is already there; a duplicate under Replace is a fault. */
internal fun writeRefusal(status: Int, mode: WriteMode, passcodeSet: Boolean): WriteResult? = when {
    status == errSecSuccess -> null
    status == errSecDuplicateItem && mode == WriteMode.Create -> WriteResult.AlreadyExists
    !passcodeSet -> WriteResult.Unavailable(Why.NoScreenLock)
    else -> WriteResult.Unavailable(Why.Other)
}

/** What an erase's status means. Nothing left to delete counts as erased, so erasing twice is safe. */
internal fun eraseOutcome(status: Int, version: StoreVersion): EraseResult =
    if (status == errSecSuccess || status == errSecItemNotFound) EraseResult.Erased else EraseResult.Failed(Why.Other, version)

/**
 * The two accounts under [SERVICE] that can hold place 1's wallet. A Replace adds to the free one and then deletes the other, so two
 * copies exist only when that delete did not happen (a crash between the calls, or a failed delete), and no call needs a
 * listing to find the wallet.
 */
internal enum class Slot(val account: String) {
    A("wallet.a"),
    B("wallet.b"),
    ;

    /** The slot a write empties after adding to this one. */
    val other: Slot get() = if (this == A) B else A
}

/** The account of [slot] at this place. Place 1 keeps today's two accounts, so the wallet already on a phone is read by the same call as before. */
internal fun Place.account(slot: Slot): String = if (this == Place.FIRST) slot.account else "wallet.$number." + slot.account.substringAfterLast('.')

/**
 * A Create at one place: adds to slot A, adds to slot B, and only then deletes B. So a copy in either slot answers duplicate, and
 * the failed add's partner is undone, leaving the phone as it was, and a Create can never land beside a wallet already there.
 * A failure to delete B leaves two equal copies, which the next read settles. Uses only SecItemAdd and SecItemDelete, which
 * never prompted on the iPhone. Returns the first status that was not a success.
 */
internal fun createInBothSlots(add: (Slot) -> Int, delete: (Slot) -> Unit): Int {
    val first = add(Slot.A)
    if (first != errSecSuccess) return first
    val second = add(Slot.B)
    if (second != errSecSuccess) {
        delete(Slot.A)
        return second
    }
    delete(Slot.B)
    return errSecSuccess
}

/**
 * Which of two slots holds the newer copy, noted when a write could not delete the older one ([settledOn]). A plain file, because the
 * Keychain orders its items by the phone clock only and the user can move that. It holds the slot's name, no secret. Read only while both
 * slots hold a copy, and removed by the next Replace, read of two copies or erase that leaves no two, so it does not speak for later copies.
 */
internal class NewestCopy(network: KeyNetwork, name: String) {
    private val path = (NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, true).first() as String) + "/mebit/" + network.folder(name)
    private val file = plainFile(path)

    /** Notes [slot], or with null that no two copies are left, which removes the file. True when the phone holds that. */
    fun note(slot: Slot?): Boolean = if (slot == null) file.delete() else
        NSFileManager.defaultManager.createDirectoryAtPath(path.substringBeforeLast('/'), withIntermediateDirectories = true, attributes = null, error = null) && file.write(slot.name)

    /** Null when nothing was noted, or it cannot be read. */
    fun slot(): Slot? = Slot.entries.firstOrNull { it.name == file.read() }
}

/**
 * [delete]s the copy beside [slot]'s, and then the [note], which speaks for two copies only. False, with the note as it was, when the older
 * copy may still be there. A note that could not be removed is harmless while the copy is alone.
 */
internal fun leftAlone(slot: Slot, note: (Slot?) -> Boolean, delete: (Slot) -> Int): Boolean {
    val left = delete(slot.other)
    if (left != errSecSuccess && left != errSecItemNotFound) return false
    note(null)
    return true
}

/**
 * Ends a write that added its copy to [slot]: leaves that copy alone ([leftAlone]), or [note]s [slot] as the newest when the older one could
 * not be deleted. True when the next launch is sure to read the new copy, because it is alone or noted. Else the write must answer that it
 * failed, and either copy is right. The new one stays even then, because a delete may work and still answer a failure, and the new copy is
 * the only one left. Only a write notes: a read that picked by date would pin its pick over a copy added later.
 */
internal fun settledOn(slot: Slot, note: (Slot?) -> Boolean, delete: (Slot) -> Int): Boolean = leftAlone(slot, note, delete) || note(slot)

/**
 * A Replace: [add]s to the slot [slotToAdd] names, moving on while an add answers duplicate, or errSecNotAvailable, which is what an add over an
 * item that can never be decrypted again answers ([namedProbeOutcome]), and returns the last add's status, then
 * [delete]s the other slot, which held the copy this one replaces ([settledOn]). Both slots are taken when an earlier delete failed. Then
 * the older copy, the one beside [newest], goes first, so one failed delete does not refuse every later Replace. [added] hears the slot of
 * an add that worked, even if the Replace then answers a failure. Never SecItemUpdate, which may prompt for an item with this access control.
 */
internal tailrec fun replaceInFreeSlot(
    newest: Slot?,
    add: (Slot) -> Int,
    delete: (Slot) -> Int,
    added: (Slot) -> Unit,
    note: (Slot?) -> Boolean,
    taken: Set<Slot> = emptySet(),
): Int {
    val free = slotToAdd(taken)
    val slot = free ?: newest?.other ?: return errSecDuplicateItem
    if (free == null) delete(slot)
    val status = add(slot)
    if ((status == errSecDuplicateItem || status == errSecNotAvailable) && free != null) return replaceInFreeSlot(newest, add, delete, added, note, taken + slot)
    if (status != errSecSuccess) return status
    added(slot)
    return if (settledOn(slot, note, delete)) errSecSuccess else errSecNotAvailable
}

/** The slot a Replace adds to, given the slots whose add found an item there: the first not taken, or null when there is none. */
internal fun slotToAdd(taken: Set<Slot>): Slot? = Slot.entries.firstOrNull { it !in taken }

/**
 * What a read of both slots answers. One slot with bytes holds the wallet. Two (a write's add whose delete did not happen) go
 * to [newest], which may read the creation dates, so that read happens on this rare path only. With none it is NotFound when
 * both slots found nothing, else the first slot's other answer, so a refusal is never taken for a missing wallet. Both slots KeyGone is
 * TryLater, because a Keychain that is out may answer that for every account ([namedProbeOutcome]).
 */
internal fun slotsOutcome(reads: Map<Slot, ReadResult>, newest: () -> Slot): ReadResult {
    val inOrder = Slot.entries.mapNotNull { reads[it] }
    val copies = inOrder.filterIsInstance<ReadResult.Bytes>()
    return when (copies.size) {
        0 -> if (inOrder.isNotEmpty() && inOrder.all { it == ReadResult.KeyGone }) {
            ReadResult.Unavailable(Why.TryLater)
        } else {
            inOrder.firstOrNull { it != ReadResult.NotFound } ?: ReadResult.NotFound
        }
        1 -> copies.single()
        else -> reads.getValue(newest())
    }
}

/**
 * The slot whose copy was added last, from each slot's creation date in seconds. A date that could not be read loses to any
 * that could, and a tie goes to A, so two copies always settle to one. Only while there is no [NewestCopy] note, for copies that a build
 * before it left, or a write that never answered or answered a failure: a clock moved back between the two adds makes the pick wrong, and the copies may differ in the
 * passphrase, so in the key.
 */
internal fun pickNewest(dates: Map<Slot, Double?>): Slot =
    Slot.entries.filter { it in dates }.maxBy { dates[it] ?: Double.NEGATIVE_INFINITY }

/** What the marker file's [content] says. Anything but the two words, or a file that could not be read (null), is doubt. */
internal fun markerOf(content: String?): Marker = MARKER_CONTENT.entries.firstOrNull { it.value == content }?.key ?: Marker.Unreadable

/** What [marker] is written as, or null for a marker the file never holds. */
internal fun markerContent(marker: Marker): String? = MARKER_CONTENT[marker]

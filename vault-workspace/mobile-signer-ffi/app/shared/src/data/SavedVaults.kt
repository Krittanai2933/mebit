package com.mebit.app.data

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.mebit.app.Place
import com.mebit.app.VaultsProbe
import com.mebit.app.VaultsStorage
import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.WalletKind
import com.mebit.ffi.signer.WalletShape
import com.mebit.ffi.signer.computeVaultAddressMultisig
import com.mebit.ffi.signer.walletDescribe
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

internal const val DEVICE_BOOK_OWNER = "device"

/** Everything the phone remembers besides the wallet record, one value so one write can never store half of it. Holds no recovery words and no private key. */
data class VaultBook(
    val keys: List<SavedKey> = emptyList(),
    val vaults: List<CreatedVault> = emptyList(),
    /** The one-key Jade and Safe 7 wallets, in the order they were made. */
    val hardware: List<HardwareWallet> = emptyList(),
    /** The highest n a "vault_<n>" id was given, kept after that wallet is removed so no number is given twice. 0 for none, and in an MV1 book. */
    val lastVaultNumber: Int = 0,
    /** The same for "hw_<n>". */
    val lastHardwareNumber: Int = 0,
    /** The one-key phone wallets, in the order they were made. */
    val singleSigs: List<SingleSigRecord> = emptyList(),
    /** The same for "sig_<n>". */
    val lastSingleSigNumber: Int = 0,
    /**
     * Phone-wide App Lock, kept here so it outlives deleting all phone keys: on, off, or null while the book holds no value yet. Once it
     * holds one, no key record's flag overrides it ([takeAppLock]); while it holds none, a record's flag keeps App Lock on. A book that
     * cannot be judged keeps it on ([Wallets.appLockInForce]).
     */
    val appLock: Boolean? = null,
    /** The names the user gave the phone's keys. A place with none shows its automatic name ([OnboardingSession.keyName]). */
    val phoneKeyNames: Map<Place, PhoneKeyName> = emptyMap(),
)

/** The number of a new wallet: one past [last] and past every number [ids] carry after [prefix], so a removed wallet's number never comes back. */
internal fun nextNumber(last: Int, ids: List<String>, prefix: String): Int = maxOf(last, ids.mapNotNull { it.removePrefix(prefix).toIntOrNull() }.maxOrNull() ?: 0) + 1

/** Why the saved book is not simply in use. Each value is a notice on the Wallet list, and [KeyGone] a button under it, so it can never stop the app reaching the wallet. */
enum class VaultsHealth {
    Ok,

    /** A write failed. This run is ahead of the stored copy, and the next sync tries again. */
    SaveFailed,

    /** The stored copy was read and cannot be used. It is left alone, and this run stays in memory. */
    Damaged,

    /** A newer app wrote the stored copy. Never opened and never overwritten, like a Newer record. */
    Newer,

    /**
     * This run never read the stored copy and its OS key is gone for good ([VaultsProbe.KeyGone]), so no later run will read it either. What
     * it held is unknown, so it is left alone until the user starts a new one ([SavedVaults.startOver]).
     */
    KeyGone,
}

/** Whether a change to the book can be saved now, which a several-key wallet's removal needs. */
enum class BookSaving {
    /** There is no store or no saved wallet, so the book lives in memory only. */
    MemoryOnly,

    /** A wallet is saved, but the book cannot be [SavedVaults.judged] now. */
    Unjudged,

    Ready,
}

/**
 * Who the phone-level book may be saved for. [fingerprints] are the saved wallets in place order. [everyPlaceOpened] is false while the book's
 * owner could be a wallet this run cannot name, because a place did not open or a wallet in memory could not be saved. [earlier] are keys
 * those wallets had before a passphrase changed them in first setup, which the stored book may still name but is never saved for.
 */
data class VaultOwners(val fingerprints: List<String>, val everyPlaceOpened: Boolean, val earlier: List<String> = emptyList())

/** The keys and vaults saved on this phone. Takes a [VaultsStorage] and not a SecureStore, so it has no way to reach the wallet's record, and saves whenever [owners] permits persistence. */
class SavedVaults internal constructor(
    private val storage: VaultsStorage?,
    /** The network of the wallets this book holds: every single-sig and hardware wallet in it is read and paid on this network. */
    val network: KeyNetwork,
    private val owners: () -> VaultOwners?,
    private val deriveAddress: (List<String>, UByte) -> String = { x, m -> computeVaultAddressMultisig(x, m) },
    private val describe: (String, KeyNetwork) -> WalletShape = { d, n -> walletDescribe(d, n) },
    private val onSaved: () -> Unit = {},
    /** Runs after each [sync], outside its lock ([Wallets.moveAppLockInto]). */
    private val afterSync: () -> Unit = {},
) {
    /** The one copy of the state. Screens read it through [KeyringStore.keys] and [VaultDraft.created]. */
    var current: VaultBook by mutableStateOf(VaultBook())
        private set

    var health: VaultsHealth by mutableStateOf(VaultsHealth.Ok)
        private set

    /**
     * The fingerprint the stored copy names, as last read or written in this run, or the owner it moves to at the next save. Null until it
     * has been read. State, so a first read that finds nothing new still redraws what [judged] decided.
     */
    private var opened: String? by mutableStateOf(null)

    /** [current] is ahead of the stored copy. */
    private var owed = false

    /** The store could not say at the last [sync] whether the copy this run read still opens. */
    private var unanswered = false

    /** The edits made while the stored book could not be read, so they can be run again over it once it can. */
    private var unopened = emptyList<(VaultBook) -> VaultBook>()

    /**
     * Whether the store held nothing when a [sync] with no saved wallet last read it, the one proof then that memory is the whole book.
     * Null before that read and after each [open], which every write and delete follows. State, so a screen that judged the book redraws.
     */
    private var storedEmpty: Boolean? by mutableStateOf(null)

    /**
     * Reads the stored book once per owner this run sees and writes what is owed. A book this run has read is owed whole again once the
     * store holds no copy that opens, because removing the phone's screen lock kills the key that copy is sealed to. A copy in that state
     * that this run has not read is only reported ([VaultsHealth.KeyGone]). Never prompts, never throws, and safe to run any number of times.
     */
    fun sync() {
        // Asked before the lock: iOS answers on the main thread, which may itself be waiting for that lock.
        val stored = storage?.probe()
        synchronized(vaultsLock) {
            val me = me()
            if (me == null) {
                if (opened != null) {
                    current = VaultBook()
                    health = VaultsHealth.Ok
                    opened = null
                    owed = false
                    unanswered = false
                    unopened = emptyList()
                }
                if (storage != null) storedEmpty = storage.read() == ""
                return@synchronized
            }
            if (!readFor(me)) {
                health = when {
                    stored == VaultsProbe.KeyGone -> VaultsHealth.KeyGone
                    health != VaultsHealth.KeyGone -> health
                    unopened.isEmpty() -> VaultsHealth.Ok
                    else -> VaultsHealth.SaveFailed
                }
                return@synchronized
            }
            unanswered = stored is VaultsProbe.Unavailable
            if ((stored == VaultsProbe.KeyGone || stored == VaultsProbe.Empty) && current != VaultBook()) owed = true
            if (owed) save()
        }
        afterSync()
    }

    /** Whether the last save failed and is still owed, or the last [sync] could not learn if the stored copy still opens, so the gate tries again shortly. */
    internal val savePending: Boolean get() = synchronized(vaultsLock) { unanswered || owed && health == VaultsHealth.SaveFailed }

    /**
     * Changes what is saved. [change] runs on the newest state, the result shows at once and is saved before this returns, or by a later
     * [sync]. A change that must never come back uses [editSaved].
     */
    fun edit(change: (VaultBook) -> VaultBook): Unit = synchronized(vaultsLock) {
        val me = me()
        if (me != null && readFor(me)) {
            current = change(current)
            owed = true
            save()
        } else {
            keepUnsaved(change)
            if (me != null && health != VaultsHealth.KeyGone) health = VaultsHealth.SaveFailed
        }
    }

    /**
     * Drops a stored copy that will never open ([VaultsHealth.KeyGone]) and starts a new book with the edits made meanwhile, once the user
     * confirmed it. App Lock is on in the new book, because the answer the dead copy held is unknown and App Lock was in force without it.
     * The store is asked again first. False, with nothing dropped, unless it still says the key is gone and this run has not read a book.
     * True once the copy is dropped, also when the new book cannot be saved yet, which [health] then says.
     */
    fun startOver(): Boolean {
        val stored = storage?.probe() // before the lock, as in [sync]
        val dropped = synchronized(vaultsLock) {
            val me = me()
            if (me == null || stored != VaultsProbe.KeyGone || readFor(me) || !storage.delete()) return@synchronized false
            keepUnsaved { it.copy(appLock = true) }
            true
        }
        if (dropped) sync()
        return dropped
    }

    /**
     * For a change that must never come back, such as a removal. True once it is saved, and false, with nothing changed, while the book
     * cannot be [judged] or the write fails, so memory never drops what the stored copy still holds. With no store or no saved wallet
     * nothing is saved, so on a book that can be judged, where memory is the whole book, the change applies at once as [edit]'s does.
     */
    fun editSaved(change: (VaultBook) -> VaultBook): Boolean = synchronized(vaultsLock) {
        val me = me()
        if (me == null) {
            if (!judgedNow()) return@synchronized false
            keepUnsaved(change)
            return@synchronized true
        }
        if (!readFor(me) || !judgedNow()) return@synchronized false
        val next = change(current)
        val text = VaultBookCodec.encodeChecked(opened ?: return@synchronized false, next, network)
        if (text == null || storage?.write(text) != true) return@synchronized false
        current = next
        owed = false
        health = VaultsHealth.Ok
        onSaved()
        true
    }

    /**
     * A key record's App Lock flag comes into the book. The book keeps a value it holds, so a record never turns back on an App Lock the
     * book turned off, and takes on only while it holds none. True once the stored book holds a value, false when it could not be saved now.
     */
    internal fun takeAppLock(): Boolean = synchronized(vaultsLock) {
        val held = current.appLock
        !owed && held != null || editSaved { it.copy(appLock = held ?: true) }
    }

    /**
     * Whether the book holds the user's answer to App Lock, on or off. Reads the stored book first, so ask only after the owner check. True
     * while the book cannot be [judged], because it may hold an answer this run cannot see, and App Lock is in force then anyway.
     */
    internal fun answersAppLock(): Boolean {
        sync()
        return !judged || current.appLock != null
    }

    /**
     * Whether the stored book is current and names a key this phone holds or [DEVICE_BOOK_OWNER], so erasing a record no key opens, which
     * may be the owner it named, cannot make the book look left behind at the next read. True with no store, where nothing is stored.
     */
    internal fun ownedByKnown(): Boolean = synchronized(vaultsLock) {
        if (storage == null) return@synchronized true
        me() != null && judgedNow() && opened != null && !owed
    }

    /**
     * Whether the book can be judged: the stored copy was read this run and is neither [VaultsHealth.Damaged] nor [VaultsHealth.Newer],
     * or memory is the whole book, because there is no store, or no saved wallet and a store that holds nothing. With no saved wallet the
     * stored copy is never read, so one that holds a book, or cannot be read, may hold a vault this run never saw. Nothing is deleted or
     * removed on a book that cannot be judged, so never on a guess about a vault that needs a key.
     */
    val judged: Boolean get() = synchronized(vaultsLock) { judgedNow() }

    /** Whether a several-key wallet's removal can run now. Only a saved wallet saves the book, and only a phone that saved one has the owner check the removal asks for. */
    val saving: BookSaving
        get() = synchronized(vaultsLock) {
            when {
                me() == null -> BookSaving.MemoryOnly
                judgedNow() -> BookSaving.Ready
                else -> BookSaving.Unjudged
            }
        }

    // Until a sync reads the store, each call reads it and keeps nothing, because a composition that writes a state a sync also writes can fail.
    private fun judgedNow() = health != VaultsHealth.Damaged && health != VaultsHealth.Newer && when {
        storage == null -> true
        me() == null -> storedEmpty ?: (storage.read() == "")
        else -> opened != null
    }

    /**
     * Whether [handOver] for [leaving] can proceed after a [sync]: the book is [judged], and if it is owned by another key no unsaved
     * edits are still owed. Used to refuse before showing an owner-check prompt that could only fail at handover.
     */
    internal fun canHandOver(leaving: String): Boolean = synchronized(vaultsLock) {
        if (!judgedNow()) return@synchronized false
        val me = me() ?: return@synchronized true
        if (opened == null) return@synchronized false
        opened == leaving || !owed
    }

    /**
     * Before the wallet [leaving] is erased. When the stored book names it, writes the book under [next] first, so the owner survives its
     * first wallet being removed and a crash at any point leaves the book owned by a wallet that exists. False, with nothing erased by the
     * caller, when the book cannot be read or written now, so also while memory holds a change that the last [sync] could not save.
     */
    fun handOver(leaving: String, next: String): Boolean = synchronized(vaultsLock) {
        val me = me() ?: return@synchronized true
        if (opened == null && !open(me)) return@synchronized false
        if (opened != leaving) return@synchronized !owed
        if (health == VaultsHealth.Damaged || health == VaultsHealth.Newer) return@synchronized false // a Newer copy is never overwritten
        val text = VaultBookCodec.encodeChecked(next, current, network) ?: return@synchronized false
        if (storage?.write(text) != true) {
            health = VaultsHealth.SaveFailed
            return@synchronized false
        }
        opened = next
        owed = false
        health = VaultsHealth.Ok
        onSaved()
        true
    }

    private fun me(): VaultOwners? = if (storage == null) null else owners()

    private fun VaultOwners.owns(owner: String): Boolean = owner == DEVICE_BOOK_OWNER || owner in fingerprints

    private fun VaultOwners.preferredOwner(): String = fingerprints.firstOrNull() ?: DEVICE_BOOK_OWNER

    /**
     * True when the stored copy has been read for this phone, reading it now if it has not. Once read, [current] holds the
     * book, so a book whose owner is no longer an owner, as when a new key takes a passphrase, moves to the preferred owner at the next save
     * with no second read, which iOS answers only after an owner check.
     */
    private fun readFor(me: VaultOwners): Boolean {
        val owner = opened ?: return open(me)
        if (!me.owns(owner)) {
            opened = me.preferredOwner()
            owed = true
        }
        return true
    }

    /**
     * True when the stored copy was read and judged. False when it could not be read this moment, which concludes nothing. A stored owner
     * that is neither device-owned nor the key or an earlier key of a phone key this phone holds is deleted as left behind, but only when
     * every place opened. A place that did not open might be that owner, so the book is then kept, shown and re-owned at its next save,
     * as it is when it names an earlier key.
     */
    private fun open(me: VaultOwners): Boolean {
        storedEmpty = null
        val text = storage?.read() ?: return false
        val decoded = if (text.isEmpty()) null else VaultBookCodec.decode(text, network)
        when (decoded) {
            null -> keepMemory()
            VaultBookCodec.Decoded.Damaged -> refuse(VaultsHealth.Damaged)
            VaultBookCodec.Decoded.Newer -> refuse(VaultsHealth.Newer)
            is VaultBookCodec.Decoded.Ok -> when {
                !me.owns(decoded.owner) && decoded.owner !in me.earlier && me.everyPlaceOpened -> {
                    storage.delete() // left by a wallet this phone no longer holds
                    keepMemory()
                }
                !addressesMatch(decoded.book) -> refuse(VaultsHealth.Damaged)
                else -> {
                    current = unopened.fold(decoded.book) { book, change -> change(book) }
                    owed = unopened.isNotEmpty() || !me.owns(decoded.owner)
                    health = VaultsHealth.Ok
                }
            }
        }
        opened = (decoded as? VaultBookCodec.Decoded.Ok)?.owner?.takeIf { me.owns(it) } ?: me.preferredOwner()
        unopened = emptyList()
        return true
    }

    /** Shows [change] at once and runs it again over the stored book once that is read. */
    private fun keepUnsaved(change: (VaultBook) -> VaultBook) {
        current = change(current)
        owed = true
        unopened = unopened + change
    }

    private fun keepMemory() {
        owed = current != VaultBook()
        health = VaultsHealth.Ok
    }

    private fun refuse(why: VaultsHealth) {
        owed = true
        health = why
    }

    /** Writes [current] under the owner the stored copy names. */
    private fun save() {
        if (health == VaultsHealth.Damaged || health == VaultsHealth.Newer) return
        val text = VaultBookCodec.encodeChecked(opened ?: return, current, network)
        if (text != null && storage?.write(text) == true) {
            owed = false
            health = VaultsHealth.Ok
            onSaved()
        } else {
            health = VaultsHealth.SaveFailed
        }
    }

    // A saved address is a check value and not a cache, so a stored book can never put a wrong address in a Receive QR.
    private fun addressesMatch(book: VaultBook) = book.vaults.all { v ->
        try {
            deriveAddress(xpubsIn(v.bsms), v.m.toUByte()) == v.address
        } catch (e: Exception) {
            false
        }
    } && book.hardware.all { h ->
        try {
            describe(h.descriptor, network).firstAddress == h.address
        } catch (e: Exception) {
            false
        }
    } && book.singleSigs.all { s ->
        try {
            describe(s.descriptor, network).firstAddress == s.address
        } catch (e: Exception) {
            false
        }
    }

    companion object {
        /** Nothing is ever saved. For a bare [com.mebit.app.navigation.MebitNavHost] and for tests that do not care. */
        fun memoryOnly(): SavedVaults = SavedVaults(null, KeyNetwork.TEST, owners = { null })
    }
}

/** One lock for every [SavedVaults] in the process, because they all share the one stored copy. */
private val vaultsLock = SynchronizedObject()

/** The vaults in this book that use the key [fingerprint], matched without case. */
internal fun VaultBook.vaultsUsing(fingerprint: String): List<CreatedVault> = vaults.filter { v -> v.keyFingerprints.any { it.equals(fingerprint, ignoreCase = true) } }

/** Every wallet in this book (single-sig phone, single-sig hardware, and multisig) whose fingerprint matches [fingerprint]. Used for informational warnings only. */
internal fun VaultBook.walletsUsing(fingerprint: String): List<String> =
    singleSigs.filter { it.fingerprint.equals(fingerprint, ignoreCase = true) }.map { it.name } +
        hardware.filter { it.fingerprint.equals(fingerprint, ignoreCase = true) }.map { it.name } +
        vaultsUsing(fingerprint).map { it.name }

/** Whether a saved key or a hardware wallet of this book has the master fingerprint [fingerprint], matched without case. A vault's keys are saved keys. */
internal fun VaultBook.usesFingerprint(fingerprint: String): Boolean =
    keys.any { it.fingerprint.equals(fingerprint, ignoreCase = true) } || hardware.any { it.fingerprint.equals(fingerprint, ignoreCase = true) }

/** The phone key as the keyring shows it, null for a session with no key. Never saved in the book, so [SavedKey.verified] is always the session's backupConfirmed now. */
internal fun OnboardingSession.ownKey(): SavedKey? = fingerprint.takeIf { it.isNotBlank() }?.let { fp ->
    SavedKey(
        id = "onboard_$fp",
        label = keyName,
        fingerprint = fp,
        xpub = xpub,
        derivationPath = derivationPath,
        source = KeySourceLabel.ThisDevice,
        verified = backupConfirmed,
    )
}

/** The extended keys in the descriptor line of [bsms], in order. Empty when the text is not the shape [walletBsms] writes, which then fails the address check. */
internal fun xpubsIn(bsms: String): List<String> =
    bsms.lines().getOrNull(1)?.substringAfter("sortedmulti(")?.substringBeforeLast("))")?.split(",")?.drop(1)?.map { it.substringAfterLast(']') }.orEmpty()

/** Line 2 of [bsms], the descriptor every wallet_* call names a several-key wallet by. "" when there is none, which Rust refuses. */
internal fun descriptorIn(bsms: String): String = bsms.lines().getOrNull(1)?.trim().orEmpty()

/**
 * "MV3", or "MV4" for a book with phone key names, then every value as "<length in UTF-16 units> <text>\n", so labels, Thai and BSMS
 * newlines need no escaping, followed by the vault/hardware numbers, MV3's single-sig wallets, single-sig number, and App Lock
 * ([APP_LOCK_CODE]), then MV4's phone key names. A book with no phone key name stays MV3, which an older app still reads. `verified` is not
 * written, because a key is here only after Verify Key. Reads MV1 (before hardware wallets), MV2 (before single-sig wallets and App Lock,
 * and pre-f38e8f4 MV2 texts without wallet numbers), MV3 and MV4, with older formats' new fields defaulted.
 */
private object VaultBookCodec {
    private const val MAX_BYTES = 1_048_576
    private val SOURCE_CODE = mapOf(KeySourceLabel.ThisDevice to 0, KeySourceLabel.MebitOther to 1, KeySourceLabel.Jade to 2, KeySourceLabel.TrezorSafe7 to 3)
    private val POLICY_CODE = mapOf(CustodyPolicy.PersonalCustody to 0)

    /** App Lock: 0 no value yet, as every MV3 text before off existed wrote, 1 on, 2 off. */
    private val APP_LOCK_CODE = mapOf(null to 0, true to 1, false to 2)

    /** A device's code is its key source's. */
    private val KIND_CODE = mapOf(WalletKind.JADE to 2, WalletKind.TREZOR_SAFE7 to 3)

    /** The wallet record's address type codes. */
    private val TYPE_CODE = mapOf(AddressType.NATIVE_SEGWIT to 0, AddressType.LEGACY to 1, AddressType.NESTED_SEGWIT to 2, AddressType.TAPROOT to 3)

    /** A hardware wallet's fingerprint names its pairing and its descriptor, and a phone key name's the key it is for, so it is checked here, where the text enters. */
    private val FINGERPRINT = Regex("[0-9a-f]{8}")

    sealed interface Decoded {
        class Ok(val owner: String, val book: VaultBook) : Decoded

        data object Damaged : Decoded

        data object Newer : Decoded
    }

    /** The text for ([owner], [book]), or null when [decode] would not read exactly these values back. Null is never written. */
    fun encodeChecked(owner: String, book: VaultBook, network: KeyNetwork): String? {
        val text = StringBuilder(if (book.phoneKeyNames.isEmpty()) "MV3\n" else "MV4\n")
        text.field(owner)
        text.field(book.keys.size)
        for (key in book.keys) {
            text.field(key.id)
            text.field(key.label)
            text.field(key.fingerprint)
            text.field(key.xpub)
            text.field(key.derivationPath)
            text.field(SOURCE_CODE[key.source] ?: return null)
            text.field(if (key.isMock) 1 else 0)
        }
        text.field(book.vaults.size)
        for (vault in book.vaults) {
            text.field(vault.id)
            text.field(vault.name)
            text.field(vault.m)
            text.field(vault.n)
            text.field(POLICY_CODE[vault.policy] ?: return null)
            text.field(vault.address)
            text.field(vault.bsms)
            text.field(if (vault.hasMockKey) 1 else 0)
            text.field(vault.keyFingerprints.size)
            vault.keyFingerprints.forEach { text.field(it) }
            text.field(vault.keyIds.size)
            vault.keyIds.forEach { text.field(it) }
            text.field(vault.pending)
        }
        text.field(book.hardware.size)
        for (wallet in book.hardware) {
            text.field(wallet.id)
            text.field(wallet.name)
            text.field(KIND_CODE[wallet.kind] ?: return null)
            text.field(TYPE_CODE[wallet.addressType] ?: return null)
            text.field(wallet.fingerprint)
            text.field(wallet.xpub)
            text.field(wallet.address)
            text.field(wallet.pending)
        }
        text.field(book.lastVaultNumber)
        text.field(book.lastHardwareNumber)
        text.field(book.singleSigs.size)
        for (wallet in book.singleSigs) {
            text.field(wallet.id)
            text.field(wallet.name)
            text.field(TYPE_CODE[wallet.addressType] ?: return null)
            text.field(wallet.fingerprint)
            text.field(wallet.xpub)
            text.field(wallet.address)
            text.field(wallet.pending)
        }
        text.field(book.lastSingleSigNumber)
        text.field(APP_LOCK_CODE.getValue(book.appLock))
        if (book.phoneKeyNames.isNotEmpty()) {
            text.field(book.phoneKeyNames.size)
            for ((place, given) in book.phoneKeyNames.entries.sortedBy { it.key.number }) {
                text.field(place.number)
                text.field(given.fingerprint)
                text.field(given.name)
            }
        }
        val encoded = text.toString()
        try {
            encoded.encodeToByteArray(throwOnInvalidSequence = true) // a lone surrogate in a label would not read back
        } catch (e: CharacterCodingException) {
            return null
        }
        val back = decode(encoded, network) as? Decoded.Ok ?: return null
        return encoded.takeIf { back.owner == owner && back.book == book }
    }

    /** Never throws. A version above 4 or a code v4 never writes is Newer, because the rest is not then judged by v4 rules. Anything else encode never writes is Damaged. */
    fun decode(text: String, network: KeyNetwork): Decoded {
        if (text.encodeToByteArray().size > MAX_BYTES || !text.startsWith("MV")) return Decoded.Damaged
        val headerEnd = text.indexOf('\n')
        if (headerEnd < 0) return Decoded.Damaged
        val version = text.substring(2, headerEnd)
        if (version.isEmpty() || version.startsWith("0") || version.any { it !in '0'..'9' }) return Decoded.Damaged
        if (version !in listOf("1", "2", "3", "4")) return Decoded.Newer
        val v2 = version != "1"
        val v3 = v2 && version != "2"
        val fields = Fields(text, headerEnd + 1)
        val owner = fields.text() ?: return Decoded.Damaged
        val keys = buildList {
            repeat(fields.number() ?: return Decoded.Damaged) {
                val id = fields.text() ?: return Decoded.Damaged
                val label = fields.text() ?: return Decoded.Damaged
                val fingerprint = fields.text() ?: return Decoded.Damaged
                val xpub = fields.text() ?: return Decoded.Damaged
                val derivationPath = fields.text() ?: return Decoded.Damaged
                val code = fields.number() ?: return Decoded.Damaged
                val source = SOURCE_CODE.entries.firstOrNull { it.value == code }?.key ?: return Decoded.Newer
                val isMock = fields.flag() ?: return Decoded.Damaged
                add(SavedKey(id, label, fingerprint, xpub, derivationPath, source, verified = true, isMock = isMock))
            }
        }
        val vaults = buildList {
            repeat(fields.number() ?: return Decoded.Damaged) {
                val id = fields.text() ?: return Decoded.Damaged
                val name = fields.text() ?: return Decoded.Damaged
                val m = fields.number() ?: return Decoded.Damaged
                val n = fields.number() ?: return Decoded.Damaged
                val code = fields.number() ?: return Decoded.Damaged
                val policy = POLICY_CODE.entries.firstOrNull { it.value == code }?.key ?: return Decoded.Newer
                val address = fields.text() ?: return Decoded.Damaged
                val bsms = fields.text() ?: return Decoded.Damaged
                val hasMockKey = fields.flag() ?: return Decoded.Damaged
                val count = fields.number() ?: return Decoded.Damaged
                val fingerprints = buildList { repeat(count) { add(fields.text() ?: return Decoded.Damaged) } }
                val keyIds = if (v2) buildList { repeat(fields.number() ?: return Decoded.Damaged) { add(fields.text() ?: return Decoded.Damaged) } } else emptyList()
                val pending = if (v2) fields.text() ?: return Decoded.Damaged else ""
                if (m !in 1..n || count != n || (keyIds.isNotEmpty() && keyIds.size != n)) return Decoded.Damaged
                add(CreatedVault(id, name, m, n, policy, address, bsms, fingerprints, hasMockKey, keyIds, pending))
            }
        }
        val hardware = if (!v2) emptyList() else buildList {
            repeat(fields.number() ?: return Decoded.Damaged) {
                val id = fields.text() ?: return Decoded.Damaged
                val name = fields.text() ?: return Decoded.Damaged
                val kindCode = fields.number() ?: return Decoded.Damaged
                val kind = KIND_CODE.entries.firstOrNull { it.value == kindCode }?.key ?: return Decoded.Newer
                val typeCode = fields.number() ?: return Decoded.Damaged
                val type = TYPE_CODE.entries.firstOrNull { it.value == typeCode }?.key ?: return Decoded.Newer
                val fingerprint = fields.text()?.takeIf(FINGERPRINT::matches) ?: return Decoded.Damaged
                val xpub = fields.text() ?: return Decoded.Damaged
                val address = fields.text() ?: return Decoded.Damaged
                val pending = fields.text() ?: return Decoded.Damaged
                add(HardwareWallet(id, name, kind, type, fingerprint, xpub, address, pending, network))
            }
        }
        // An MV2 text from before f38e8f4 ends here. It reads as no number given, and a new id is still one past every saved id.
        val numbered = v3 || (v2 && !fields.atEnd())
        val lastVault = if (numbered) fields.number() ?: return Decoded.Damaged else 0
        val lastHardware = if (numbered) fields.number() ?: return Decoded.Damaged else 0
        val singleSigs = if (!v3) emptyList() else buildList {
            repeat(fields.number() ?: return Decoded.Damaged) {
                val id = fields.text() ?: return Decoded.Damaged
                val name = fields.text() ?: return Decoded.Damaged
                val typeCode = fields.number() ?: return Decoded.Damaged
                val type = TYPE_CODE.entries.firstOrNull { it.value == typeCode }?.key ?: return Decoded.Newer
                val fingerprint = fields.text()?.takeIf(FINGERPRINT::matches) ?: return Decoded.Damaged
                val xpub = fields.text() ?: return Decoded.Damaged
                val address = fields.text() ?: return Decoded.Damaged
                val pending = fields.text() ?: return Decoded.Damaged
                add(SingleSigRecord(id, name, type, fingerprint, xpub, address, pending, network))
            }
        }
        val lastSingleSig = if (v3) fields.number() ?: return Decoded.Damaged else 0
        val appLock = if (v3) {
            val code = fields.number() ?: return Decoded.Damaged
            (APP_LOCK_CODE.entries.firstOrNull { it.value == code } ?: return Decoded.Newer).key
        } else {
            null
        }
        val phoneKeyNames = if (version != "4") emptyMap() else buildMap {
            repeat(fields.number() ?: return Decoded.Damaged) {
                val place = fields.number()?.let(Place::parse) ?: return Decoded.Damaged
                val fingerprint = fields.text()?.takeIf(FINGERPRINT::matches) ?: return Decoded.Damaged
                val name = fields.text()?.takeIf(String::isNotBlank) ?: return Decoded.Damaged
                if (put(place, PhoneKeyName(fingerprint, name)) != null) return Decoded.Damaged
            }
        }
        return if (fields.atEnd()) Decoded.Ok(owner, VaultBook(keys, vaults, hardware, lastVault, lastHardware, singleSigs, lastSingleSig, appLock, phoneKeyNames)) else Decoded.Damaged
    }

    private fun StringBuilder.field(value: Any) {
        val text = value.toString()
        append(text.length).append(' ').append(text).append('\n')
    }

    /** [digits] as a number when it is written the one way encode writes it. */
    private fun canonical(digits: String): Int? = digits.toIntOrNull()?.takeIf { it >= 0 && it.toString() == digits }

    private class Fields(private val text: String, private var at: Int) {
        fun atEnd(): Boolean = at == text.length

        /** The next field, or null when the text stops short or is not what encode writes. */
        fun text(): String? {
            val space = text.indexOf(' ', at)
            if (space < 0) return null
            val length = canonical(text.substring(at, space)) ?: return null
            val start = space + 1
            if (length > text.length - start - 1 || text[start + length] != '\n') return null
            at = start + length + 1
            return text.substring(start, start + length)
        }

        fun number(): Int? = text()?.let { canonical(it) }

        fun flag(): Boolean? = when (text()) {
            "0" -> false
            "1" -> true
            else -> null
        }
    }
}

/** The button under the Wallet list's notice for [VaultsHealth.KeyGone], and its confirm. */
internal const val START_LIST = "เริ่มรายการใหม่"

/** Why nothing goes into the book while its key is gone, and where to go on. Shown by whatever could not be saved or deleted. No Penpot board has it. */
internal const val START_LIST_FIRST_LINE = "เปิดรายการ Wallet เดิมไม่ได้อีกแล้ว · กด “$START_LIST” ในหน้า Wallet ของคุณ ก่อน"

/** Pure. The Wallet list's line. No Penpot board has it. */
internal fun vaultsNoticeText(health: VaultsHealth): String? = when (health) {
    VaultsHealth.Ok -> null
    VaultsHealth.SaveFailed -> "บันทึก Wallet และกุญแจล่าสุดไม่สำเร็จ จะลองใหม่เมื่อเปิดแอปอีกครั้ง"
    VaultsHealth.Damaged -> "อ่าน Wallet หลายกุญแจและกุญแจที่บันทึกไว้ไม่ได้ กระเป๋าและ 24 คำของคุณยังใช้ได้ตามปกติ"
    VaultsHealth.Newer -> "Wallet และกุญแจถูกบันทึกโดยแอปเวอร์ชันใหม่กว่า อัปเดตแอปเพื่อดูรายการ"
    VaultsHealth.KeyGone -> "ระบบล็อกของเครื่องเปิดรายการ Wallet เดิมไม่ได้อีกแล้ว กุญแจในเครื่องยังใช้ได้ และเหรียญไม่ได้ย้ายไปไหน"
}

/** Why [vaults] did not save a several-key wallet. A book Android cannot decrypt now is not [SavedVaults.judged] while its health is still Ok. No Penpot board has it. */
internal fun walletNotSavedText(vaults: SavedVaults): String = when {
    vaults.health == VaultsHealth.Newer -> "บันทึก Wallet นี้ไม่ได้ เพราะรายการ Wallet ในเครื่องมาจากแอปเวอร์ชันใหม่กว่า อัปเดตแอปแล้วลองอีกครั้ง"
    vaults.health == VaultsHealth.KeyGone -> START_LIST_FIRST_LINE
    !vaults.judged -> "บันทึก Wallet นี้ไม่ได้ เพราะอ่านรายการ Wallet เดิมในเครื่องไม่ได้ รายการเดิมไม่ถูกเขียนทับ"
    else -> "บันทึก Wallet นี้ไม่สำเร็จ ลองอีกครั้ง"
}

/** One line, or nothing while the book is Ok. */
@Composable
internal fun VaultsNotice(vaults: SavedVaults) {
    vaultsNoticeText(vaults.health)?.let {
        Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("vaults_notice"))
        Spacer(modifier = Modifier.height(12.dp))
    }
}

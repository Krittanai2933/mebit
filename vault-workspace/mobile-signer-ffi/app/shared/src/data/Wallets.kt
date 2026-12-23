package com.mebit.app.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import com.mebit.app.EraseResult
import com.mebit.app.EveryRead
import com.mebit.app.Marker
import com.mebit.app.Place
import com.mebit.app.Why
import com.mebit.app.PlainFile
import com.mebit.app.ReadResult
import com.mebit.app.SecureShelf
import com.mebit.app.StoreProbe
import com.mebit.app.VaultsProbe
import com.mebit.app.keyName
import com.mebit.app.walletName
import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.HotScan
import com.mebit.ffi.signer.HotTx
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.SoftwareAccountKey
import com.mebit.ffi.signer.WalletBalance
import com.mebit.ffi.signer.generateSoftwareMultisigKey
import com.mebit.ffi.signer.hotForgetScanState
import com.mebit.ffi.signer.restoreSoftwareMultisigKey
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.time.Clock

/** One wallet in memory. Nothing here is shared with another wallet, so one wallet's pay-twice guard, held payment or draft cannot reach another. */
class OpenWallet internal constructor(val place: Place, val session: OnboardingSession, val chain: SingleSigWallet) {
    private var draft: SendDraft? = null
    private var draftType: AddressType? = null

    /** The draft for the wallet's current address type. Made on first use, because a draft asks the core for a size. A new type means a new draft, which loses nothing: the type changes only before any payment. */
    val sendDraft: SendDraft
        get() {
            val type = session.addressType
            draft?.takeIf { draftType == type }?.let { return it }
            return SendDraft(type).also {
                draft = it
                draftType = type
            }
        }
}

/** Why a wallet cannot be added now. */
enum class AddRefusal {
    /** Every place is taken. */
    Full,

    /** A wallet here is only in memory, because this phone has no passcode or a save failed. A second one would make it worse. */
    NotSavedHere,

    /** A listed wallet has not finished setup. So at most one can be unfinished, and a cold start knows which to resume. */
    SetupUnfinished,

    /** A place did not open this run but may at the next launch, and its words are unknown, so they could be added a second time. */
    Unopened,
}

/** How a [Wallets.remove] ended. Only [Removed] erased anything. */
sealed interface WalletRemoval {
    data object Removed : WalletRemoval

    /** A vault uses this key, or may, because the book could not be judged. */
    data object InVault : WalletRemoval

    /** The owner check did not pass. */
    class Refused(val result: UnlockResult) : WalletRemoval

    /**
     * The wallet's words are only in memory, or no other saved wallet past setup could take over the book, or the book could not be handed
     * over, or the erase failed, or an older guard could not move. Nothing left memory.
     */
    data object NotErased : WalletRemoval
}

/** How [Wallets.removeKey], [Wallets.removeBrokenKey] or [KeyringStore.tryDelete] ended. Only [Removed] erased the key. */
sealed interface KeyRemoval {
    data object Removed : KeyRemoval

    /** The owner check did not pass. */
    data object Refused : KeyRemoval

    /** The key is only in memory, the book could not be judged or handed over, or the erase failed. */
    data object NotErased : KeyRemoval
}

/** A phone key's place whose record can never open in this build. The Keyring lists it, so the user can remove it and import its 24 words again. */
class BrokenKey(val place: Place, val cause: Cause, val name: String = place.keyName)

/** What an unlock did. */
internal sealed interface Every {
    /** The owner check refused, or nothing could be read this moment. Nothing is installed. */
    class Refused(val result: UnlockResult) : Every

    /** At least one wallet is in memory. [resume] is the one to open. */
    class Open(val resume: OpenWallet) : Every

    /** No wallet opened, none ever will, and no saved book is left to open. Only Forget helps. */
    class Broken(val cause: Cause) : Every
}

/**
 * Every wallet this phone holds, in memory. The store is the truth about what exists. This list is derived from it at the unlock and
 * kept in step by [beginAdd] and [remove], its only writers. Sessions write their own records and never see this list, except through
 * the read-only `onPhone` check, so two wallets never coordinate a write.
 *
 * Holds at least one entry at all times: an empty wallet at place 1 until the unlock or the first create, because the nav host needs a session for Welcome.
 * At most one entry with no key can take one, because [beginAdd] reuses it. An empty entry at a place a record that never opens holds
 * (the one a book with no phone key opens on, [emptyEntry]) cannot, and stays beside it, because the start Stop may name it.
 */
class Wallets internal constructor(
    private val shelf: SecureShelf,
    /** The one-key pay-twice guard file, which the book's Jade and Trezor wallets share ([HardwareWallets]). */
    internal val payments: PendingPayments = PendingPayments(null),
    private val lastUsed: PlainFile? = null,
    internal val forgetBook: () -> Unit = {},
    private val forgetScans: () -> Unit = { hotForgetScanState() },
    private val newKey: (String, KeyNetwork, UInt) -> SoftwareAccountKey = { p, n, a -> generateSoftwareMultisigKey(p, n, a) },
    private val restoreKey: (List<String>, String, KeyNetwork, UInt) -> SoftwareAccountKey = { w, p, n, a -> restoreSoftwareMultisigKey(w, p, n, a) },
    private val newChain: () -> SingleSigWallet = { SingleSigWallet() },
    /** The several-key wallets' balance and history reads, each named by its BSMS line 2. */
    private val vaultCore: DescribedCore = DescribedCore(),
    private val nowSeconds: () -> Long = { Clock.System.now().epochSeconds },
    /** The several-key wallets' pay-twice guards, keyed by [vaultGuardKey], in a file apart from [payments], whose format a vault line would break. */
    internal val vaultPayments: PendingPayments = PendingPayments(null),
    /** The book's Jade and Trezor wallets, whose key and address type no phone wallet may take. */
    private val bookHardware: () -> List<HardwareWallet> = { emptyList() },
    /** The name the book holds for the phone key at a place ([VaultBook.phoneKeyNames]). */
    private val bookKeyName: (Place) -> PhoneKeyName? = { null },
    /** Whether the book holds an answer to App Lock ([SavedVaults.answersAppLock]). */
    private val bookAnswersAppLock: () -> Boolean = { false },
    /** Testnet's fingerprints, one a line, in the app folder both networks can reach ([noteTestnetKeys]). Null where the phone has no such folder. */
    private val testnetKeys: PlainFile? = null,
    /** Null when passed, else why not. */
    private val bookOwnerCheck: suspend (String) -> UnlockResult? = { null },
    private val canPersistBook: () -> Boolean = { true },
    private val probeBook: () -> VaultsProbe = { VaultsProbe.Empty },
) {
    /** The network of this phone's shelf, which every wallet and read here follows. */
    val network: KeyNetwork get() = shelf.network

    private val saved = mutableMapOf<Place, SavedWallet>()

    private fun savedAt(place: Place) = saved.getOrPut(place) { SavedWallet(shelf.store(place)) }

    private fun empty(place: Place) = OpenWallet(
        place,
        OnboardingSession(
            savedAt(place), newKey, restoreKey,
            forgetScans = {}, // one wallet leaving keeps the others' scans, and forgetEvery clears them all
            payments = payments,
            forgetVaults = {}, // the book is the phone's, and only forgetEvery erases it
            place = place,
            onTestnet = { fingerprint -> onTestnet(fingerprint) },
            onPhone = { fingerprint -> all.any { it.place != place && it.session.fingerprint.equals(fingerprint, ignoreCase = true) } || heldBackGuard(fingerprint) != null },
            heldBack = ::heldBackGuard,
            hardwareWith = { fingerprint, type -> bookHardware().firstOrNull { it.fingerprint.equals(fingerprint, ignoreCase = true) && it.addressType == type }?.name },
            givenName = { bookKeyName(place) },
        ),
        newChain(),
    )

    var all: List<OpenWallet> by mutableStateOf(listOf(empty(Place.FIRST)))
        private set

    /** Places that hold something this run could not open. Occupied, so never reused and never written. */
    var unopened: Map<Place, UnlockResult> by mutableStateOf(emptyMap())
        private set

    /** What to call the key at a place that did not open. Its fingerprint is unknown, so the place's given name stands for it. */
    internal fun unopenedName(place: Place): String = bookKeyName(place)?.name ?: place.keyName

    private enum class ShelfState { Initial, Locked, Ready }

    private var shelfState by mutableStateOf(ShelfState.Initial)

    /** A place that did not open may open at the next launch, so a wallet whose fingerprint this run cannot know may be on the phone. A Broken place never opens in this build. */
    internal val unreadMayOpen: Boolean
        get() = unopened.values.any { it !is UnlockResult.Broken }

    /**
     * The older guards (flag 8) not in the guard file yet, each with its record's fingerprint, by place: those of records read during an
     * owner check, and those of records whose install failed and whose move the file refused. A Forget moves them all to the guard file
     * first, [removeBrokenKey] the one of its place, and [heldBackGuard] those of a key that is coming in or paying.
     */
    private var oldGuards = emptyMap<Place, Pair<String, SingleSigWallet.UnconfirmedSend>>()

    /**
     * Every read and write of [oldGuards] holds it, a move into the guard file included, so a guard one thread moved and dropped never
     * comes back from another thread's older copy of the map, to be moved again after its payment settled. Taken before [PendingPayments]'
     * own lock and never inside it, and never held across a suspension.
     */
    private val oldGuardsLock = SynchronizedObject()

    /**
     * Moves the held guards [which] picks into the guard file, drops each that moved, and gives those still held back. With [erasing] their
     * records go next, so a damaged file takes them too ([PendingPayments.keptForErase]).
     */
    private fun moveOldGuards(erasing: Boolean = false, which: (Place, String) -> Boolean) = synchronized(oldGuardsLock) {
        val held = oldGuards.filter { (place, g) -> which(place, g.first) }
        val moved = held.filter { (_, g) -> if (erasing) payments.keptForErase(g.first, g.second) else payments.moved(g.first, g.second) }.keys
        oldGuards = oldGuards - moved
        held - moved
    }

    /**
     * An older guard of the key [fingerprint], read from a record that did not install, that is still not in the guard file, or null.
     * Tries the move again first. While one is held back, that key cannot come in by an import or a passphrase ([OnboardingSession]'s
     * onPhone), and a key of it that is already in stops every payment on it ([OnboardingSession.unconfirmedSend]), so no wallet of it
     * can pay while the guard is only in its record and in memory.
     */
    private fun heldBackGuard(fingerprint: String): SingleSigWallet.UnconfirmedSend? =
        moveOldGuards { _, f -> f.equals(fingerprint, ignoreCase = true) }.values.firstOrNull()?.second

    /**
     * An older guard of a key wherever this phone keeps it, for a device wallet of the same words, which can pay without the phone's
     * key: in the session of that key, held back ([heldBackGuard]) when its record did not install, or in the guard file.
     */
    internal val keyGuards = object : KeyGuards {
        private fun session(fingerprint: String) = listed.firstOrNull { it.session.fingerprint.equals(fingerprint, ignoreCase = true) }?.session

        override fun of(fingerprint: String): SingleSigWallet.Unsettled? {
            // No answer from the session is not the last word: a key delete that runs now empties it, and the guard stays in the file.
            session(fingerprint)?.unconfirmedSend()?.let { return it }
            val held = heldBackGuard(fingerprint) // first, because it tries the move into the file again
            return payments.of(fingerprint) ?: held
        }

        override fun settle(fingerprint: String, guard: SingleSigWallet.Unsettled): Boolean {
            session(fingerprint)?.let { return it.clearUnconfirmedSend(guard) }
            if (guard is SingleSigWallet.UnconfirmedSend && heldBackGuard(fingerprint)?.txid == guard.txid) return false
            return payments.settle(fingerprint, guard)
        }
    }

    /** The wallets a list may show: a real key that is not a staged import. The one rule behind 3.5, 4.3.0, 4.4.0 and the keyring. */
    val listed: List<OpenWallet>
        get() = all.filter { it.session.words.size >= 12 && it.session.saved != SaveState.Staged }

    /** The wallet at [place]. Every Stop names a place in this list, because only [remove] drops one and it rewrites the Back stack in the same snapshot. */
    fun at(place: Place): OpenWallet = all.first { it.place == place }

    /** A shelf with no record, or none any key opens (KeyGone), is still a phone in use while a book is saved, so its unlock opens the book. */
    private fun combineProbe(shelfProbe: StoreProbe): StoreProbe = when (shelfProbe) {
        StoreProbe.Empty, StoreProbe.KeyGone -> when (val bp = probeBook()) {
            VaultsProbe.Empty -> shelfProbe
            VaultsProbe.Present -> StoreProbe.Present
            is VaultsProbe.Unavailable -> StoreProbe.Unavailable(bp.why)
        }
        else -> shelfProbe
    }

    /**
     * The cold start of this process. Reads the marker and the probe, runs the pure [reinstallPolicy], and does what it says
     * (erase an orphan, write the marker). Never wipes on doubt. Returns the probe to decide the boot with and a one-time notice.
     */
    fun start(): WalletStart {
        val store = shelf.store(Place.FIRST)
        val marker = store.marker()
        var probe = combineProbe(store.probe())
        var notice: StartNotice? = null
        when (reinstallPolicy(marker, probe)) {
            ReinstallAction.None -> Unit
            ReinstallAction.MarkEmpty -> store.writeMarker(Marker.Empty)
            ReinstallAction.MarkKept -> store.writeMarker(Marker.Kept)
            ReinstallAction.WipeOrphan -> if (shelf.eraseEvery()) {
                forgetBook()
                store.writeMarker(Marker.Empty)
                probe = combineProbe(store.probe())
                notice = StartNotice.OrphanWiped
            } else {
                // The wipe failed, so the wallet stays and counts as the user's. Another try at the next launch could erase it after they began to rely on it.
                store.writeMarker(Marker.Kept)
            }
            ReinstallAction.Vanished -> {
                store.writeMarker(Marker.Empty)
                notice = StartNotice.WalletVanished
            }
        }
        shelfState = if (probe == StoreProbe.Empty) ShelfState.Ready else ShelfState.Locked
        return WalletStart(probe, notice)
    }

    /** One owner check, every record read, every record installed. With no record that opens, the saved book opens the app on its own owner check. */
    internal suspend fun unlockEvery(reason: String): Every {
        val read = when (val r = shelf.readEvery(reason)) {
            is EveryRead.Refused -> return Every.Refused(savedAt(Place.FIRST).decoded(r.result))
            is EveryRead.Found -> r
        }
        val found = decodedEvery(read)
        val book = probeBook()
        if (noneOpens(found)) bookOnly(book, reason, ownerShown = read.ownerShown())?.let { return it }
        if (found.values.any { it is UnlockResult.Opened } || (noneOpens(found) && book == VaultsProbe.Present)) {
            shelf.store(Place.FIRST).writeMarker(Marker.Kept)
        }
        return withContext(Dispatchers.Default) { installEvery(found, book) } // derives once per wallet
    }

    private fun decodedEvery(read: EveryRead.Found) = read.places.mapValues { (place, r) -> savedAt(place).decoded(r) }

    /** No place opened and none may open later: every place holds a record that can never open, or there is none. */
    private fun noneOpens(found: Map<Place, UnlockResult>) = found.values.all { it is UnlockResult.Broken }

    /** A place gave bytes, so the OS owner check passed during this read, and the book's own check would ask a second time for nothing. */
    private fun EveryRead.Found.ownerShown() = places.values.any { it is ReadResult.Bytes }

    /**
     * When no record opens, the saved book alone makes this the owner's phone, so its owner check decides: null when it passed, else the
     * refusal. A book that cannot be read this moment stays locked, never a recovery screen. Null with no book, where [afterEveryRead] decides.
     */
    private suspend fun bookOnly(book: VaultsProbe, reason: String, ownerShown: Boolean): Every.Refused? = when (book) {
        VaultsProbe.Present -> if (ownerShown) null else bookOwnerCheck(reason)?.let { Every.Refused(it) }
        is VaultsProbe.Unavailable -> Every.Refused(UnlockResult.Unavailable(book.why))
        VaultsProbe.Empty -> null
    }

    /** Builds the new list and swaps it in one write, so an unlock that opens nothing leaves everything as it was. */
    private fun installEvery(found: Map<Place, UnlockResult>, book: VaultsProbe): Every {
        val installed = mutableListOf<OpenWallet>()
        val left = LinkedHashMap<Place, UnlockResult>()
        val guards = mutableMapOf<Place, Pair<String, SingleSigWallet.UnconfirmedSend>>()
        for ((place, r) in found) {
            if (r !is UnlockResult.Opened) {
                left[place] = r
                continue
            }
            val w = all.firstOrNull { it.place == place } ?: empty(place) // the empty first wallet is reused, so a reference taken before the unlock stays good
            if (w.session.install(r.record, r.version, r.oldGuard)) {
                installed += w
            } else {
                left[place] = UnlockResult.Broken(Cause.Corrupt)
                // Into the guard file now, so every wallet of this key stops from here on. One the file cannot take yet stays held back ([heldBackGuard]).
                r.oldGuard?.let { if (!payments.moved(r.record.fingerprint, it)) guards[place] = r.record.fingerprint to it }
            }
        }
        synchronized(oldGuardsLock) { oldGuards = guards }
        val sorted = installed.sortedBy { it.place.number }
        val outcome = afterEveryRead(sorted, left, book)
        if (outcome is Every.Open) {
            Snapshot.withMutableSnapshot {
                all = sorted.ifEmpty { listOf(outcome.resume) }
                unopened = left
                shelfState = ShelfState.Ready
            }
        }
        return outcome
    }

    /**
     * Whether this phone's first setup got past App Lock, its last step, asked once an unlock installed the keys. The answer is kept in the
     * book, and in the record of a key whose App Lock was turned on there, as every build before the book held it wrote. A saved book alone
     * proves nothing, because naming the key on Key Created saves one before App Lock shows. Neither holding an answer means the app stopped
     * before App Lock, for example killed on Key Created, so it opens there. A phone with no key to set up is past it.
     */
    internal suspend fun appLockAnswered(): Boolean = withContext(Dispatchers.Default) {
        listed.isEmpty() || listed.any { it.session.appLockEnabled } || bookAnswersAppLock()
    }

    /** Pure. An unfinished wallet opens at Address Type before anything else, then the last used, then the lowest place. */
    internal fun resumeAt(installed: List<OpenWallet>, last: Place?): OpenWallet =
        installed.firstOrNull { !it.session.addressTypeConfirmed } ?: installed.firstOrNull { it.place == last } ?: installed.first()

    private fun lastUsedPlace(): Place? = lastUsed?.read()?.trim()?.toIntOrNull()?.let(Place::parse)

    /**
     * A place that could not be read this moment never turns into a recovery screen, so anything but Broken stays Locked. When no place opens,
     * a saved [book] opens the app with no phone key, its records that never open listed as [brokenKeys], and only with no book is it the
     * recovery screen. [unlockEvery] has run the book's owner check by then.
     */
    internal fun afterEveryRead(installed: List<OpenWallet>, left: Map<Place, UnlockResult>, book: VaultsProbe = probeBook()): Every = when {
        installed.isNotEmpty() -> Every.Open(resumeAt(installed, lastUsedPlace()))
        left.values.any { it !is UnlockResult.Broken } -> Every.Refused(left.values.first { it !is UnlockResult.Broken })
        else -> when (book) {
            VaultsProbe.Present -> Every.Open(emptyEntry(left.keys))
            is VaultsProbe.Unavailable -> Every.Refused(UnlockResult.Unavailable(book.why))
            VaultsProbe.Empty -> Every.Broken((left.values.firstOrNull() as UnlockResult.Broken?)?.cause ?: Cause.Missing)
        }
    }

    /**
     * The empty entry a book with no phone key opens on: the first one in memory, reused so a reference taken before the unlock stays good,
     * at the lowest place no record holds, so a key added later is written to a free place. With every place taken it waits at the first,
     * where [addRefusal] says Full until a record is removed.
     */
    private fun emptyEntry(taken: Set<Place>): OpenWallet {
        val place = Place.all.firstOrNull { it !in taken } ?: Place.FIRST
        return all.firstOrNull { it.place == place && it.session.words.isEmpty() } ?: empty(place)
    }

    /** The Locked Forget's owner check. Reads every record and keeps only their older guards. Null when the owner is proven, else why not, and never [Every.Open]. */
    internal suspend fun proveOwner(reason: String): Every? = when (val read = shelf.readEvery(reason)) {
        is EveryRead.Refused -> Every.Refused(savedAt(Place.FIRST).decoded(read.result))
        is EveryRead.Found -> {
            val found = decodedEvery(read)
            val guards = found.mapNotNull { (place, r) -> (r as? UnlockResult.Opened)?.let { o -> o.oldGuard?.let { place to (o.record.fingerprint to it) } } }.toMap()
            synchronized(oldGuardsLock) { oldGuards = guards }
            when {
                found.values.any { it is UnlockResult.Opened } -> null
                noneOpens(found) -> when (val book = probeBook()) {
                    VaultsProbe.Empty -> Every.Broken((found.values.firstOrNull() as UnlockResult.Broken?)?.cause ?: Cause.Missing)
                    else -> bookOnly(book, reason, ownerShown = read.ownerShown())
                }
                else -> Every.Refused(found.values.first { it !is UnlockResult.Broken })
            }
        }
    }

    /**
     * Forget on the unlock screen: every wallet, the book and the scans. The older guards move first or nothing is erased.
     * The guards themselves stay, so the same words imported again still refuse until that payment settles.
     */
    fun forgetEvery(): Boolean {
        if (moveOldGuards(erasing = true) { _, _ -> true }.isNotEmpty()) return false
        if (!shelf.eraseEvery()) return false
        shelf.store(Place.FIRST).writeMarker(Marker.Empty)
        forgetScans()
        forgetBook()
        lastUsed?.delete()
        all.forEach { it.session.clear() }
        // Outside the snapshot below, so a vault read that lands on another thread meanwhile cannot make its apply fail.
        synchronized(vaultWriteLock) {
            vaultGeneration++
            vaultReads.clear()
        }
        Snapshot.withMutableSnapshot {
            all = listOf(empty(Place.FIRST))
            unopened = emptyMap()
            shelfState = ShelfState.Ready
        }
        return true
    }

    /** Some listed wallet holds words the phone has not kept, so leaving this network or adding a wallet would lose or mix them. */
    fun wordsOnlyInMemory(): Boolean = listed.any { it.session.saved != SaveState.Saved }

    /**
     * What stops a switch of network for the listed wallets' sessions. Their [OnboardingSession.notSavedBecause] tells a phone that cannot hold
     * a wallet from the rest. A save still owed ([savesPending]) holds the switch too, as after the lock went away: the switch would drop the
     * words that save needs.
     */
    fun switchHold(): SwitchHold {
        val unsaved = listed.filter { it.session.saved != SaveState.Saved }
        return when {
            unsaved.any { it.session.notSavedBecause == Why.NoScreenLock } -> SwitchHold.PhoneCannotHold
            unsaved.isNotEmpty() || listed.any { it.session.lastSaveFailed } || savesPending -> SwitchHold.Unsaved
            else -> SwitchHold.Clear
        }
    }

    /** Null when a wallet can be added. */
    fun addRefusal(): AddRefusal? = when {
        wordsOnlyInMemory() -> AddRefusal.NotSavedHere
        listed.any { !it.session.addressTypeConfirmed } -> AddRefusal.SetupUnfinished
        unreadMayOpen -> AddRefusal.Unopened
        all.none(::isUsableEntry) && firstFreePlace() == null -> AddRefusal.Full
        else -> null
    }

    private fun isEmptyEntry(w: OpenWallet) = w.session.words.isEmpty() || w.session.saved == SaveState.Staged

    /** An empty entry a new key can be written from: a record that never opens may hold its place until it is removed ([emptyEntry]). */
    private fun isUsableEntry(w: OpenWallet) = isEmptyEntry(w) && w.place !in unopened

    /** The lowest place no wallet holds and no unopened record holds. A wallet's number is its place, so a removed number comes back. */
    private fun firstFreePlace(): Place? = Place.all.firstOrNull { p -> all.none { it.place == p } && p !in unopened }

    /**
     * The wallet a Create or an Import fills, or null with [addRefusal] saying why. Never writes: the new wallet writes itself through
     * its own session at the moment the key exists. Reuses an empty entry, or one holding a staged import, so an abandoned add leaves
     * nothing to clean up. App Lock lives in the book, so the new key's record never carries it.
     */
    fun beginAdd(): OpenWallet? {
        if (addRefusal() != null) return null
        all.firstOrNull(::isUsableEntry)?.let { return it }
        val place = firstFreePlace() ?: return null
        val w = empty(place)
        all = (all + w).sortedBy { it.place.number } // an unusable empty entry stays, because a Stop may name it ([at])
        return w
    }

    /**
     * Removes ONLY the phone key [w] from secure storage and memory once [ownerCheck] passes, even if it is the last phone key and even if
     * wallets in [book] reference its fingerprint. Moves [w]'s App Lock flag into [book] and hands [book] over to another saved phone key or
     * [DEVICE_BOOK_OWNER] before erasing, so surviving wallets, keys and App Lock outlive this deletion and survive cold restarts. Another
     * key's flag stays in its own record. Places that never open may remain: with the book saved, the next cold start opens on it
     * ([afterEveryRead]) and lists them as [brokenKeys].
     */
    suspend fun removeKey(
        w: OpenWallet,
        book: SavedVaults,
        ownerCheck: suspend () -> Boolean,
        onGone: (next: OpenWallet) -> Unit = {},
    ): KeyRemoval {
        if (w.session.saved != SaveState.Saved) return KeyRemoval.NotErased
        val owner = w.session.vaultsOwner() ?: return KeyRemoval.NotErased
        withContext(Dispatchers.Default) { book.sync() }
        if (!book.canHandOver(owner)) return KeyRemoval.NotErased
        if (!ownerCheck()) return KeyRemoval.Refused
        if (w.session.appLockEnabled && !book.takeAppLock()) return KeyRemoval.NotErased
        if (!book.handOver(owner, otherSavedOwner(w) ?: DEVICE_BOOK_OWNER)) return KeyRemoval.NotErased
        if (!w.session.forgetSavedWallet()) return KeyRemoval.NotErased
        if (probeBook() != VaultsProbe.Empty) shelf.store(Place.FIRST).writeMarker(Marker.Kept)
        val remaining = all - w
        val nextAll = remaining.ifEmpty { listOf(empty(Place.all.first { it !in unopened })) } // the place of [w] is free now, so there is one
        val nextOpen = nextAll.first()
        Snapshot.withMutableSnapshot {
            all = nextAll
            shelfState = ShelfState.Ready
            onGone(nextOpen)
        }
        dropKeyName(w.place, book)
        return KeyRemoval.Removed
    }

    /** The first saved phone key other than [w], as the book's owner, or null when [w] is the only one. */
    private fun otherSavedOwner(w: OpenWallet): String? =
        listed.firstNotNullOfOrNull { if (it.place != w.place && it.session.saved == SaveState.Saved) it.session.vaultsOwner() else null }

    /** The places whose record can never open in this build, in place order, for the Keyring. */
    val brokenKeys: List<BrokenKey>
        get() = unopened.mapNotNull { (place, r) -> (r as? UnlockResult.Broken)?.let { BrokenKey(place, it.cause, unopenedName(place)) } }.sortedBy { it.place.number }

    /**
     * Erases the record at [place], which can never open, once [ownerCheck] passes: the same device check as any key's delete, since no key
     * opens it. Leaves every other record, the book and the guards as they are. Refused before the check while the stored book is not current
     * under a key this phone holds or [DEVICE_BOOK_OWNER] ([SavedVaults.ownedByKnown]): the record may be the owner the book names. An older
     * guard read from the record moves to the guard file first, as a Forget moves it, or nothing is erased.
     */
    suspend fun removeBrokenKey(place: Place, book: SavedVaults, ownerCheck: suspend () -> Boolean): KeyRemoval {
        if (unopened[place] !is UnlockResult.Broken) return KeyRemoval.NotErased
        withContext(Dispatchers.Default) { book.sync() }
        if (!book.ownedByKnown()) return KeyRemoval.NotErased
        if (!ownerCheck()) return KeyRemoval.Refused
        if (moveOldGuards(erasing = true) { p, _ -> p == place }.isNotEmpty()) return KeyRemoval.NotErased
        if (savedAt(place).forget() !is EraseResult.Erased) return KeyRemoval.NotErased
        if (probeBook() != VaultsProbe.Empty) shelf.store(Place.FIRST).writeMarker(Marker.Kept)
        synchronized(oldGuardsLock) { oldGuards = oldGuards - place }
        unopened = unopened - place
        dropKeyName(place, book)
        return KeyRemoval.Removed
    }

    /** After the key at [place] is erased. The key is gone either way, so a name the book cannot drop now stays until [Names] drops it, at the next rename or the next key here. */
    private fun dropKeyName(place: Place, book: SavedVaults) {
        if (place in book.current.phoneKeyNames) book.editSaved { it.copy(phoneKeyNames = it.phoneKeyNames - place) }
    }

    /**
     * Copies App Lock from the key records into the book, its home, so it outlives every key. A book that holds a value keeps it
     * ([SavedVaults.takeAppLock]), so a record's flag never turns back on an App Lock the book turned off, and the flags stay in the
     * records. Only once the book is saved to the store: one kept in memory only would lose it at the next launch. After each book sync.
     */
    internal fun moveAppLockInto(book: SavedVaults) {
        if (listed.none { it.session.appLockEnabled } || book.saving != BookSaving.Ready) return
        book.takeAppLock()
    }

    /**
     * Whether App Lock is in force: the book's value once it holds one, and while it holds none, any listed key's flag. On while the book
     * cannot be [SavedVaults.judged]: a book this run has not read, could not read, or read as damaged or newer may hold on, and the key
     * records' flags prove nothing about a value only the book holds, as after its key was removed.
     */
    fun appLockInForce(book: SavedVaults): Boolean = !book.judged || (book.current.appLock ?: listed.any { it.session.appLockEnabled })

    /**
     * From 4.1.1. Only a saved wallet whose own copy opens under the owner check, the same OS check as a Forget, with its fingerprint, because
     * any other holds its words only in memory. Refused while the key is in a vault or the book cannot be judged. The book is handed over
     * before the erase, to a saved wallet past setup, whose key can no longer change, so a crash at any point leaves it owned by a wallet that exists.
     * [onGone] rewrites the Back stack in the snapshot that drops the wallet, so no frame can show a Stop whose wallet is gone.
     */
    suspend fun remove(w: OpenWallet, book: SavedVaults, reason: String, onGone: (next: OpenWallet) -> Unit): WalletRemoval {
        if (w.session.saved != SaveState.Saved) return WalletRemoval.NotErased
        val fingerprint = w.session.fingerprint
        withContext(Dispatchers.Default) { book.sync() }
        if (book.usesKey(fingerprint) != false) return WalletRemoval.InVault
        val next = listed.firstOrNull { it.place != w.place && it.session.saved == SaveState.Saved && !it.session.inFirstSetup && it.session.addressTypeConfirmed }
            ?: return WalletRemoval.NotErased
        val oldGuard = when (val r = savedAt(w.place).open(reason)) {
            is UnlockResult.Opened -> {
                if (r.record.fingerprint != fingerprint) return WalletRemoval.NotErased // this place no longer holds the wallet the user named
                r.oldGuard?.let { r.record.fingerprint to it }
            }
            is UnlockResult.Broken -> return WalletRemoval.NotErased // the copy can never open, so the words live only in memory
            else -> return WalletRemoval.Refused(r)
        }
        if (!book.handOver(fingerprint, next.session.vaultsOwner() ?: return WalletRemoval.NotErased)) return WalletRemoval.NotErased
        if (!w.session.forgetSavedWallet(oldGuard)) return WalletRemoval.NotErased
        Snapshot.withMutableSnapshot {
            all = all - w
            onGone(next)
        }
        return WalletRemoval.Removed
    }

    /**
     * The book's owners. Allows 0 phone keys when [canPersistBook] holds and the shelf was read or probed empty. A key this run cannot name,
     * because its place did not open or it is only in memory, makes [VaultOwners.everyPlaceOpened] false, so no book is deleted as left
     * behind. Null before the unlock, when nothing is known.
     */
    fun vaultOwners(): VaultOwners? {
        val owners = all.mapNotNull { it.session.vaultsOwner() }
        val unknown = unopened.isNotEmpty() || all.any { it.session.words.isNotEmpty() && it.session.saved != SaveState.Saved }
        if (owners.isNotEmpty()) {
            return VaultOwners(owners, everyPlaceOpened = !unknown, earlier = all.flatMap { it.session.earlierVaultsOwners() })
        }
        if (!canPersistBook()) return null
        val emptyShelfKnown = when (shelfState) {
            ShelfState.Ready -> true
            ShelfState.Locked -> false
            ShelfState.Initial -> shelf.store(Place.FIRST).probe() == StoreProbe.Empty
        }
        return if (emptyShelfKnown) VaultOwners(emptyList(), everyPlaceOpened = !unknown) else null
    }

    /** Every phone key, in place order. */
    fun ownKeys(): List<SavedKey> = listed.mapNotNull { it.session.ownKey() }

    /**
     * The first phone key among [keys] that the phone does not hold, or null. A wallet made from such a key would outlive it, so every
     * create asks this first. A device's key of the same words is not one. Asks the store and tries every owed save once more
     * ([saveOwed]). A store that cannot answer now has proved nothing, so no phone key counts as held then. Never prompts.
     */
    fun notKept(keys: List<SavedKey>): OpenWallet? {
        val picked = listed.filter { w -> keys.any { it.id == w.session.ownKey()?.id } }
        if (picked.isEmpty()) return null
        val answered = saveOwed()
        return picked.firstOrNull { !answered || !it.session.keptOnPhone }
    }

    /**
     * Every phone key and every key [book] saves, or null while one could be missing: [book] cannot be judged, or a place did not open.
     * Unlike [KeyringStore.keys] it keeps a phone key whose fingerprint a saved key shares, because that one may be at another account.
     */
    fun wholeKeyring(book: SavedVaults): List<SavedKey>? =
        if (book.judged && unopened.isEmpty()) ownKeys() + book.current.keys else null

    /**
     * Called when the app returns and whenever the gate reads the phone's lock again ([lockPresent]). While the lock is gone, every wallet
     * with a saved copy owes a save, because removing the lock deletes or invalidates the key that copy is sealed to, and nothing is
     * written: no key can be made without the lock. With the lock, every owed save is tried ([saveOwed]). True while one is still owed or
     * the store could not answer, so the caller tries again shortly.
     */
    fun lockRead(lockPresent: Boolean): Boolean {
        if (!lockPresent) {
            all.forEach { it.session.saveAgainLater() }
            return false
        }
        val answered = saveOwed()
        return savesPending || !answered
    }

    /**
     * Repeats each session's failed save. First marks every saved wallet when the store holds no copy that opens, for a lock removed and
     * set again unseen: Android then keeps the files without their key (KeyGone), and iOS deletes the items (Empty). All of them at once,
     * because the probe speaks for the whole store and answers Present again after the first save. False when the store could not answer.
     */
    private fun saveOwed(): Boolean {
        val probe = if (all.any { it.session.saved == SaveState.Saved }) shelf.store(Place.FIRST).probe() else null
        if (probe == StoreProbe.KeyGone || probe == StoreProbe.Empty) all.forEach { it.session.saveAgainLater() }
        all.forEach { it.session.flushPendingSave() }
        return probe !is StoreProbe.Unavailable
    }

    /** Whether a wallet owes a save that failed. State, so the gate can try again when one fails. */
    val savesPending: Boolean get() = all.any { it.session.savePending }

    /**
     * One vault's last read this run: the core's balance answer, or null for a read that failed, when it ended, and the transactions asked
     * with that balance. [history] is null when none were asked (a list read, or a balance that did not reach the end of both chains), a
     * failure when they were asked and did not come, else the list. Only [readVault] writes one, so it is null beside any balance that is not
     * COMPLETE.
     */
    private class VaultRead(val snapshot: WalletBalance?, val atSeconds: Long, val history: Result<List<HotTx>>? = null) {
        /**
         * Whether this read, while fresh, spares a pass another read. Any read spares a list. A detail is spared by one that asked the history,
         * failed or not, so a failure costs a minute as a failed balance does, and by one whose balance did not complete, which no history can follow.
         */
        fun answers(withHistory: Boolean): Boolean = !withHistory || history != null || snapshot?.scan != HotScan.COMPLETE
    }

    /**
     * Each vault's last read, keyed by its receive address, which only its keys and m make, so a book edit that renumbers ids never moves
     * a figure to another vault. In memory only, because plain files hold no amount. State, so a card redraws when its read lands.
     */
    private val vaultReads = mutableStateMapOf<String, VaultRead>()

    /** One vault read at a time across every pass, with the freshness check under the same lock, so two screens never read one vault twice. */
    private val vaultLock = SynchronizedObject()

    /** Counts erases, so a read that ends after [forgetEvery] writes nothing back. */
    private var vaultGeneration by mutableStateOf(0)

    /** Makes a read's generation check and write one step against an erase's bump and clear. Never held across a read, so an erase never waits on the network. */
    private val vaultWriteLock = SynchronizedObject()

    /**
     * [vault]'s balance in sats once a read reached the end of both its chains. Null before its first read this run, after a failed read, and
     * while its scan stopped short or a host lied. Null is a dash on every screen and makes any total a dash, so part of a vault never reads as
     * all of it. The one rule for a vault's figure, as [figuresKnown] is for a one-key wallet's.
     */
    fun vaultSats(vault: CreatedVault): Long? =
        vaultReads[vault.address]?.snapshot?.takeIf { it.scan == HotScan.COMPLETE }?.balanceSats?.toLong()

    /**
     * [vault]'s transactions from the read behind [vaultSats], as the core lists them: the mempool first, then newest first. Null until a detail
     * read asked them with the balance on screen and they came, so always null while [vaultSats] is, and a list read that replaces the balance
     * drops them, so a balance and the rows beside it always come from one read.
     */
    fun vaultTxs(vault: CreatedVault): List<HotTx>? = vaultReads[vault.address]?.history?.getOrNull()

    /**
     * For a several-key wallet's detail (Penpot 3.7): its balance and, once that read reached the end of both chains, its transactions, by
     * [readVault]'s rules. Never part of [refreshBalances], so a list on screen asks no page of any vault's history. [force] reads even
     * inside the minute a read stays fresh, for a pull (3.7.4).
     */
    suspend fun readVaultDetail(vault: CreatedVault, force: Boolean = false) {
        withContext(Dispatchers.Default) { readVault(vault, withHistory = true, force = force) }
    }

    /**
     * [vault]'s Receive address by its scan, with no request: the next unused one the last read handed out, else the one the scan file
     * gives, else the address 0 the book holds. It waits for a read of the vault in progress, so call it off the main thread.
     */
    fun vaultReceiveAddress(vault: CreatedVault): String =
        try {
            vaultCore.lastReceive(descriptorIn(vault.bsms), network)
        } catch (_: Exception) {
            vault.address
        }

    /** [vaultReceiveAddress] after a read by [readVault]'s rules, so a payment since the last read moves it on. Blocks on the network. */
    suspend fun readVaultReceiveAddress(vault: CreatedVault): String =
        withContext(Dispatchers.Default) {
            readVault(vault)
            vaultReceiveAddress(vault)
        }

    /** Whether [vault]'s last read this run failed, so its Receive address is the one an earlier read handed out. */
    fun vaultReadFailed(vault: CreatedVault): Boolean = vaultReads[vault.address]?.let { it.snapshot == null } == true

    /** One transaction of [vault] in full, for the detail screen (3.7.2, 3.7.3). It blocks on the network, so the caller picks the thread. */
    fun vaultTxDetail(vault: CreatedVault, txid: String): TxDetailLoad.Done =
        detailLoad { vaultCore.detail(descriptorIn(vault.bsms), network, txid) }

    /**
     * For a list on screen. One wallet at a time, never in parallel, the one-key wallets first, then [vaults] in book order. Skips a wallet
     * read in the last minute, a failed read included, so N wallets cost N routine syncs at most per visit. A public host that limits one
     * wallet would limit the next, so a scan that came back Continuing ends the pass, whichever kind of wallet it was, and Home's own retry
     * or the next visit goes on later. The wallet at [first] goes first, so the one in use is bound even when another scan stops the pass.
     * [vaults] is required, so no screen that shows a vault can forget to read it.
     */
    suspend fun refreshBalances(vaults: List<CreatedVault>, first: Place? = null) {
        for (w in listed.sortedBy { it.place != first }) {
            if (!w.session.addressTypeConfirmed || w.chain.boundWithin(BALANCE_FRESH_SECONDS)) continue // an unfinished wallet has no final address type to scan
            withContext(Dispatchers.Default) { w.chain.bindSession(w.session) }
            if (w.chain.scan == HotScan.CONTINUING) return
        }
        for (v in vaults) {
            if (withContext(Dispatchers.Default) { readVault(v) } == HotScan.CONTINUING) return
        }
    }

    /** Refreshes only the several-key wallets in [vaults], without scanning phone keys that have no wallet. */
    suspend fun refreshVaultBalances(vaults: List<CreatedVault>) {
        for (v in vaults) {
            if (withContext(Dispatchers.Default) { readVault(v) } == HotScan.CONTINUING) return
        }
    }

    /**
     * Reads [vault] unless a read of it ended in the last minute that [VaultRead.answers] this pass. The balance first, then, for a detail
     * ([withHistory]) whose balance reached the end of both chains, the transactions, inside the core's ten-second share window so they add
     * only their pages and the tip. Both land in one write after the erase check, so a balance and its rows come from one read and an erase
     * leaves neither. Blocks on the network. How far its scan got, or null when nothing was asked or the read failed.
     */
    private fun readVault(vault: CreatedVault, withHistory: Boolean = false, force: Boolean = false): HotScan? = synchronized(vaultLock) {
        val last = vaultReads[vault.address]
        if (!force && last != null && nowSeconds() - last.atSeconds in 0..BALANCE_FRESH_SECONDS && last.answers(withHistory)) return@synchronized null
        val generation = vaultGeneration
        val descriptor = descriptorIn(vault.bsms)
        // A mainnet vault, a malformed BSMS and a lost host all leave the figure unknown, never guessed.
        val snapshot = try {
            vaultCore.balance(descriptor, network)
        } catch (_: Exception) {
            null
        }
        val history = if (withHistory && snapshot?.scan == HotScan.COMPLETE) {
            try {
                Result.success(vaultCore.history(descriptor, network))
            } catch (e: Exception) {
                Result.failure(e)
            }
        } else {
            null
        }
        val endedAt = nowSeconds()
        synchronized(vaultWriteLock) { if (generation == vaultGeneration) vaultReads[vault.address] = VaultRead(snapshot, endedAt, history) }
        // Only a history that lists the payment settles its guard, as a one-key bind settles its own. The empty list of a failed read says nothing.
        history?.getOrNull()?.let { listed ->
            val key = vaultGuardKey(vault)
            (vaultPayments.of(key) as? SingleSigWallet.UnconfirmedSend)?.takeIf { it.settledBy(listed) }?.let { vaultPayments.settle(key, it) }
        }
        snapshot?.scan
    }

    /**
     * Drops [vault]'s read once a payment from it went out, so the detail it lands on reads it again, and bumps the generation an erase bumps,
     * so a read that began before the payment writes nothing back. The core marked every scan stale at the post, so that read is a routine sync.
     */
    fun forgetVaultRead(vault: CreatedVault) {
        synchronized(vaultWriteLock) {
            vaultGeneration++
            vaultReads.remove(vault.address)
        }
    }

    private var lastNoted: Place? = null

    /**
     * Testnet's list: each listed wallet's fingerprint, its earlier ones and the key the phone holds for it ([OnboardingSession.vaultsOwner]),
     * which after a failed passphrase Replace is an earlier key. [noteTestnetKeys] adds exactly this to the file, so it is also the effect's key.
     */
    fun testnetKeyList(): List<String> =
        listed.flatMap { listOf(it.session.fingerprint) + it.session.earlierVaultsOwners() + listOfNotNull(it.session.vaultsOwner()) }.distinct()

    /**
     * Testnet only: adds [testnetKeyList] to the file, never dropping an entry, so a mainnet import of words of a wallet since removed or forgotten
     * still warns. No secret. An unreadable file counts as empty. Writes only when the union differs from the file.
     * Skipped while a place that did not open may still open, as its fingerprint is unknown and a short list would hide a match.
     */
    fun noteTestnetKeys() {
        if (network != KeyNetwork.TEST || unreadMayOpen) return
        val file = testnetKeys ?: return
        val old = file.read()
        val text = (old.orEmpty().lines().filter { it.isNotBlank() } + testnetKeyList()).distinct().joinToString("\n")
        if (old != text) file.write(text)
    }

    /** Mainnet only: whether testnet's list holds [fingerprint]. A missing or unreadable list holds none, so no warning. */
    private fun onTestnet(fingerprint: String): Boolean =
        network == KeyNetwork.MAIN && testnetKeys?.read()?.lines()?.any { it.isNotBlank() && it.equals(fingerprint, ignoreCase = true) } == true

    /** Remembers the wallet in use for the next cold start, as a plain number, so the rule that plain files hold no key, address or amount stands. Writes only on a change. */
    fun noteUsed(place: Place) {
        if (place != lastNoted) {
            lastNoted = place
            lastUsed?.write(place.number.toString())
        }
    }

    private companion object {
        const val BALANCE_FRESH_SECONDS = 60L
    }
}

/** The line 3.5 shows for places that did not open, or null: those that may open later, then those that never will, which the Keyring lists. */
internal fun unopenedNotice(unopened: Map<Place, UnlockResult>, name: (Place) -> String = { it.keyName }): String? {
    val (broken, later) = unopened.keys.partition { unopened[it] is UnlockResult.Broken }
    val lines = listOfNotNull(
        later.takeIf { it.isNotEmpty() }?.let { "เปิด " + it.joinToString(", ", transform = name) + " ไม่ได้ในตอนนี้ กุญแจอื่นใช้ได้ตามปกติ" },
        broken.takeIf { it.isNotEmpty() }?.let { "เปิด " + it.joinToString(", ", transform = name) + BROKEN_KEYS_TAIL },
    )
    return lines.joinToString("\n").ifEmpty { null }
}

/** After the names of places whose record never opens: they will not open, and the Keyring is where to remove them. */
private const val BROKEN_KEYS_TAIL = " ไม่ได้แล้ว · ดูที่คลังกุญแจ"

internal fun addRefusalLine(r: AddRefusal): String = when (r) {
    AddRefusal.Full -> "เครื่องนี้เก็บกุญแจได้สูงสุด ${Place.COUNT} ดอก"
    AddRefusal.NotSavedHere -> "เครื่องนี้ยังบันทึกกุญแจไม่ได้ ตั้งรหัสล็อกหน้าจอก่อน จึงจะเพิ่มกุญแจได้"
    AddRefusal.SetupUnfinished -> "ตั้งค่ากุญแจที่ยังไม่เสร็จก่อน จึงจะเพิ่มกุญแจใหม่ได้"
    AddRefusal.Unopened -> "เปิดกุญแจบางดอกไม่ได้ในตอนนี้ ปิดแล้วเปิดแอปใหม่ก่อนเพิ่มกุญแจ"
}

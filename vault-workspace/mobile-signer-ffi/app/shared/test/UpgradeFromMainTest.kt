package com.mebit.app.data

import com.mebit.app.Marker
import com.mebit.app.Place
import com.mebit.app.ReadResult
import com.mebit.app.Why
import com.mebit.app.WriteMode
import com.mebit.app.navigation.Boot
import com.mebit.app.navigation.MovieRoute
import com.mebit.app.navigation.WalletGateState
import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.HotScan
import com.mebit.ffi.signer.HotSendResult
import com.mebit.ffi.signer.HotWalletSnapshot
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.PreparedSend
import com.mebit.ffi.signer.QuotedSend
import com.mebit.ffi.signer.hotReceiveAddress
import com.mebit.ffi.signer.restoreSoftwareMultisigKey
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private val P1 = Place.FIRST
private val P2 = Place.parse(2)!!
private val P3 = Place.parse(3)!!
private val P4 = Place.parse(4)!!

/** A public BIP-39 test phrase with a passphrase, and the address type its wallet had, so each is one wallet of a phone on the build before. */
private class OldKey(val words: List<String>, val passphrase: String = "", val type: AddressType = AddressType.NATIVE_SEGWIT) {
    val fingerprint: String = restoreSoftwareMultisigKey(words, passphrase, KeyNetwork.TEST, 0u).masterFingerprint

    /** The first receive address the build before showed for this key's wallet, by the call that build used. */
    val wallet: Pair<AddressType, String> = type to hotReceiveAddress(words, passphrase, KeyNetwork.TEST, type, 0u)

    fun record(setupDone: Boolean = true, appLock: Boolean = false) = testRecord(
        words = words,
        passphrase = passphrase,
        fingerprint = fingerprint,
        backupConfirmed = true,
        appLockEnabled = appLock,
        addressType = type,
        addressTypeConfirmed = setupDone,
    )
}

private val PHRASE_3 = "legal winner thank year wave sausage worth useful legal winner thank yellow".split(' ')
private val PHRASE_4 = "letter advice cage absurd amount doctor acoustic avoid letter advice cage above".split(' ')

/**
 * The text of a book that holds one Jade wallet, written by hand as the build on main writes it for the key [owner]: MV2, so no phone wallet
 * and no App Lock in it.
 */
private fun mainsBook(owner: String, jade: HardwareWallet): String {
    fun field(value: Any) = "${value.toString().length} $value\n"
    return "MV2\n" + field(owner) + field(0) + field(0) +
        field(1) + field(jade.id) + field(jade.name) + field(2) + field(0) + field(jade.fingerprint) + field(jade.xpub) + field(jade.address) + field("") +
        field(0) + field(1)
}

/** What stays on a phone whose app is updated from main and then restarted: each [open] is a new process of this build over it. */
private class UpdatedPhone(book: String = "", marker: Marker = Marker.Kept) {
    val shelf = FakeShelf(marker)
    val storage = FakeVaultsStorage(book)
    val guards = FakePlainFile()

    /** The "key-wallets" file of the app's scan folder, which is what KeyWalletUpgrade writes its progress to. */
    val upgradeFile = FakePlainFile()

    /** The wallets' payments that went out. */
    var posts = 0

    suspend fun saved(place: Place, record: WalletRecord): UpdatedPhone {
        assertIs<SaveResult.Written>(SavedWallet(shelf.places.getValue(place)).save(record, WriteMode.Create), "the save by the build before")
        return this
    }

    /** One process: the stores wired as WalletGate wires them, the owner check passed, then the book read as the navigation host reads it. */
    suspend fun open(): AppRun {
        lateinit var book: SavedVaults
        lateinit var upgrade: KeyWalletUpgrade
        val wallets = Wallets(
            shelf,
            payments = PendingPayments(guards),
            forgetBook = { storage.delete() },
            forgetScans = {},
            bookGuardKeys = { book.guardKeys() },
            bookHardware = { book.current.hardware },
            probeBook = storage::probe,
        )
        book = SavedVaults(
            storage,
            KeyNetwork.TEST,
            owners = { wallets.vaultOwners() },
            onSaved = { shelf.store(P1).writeMarker(Marker.Kept) },
            afterSync = { upgrade.run() },
        )
        upgrade = KeyWalletUpgrade(wallets, book, upgradeFile)
        val singleSigs = SingleSigWallets(
            book,
            phoneKeys = { wallets.listed },
            payments = wallets.payments,
            guardKeys = wallets::guardKeys,
            core = DescribedCore(
                snapshot = { _, n -> HotWalletSnapshot("tb1qreceive", 80_000uL, 75_000uL, n, HotScan.COMPLETE) },
                history = { _, _ -> emptyList() },
                postHex = { _, _, _ ->
                    posts++
                    HotSendResult(SIGNED_TXID)
                },
            ),
            quoteSend = { _, _, _, _, _, amount, rate -> QuotedSend(rate * 141uL, amount ?: 50_000uL, 0uL, 141uL) },
            prepareAtRate = { _, _, _, _, _, amount, rate -> PreparedSend(SIGNED_TXID, SIGNED_HEX, rate * 141uL, amount) },
        )
        val gate = WalletGateState(wallets)
        if (gate.boot == Boot.Locked) gate.unlock("test")
        book.sync()
        return AppRun(gate, wallets, book, singleSigs)
    }
}

private class AppRun(val gate: WalletGateState, val wallets: Wallets, val book: SavedVaults, val singleSigs: SingleSigWallets) {
    /** Each phone wallet the Wallet list shows, as its address type and first address. */
    val shown: List<Pair<AddressType, String>> get() = singleSigs.all.map { it.addressType to it.address }

    /** Whether App Lock is on, as the navigation host reads it. */
    val appLocked: Boolean get() = book.current.appLockEnabled || wallets.listed.any { it.session.appLockEnabled }

    /** Adds a key as Import does, up to the end of its setup. */
    fun import(words: List<String>): OpenWallet {
        val added = assertNotNull(wallets.beginAdd(appLocked), "${wallets.addRefusal()}")
        added.session.restoreFromWords(words)
        added.session.endFirstSetup()
        assertEquals(SaveState.Saved, added.session.saved)
        book.sync()
        return added
    }

    suspend fun deleteKey(place: Place) {
        assertEquals(KeyRemoval.Removed, wallets.removeKey(wallets.at(place), book, ownerCheck = { true }, appLockEnabled = appLocked))
        book.sync()
    }

    suspend fun deleteWallet(wallet: Pair<AddressType, String>) {
        val id = singleSigs.all.first { it.addressType to it.address == wallet }.id
        assertEquals(SingleSigRemoval.Removed, singleSigs.remove(id) { true })
    }
}

/**
 * A phone whose app is updated from main, where each saved key was a single-sig wallet of its address type, to this build, where a wallet is
 * made apart from its key and kept in the book.
 */
class UpgradeFromMainTest {
    private val native = OldKey(PUBLIC_WORDS_12)
    private val taproot = OldKey(PUBLIC_WORDS_12, type = AddressType.TAPROOT)
    private val nested = OldKey(PUBLIC_WORDS_24, type = AddressType.NESTED_SEGWIT)
    private val legacy = OldKey(PUBLIC_WORDS_12, passphrase = "TREZOR", type = AddressType.LEGACY)

    @Test
    fun theOnlyWalletOfAPhoneThatNeverHadABookIsStillThere(): Unit = runBlocking {
        val phone = UpdatedPhone().saved(P1, native.record())
        val first = phone.open()
        assertEquals(MovieRoute.VaultList, assertIs<Boot.Open>(first.gate.boot).route)
        assertEquals(listOf(AddressType.NATIVE_SEGWIT to PUBLIC_ACCOUNTS.getValue(AddressType.NATIVE_SEGWIT).receive0), first.shown, "the wallet list after the update")
        assertEquals(first.singleSigs.all, phone.open().singleSigs.all, "a restart shows the same one wallet")
    }

    @Test
    fun aWalletBesideAJadeWalletOfTheSameWordsKeepsItsAddressType(): Unit = runBlocking {
        val phone = UpdatedPhone(mainsBook(PUBLIC_FINGERPRINT, PUBLIC_JADE_WALLET)).saved(P1, taproot.record())
        val run = phone.open()
        assertEquals(listOf(PUBLIC_JADE_WALLET), run.book.current.hardware)
        assertEquals(listOf(AddressType.TAPROOT to PUBLIC_ACCOUNTS.getValue(AddressType.TAPROOT).receive0), run.shown)
    }

    @Test
    fun everyOldKeyKeepsTheWalletOfItsOwnAddressTypeAndAnUnfinishedSetupGetsNone(): Unit = runBlocking {
        val unfinished = OldKey(PHRASE_3)
        val phone = UpdatedPhone()
            .saved(P1, taproot.record()).saved(P2, nested.record()).saved(P3, legacy.record()).saved(P4, unfinished.record(setupDone = false))
        val run = phone.open()
        val boot = assertIs<Boot.Open>(run.gate.boot)
        assertEquals(MovieRoute.AddressType to P4, boot.route to boot.place, "the unfinished setup goes on where it stopped")
        assertEquals(setOf(taproot.wallet, nested.wallet, legacy.wallet), run.shown.toSet())
        assertEquals(3, run.shown.size, "one wallet a key: ${run.shown}")
        assertEquals(3, run.singleSigs.all.map { it.id }.distinct().size)
        assertEquals(3, run.singleSigs.all.map { it.name }.distinct().size, "each can be told from the others")
    }

    @Test
    fun aWalletTheBookAlreadyHoldsIsNotDoubled(): Unit = runBlocking {
        val account = PUBLIC_ACCOUNTS.getValue(AddressType.NATIVE_SEGWIT)
        val phone = UpdatedPhone().saved(P1, native.record())
        val made = SingleSigRecord("sig_1", "กระเป๋าใช้จ่าย", AddressType.NATIVE_SEGWIT, PUBLIC_FINGERPRINT, account.xpub, account.receive0, network = KeyNetwork.TEST)
        SavedVaults(phone.storage, KeyNetwork.TEST, owners = { VaultOwners(listOf(PUBLIC_FINGERPRINT), everyPlaceOpened = true) }).edit { it.copy(singleSigs = listOf(made), lastSingleSigNumber = 1) }
        assertEquals(listOf(made), phone.open().singleSigs.all, "a phone that ran a build between made it by hand")

        val jade = UpdatedPhone(mainsBook(PUBLIC_FINGERPRINT, PUBLIC_JADE_WALLET)).saved(P1, native.record()).open()
        assertEquals(emptyList(), jade.shown, "the Jade wallet already has these addresses")
        assertEquals(listOf(PUBLIC_JADE_WALLET), jade.book.current.hardware)
    }

    @Test
    fun aWalletTheUserDeletesNeverComesBack(): Unit = runBlocking {
        val phone = UpdatedPhone().saved(P1, native.record()).saved(P2, nested.record())
        val first = phone.open()
        assertEquals(setOf(native.wallet, nested.wallet), first.shown.toSet())
        first.deleteWallet(native.wallet)
        first.book.sync()
        assertEquals(listOf(nested.wallet), first.shown)
        repeat(2) { assertEquals(listOf(nested.wallet), phone.open().shown, "restart ${it + 1}") }
        assertEquals(2, phone.open().wallets.listed.size, "both keys stay")
    }

    @Test
    fun aKeyAddedAfterTheUpdateGetsNoWallet(): Unit = runBlocking {
        val phone = UpdatedPhone().saved(P1, native.record())
        val first = phone.open()
        first.import(PHRASE_4)
        assertEquals(listOf(native.wallet), first.shown)
        val second = phone.open()
        assertEquals(listOf(native.wallet), second.shown, "only the old key had a wallet")
        assertEquals(2, second.wallets.listed.size)
    }

    @Test
    fun aKeyOfAFreshInstallNeverGetsAWalletAndNoBookIsMade(): Unit = runBlocking {
        val phone = UpdatedPhone(marker = Marker.Absent)
        val first = phone.open()
        assertEquals(Boot.Onboarding, first.gate.boot)
        assertEquals("", phone.storage.text, "a fresh install makes no book")
        assertEquals(Boot.Onboarding, phone.open().gate.boot, "opened twice before any key, it is still Welcome")

        phone.open().import(PUBLIC_WORDS_12)
        repeat(2) {
            val later = phone.open()
            assertIs<Boot.Open>(later.gate.boot)
            assertEquals(emptyList(), later.shown, "restart ${it + 1}")
            assertEquals(1, later.wallets.listed.size)
        }
    }

    @Test
    fun aBookThatCouldNotBeSavedOrReadGetsItsWalletsOnALaterRun(): Unit = runBlocking {
        val trouble = listOf<Pair<String, (FakeVaultsStorage, Boolean) -> Unit>>(
            "a save that fails" to { s, on -> s.failWrite = on },
            "a book that cannot be read" to { s, on -> s.unreadable = on },
        )
        for ((case, set) in trouble) {
            val phone = UpdatedPhone(mainsBook(PUBLIC_FINGERPRINT, PUBLIC_JADE_WALLET)).saved(P1, taproot.record())
            set(phone.storage, true)
            phone.open()
            set(phone.storage, false)
            repeat(2) {
                val later = phone.open()
                assertEquals(listOf(taproot.wallet), later.shown, "$case, later run ${it + 1}")
                assertEquals(listOf(PUBLIC_JADE_WALLET), later.book.current.hardware, case)
            }
        }
    }

    @Test
    fun aKeyAddedWhileTheUpdateCouldNotSaveGetsNoWalletEither(): Unit = runBlocking {
        val phone = UpdatedPhone().saved(P1, native.record())
        phone.storage.failWrite = true
        phone.open().import(PHRASE_4)
        phone.storage.failWrite = false
        assertEquals(listOf(native.wallet), phone.open().shown, "only the old key had a wallet")
    }

    @Test
    fun aKeyThatCouldNotBeReadAtFirstGetsItsWalletOnTheRunThatReadsIt(): Unit = runBlocking {
        val phone = UpdatedPhone().saved(P1, native.record()).saved(P2, nested.record())
        phone.shelf.places.getValue(P2).read = ReadResult.Unavailable(Why.TryLater)
        repeat(2) { assertEquals(listOf(native.wallet), phone.open().shown, "run ${it + 1}, with one key unread") }
        phone.shelf.places.getValue(P2).read = null
        repeat(2) {
            val run = phone.open()
            assertEquals(setOf(native.wallet, nested.wallet), run.shown.toSet(), "run ${it + 1} with both keys read")
            assertEquals(2, run.shown.size)
        }
    }

    @Test
    fun aWalletDeletedWhileAnotherKeyWasUnreadNeverComesBack(): Unit = runBlocking {
        val phone = UpdatedPhone().saved(P1, native.record()).saved(P2, nested.record())
        phone.shelf.places.getValue(P2).read = ReadResult.Unavailable(Why.TryLater)
        val first = phone.open()
        assertEquals(listOf(native.wallet), first.shown)
        first.deleteWallet(native.wallet)
        phone.shelf.places.getValue(P2).read = null
        repeat(2) { assertEquals(listOf(nested.wallet), phone.open().shown, "restart ${it + 1}") }
    }

    @Test
    fun appLockSurvivesDeletingTheLastKeyAndARestart(): Unit = runBlocking {
        for (runsBefore in 0..1) {
            val phone = UpdatedPhone(mainsBook(PUBLIC_FINGERPRINT, PUBLIC_JADE_WALLET)).saved(P1, taproot.record(appLock = true))
            repeat(runsBefore) { assertTrue(phone.open().appLocked) }
            val run = phone.open()
            assertTrue(run.appLocked, "App Lock was on before the update")
            run.deleteKey(P1)

            val later = phone.open()
            assertEquals(MovieRoute.VaultList, assertIs<Boot.Open>(later.gate.boot).route)
            assertEquals(listOf(PUBLIC_JADE_WALLET), later.book.current.hardware)
            assertTrue(later.appLocked, "App Lock turned itself off once the key was deleted, after $runsBefore runs of this build before")
            assertTrue(run.appLocked, "and it stays on in the run that deleted the key")
        }
        val off = UpdatedPhone(mainsBook(PUBLIC_FINGERPRINT, PUBLIC_JADE_WALLET)).saved(P1, taproot.record())
        off.open().deleteKey(P1)
        assertFalse(off.open().appLocked, "App Lock that was off stays off")
    }

    @Test
    fun appLockOfAnOldKeyIsInTheBookAtTheFirstRun(): Unit = runBlocking {
        val locked = UpdatedPhone(mainsBook(PUBLIC_FINGERPRINT, PUBLIC_JADE_WALLET)).saved(P1, taproot.record(appLock = true))
        val first = locked.open()
        assertTrue(first.book.current.appLockEnabled, "App Lock was on in the key's record, and the book holds it now, apart from the key")
        assertTrue(locked.open().book.current.appLockEnabled, "and after a restart")

        val unlocked = UpdatedPhone(mainsBook(PUBLIC_FINGERPRINT, PUBLIC_JADE_WALLET)).saved(P1, taproot.record())
        assertFalse(unlocked.open().book.current.appLockEnabled, "App Lock that was off is not turned on")
    }

    @Test
    fun aPaymentLeftUnknownByTheBuildBeforeStillStopsANewOne(): Unit = runBlocking {
        val inFile = UpdatedPhone().saved(P1, native.record()).also { it.guards.text = "$PUBLIC_FINGERPRINT $TEST_TXID 1000\n" }
        val inRecord = UpdatedPhone().also {
            // A build before the guard file kept the guard in the key's record (flag 8). Flag 1 is the confirmed backup.
            val bytes = v1Bytes(words = PUBLIC_WORDS_12.joinToString(" ").encodeToByteArray(), flags = 8 or 1, fingerprint = PUBLIC_FINGERPRINT.encodeToByteArray())
            it.shelf.places.getValue(P1).write(bytes + sendSection(TEST_TXID.encodeToByteArray(), 1_000L), WriteMode.Create)
        }
        for ((case, phone) in listOf("in the guard file" to inFile, "in the key's record" to inRecord)) {
            repeat(2) {
                val run = phone.open()
                val wallet = assertNotNull(run.singleSigs.all.singleOrNull(), "$case: the wallet came over")
                val chain = run.singleSigs.chain(wallet).apply { refresh() }
                assertEquals(QuoteLoad.Failed(EARLIER_UNSETTLED), chain.quote(SendRequest("tb1qdest", 20_000L, 5L, sendAll = false)), "$case, run ${it + 1}")
                assertFalse(chain.prepare(20_000L, 5L, "tb1qdest") && chain.post(), case)
            }
            assertEquals(0, phone.posts, case)
        }
    }
}

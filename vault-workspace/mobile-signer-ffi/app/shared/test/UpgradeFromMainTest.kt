package com.mebit.app.data

import com.mebit.app.Marker
import com.mebit.app.Place
import com.mebit.app.ReadResult
import com.mebit.app.Why
import com.mebit.app.WriteMode
import com.mebit.app.navigation.Boot
import com.mebit.app.navigation.MovieRoute
import com.mebit.app.navigation.WalletGateState
import com.mebit.app.navigation.passAppLockStep
import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.HotScan
import com.mebit.ffi.signer.HotSendResult
import com.mebit.ffi.signer.HotWalletSnapshot
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.PreparedSend
import com.mebit.ffi.signer.QuotedSend
import com.mebit.ffi.signer.hotAccountXpub
import com.mebit.ffi.signer.hotReceiveAddress
import com.mebit.ffi.signer.restoreSoftwareMultisigKey
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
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

/** The text of an empty book as a build before the hardware wallets wrote it for the key [owner]: MV1, no key and no vault. */
private fun oldestBook(owner: String) = "MV1\n${owner.length} $owner\n1 0\n1 0\n"

/** What stays on a phone whose app is updated from main and then restarted: each [open] is a new process of this build over it. */
private class UpdatedPhone(book: String = "", marker: Marker = Marker.Kept) {
    val shelf = FakeShelf(marker)
    val storage = FakeVaultsStorage(book)
    val guards = FakePlainFile()

    /** The wallets' payments that went out. */
    var posts = 0

    /** Whether the record of the key at [place] says App Lock is on, as the phone keeps it now. */
    fun recordSaysAppLock(place: Place): Boolean =
        assertIs<UnlockResult.Opened>(SavedWallet(shelf.places.getValue(place)).openNow(), "the key at $place opens").record.appLockEnabled

    suspend fun saved(place: Place, record: WalletRecord): UpdatedPhone {
        assertIs<SaveResult.Written>(SavedWallet(shelf.places.getValue(place)).save(record, WriteMode.Create), "the save by the build before")
        return this
    }

    /** One process: the stores wired as WalletGate wires them, the owner check passed, then the book read as the navigation host reads it. */
    suspend fun open(): AppRun {
        lateinit var book: SavedVaults
        val wallets = Wallets(
            shelf,
            payments = PendingPayments(guards),
            forgetBook = { storage.delete() },
            forgetScans = {},
            bookHardware = { book.current.hardware },
            bookAnswersAppLock = { book.answersAppLock() },
            probeBook = storage::probe,
        )
        book = SavedVaults(
            storage,
            KeyNetwork.TEST,
            owners = { wallets.vaultOwners() },
            onSaved = { shelf.store(P1).writeMarker(Marker.Kept) },
            afterSync = { wallets.moveAppLockInto(book) },
        )
        val singleSigs = SingleSigWallets(
            book,
            phoneKeys = { wallets.listed },
            notKept = wallets::notKept,
            unopened = { wallets.unopened },
            payments = wallets.payments,
            core = DescribedCore(
                lastReceive = { _, _ -> "tb1qreceive" },
                snapshot = { _, n -> HotWalletSnapshot("tb1qreceive", 80_000uL, 75_000uL, n, HotScan.COMPLETE) },
                history = { _, _ -> emptyList() },
                detail = { _, _, _ -> null },
                postHex = { _, _, _ ->
                    posts++
                    HotSendResult(SIGNED_TXID)
                },
                findTx = ASKS_NO_NODE,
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

    /** Whether App Lock is in force, as the navigation host reads it. */
    val appLocked: Boolean get() = wallets.appLockInForce(book)

    /** Adds a key as Import does, up to the end of its setup. */
    fun import(words: List<String>): OpenWallet {
        val added = assertNotNull(wallets.beginAdd(), "${wallets.addRefusal()}")
        added.session.restoreFromWords(words)
        added.session.endFirstSetup()
        assertEquals(SaveState.Saved, added.session.saved)
        book.sync()
        return added
    }

    suspend fun deleteKey(place: Place) {
        assertEquals(KeyRemoval.Removed, wallets.removeKey(wallets.at(place), book, ownerCheck = { true }))
        book.sync()
    }

    /** The off that a build between main and this one stored in the book. No build of now writes it. */
    fun storeTheOldOff() {
        book.edit { it.copy(appLock = false) }
    }

    /** First setup's App Lock step passed, as the screen and the navigation host save it. */
    fun passAppLockStep(verified: Boolean) = passAppLockStep(wallets.at(P1).session, book, verified)

    val route: MovieRoute get() = assertIs<Boot.Open>(gate.boot).route

    suspend fun deleteWallet(wallet: Pair<AddressType, String>) {
        val id = singleSigs.all.first { it.addressType to it.address == wallet }.id
        assertEquals(SingleSigRemoval.Removed, singleSigs.remove(id) { true })
    }
}

/**
 * A phone whose app is updated from main, where each saved key was a single-sig wallet of its address type, to this build, where a key and a
 * wallet live apart. The update keeps the keys, the book and App Lock, and makes no wallet: the user makes the wallet from a key when they want one.
 */
class UpgradeFromMainTest {
    private val native = OldKey(PUBLIC_WORDS_12)
    private val taproot = OldKey(PUBLIC_WORDS_12, type = AddressType.TAPROOT)
    private val nested = OldKey(PUBLIC_WORDS_24, type = AddressType.NESTED_SEGWIT)
    private val legacy = OldKey(PUBLIC_WORDS_12, passphrase = "TREZOR", type = AddressType.LEGACY)

    /** Makes the wallet of [key] as the user does from the key: its account key in its address type, handed to [SingleSigWallets.add]. */
    private suspend fun AppRun.makeWalletOf(key: OldKey): SingleSigRecord =
        singleSigs.add(key.type, hotAccountXpub(key.words, key.passphrase, KeyNetwork.TEST, key.type)).let {
            assertIs<SingleSigAdd.Added>(it, "the user makes the wallet of the ${key.type} key, so none may be there already: $it").wallet
        }

    @Test
    fun aPhoneUpdatedFromMainMakesNoWalletTheUserDidNotMake(): Unit = runBlocking {
        for (key in listOf(native, taproot, nested, legacy)) {
            val phone = UpdatedPhone().saved(P1, key.record())
            repeat(3) {
                val run = phone.open()
                // Main kept App Lock off and wrote no book, so nothing says first setup answered it: each run asks until it is answered.
                assertEquals(MovieRoute.AppLock, assertIs<Boot.Open>(run.gate.boot).route, "${key.type}, run ${it + 1}")
                assertEquals(emptyList(), run.shown, "no wallet of the ${key.type} key, run ${it + 1}")
                assertEquals(emptyList(), run.book.current.singleSigs, "the book holds none, ${key.type}, run ${it + 1}")
                assertEquals(1, run.wallets.listed.size, "the key itself stays, ${key.type}, run ${it + 1}")
            }
        }
    }

    @Test
    fun everyOldKeyStaysAKeyWithNoWalletAndAnUnfinishedSetupGoesOnWhereItStopped(): Unit = runBlocking {
        val unfinished = OldKey(PHRASE_3)
        val phone = UpdatedPhone()
            .saved(P1, taproot.record()).saved(P2, nested.record()).saved(P3, legacy.record()).saved(P4, unfinished.record(setupDone = false))
        repeat(2) {
            val run = phone.open()
            val boot = assertIs<Boot.Open>(run.gate.boot)
            assertEquals(MovieRoute.AddressType to P4, boot.route to boot.place, "the unfinished setup goes on where it stopped, run ${it + 1}")
            assertEquals(emptyList(), run.shown, "no wallet from any of the four keys, run ${it + 1}: ${run.shown}")
            assertEquals(4, run.wallets.listed.size, "all four keys, run ${it + 1}")
        }
    }

    @Test
    fun aKeyBesideAJadeWalletOfTheSameWordsLeavesOnlyTheJadeWalletInTheBook(): Unit = runBlocking {
        val phone = UpdatedPhone(mainsBook(PUBLIC_FINGERPRINT, PUBLIC_JADE_WALLET)).saved(P1, taproot.record())
        repeat(2) {
            val run = phone.open()
            assertEquals(listOf(PUBLIC_JADE_WALLET), run.book.current.hardware, "run ${it + 1}")
            assertEquals(emptyList(), run.shown, "run ${it + 1}")
        }
    }

    @Test
    fun aWalletTheBookAlreadyHoldsIsKeptAsItIsAndNoOtherIsMade(): Unit = runBlocking {
        val account = PUBLIC_ACCOUNTS.getValue(AddressType.NATIVE_SEGWIT)
        val phone = UpdatedPhone().saved(P1, native.record()).saved(P2, nested.record())
        val made = SingleSigRecord("sig_1", "กระเป๋าใช้จ่าย", AddressType.NATIVE_SEGWIT, PUBLIC_FINGERPRINT, account.xpub, account.receive0, network = KeyNetwork.TEST)
        SavedVaults(phone.storage, KeyNetwork.TEST, owners = { VaultOwners(listOf(PUBLIC_FINGERPRINT), everyPlaceOpened = true) }).edit { it.copy(singleSigs = listOf(made), lastSingleSigNumber = 1) }
        repeat(2) { assertEquals(listOf(made), phone.open().singleSigs.all, "a phone that ran a build between made it by hand, run ${it + 1}") }
    }

    @Test
    fun theUserCanMakeTheWalletOfAnOldKeyAndItsFirstAddressIsTheOneMainShowed(): Unit = runBlocking {
        for (key in listOf(native, taproot, nested, legacy)) {
            val phone = UpdatedPhone().saved(P1, key.record())
            val made = phone.open().makeWalletOf(key)
            assertEquals(key.wallet.second, made.address, "the first receive address of the ${key.type} key's wallet, as main showed it")
            assertEquals(key.type, made.addressType)
            repeat(2) { assertEquals(listOf(key.wallet), phone.open().shown, "${key.type}, restart ${it + 1}") }
        }
    }

    @Test
    fun aWalletTheUserMadeAndDeletedNeverComesBack(): Unit = runBlocking {
        val phone = UpdatedPhone().saved(P1, native.record()).saved(P2, nested.record())
        val first = phone.open()
        first.makeWalletOf(native)
        first.makeWalletOf(nested)
        assertEquals(setOf(native.wallet, nested.wallet), first.shown.toSet())
        first.deleteWallet(native.wallet)
        assertEquals(listOf(nested.wallet), first.shown)
        repeat(2) { assertEquals(listOf(nested.wallet), phone.open().shown, "restart ${it + 1}") }
        assertEquals(2, phone.open().wallets.listed.size, "both keys stay")
    }

    @Test
    fun aKeyAddedAfterTheUpdateGetsNoWalletEither(): Unit = runBlocking {
        val phone = UpdatedPhone().saved(P1, native.record())
        val first = phone.open()
        first.import(PHRASE_4)
        assertEquals(emptyList(), first.shown)
        repeat(2) {
            val later = phone.open()
            assertEquals(emptyList(), later.shown, "restart ${it + 1}")
            assertEquals(2, later.wallets.listed.size)
        }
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
    fun aBookThatCouldNotBeSavedOrReadLeavesTheBookAndTheKeysAsTheyWereAndMakesNoWallet(): Unit = runBlocking {
        val trouble = listOf<Pair<String, (FakeVaultsStorage, Boolean) -> Unit>>(
            "a save that fails" to { s, on -> s.failWrite = on },
            "a book that cannot be read" to { s, on -> s.unreadable = on },
        )
        for ((case, set) in trouble) {
            val phone = UpdatedPhone(mainsBook(PUBLIC_FINGERPRINT, PUBLIC_JADE_WALLET)).saved(P1, taproot.record())
            set(phone.storage, true)
            assertEquals(emptyList(), phone.open().shown, "$case, the run it happens in")
            set(phone.storage, false)
            repeat(2) {
                val later = phone.open()
                assertEquals(emptyList(), later.shown, "$case, later run ${it + 1}")
                assertEquals(listOf(PUBLIC_JADE_WALLET), later.book.current.hardware, case)
                assertEquals(1, later.wallets.listed.size, case)
            }
        }
    }

    @Test
    fun aKeyThatCouldNotBeReadAtFirstGetsNoWalletOnTheRunThatReadsIt(): Unit = runBlocking {
        val phone = UpdatedPhone().saved(P1, native.record()).saved(P2, nested.record())
        phone.shelf.places.getValue(P2).read = ReadResult.Unavailable(Why.TryLater)
        repeat(2) {
            val run = phone.open()
            assertEquals(emptyList(), run.shown, "run ${it + 1}, with one key unread")
            assertEquals(1, run.wallets.listed.size)
        }
        phone.shelf.places.getValue(P2).read = null
        repeat(2) {
            val run = phone.open()
            assertEquals(emptyList(), run.shown, "run ${it + 1} with both keys read")
            assertEquals(2, run.wallets.listed.size)
        }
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
        off.open().run {
            assertNull(book.current.appLock, "main kept off nowhere")
            assertTrue(appLocked, "and a phone with only a Jade wallet left is in force")
        }
    }

    @Test
    fun appLockOfAnOldKeyIsInTheBookAtTheFirstRun(): Unit = runBlocking {
        val locked = UpdatedPhone(mainsBook(PUBLIC_FINGERPRINT, PUBLIC_JADE_WALLET)).saved(P1, taproot.record(appLock = true))
        val first = locked.open()
        assertEquals(true, first.book.current.appLock, "App Lock was on in the key's record, and the book holds it now, apart from the key")
        assertTrue(first.appLocked)
        repeat(2) { assertTrue(locked.open().appLocked, "and after restart ${it + 1}") }

        val unlocked = UpdatedPhone(mainsBook(PUBLIC_FINGERPRINT, PUBLIC_JADE_WALLET)).saved(P1, taproot.record())
        val run = unlocked.open()
        assertNull(run.book.current.appLock, "the book takes no answer from a record without the flag, so the step still asks")
        assertTrue(run.appLocked, "the Jade wallet in the book puts App Lock in force")
    }

    @Test
    fun anOffStoredAfterTheUpdateIsInForceInThatRunAndAcrossRestarts(): Unit = runBlocking {
        val cases = listOf("a phone with a book from main" to { UpdatedPhone(mainsBook(PUBLIC_FINGERPRINT, PUBLIC_JADE_WALLET)) }, "a phone that never had a book" to { UpdatedPhone() })
        for ((case, make) in cases) {
            val phone = make().saved(P1, taproot.record(appLock = true))
            val first = phone.open()
            assertTrue(first.appLocked, "$case: App Lock was on before the update")
            first.storeTheOldOff()
            assertTrue(first.appLocked, "$case: in the run that stored it")
            repeat(3) {
                val run = phone.open()
                assertEquals(false, run.book.current.appLock, "$case: the book still says off, restart ${it + 1}")
                assertTrue(run.appLocked, "$case: and that turns nothing off, restart ${it + 1}")
                assertEquals(MovieRoute.VaultList, run.route, "$case: restart ${it + 1}")
            }
        }
    }

    @Test
    fun anOldPaymentGuardUnderTheKeysFingerprintStopsASendFromTheWalletTheUserMakesLater(): Unit = runBlocking {
        val inFile = UpdatedPhone().saved(P1, native.record()).also { it.guards.text = "$PUBLIC_FINGERPRINT $TEST_TXID 1000\n" }
        val inRecord = UpdatedPhone().also {
            // A build before the guard file kept the guard in the key's record (flag 8). Flag 1 is the confirmed backup.
            val bytes = v1Bytes(words = PUBLIC_WORDS_12.joinToString(" ").encodeToByteArray(), flags = 8 or 1, fingerprint = PUBLIC_FINGERPRINT.encodeToByteArray())
            it.shelf.places.getValue(P1).write(bytes + sendSection(TEST_TXID.encodeToByteArray(), 1_000L), WriteMode.Create)
        }
        for ((case, phone) in listOf("in the guard file" to inFile, "in the key's record" to inRecord)) {
            repeat(2) {
                val run = phone.open()
                val wallet = run.singleSigs.all.singleOrNull() ?: run.makeWalletOf(native)
                val chain = run.singleSigs.chain(wallet).apply { refresh() }
                assertEquals(QuoteLoad.Failed(EARLIER_UNSETTLED), chain.quote(SendRequest("tb1qdest", 20_000L, 5L, sendAll = false)), "$case, run ${it + 1}")
                assertFalse(chain.prepare(20_000L, 5L, "tb1qdest") && chain.post(formOf("tb1qdest", 20_000L)) != null, case)
            }
            assertEquals(0, phone.posts, case)
        }
    }

    @Test
    fun theOldRecordKeepsItsAppLockFlagOnceTheBookHoldsItAndTheKeyStaysOtherwiseAsItWas(): Unit = runBlocking {
        val phone = UpdatedPhone(mainsBook(PUBLIC_FINGERPRINT, PUBLIC_JADE_WALLET)).saved(P1, taproot.record(appLock = true))
        assertTrue(phone.recordSaysAppLock(P1), "before the first run of this build the record carries it")
        val first = phone.open()
        assertEquals(true, first.book.current.appLock, "the book holds it")
        assertTrue(phone.recordSaysAppLock(P1), "and the record keeps its flag: nothing erases it, so a book that cannot be read later cannot lose App Lock")
        val kept = assertIs<UnlockResult.Opened>(SavedWallet(phone.shelf.places.getValue(P1)).openNow()).record
        assertEquals(taproot.words, kept.words, "the words are as they were")
        assertEquals(taproot.fingerprint, kept.fingerprint)
        assertEquals(AddressType.TAPROOT, kept.addressType)
        assertTrue(kept.backupConfirmed && kept.addressTypeConfirmed)
        assertTrue(first.appLocked, "App Lock is on")
    }

    @Test
    fun anOldRecordsFlagNeverRewritesTheBooksOffWhichIsInForceAnyway(): Unit = runBlocking {
        for (key in listOf(native, taproot)) {
            val phone = UpdatedPhone(mainsBook(PUBLIC_FINGERPRINT, PUBLIC_JADE_WALLET)).saved(P1, key.record(appLock = true))
            val first = phone.open()
            assertTrue(first.appLocked)
            first.storeTheOldOff()
            assertTrue(phone.recordSaysAppLock(P1), "${key.type}: the record keeps its flag")
            repeat(3) {
                val run = phone.open()
                assertEquals(false, run.book.current.appLock, "${key.type}: the book's answer is not rewritten, restart ${it + 1}")
                assertTrue(run.appLocked, "${key.type}: restart ${it + 1}")
                assertTrue(phone.recordSaysAppLock(P1), "${key.type}: restart ${it + 1}, the record is not rewritten")
            }
        }
    }

    @Test
    fun aBookThatHoldsAppLockBesideARecordThatSaysSoIsInForceAndSoIsAnOffStoredOverIt(): Unit = runBlocking {
        val phone = UpdatedPhone(mainsBook(PUBLIC_FINGERPRINT, PUBLIC_JADE_WALLET)).saved(P1, taproot.record(appLock = true))
        // The book already holds App Lock and the record still says so, as after any earlier run of this build: the record keeps its flag.
        SavedVaults(phone.storage, KeyNetwork.TEST, owners = { VaultOwners(listOf(PUBLIC_FINGERPRINT), everyPlaceOpened = true) }).apply { sync(); edit { it.copy(appLock = true) } }
        assertTrue(phone.recordSaysAppLock(P1))
        val first = phone.open()
        assertEquals(true, first.book.current.appLock)
        assertTrue(phone.recordSaysAppLock(P1), "the run does not clear the flag")
        first.storeTheOldOff()
        repeat(2) { assertTrue(phone.open().appLocked, "in force with off in the book, restart ${it + 1}") }
    }

    @Test
    fun appLockStaysOnFromTheRecordWhileTheBookCannotBeSavedAndMovesAtTheFirstRunThatCan(): Unit = runBlocking {
        val phone = UpdatedPhone(mainsBook(PUBLIC_FINGERPRINT, PUBLIC_JADE_WALLET)).saved(P1, taproot.record(appLock = true))
        phone.storage.failWrite = true
        repeat(2) {
            val run = phone.open()
            assertTrue(run.appLocked, "the book could not take App Lock, so the record's flag keeps it on, run ${it + 1}")
            assertTrue(phone.recordSaysAppLock(P1), "the flag is not cleared before the book holds it, run ${it + 1}")
        }
        phone.storage.failWrite = false
        val later = phone.open()
        assertEquals(true, later.book.current.appLock, "the book holds it now")
        assertTrue(phone.recordSaysAppLock(P1), "and the record keeps its flag")
        assertTrue(later.appLocked)
        assertTrue(phone.open().appLocked, "after a restart")
    }

    @Test
    fun aKeyAddedAfterTheUpdateWhileAppLockIsOnNeverCarriesTheFlagAndAppLockStaysOnFromTheBook(): Unit = runBlocking {
        val phone = UpdatedPhone(mainsBook(PUBLIC_FINGERPRINT, PUBLIC_JADE_WALLET)).saved(P1, taproot.record(appLock = true))
        val first = phone.open()
        assertTrue(first.appLocked)
        first.import(PHRASE_4)
        assertTrue(phone.recordSaysAppLock(P1), "the old key keeps its flag")
        assertFalse(phone.recordSaysAppLock(P2), "the new key's record carries no flag")
        assertTrue(phone.open().appLocked, "App Lock is the book's")
    }

    @Test
    fun aPhoneWhoseAppLockWasOnOnMainOpensTheWalletListWithAppLockInForce(): Unit = runBlocking {
        for ((case, book) in listOf("no book" to "", "an MV1 book" to oldestBook(PUBLIC_FINGERPRINT), "main's MV2 book" to mainsBook(PUBLIC_FINGERPRINT, PUBLIC_JADE_WALLET))) {
            val phone = UpdatedPhone(book).saved(P1, taproot.record(appLock = true))
            repeat(3) {
                val run = phone.open()
                assertEquals(MovieRoute.VaultList, run.route, "$case, run ${it + 1}")
                assertTrue(run.appLocked, "$case, run ${it + 1}")
            }
        }
    }

    // Main kept an off answer nowhere, so no book it wrote can say App Lock was answered.
    @Test
    fun aPhoneWhoseAppLockWasOffOnMainAndThatHasABookAsksAppLockUntilItIsPassedThenOpensTheWalletList(): Unit = runBlocking {
        val books = listOf(
            Triple("an MV1 book", oldestBook(PUBLIC_FINGERPRINT), emptyList()),
            Triple("main's MV2 book", mainsBook(PUBLIC_FINGERPRINT, PUBLIC_JADE_WALLET), listOf(PUBLIC_JADE_WALLET)),
        )
        for ((case, book, hardware) in books) for (verified in listOf(true, false)) {
            val phone = UpdatedPhone(book).saved(P1, taproot.record())
            repeat(2) {
                val run = phone.open()
                assertTrue(run.book.judged, "$case is read, run ${it + 1}")
                assertEquals(MovieRoute.AppLock, run.route, "$case, not answered yet, run ${it + 1}")
                assertEquals(hardware.isNotEmpty(), run.appLocked, "$case, run ${it + 1}: a wallet in it is in force already, and an empty book is not")
            }
            assertTrue(phone.open().passAppLockStep(verified), "$case, verified $verified: the answer is saved")
            repeat(3) {
                val run = phone.open()
                assertEquals(MovieRoute.VaultList, run.route, "$case, verified $verified, run ${it + 1} after")
                assertTrue(run.appLocked, "$case, verified $verified, run ${it + 1} after")
                assertEquals(hardware, run.book.current.hardware, "$case keeps its wallets, run ${it + 1} after")
            }
        }
    }

    @Test
    fun aPhoneWhoseAppLockWasOffOnMainWithNoBookAsksAppLockOnceThenOpensTheWalletList(): Unit = runBlocking {
        for (verified in listOf(true, false)) {
            val phone = UpdatedPhone().saved(P1, taproot.record())
            val first = phone.open()
            assertEquals(MovieRoute.AppLock, first.route, "nothing on the phone says App Lock was answered")
            assertFalse(first.appLocked, "and nothing covers the step")
            assertTrue(first.passAppLockStep(verified))
            assertTrue(first.appLocked, "verified $verified: in force at once")
            repeat(2) {
                val run = phone.open()
                assertEquals(MovieRoute.VaultList, run.route, "verified $verified, run ${it + 1} after")
                assertTrue(run.appLocked, "verified $verified, run ${it + 1} after")
                assertEquals(listOf(taproot.wallet.first), run.wallets.listed.map { w -> w.session.addressType }, "the key is kept as it was")
            }
        }
    }
}

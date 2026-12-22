package com.mebit.app.data

import com.mebit.ffi.signer.KeyNetwork
import com.mebit.app.Marker
import com.mebit.app.Place
import com.mebit.app.PlainFile
import com.mebit.app.ReadResult
import com.mebit.app.StoreProbe
import com.mebit.app.VaultsProbe
import com.mebit.app.VaultsStorage
import com.mebit.app.Why
import com.mebit.app.WriteMode
import com.mebit.app.WriteResult
import com.mebit.app.data.SingleSigWallet.UnconfirmedSend
import com.mebit.app.feature.onboarding.readBackScan
import com.mebit.app.feature.onboarding.scanOpens
import com.mebit.app.feature.vault.duplicateLine
import com.mebit.app.feature.vault.vaultKeyBadge
import com.mebit.app.feature.vault.vaultKeyRows
import com.mebit.app.navigation.Boot
import com.mebit.app.navigation.MovieRoute
import com.mebit.app.navigation.Stop
import com.mebit.app.navigation.WalletGateState
import com.mebit.app.navigation.endSetup
import com.mebit.app.walletName
import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.HotScan
import com.mebit.ffi.signer.HotTx
import com.mebit.ffi.signer.HotWalletSnapshot
import com.mebit.ffi.signer.HwAccountKey
import com.mebit.ffi.signer.SoftwareAccountKey
import com.mebit.ffi.signer.WalletBalance
import com.mebit.ffi.signer.WalletKind
import com.mebit.ffi.signer.hotReceiveAddress
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

private val P1 = Place.FIRST
private val P2 = Place.parse(2)!!
private val P3 = Place.parse(3)!!
private val P4 = Place.parse(4)!!

/** Twelve test words for wallet [n], so each wallet derives to its own fingerprint. Never a real wallet, and no test prints them. */
private fun words(n: Int): List<String> = List(11) { "abandon" } + "word$n"

/** [words], derived by the fakes below with no native library: the check value a real derive would give, from a hash of the words. */
private fun check(words: List<String>, passphrase: String = ""): String =
    if (words == PUBLIC_WORDS_24) TEST_CHECK else (words.joinToString(" ") + "/" + passphrase).hashCode().toUInt().toString(16).padStart(8, '0')

private val SENT_AT = 1_792_740_720L

/** Vault [n]'s descriptor, its BSMS line 2: a 2-of-3 over three keys of its own. */
private fun vaultLine(n: Int): String = "wsh(sortedmulti(2,${listOf("a", "b", "c").joinToString(",") { "[0000000$n/48'/1'/0'/2']tpub$n-$it" }}))"

/** Vault [n] of the book, a 2-of-3 whose BSMS descriptor line is [vaultLine] of [n]. */
private fun vault(n: Int, address: String = "tb1qvault$n") = CreatedVault(
    "vault_$n", "Wallet $n", 2, 3, CustodyPolicy.PersonalCustody, address,
    "BSMS 1.0\n${vaultLine(n)}\n/0/*,/1/*\n$address",
    List(3) { "0000000$n" },
)

/** One place's record as an earlier launch saved it, the words of wallet [n]. */
private fun recordOf(n: Int, addressTypeConfirmed: Boolean = true, backupConfirmed: Boolean = true) =
    testRecord(words = words(n), fingerprint = check(words(n)), backupConfirmed = backupConfirmed, addressTypeConfirmed = addressTypeConfirmed)

/** What the phone holds and what the fakes around [Wallets] saw. [launch] starts a new process over it. */
private class ShelfPhone(network: KeyNetwork = KeyNetwork.TEST) {
    val shelf = FakeShelf(network = network)
    val guards = FakePlainFile()
    val last = FakePlainFile()
    var booksForgotten = 0
        private set
    var scansForgotten = 0
        private set

    /** The words the next Create makes. */
    var nextWords = words(50)

    /** Maps a derive to a fingerprint, so a test can make two wallets collide. */
    var derive: (List<String>, String) -> String = { w, p -> check(w, p) }

    var nowSeconds = 1_000L
    val binds = mutableListOf<String>()
    var scanResult = HotScan.COMPLETE

    /** Each vault balance the core was asked for, as the descriptor it named the vault by. */
    val vaultReads = mutableListOf<String>()
    var vaultScan = HotScan.COMPLETE
    var vaultSatsOnChain = 84_200_000uL
    var vaultFails = false

    /** Runs inside each vault read, so a test can erase the phone while one is out. */
    var duringVaultRead: () -> Unit = {}

    /** Runs each time [Wallets] reads its own clock, which a vault read does after the network answers and before it writes the figure. */
    var onWalletsNow: () -> Unit = {}

    /** Each vault history the core was asked for, as the descriptor it named the vault by. */
    val historyReads = mutableListOf<String>()
    var vaultTxsOnChain = listOf(HotTx("tx1", 84_200_000, 3u, 1_790_000_000uL))
    var historyFails = false

    /** Runs inside each history read, so a test can erase the phone while one is out. */
    var duringHistoryRead: () -> Unit = {}

    /** The book's wallets' guard keys, null for a book that cannot be judged. */
    var bookKeys: List<String>? = emptyList()

    /** The book's Jade and Trezor wallets. */
    var bookHardware: List<HardwareWallet> = emptyList()

    /** Whether the book holds an answer to App Lock. */
    var bookAnswersAppLock = false

    /** What the saved book store holds, learned without prompting. */
    var probeBook: () -> VaultsProbe = { VaultsProbe.Empty }

    /** Owner check for book-only unlock / forget when no phone keys exist. */
    var bookOwnerCheck: suspend (String) -> UnlockResult? = { null }

    /** Writes a record at [place] as an earlier launch did, and forgets that write, so a test sees only what this launch writes. */
    fun saved(place: Place, record: WalletRecord): ShelfPhone {
        assertIs<SaveResult.Written>(SavedWallet(shelf.places.getValue(place)).save(record, WriteMode.Create), "the earlier launch's save")
        place(place).writes.clear()
        place(place).markerWrites.clear()
        return this
    }

    fun saved(place: Place, n: Int): ShelfPhone = saved(place, recordOf(n))

    fun place(p: Place): FakeSecureStore = shelf.places.getValue(p)

    /** The [Wallets] of a new process. */
    fun launch(lastFile: PlainFile = last, testnetKeys: PlainFile? = null): Wallets = Wallets(
        shelf,
        PendingPayments(guards),
        lastFile,
        testnetKeys = testnetKeys,
        forgetBook = { booksForgotten++ },
        forgetScans = { scansForgotten++ },
        newKey = { _, _, _ -> key(nextWords, "") },
        restoreKey = { w, p, _, _ -> key(w, p) },
        newChain = {
            SingleSigWallet(
                snapshot = { w, _, n, _ ->
                    binds += check(w)
                    HotWalletSnapshot("tb1qaddress", 1_000uL, 1_000uL, n, scanResult)
                },
                fetchHistory = { _, _, _, _ -> emptyList() },
                nowSeconds = { nowSeconds },
            )
        },
        vaultCore = DescribedCore(
            balance = { descriptor, _ ->
                vaultReads += descriptor
                duringVaultRead()
                if (vaultFails) error("network error: down")
                WalletBalance(vaultSatsOnChain, vaultScan)
            },
            history = { descriptor, _ ->
                historyReads += descriptor
                duringHistoryRead()
                if (historyFails) error("esplora history: tx 0: unreadable")
                vaultTxsOnChain
            },
        ),
        nowSeconds = {
            onWalletsNow()
            nowSeconds
        },
        bookGuardKeys = { bookKeys },
        bookHardware = { bookHardware },
        bookAnswersAppLock = { bookAnswersAppLock },
        probeBook = { probeBook() },
        bookOwnerCheck = { bookOwnerCheck(it) },
    )

    private fun key(w: List<String>, passphrase: String) = SoftwareAccountKey(w, derive(w, passphrase), "tpub-${derive(w, passphrase)}", "m/48'/1'/0'/2'")

    /** A launch already past its one owner check. */
    suspend fun unlocked(lastFile: PlainFile = last): Wallets = launch(lastFile).also { assertIs<Every.Open>(it.unlockEvery("test"), "the unlock") }
}

class WalletsTest {
    // Native: the real key derivation. The public phrase's first address is the BIP-84 vector's on mainnet and its testnet form on testnet.
    @Test
    fun aMainnetImportOfThePublicWordsReceivesAtBip84sFirstAddress() {
        for ((network, address) in listOf(KeyNetwork.MAIN to "bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu", KeyNetwork.TEST to "tb1q6rz28mcfaxtmd6v789l9rrlrusdprr9pqcpvkl")) {
            val store = FakeSecureStore(network = network)
            val session = Wallets(OnePlaceShelf(store)).at(Place.FIRST).session
            session.restoreFromWords(PUBLIC_WORDS_12)
            assertEquals(SaveState.Saved, session.saved, "saved on $network")
            assertEquals(network, assertIs<UnlockResult.Opened>(SavedWallet(store).openNow()).record.network, "the record's network")
            assertEquals(address, hotReceiveAddress(session.words, session.passphrase, session.network, session.addressType, 0u), "receive 0 on $network")
        }
    }

    @Test
    fun aVersion1RecordAtPlaceOneOpensWithOneOwnerCheckAndIsNeverRewritten(): Unit = runBlocking {
        val phone = ShelfPhone()
        phone.place(P1).write(v1Bytes(), WriteMode.Create) // the bytes an earlier build left
        phone.place(P1).writes.clear()
        val wallets = phone.launch()
        val every = assertIs<Every.Open>(wallets.unlockEvery("test"))
        assertEquals(1, phone.shelf.sheets, "owner checks for the whole phone")
        assertSame(P1, every.resume.place)
        val session = wallets.at(P1).session
        assertEquals(PUBLIC_WORDS_24, session.words)
        assertEquals(TEST_CHECK, session.fingerprint)
        assertEquals(SaveState.Saved, session.saved)
        assertTrue(Place.all.all { phone.place(it).writes.isEmpty() }, "an open must never write a record")
        assertEquals(Marker.Kept, phone.shelf.marker)
    }

    @Test
    fun everyWalletOpensAtItsOwnPlaceWithItsOwnNameAndOneOwnerCheck(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1).saved(P3, 3)
        val wallets = phone.unlocked()
        assertEquals(listOf(P1, P3), wallets.all.map { it.place }, "a gap at place 2 stays a gap")
        assertEquals(words(1), wallets.at(P1).session.words)
        assertEquals(words(3), wallets.at(P3).session.words)
        assertEquals("กระเป๋าใช้จ่าย", wallets.at(P1).session.walletName)
        assertEquals("กระเป๋า 3", wallets.at(P3).session.walletName)
        assertEquals(1, phone.shelf.sheets, "one owner check for every wallet")
        assertEquals(listOf(P1, P3), wallets.listed.map { it.place })
    }

    // Removing the phone's lock deletes or invalidates the Keystore key every saved copy is sealed to. Each wallet in memory saves again once
    // the lock is back, so the next cold start opens the unlock screen and not recovery, and nothing is written while the lock is gone.
    @Test
    fun aLockThatWentAwaySavesEveryWalletAgainOnceItIsBackAndNotBefore(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1).saved(P3, 3)
        val wallets = phone.unlocked()
        assertFalse(wallets.lockRead(lockPresent = true), "a save owed while the lock never went")
        assertTrue(Place.all.all { phone.place(it).writes.isEmpty() }, "a return with the lock in place wrote")

        assertFalse(wallets.lockRead(lockPresent = false), "a save owed while the lock is gone")
        assertFalse(wallets.lockRead(lockPresent = false), "a save owed at a second read without the lock")
        assertTrue(Place.all.all { phone.place(it).writes.isEmpty() }, "written while the lock was gone")

        phone.place(P1).write = WriteResult.Unavailable(Why.TryLater) // the store is still making the new key
        assertTrue(wallets.lockRead(lockPresent = true), "no save owed after a write that must wait")
        phone.place(P1).write = null
        assertFalse(wallets.lockRead(lockPresent = true), "a save still owed once the key is ready")
        assertEquals(listOf("Replace", "Replace"), phone.place(P1).modes(), "place 1's writes")
        assertEquals(listOf("Replace"), phone.place(P3).modes(), "place 3's writes")
        assertEquals(words(1), SavedWallet(phone.place(P1)).openNow().let { assertIs<UnlockResult.Opened>(it).record.words }, "place 1's copy")
        assertEquals(words(3), SavedWallet(phone.place(P3)).openNow().let { assertIs<UnlockResult.Opened>(it).record.words }, "place 3's copy")
        assertTrue(wallets.listed.all { it.session.saved == SaveState.Saved }, "a wallet is not saved after the lock came back")

        assertFalse(wallets.lockRead(lockPresent = true))
        assertEquals(3, Place.all.sumOf { phone.place(it).writes.size }, "a later return wrote again")
    }

    // The lock came back while the store still makes the new key, and the user taps Enable on App Lock before the gate's next try. The tap
    // reads nothing, so it never gives up a copy the new key no longer opens, and never goes on without the owner. The gate's next try
    // saves the wallet again, and the tap after it proves the new copy.
    @Test
    fun anEnableTapBeforeTheGateSavesAgainKeepsTheStepAndTheCopy(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1)
        val wallets = phone.unlocked()
        val session = wallets.at(P1).session
        wallets.lockRead(lockPresent = false)
        phone.place(P1).write = WriteResult.Unavailable(Why.TryLater) // the store is still making the new key
        assertTrue(wallets.lockRead(lockPresent = true), "no save owed after a write that must wait")
        phone.place(P1).read = ReadResult.Unreadable // the new key landed, so the old copy no longer opens
        val tap = session.proveSavedCopy("test")
        assertEquals(Why.TryLater, assertIs<UnlockResult.Unavailable>(tap, "the tap").why)
        assertFalse(scanOpens(readBackScan(tap), enable = true, allowPasscode = false, copyGivenUp = !session.holdsCopy), "the Enable step went on")
        phone.place(P1).write = null
        phone.place(P1).read = null
        assertFalse(wallets.lockRead(lockPresent = true), "a save still owed once the key is ready")
        assertEquals(listOf("Replace", "Replace", "Replace"), phone.place(P1).modes(), "place 1's writes")
        assertEquals(UnlockResult.Verified, session.proveSavedCopy("test"), "the tap after the gate saved again")
    }

    // A lock removed and set again while the app was away never shows the block, but the probe finds the files without their key.
    @Test
    fun aReturnThatFindsTheKeyGoneSavesEveryWalletAgain(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1).saved(P2, 2)
        val wallets = phone.unlocked()
        phone.shelf.probe = StoreProbe.KeyGone
        assertFalse(wallets.lockRead(lockPresent = true), "a save still owed")
        assertEquals(listOf("Replace"), phone.place(P1).modes(), "place 1's writes")
        assertEquals(listOf("Replace"), phone.place(P2).modes(), "place 2's writes")
    }

    @Test
    fun placesAreNamedAndParsedAtTheEdges() {
        assertEquals("กระเป๋าใช้จ่าย", P1.walletName)
        assertEquals("กระเป๋า 2", P2.walletName)
        assertEquals("กระเป๋า 10", Place.parse(Place.COUNT)!!.walletName)
        assertNull(Place.parse(0))
        assertNull(Place.parse(Place.COUNT + 1))
        assertEquals(Place.COUNT, Place.all.size)
    }

    @Test
    fun onlyTestnetListsItsKeysAndOnlyMainnetAsks(): Unit = runBlocking {
        val list = FakePlainFile()
        val testnet = ShelfPhone().saved(P1, 1).saved(P2, 2).launch(testnetKeys = list)
        assertIs<Every.Open>(testnet.unlockEvery("test"))
        testnet.noteTestnetKeys()
        assertEquals(listOf(check(words(1)), check(words(2))), list.text!!.lines(), "each listed wallet's fingerprint, one a line")

        val writes = list.writes
        testnet.noteTestnetKeys()
        assertEquals(writes, list.writes, "nothing changed, so nothing is written")
        list.unreadable = true
        testnet.noteTestnetKeys()
        assertEquals(writes + 1, list.writes, "an unreadable file counts as empty, so the list is written")
        list.unreadable = false

        val earlier = FakePlainFile()
        val replaced = ShelfPhone().saved(P1, testRecord(words = words(1), fingerprint = check(words(1)), backupConfirmed = true, earlierFingerprints = listOf("aaaa1111"))).saved(P2, 2).launch(testnetKeys = earlier)
        assertIs<Every.Open>(replaced.unlockEvery("test"))
        assertEquals(listOf(check(words(1)), "aaaa1111", check(words(2))), replaced.testnetKeyList(), "earlier fingerprints are listed")
        replaced.noteTestnetKeys()
        assertEquals(replaced.testnetKeyList(), earlier.text!!.lines())
        val book = book(FakeVaultsStorage(), replaced).apply { sync() }
        book.edit { it.copy(keys = listOf(HARDWARE)) }
        assertEquals(WalletRemoval.Removed, replaced.remove(replaced.at(P2), book, "test") {})
        replaced.noteTestnetKeys()
        assertEquals(listOf(check(words(1)), "aaaa1111", check(words(2))), earlier.text!!.lines(), "a removed wallet's fingerprint stays in the file")
        val forgotten = ShelfPhone().launch(testnetKeys = earlier)
        val before = earlier.writes
        forgotten.noteTestnetKeys()
        assertEquals(before, earlier.writes, "a forget lists nothing and keeps every entry")
        assertEquals(3, earlier.text!!.lines().size)

        val unsure = FakePlainFile()
        val damaged = ShelfPhone().saved(P1, 1).saved(P2, 2)
        damaged.place(P2).read = ReadResult.Unavailable(Why.TryLater)
        val partial = damaged.launch(testnetKeys = unsure)
        assertIs<Every.Open>(partial.unlockEvery("test"))
        partial.noteTestnetKeys()
        assertEquals(0, unsure.writes, "a place that may still open could hold a key the list would miss")

        val main = ShelfPhone(KeyNetwork.MAIN).launch(testnetKeys = list)
        main.noteTestnetKeys()
        assertEquals(listOf(check(words(1)), check(words(2))), list.text!!.lines(), "mainnet never writes the list")
        val session = main.at(P1).session
        session.restoreFromWords(words(2))
        assertTrue(session.testnetWords, "a testnet wallet of this phone has these words")
        session.clear()
        session.restoreFromWords(words(3))
        assertFalse(session.testnetWords)
        assertEquals(SaveState.Saved, session.saved)

        list.unreadable = true
        val blind = ShelfPhone(KeyNetwork.MAIN).launch(testnetKeys = list).at(P1).session
        blind.restoreFromWords(words(2))
        assertFalse(blind.testnetWords, "an unreadable list shows no warning")
        val askedOnTestnet = ShelfPhone().launch(testnetKeys = FakePlainFile().apply { text = check(words(2)) }).at(P1).session
        askedOnTestnet.restoreFromWords(words(2))
        assertFalse(askedOnTestnet.testnetWords, "testnet never asks")
    }

    @Test
    fun aDamagedPlaceStaysOccupiedWhileTheOthersOpen(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1).saved(P2, 2).saved(P3, 3)
        phone.place(P2).read = ReadResult.Unreadable
        val wallets = phone.launch()
        val every = assertIs<Every.Open>(wallets.unlockEvery("test"))
        assertSame(P1, every.resume.place)
        assertEquals(listOf(P1, P3), wallets.all.map { it.place })
        assertEquals(setOf(P2), wallets.unopened.keys)
        assertEquals(Cause.Corrupt, assertIs<UnlockResult.Broken>(wallets.unopened.getValue(P2)).cause)
        assertFalse(wallets.vaultOwners()!!.everyPlaceOpened, "the damaged place might own the book")

        val added = assertNotNull(wallets.beginAdd(), "a damaged place must not stop an add")
        assertSame(P4, added.place, "the place of the damaged record is taken, so the next free one is used")
        added.session.generateThisDevice()
        assertTrue(phone.place(P2).writes.isEmpty(), "a damaged place is never written")
        assertEquals(0, phone.place(P2).erases)
    }

    @Test
    fun aNewerRecordIsTreatedAsDamagedAndNeverOverwritten(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1)
        phone.place(P2).write(v1Bytes(version = 2), WriteMode.Create)
        phone.place(P2).writes.clear()
        val wallets = phone.unlocked()
        assertEquals(setOf(P2), wallets.unopened.keys)
        assertEquals(Cause.NewerVersion, assertIs<UnlockResult.Broken>(wallets.unopened.getValue(P2)).cause)
        wallets.beginAdd()?.session?.generateThisDevice()
        assertTrue(phone.place(P2).writes.isEmpty(), "a Newer record must never be overwritten")
    }

    @Test
    fun aPlaceThatCouldNotBeReadThisMomentNeverBecomesARecoveryScreen(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1).saved(P2, 2)
        phone.place(P1).read = ReadResult.Cancelled
        phone.place(P2).read = ReadResult.Unreadable
        val refused = assertIs<Every.Refused>(phone.launch().unlockEvery("test"), "one place only failed to answer")
        assertEquals(UnlockResult.Cancelled, refused.result)

        val broken = ShelfPhone().saved(P1, 1).saved(P2, 2)
        broken.place(P1).read = ReadResult.Unreadable
        broken.place(P2).read = ReadResult.KeyGone
        assertIs<Every.Broken>(broken.launch().unlockEvery("test"), "every place can never open")

        val empty = ShelfPhone().launch()
        assertEquals(Cause.Missing, assertIs<Every.Broken>(empty.unlockEvery("test")).cause, "nothing found at all")
    }

    /** What a phone with a saved book of wallets does at cold start when each place in [slots] is broken ([shelfKeyGone]: the phone's key for the whole shelf is gone). */
    private suspend fun assertBookOpensTheWalletList(name: String, slots: Map<Place, Bad>, shelfKeyGone: Boolean = false) {
        val storage = FakeVaultsStorage()
        val phone = ShelfPhone()
        slots.keys.forEach { phone.saved(it, it.number) }
        phone.probeBook = storage::probe
        val shown = phone.seededBook(storage)
        slots.forEach { (place, bad) -> phone.breakSlot(place, bad) }
        if (shelfKeyGone) phone.shelf.probe = StoreProbe.KeyGone

        repeat(3) { start ->
            val wallets = phone.launch()
            val gate = WalletGateState(wallets)
            if (gate.boot == Boot.Locked) gate.unlock("test")
            val open = assertIs<Boot.Open>(gate.boot, "$name, cold start ${start + 1}: the app must reach the wallet list, not ${gate.boot}")
            assertEquals(MovieRoute.VaultList, open.route, "$name, cold start ${start + 1}")
            assertEquals(emptyList(), wallets.listed, "$name: no key opened")
            assertEquals(
                slots.mapValues { it.value.cause },
                wallets.unopened.mapValues { assertIs<UnlockResult.Broken>(it.value, name).cause },
                "$name: the broken slots stay visible as keys that cannot open",
            )
            assertEquals(shown, book(storage, wallets).apply { sync() }.current, "$name: every wallet is still in the book, cold start ${start + 1}")
        }
        assertEquals(0, storage.deletes, "$name: the book is never deleted as left behind")
        assertEquals(Marker.Kept, phone.shelf.marker, name)
        slots.keys.forEach { assertEquals(0, phone.place(it).erases, "$name: a broken slot is only erased by the user") }
    }

    @Test
    fun aSavedBookOfWalletsOpensTheWalletListWhenTheOnlyKeySlotIsDamaged(): Unit = runBlocking {
        assertBookOpensTheWalletList("one damaged slot", mapOf(P1 to Bad.Corrupt))
    }

    @Test
    fun aSavedBookOfWalletsOpensTheWalletListWhenTheOnlyKeySlotsKeyIsGone(): Unit = runBlocking {
        assertBookOpensTheWalletList("one slot whose key is gone", mapOf(P1 to Bad.KeyGone))
    }

    @Test
    fun aSavedBookOfWalletsOpensTheWalletListWhenTheOnlyKeySlotWasWrittenByANewerApp(): Unit = runBlocking {
        assertBookOpensTheWalletList("one slot written by a newer app", mapOf(P1 to Bad.Newer))
    }

    @Test
    fun aSavedBookOfWalletsOpensTheWalletListWhenThreeKeySlotsAreBrokenInThreeWays(): Unit = runBlocking {
        assertBookOpensTheWalletList("three slots, each broken another way", mapOf(P1 to Bad.Corrupt, P2 to Bad.KeyGone, P3 to Bad.Newer))
    }

    @Test
    fun aSavedBookOfWalletsOpensTheWalletListWhenThePhonesKeyIsGoneForTheWholeShelf(): Unit = runBlocking {
        assertBookOpensTheWalletList("the phone's key gone for the whole shelf", mapOf(P1 to Bad.KeyGone, P2 to Bad.KeyGone), shelfKeyGone = true)
    }

    @Test
    fun aColdStartWithTheShelfKeyGoneAndASavedBookBootsLockedAndTheUnlockOpensTheWalletList(): Unit = runBlocking {
        val storage = FakeVaultsStorage()
        val phone = ShelfPhone().saved(P1, 1)
        phone.probeBook = storage::probe
        val shown = phone.seededBook(storage)
        phone.breakSlot(P1, Bad.KeyGone)
        phone.shelf.probe = StoreProbe.KeyGone

        repeat(2) {
            val gate = WalletGateState(phone.launch())
            assertEquals(Boot.Locked, gate.boot, "start ${it + 1}: the saved book makes this the owner's phone, so the owner check comes first, not recovery")
            gate.unlock("test")
            assertEquals(MovieRoute.VaultList, assertIs<Boot.Open>(gate.boot, "start ${it + 1}").route)
        }
        assertEquals(0, storage.deletes)
        assertEquals(shown, book(storage, phone.unlocked()).apply { sync() }.current)
        assertEquals(0, phone.place(P1).erases, "the broken record is not erased")
    }

    @Test
    fun aColdStartWithTheShelfKeyGoneStaysLockedWhenTheBookIsOnlyUnavailableOrItsOwnerCheckRefusesAndErasesNothing(): Unit = runBlocking {
        val storage = FakeVaultsStorage()
        val phone = ShelfPhone().saved(P1, 1)
        phone.probeBook = storage::probe
        phone.seededBook(storage)
        phone.breakSlot(P1, Bad.KeyGone)
        phone.shelf.probe = StoreProbe.KeyGone

        phone.probeBook = { VaultsProbe.Unavailable(Why.TryLater) }
        val unreadable = WalletGateState(phone.launch())
        assertEquals(Boot.Locked, unreadable.boot, "a book that cannot be read this moment is no reason to wipe or to show recovery")
        unreadable.unlock("test")
        assertEquals(Boot.Locked, unreadable.boot)
        assertEquals(Why.TryLater, assertIs<UnlockResult.Unavailable>(unreadable.lastAttempt).why)

        phone.probeBook = storage::probe
        phone.bookOwnerCheck = { UnlockResult.Cancelled }
        val refused = WalletGateState(phone.launch())
        assertEquals(Boot.Locked, refused.boot)
        refused.unlock("test")
        assertEquals(Boot.Locked, refused.boot, "the owner check did not pass, so nothing opens")
        assertEquals(UnlockResult.Cancelled, refused.lastAttempt)
        assertEquals(0, storage.deletes)
        assertEquals(0, phone.place(P1).erases)
    }

    @Test
    fun withNothingSavedButBrokenSlotsTheRecoveryScreenStillShows(): Unit = runBlocking {
        val cases = listOf(
            Triple("a damaged slot", mapOf(P1 to Bad.Corrupt), false),
            Triple("every slot broken another way", mapOf(P1 to Bad.Corrupt, P2 to Bad.KeyGone, P3 to Bad.Newer), false),
            Triple("the phone's key gone for the whole shelf", mapOf(P1 to Bad.KeyGone), true),
        )
        for ((case, slots, shelfKeyGone) in cases) {
            val phone = ShelfPhone()
            slots.keys.forEach { phone.saved(it, it.number) }
            slots.forEach { (place, bad) -> phone.breakSlot(place, bad) }
            if (shelfKeyGone) phone.shelf.probe = StoreProbe.KeyGone
            val gate = WalletGateState(phone.launch())
            if (gate.boot == Boot.Locked) gate.unlock("test")
            assertIs<Boot.Broken>(gate.boot, "$case: no book, so there is nothing to open to")
            gate.forget("test")
            assertEquals(Boot.Onboarding, gate.boot, "$case: the recovery screen's Forget still starts again")
        }
    }

    @Test
    fun aRefusedOwnerCheckInstallsNothing(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1).saved(P2, 2)
        phone.shelf.refuse = ReadResult.Denied
        val wallets = phone.launch()
        assertEquals(UnlockResult.Denied, assertIs<Every.Refused>(wallets.unlockEvery("test")).result)
        assertTrue(wallets.at(P1).session.words.isEmpty(), "a refused check installs nothing")
    }

    @Test
    fun aRecordThatFailsToInstallStaysOccupiedAndTheOthersOpen(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1).saved(P2, 2)
        phone.derive = { w, p -> if (w == words(2)) "deadbeef" else check(w, p) } // place 2's words no longer derive to its record's check value
        val wallets = phone.launch()
        assertIs<Every.Open>(wallets.unlockEvery("test"))
        assertEquals(setOf(P2), wallets.unopened.keys)
        assertEquals(listOf(P1), wallets.all.map { it.place })
        assertEquals(0, phone.place(P2).erases, "a mismatch is never erased")
        assertEquals(1, phone.shelf.sheets)
    }

    @Test
    fun anUnlockThatInstallsNothingLeavesTheFirstEntryUsable(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1)
        phone.derive = { _, _ -> "deadbeef" }
        val wallets = phone.launch()
        assertIs<Every.Broken>(wallets.unlockEvery("test"))
        assertEquals(listOf(P1), wallets.all.map { it.place })
        assertTrue(wallets.at(P1).session.words.isEmpty(), "a mismatch left no key in memory")
    }

    @Test
    fun anUnlockKeepsTheFirstEntrysObjectSoAReferenceTakenBeforeItStaysGood(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1).saved(P2, 2)
        val wallets = phone.launch()
        val before = wallets.at(P1)
        assertIs<Every.Open>(wallets.unlockEvery("test"))
        assertSame(before, wallets.at(P1))
        assertEquals(words(1), before.session.words)
    }

    @Test
    fun theWalletToOpenIsTheUnfinishedOneThenTheLastUsedThenTheLowest(): Unit = runBlocking {
        val unfinished = ShelfPhone().saved(P1, 1).saved(P2, recordOf(2, addressTypeConfirmed = false)).saved(P3, 3)
        unfinished.last.text = "3"
        assertSame(P2, assertIs<Every.Open>(unfinished.launch().unlockEvery("test")).resume.place, "an unfinished wallet opens first")

        val lastUsed = ShelfPhone().saved(P1, 1).saved(P2, 2).saved(P3, 3)
        lastUsed.last.text = "3"
        assertSame(P3, assertIs<Every.Open>(lastUsed.launch().unlockEvery("test")).resume.place, "the last used")

        for (text in listOf("not a number", "11", "0", "")) {
            val damagedFile = ShelfPhone().saved(P1, 1).saved(P2, 2)
            damagedFile.last.text = text
            assertSame(P1, assertIs<Every.Open>(damagedFile.launch().unlockEvery("test")).resume.place, "a last-wallet file of [$text] falls to the lowest place")
        }

        val goneWallet = ShelfPhone().saved(P2, 2).saved(P3, 3)
        goneWallet.last.text = "1" // the wallet last used was since removed
        assertSame(P2, assertIs<Every.Open>(goneWallet.launch().unlockEvery("test")).resume.place, "the lowest place that opened")
    }

    @Test
    fun theGateOpensAtTheResumeWalletsRoute(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1).saved(P2, recordOf(2, backupConfirmed = false))
        phone.last.text = "2"
        phone.bookAnswersAppLock = true // first setup is over
        val wallets = phone.launch()
        val gate = WalletGateState(wallets)
        assertEquals(Boot.Locked, gate.boot)
        gate.unlock("test")
        val open = assertIs<Boot.Open>(gate.boot)
        assertSame(P2, open.place)
        assertEquals(MovieRoute.VaultList, open.route, "the wallet not backed up lands on the Wallet list")
        assertEquals(Stop(MovieRoute.VaultList, P2), Stop(open.route, open.place))
    }

    @Test
    fun whenNoPlaceOpensTheGateIsBrokenAndForgetErasesEveryPlace(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1).saved(P2, 2)
        phone.place(P1).read = ReadResult.Unreadable
        phone.place(P2).read = ReadResult.KeyGone
        val wallets = phone.launch()
        val gate = WalletGateState(wallets)
        gate.unlock("test")
        assertIs<Boot.Broken>(gate.boot)
        gate.forget("test")
        assertEquals(Boot.Onboarding, gate.boot, "a recovery screen's forget")
        assertEquals(1, phone.place(P1).erases)
        assertEquals(1, phone.place(P2).erases)
        assertEquals(1, phone.scansForgotten)
        assertEquals(1, phone.booksForgotten)
        assertEquals(Marker.Empty, phone.shelf.marker)
    }

    @Test
    fun forgetFromLockedIsOneOwnerCheckAndErasesEveryPlace(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1).saved(P2, 2)
        phone.last.text = "2"
        val wallets = phone.launch()
        val gate = WalletGateState(wallets)
        gate.forget("test")
        assertEquals(Boot.Onboarding, gate.boot)
        assertEquals(1, phone.shelf.sheets, "one owner check for the whole phone")
        assertTrue(Place.all.all { phone.place(it).erases == 1 }, "every place is erased")
        assertEquals(StoreProbe.Empty, phone.shelf.store(P1).probe())
        assertNull(phone.last.text, "the last-wallet file goes with a Forget")
        assertEquals(listOf(P1), wallets.all.map { it.place })
        assertTrue(wallets.at(P1).session.words.isEmpty(), "the phone is back to one empty first wallet")
        assertEquals(emptyList(), wallets.listed)
    }

    @Test
    fun aForgetMovesEveryOlderGuardFirstOrErasesNothing(): Unit = runBlocking {
        val pendingA = UnconfirmedSend(TEST_TXID, SENT_AT)
        val pendingB = UnconfirmedSend("b".repeat(64), SENT_AT + 1)
        val a = recordOf(1)
        val b = recordOf(2)
        val phone = ShelfPhone()
        phone.place(P1).write(oldRecordBytesFor(a, pendingA), WriteMode.Create)
        phone.place(P2).write(oldRecordBytesFor(b, pendingB), WriteMode.Create)
        val wallets = phone.launch()
        phone.guards.text = "garbage\n" // a guard file that cannot take them
        val gate = WalletGateState(wallets)
        gate.forget("test")
        assertEquals(Boot.Locked, gate.boot, "a forget that cannot move the older guards")
        assertEquals(0, phone.place(P1).erases + phone.place(P2).erases, "nothing is erased")

        phone.guards.delete()
        gate.forget("test")
        assertEquals(Boot.Onboarding, gate.boot)
        assertEquals(pendingA, phone.guards.guardOf(a.fingerprint))
        assertEquals(pendingB, phone.guards.guardOf(b.fingerprint))
    }

    @Test
    fun aNewWalletTakesTheLowestFreePlaceAndSavesItselfThere(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1).saved(P3, 3)
        val wallets = phone.unlocked()
        val w = assertNotNull(wallets.beginAdd())
        assertSame(P2, w.place, "the gap at 2 is used first, so a removed number comes back")
        assertEquals(listOf(P1, P2, P3), wallets.all.map { it.place })
        assertTrue(Place.all.all { phone.place(it).writes.isEmpty() }, "beginAdd writes nothing")
        assertEquals(emptyList(), wallets.listed.filter { it === w }, "an empty new wallet is not listed")

        phone.nextWords = words(2)
        w.session.generateThisDevice()
        assertEquals(1, phone.place(P2).writes.size)
        assertTrue(phone.place(P1).writes.isEmpty() && phone.place(P3).writes.isEmpty(), "no other place is written")
        assertEquals(SaveState.Saved, w.session.saved)
        assertEquals("กระเป๋า 2", w.session.walletName)
        assertTrue(w in wallets.listed)
        assertNotSame(wallets.at(P1).chain, w.chain, "a wallet's chain state is its own")
    }

    @Test
    fun anAbandonedAddIsReusedNotLeftBehind(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1)
        val wallets = phone.unlocked()
        val first = wallets.beginAdd()
        assertSame(first, wallets.beginAdd(), "an add that made nothing is the same empty entry")
        assertEquals(2, wallets.all.size)

        first!!.session.restoreFromWords(words(9), "a passphrase") // staged, waits for the fingerprint check, nothing is written
        assertEquals(SaveState.Staged, first.session.saved)
        assertFalse(first in wallets.listed, "a staged import is not a wallet yet")
        assertTrue(phone.place(P2).writes.isEmpty())
        assertSame(first, wallets.beginAdd(), "a staged import gives way to the next add")
        first.session.restoreFromWords(words(9))
        assertEquals(SaveState.Saved, first.session.saved)
    }

    @Test
    fun anAddIsRefusedWhenEveryPlaceIsTaken(): Unit = runBlocking {
        val phone = ShelfPhone()
        for (i in 1..Place.COUNT) phone.saved(Place.parse(i)!!, i)
        val wallets = phone.unlocked()
        assertEquals(AddRefusal.Full, wallets.addRefusal())
        assertNull(wallets.beginAdd())
    }

    @Test
    fun aDamagedPlaceCountsTowardFull(): Unit = runBlocking {
        val phone = ShelfPhone()
        for (i in 1..Place.COUNT) phone.saved(Place.parse(i)!!, i)
        phone.place(Place.parse(10)!!).read = ReadResult.Unreadable
        val wallets = phone.unlocked()
        assertEquals(AddRefusal.Full, wallets.addRefusal(), "a place holding damaged bytes is occupied, not free")
    }

    @Test
    fun anAddIsRefusedWhileAWalletHasNotFinishedSetup(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1).saved(P2, recordOf(2, addressTypeConfirmed = false))
        val wallets = phone.unlocked()
        assertEquals(AddRefusal.SetupUnfinished, wallets.addRefusal())
        assertNull(wallets.beginAdd())
        wallets.at(P2).session.confirmAddressType()
        assertNull(wallets.addRefusal(), "once the type is confirmed the add goes on")
        assertNotNull(wallets.beginAdd())
    }

    @Test
    fun anAddIsRefusedWhileAWalletIsOnlyInMemory() {
        val phone = ShelfPhone()
        phone.place(P1).write = WriteResult.Unavailable(Why.NoScreenLock)
        val wallets = phone.launch()
        wallets.at(P1).session.generateThisDevice()
        assertEquals(SaveState.NotSaved, wallets.at(P1).session.saved)
        assertEquals(AddRefusal.NotSavedHere, wallets.addRefusal())
        assertNull(wallets.beginAdd())
        assertEquals(true, wallets.wordsOnlyInMemory(), "a switch of network would lose these words")
    }

    @Test
    fun aSwitchIsHeldForTheCauseOfEachUnsavedWallet(): Unit = runBlocking {
        assertEquals(SwitchHold.Clear, ShelfPhone().saved(P1, 1).unlocked().switchHold(), "a saved wallet")
        for ((why, hold) in listOf(
            Why.NoScreenLock to SwitchHold.PhoneCannotHold,
            Why.NotWired to SwitchHold.Unsaved,
            Why.TryLater to SwitchHold.Unsaved,
            Why.Other to SwitchHold.Unsaved,
        )) {
            val phone = ShelfPhone()
            phone.place(P1).write = WriteResult.Unavailable(why)
            val wallets = phone.launch()
            wallets.at(P1).session.generateThisDevice()
            assertEquals(hold, wallets.switchHold(), "a Create the phone refused for $why")
        }
        val phone = ShelfPhone().saved(P1, 1)
        val wallets = phone.unlocked()
        phone.place(P1).write = WriteResult.Unavailable(Why.Other)
        wallets.at(P1).session.markBackupConfirmed()
        assertEquals(SaveState.Saved, wallets.at(P1).session.saved)
        assertEquals(false, wallets.wordsOnlyInMemory(), "the earlier copy is on the phone")
        assertEquals(SwitchHold.Unsaved, wallets.switchHold(), "a failed Replace still loses its change when the words are dropped")
    }

    // The lock went away, so the saved copy is sealed to a dead key and the wallet owes a save, though it is still Saved and no save has
    // failed yet. A switch now would drop the words that save needs, so it waits until the save lands.
    @Test
    fun aSwitchIsHeldWhileASaveIsOwed(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1)
        val wallets = phone.unlocked()
        wallets.lockRead(lockPresent = false)
        assertEquals(SaveState.Saved, wallets.at(P1).session.saved)
        assertFalse(wallets.at(P1).session.lastSaveFailed, "a save failed")
        assertEquals(SwitchHold.Unsaved, wallets.switchHold(), "a switch while the copy waits to be saved again")
        assertFalse(wallets.lockRead(lockPresent = true), "a save still owed once the lock is back")
        assertEquals(SwitchHold.Clear, wallets.switchHold(), "the save landed")
    }

    @Test
    fun noWordsAreOnlyInMemoryOnceTheyAreSavedOrThereAreNone(): Unit = runBlocking {
        assertEquals(false, ShelfPhone().launch().wordsOnlyInMemory(), "no wallet")
        val wallets = ShelfPhone().saved(P1, 1).unlocked()
        assertEquals(1, wallets.listed.size, "the saved wallet is listed")
        assertEquals(false, wallets.wordsOnlyInMemory(), "a saved wallet")
    }

    @Test
    fun theWordsOfAWalletWhosePlaceDidNotOpenAreNotAddedASecondTime(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1).saved(P2, 2)
        phone.place(P2).read = ReadResult.Cancelled // its sheet was cancelled, so it opens at the next launch
        val wallets = phone.unlocked()
        val refusal = wallets.addRefusal()
        wallets.beginAdd()?.session?.restoreFromWords(words(2))
        phone.place(P2).read = null
        val fingerprints = phone.unlocked().all.map { it.session.fingerprint }
        assertEquals(fingerprints.distinct(), fingerprints, "the same words are on the phone twice")
        assertEquals(AddRefusal.Unopened, refusal)
    }

    @Test
    fun anAddIsRefusedWhileAPlaceThatMayOpenLaterDidNotOpen(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1).saved(P2, 2)
        phone.place(P2).read = ReadResult.Unavailable(Why.TryLater)
        val wallets = phone.unlocked()
        assertEquals(setOf(P2), wallets.unopened.keys)
        wallets.beginAdd()?.session?.restoreFromWords(words(2))
        assertEquals(listOf(P1), wallets.listed.map { it.place }, "the words of the place that did not open were added again")
        assertEquals(AddRefusal.Unopened, wallets.addRefusal())
    }

    @Test
    fun hardwareDuplicateCheckUsesSavedVaultBookEvenWhileAPhoneKeyPlaceIsUnopened(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1).saved(P2, testRecord(words = words(2), fingerprint = PUBLIC_FINGERPRINT, backupConfirmed = true))
        phone.derive = { w, p -> if (w == words(2) && p.isEmpty()) PUBLIC_FINGERPRINT else check(w, p) }
        val type = AddressType.NATIVE_SEGWIT
        val key = HwAccountKey(PUBLIC_ACCOUNTS.getValue(type).xpub, PUBLIC_FINGERPRINT, oneKeyPath(type, KeyNetwork.TEST))
        val taprootKey = HwAccountKey(PUBLIC_ACCOUNTS.getValue(AddressType.TAPROOT).xpub, PUBLIC_FINGERPRINT, oneKeyPath(AddressType.TAPROOT, KeyNetwork.TEST))

        // Save a phone single-sig wallet for P2's key in VaultBook before P2 fails to open on a later launch.
        val bookWithSigStorage = FakeVaultsStorage()
        val initialWallets = phone.unlocked()
        val initialBook = book(bookWithSigStorage, initialWallets).apply { sync() }
        val sig = assertIs<SingleSigAdd.Added>(SingleSigWallets(initialBook, phoneKeys = { initialWallets.listed }, notKept = initialWallets::notKept).add(type, key)).wallet

        phone.place(P2).read = ReadResult.Unavailable(Why.TryLater)
        val walletsWithUnopened = phone.unlocked()
        assertEquals(setOf(P2), walletsWithUnopened.unopened.keys)
        assertEquals(AddRefusal.Unopened, walletsWithUnopened.addRefusal(), "adding another phone key is still refused while P2 may open")

        // Even while P2 is unopened, VaultBook.singleSigs is the single source of truth: matching hardware add is refused as Duplicate.
        val openedBookWithSig = book(bookWithSigStorage, walletsWithUnopened)
        assertEquals(
            HardwareAdd.Duplicate(sig.name),
            HardwareWallets(openedBookWithSig).add(WalletKind.JADE, type, key.copy(masterFingerprint = PUBLIC_FINGERPRINT.uppercase())),
            "a saved single-sig wallet in VaultBook blocks the duplicate hardware wallet even while P2 is unopened",
        )
        assertEquals(emptyList(), openedBookWithSig.current.hardware)

        // Another address type for the same fingerprint has no single-sig wallet in the book, so it is allowed.
        assertIs<HardwareAdd.Added>(
            HardwareWallets(openedBookWithSig).add(WalletKind.JADE, AddressType.TAPROOT, taprootKey),
            "another address type of the same fingerprint is allowed",
        )

        // A phone key at an unopened place with NO single-sig wallet in the book does not block adding a hardware wallet.
        val emptyBookStorage = FakeVaultsStorage()
        val emptyBook = book(emptyBookStorage, walletsWithUnopened).apply { sync() }
        assertIs<HardwareAdd.Added>(
            HardwareWallets(emptyBook).add(WalletKind.JADE, type, key),
            "a phone key with no single-sig wallet does not block creating a hardware wallet",
        )

        // If the book itself cannot be read or judged, HardwareWallets.add returns NotSaved.
        val unreadableStorage = FakeVaultsStorage(bookWithSigStorage.text).apply { unreadable = true }
        assertEquals(
            HardwareAdd.NotSaved,
            HardwareWallets(book(unreadableStorage, walletsWithUnopened)).add(WalletKind.JADE, type, key),
            "an unreadable book returns NotSaved",
        )
        val damagedBook = book(FakeVaultsStorage("not a book"), walletsWithUnopened).apply { sync() }
        assertEquals(
            HardwareAdd.NotSaved,
            HardwareWallets(damagedBook).add(WalletKind.JADE, type, key),
            "a damaged book returns NotSaved",
        )
    }

    @Test
    fun aPlaceThatCanNeverOpenStillAllowsAnAddEvenOfItsWords(): Unit = runBlocking {
        val broken = listOf(
            Cause.Corrupt to ReadResult.Unreadable,
            Cause.KeyGone to ReadResult.KeyGone,
            Cause.NewerVersion to ReadResult.Bytes(v1Bytes(version = 2), ANY_VERSION),
        )
        for ((cause, read) in broken) {
            val phone = ShelfPhone().saved(P1, 1).saved(P2, 2)
            phone.place(P2).read = read
            val wallets = phone.unlocked()
            assertEquals(cause, assertIs<UnlockResult.Broken>(wallets.unopened.getValue(P2)).cause)
            assertNull(wallets.addRefusal(), "$cause")
            val w = assertNotNull(wallets.beginAdd(), "$cause")
            w.session.restoreFromWords(words(2)) // its fingerprint is unknown and it can never open in this build
            assertEquals(SaveState.Saved, w.session.saved, "a copy beside it is accepted, $cause")
        }
    }

    @Test
    fun aNewKeyNeverCopiesAnotherKeysAppLockFlag(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1)
        val wallets = phone.unlocked()
        wallets.at(P1).session.markAppLockEnabled()
        val w = wallets.beginAdd()!!
        assertFalse(w.session.appLockEnabled, "App Lock lives in the book: a key added later does not carry it")
        w.session.clear()
        assertFalse(w.session.appLockEnabled, "and clear does not give it one")
    }

    @Test
    fun importingWordsAlreadyOnThePhoneIsRefusedAndChangesNothing(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1)
        val wallets = phone.unlocked()
        val w = wallets.beginAdd()!!
        w.session.restoreFromWords(words(1))
        assertNotNull(w.session.lastError, "another wallet holds these words")
        assertTrue(w.session.words.isEmpty(), "a refused import applies no key")
        assertTrue(phone.place(w.place).writes.isEmpty(), "and writes nothing")

        // A staged import is checked by the fingerprint its passphrase gives, before anything is staged.
        phone.derive = { word, passphrase -> if (word == words(2) && passphrase == "p") check(words(1)) else check(word, passphrase) }
        w.session.restoreFromWords(words(2), "p")
        assertNotNull(w.session.lastError, "the staged import's fingerprint is on the phone")
        assertEquals(SaveState.NotSaved, w.session.saved, "nothing was staged")
        assertFalse(w in wallets.listed)
    }

    @Test
    fun aNewKeysPassphraseCannotMoveOntoAnotherWalletsFingerprint(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1)
        phone.nextWords = words(2)
        val wallets = phone.unlocked()
        val w = wallets.beginAdd()!!
        w.session.generateThisDevice()
        val before = w.session.fingerprint
        phone.derive = { word, passphrase -> if (word == words(2) && passphrase == "secret") check(words(1)) else check(word, passphrase) }
        w.session.changeNewKeyPassphrase("secret")
        assertNotNull(w.session.lastError)
        assertEquals(before, w.session.fingerprint, "the session keeps its own key")
    }

    @Test
    fun theSameWalletKeepsItsOwnPassphraseChange(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1)
        phone.nextWords = words(2)
        val wallets = phone.unlocked()
        val w = wallets.beginAdd()!!
        w.session.generateThisDevice()
        w.session.changeNewKeyPassphrase("mine")
        assertNull(w.session.lastError, "a new passphrase on this wallet's own words is fine")
        assertEquals(check(words(2), "mine"), w.session.fingerprint)
    }

    @Test
    fun everySetupEndsOnTheKeyringAndItsKeyIsFinalFromThere(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1)
        phone.nextWords = words(5)
        val wallets = phone.unlocked()
        val w = assertNotNull(wallets.beginAdd())
        w.session.generateThisDevice()
        w.session.confirmAddressType()
        assertTrue(w.session.inFirstSetup)
        assertEquals(MovieRoute.Keyring, endSetup(w.session))
        assertFalse(w.session.inFirstSetup)
        val key = w.session.fingerprint // a vault may use it from here on
        w.session.changeNewKeyPassphrase("later") // Backup Words' passphrase row
        assertEquals(key, w.session.fingerprint, "a key setup finished must stay")
    }

    @Test
    fun theWalletListReadsAWalletWhoseSetupJustEnded(): Unit = runBlocking {
        val fresh = ShelfPhone().apply { nextWords = words(5) }
        val first = fresh.launch()
        first.at(P1).session.generateThisDevice()
        first.at(P1).session.confirmAddressType()
        endSetup(first.at(P1).session)
        first.refreshBalances(vaults = emptyList())
        assertEquals(listOf(check(words(5))), fresh.binds, "a first wallet on a fresh phone")

        val phone = ShelfPhone().saved(P1, 1)
        val wallets = phone.unlocked()
        wallets.refreshBalances(vaults = emptyList())
        phone.binds.clear()
        phone.nextWords = words(6)
        val w = assertNotNull(wallets.beginAdd())
        w.session.generateThisDevice()
        w.session.confirmAddressType()
        endSetup(w.session)
        wallets.refreshBalances(vaults = emptyList())
        assertEquals(listOf(check(words(6))), phone.binds, "a second wallet beside one read a moment ago")
    }

    @Test
    fun theWalletInUseIsReadFirstSoAnotherScanThatStopsThePassCannotLeaveItUnbound(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1).saved(P2, 2)
        val wallets = phone.unlocked()
        phone.scanResult = HotScan.CONTINUING
        wallets.refreshBalances(vaults = emptyList(), first = P2)
        assertEquals(listOf(check(words(2))), phone.binds)
    }

    @Test
    fun guardsAndChainStateStayWithTheirWallet(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1).saved(P2, 2)
        val wallets = phone.unlocked()
        assertEquals(Claim.Written, wallets.at(P1).session.recordUnconfirmedSend(TEST_TXID, SENT_AT))
        assertEquals(UnconfirmedSend(TEST_TXID, SENT_AT), wallets.at(P1).session.unconfirmedSend())
        assertNull(wallets.at(P2).session.unconfirmedSend(), "a payment of one wallet never reaches another")
        assertNotSame(wallets.at(P1).chain, wallets.at(P2).chain)
    }

    @Test
    fun clearingADamagedGuardFileOnOneWalletKeepsItDamagedForTheOthers(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1).saved(P2, 2)
        val wallets = phone.unlocked()
        val a = wallets.at(P1).session
        assertEquals(Claim.Written, wallets.at(P2).session.recordUnconfirmedSend(TEST_TXID, SENT_AT))
        phone.guards.text += "x" // the file no longer decodes
        assertTrue(a.clearUnconfirmedSend(SingleSigWallet.DamagedGuard), "wallet 1's clear")
        assertNull(a.unconfirmedSend(), "wallet 1 may pay again")
        val b = phone.unlocked().at(P2).session
        assertEquals(SingleSigWallet.DamagedGuard, b.unconfirmedSend(), "wallet 2's payment may be out, so it must still refuse a new one")
        assertEquals(Claim.Damaged, b.recordUnconfirmedSend("b".repeat(64), SENT_AT))
        assertTrue(b.clearUnconfirmedSend(SingleSigWallet.DamagedGuard), "wallet 2's own clear")
        assertNull(b.unconfirmedSend())
        assertNull(phone.guards.text, "the last line's clear deletes the file")
    }

    @Test
    fun aPhoneWalletsClearOfADamagedGuardFileKeepsItDamagedForTheBooksWallets(): Unit = runBlocking {
        val hardware = PUBLIC_JADE_WALLET.guardKey
        val phone = ShelfPhone().saved(P1, 1).saved(P2, 2)
        phone.bookKeys = listOf(hardware)
        val wallets = phone.unlocked()
        assertEquals(listOf(check(words(1)), check(words(2)), hardware), wallets.guardKeys())
        phone.guards.text = "garbage\n"
        assertTrue(wallets.at(P1).session.clearUnconfirmedSend(SingleSigWallet.DamagedGuard), "wallet 1's clear")
        assertEquals(SingleSigWallet.DamagedGuard, PendingPayments(phone.guards).of(hardware), "the hardware wallet's payment may be out")
        assertEquals(SingleSigWallet.DamagedGuard, wallets.at(P2).session.unconfirmedSend())

        phone.guards.text = "garbage\n"
        phone.bookKeys = null
        assertNull(wallets.guardKeys())
        assertFalse(wallets.at(P1).session.clearUnconfirmedSend(SingleSigWallet.DamagedGuard), "a book that cannot be judged may hold a wallet whose guard this would drop")
        assertEquals("garbage\n", phone.guards.text)
    }

    @Test
    fun aDamagedGuardFileIsNotClearedWhileAWalletThatMayOpenLaterIsUnread(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1).saved(P2, 2)
        phone.guards.text = "garbage\n"
        phone.place(P2).read = ReadResult.Cancelled
        assertFalse(phone.unlocked().at(P1).session.clearUnconfirmedSend(SingleSigWallet.DamagedGuard), "wallet 2 is unread, so no line can keep its guard")
        assertEquals("garbage\n", phone.guards.text)

        phone.place(P2).read = null
        val wallets = phone.unlocked()
        assertTrue(wallets.at(P1).session.clearUnconfirmedSend(SingleSigWallet.DamagedGuard))
        assertEquals(SingleSigWallet.DamagedGuard, wallets.at(P2).session.unconfirmedSend())

        val broken = ShelfPhone().saved(P1, 1).saved(P2, 2)
        broken.guards.text = "garbage\n"
        broken.place(P2).read = ReadResult.KeyGone
        assertTrue(broken.unlocked().at(P1).session.clearUnconfirmedSend(SingleSigWallet.DamagedGuard), "a place that can never open holds nothing back")
    }

    @Test
    fun removingTheFirstWalletKeepsTheOthersAndHandsTheBookToTheNext(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1).saved(P2, 2).saved(P3, 3)
        val wallets = phone.unlocked()
        val storage = FakeVaultsStorage()
        val book = book(storage, wallets).apply { sync() }
        book.edit { it.copy(keys = listOf(HARDWARE)) } // the book's first save names the wallet at the lowest place
        assertEquals(check(words(1)), storedOwner(storage), "the book names the first wallet before the removal")

        var shown: OpenWallet? = null
        val removed = wallets.remove(wallets.at(P1), book, "test") { shown = it }
        assertEquals(WalletRemoval.Removed, removed)
        assertEquals(check(words(2)), storedOwner(storage), "the book was handed over before the erase")
        assertEquals(1, phone.place(P1).erases, "the removed wallet's place is erased")
        assertEquals(0, phone.place(P2).erases + phone.place(P3).erases, "no other place is touched")
        assertEquals(Marker.Kept, phone.shelf.marker, "other wallets are still here, so the phone is not marked empty")
        assertSame(P2, shown?.place, "the next wallet is handed to the Back stack")
        assertEquals(listOf(P2, P3), wallets.all.map { it.place })

        val w = assertNotNull(wallets.beginAdd())
        assertSame(P1, w.place, "a removed number comes back")
        assertEquals("กระเป๋าใช้จ่าย", w.session.walletName)
    }

    @Test
    fun aBookNamingAnotherWalletIsNotRewrittenByARemoval(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1).saved(P2, 2)
        val wallets = phone.unlocked()
        val storage = FakeVaultsStorage()
        val book = book(storage, wallets).apply { sync() }
        book.edit { it.copy(keys = listOf(HARDWARE)) }
        val writes = storage.writes
        assertEquals(WalletRemoval.Removed, wallets.remove(wallets.at(P2), book, "test") {})
        assertEquals(writes, storage.writes, "the book already names a wallet that stays")
        assertEquals(check(words(1)), storedOwner(storage))
    }

    @Test
    fun aKeyInAVaultCannotBeRemovedAndNoOwnerCheckIsAsked(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1).saved(P2, 2)
        val wallets = phone.unlocked()
        val storage = FakeVaultsStorage()
        val book = book(storage, wallets).apply { sync() }
        book.edit { it.copy(vaults = listOf(vaultUsing(check(words(2))))) }
        val read = phone.place(P2).served.size
        assertEquals(WalletRemoval.InVault, wallets.remove(wallets.at(P2), book, "test") { error("not gone") })
        assertEquals(read, phone.place(P2).served.size, "a refused removal asks for no owner check")
        assertEquals(0, phone.place(P2).erases)
        assertEquals(listOf(P1, P2), wallets.all.map { it.place })
    }

    @Test
    fun aVaultRemovalThatCouldNotBeSavedStillKeepsTheWalletWhoseKeyItUses(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1).saved(P2, 2)
        val wallets = phone.unlocked()
        val storage = FakeVaultsStorage()
        val book = book(storage, wallets).apply { sync() }
        val vault = vaultUsing(check(words(2)))
        book.edit { it.copy(vaults = listOf(vault)) }

        storage.failWrite = true // a full disk, say: the book cannot be written, while a wallet's own record could still be erased
        assertEquals(VaultRemoval.NotSaved, VaultDraft(book).remove(vault.id) { true })
        assertEquals(true, book.usesKey(check(words(2))), "the vault still uses wallet 2's key")
        assertEquals(WalletRemoval.InVault, wallets.remove(wallets.at(P2), book, "test") { error("not gone") })
        assertEquals(0, phone.place(P2).erases, "wallet 2's words are not erased")
    }

    @Test
    fun aBookThatCannotBeJudgedRefusesARemovalWithoutAnOwnerCheck(): Unit = runBlocking {
        val cases = listOf(
            "damaged" to FakeVaultsStorage("not a book"),
            "written by a newer app" to FakeVaultsStorage("MV5\n8 0a1b2c3d\n"),
            "not readable this moment" to FakeVaultsStorage().apply { unreadable = true },
        )
        for ((case, storage) in cases) {
            val phone = ShelfPhone().saved(P1, 1).saved(P2, 2)
            val wallets = phone.unlocked()
            val before = storage.text
            val book = book(storage, wallets)
            val read = phone.place(P2).served.size
            assertEquals(WalletRemoval.InVault, wallets.remove(wallets.at(P2), book, "test") { error("not gone") }, case)
            assertEquals(read, phone.place(P2).served.size, "no owner check, $case")
            assertEquals(0, phone.place(P2).erases, "nothing erased, $case")
            assertEquals(before, storage.text, "the book is left alone, $case")
        }
    }

    @Test
    fun theOnlyWalletCannotBeRemoved(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1)
        val wallets = phone.unlocked()
        val book = book(FakeVaultsStorage(), wallets).apply { sync() }
        assertEquals(WalletRemoval.NotErased, wallets.remove(wallets.at(P1), book, "test") { error("not gone") })
        assertEquals(0, phone.place(P1).erases)
    }

    @Test
    fun aRefusedOwnerCheckRemovesNothingAndTheBookIsNotHandedOver(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1).saved(P2, 2)
        val wallets = phone.unlocked()
        val storage = FakeVaultsStorage()
        val book = book(storage, wallets).apply { sync() }
        book.edit { it.copy(keys = listOf(HARDWARE)) }
        val writes = storage.writes
        phone.place(P1).read = ReadResult.Cancelled
        val removal = wallets.remove(wallets.at(P1), book, "test") { error("not gone") }
        assertEquals(UnlockResult.Cancelled, assertIs<WalletRemoval.Refused>(removal).result)
        assertEquals(writes, storage.writes, "the book stays with its owner")
        assertEquals(0, phone.place(P1).erases)
    }

    @Test
    fun aHandOverThatFailsRemovesNothing(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1).saved(P2, 2)
        val wallets = phone.unlocked()
        val storage = FakeVaultsStorage()
        val book = book(storage, wallets).apply { sync() }
        book.edit { it.copy(keys = listOf(HARDWARE)) }
        storage.failWrite = true
        assertEquals(WalletRemoval.NotErased, wallets.remove(wallets.at(P1), book, "test") { error("not gone") })
        assertEquals(0, phone.place(P1).erases, "the wallet stays while the book cannot move")
        assertTrue(wallets.at(P1).session.words == words(1), "nothing left memory")
    }

    @Test
    fun aFailedEraseKeepsTheWalletInMemory(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1).saved(P2, 2)
        phone.place(P1).erase = failedErase(Why.Other)
        val wallets = phone.unlocked()
        val book = book(FakeVaultsStorage(), wallets).apply { sync() }
        assertEquals(WalletRemoval.NotErased, wallets.remove(wallets.at(P1), book, "test") { error("not gone") })
        assertEquals(listOf(P1, P2), wallets.all.map { it.place })
        assertEquals(words(1), wallets.at(P1).session.words)
        wallets.at(P1).session.markBackupConfirmed()
        assertEquals(SaveState.Saved, wallets.at(P1).session.saved, "the session keeps its copy's version after the failed erase")
    }

    @Test
    fun anOlderGuardMovesBeforeARemovalAndARefusalKeepsTheWallet(): Unit = runBlocking {
        val pending = UnconfirmedSend(TEST_TXID, SENT_AT)
        val a = recordOf(2)
        val phone = ShelfPhone().saved(P1, 1)
        phone.place(P2).write(oldRecordBytesFor(a, pending), WriteMode.Create)
        phone.place(P2).writes.clear()
        phone.guards.unreadable = true // at the unlock the guard file cannot take it, so the record keeps it
        val wallets = phone.unlocked()
        val book = book(FakeVaultsStorage(), wallets).apply { sync() }
        assertEquals(WalletRemoval.NotErased, wallets.remove(wallets.at(P2), book, "test") { error("not gone") }, "while the guard file cannot take it")
        assertEquals(0, phone.place(P2).erases)

        phone.guards.unreadable = false
        assertEquals(WalletRemoval.Removed, wallets.remove(wallets.at(P2), book, "test") {})
        assertEquals(pending, phone.guards.guardOf(a.fingerprint), "the guard outlives the wallet, so the same words refuse until it settles")
        assertEquals(1, phone.place(P2).erases)
    }

    @Test
    fun aPlaceThatNoLongerHoldsThisWalletIsNotErased(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1).saved(P2, 2)
        val wallets = phone.unlocked()
        val book = book(FakeVaultsStorage(), wallets).apply { sync() }
        phone.place(P2).read = ReadResult.Bytes(v1Bytes(), ANY_VERSION) // another wallet's record now sits at this place
        assertEquals(WalletRemoval.NotErased, wallets.remove(wallets.at(P2), book, "test") { error("not gone") })
        assertEquals(0, phone.place(P2).erases)
    }

    @Test
    fun aWalletThatWasNeverSavedIsNotRemoved(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1)
        val wallets = phone.unlocked()
        val w = assertNotNull(wallets.beginAdd())
        phone.place(P2).write = WriteResult.Unavailable(Why.Other)
        phone.nextWords = words(2)
        w.session.generateThisDevice()
        assertEquals(SaveState.NotSaved, w.session.saved)
        val removal = wallets.remove(w, book(FakeVaultsStorage(), wallets).apply { sync() }, "test") {}
        assertEquals(WalletRemoval.NotErased, removal, "a key held only in memory is not dropped by Remove")
        assertEquals(words(2), w.session.words)
        assertTrue(w in wallets.listed)
    }

    @Test
    fun theBookIsNotHandedToAWalletStillInSetup(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1)
        val wallets = phone.unlocked()
        val storage = FakeVaultsStorage()
        val book = book(storage, wallets).apply { sync() }
        book.edit { it.copy(keys = listOf(HARDWARE), vaults = listOf(vaultUsing(HARDWARE.fingerprint))) }
        val w = assertNotNull(wallets.beginAdd())
        phone.nextWords = words(2)
        w.session.generateThisDevice() // saved, and its key may still change in setup
        assertEquals(WalletRemoval.NotErased, wallets.remove(wallets.at(P1), book, "test") {})
        assertEquals(0, phone.place(P1).erases)
        w.session.changeNewKeyPassphrase("pw")
        book.sync()
        assertEquals(1, book.current.vaults.size, "the vault of hardware keys survives")
        assertEquals(0, storage.deletes, "the stored book is never deleted")
    }

    @Test
    fun theBookIsHandedToTheKeyThePhoneHoldsAfterAPassphraseSaveFailed(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1)
        val wallets = phone.unlocked()
        val storage = FakeVaultsStorage()
        val book = book(storage, wallets).apply { sync() }
        book.edit { it.copy(keys = listOf(HARDWARE)) }
        val w = assertNotNull(wallets.beginAdd())
        phone.nextWords = words(2)
        w.session.generateThisDevice()
        phone.place(P2).write = WriteResult.Unavailable(Why.Other)
        w.session.changeNewKeyPassphrase("pw") // the phone keeps the copy without it
        w.session.confirmAddressType()
        endSetup(w.session) // a later wallet has no App Lock read-back
        assertEquals(WalletRemoval.Removed, wallets.remove(wallets.at(P1), book, "test") {})

        val next = book(storage, phone.unlocked()).apply { sync() }
        assertEquals(listOf(HARDWARE), next.current.keys, "the next launch opens wallet 2 by the key the phone holds, and its book")
    }

    @Test
    fun aRemovalWaitsWhileTheBookCannotBeSavedForAKeyThatChangedAndTheBookOutlivesTheNextLaunch(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P2, 2).saved(P3, 3)
        val wallets = phone.unlocked()
        val w = assertNotNull(wallets.beginAdd())
        phone.nextWords = words(1)
        w.session.generateThisDevice()
        val storage = FakeVaultsStorage()
        val book = book(storage, wallets).apply { sync() }
        book.edit { it.copy(keys = listOf(HARDWARE)) }
        assertEquals(check(words(1)), storedOwner(storage), "the book names the wallet at place 1, still in setup")
        storage.failWrite = true
        w.session.changeNewKeyPassphrase("pw")
        book.sync() // the move to the new key is not saved
        assertEquals(WalletRemoval.NotErased, wallets.remove(wallets.at(P2), book, "test") { error("not gone") })
        assertEquals(0, phone.place(P2).erases, "wallet 2 stays while the book cannot be saved")

        storage.failWrite = false
        val next = book(storage, phone.unlocked()).apply { sync() }
        assertEquals(listOf(HARDWARE), next.current.keys, "the next launch keeps the book its wallet saved before the passphrase")
    }

    @Test
    fun aRemovalWaitsForAnEditTheBookCouldNotSaveAndGoesAheadOnceItSaves(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1).saved(P2, 2)
        val wallets = phone.unlocked()
        val storage = FakeVaultsStorage()
        val book = book(storage, wallets).apply { sync() }
        storage.failWrite = true
        book.edit { it.copy(keys = listOf(HARDWARE)) }
        assertEquals(WalletRemoval.NotErased, wallets.remove(wallets.at(P2), book, "test") { error("not gone") })
        assertEquals(0, phone.place(P2).erases, "nothing is erased while the book holds a change the phone does not")

        storage.failWrite = false
        assertEquals(WalletRemoval.Removed, wallets.remove(wallets.at(P2), book, "test") {})
        assertEquals(listOf(HARDWARE), book(storage, phone.unlocked()).apply { sync() }.current.keys, "the edit was saved before the erase")
    }

    @Test
    fun aCopyThatCanNeverOpenIsNotRemovedBecauseItsWordsAreOnlyInMemory(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1).saved(P2, 2)
        val wallets = phone.unlocked()
        val book = book(FakeVaultsStorage(), wallets).apply { sync() }
        phone.place(P2).read = ReadResult.KeyGone
        assertEquals(WalletRemoval.NotErased, wallets.remove(wallets.at(P2), book, "test") { error("not gone") })
        assertEquals(0, phone.place(P2).erases)
        assertEquals(words(2), wallets.at(P2).session.words)
    }

    @Test
    fun theBookIsSavedForEverySavedWalletAndJudgedOnlyWhenAllIsKnown(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1).saved(P2, 2)
        val wallets = phone.launch()
        assertNull(wallets.vaultOwners(), "before the unlock no wallet is saved")
        wallets.unlockEvery("test")
        assertEquals(VaultOwners(listOf(check(words(1)), check(words(2))), everyPlaceOpened = true), wallets.vaultOwners())
    }

    @Test
    fun aWalletHeldOnlyInMemoryMakesTheBooksOwnerUnknown() {
        val phone = ShelfPhone()
        phone.place(P1).write = WriteResult.Unavailable(Why.Other)
        val wallets = phone.launch()
        wallets.at(P1).session.generateThisDevice()
        assertEquals(
            VaultOwners(emptyList(), everyPlaceOpened = false),
            wallets.vaultOwners(),
            "a wallet that could not be saved is no owner, and the book is not judged owner-less by it",
        )
    }

    @Test
    fun aSavedWalletBesideOneThatCouldNotSaveKeepsTheBookFromBeingDeleted(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1)
        val wallets = phone.unlocked()
        val w = wallets.beginAdd()!!
        phone.place(w.place).write = WriteResult.Unavailable(Why.Other)
        w.session.generateThisDevice()
        val owners = wallets.vaultOwners()!!
        assertEquals(listOf(check(words(1))), owners.fingerprints)
        assertFalse(owners.everyPlaceOpened, "a wallet in memory that could not be saved might be the book's owner")
    }

    @Test
    fun theKeyringListsEveryWalletsKeyInPlaceOrderAndCannotDeleteThem(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1).saved(P2, 2)
        val wallets = phone.unlocked()
        val book = book(FakeVaultsStorage(), wallets).apply { sync() }
        val keyring = KeyringStore(book = book, ownKeys = { wallets.ownKeys() })
        book.edit { it.copy(keys = listOf(HARDWARE)) }
        assertEquals(listOf(check(words(1)), check(words(2)), HARDWARE.fingerprint), keyring.keys.map { it.fingerprint })
        val own = keyring.keys.first()
        assertEquals(KeyRemoval.NotErased, keyring.tryDelete(own.id) { true }, "a wallet's own key is removed with the wallet, not on the keyring")
        assertEquals(3, keyring.keys.size)
        assertEquals(KeyRemoval.Removed, keyring.tryDelete(HARDWARE.id) { true }, "a saved key can be deleted")
        assertEquals(listOf(check(words(1)), check(words(2))), keyring.keys.map { it.fingerprint })
    }

    @Test
    fun aSavedKeyThatIsAlsoAWalletsKeyShowsOnce(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1).saved(P2, 2)
        val wallets = phone.unlocked()
        val book = book(FakeVaultsStorage(), wallets).apply { sync() }
        val dup = HARDWARE.copy(fingerprint = check(words(2)))
        book.edit { it.copy(keys = listOf(dup)) }
        val keyring = KeyringStore(book = book, ownKeys = { wallets.ownKeys() })
        assertEquals(listOf(check(words(1)), check(words(2))), keyring.keys.map { it.fingerprint })
    }

    @Test
    fun aWalletMidSetupIsListedOnlyOnceItHoldsARealKey(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1)
        val wallets = phone.unlocked()
        val w = wallets.beginAdd()!!
        assertFalse(w in wallets.listed)
        phone.nextWords = words(5)
        w.session.generateThisDevice()
        assertTrue(w in wallets.listed)
    }

    @Test
    fun aListRefreshReadsEachWalletOnceSkipsARecentOneAndStopsWhenAHostLimits(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1).saved(P2, 2).saved(P3, recordOf(3, addressTypeConfirmed = false))
        val wallets = phone.unlocked()
        wallets.refreshBalances(vaults = emptyList())
        assertEquals(listOf(check(words(1)), check(words(2))), phone.binds, "the unfinished wallet is left alone")
        assertTrue(wallets.at(P1).chain.boundWithin(60))

        phone.binds.clear()
        phone.nowSeconds += 30
        wallets.refreshBalances(vaults = emptyList())
        assertTrue(phone.binds.isEmpty(), "a wallet read in the last minute is not asked again")

        phone.binds.clear()
        phone.nowSeconds += 61
        phone.scanResult = HotScan.CONTINUING
        wallets.refreshBalances(vaults = emptyList())
        assertEquals(listOf(check(words(1))), phone.binds, "a host that limits one wallet would limit the next")
    }

    @Test
    fun aListRefreshReadsVaultsAfterEveryOneKeyWalletOneAtATime(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1).saved(P2, 2)
        val wallets = phone.unlocked()
        val bindsBeforeEachVault = mutableListOf<Int>()
        phone.duringVaultRead = { bindsBeforeEachVault += phone.binds.size }
        wallets.refreshBalances(listOf(vault(1), vault(2)))
        assertEquals(listOf(check(words(1)), check(words(2))), phone.binds)
        assertEquals(listOf(2, 2), bindsBeforeEachVault, "both one-key wallets are read before the first vault")
        assertEquals(listOf(vaultLine(1), vaultLine(2)), phone.vaultReads, "each vault once, in book order, by its own descriptor")
        assertEquals(84_200_000L, wallets.vaultSats(vault(1)))
    }

    @Test
    fun aVaultReadInTheLastMinuteIsNotAskedAgainAndAFailedReadCountsAsRead(): Unit = runBlocking {
        val phone = ShelfPhone()
        val wallets = phone.launch()
        wallets.refreshBalances(listOf(vault(1)))
        phone.nowSeconds += 30
        wallets.refreshBalances(listOf(vault(1)))
        assertEquals(1, phone.vaultReads.size, "a vault read in the last minute is not asked again")

        phone.vaultFails = true
        phone.nowSeconds += 61
        wallets.refreshBalances(listOf(vault(1)))
        assertEquals(2, phone.vaultReads.size)
        assertNull(wallets.vaultSats(vault(1)), "a failed read leaves the figure unknown, never the last one")

        phone.nowSeconds += 30
        wallets.refreshBalances(listOf(vault(1)))
        assertEquals(2, phone.vaultReads.size, "a failed read is fresh for a minute, as a failed bind is")
    }

    @Test
    fun aOneKeyScanThatContinuesLeavesEveryVaultUnread(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1)
        val wallets = phone.unlocked()
        phone.scanResult = HotScan.CONTINUING
        wallets.refreshBalances(listOf(vault(1)))
        assertEquals(listOf(check(words(1))), phone.binds)
        assertTrue(phone.vaultReads.isEmpty(), "a host that limits one wallet would limit the vault next")
        assertNull(wallets.vaultSats(vault(1)))
    }

    @Test
    fun aVaultScanThatContinuesEndsThePassAndItsCardIsADash(): Unit = runBlocking {
        val phone = ShelfPhone()
        val wallets = phone.launch()
        phone.vaultScan = HotScan.CONTINUING
        wallets.refreshBalances(listOf(vault(1), vault(2)))
        assertEquals(listOf(vaultLine(1)), phone.vaultReads, "a host that limits one vault would limit the next")
        assertNull(wallets.vaultSats(vault(1)), "part of a vault never reads as all of it")

        phone.vaultScan = HotScan.UNVERIFIED
        phone.nowSeconds += 61
        wallets.refreshBalances(listOf(vault(1), vault(2)))
        assertEquals(listOf(1, 1, 2).map(::vaultLine), phone.vaultReads, "a host that lied ends no pass")
        assertNull(wallets.vaultSats(vault(1)))
        assertNull(wallets.vaultSats(vault(2)), "a figure a host lied about is a dash")
    }

    @Test
    fun aVaultsFigureFollowsItsAddressNotItsId(): Unit = runBlocking {
        val phone = ShelfPhone()
        val wallets = phone.launch()
        wallets.refreshBalances(listOf(vault(1)))
        assertEquals(84_200_000L, wallets.vaultSats(vault(1).copy(id = "vault_9")), "a renumbered vault keeps its figure")
        assertNull(wallets.vaultSats(vault(1).copy(address = "tb1qother")), "another vault never shows this one's figure")
    }

    @Test
    fun eraseDropsEveryVaultFigureAndALateReadWritesNothingBack(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1)
        val wallets = phone.unlocked()
        wallets.refreshBalances(listOf(vault(1)))
        assertEquals(84_200_000L, wallets.vaultSats(vault(1)))
        assertTrue(wallets.forgetEvery())
        assertNull(wallets.vaultSats(vault(1)), "an erase drops every vault figure")

        var erasedDuringRead: Boolean? = null
        phone.duringVaultRead = { erasedDuringRead = wallets.forgetEvery() }
        wallets.refreshBalances(listOf(vault(1)))
        assertEquals(true, erasedDuringRead, "the erase ran while the read was out")
        assertNull(wallets.vaultSats(vault(1)), "a read that ends after the erase leaves nothing")
    }

    // The independent review's probe: an erase that landed after the read's generation check and before its write left the figure behind.
    @Test
    fun anEraseJustBeforeAReadsWriteLeavesNoFigure(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1)
        val wallets = phone.unlocked()
        var erased: Boolean? = null
        phone.onWalletsNow = { if (erased == null) erased = wallets.forgetEvery() }
        wallets.refreshBalances(listOf(vault(1)))
        assertEquals(true, erased, "the erase ran after the network answered")
        assertNull(wallets.vaultSats(vault(1)), "a read that ends after the erase writes nothing back")
    }

    @Test
    fun twoScreensAtOnceReadOneVaultOnce(): Unit = runBlocking {
        val phone = ShelfPhone()
        val wallets = phone.launch()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        phone.duringVaultRead = { entered.complete(Unit); runBlocking { release.await() } }
        val list = launch(Dispatchers.Default) { wallets.refreshBalances(listOf(vault(1))) }
        entered.await()
        phone.duringVaultRead = {}
        val chooser = launch(Dispatchers.Default) { wallets.refreshBalances(listOf(vault(1))) }
        delay(300)
        release.complete(Unit)
        list.join()
        chooser.join()
        assertEquals(1, phone.vaultReads.size, "the second screen waits for the first read and finds it fresh")
        assertEquals(84_200_000L, wallets.vaultSats(vault(1)))
    }

    @Test
    fun aListPassNeverAsksAVaultsHistory(): Unit = runBlocking {
        val phone = ShelfPhone()
        val wallets = phone.launch()
        wallets.refreshBalances(listOf(vault(1), vault(2)))
        assertEquals(2, phone.vaultReads.size)
        assertTrue(phone.historyReads.isEmpty(), "history would multiply page requests across every vault a list shows")
        assertNull(wallets.vaultTxs(vault(1)))
    }

    @Test
    fun aDetailReadAsksTheHistoryOnlyAfterABalanceThatReachedTheEndOfBothChains(): Unit = runBlocking {
        val phone = ShelfPhone()
        val wallets = phone.launch()
        for (scan in listOf(HotScan.CONTINUING, HotScan.UNVERIFIED)) {
            phone.vaultScan = scan
            phone.nowSeconds += 61
            wallets.readVaultDetail(vault(1))
            assertTrue(phone.historyReads.isEmpty(), "$scan asks no history")
            assertNull(wallets.vaultTxs(vault(1)), "$scan")
        }
        phone.vaultFails = true
        phone.nowSeconds += 61
        wallets.readVaultDetail(vault(1))
        assertTrue(phone.historyReads.isEmpty(), "a failed balance asks no history")

        phone.vaultFails = false
        phone.vaultScan = HotScan.COMPLETE
        phone.nowSeconds += 61
        wallets.readVaultDetail(vault(1))
        assertEquals(listOf(vaultLine(1)), phone.historyReads, "by its own descriptor")
        assertEquals(phone.vaultTxsOnChain, wallets.vaultTxs(vault(1)))
        assertEquals(84_200_000L, wallets.vaultSats(vault(1)))
    }

    @Test
    fun aDetailReadInTheLastMinuteIsNotAskedAgainAndAFailedHistoryCountsAsRead(): Unit = runBlocking {
        val phone = ShelfPhone()
        val wallets = phone.launch()
        phone.historyFails = true
        wallets.readVaultDetail(vault(1))
        assertNull(wallets.vaultTxs(vault(1)), "a failed history is unknown, never empty")
        assertEquals(84_200_000L, wallets.vaultSats(vault(1)), "and costs the balance nothing")
        phone.historyFails = false
        phone.nowSeconds += 30
        wallets.readVaultDetail(vault(1))
        assertEquals(1 to 1, phone.vaultReads.size to phone.historyReads.size, "a failed history is fresh for a minute")
        phone.nowSeconds += 31
        wallets.readVaultDetail(vault(1))
        assertEquals(2 to 2, phone.vaultReads.size to phone.historyReads.size)
        assertEquals(phone.vaultTxsOnChain, wallets.vaultTxs(vault(1)))
    }

    @Test
    fun aDetailAfterACompleteListReadAsksTheHistoryOnceAndAfterAnIncompleteOneAsksNothing(): Unit = runBlocking {
        val phone = ShelfPhone()
        val wallets = phone.launch()
        wallets.refreshBalances(listOf(vault(1)))
        phone.nowSeconds += 20
        wallets.readVaultDetail(vault(1))
        assertEquals(2 to 1, phone.vaultReads.size to phone.historyReads.size, "the balance again, whose sync the history shares, then the history")
        wallets.readVaultDetail(vault(1))
        assertEquals(2 to 1, phone.vaultReads.size to phone.historyReads.size, "then nothing for the rest of the minute")

        phone.vaultScan = HotScan.CONTINUING
        wallets.refreshBalances(listOf(vault(2)))
        phone.nowSeconds += 20
        wallets.readVaultDetail(vault(2))
        assertEquals(3 to 1, phone.vaultReads.size to phone.historyReads.size, "a host that limited the list's read is left alone for the minute")
    }

    @Test
    fun aBalanceAndTheRowsBesideItAlwaysComeFromOneRead(): Unit = runBlocking {
        val phone = ShelfPhone()
        val wallets = phone.launch()
        wallets.readVaultDetail(vault(1))
        assertNotNull(wallets.vaultTxs(vault(1)), "the detail's own rows")
        phone.nowSeconds += 61
        phone.vaultSatsOnChain = 90_000_000uL
        wallets.refreshBalances(listOf(vault(1)))
        assertEquals(90_000_000L, wallets.vaultSats(vault(1)))
        assertNull(wallets.vaultTxs(vault(1)), "the older rows go with the older balance")
    }

    @Test
    fun aVaultsRowsFollowItsAddressNotItsId(): Unit = runBlocking {
        val phone = ShelfPhone()
        val wallets = phone.launch()
        wallets.readVaultDetail(vault(1))
        assertEquals(phone.vaultTxsOnChain, wallets.vaultTxs(vault(1).copy(id = "vault_9")), "a renumbered vault keeps its rows")
        assertNull(wallets.vaultTxs(vault(1).copy(address = "tb1qother")), "another vault never shows this one's rows")
    }

    @Test
    fun eraseDropsEveryVaultsRowsAndAHistoryThatEndsAfterItWritesNothingBack(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1)
        val wallets = phone.unlocked()
        wallets.readVaultDetail(vault(1))
        assertNotNull(wallets.vaultTxs(vault(1)), "the rows before the erase")
        assertTrue(wallets.forgetEvery())
        assertNull(wallets.vaultTxs(vault(1)), "an erase drops the rows with the figure")

        var erased: Boolean? = null
        phone.duringHistoryRead = { erased = wallets.forgetEvery() }
        wallets.readVaultDetail(vault(1))
        assertEquals(true, erased, "the erase ran while the history was out")
        assertNull(wallets.vaultSats(vault(1)))
        assertNull(wallets.vaultTxs(vault(1)), "a history that ends after the erase leaves nothing")
    }

    @Test
    fun aDetailReadWaitsForAListReadOfTheSameVault(): Unit = runBlocking {
        val phone = ShelfPhone()
        val wallets = phone.launch()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var overlapped = false
        var out = 0
        phone.duringVaultRead = {
            if (++out > 1) overlapped = true
            entered.complete(Unit)
            runBlocking { release.await() }
            out--
        }
        val list = launch(Dispatchers.Default) { wallets.refreshBalances(listOf(vault(1))) }
        entered.await()
        val detail = launch(Dispatchers.Default) { wallets.readVaultDetail(vault(1)) }
        delay(300)
        assertTrue(phone.historyReads.isEmpty(), "the detail waits while the list's read is out")
        release.complete(Unit)
        list.join()
        detail.join()
        assertFalse(overlapped, "one read at a time")
        assertEquals(1, phone.historyReads.size, "the detail's history, after the list's read")
    }

    @Test
    fun theWalletInUseIsRememberedOnlyWhenItChanges() {
        val phone = ShelfPhone()
        val wallets = phone.launch()
        wallets.noteUsed(P2)
        wallets.noteUsed(P2)
        assertEquals(1, phone.last.writes, "writes only on a change")
        assertEquals("2", phone.last.text)
        wallets.noteUsed(P3)
        assertEquals("3", phone.last.text)
    }

    @Test
    fun aLaterProcessRemembersTheLastWallet(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1).saved(P2, 2)
        val first = phone.unlocked()
        first.noteUsed(P2)
        val every = assertIs<Every.Open>(phone.launch().unlockEvery("test"))
        assertSame(P2, every.resume.place)
    }

    @Test
    fun aFirstRunPhoneStartsWithOneEmptyWalletAtPlaceOne() {
        val wallets = ShelfPhone().launch()
        assertEquals(listOf(P1), wallets.all.map { it.place })
        assertEquals(emptyList(), wallets.listed)
        assertNull(wallets.addRefusal(), "the empty first wallet can always be filled")
        assertSame(wallets.at(P1), wallets.beginAdd(), "the first add fills the empty entry")
    }

    @Test
    fun importingAPhraseAddsOnlyTheKeyEvenWhenAHardwareWalletSharesItsFingerprint(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1)
        phone.derive = { w, p -> if (w == PUBLIC_WORDS_12 && p.isEmpty()) PUBLIC_FINGERPRINT else check(w, p) }
        phone.bookHardware = listOf(PUBLIC_JADE_WALLET)
        val wallets = phone.unlocked()
        val w = assertNotNull(wallets.beginAdd())

        w.session.restoreFromWords(PUBLIC_WORDS_12)
        assertNull(w.session.lastError, "importing adds a key to the Keyring, never a wallet")
        assertEquals(SaveState.Saved, w.session.saved)
        assertTrue(w.session.addressTypeConfirmed)
        assertEquals(PUBLIC_JADE_WALLET.name, w.session.takenBy(AddressType.NATIVE_SEGWIT))
        assertEquals("มือถือ 2", w.session.ownKey()?.label)
    }

    @Test
    fun removeKeyDeletesOnlyThePhoneKeyHandsOverTheBookAndSurvivesAsTheLastPhoneKey(): Unit = runBlocking {
        val storage = FakeVaultsStorage()
        val phone = ShelfPhone().saved(P1, 1).saved(P2, 2)
        phone.probeBook = storage::probe
        val wallets = phone.unlocked()
        val book = book(storage, wallets).apply { sync() }
        val vault = vaultUsing(check(words(1)))
        val sig = SingleSigRecord(
            "sig_1", "กระเป๋าใช้จ่าย", AddressType.NATIVE_SEGWIT,
            check(words(1)), PUBLIC_ACCOUNTS.getValue(AddressType.NATIVE_SEGWIT).xpub,
            PUBLIC_ACCOUNTS.getValue(AddressType.NATIVE_SEGWIT).receive0, network = KeyNetwork.TEST,
        )
        book.edit { it.copy(keys = listOf(HARDWARE), vaults = listOf(vault), singleSigs = listOf(sig), appLock = true) }
        assertEquals(check(words(1)), storedOwner(storage))

        // Refused owner check removes nothing.
        assertEquals(KeyRemoval.Refused, wallets.removeKey(wallets.at(P1), book, ownerCheck = { false }))
        assertEquals(listOf(P1, P2), wallets.listed.map { it.place })
        assertEquals(0, phone.place(P1).erases)

        // Removing key 1 (even though a vault and single-sig wallet reference it) hands over to key 2 and keeps wallets intact.
        var nextAfterFirst: OpenWallet? = null
        assertEquals(
            KeyRemoval.Removed,
            wallets.removeKey(wallets.at(P1), book, ownerCheck = { true }) { nextAfterFirst = it },
        )
        assertEquals(check(words(2)), storedOwner(storage), "book handed over to next saved phone key")
        assertEquals(1, phone.place(P1).erases)
        assertEquals(0, phone.place(P2).erases)
        assertSame(P2, nextAfterFirst?.place)
        assertEquals(listOf(P2), wallets.listed.map { it.place })
        assertEquals(listOf(vault), book.current.vaults)
        assertEquals(listOf(sig), book.current.singleSigs)

        // Removing the LAST phone key hands over to DEVICE_BOOK_OWNER, keeps Wallets.all non-empty, and keeps Marker.Kept.
        var nextAfterLast: OpenWallet? = null
        assertEquals(
            KeyRemoval.Removed,
            wallets.removeKey(wallets.at(P2), book, ownerCheck = { true }) { nextAfterLast = it },
        )
        assertEquals(DEVICE_BOOK_OWNER, storedOwner(storage), "last phone key hands over book to DEVICE_BOOK_OWNER")
        assertEquals(1, phone.place(P2).erases)
        assertEquals(emptyList(), wallets.listed, "no phone keys remain")
        assertEquals(listOf(P1), wallets.all.map { it.place }, "Wallets.all stays non-empty with Place.FIRST placeholder")
        assertSame(P1, nextAfterLast?.place)
        assertFalse(wallets.at(P1).session.appLockEnabled, "the placeholder carries no App Lock flag")
        assertEquals(true, book.current.appLock, "App Lock stays in the book, which outlives the key")
        assertEquals(Marker.Kept, phone.shelf.marker, "Marker.Kept preserved for surviving VaultBook")
        assertEquals(listOf(vault), book.current.vaults)
        assertEquals(listOf(sig), book.current.singleSigs)
        assertEquals(listOf(HARDWARE), book.current.keys)
    }

    @Test
    fun removeKeyRefusesUnsavedKeyFailedHandOverAndFailedErase(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1)
        val wallets = phone.unlocked()
        val storage = FakeVaultsStorage()
        val book = book(storage, wallets).apply { sync() }
        book.edit { it.copy(keys = listOf(HARDWARE)) }

        val unsaved = assertNotNull(wallets.beginAdd())
        phone.place(unsaved.place).write = WriteResult.Unavailable(Why.Other)
        phone.nextWords = words(2)
        unsaved.session.generateThisDevice()
        assertEquals(KeyRemoval.NotErased, wallets.removeKey(unsaved, book, ownerCheck = { true }))
        assertEquals(0, phone.place(unsaved.place).erases)

        storage.failWrite = true
        assertEquals(KeyRemoval.NotErased, wallets.removeKey(wallets.at(P1), book, ownerCheck = { true }))
        assertEquals(0, phone.place(P1).erases)
        storage.failWrite = false

        phone.place(P1).erase = failedErase(Why.Other)
        assertEquals(KeyRemoval.NotErased, wallets.removeKey(wallets.at(P1), book, ownerCheck = { true }))
        assertTrue(wallets.at(P1) in wallets.listed)
    }

    // BUG #1 PROOF: syncing SavedVaults before unlockEvery() on a shelf with saved phone keys must NOT delete the stored VaultBook.
    @Test
    fun syncingVaultBookBeforeUnlockDoesNotDeletePhoneKeyOwnedBook(): Unit = runBlocking {
        val storage = FakeVaultsStorage()
        val phone = ShelfPhone().saved(P1, 1)
        val unlocked = phone.unlocked()
        val firstBook = book(storage, unlocked).apply { sync() }
        firstBook.edit { it.copy(keys = listOf(HARDWARE)) }
        assertEquals(check(words(1)), storedOwner(storage))
        val savedText = storage.text

        // New process launch before unlockEvery() runs:
        val lockedWallets = phone.launch()
        val lockedBook = book(storage, lockedWallets)
        lockedBook.sync()
        assertEquals(0, storage.deletes, "syncing before unlock must never wipe a phone-key-owned VaultBook")
        assertEquals(savedText, storage.text, "stored VaultBook must remain intact until unlock")
    }

    // BUG #2 PROOF: removeKey after a failed passphrase Replace must hand over using vaultsOwner() (the key the book actually names),
    // not the unsaved session.fingerprint, or the surviving VaultBook is wiped on the next cold start.
    @Test
    fun removeKeyAfterFailedPassphraseReplaceHandsOverPhoneHeldOwnerSoBookSurvivesRestart(): Unit = runBlocking {
        val storage = FakeVaultsStorage()
        val phone = ShelfPhone()
        phone.probeBook = storage::probe
        phone.nextWords = words(1)
        val wallets = phone.launch()
        val w = wallets.at(P1)
        w.session.generateThisDevice()
        val originalFp = w.session.fingerprint
        val book = book(storage, wallets).apply { sync() }
        book.edit { it.copy(keys = listOf(HARDWARE)) }
        assertEquals(originalFp, storedOwner(storage), "book is saved under the original phone key fingerprint")

        // Passphrase change updates w.session.fingerprint in memory, but secure-store Replace fails so disk still holds originalFp.
        phone.place(P1).write = WriteResult.Unavailable(Why.Other)
        w.session.changeNewKeyPassphrase("secret")
        assertTrue(w.session.lastSaveFailed)
        assertEquals(originalFp, w.session.vaultsOwner())
        assertTrue(w.session.fingerprint != originalFp)

        assertEquals(KeyRemoval.Removed, wallets.removeKey(w, book, ownerCheck = { true }))
        assertEquals(DEVICE_BOOK_OWNER, storedOwner(storage), "book must be handed over to DEVICE_BOOK_OWNER before erasing the key")

        // Next cold start with 0 phone keys must keep the surviving VaultBook, never delete it as foreign-owned.
        val restarted = phone.launch()
        assertIs<Every.Open>(restarted.unlockEvery("test"))
        val reloaded = book(storage, restarted).apply { sync() }
        assertEquals(0, storage.deletes, "surviving VaultBook must not be wiped on restart")
        assertEquals(listOf(HARDWARE), reloaded.current.keys)
    }

    @Test
    fun unavailableBookProbeWithEmptyShelfNeverWipesOrTreatsBookAsMissing(): Unit = runBlocking {
        val storage = FakeVaultsStorage()
        SavedVaults(storage, KeyNetwork.TEST, owners = { VaultOwners(emptyList(), everyPlaceOpened = true) })
            .apply { sync(); edit { it.copy(keys = listOf(HARDWARE)) } }
        storage.unreadable = true
        assertEquals(VaultsProbe.Unavailable(Why.TryLater), storage.probe(), "unreadable storage reports Unavailable(TryLater)")

        val shelf = FakeShelf(marker = Marker.Absent)
        var booksForgotten = 0
        val wallets = Wallets(
            shelf,
            forgetBook = { booksForgotten++ },
            forgetScans = {},
            probeBook = storage::probe,
        )

        val start = wallets.start()
        assertEquals(Why.TryLater, assertIs<StoreProbe.Unavailable>(start.probe, "start probe").why)
        assertNull(start.notice, "no wipe or vanish notice on transient error")
        assertEquals(0, booksForgotten, "start must not call forgetBook on unavailable book probe")
        assertEquals(Marker.Absent, shelf.marker, "start must not touch marker on doubt")
        assertNull(wallets.vaultOwners(), "vaultOwners stays null while locked")

        val unlock = assertIs<Every.Refused>(wallets.unlockEvery("test"), "unlockEvery must refuse, not Broken(Missing)")
        assertEquals(Why.TryLater, assertIs<UnlockResult.Unavailable>(unlock.result).why)
        assertEquals(Marker.Absent, shelf.marker, "refused unlock must not mark Kept")

        val afterRead = assertIs<Every.Refused>(wallets.afterEveryRead(emptyList(), emptyMap()), "afterEveryRead must refuse, not Broken(Missing)")
        assertEquals(Why.TryLater, assertIs<UnlockResult.Unavailable>(afterRead.result).why)

        val prove = assertIs<Every.Refused>(wallets.proveOwner("test"), "proveOwner must refuse rather than fall through to unauthenticated forget")
        assertEquals(Why.TryLater, assertIs<UnlockResult.Unavailable>(prove.result).why)
        assertEquals(0, booksForgotten)
    }

    @Test
    fun aKeyAddedOnAPhoneWithOnlyABookNeverCarriesAppLockAndTheBookKeepsIt(): Unit = runBlocking {
        for (locked in listOf(true, false)) {
            val storage = FakeVaultsStorage()
            SavedVaults(storage, KeyNetwork.TEST, owners = { VaultOwners(emptyList(), everyPlaceOpened = true) })
                .apply { sync(); edit { it.copy(keys = listOf(HARDWARE), appLock = if (locked) true else null) } }
            val phone = ShelfPhone()
            phone.probeBook = storage::probe
            assertNotNull(phone.unlocked().beginAdd()).session.generateThisDevice()
            val later = phone.unlocked()
            assertFalse(later.listed.single().session.appLockEnabled, "App Lock lives in the book: the new key's record never carries it, locked=$locked")
            assertEquals(if (locked) true else null, book(storage, later).apply { sync() }.current.appLock, "the book still holds App Lock as it was, locked=$locked")
        }
    }

    @Test
    fun deletingTheOneKeyThatCarriesAppLockNeverTurnsItOff(): Unit = runBlocking {
        fun locked(book: SavedVaults, wallets: Wallets) = wallets.appLockInForce(book)
        for (bookSaves in listOf(true, false)) {
            val storage = FakeVaultsStorage()
            val phone = ShelfPhone().saved(P1, 1).saved(P2, testRecord(words = words(2), fingerprint = check(words(2)), appLockEnabled = true))
            phone.probeBook = storage::probe
            val wallets = phone.unlocked()
            val book = book(storage, wallets).apply { sync(); edit { it.copy(keys = listOf(HARDWARE)) } }
            assertTrue(locked(book, wallets))

            storage.failWrite = !bookSaves
            val removal = wallets.removeKey(wallets.at(P2), book, ownerCheck = { true })
            storage.failWrite = false
            if (bookSaves) assertEquals(KeyRemoval.Removed, removal)
            val later = phone.unlocked()
            assertTrue(locked(book(storage, later).apply { sync() }, later), "App Lock after $removal and a restart, book saves: $bookSaves")
        }
    }

    @Test
    fun aKeyHeldOnlyInMemoryOnAPhoneWithNoOtherKeyLeavesTheBookAsItWas(): Unit = runBlocking {
        val cases = listOf<Pair<String, (ShelfPhone, OpenWallet) -> Unit>>(
            "an import waiting for its fingerprint check" to { _, w ->
                w.session.restoreFromWords(words(1), "secret", accepted = false)
                assertEquals(SaveState.Staged, w.session.saved)
            },
            "a new key the phone could not save" to { phone, w ->
                phone.place(w.place).write = WriteResult.Unavailable(Why.Other)
                w.session.generateThisDevice()
                assertEquals(SaveState.NotSaved, w.session.saved)
            },
        )
        for ((case, hold) in cases) {
            val storage = FakeVaultsStorage()
            SavedVaults(storage, KeyNetwork.TEST, owners = { VaultOwners(emptyList(), everyPlaceOpened = true) })
                .apply { sync(); edit { it.copy(vaults = listOf(vaultUsing(check(words(9)))), appLock = true) } }
            val phone = ShelfPhone()
            phone.probeBook = storage::probe
            val wallets = phone.unlocked()
            val book = book(storage, wallets).apply { sync() }
            storage.failWrite = true
            book.edit { it.copy(keys = listOf(HARDWARE)) } // not saved yet, so only this run knows it
            storage.failWrite = false
            val shown = book.current

            hold(phone, assertNotNull(wallets.beginAdd()))
            book.sync()
            assertEquals(shown, book.current, "$case: the wallets, the unsaved key and App Lock stay")
            assertEquals(0, storage.deletes, case)

            val later = phone.unlocked()
            assertEquals(shown, book(storage, later).apply { sync() }.current, "$case: after a restart")
        }
    }

    @Test
    fun aBookTheStoreGivesOutOncePerOwnerCheckOutlivesAStagedImport(): Unit = runBlocking {
        val storage = OneReadStorage()
        val phone = ShelfPhone()
        phone.probeBook = storage::probe
        phone.bookOwnerCheck = {
            storage.passed = true
            null
        }
        val owners = VaultOwners(emptyList(), everyPlaceOpened = true)
        storage.passed = true
        SavedVaults(storage, KeyNetwork.TEST, owners = { owners }).apply { sync(); edit { it.copy(keys = listOf(HARDWARE), appLock = true) } }
        val stored = storage.text

        val wallets = phone.unlocked()
        val book = SavedVaults(storage, KeyNetwork.TEST, owners = { wallets.vaultOwners() }).apply { sync() }
        val shown = book.current
        assertEquals(listOf(HARDWARE), shown.keys)
        val staged = assertNotNull(wallets.beginAdd())
        staged.session.restoreFromWords(words(1), "secret", accepted = false)
        book.sync()
        staged.session.clear() // the fingerprint did not match, so the user went back
        book.sync()
        assertEquals(shown, book.current, "the wallets after the import was given up")
        assertEquals(BookSaving.Ready, book.saving, "and the book can still be changed and saved")
        assertEquals(stored, storage.text)
    }

    @Test
    fun deletingTheOnlyOpenedKeyBesideAPlaceThatMayOpenLaterKeepsTheBook(): Unit = runBlocking {
        val storage = FakeVaultsStorage()
        val phone = ShelfPhone().saved(P1, 1).saved(P2, 2)
        phone.probeBook = storage::probe
        phone.place(P1).read = ReadResult.Unavailable(Why.TryLater)
        val wallets = phone.unlocked()
        val book = book(storage, wallets).apply { sync(); edit { it.copy(keys = listOf(HARDWARE), appLock = true) } }
        val shown = book.current

        assertEquals(KeyRemoval.Removed, wallets.removeKey(wallets.at(P2), book, ownerCheck = { true }))
        book.sync()
        assertEquals(shown, book.current, "in the run that deleted the key")

        phone.place(P1).read = null
        val later = phone.unlocked()
        assertEquals(listOf(P1), later.listed.map { it.place })
        assertEquals(shown, book(storage, later).apply { sync() }.current, "once the other place opened")
        assertEquals(0, storage.deletes)
    }

    @Test
    fun deletingTheOnlyOpenedKeyLeavesTheUnreadPlaceToItsOwnKey(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1).saved(P2, 2)
        phone.place(P1).read = ReadResult.Cancelled
        val wallets = phone.unlocked()
        val book = book(FakeVaultsStorage(), wallets).apply { sync() }
        assertEquals(setOf(P1), wallets.unopened.keys)
        assertEquals(KeyRemoval.Removed, wallets.removeKey(wallets.at(P2), book, ownerCheck = { true }))
        assertFalse(wallets.all.any { it.place in wallets.unopened }, "the next key would be sent to a place that holds one: ${wallets.all.map { it.place }}")

        phone.place(P1).read = null
        val later = phone.unlocked()
        val added = assertNotNull(later.beginAdd())
        added.session.generateThisDevice()
        assertEquals(SaveState.Saved, added.session.saved, "${added.session.lastError}")
        assertEquals(listOf(check(words(1)), check(words(50))), phone.unlocked().listed.map { it.session.fingerprint })
    }

    @Test
    fun theLastKeyThatOpensCanBeDeletedWhileEveryOtherPlaceIsBrokenAndTheNextStartOpensTheWalletList(): Unit = runBlocking {
        val storage = FakeVaultsStorage()
        val phone = ShelfPhone().saved(P1, 1).saved(P2, 2).saved(P3, 3)
        phone.probeBook = storage::probe
        phone.place(P1).read = ReadResult.Unreadable
        val wallets = phone.unlocked()
        val book = book(storage, wallets).apply { sync(); edit { it.copy(keys = listOf(HARDWARE), vaults = listOf(vaultUsing("aaaa0000"))) } }
        val shown = book.current
        assertEquals(KeyRemoval.Removed, wallets.removeKey(wallets.at(P2), book, ownerCheck = { true }), "another key still opens the app")

        var asked = 0
        assertEquals(KeyRemoval.Removed, wallets.removeKey(wallets.at(P3), book, ownerCheck = { asked++; true }), "the last key that opens, beside a place that never will")
        assertEquals(1, asked, "the delete asks for the owner once, as any delete does")
        assertEquals(emptyList(), wallets.listed.map { it.place }, "the key is gone")
        assertEquals(1, phone.place(P3).erases)
        assertEquals(0, phone.place(P1).erases, "the broken place is left to be dealt with by itself")
        book.sync()
        assertEquals(shown, book.current, "the book stays in this run")

        repeat(2) {
            val later = phone.launch()
            val gate = WalletGateState(later)
            if (gate.boot == Boot.Locked) gate.unlock("test")
            assertEquals(MovieRoute.VaultList, assertIs<Boot.Open>(gate.boot, "the next cold start ${it + 1} must not be a recovery screen: ${gate.boot}").route)
            assertEquals(shown, book(storage, later).apply { sync() }.current, "the book on start ${it + 1}")
        }
        assertEquals(0, storage.deletes, "no book was deleted")
    }

    @Test
    fun theLastKeyThatOpensCanBeDeletedBesideSlotsBrokenInEveryWayAndTheBookSurvivesAColdStart(): Unit = runBlocking {
        for ((case, bad) in listOf("damaged" to Bad.Corrupt, "key gone" to Bad.KeyGone, "written by a newer app" to Bad.Newer)) {
            val storage = FakeVaultsStorage()
            val phone = ShelfPhone().saved(P1, 1).saved(P2, 2)
            phone.probeBook = storage::probe
            val shown = phone.seededBook(storage)
            phone.breakSlot(P2, bad)
            val wallets = phone.unlocked()
            val book = book(storage, wallets).apply { sync() }
            var asked = 0
            assertEquals(KeyRemoval.Removed, wallets.removeKey(wallets.at(P1), book, ownerCheck = { asked++; true }), case)
            assertEquals(1, asked, case)

            repeat(2) {
                val later = phone.launch()
                val gate = WalletGateState(later)
                if (gate.boot == Boot.Locked) gate.unlock("test")
                assertEquals(MovieRoute.VaultList, assertIs<Boot.Open>(gate.boot, "$case, cold start ${it + 1}: ${gate.boot}").route, case)
                assertEquals(shown, book(storage, later).apply { sync() }.current, "$case, the book on cold start ${it + 1}")
                assertEquals(setOf(P2), later.unopened.keys, case)
            }
            assertEquals(0, storage.deletes, case)
            assertEquals(0, phone.place(P2).erases, "$case: the broken place is not touched by the delete")
        }
    }

    @Test
    fun theLastKeyThatOpensGoesWhenAPlaceBesideItMayOpenAtALaterLaunch(): Unit = runBlocking {
        val broken = listOf<Pair<String, ReadResult>>("cancelled" to ReadResult.Cancelled, "unavailable for now" to ReadResult.Unavailable(Why.TryLater))
        for ((case, read) in broken) {
            val storage = FakeVaultsStorage()
            val phone = ShelfPhone().saved(P1, 1).saved(P2, 2)
            phone.probeBook = storage::probe
            phone.place(P1).read = read
            val wallets = phone.unlocked()
            val book = book(storage, wallets).apply { sync(); edit { it.copy(keys = listOf(HARDWARE)) } }
            var asked = 0
            assertEquals(KeyRemoval.Removed, wallets.removeKey(wallets.at(P2), book, ownerCheck = { asked++; true }), case)
            assertEquals(1, asked, case)
        }
    }

    @Test
    fun theLastKeyOfAPhoneWithNoUnopenedPlaceGoes(): Unit = runBlocking {
        val storage = FakeVaultsStorage()
        val phone = ShelfPhone().saved(P1, 1)
        phone.probeBook = storage::probe
        val wallets = phone.unlocked()
        val book = book(storage, wallets).apply { sync(); edit { it.copy(keys = listOf(HARDWARE)) } }
        val shown = book.current
        assertEquals(KeyRemoval.Removed, wallets.removeKey(wallets.at(P1), book, ownerCheck = { true }))
        book.sync()
        assertEquals(shown, book.current, "the book outlives its last key")
        assertEquals(emptyList(), phone.unlocked().listed)
    }

    @Test
    fun theLastSavedKeyCanBeDeletedBesideAKeyHeldOnlyInMemoryAndABrokenPlaceAndTheBookSurvives(): Unit = runBlocking {
        val storage = FakeVaultsStorage()
        val phone = ShelfPhone().saved(P1, 1).saved(P2, 2)
        phone.probeBook = storage::probe
        phone.place(P1).read = ReadResult.Unreadable
        val wallets = phone.unlocked()
        val book = book(storage, wallets).apply { sync(); edit { it.copy(keys = listOf(HARDWARE)) } }
        val shown = book.current
        val added = assertNotNull(wallets.beginAdd())
        phone.place(added.place).write = WriteResult.Unavailable(Why.Other)
        added.session.generateThisDevice()
        assertEquals(SaveState.NotSaved, added.session.saved)

        var asked = 0
        assertEquals(KeyRemoval.Removed, wallets.removeKey(wallets.at(P2), book, ownerCheck = { asked++; true }))
        assertEquals(1, asked)
        assertEquals(shown, book.current)
        assertEquals(0, storage.deletes)
        val later = phone.launch()
        val gate = WalletGateState(later)
        if (gate.boot == Boot.Locked) gate.unlock("test")
        assertIs<Boot.Open>(gate.boot, "after a restart: ${gate.boot}")
        assertEquals(shown, book(storage, later).apply { sync() }.current, "the book after a restart")
    }

    /** How a slot is broken, and the [Cause] the unlock gives it. */
    private enum class Bad(val cause: Cause) { Corrupt(Cause.Corrupt), KeyGone(Cause.KeyGone), Newer(Cause.NewerVersion) }

    /** Breaks [place] the way a phone does: its copy no longer reads. */
    private fun ShelfPhone.breakSlot(place: Place, bad: Bad) {
        place(place).read = when (bad) {
            Bad.Corrupt -> ReadResult.Unreadable
            Bad.KeyGone -> ReadResult.KeyGone
            Bad.Newer -> ReadResult.Bytes(v1Bytes(version = 2), ANY_VERSION)
        }
    }

    /**
     * A book of wallets as the phone saved it while its first key still opened: a several-key wallet, a one-key wallet, a key and App Lock,
     * owned by that key. Returns what the book holds.
     */
    private suspend fun ShelfPhone.seededBook(storage: FakeVaultsStorage): VaultBook {
        val wallets = unlocked()
        val account = PUBLIC_ACCOUNTS.getValue(AddressType.NATIVE_SEGWIT)
        val sig = SingleSigRecord("sig_1", "กระเป๋าใช้จ่าย", AddressType.NATIVE_SEGWIT, check(words(1)), account.xpub, account.receive0, network = KeyNetwork.TEST)
        val book = book(storage, wallets).apply {
            sync()
            edit { it.copy(keys = listOf(HARDWARE), vaults = listOf(vaultUsing(check(words(1)))), singleSigs = listOf(sig), lastSingleSigNumber = 1, appLock = true) }
        }
        assertEquals(check(words(1)), storedOwner(storage), "the book is owned by the first key")
        return book.current
    }

    /** A 2-of-3 over [keys] as Create saves it, each key's id kept at its place. */
    private fun multisigOver(keys: List<SavedKey>) = CreatedVault(
        "vault_m", "Wallet คู่", 2, keys.size, CustodyPolicy.PersonalCustody, "tb1qm",
        walletBsms(walletDescriptor(2, keys), keys, "tb1qm"), keys.map { it.fingerprint }, keyIds = keys.map { it.id },
    )

    @Test
    fun deletingKeysByTheRealPathsMovesTheCardFromNothingToSomeToNoKey(): Unit = runBlocking {
        val storage = FakeVaultsStorage()
        val phone = ShelfPhone().saved(P1, 1).saved(P2, 2)
        phone.probeBook = storage::probe
        val wallets = phone.unlocked()
        val book = book(storage, wallets).apply { sync() }
        val keyring = KeyringStore(book = book, ownKeys = { wallets.ownKeys() })
        book.edit { it.copy(keys = listOf(HARDWARE)) }
        val vault = multisigOver(keyring.keys)
        book.edit { it.copy(vaults = listOf(vault)) }
        fun badge() = vaultKeyBadge(vault, wallets.wholeKeyring(book))
        fun lines() = vaultKeyRows(vault, keyring.keys, wallets.wholeKeyring(book)).map { it.line.substringBefore(" · ") }

        assertNull(badge(), "every key is here")
        assertEquals(emptySet(), deletedKeys(vault, wallets.wholeKeyring(book)))

        assertEquals(KeyRemoval.Removed, wallets.removeKey(wallets.at(P1), book, ownerCheck = { true }))
        assertEquals("ไม่มีบางกุญแจ", badge(), "a phone key went, the other and the Jade are here")
        assertEquals(setOf(0), deletedKeys(vault, wallets.wholeKeyring(book)))
        assertEquals("ไม่มีกุญแจในเครื่อง", lines()[0])
        assertEquals(KeyRemoval.Removed, wallets.removeKey(wallets.at(P2), book, ownerCheck = { true }))
        assertEquals("ไม่มีบางกุญแจ", badge(), "the Jade is still in the keyring")

        assertEquals(KeyRemoval.Removed, keyring.tryDelete(HARDWARE.id) { true })
        assertEquals("ไม่มีกุญแจ", badge(), "no key of the wallet is left")
        assertEquals(List(3) { "ไม่มีกุญแจในเครื่อง" }, lines())
        assertEquals(listOf(vault), book.current.vaults, "the wallet itself stays")
    }

    @Test
    fun aDeletedDeviceKeyComesBackWhenItIsImportedAgainUnderTheSameOrANewId(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1).saved(P2, 2)
        val wallets = phone.unlocked()
        val book = book(FakeVaultsStorage(), wallets).apply { sync() }
        val keyring = KeyringStore(book = book, ownKeys = { wallets.ownKeys() })
        book.edit { it.copy(keys = listOf(HARDWARE)) }
        val vault = multisigOver(keyring.keys)
        fun badge() = vaultKeyBadge(vault, wallets.wholeKeyring(book))

        assertEquals(KeyRemoval.Removed, keyring.tryDelete(HARDWARE.id) { true })
        assertEquals("ไม่มีบางกุญแจ", badge())
        assertEquals("ไม่มีกุญแจในเครื่อง · aaaa 0000", vaultKeyRows(vault, keyring.keys, wallets.wholeKeyring(book))[2].line)

        book.edit { it.copy(keys = it.keys + HARDWARE) }
        assertNull(badge(), "the same key back")
        assertEquals("Jade · aaaa 0000", vaultKeyRows(vault, keyring.keys, wallets.wholeKeyring(book))[2].line)

        assertEquals(KeyRemoval.Removed, keyring.tryDelete(HARDWARE.id) { true })
        assertEquals("ไม่มีบางกุญแจ", badge())
        book.edit { it.copy(keys = it.keys + HARDWARE.copy(id = "key_9_aaaa0000")) }
        assertNull(badge(), "the same device key under a new id")
    }

    @Test
    fun aPhoneKeyHiddenFromTheKeyringBySavedKeyWithItsFingerprintIsNotCalledDeleted(): Unit = runBlocking {
        val phone = ShelfPhone().saved(P1, 1).saved(P2, 2)
        val wallets = phone.unlocked()
        val book = book(FakeVaultsStorage(), wallets).apply { sync() }
        val keyring = KeyringStore(book = book, ownKeys = { wallets.ownKeys() })
        book.edit { it.copy(keys = listOf(HARDWARE)) }
        val vault = multisigOver(keyring.keys)
        val own1 = wallets.ownKeys().first()
        val otherAccount = HARDWARE.copy(id = "key_8", fingerprint = own1.fingerprint, xpub = "tpub-other-account")
        book.edit { it.copy(keys = it.keys + otherAccount) }
        assertFalse(keyring.keys.any { it.id == own1.id }, "the Keyring list hides the phone key behind the saved key")

        assertNull(vaultKeyBadge(vault, wallets.wholeKeyring(book)), "it is still on this phone, at the account the wallet uses")
        assertEquals(KeyRemoval.Removed, wallets.removeKey(wallets.at(P1), book, ownerCheck = { true }))
        assertEquals("ไม่มีบางกุญแจ", vaultKeyBadge(vault, wallets.wholeKeyring(book)), "gone now, though a saved key shares its fingerprint at another xpub")
    }

    @Test
    fun aPlaceThatDidNotOpenAndABookNotJudgedClaimNoDeletion(): Unit = runBlocking {
        val storage = FakeVaultsStorage()
        val phone = ShelfPhone().saved(P1, 1).saved(P2, 2).saved(P3, 3)
        val keysHere = phone.unlocked().ownKeys()
        val vault = multisigOver(listOf(keysHere[0], keysHere[1], HARDWARE))

        // The book is not judged before its first read, and HARDWARE is in no keyring, so a deletion would be claimed once it is.
        val early = phone.unlocked()
        val unread = book(storage, early)
        assertFalse(unread.judged)
        assertNull(early.wholeKeyring(unread))
        assertNull(vaultKeyBadge(vault, early.wholeKeyring(unread)))
        assertTrue(vaultKeyRows(vault, early.ownKeys(), early.wholeKeyring(unread)).none { "ไม่มีกุญแจในเครื่อง" in it.line })
        unread.sync()
        assertTrue(unread.judged)
        assertEquals("ไม่มีบางกุญแจ", vaultKeyBadge(vault, early.wholeKeyring(unread)), "the same wallet once the book is read, the Jade being in no keyring")

        // A place that did not open may hold the key.
        phone.place(P3).read = ReadResult.Cancelled
        val later = phone.unlocked()
        val book = book(storage, later).apply { sync() }
        assertEquals(setOf(P3), later.unopened.keys)
        assertTrue(book.judged)
        assertNull(later.wholeKeyring(book))
        assertNull(vaultKeyBadge(vault, later.wholeKeyring(book)))
        assertTrue(vaultKeyRows(vault, KeyringStore(book = book, ownKeys = { later.ownKeys() }).keys, later.wholeKeyring(book)).none { "ไม่มีกุญแจในเครื่อง" in it.line })
    }

    private fun book(storage: FakeVaultsStorage, wallets: Wallets) =
        SavedVaults(storage, KeyNetwork.TEST, owners = { wallets.vaultOwners() }, deriveAddress = { _, _ -> "addr" })

    private fun vaultUsing(fingerprint: String) =
        CreatedVault("v1", "Vault 1", 1, 1, CustodyPolicy.PersonalCustody, "addr", "x\nwsh(sortedmulti(1,tpub))", listOf(fingerprint), hasMockKey = true)
}

/** The bytes of [record] as a build before the guard file saved it, with [pending] as its guard (flag 8). */
private fun oldRecordBytesFor(record: WalletRecord, pending: UnconfirmedSend): ByteArray =
    v1Bytes(words = record.words.joinToString(" ").encodeToByteArray(), flags = 8 or 1, fingerprint = record.fingerprint.encodeToByteArray()) +
        sendSection(pending.txid.encodeToByteArray(), pending.sinceSeconds)

private val HARDWARE = SavedKey("key_1_aaaa0000", "Jade", "aaaa0000", "tpub-a", "m/48'/1'/0'/2'", KeySourceLabel.Jade, verified = true)

/**
 * A store that answers a read only once per owner check, as the iPhone's Keychain does, and null otherwise, which says nothing about what it
 * holds. [passed] is the owner check it was handed.
 */
private class OneReadStorage : VaultsStorage {
    var text = ""
        private set
    var passed = false

    override fun probe(): VaultsProbe = if (text.isEmpty()) VaultsProbe.Empty else VaultsProbe.Present

    override fun ownerReady(): Boolean = passed

    override fun read(): String? {
        if (!passed) return null
        passed = false
        return text
    }

    override fun write(text: String): Boolean {
        this.text = text
        return true
    }

    override fun delete(): Boolean {
        text = ""
        return true
    }
}

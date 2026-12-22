package com.mebit.app.data

import com.mebit.app.Marker
import com.mebit.app.Place
import com.mebit.app.ReadResult
import com.mebit.app.Why
import com.mebit.app.WriteMode
import com.mebit.app.WriteResult
import com.mebit.app.navigation.Boot
import com.mebit.app.navigation.MovieRoute
import com.mebit.app.navigation.WalletGateState
import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.SoftwareAccountKey
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private val P1 = Place.FIRST
private val P2 = Place.parse(2)!!
private val P3 = Place.parse(3)!!
private val P4 = Place.parse(4)!!
private val P5 = Place.parse(5)!!

private fun wordsOf(n: Int): List<String> = List(11) { "abandon" } + "word$n"

private fun checkOf(words: List<String>): String = (words.joinToString(" ") + "/").hashCode().toUInt().toString(16).padStart(8, '0')

/**
 * The user removes one slot that cannot open (damaged, key gone, written by a newer app) by itself, without erasing the rest.
 * The Keyring lists it ([Wallets.brokenKeys]) with its cause, and [Wallets.removeBrokenKey] erases that one place after the owner check.
 */
class BrokenSlotRemovalTest {
    private suspend fun Wallets.removeBrokenSlot(place: Place, book: SavedVaults, ownerCheck: suspend () -> Boolean): KeyRemoval =
        removeBrokenKey(place, book, ownerCheck)

    private class SlotPhone {
        val shelf = FakeShelf()
        val storage = FakeVaultsStorage()
        val guards = FakePlainFile()

        fun saved(place: Place, n: Int): SlotPhone {
            val words = wordsOf(n)
            val record = testRecord(words = words, fingerprint = checkOf(words), backupConfirmed = true)
            assertIs<SaveResult.Written>(SavedWallet(shelf.places.getValue(place)).save(record, WriteMode.Create))
            shelf.places.getValue(place).writes.clear()
            return this
        }

        fun broken(place: Place): SlotPhone {
            shelf.places.getValue(place).read = ReadResult.Unreadable
            return this
        }

        /** A record from a build before the guard file: flag 8, and a fingerprint its words do not give, so it never installs and the guard is only read. */
        fun savedWithOldGuardThatNeverInstalls(place: Place, n: Int, fingerprint: String = "0badf00d"): SlotPhone {
            val bytes = v1Bytes(words = wordsOf(n).joinToString(" ").encodeToByteArray(), flags = 8 or 1, fingerprint = fingerprint.encodeToByteArray())
            assertIs<WriteResult.Written>(shelf.places.getValue(place).write(bytes + sendSection(TEST_TXID.encodeToByteArray(), 1_000L), WriteMode.Create))
            shelf.places.getValue(place).writes.clear()
            return this
        }

        fun launch(): Wallets {
            lateinit var wallets: Wallets
            wallets = Wallets(
                shelf,
                payments = PendingPayments(guards),
                restoreKey = { w, _, _, _ -> SoftwareAccountKey(w, checkOf(w), "tpub-${checkOf(w)}", "m/48'/1'/0'/2'") },
                bookAnswersAppLock = { book(wallets).answersAppLock() },
                probeBook = storage::probe,
            )
            return wallets
        }

        fun book(wallets: Wallets) = SavedVaults(storage, KeyNetwork.TEST, owners = { wallets.vaultOwners() }, deriveAddress = { _, _ -> "addr" })

        /** The book as the phone saved it while its first key still opened: a several-key wallet, a one-key wallet and App Lock answered off, owned by that key. */
        suspend fun seededBook(ownerKey: Int = 1): VaultBook {
            val wallets = launch().also { assertIs<Every.Open>(it.unlockEvery("test")) }
            val account = PUBLIC_ACCOUNTS.getValue(AddressType.NATIVE_SEGWIT)
            val sig = SingleSigRecord("sig_1", "กระเป๋าใช้จ่าย", AddressType.NATIVE_SEGWIT, checkOf(wordsOf(ownerKey)), account.xpub, account.receive0, network = KeyNetwork.TEST)
            val vault = CreatedVault("v1", "Vault 1", 1, 1, CustodyPolicy.PersonalCustody, "addr", "x\nwsh(sortedmulti(1,tpub))", listOf("aaaa0000"), hasMockKey = true)
            val book = book(wallets).apply { sync(); edit { it.copy(vaults = listOf(vault), singleSigs = listOf(sig), lastSingleSigNumber = 1, appLock = false) } }
            assertEquals(checkOf(wordsOf(ownerKey)), storedOwner(storage))
            return book.current
        }

        /** A cold start: the gate, unlocked once if it asks, and the book read after it. */
        suspend fun coldStart(): Triple<Boot, Wallets, VaultBook> {
            val wallets = launch()
            val gate = WalletGateState(wallets)
            if (gate.boot == Boot.Locked) gate.unlock("test")
            return Triple(gate.boot, wallets, book(wallets).apply { sync() }.current)
        }
    }

    @Test
    fun removingOneBrokenSlotLeavesTheBookAndTheOtherSlots(): Unit = runBlocking {
        val phone = SlotPhone().saved(P1, 1).saved(P2, 2).saved(P3, 3)
        val shown = phone.seededBook()
        phone.broken(P2).broken(P3)
        val wallets = phone.launch().also { assertIs<Every.Open>(it.unlockEvery("test")) }
        val book = phone.book(wallets).apply { sync() }
        assertEquals(setOf(P2, P3), wallets.unopened.keys)

        var asked = 0
        assertEquals(KeyRemoval.Removed, wallets.removeBrokenSlot(P2, book) { asked++; true })
        assertEquals(1, asked, "one owner check")
        assertEquals(1, phone.shelf.places.getValue(P2).erases, "the slot the user removed")
        assertEquals(0, phone.shelf.places.getValue(P1).erases, "the key that opens is untouched")
        assertEquals(0, phone.shelf.places.getValue(P3).erases, "the other broken slot is untouched")
        assertEquals(setOf(P3), wallets.unopened.keys, "the other broken slot is still listed")
        assertEquals(listOf(P1), wallets.listed.map { it.place })
        assertEquals(shown, book.current)

        val (boot, later, laterBook) = phone.coldStart()
        assertEquals(MovieRoute.VaultList, assertIs<Boot.Open>(boot).route)
        assertEquals(setOf(P3), later.unopened.keys)
        assertEquals(shown, laterBook)
        assertEquals(0, phone.storage.deletes)
    }

    @Test
    fun removingTheOnlyBrokenSlotWhoseKeyOwnedTheBookKeepsTheBook(): Unit = runBlocking {
        val phone = SlotPhone().saved(P1, 1)
        val shown = phone.seededBook()
        phone.broken(P1)
        val (boot, wallets, book) = phone.coldStart()
        assertIs<Boot.Open>(boot, "the wallets are in reach beside a slot that cannot open")
        assertEquals(shown, book)
        val live = phone.book(wallets).apply { sync() }

        assertEquals(KeyRemoval.Removed, wallets.removeBrokenSlot(P1, live) { true })
        assertEquals(1, phone.shelf.places.getValue(P1).erases)
        assertEquals(emptyMap(), wallets.unopened)
        assertEquals(shown, live.current)

        repeat(2) {
            val (later, laterWallets, laterBook) = phone.coldStart()
            assertEquals(MovieRoute.VaultList, assertIs<Boot.Open>(later, "cold start ${it + 1}").route)
            assertEquals(emptyList(), laterWallets.listed)
            assertEquals(shown, laterBook, "the book outlives the key whose slot was removed, cold start ${it + 1}")
        }
        assertEquals(0, phone.storage.deletes)
        assertEquals(Marker.Kept, phone.shelf.marker)
    }

    @Test
    fun aRefusedOwnerCheckErasesNoBrokenSlot(): Unit = runBlocking {
        val phone = SlotPhone().saved(P1, 1).saved(P2, 2)
        val shown = phone.seededBook()
        phone.broken(P2)
        val wallets = phone.launch().also { assertIs<Every.Open>(it.unlockEvery("test")) }
        val book = phone.book(wallets).apply { sync() }
        assertEquals(KeyRemoval.Refused, wallets.removeBrokenSlot(P2, book) { false })
        assertEquals(0, phone.shelf.places.getValue(P2).erases)
        assertEquals(setOf(P2), wallets.unopened.keys)
        assertEquals(shown, book.current)
    }

    @Test
    fun theKeyringListsEachBrokenKeyWithItsCauseInPlaceOrderAndNotAKeyThatMayOpenLater(): Unit = runBlocking {
        val phone = SlotPhone().saved(P1, 1).saved(P2, 2).saved(P3, 3).saved(P4, 4).saved(P5, 5)
        phone.seededBook()
        phone.shelf.places.getValue(P2).read = ReadResult.KeyGone
        phone.shelf.places.getValue(P3).read = ReadResult.Bytes(v1Bytes(version = 2), ANY_VERSION)
        phone.shelf.places.getValue(P4).read = ReadResult.Unreadable
        phone.shelf.places.getValue(P5).read = ReadResult.Unavailable(Why.TryLater)
        val wallets = phone.launch().also { assertIs<Every.Open>(it.unlockEvery("test")) }

        assertEquals(setOf(P2, P3, P4, P5), wallets.unopened.keys)
        assertEquals(
            listOf(P2 to Cause.KeyGone, P3 to Cause.NewerVersion, P4 to Cause.Corrupt),
            wallets.brokenKeys.map { it.place to it.cause },
            "the Keyring lists the places that can never open, with the reason, in place order; P5 may open at the next launch and is not listed",
        )
    }

    @Test
    fun theKeyringListsTheBrokenKeysOfAPhoneWhoseOnlyWayInIsTheBook(): Unit = runBlocking {
        val phone = SlotPhone().saved(P1, 1).saved(P2, 2)
        phone.seededBook()
        phone.shelf.places.getValue(P1).read = ReadResult.Unreadable
        phone.shelf.places.getValue(P2).read = ReadResult.KeyGone
        val (boot, wallets, _) = phone.coldStart()
        assertIs<Boot.Open>(boot)
        assertEquals(listOf(P1 to Cause.Corrupt, P2 to Cause.KeyGone), wallets.brokenKeys.map { it.place to it.cause })
        assertEquals(emptyList(), wallets.listed)
    }

    @Test
    fun aPlaceThatIsNotBrokenIsNeverErasedByRemoveBrokenKeyAndNoOwnerCheckIsAsked(): Unit = runBlocking {
        val phone = SlotPhone().saved(P1, 1).saved(P2, 2).saved(P3, 3)
        val shown = phone.seededBook()
        phone.broken(P2)
        phone.shelf.places.getValue(P3).read = ReadResult.Unavailable(Why.TryLater)
        val wallets = phone.launch().also { assertIs<Every.Open>(it.unlockEvery("test")) }
        val book = phone.book(wallets).apply { sync() }

        var asked = 0
        for ((case, place) in listOf("a key that opens" to P1, "a place that may open later" to P3, "a place with no record" to P4)) {
            assertEquals(KeyRemoval.NotErased, wallets.removeBrokenSlot(place, book) { asked++; true }, case)
        }
        assertEquals(0, asked, "nothing to erase, so no face or passcode")
        for (p in listOf(P1, P2, P3, P4)) assertEquals(0, phone.shelf.places.getValue(p).erases, "$p")
        assertEquals(listOf(P2), wallets.brokenKeys.map { it.place })
        assertEquals(shown, book.current)
    }

    @Test
    fun aRefusedOwnerCheckLeavesTheBrokenKeyListedAndItsGuardAlreadyInTheGuardFileFromTheUnlock(): Unit = runBlocking {
        val phone = SlotPhone().saved(P1, 1)
        phone.seededBook()
        phone.savedWithOldGuardThatNeverInstalls(P2, 2)
        val wallets = phone.launch().also { assertIs<Every.Open>(it.unlockEvery("test")) }
        val book = phone.book(wallets).apply { sync() }
        assertEquals(listOf(P2 to Cause.Corrupt), wallets.brokenKeys.map { it.place to it.cause })

        assertEquals(KeyRemoval.Refused, wallets.removeBrokenSlot(P2, book) { false })
        assertEquals(0, phone.shelf.places.getValue(P2).erases)
        assertEquals(listOf(P2), wallets.brokenKeys.map { it.place })
        val line = assertNotNull(phone.guards.text, "the guard moved to the guard file at the unlock, not at the removal")
        assertTrue("0badf00d" in line && TEST_TXID in line, line)
    }

    @Test
    fun aBookThatIsNotCurrentErasesNoBrokenKeyBecauseTheBrokenKeyMayBeItsOwner(): Unit = runBlocking {
        val cases = listOf<Pair<String, (FakeVaultsStorage, Boolean) -> Unit>>(
            "the save that gives the book to a key that opens fails" to { s, on -> s.failWrite = on },
            "the stored book cannot be read" to { s, on -> s.unreadable = on },
        )
        for ((case, trouble) in cases) {
            // The book was made while only P2's key existed, so it names P2's key. Then the phone got P1's key, and P2's copy broke.
            val phone = SlotPhone().saved(P2, 2)
            val shown = phone.seededBook(ownerKey = 2)
            assertEquals(checkOf(wordsOf(2)), storedOwner(phone.storage))
            phone.saved(P1, 1).broken(P2)
            val wallets = phone.launch().also { assertIs<Every.Open>(it.unlockEvery("test")) }
            val book = phone.book(wallets)
            trouble(phone.storage, true)
            book.sync()

            var asked = 0
            assertEquals(KeyRemoval.NotErased, wallets.removeBrokenSlot(P2, book) { asked++; true }, case)
            assertEquals(0, asked, "$case: refused before any owner check")
            assertEquals(0, phone.shelf.places.getValue(P2).erases, case)
            assertEquals(listOf(P2), wallets.brokenKeys.map { it.place }, case)
            assertEquals(0, phone.storage.deletes, case)

            trouble(phone.storage, false)
            assertEquals(KeyRemoval.Removed, wallets.removeBrokenSlot(P2, book) { asked++; true }, "$case: once the book can be saved and read")
            assertEquals(1, asked, case)
            assertEquals(checkOf(wordsOf(1)), storedOwner(phone.storage), "$case: the book now names the key that opens, not the erased record")
            repeat(2) {
                val (boot, later, laterBook) = phone.coldStart()
                assertIs<Boot.Open>(boot, "$case, cold start ${it + 1}")
                assertEquals(shown, laterBook, "$case: the book is kept, cold start ${it + 1}")
                assertEquals(emptyList(), later.brokenKeys, case)
            }
            assertEquals(0, phone.storage.deletes, case)
        }
    }

    @Test
    fun anOlderPayTwiceGuardThatCannotMoveKeepsTheBrokenKeyAndOneThatMovesIsKeptInTheGuardFile(): Unit = runBlocking {
        val phone = SlotPhone().saved(P1, 1)
        val shown = phone.seededBook()
        phone.savedWithOldGuardThatNeverInstalls(P2, 2, fingerprint = "0badf00d")
        phone.guards.failWrite = true // from the unlock on, so the install failure's move is refused and the guard stays only in its record
        val wallets = phone.launch().also { assertIs<Every.Open>(it.unlockEvery("test")) }
        val book = phone.book(wallets).apply { sync() }
        assertEquals(listOf(P2), wallets.brokenKeys.map { it.place })

        assertEquals(KeyRemoval.NotErased, wallets.removeBrokenSlot(P2, book) { true }, "the guard cannot move, so the record that holds it stays")
        assertEquals(0, phone.shelf.places.getValue(P2).erases)
        assertEquals(listOf(P2), wallets.brokenKeys.map { it.place })
        assertEquals(null, phone.guards.text)

        phone.guards.failWrite = false
        assertEquals(KeyRemoval.Removed, wallets.removeBrokenSlot(P2, book) { true })
        assertEquals(1, phone.shelf.places.getValue(P2).erases)
        val line = assertNotNull(phone.guards.text, "the guard moved to the guard file first")
        assertTrue("0badf00d" in line && TEST_TXID in line, line)
        assertEquals(emptyList(), wallets.brokenKeys)
        assertEquals(shown, book.current)
    }

    @Test
    fun aKeyAddedBesideBrokenKeysTakesAPlaceNoBrokenRecordHoldsAndNeverWritesOverOne(): Unit = runBlocking {
        val phone = SlotPhone().saved(P1, 1).saved(P2, 2)
        phone.seededBook()
        phone.broken(P1).broken(P2)
        val (boot, wallets, _) = phone.coldStart()
        assertIs<Boot.Open>(boot)
        assertEquals(listOf(P1, P2), wallets.brokenKeys.map { it.place })

        val added = assertNotNull(wallets.beginAdd(), "${wallets.addRefusal()}")
        assertEquals(P3, added.place, "the lowest place no broken record holds")
        added.session.restoreFromWords(wordsOf(9))
        assertEquals(SaveState.Saved, added.session.saved)
        assertEquals(emptyList(), phone.shelf.places.getValue(P1).writes, "a broken record is never written over")
        assertEquals(emptyList(), phone.shelf.places.getValue(P2).writes)
        assertEquals(1, phone.shelf.places.getValue(P3).writes.size)
        assertEquals(listOf(P1, P2), wallets.brokenKeys.map { it.place }, "still listed beside the new key")
    }
}

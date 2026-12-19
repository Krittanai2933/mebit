package com.mebit.app.data

import com.mebit.app.Marker
import com.mebit.app.Place
import com.mebit.app.ReadResult
import com.mebit.app.StoreProbe
import com.mebit.app.WriteMode
import com.mebit.app.WriteResult
import com.mebit.app.data.SingleSigWallet.UnconfirmedSend
import com.mebit.app.navigation.Boot
import com.mebit.app.navigation.WalletGateState
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.SoftwareAccountKey
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A phone of good keys and, beside them, records from a build before the guard file that never install, because the fingerprint they
 * claim is not the one their words give. Each such record holds a pay-twice guard that is only read, and while [guards] refuses writes
 * it stays held back in memory ([Wallets] keeps it in `oldGuards`). Shared by the lock tests of both kinds.
 */
internal class OldGuardPhone {
    val shelf = FakeShelf()
    val guards = FakePlainFile()
    val storage = FakeVaultsStorage()
    var booksForgotten = 0
    var scansForgotten = 0

    fun words(n: Int) = List(11) { "abandon" } + "word$n"
    fun fp(n: Int) = fp(words(n))
    fun fp(w: List<String>) = (w.joinToString(" ") + "/").hashCode().toUInt().toString(16).padStart(8, '0')

    /** A key that opens and installs, at [place], of the words numbered by it. */
    fun goodKey(place: Int): OldGuardPhone {
        val w = words(place)
        SavedWallet(shelf.places.getValue(Place.parse(place)!!)).save(testRecord(words = w, fingerprint = fp(w), backupConfirmed = true), WriteMode.Create)
        return this
    }

    /** A record at [place] that claims the fingerprint of the good key at [claims] and holds [guard]; it never installs. */
    fun oldRecord(place: Int, claims: Int, guard: UnconfirmedSend): OldGuardPhone {
        val bytes = v1Bytes(words = words(place).joinToString(" ").encodeToByteArray(), flags = 8 or 1, fingerprint = fp(claims).encodeToByteArray()) +
            sendSection(guard.txid.encodeToByteArray(), guard.sinceSeconds)
        assertIs<WriteResult.Written>(shelf.places.getValue(Place.parse(place)!!).write(bytes, WriteMode.Create))
        return this
    }

    fun wallets(): Wallets = Wallets(
        shelf,
        payments = PendingPayments(guards),
        forgetBook = { booksForgotten++ },
        forgetScans = { scansForgotten++ },
        restoreKey = { w, _, _, _ -> SoftwareAccountKey(w, fp(w), "tpub-${fp(w)}", "m/48'/1'/0'/2'") },
        probeBook = storage::probe,
    )

    fun bookOf(wallets: Wallets) = SavedVaults(storage, KeyNetwork.TEST, owners = { wallets.vaultOwners() }, deriveAddress = { _, _ -> "addr" })

    /** A saved book owned by the device, so a broken record may be removed under it. */
    fun seedBook() {
        SavedVaults(storage, KeyNetwork.TEST, owners = { VaultOwners(listOf("device"), everyPlaceOpened = true) }, deriveAddress = { _, _ -> "addr" }).apply {
            sync()
            edit { it.copy(singleSigs = emptyList(), lastSingleSigNumber = 0, appLock = null) }
        }
        check(storage.text.isNotEmpty())
    }

    suspend fun unlock(wallets: Wallets) {
        val gate = WalletGateState(wallets)
        gate.unlock("t")
        assertIs<Boot.Open>(gate.boot)
    }

    val erases: Int get() = shelf.places.values.sumOf { it.erases }
}

/**
 * Every read and write of the held-back older guards goes through one lock ([Wallets] `oldGuardsLock`). These pin what the lock lets
 * nothing do at all: a Forget on the unlock screen or the removal of a broken key while a guard that is not yet in the guard file is
 * still held erases nothing, and the guard stays held. The threads that race for it are in `OldGuardsConcurrencyTest`.
 */
class OldGuardsLockTest {
    private val g1 = UnconfirmedSend(TEST_TXID, 1_000L)
    private val p3 = Place.parse(3)!!
    private val p4 = Place.parse(4)!!

    /** Key 1 at the first place and, at place 3, a record claiming its fingerprint with a guard; the guard file refuses writes. */
    private fun held(): OldGuardPhone = OldGuardPhone().goodKey(1).oldRecord(3, claims = 1, guard = g1).also { it.guards.failWrite = true }

    @Test
    fun forgetEveryRefusesWhileAGuardIsHeldAndErasesNothing() = runBlocking {
        val p = held()
        p.seedBook()
        val wallets = p.wallets()
        p.unlock(wallets)
        assertEquals(1, wallets.listed.size)
        val bookWrites = p.storage.writes
        assertEquals(g1.txid, wallets.at(Place.FIRST).session.unconfirmedSend()?.let { (it as UnconfirmedSend).txid }, "the guard is held in memory")

        assertFalse(wallets.forgetEvery(), "the file cannot take the guard, so nothing is forgotten")

        assertEquals(0, p.erases, "no place was erased")
        assertEquals(StoreProbe.Present, p.shelf.places.getValue(Place.FIRST).probe)
        assertEquals(StoreProbe.Present, p.shelf.places.getValue(p3).probe, "the record that holds the guard is still there")
        assertEquals(Marker.Kept, p.shelf.marker)
        assertEquals(0, p.booksForgotten, "the book was not forgotten")
        assertEquals(0, p.scansForgotten, "the scans were not forgotten")
        assertEquals(bookWrites, p.storage.writes)
        assertTrue(p.storage.text.isNotEmpty(), "the book is untouched")
        assertEquals(1, wallets.listed.size, "the wallet is still listed")
        assertIs<UnlockResult.Broken>(wallets.unopened[p3], "the broken place is still named")
        assertEquals(null, p.guards.text, "the file took nothing")
        assertEquals(g1.txid, (wallets.at(Place.FIRST).session.unconfirmedSend() as UnconfirmedSend).txid, "the refusal left the guard held")
    }

    @Test
    fun forgetEveryMovesTheGuardAndErasesOnceTheFileTakesIt() = runBlocking {
        val p = held()
        val wallets = p.wallets()
        p.unlock(wallets)
        assertFalse(wallets.forgetEvery())

        p.guards.failWrite = false
        assertTrue(wallets.forgetEvery(), "the file takes the guard on this try")
        assertTrue(p.guards.text.orEmpty().contains(g1.txid), "the guard is in the guard file")
        assertTrue(p.erases > 0)
        assertEquals(1, p.booksForgotten)
        assertEquals(p.shelf.places.values.map { StoreProbe.Empty }, p.shelf.places.values.map { it.probe })
    }

    @Test
    fun removeBrokenKeyRefusesWhileItsGuardIsHeldAndErasesNothing() = runBlocking {
        val p = held()
        p.seedBook()
        val wallets = p.wallets()
        p.unlock(wallets)
        val book = p.bookOf(wallets)
        assertIs<UnlockResult.Broken>(wallets.unopened[p3])

        assertEquals(KeyRemoval.NotErased, wallets.removeBrokenKey(p3, book) { true })

        assertEquals(0, p.shelf.places.getValue(p3).erases, "the record that holds the guard was not erased")
        assertEquals(0, p.erases)
        assertEquals(StoreProbe.Present, p.shelf.places.getValue(p3).probe)
        assertIs<UnlockResult.Broken>(wallets.unopened[p3], "still named broken")
        assertEquals(null, p.guards.text, "the file took nothing")
        assertEquals(g1.txid, (wallets.at(Place.FIRST).session.unconfirmedSend() as UnconfirmedSend).txid, "the refusal left the guard held")
    }

    @Test
    fun removeBrokenKeyMovesTheGuardThenErasesOnceTheFileTakesIt() = runBlocking {
        val p = held()
        p.seedBook()
        val wallets = p.wallets()
        p.unlock(wallets)
        val book = p.bookOf(wallets)
        assertEquals(KeyRemoval.NotErased, wallets.removeBrokenKey(p3, book) { true })

        p.guards.failWrite = false
        assertEquals(KeyRemoval.Removed, wallets.removeBrokenKey(p3, book) { true })
        assertTrue(p.guards.text.orEmpty().contains(g1.txid), "the guard moved before the record went")
        assertEquals(StoreProbe.Empty, p.shelf.places.getValue(p3).probe)
        assertEquals(false, wallets.unopened.containsKey(p3))
    }

    @Test
    fun aHeldGuardOfOnePlaceDoesNotStopTheRemovalOfAnotherBrokenPlace() = runBlocking {
        val p = held()
        p.shelf.places.getValue(p4).read = ReadResult.Unreadable
        p.seedBook()
        val wallets = p.wallets()
        p.unlock(wallets)
        val book = p.bookOf(wallets)

        assertEquals(KeyRemoval.Removed, wallets.removeBrokenKey(p4, book) { true })
        assertNotNull(wallets.unopened[p3], "the place that holds the guard stays")
        assertEquals(g1.txid, (wallets.at(Place.FIRST).session.unconfirmedSend() as UnconfirmedSend).txid, "and its guard is still held")
        assertEquals(KeyRemoval.NotErased, wallets.removeBrokenKey(p3, book) { true })
    }
}

package com.mebit.app.data

import com.mebit.app.Place
import com.mebit.app.ReadResult
import com.mebit.app.StoreProbe
import com.mebit.app.Why
import com.mebit.app.WriteMode
import com.mebit.app.WriteResult
import com.mebit.app.navigation.Boot
import com.mebit.app.navigation.WalletGateState
import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.HotScan
import com.mebit.ffi.signer.HotSendResult
import com.mebit.ffi.signer.HotWalletSnapshot
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.PreparedSend
import com.mebit.ffi.signer.SoftwareAccountKey
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [OnboardingSession]'s refusal when another wallet on this phone holds the fingerprint, pinned here as the user reads it. */
private const val ON_PHONE_LINE = "กระเป๋านี้อยู่ในเครื่องนี้แล้ว"

/**
 * Round 4. A key whose record holds a pay-twice guard from a build before the guard file (flag 8) and does not install moves the guard
 * into the guard file at once, and while the file cannot take it that key is refused on import, so no wallet of it pays twice. Ten
 * places that never open keep their entries, so a start Stop never names a removed one. App Lock is in force by [Wallets.appLockInForce]
 * whatever the book's answer is, an earlier build's off too, and always while the book cannot be read. A key record keeps its flag, and
 * the flag never rewrites the answer a book holds.
 */
class GuardAndAppLockRound4Test {
    private val p1 = Place.FIRST
    private val p2 = Place.parse(2)!!
    private val p3 = Place.parse(3)!!
    private val p5 = Place.parse(5)!!

    private fun words(n: Int) = List(11) { "abandon" } + "word$n"
    private fun fp(w: List<String>) = (w.joinToString(" ") + "/").hashCode().toUInt().toString(16).padStart(8, '0')

    private fun txHex(n: Int): String = "02000000" + "01" + "11".repeat(32) + "00000000" + "00" + "fdffffff" + "01" + "e803000000000000" + "00" +
        (0..3).joinToString("") { ((n shr (8 * it)) and 0xff).toString(16).padStart(2, '0') }

    private class Phone {
        val shelf = FakeShelf()
        val storage = FakeVaultsStorage()
        val guards = FakePlainFile()

        /** Words whose restore throws: a record of them fails to install, as one a build cannot restore. */
        var failWords: List<String>? = null
        var fresh = 50
    }

    private fun Phone.launch(): Pair<Wallets, SavedVaults> {
        lateinit var book: SavedVaults
        val wallets = Wallets(
            shelf,
            payments = PendingPayments(guards),
            forgetBook = { storage.delete() },
            forgetScans = {},
            newKey = { _, _, _ -> val w = words(this.fresh++); SoftwareAccountKey(w, fp(w), "tpub-${fp(w)}", "m/48'/1'/0'/2'") },
            restoreKey = { w0, pass, _, _ ->
                val w = if (pass == "blocked") words(1) else w0
                if (w == failWords) error("core failed")
                SoftwareAccountKey(w, fp(w), "tpub-${fp(w)}", "m/48'/1'/0'/2'")
            },
            bookHardware = { book.current.hardware },
            bookAnswersAppLock = { book.answersAppLock() },
            probeBook = storage::probe,
        )
        book = SavedVaults(storage, KeyNetwork.TEST, owners = { wallets.vaultOwners() }, deriveAddress = { _, _ -> "addr" }, afterSync = { wallets.moveAppLockInto(book) })
        return wallets to book
    }

    private fun Phone.seedBook(owner: String, singleSigs: List<SingleSigRecord> = emptyList(), appLock: Boolean? = null) {
        SavedVaults(storage, KeyNetwork.TEST, owners = { VaultOwners(listOf(owner), everyPlaceOpened = true) }, deriveAddress = { _, _ -> "addr" }).apply {
            sync()
            edit { it.copy(singleSigs = singleSigs, lastSingleSigNumber = singleSigs.size, appLock = appLock) }
        }
        check(storage.text.isNotEmpty())
    }

    private fun sigOf(f: String) = PUBLIC_ACCOUNTS.getValue(AddressType.NATIVE_SEGWIT).let {
        SingleSigRecord("sig_1", "กระเป๋าใช้จ่าย", AddressType.NATIVE_SEGWIT, f, it.xpub, it.receive0, network = KeyNetwork.TEST)
    }

    /** A record from a build before the guard file: flag 8 and the guard in the record. */
    private fun Phone.oldRecord(place: Place, w: List<String>, guard: UnconfirmedSend, claimed: String = fp(w)) {
        shelf.places.getValue(place).write(
            v1Bytes(words = w.joinToString(" ").encodeToByteArray(), flags = 8 or 1, fingerprint = claimed.encodeToByteArray()) +
                sendSection(guard.txid.encodeToByteArray(), guard.sinceSeconds),
            WriteMode.Create,
        )
    }

    private fun Phone.goodRecord(place: Place, w: List<String>, appLock: Boolean = false) {
        SavedWallet(shelf.places.getValue(place)).save(testRecord(words = w, fingerprint = fp(w), backupConfirmed = true, appLockEnabled = appLock), WriteMode.Create)
    }

    private class Sent(val keyPresent: Boolean, val prepared: Boolean, val posted: Boolean, val lastError: String?, val shownGuard: String?, val posts: Int)

    /** The wallets of the book as the app builds them. What reaches the network is appended to [posts]. */
    private fun singlesFor(wallets: Wallets, book: SavedVaults, posts: MutableList<String>): SingleSigWallets {
        var n = 1
        val core = DescribedCore(
            snapshot = { _, net -> HotWalletSnapshot("tb1q", 80_000uL, 75_000uL, net, HotScan.COMPLETE) },
            history = { _, _ -> emptyList() },
            detail = { _, _, _ -> null },
            lastReceive = { _, _ -> "tb1q" },
            postHex = { _, hex, txid -> posts += hex; HotSendResult(txid) },
            findTx = KNOWS_NOTHING,
        )
        return SingleSigWallets(
            book, phoneKeys = { wallets.listed }, notKept = wallets::notKept, unopened = { wallets.unopened }, payments = wallets.payments, core = core, nowSeconds = { 2_000L },
            quoteSend = { _, _, _, _, _, _, _ -> error("unused") },
            prepareAtRate = { _, _, _, _, _, _, _ -> val h = txHex(n++); PreparedSend(txidOf(h)!!, h, 500uL, 10_000uL) },
            prepareAll = { _, _, _, _, _, _ -> error("unused") },
            bumpAtRate = { _, _, _, _, _, _ -> error("unused") },
            cancelAtRate = { _, _, _, _, _, _ -> error("unused") },
        )
    }

    /** One send from the one-key wallet of [f]. [Sent.posts] counts what reached the network. */
    private suspend fun sendOnce(wallets: Wallets, book: SavedVaults, f: String): Sent {
        val posts = mutableListOf<String>()
        val singles = singlesFor(wallets, book, posts)
        val wallet = singles.all.first { it.fingerprint == f }
        val chain = singles.chain(wallet)
        chain.refresh()
        val prepared = chain.prepare(10_000, 5, "tb1qdest")
        val posted = chain.post(formOf("tb1qdest", 10_000)) != null
        return Sent(chain.keyPresent, prepared, posted, chain.lastError, (chain.unconfirmedSend as? UnconfirmedSend)?.txid, posts.size)
    }

    /** A phone whose record at the broken place is from before the guard file and cannot install, with [besideGoodKey] another key at Place 1 that opens, and a book holding the one-key wallet of that key. */
    private fun oldGuardPhone(besideGoodKey: Boolean, guardFileWritable: Boolean): Triple<Phone, Place, UnconfirmedSend> {
        val p = Phone()
        val w = words(1)
        val g = UnconfirmedSend(TEST_TXID, 1_000L)
        val brokenAt = if (besideGoodKey) p2 else p1
        if (besideGoodKey) p.goodRecord(p1, words(9))
        p.oldRecord(brokenAt, w, g)
        p.seedBook(owner = "device", singleSigs = listOf(sigOf(fp(w))))
        p.failWords = w
        p.guards.failWrite = !guardFileWritable
        return Triple(p, brokenAt, g)
    }

    private suspend fun boot(p: Phone, brokenAt: Place): Pair<Wallets, SavedVaults> {
        val (wallets, book) = p.launch()
        val gate = WalletGateState(wallets)
        gate.unlock("t")
        book.sync()
        assertIs<Boot.Open>(gate.boot)
        assertEquals(Cause.Corrupt, assertIs<UnlockResult.Broken>(wallets.unopened[brokenAt], "the record that cannot install is a broken place").cause)
        return wallets to book
    }

    // --- 1. The older guard moves into the guard file when its record's install fails.

    @Test
    fun anOlderGuardOfARecordThatDoesNotInstallIsInTheGuardFileAtOnceAndAnImportOfItsKeyCannotPay() = runBlocking {
        for (besideGoodKey in listOf(false, true)) {
            val case = "besideGoodKey=$besideGoodKey"
            val (p, brokenAt, g) = oldGuardPhone(besideGoodKey, guardFileWritable = true)
            val w = words(1)
            val (wallets, book) = boot(p, brokenAt)
            assertTrue(p.guards.text.orEmpty().contains(g.txid), "$case: the guard moved into the guard file at the unlock")

            p.failWords = null
            val entry = assertNotNull(wallets.beginAdd(), case)
            entry.session.restoreFromWords(w)
            assertEquals(SaveState.Saved, entry.session.saved, "$case: the import itself is allowed, its guard is safe")

            val sent = sendOnce(wallets, book, fp(w))
            assertEquals(0, sent.posts, "$case: nothing reached the network, $sent")
            assertFalse(sent.posted, case)
            assertEquals(g.txid, sent.shownGuard, "$case: the wallet shows the payment that may be out")
            assertEquals(EARLIER_UNSETTLED, sent.lastError, case)
        }
    }

    @Test
    fun aGuardTheFileCannotTakeKeepsItsKeyOffThePhoneAndOtherKeysStillComeIn() = runBlocking {
        for (besideGoodKey in listOf(false, true)) {
            val case = "besideGoodKey=$besideGoodKey"
            val (p, brokenAt, g) = oldGuardPhone(besideGoodKey, guardFileWritable = false)
            val w = words(1)
            val (wallets, book) = boot(p, brokenAt)
            assertNull(p.guards.text, "$case: the file took nothing")
            assertEquals(StoreProbe.Present, p.shelf.places.getValue(brokenAt).probe, "$case: the guard is still in its record")

            p.failWords = null
            val entry = assertNotNull(wallets.beginAdd(), case)
            val writesBefore = p.shelf.places.getValue(entry.place).writes.size
            entry.session.restoreFromWords(w)
            assertEquals(ON_PHONE_LINE, entry.session.lastError, "$case: the key is refused")
            assertTrue(entry.session.saved != SaveState.Saved, case)
            assertEquals(writesBefore, p.shelf.places.getValue(entry.place).writes.size, "$case: nothing was written for it")
            assertEquals(StoreProbe.Present, p.shelf.places.getValue(brokenAt).probe, "$case: the broken record is not written over")
            val refused = sendOnce(wallets, book, fp(w))
            assertEquals(0, refused.posts, "$case: no wallet of the refused key pays")
            assertFalse(refused.keyPresent, case)

            entry.session.restoreFromWords(words(7))
            assertEquals(SaveState.Saved, entry.session.saved, "$case: another key comes in")
        }
    }

    @Test
    fun theFileThatCanTakeTheGuardLaterMovesItAtTheNextUnlockAndThenTheImportComesInButCannotSend() = runBlocking {
        for (besideGoodKey in listOf(false, true)) {
            val case = "besideGoodKey=$besideGoodKey"
            val (p, brokenAt, g) = oldGuardPhone(besideGoodKey, guardFileWritable = false)
            val w = words(1)
            boot(p, brokenAt)
            assertNull(p.guards.text, case)

            p.guards.failWrite = false
            val (wallets, book) = boot(p, brokenAt)
            assertTrue(p.guards.text.orEmpty().contains(g.txid), "$case: the next unlock moved the guard")

            p.failWords = null
            val entry = assertNotNull(wallets.beginAdd(), case)
            entry.session.restoreFromWords(w)
            assertEquals(SaveState.Saved, entry.session.saved, "$case: the import comes in now")
            val sent = sendOnce(wallets, book, fp(w))
            assertEquals(0, sent.posts, "$case: and still cannot send, $sent")
            assertEquals(g.txid, sent.shownGuard, case)
        }
    }

    @Test
    fun aFileThatBecomesWritableWithoutARestartMovesTheGuardAtTheImportItself() = runBlocking {
        val (p, brokenAt, g) = oldGuardPhone(besideGoodKey = true, guardFileWritable = false)
        val w = words(1)
        val (wallets, book) = boot(p, brokenAt)
        p.failWords = null
        val entry = assertNotNull(wallets.beginAdd())
        entry.session.restoreFromWords(w)
        assertEquals(ON_PHONE_LINE, entry.session.lastError)

        p.guards.failWrite = false
        entry.session.restoreFromWords(w)
        assertEquals(SaveState.Saved, entry.session.saved, "the import tried the move again")
        assertTrue(p.guards.text.orEmpty().contains(g.txid))
        assertEquals(0, sendOnce(wallets, book, fp(w)).posts)
    }

    @Test
    fun aPassphraseThatMakesTheBlockedKeyIsRefusedWhileTheFileCannotTakeItsGuardAndComesInWhenItCan() = runBlocking {
        val (p, brokenAt, g) = oldGuardPhone(besideGoodKey = true, guardFileWritable = false)
        val (wallets, _) = boot(p, brokenAt)
        p.failWords = null
        val entry = assertNotNull(wallets.beginAdd())
        entry.session.generateThisDevice()
        val own = entry.session.fingerprint
        assertEquals(SaveState.Saved, entry.session.saved)

        entry.session.changeNewKeyPassphrase("blocked")
        assertEquals(ON_PHONE_LINE, entry.session.lastError, "a passphrase that gives the blocked key is refused")
        assertEquals(own, entry.session.fingerprint, "and the session stays as it was")

        p.guards.failWrite = false
        entry.session.changeNewKeyPassphrase("blocked")
        assertNull(entry.session.lastError, "the file takes the guard now")
        assertEquals(fp(words(1)), entry.session.fingerprint)
        assertTrue(p.guards.text.orEmpty().contains(g.txid))
    }

    // --- 2. Ten broken places and a Stop that never names a removed entry.

    @Test
    fun tenPlacesThatNeverOpenThenOneRemovedAndAKeyAddedLeaveTheStartStopsWalletInPlace() = runBlocking {
        val p = Phone()
        Place.all.forEach { p.shelf.places.getValue(it).read = ReadResult.Unreadable }
        p.seedBook(owner = "device")
        val (wallets, book) = p.launch()
        val gate = WalletGateState(wallets)
        gate.unlock("t")
        val start = assertIs<Boot.Open>(gate.boot).place
        book.sync()
        assertEquals(Place.all.toSet(), wallets.unopened.keys)
        assertNotNull(wallets.at(start))

        assertEquals(KeyRemoval.Removed, wallets.removeBrokenKey(p5, book) { true })
        val added = assertNotNull(wallets.beginAdd(), "a place is free now")
        assertEquals(p5, added.place, "the freed place is the one taken")
        assertNotNull(wallets.at(start), "the Stop the start named still has its wallet")
        assertTrue(wallets.all.any { it.place == start }, "its entry was not dropped")
        assertEquals(wallets.all.map { it.place }.sortedBy { it.number }, wallets.all.map { it.place }, "entries stay in place order")
    }

    @Test
    fun aFullPhoneStillRefusesAnAddAndKeepsEveryEntry() = runBlocking {
        val p = Phone()
        Place.all.forEach { p.shelf.places.getValue(it).read = ReadResult.Unreadable }
        p.seedBook(owner = "device")
        val (wallets, book) = p.launch()
        WalletGateState(wallets).unlock("t")
        book.sync()
        assertNull(wallets.beginAdd(), "ten broken places leave none free")
        assertNotNull(wallets.addRefusal())
        assertEquals(1, wallets.all.size, "the one entry the start named")
    }

    // --- 3. App Lock in the book: on, an earlier build's off, or unset.

    /** The rule the navigation host applies, run here on real books and records. */
    private fun inForce(book: SavedVaults, wallets: Wallets) = wallets.appLockInForce(book)

    /** What the key's record on the phone says now, read apart from any session. */
    private fun recordSaysLock(p: Phone): Boolean = assertIs<UnlockResult.Opened>(SavedWallet(p.shelf.places.getValue(p1)).openNow()).record.appLockEnabled

    @Test
    fun anOffStoredOverAFlagThatCouldNotBeClearedIsKeptAsItIsAndIsInForceAcrossRestarts() = runBlocking {
        val p = Phone()
        val w = words(3)
        p.goodRecord(p1, w, appLock = true)
        p.seedBook(owner = fp(w))
        p.shelf.places.getValue(p1).write = WriteResult.Unavailable(Why.Other)
        run {
            val (wallets, book) = p.launch()
            WalletGateState(wallets).unlock("t")
            book.sync()
            assertEquals(true, book.current.appLock, "the book took App Lock from the record")
            assertTrue(recordSaysLock(p), "the record keeps its flag")
            assertTrue(inForce(book, wallets))
            assertTrue(book.editSaved { it.copy(appLock = false) }, "an earlier build stores off")
            assertTrue(inForce(book, wallets), "in force in that run")
        }
        repeat(3) {
            val (wallets, book) = p.launch()
            WalletGateState(wallets).unlock("t")
            book.sync()
            assertTrue(recordSaysLock(p), "restart ${it + 1}: the record still says on")
            assertEquals(false, book.current.appLock, "restart ${it + 1}: the record's flag does not rewrite the book's answer")
            assertTrue(inForce(book, wallets), "restart ${it + 1}: and it turns nothing off")
        }
    }

    /**
     * The book took App Lock from the record, which keeps its flag. A later run whose book cannot be read (damaged, written by a newer
     * app, or unreadable this moment) must keep App Lock in force: the book holds no value only because it was not read.
     */
    @Test
    fun appLockStaysInForceWhenTheBookCannotBeReadAfterTheFlagsMoved() = runBlocking {
        val cases = mapOf<String, (Phone) -> Unit>(
            "Damaged" to { p -> p.storage.text = "garbage that is not a book" },
            "Newer" to { p -> p.storage.text = p.storage.text.removeSuffix("1 1\n") + "1 9\n" },
            "Unavailable" to { p -> p.storage.unreadable = true },
        )
        val failures = mutableListOf<String>()
        for ((name, damage) in cases) {
            val p = Phone()
            val w = words(3)
            p.goodRecord(p1, w, appLock = true)
            p.seedBook(owner = fp(w))
            run {
                val (wallets, book) = p.launch()
                WalletGateState(wallets).unlock("t")
                book.sync()
                assertEquals(true, book.current.appLock, "$name: the book took App Lock")
                assertTrue(recordSaysLock(p), "$name: and the record keeps its flag")
                assertTrue(inForce(book, wallets), "$name: in force before the book is damaged")
            }
            damage(p)
            val (wallets, book) = p.launch()
            val gate = WalletGateState(wallets)
            if (gate.boot == Boot.Locked) gate.unlock("t")
            book.sync()
            if (name != "Unavailable") assertTrue(book.health != VaultsHealth.Ok, "$name: the book is not read as Ok, health=${book.health}")
            if (!inForce(book, wallets)) failures += "$name (boot=${gate.boot::class.simpleName}, health=${book.health}, book=${book.current.appLock})"
        }
        assertTrue(failures.isEmpty(), "App Lock fell off while the book could not be read: $failures")
    }

    @Test
    fun anUnsetBookWithAFlagThatCouldNotBeSavedIsInForceAndAnUnsetBookWithNoFlagIsStillBeforeTheStep() = runBlocking {
        for (flagged in listOf(true, false)) {
            val p = Phone()
            val w = words(3)
            p.goodRecord(p1, w, appLock = flagged)
            p.seedBook(owner = fp(w))
            val (wallets, book) = p.launch()
            WalletGateState(wallets).unlock("t")
            p.storage.failWrite = true
            book.sync()
            assertNull(book.current.appLock, "flagged=$flagged: the book holds no value, the store would not take one")
            assertEquals(flagged, inForce(book, wallets), "flagged=$flagged")
        }
    }

    @Test
    fun takeAppLockSetsAnUnsetBookOnAndKeepsAValueTheBookHolds() {
        for ((held, expected) in listOf<Pair<Boolean?, Boolean>>(null to true, true to true, false to false)) {
            val storage = FakeVaultsStorage()
            val book = SavedVaults(storage, KeyNetwork.TEST, owners = { VaultOwners(listOf("device"), everyPlaceOpened = true) }, deriveAddress = { _, _ -> "addr" })
            book.sync()
            book.edit { it.copy(appLock = held) }
            assertTrue(book.takeAppLock(), "held=$held: the stored book holds a value")
            assertEquals(expected, book.current.appLock, "held=$held")
            assertEquals(expected, SavedVaults(storage, KeyNetwork.TEST, owners = { VaultOwners(listOf("device"), everyPlaceOpened = true) }, deriveAddress = { _, _ -> "addr" }).apply { sync() }.current.appLock, "held=$held: stored")
        }
    }

    @Test
    fun takeAppLockSaysFalseWhenTheBookCannotBeSavedAndChangesNothingStored() {
        val storage = FakeVaultsStorage()
        val book = SavedVaults(storage, KeyNetwork.TEST, owners = { VaultOwners(listOf("device"), everyPlaceOpened = true) }, deriveAddress = { _, _ -> "addr" })
        book.sync()
        book.edit { it.copy(lastSingleSigNumber = 0) }
        val before = storage.text
        storage.failWrite = true
        assertFalse(book.takeAppLock())
        assertEquals(before, storage.text)
    }

    // --- 3b. appLockInForce on real books: never set, off, and no phone key left.

    private val damages = mapOf<String, (Phone, String) -> Unit>(
        "Damaged" to { p, _ -> p.storage.text = "garbage that is not a book" },
        "Newer" to { p, tail -> p.storage.text = p.storage.text.removeSuffix(tail) + "1 9\n" },
        "Unavailable" to { p, _ -> p.storage.unreadable = true },
    )

    /** Boots a launch the way the app does: unlock, then read the book. */
    private suspend fun Phone.coldStart(): Triple<Wallets, SavedVaults, WalletGateState> {
        val (wallets, book) = launch()
        val gate = WalletGateState(wallets)
        if (gate.boot == Boot.Locked) gate.unlock("t")
        book.sync()
        return Triple(wallets, book, gate)
    }

    @Test
    fun aFirstSetupBeforeItsStepIsInForceOnlyWhileTheBookCannotBeRead() = runBlocking {
        val failures = mutableListOf<String>()
        for ((name, damage) in damages) {
            val p = Phone()
            val w = words(3)
            p.goodRecord(p1, w, appLock = false)
            p.seedBook(owner = fp(w), appLock = null)
            run {
                val (wallets, book) = p.coldStart()
                assertNull(book.current.appLock, "$name: the App Lock step was never passed")
                assertFalse(inForce(book, wallets), "$name: not in force while the book reads fine and holds no answer")
            }
            val readable = p.storage.text
            damage(p, "1 0\n")
            val (wallets, book, gate) = p.coldStart()
            if (name != "Unavailable") assertTrue(book.health != VaultsHealth.Ok, "$name: the book is not read as Ok, health=${book.health}")
            if (!inForce(book, wallets)) failures += "$name (boot=${gate.boot::class.simpleName}, health=${book.health})"
            // The book reads again (the damage goes away): the next launch is before the step again, where nothing may cover the words.
            p.storage.unreadable = false
            p.storage.text = readable
            val (later, laterBook) = p.coldStart()
            assertFalse(inForce(laterBook, later), "$name: one bad read does not put it in force for good")
        }
        assertTrue(failures.isEmpty(), "not in force while the book cannot be read: $failures")
    }

    @Test
    fun anOffInTheBookIsInForceWithAndWithoutAnOldKeysFlagAcrossRestartsAndWhenTheBookCannotBeRead() = runBlocking {
        for (flagged in listOf(true, false)) {
            val p = Phone()
            val w = words(3)
            p.goodRecord(p1, w, appLock = flagged)
            p.seedBook(owner = fp(w), appLock = false)
            repeat(3) {
                val (wallets, book) = p.coldStart()
                assertEquals(flagged, recordSaysLock(p), "flagged=$flagged, restart ${it + 1}: the record is as it was")
                assertEquals(false, book.current.appLock, "flagged=$flagged, restart ${it + 1}: the book holds off")
                assertTrue(inForce(book, wallets), "flagged=$flagged, restart ${it + 1}: and it is in force")
            }
            p.storage.text = "garbage that is not a book"
            val (wallets, book) = p.coldStart()
            assertTrue(inForce(book, wallets), "flagged=$flagged: the book cannot be read")
        }
    }

    /** A phone whose last phone key is deleted with a book saved. [appLock] is whether the key's record carries the flag. */
    private suspend fun Phone.lastKeyDeleted(appLock: Boolean) {
        val w = words(3)
        goodRecord(p1, w, appLock = appLock)
        seedBook(owner = fp(w), singleSigs = listOf(sigOf(fp(w))))
        val (wallets, book) = coldStart()
        assertEquals(KeyRemoval.Removed, wallets.removeKey(wallets.at(p1), book, ownerCheck = { true }))
        assertEquals(emptyList(), wallets.listed)
    }

    @Test
    fun aPhoneWithASavedWalletAndNoPhoneKeyLeftHasAppLockInForceAtEveryColdStart() = runBlocking {
        for (flagged in listOf(false, true)) {
            val p = Phone()
            p.lastKeyDeleted(appLock = flagged)
            val seen = mutableListOf<String>()
            repeat(4) {
                val (wallets, book, gate) = p.coldStart()
                assertIs<Boot.Open>(gate.boot, "flagged=$flagged, cold start ${it + 1}")
                assertEquals(0, wallets.listed.size, "no phone key")
                assertEquals(1, book.current.singleSigs.size, "the wallet survived")
                seen += "start ${it + 1}: judged=${book.judged} health=${book.health} book=${book.current.appLock} inForce=${inForce(book, wallets)}"
                assertEquals(true.takeIf { flagged }, book.current.appLock, "flagged=$flagged, cold start ${it + 1}: the flag's answer outlived the key, or there was none")
                assertTrue(inForce(book, wallets), "flagged=$flagged, cold start ${it + 1}. $seen")
            }
            println("APPLOCK_ZERO_KEYS flagged=$flagged $seen")
        }
    }

    @Test
    fun anOffStoredBeforeTheLastKeyWasDeletedIsInForceAfterIt() = runBlocking {
        val p = Phone()
        val w = words(3)
        p.goodRecord(p1, w, appLock = true)
        p.seedBook(owner = fp(w), singleSigs = listOf(sigOf(fp(w))))
        val (wallets, book) = p.coldStart()
        assertTrue(inForce(book, wallets))
        assertTrue(book.editSaved { it.copy(appLock = false) }, "an earlier build stores off")
        assertEquals(KeyRemoval.Removed, wallets.removeKey(wallets.at(p1), book, ownerCheck = { true }))
        assertTrue(inForce(book, wallets), "in the run that deleted the key")
        repeat(3) {
            val (later, laterBook) = p.coldStart()
            assertEquals(false, laterBook.current.appLock)
            assertTrue(inForce(laterBook, later), "at cold start ${it + 1} with no phone key")
        }
    }

    // --- 3c. A held-back guard on a key that installs.

    @Test
    fun aRecordThatClaimsTheFingerprintOfAKeyThatInstallsHoldsItsGuardBackAndOnceTheUserClearsTheFilesPaymentNothingPosts() = runBlocking {
        val p = Phone()
        val good = words(1)
        val f = fp(good)
        val other = UnconfirmedSend(SIGNED_TXID, 2_000L, SIGNED_HEX)
        p.goodRecord(p1, good)
        p.oldRecord(p2, words(2), UnconfirmedSend(TEST_TXID, 1_000L), claimed = f) // words(2) derive another fingerprint, so its install fails
        p.seedBook(f, listOf(sigOf(f)))
        PendingPayments(p.guards).claim(f, other)
        val (wallets, book) = p.coldStart()
        assertEquals(setOf(p2), wallets.unopened.keys, "the claiming record does not install")
        assertTrue(p.guards.text.orEmpty().contains(SIGNED_TXID) && !p.guards.text.orEmpty().contains(TEST_TXID), "the file holds the other payment, not the old one")

        val posts = mutableListOf<String>()
        val singles = singlesFor(wallets, book, posts)
        val chain = singles.chain(singles.all.first { it.fingerprint == f })
        chain.refresh()
        assertEquals(SIGNED_TXID, (chain.unconfirmedSend as? UnconfirmedSend)?.txid, "the file's payment shows first")
        assertEquals(ClearAnswer.Cleared, chain.clearNow(assertNotNull(chain.unconfirmedSend)), "the user clears it")

        assertEquals(TEST_TXID, (chain.unconfirmedSend as? UnconfirmedSend)?.txid, "the held guard shows in its place")
        assertTrue(p.guards.text.orEmpty().contains(TEST_TXID), "and it moved into the file now that the file could take it")
        val prepared = chain.prepare(10_000, 5, "tb1qdest")
        val posted = chain.post(formOf("tb1qdest", 10_000)) != null
        assertFalse(prepared && posted, "no payment goes while the old payment may be out")
        assertEquals(0, posts.size, "nothing reached the network")
        assertEquals(EARLIER_UNSETTLED, chain.lastError)

        val again = sendOnce(wallets, book, f)
        assertEquals(0, again.posts, "a fresh wallet object of the same key does not pay either, $again")
        assertEquals(TEST_TXID, again.shownGuard)
    }

    @Test
    fun aHeldGuardTheFileStillCannotTakeIsShownCannotBeClearedAndNothingPosts() = runBlocking {
        val p = Phone()
        val good = words(1)
        val f = fp(good)
        val held = UnconfirmedSend(TEST_TXID, 1_000L)
        p.goodRecord(p1, good)
        p.oldRecord(p2, words(2), held, claimed = f)
        p.seedBook(f, listOf(sigOf(f)))
        p.guards.failWrite = true
        val (wallets, book) = p.coldStart()
        assertEquals(setOf(p2), wallets.unopened.keys)
        assertNull(p.guards.text, "the file took nothing")

        val session = wallets.at(p1).session
        assertEquals(TEST_TXID, (session.unconfirmedSend() as? UnconfirmedSend)?.txid, "the session sees the held guard")
        assertEquals(held, stopsANewPayment(session, p.guards), "a new payment of the key cannot go")
        assertFalse(session.clearUnconfirmedSend(held), "the held guard does not clear while the file cannot take it")
        assertNull(p.guards.text, "and the file still holds nothing")

        val posts = mutableListOf<String>()
        val singles = singlesFor(wallets, book, posts)
        val chain = singles.chain(singles.all.first { it.fingerprint == f })
        chain.refresh()
        assertEquals(TEST_TXID, (chain.unconfirmedSend as? UnconfirmedSend)?.txid, "the wallet shows it")
        assertEquals(ClearAnswer.NotSaved, chain.clearNow(held), "the wallet cannot clear it")
        assertEquals(TEST_TXID, (chain.unconfirmedSend as? UnconfirmedSend)?.txid, "it still shows after the refused clear")
        val prepared = chain.prepare(10_000, 5, "tb1qdest")
        val posted = chain.post(formOf("tb1qdest", 10_000)) != null
        assertFalse(prepared && posted)
        assertEquals(0, posts.size, "nothing reached the network")
        assertEquals(StoreProbe.Present, p.shelf.places.getValue(p2).probe, "the record that holds the guard is still there")
    }

    // --- 4. MV3 books written by the previous code and by this one.

    /** The text of a book with no App Lock value, whose last field is the App Lock code, with the code [code]. */
    private fun textWithCode(code: Int): String {
        val storage = FakeVaultsStorage()
        SavedVaults(storage, KeyNetwork.TEST, owners = { VaultOwners(listOf("device"), everyPlaceOpened = true) }, deriveAddress = { _, _ -> "addr" })
            .apply { sync(); edit { it.copy(lastSingleSigNumber = 4) } }
        val text = storage.text
        assertTrue(text.endsWith("1 0\n"), "no value is code 0 at the end of the text")
        return text.removeSuffix("1 0\n") + "${code.toString().length} $code\n"
    }

    private fun openedWith(text: String): Pair<SavedVaults, FakeVaultsStorage> {
        val storage = FakeVaultsStorage(text)
        return SavedVaults(storage, KeyNetwork.TEST, owners = { VaultOwners(listOf("device"), everyPlaceOpened = true) }, deriveAddress = { _, _ -> "addr" }).apply { sync() } to storage
    }

    @Test
    fun anMv3BookTheEarlierCodeWroteReadsCodeZeroAsUnsetAndCodeOneAsOn() {
        for ((code, expected) in listOf<Pair<Int, Boolean?>>(0 to null, 1 to true)) {
            val (book, storage) = openedWith(textWithCode(code))
            assertEquals(VaultsHealth.Ok, book.health, "code $code")
            assertEquals(expected, book.current.appLock, "code $code")
            assertEquals(4, book.current.lastSingleSigNumber, "code $code: the rest of the book is as written")
            assertEquals(textWithCode(code), storage.text, "code $code: opening writes nothing")
        }
    }

    @Test
    fun anMv3BookWithCodeTwoReadsAsOffAndWritesBackAsTwo() {
        val (book, storage) = openedWith(textWithCode(2))
        assertEquals(VaultsHealth.Ok, book.health)
        assertEquals(false, book.current.appLock)
        book.edit { it.copy(lastSingleSigNumber = 5) }
        assertTrue(storage.text.endsWith("1 2\n"), "off is written as code 2")
        assertEquals(false, openedWith(storage.text).first.current.appLock)
    }

    @Test
    fun everyValueRoundTripsThroughTheBookText() {
        for (value in listOf(null, true, false)) {
            val storage = FakeVaultsStorage()
            SavedVaults(storage, KeyNetwork.TEST, owners = { VaultOwners(listOf("device"), everyPlaceOpened = true) }, deriveAddress = { _, _ -> "addr" })
                .apply { sync(); edit { it.copy(lastSingleSigNumber = 1, appLock = value) } }
            assertEquals(value, openedWith(storage.text).first.current.appLock, "value=$value")
            assertTrue(storage.text.endsWith("1 ${when (value) { null -> 0; true -> 1; false -> 2 }}\n"), "value=$value")
        }
    }

    @Test
    fun anUnknownAppLockCodeReadsAsNewerAndTheStoredTextIsNeverRewritten() {
        for (code in listOf(3, 4, 9, 42, 100)) {
            val text = textWithCode(code)
            val (book, storage) = openedWith(text)
            assertEquals(VaultsHealth.Newer, book.health, "code $code")
            val saved = book.editSaved { it.copy(appLock = true) }
            assertFalse(saved, "code $code: a book a newer app wrote is not overwritten")
            assertEquals(text, storage.text, "code $code")
            assertEquals(0, storage.deletes, "code $code")
        }
    }

    @Test
    fun aDamagedAppLockFieldIsDamagedNotNewer() {
        val text = textWithCode(0).removeSuffix("1 0\n") + "1 x\n"
        assertEquals(VaultsHealth.Damaged, openedWith(text).first.health)
    }
}

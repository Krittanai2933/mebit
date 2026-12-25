package com.mebit.app.data

import com.mebit.app.EraseResult
import com.mebit.app.EveryRead
import com.mebit.app.Marker
import com.mebit.app.Place
import com.mebit.app.ReadResult
import com.mebit.app.SecureShelf
import com.mebit.app.SecureStore
import com.mebit.app.StoreProbe
import com.mebit.app.VaultsProbe
import com.mebit.app.VaultsStorage
import com.mebit.app.Why
import com.mebit.app.WriteMode
import com.mebit.app.WriteResult
import com.mebit.app.navigation.Boot
import com.mebit.app.navigation.WalletGateState
import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.WalletKind
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val JADE_KEY = "cccc3333"
private const val TREZOR_KEY = "dddd4444"

/** What a removed passcode does to everything saved under it. */
private enum class Copies {
    /** They stay and never open again, until the phone restarts (iPhone 15, iOS 27.0.1, 24 Dec 2026). */
    Stay,

    /** They are gone, as after that restart. */
    Go,
}

/**
 * An iPhone's key store over [files]. Removing the passcode kills every saved copy ([dead]). A dead copy stays, is never read again, stops a
 * Create (its add answers errSecNotAvailable) and gives way to a Replace. A probe asks every account by name, so one copy that opens is Present.
 */
private class IphoneShelf(private val files: FakeShelf) : SecureShelf {
    override val network get() = files.network
    val dead = mutableSetOf<Place>()
    var passcode = true

    /** Why the probe cannot answer now, or null when it can. */
    var cannotAnswer: Why? = null

    fun held(place: Place) = files.places.getValue(place).probe == StoreProbe.Present

    fun writes() = files.places.values.sumOf { it.writes.size }

    override fun store(place: Place): SecureStore = object : SecureStore by files.store(place) {
        override fun probe(): StoreProbe = when {
            cannotAnswer != null -> StoreProbe.Unavailable(cannotAnswer!!)
            !passcode -> StoreProbe.Unavailable(Why.TryLater)
            Place.all.any { held(it) && it !in dead } -> StoreProbe.Present
            dead.isNotEmpty() -> StoreProbe.KeyGone
            else -> StoreProbe.Empty
        }

        override suspend fun read(reason: String): ReadResult = if (place in dead) ReadResult.KeyGone else files.store(place).read(reason)

        override fun write(bytes: ByteArray, mode: WriteMode): WriteResult = when {
            !passcode -> WriteResult.Unavailable(Why.NoScreenLock)
            place in dead && mode == WriteMode.Create -> WriteResult.Unavailable(Why.Other)
            else -> files.store(place).write(bytes, mode).also { if (it is WriteResult.Written) dead -= place }
        }

        override fun erase(): EraseResult = files.store(place).erase().also { if (it is EraseResult.Erased) dead -= place }
    }

    override suspend fun readEvery(reason: String): EveryRead = when (val r = files.readEvery(reason)) {
        is EveryRead.Refused -> r
        is EveryRead.Found -> EveryRead.Found(r.places.mapValues { (place, read) -> if (place in dead) ReadResult.KeyGone else read })
    }

    override fun eraseEvery(): Boolean = files.eraseEvery().also { if (it) dead.clear() }
}

/** An iPhone whose passcode can be turned off and on under the app, wired as WalletGate wires it. */
private class Iphone {
    lateinit var keys: IphoneShelf
        private set
    val phone = NamedPhone { IphoneShelf(it).also { shelf -> keys = shelf } }
    val book get() = phone.book

    fun passcodeOff(copies: Copies = Copies.Stay) {
        keys.passcode = false
        keys.dead += Place.all.filter(keys::held)
        book.dead = book.text.isNotEmpty()
        book.cannotAnswer = Why.NoScreenLock
        if (copies == Copies.Go) restarts()
    }

    fun passcodeOn() {
        keys.passcode = true
        book.cannotAnswer = null
    }

    fun passcodeCycled(copies: Copies = Copies.Stay) {
        passcodeOff(copies)
        passcodeOn()
    }

    /** The phone restarts, which is when iOS deletes the dead copies. */
    fun restarts() {
        keys.dead.forEach { phone.shelf.places.getValue(it).osDeletes() }
        keys.dead.clear()
        if (book.dead) book.text = ""
        book.dead = false
    }

    /** A cold start up to where it stops: a screen that asks nothing, or past the owner check. */
    suspend fun coldStart(): Pair<NamedApp, WalletGateState> {
        val app = NamedApp(phone)
        val gate = WalletGateState(app.wallets)
        if (gate.boot == Boot.Locked) gate.unlock("test")
        return app to gate
    }

    /** Two phone keys unless [phoneKeys] says none, a Jade and a Safe 7 key, a wallet of every kind they allow, and App Lock at [appLock]. */
    suspend fun filled(phoneKeys: Int = 2, appLock: Boolean? = true): NamedApp {
        val app = phone.open()
        for (n in 1..phoneKeys) app.importKey(n)
        app.addDeviceKey(WalletKind.JADE, JADE_KEY)
        app.addDeviceKey(WalletKind.TREZOR_SAFE7, TREZOR_KEY)
        if (phoneKeys > 0) {
            app.addVault()
            app.addSingleSig(app.wallets.listed.first().session.fingerprint)
        }
        app.addHardware(WalletKind.JADE, JADE_KEY)
        app.addHardware(WalletKind.TREZOR_SAFE7, TREZOR_KEY)
        app.book.edit { it.copy(appLock = appLock) }
        assertTrue(book.text.isNotEmpty(), "the book is on the phone")
        return app
    }
}

private fun NamedApp.fingerprints() = wallets.listed.map { it.session.fingerprint }

/**
 * What WalletGate does when the app returns to a phone with a passcode: up to six tries, ended by the first that leaves nothing owed.
 * [before] runs ahead of each try. Answers how many tries it took.
 */
private fun NamedApp.gateReturns(before: (Int) -> Unit = {}): Int {
    repeat(6) { i ->
        before(i + 1)
        val keysOwed = wallets.lockRead(lockPresent = true)
        book.sync()
        if (!keysOwed && !book.savePending) return i + 1
    }
    return 6
}

/** GitHub issue #151: the passcode is turned off and set again while the app is in memory. */
class BookAfterLockCycleTest {
    private suspend fun assertEverythingOpensLater(iphone: Iphone, app: NamedApp, before: VaultBook, keys: List<String>, case: String) {
        assertEquals(before, app.book.current, "$case: this run still shows every wallet")
        assertEquals(VaultsHealth.Ok, app.book.health, case)
        for (restarted in listOf(false, true)) {
            if (restarted) iphone.restarts()
            val later = iphone.phone.open()
            assertEquals(keys, later.fingerprints(), "$case, phone restarted=$restarted: the phone keys")
            assertEquals(before, later.book.current, "$case, phone restarted=$restarted: the wallets, device keys and App Lock")
        }
    }

    @Test
    fun everyKeyAndWalletOpensAfterTheCycleHoweverItWasSeen(): Unit = runBlocking {
        for (copies in Copies.entries) for (offSeen in listOf(false, true)) for (syncFirst in listOf(false, true)) for (phoneKeys in 0..2) {
            val case = "copies=$copies, offSeen=$offSeen, syncFirst=$syncFirst, phoneKeys=$phoneKeys"
            val iphone = Iphone()
            val app = iphone.filled(phoneKeys)
            val before = app.book.current
            val keys = app.fingerprints()

            iphone.passcodeOff(copies)
            if (offSeen) {
                app.wallets.lockRead(lockPresent = false)
                app.book.sync()
            }
            iphone.passcodeOn()
            // WalletGate's tries and NavGraph's ON_START sync run in either order.
            if (syncFirst) app.book.sync()
            assertEquals(1, app.gateReturns(), "$case: nothing is owed after one try")
            assertEverythingOpensLater(iphone, app, before, keys, case)
        }
    }

    @Test
    fun aSecondCycleIsSurvivedAsTheFirst(): Unit = runBlocking {
        for (copies in Copies.entries) {
            val iphone = Iphone()
            val app = iphone.filled()
            val before = app.book.current
            val keys = app.fingerprints()
            repeat(3) {
                iphone.passcodeCycled(copies)
                app.gateReturns()
            }
            assertEverythingOpensLater(iphone, app, before, keys, "$copies")
        }
    }

    @Test
    fun aBookThatCannotBeSavedAtOnceIsOwedUntilItIs(): Unit = runBlocking {
        for (copies in Copies.entries) for (phoneKeys in listOf(0, 2)) {
            val case = "copies=$copies, phoneKeys=$phoneKeys"
            val iphone = Iphone()
            val app = iphone.filled(phoneKeys)
            val before = app.book.current
            val keys = app.fingerprints()
            iphone.passcodeCycled(copies)
            iphone.book.failWrite = true
            app.wallets.lockRead(lockPresent = true)
            app.book.sync()
            assertTrue(app.book.savePending, "$case: the gate must try again")
            assertEquals(VaultsHealth.SaveFailed, app.book.health, "$case: and the notice says so")
            assertEquals(before, app.book.current, "$case: nothing leaves the screens")

            val tries = app.gateReturns(before = { if (it == 4) iphone.book.failWrite = false })
            assertEquals(4, tries, "$case: the tries go on until the save works and end there")
            assertFalse(app.book.savePending, case)
            assertEverythingOpensLater(iphone, app, before, keys, case)
        }
    }

    @Test
    fun aBookNeverSavedInOneReturnIsSavedInTheNext(): Unit = runBlocking {
        val iphone = Iphone()
        val app = iphone.filled()
        val before = app.book.current
        val keys = app.fingerprints()
        iphone.passcodeCycled()
        iphone.book.failWrite = true
        assertEquals(6, app.gateReturns(), "every try of this return failed")
        iphone.book.failWrite = false
        assertEquals(1, app.gateReturns())
        assertEverythingOpensLater(iphone, app, before, keys, "next return")
    }

    @Test
    fun aHealthyPhoneIsNeverWrittenAtAReturn(): Unit = runBlocking {
        for (phoneKeys in listOf(0, 2)) {
            val iphone = Iphone()
            val app = iphone.filled(phoneKeys)
            val writes = iphone.keys.writes() to iphone.book.writes
            repeat(3) { assertEquals(1, app.gateReturns(), "phoneKeys=$phoneKeys") }
            assertEquals(writes, iphone.keys.writes() to iphone.book.writes, "phoneKeys=$phoneKeys")
        }
    }

    @Test
    fun aStoreThatCannotAnswerNowCausesNoWrite(): Unit = runBlocking {
        for (why in Why.entries) for (phoneKeys in listOf(0, 2)) {
            val case = "$why, phoneKeys=$phoneKeys"
            val iphone = Iphone()
            val app = iphone.filled(phoneKeys)
            val writes = iphone.keys.writes() to iphone.book.writes
            val text = iphone.book.text
            iphone.keys.cannotAnswer = why
            iphone.book.cannotAnswer = why
            repeat(2) { assertEquals(6, app.gateReturns(), "$case: a return asks six times and stops") }
            assertFalse(app.wallets.savesPending, "$case: no save is owed on a guess")
            assertEquals(VaultsHealth.Ok, app.book.health, "$case: and no notice says that one failed")
            iphone.keys.cannotAnswer = null
            iphone.book.cannotAnswer = null
            assertEquals(1, app.gateReturns(), "$case: the first answer ends the tries")
            assertFalse(app.book.savePending, case)
            assertEquals(writes, iphone.keys.writes() to iphone.book.writes, "$case: a healthy copy was written")
            assertEquals(text, iphone.book.text, case)
        }
    }

    @Test
    fun aListTheStoreCouldNotAnswerForIsAskedAgainInTheSameReturn(): Unit = runBlocking {
        for (copies in Copies.entries) for (phoneKeys in listOf(0, 2)) for (why in Why.entries) for (answersAt in 2..6) {
            val case = "copies=$copies, phoneKeys=$phoneKeys, $why, answers at try $answersAt"
            val iphone = Iphone()
            val app = iphone.filled(phoneKeys)
            val before = app.book.current
            val keys = app.fingerprints()
            iphone.passcodeCycled(copies)
            iphone.book.cannotAnswer = why
            val writes = iphone.book.writes
            val tries = app.gateReturns(before = { if (it == answersAt) iphone.book.cannotAnswer = null })
            assertEquals(answersAt, tries, case)
            assertEquals(writes + 1, iphone.book.writes, "$case: one write")
            assertFalse(app.book.savePending, case)
            assertEverythingOpensLater(iphone, app, before, keys, case)
        }
    }

    @Test
    fun aSilentStoreNeverWritesABookThatIsEmptyDamagedOrNewer(): Unit = runBlocking {
        val spoils = listOf<Pair<String, (String) -> String>>("damaged" to { it.dropLast(8) }, "newer" to { it.replaceFirst(Regex("^MV\\d+"), "MV99") }, "empty" to { "" })
        for ((case, spoil) in spoils) {
            val iphone = Iphone()
            if (case == "empty") iphone.phone.open() else iphone.filled(0)
            iphone.book.text = spoil(iphone.book.text)
            val text = iphone.book.text
            val writes = iphone.book.writes
            val app = iphone.phone.open()
            iphone.book.cannotAnswer = Why.TryLater
            assertEquals(6, app.gateReturns(), case)
            iphone.book.cannotAnswer = null
            assertEquals(1, app.gateReturns(), case)
            assertEquals(writes, iphone.book.writes, case)
            assertEquals(text, iphone.book.text, case)
        }
    }

    @Test
    fun anEmptyBookIsNeverWritten(): Unit = runBlocking {
        for (copies in Copies.entries) {
            val iphone = Iphone()
            val app = iphone.phone.open()
            assertEquals(1, app.gateReturns(), "$copies: a phone with nothing on it")
            app.wallets.beginAdd()!!.session.restoreFromWords(wordsOfKey(1), "", accepted = true) // a key with no name and no wallet leaves the book empty
            app.book.sync()
            assertEquals(VaultBook(), app.book.current, "$copies: the case this test is about")
            iphone.passcodeCycled(copies)
            app.gateReturns()
            assertEquals(0, iphone.book.writes, "$copies")
            assertEquals("", iphone.book.text, "$copies")
            assertEquals(listOf(fingerprintOfKey(wordsOfKey(1))), iphone.phone.open().fingerprints(), "$copies: the key itself is saved again")
        }
    }

    @Test
    fun whatTheUserDeletedStaysDeletedAfterTheCycle(): Unit = runBlocking {
        for (copies in Copies.entries) for (cycledFirst in listOf(false, true)) {
            val case = "copies=$copies, cycledFirst=$cycledFirst"
            val iphone = Iphone()
            val app = iphone.filled()
            if (cycledFirst) iphone.passcodeCycled(copies)
            val first = app.wallets.listed.first()
            assertEquals(KeyRemoval.Removed, app.wallets.removeKey(first, app.book, { true }), case)
            assertTrue(app.book.editSaved { it.copy(vaults = emptyList(), singleSigs = emptyList(), hardware = it.hardware.take(1)) }, case)
            assertEquals(KeyRemoval.Removed, app.keyring.tryDelete(app.book.current.keys.last().id) { true }, case)
            val left = app.book.current
            val keys = app.fingerprints()
            if (!cycledFirst) iphone.passcodeCycled(copies)
            app.gateReturns()

            val later = iphone.phone.open()
            assertEquals(left, later.book.current, case)
            assertEquals(1, later.fingerprints().size, case)
            assertEquals(keys, later.fingerprints(), case)
        }
    }

    @Test
    fun aForgetOnTheRecoveryScreenIsFinal(): Unit = runBlocking {
        for (phoneKeys in listOf(0, 2)) {
            val case = "phoneKeys=$phoneKeys"
            val iphone = Iphone()
            iphone.filled(phoneKeys)
            iphone.passcodeCycled()
            val (app, gate) = iphone.coldStart()
            assertIs<Boot.Broken>(gate.boot, case)
            gate.forget("test")
            assertEquals(Boot.Onboarding, gate.boot, case)
            val writes = iphone.book.writes
            repeat(2) { app.gateReturns() }
            assertEquals("", iphone.book.text, "$case: the book is gone")
            assertEquals(writes, iphone.book.writes, "$case: and never written back")
            assertTrue(Place.all.none(iphone.keys::held), "$case: no key is left")
            assertEquals(Boot.Onboarding, iphone.coldStart().second.boot, case)

            // The words come in again where a dead copy was.
            app.importKey(1)
            assertEquals(listOf(fingerprintOfKey(wordsOfKey(1))), iphone.phone.open().fingerprints(), "$case: the key imported after the Forget")
        }
    }

    @Test
    fun aDamagedOrNewerBookIsNeverWrittenOver(): Unit = runBlocking {
        val spoiled = listOf<Pair<VaultsHealth, (String) -> String>>(
            VaultsHealth.Damaged to { it.dropLast(8) },
            VaultsHealth.Newer to { it.replaceFirst(Regex("^MV\\d+"), "MV99") },
        )
        for ((health, spoil) in spoiled) for (copies in Copies.entries) {
            val case = "$health, copies=$copies"
            val iphone = Iphone()
            iphone.filled()
            iphone.book.text = spoil(iphone.book.text)
            val text = iphone.book.text
            val writes = iphone.book.writes
            val app = iphone.phone.open()
            assertEquals(health, app.book.health, case)
            app.gateReturns()
            iphone.passcodeCycled(copies)
            assertEquals(1, app.gateReturns(), "$case: the gate does not try for ever")
            app.book.edit { it.copy(appLock = false) }
            app.gateReturns()
            assertEquals(writes, iphone.book.writes, case)
            assertEquals(if (copies == Copies.Stay) text else "", iphone.book.text, case)
            assertEquals(health, app.book.health, case)
        }
    }

    @Test
    fun aColdStartOnDeadCopiesAloneShowsTheRecoveryScreen(): Unit = runBlocking {
        val cases = mapOf(
            "keys and book" to { i: Iphone -> runBlocking { i.filled(2) } },
            "keys only" to { i -> runBlocking { i.phone.open().also { it.importKey(1) }.also { i.book.delete() } } },
            "book only" to { i -> runBlocking { i.filled(0) } },
        )
        for ((case, fill) in cases) {
            val iphone = Iphone()
            fill(iphone)
            iphone.passcodeCycled()
            val sheets = iphone.phone.shelf.sheets
            val text = iphone.book.text
            repeat(2) {
                val (app, gate) = iphone.coldStart()
                assertEquals(Cause.KeyGone, assertIs<Boot.Broken>(gate.boot, "$case: not a try later").cause, case)
                app.gateReturns()
            }
            assertEquals(sheets, iphone.phone.shelf.sheets, "$case: no owner check for copies nobody can open")
            assertEquals(text, iphone.book.text, "$case: a cold start erases nothing")
            iphone.restarts()
            assertEquals(Boot.Onboarding, iphone.coldStart().second.boot, "$case: once iOS deleted them, Welcome")
        }
    }

    // The probe can say Present and the read find dead copies only, when the passcode goes between them.
    @Test
    fun aBookThatDiedNeverCountsAsAProvenOwner(): Unit = runBlocking {
        for (phoneKeys in listOf(0, 1)) {
            val iphone = Iphone()
            iphone.filled(phoneKeys)
            val app = NamedApp(iphone.phone)
            assertEquals(StoreProbe.Present, app.wallets.start().probe)
            assertNull(app.wallets.proveOwner("test"), "phoneKeys=$phoneKeys: a book that opens is the owner's")
            iphone.passcodeCycled()
            assertEquals(Cause.KeyGone, assertIs<Every.Broken>(app.wallets.proveOwner("test"), "phoneKeys=$phoneKeys").cause)
            assertEquals(Cause.KeyGone, assertIs<Every.Broken>(app.wallets.unlockEvery("test"), "phoneKeys=$phoneKeys").cause)
        }
    }

    @Test
    fun aLockedForgetThatFindsOnlyDeadCopiesErasesNothingBeforeTheSecondConfirm(): Unit = runBlocking {
        val iphone = Iphone()
        iphone.filled()
        val app = NamedApp(iphone.phone)
        val gate = WalletGateState(app.wallets)
        assertEquals(Boot.Locked, gate.boot)
        iphone.passcodeCycled()
        gate.forget("test")
        assertEquals(Cause.KeyGone, assertIs<Boot.Broken>(gate.boot).cause)
        assertTrue(iphone.book.text.isNotEmpty() && Place.all.any(iphone.keys::held), "the recovery screen comes first")
    }

    @Test
    fun aGoodBookBesideDeadKeysOpensTheAppAndKeepsEveryWallet(): Unit = runBlocking {
        val iphone = Iphone()
        val before = iphone.filled().book.current
        iphone.passcodeCycled()
        iphone.book.dead = false
        val text = iphone.book.text
        val (app, gate) = iphone.coldStart()
        assertIs<Boot.Open>(gate.boot)
        app.gateReturns()
        assertEquals(before, app.book.current)
        assertEquals(emptyList(), app.fingerprints())
        assertEquals(listOf(Cause.KeyGone, Cause.KeyGone), app.wallets.brokenKeys.map { it.cause })
        assertEquals(text, iphone.book.text, "the good book is left as it is")
        // A dead key can be removed, and its words imported again.
        val broken = app.wallets.brokenKeys.map { it.place }
        broken.forEach { assertEquals(KeyRemoval.Removed, app.wallets.removeBrokenKey(it, app.book, { true })) }
        app.importKey(1)
        assertEquals(listOf(fingerprintOfKey(wordsOfKey(1))), iphone.phone.open().fingerprints())
        assertEquals(before.vaults, iphone.phone.open().book.current.vaults)
    }

    @Test
    fun goodKeysBesideADeadBookOpenAndTheBookSavesAgainOnceIosDeletedTheDeadOne(): Unit = runBlocking {
        val iphone = Iphone()
        val keys = iphone.filled().fingerprints()
        iphone.book.dead = true
        val dead = iphone.book.text
        val deletes = iphone.book.deletes
        val app = iphone.phone.open()
        assertEquals(keys, app.fingerprints())
        val tries = app.gateReturns()
        assertEquals(1, tries, "nothing this run read is owed, so the gate does not keep trying")
        assertEquals(dead, iphone.book.text, "a book this run never read is not replaced")
        assertEquals(deletes, iphone.book.deletes)
        assertFalse(app.book.judged, "it may hold a wallet that needs a key, so nothing is removed on it")
        assertTrue(app.wallets.appLockInForce(app.book), "and App Lock stays on")

        iphone.restarts()
        val later = iphone.phone.open()
        assertEquals(keys, later.fingerprints())
        assertTrue(later.book.judged)
        later.addDeviceKey(WalletKind.JADE, JADE_KEY)
        assertEquals(1, iphone.phone.open().book.current.keys.size)
    }

    @Test
    fun appLockStaysAsTheUserLeftIt(): Unit = runBlocking {
        for (copies in Copies.entries) for (appLock in listOf(null, false, true)) for (phoneKeys in listOf(0, 1)) {
            val case = "copies=$copies, appLock=$appLock, phoneKeys=$phoneKeys"
            val iphone = Iphone()
            val app = iphone.filled(phoneKeys, appLock)
            val inForce = app.wallets.appLockInForce(app.book)
            iphone.passcodeCycled(copies)
            app.gateReturns()
            assertEquals(inForce, app.wallets.appLockInForce(app.book), case)
            val later = iphone.phone.open()
            assertEquals(appLock, later.book.current.appLock, case)
            assertEquals(inForce, later.wallets.appLockInForce(later.book), case)
        }
    }

    @Test
    fun theMarkerStillSaysTheWalletsAreKept(): Unit = runBlocking {
        val iphone = Iphone()
        val app = iphone.filled()
        iphone.passcodeCycled()
        app.gateReturns()
        iphone.phone.open()
        assertEquals(Marker.Kept, iphone.phone.shelf.marker)
    }

    /** A store where another thread's [between] lands after the probe answered and before the sync goes on. */
    private class SlowProbe(private val inner: FakeVaultsStorage) : VaultsStorage by inner {
        var between: () -> Unit = {}

        override fun probe(): VaultsProbe = inner.probe().also {
            val run = between
            between = {}
            run()
        }
    }

    @Test
    fun aChangeBetweenTheProbeAndTheSyncIsNeverLostOrUndone(): Unit = runBlocking {
        val key = SavedKey("key_1_abcd0123", "Jade", "abcd0123", "tpub-a", "m/48'/1'/0'/2'", KeySourceLabel.Jade, verified = true)
        val other = key.copy(id = "key_2_0123abcd", fingerprint = "0123abcd")
        for (dead in listOf(true, false)) {
            for ((case, change, expected) in listOf<Triple<String, (SavedVaults) -> Unit, List<SavedKey>>>(
                Triple("added", { it.edit { b -> b.copy(keys = b.keys + other) } }, listOf(key, other)),
                Triple("removed", { assertTrue(it.editSaved { b -> b.copy(keys = emptyList()) }) }, emptyList()),
            )) {
                val inner = FakeVaultsStorage()
                val storage = SlowProbe(inner)
                fun open() = SavedVaults(storage, KeyNetwork.TEST, owners = { VaultOwners(listOf(TEST_CHECK), everyPlaceOpened = true) }).apply { sync() }
                val book = open()
                book.edit { it.copy(keys = listOf(key)) }
                if (dead) inner.dead = true else inner.text = ""
                storage.between = { change(book) }
                book.sync()
                assertEquals(expected, book.current.keys, "$case, dead=$dead")
                assertEquals(expected, open().current.keys, "$case, dead=$dead: after a restart")
            }
        }
    }
}

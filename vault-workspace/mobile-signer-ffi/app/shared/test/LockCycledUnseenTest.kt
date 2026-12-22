package com.mebit.app.data

import com.mebit.app.EveryRead
import com.mebit.app.Place
import com.mebit.app.ReadResult
import com.mebit.app.SecureShelf
import com.mebit.app.SecureStore
import com.mebit.app.StoreProbe
import com.mebit.app.Why
import com.mebit.app.WriteMode
import com.mebit.app.WriteResult
import com.mebit.ffi.signer.AddressType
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

private enum class Os { Android, Ios }

/**
 * The secret store of a phone whose screen lock can be removed and set again ([cycleLock]), over [files]. Android keeps the files, sealed to
 * a Keystore key that is gone. A write then starts a new key and answers TryLater until that key is ready ([keyReady]), as making one takes
 * the phone a moment. iOS deletes the items and stores again at once. [unavailable] makes the probe unable to answer.
 * The probe keeps the store's promise, that Present means every copy on the phone opens. How the Android store keeps it, over a real
 * Keystore, no JVM test can show.
 */
private class LockableShelf(val files: FakeShelf, private val os: Os) : SecureShelf {
    override val network get() = files.network
    private var key: Int? = 1
    private var keysMade = 1
    private var making = false
    private val sealedTo = mutableMapOf<Place, Int?>()
    var unavailable: Why? = null
    var probes = 0
        private set

    /** Runs after a Forget erased everything and before the app hears of it. */
    var onErasedEvery: () -> Unit = {}

    fun cycleLock() {
        if (os == Os.Ios) files.places.values.forEach { it.osDeletes() } else key = null
    }

    fun keyReady() {
        if (making) key = ++keysMade
        making = false
    }

    private fun held(place: Place) = files.places.getValue(place).probe == StoreProbe.Present

    override fun store(place: Place): SecureStore = object : SecureStore by files.store(place) {
        override fun probe(): StoreProbe {
            probes++
            return unavailable?.let { StoreProbe.Unavailable(it) } ?: when {
                Place.all.none(::held) -> StoreProbe.Empty
                Place.all.any { held(it) && sealedTo[it] != key } -> StoreProbe.KeyGone
                else -> StoreProbe.Present
            }
        }

        override suspend fun read(reason: String): ReadResult = opened(place, files.store(place).read(reason))

        override fun write(bytes: ByteArray, mode: WriteMode): WriteResult {
            val sealing = key
            if (sealing == null) {
                making = true
                return WriteResult.Unavailable(Why.TryLater)
            }
            return files.store(place).write(bytes, mode).also { if (it is WriteResult.Written) sealedTo[place] = sealing }
        }
    }

    private fun opened(place: Place, read: ReadResult): ReadResult = when {
        read !is ReadResult.Bytes || sealedTo[place] == key -> read
        key == null -> ReadResult.KeyGone
        else -> ReadResult.Unreadable
    }

    override suspend fun readEvery(reason: String): EveryRead = when (val r = files.readEvery(reason)) {
        is EveryRead.Refused -> r
        is EveryRead.Found -> EveryRead.Found(r.places.mapValues { (place, read) -> opened(place, read) })
    }

    override fun eraseEvery(): Boolean = files.eraseEvery().also { onErasedEvery() }
}

/** GitHub issue #29, when the lock was removed and set again and nothing told the app: the store alone knows that its copies are dead. */
class LockCycledUnseenTest {
    /** Phone keys 1 and 2, both saved, with a Jade and a Safe 7 key. */
    private class Rig(val os: Os) {
        lateinit var lockable: LockableShelf
            private set
        val phone = NamedPhone { LockableShelf(it, os).also { shelf -> lockable = shelf } }
        lateinit var app: NamedApp
        lateinit var first: OpenWallet
        lateinit var second: OpenWallet

        suspend fun start() = apply {
            app = phone.open()
            app.addDeviceKey(WalletKind.JADE, JADE_KEY)
            app.addDeviceKey(WalletKind.TREZOR_SAFE7, TREZOR_KEY)
            first = app.wallets.at(app.importKey(1).place)
            second = app.wallets.at(app.importKey(2).place)
        }

        fun file(w: OpenWallet) = phone.shelf.places.getValue(w.place)

        fun writes() = phone.shelf.places.values.sumOf { it.writes.size }

        fun picks(w: OpenWallet) = listOf(w.session.fingerprint, JADE_KEY, TREZOR_KEY).map { fp -> app.keyring.keys.single { it.fingerprint == fp } }

        fun refuseSaves(why: Why?) = phone.shelf.places.values.forEach { it.write = why?.let { w -> WriteResult.Unavailable(w) } }

        suspend fun addOneKey(w: OpenWallet) = app.singleSigs.add(AddressType.NATIVE_SEGWIT, app.accountKey(w.session.fingerprint, AddressType.NATIVE_SEGWIT))
    }

    private suspend fun rig(os: Os) = Rig(os).start()

    /** Every wallet of the book has its phone keys, all of which open after a restart. */
    private suspend fun assertEveryKeyOpensLater(rig: Rig, case: String) {
        val later = rig.phone.open()
        assertEquals(listOf(rig.first, rig.second).map { it.session.fingerprint }, later.wallets.listed.map { it.session.fingerprint }, "$case: the phone keys after a restart")
        assertEquals(rig.app.book.current.vaults, later.book.current.vaults, case)
        later.book.current.vaults.forEach { assertEquals(emptySet(), deletedKeys(it, later.wallets.wholeKeyring(later.book)), case) }
        later.singleSigs.all.forEach { assertIs<PhoneKeyLink.Present>(later.singleSigs.keyLink(it), case) }
    }

    @Test
    fun theTapFindsTheDeadCopiesAndSavesEveryKeyAgainBeforeTheWalletIsMade(): Unit = runBlocking {
        for (os in Os.entries) {
            for (returned in listOf(false, true)) {
                for (oneKey in listOf(false, true)) {
                    val case = "$os, returned=$returned, oneKey=$oneKey"
                    val rig = rig(os)
                    val draft = rig.app.wizard()
                    val plan = rig.app.planOf(rig.picks(rig.second), draft)
                    rig.lockable.cycleLock()
                    if (returned) rig.app.wallets.lockRead(lockPresent = true)
                    if (returned) rig.lockable.keyReady()

                    // Android needs a moment for its new key, so the first tap of an app that never stopped is refused.
                    if (os == Os.Android && !returned) {
                        if (oneKey) assertEquals(SingleSigAdd.KeyNotSaved, rig.addOneKey(rig.second), case) else assertEquals(VaultCreate.KeyNotSaved(rig.second), draft.create(plan), case)
                        assertEquals(emptyList(), rig.app.book.current.vaults, case)
                        assertEquals(emptyList(), rig.app.book.current.singleSigs, case)
                        rig.lockable.keyReady()
                    }
                    if (oneKey) assertIs<SingleSigAdd.Added>(rig.addOneKey(rig.second), case) else assertIs<VaultCreate.Made>(draft.create(plan), case)
                    assertFalse(rig.app.wallets.savesPending, "$case: no key is left owing a save, the one not picked included")
                    assertEveryKeyOpensLater(rig, case)
                }
            }
        }
    }

    @Test
    fun aStoreThatKeepsFailingMakesNoWalletAndNoneShowsAfterARestart(): Unit = runBlocking {
        for (os in Os.entries) {
            val rig = rig(os)
            val draft = rig.app.wizard()
            val plan = rig.app.planOf(rig.picks(rig.first), draft)
            rig.lockable.cycleLock()
            rig.refuseSaves(Why.TryLater)
            repeat(3) {
                assertEquals(VaultCreate.KeyNotSaved(rig.first), draft.create(plan), "$os, tap ${it + 1}")
                assertEquals(SingleSigAdd.KeyNotSaved, rig.addOneKey(rig.first), "$os, tap ${it + 1}")
                assertTrue(rig.app.wallets.lockRead(lockPresent = true), "$os: the gate tries again")
            }
            val later = rig.phone.open()
            assertEquals(emptyList(), later.wallets.listed, "$os: the keys are gone")
            assertEquals(emptyList(), later.book.current.vaults, "$os")
            assertEquals(emptyList(), later.book.current.singleSigs, "$os")
        }
    }

    @Test
    fun aStoreThatCannotAnswerMakesNoWalletWritesNothingAndTheNextTapWorks(): Unit = runBlocking {
        for (why in listOf(Why.TryLater, Why.NoScreenLock, Why.Other)) {
            val rig = rig(Os.Android)
            val draft = rig.app.wizard()
            val plan = rig.app.planOf(rig.picks(rig.first), draft)
            val writes = rig.writes()
            rig.lockable.unavailable = why
            assertEquals(VaultCreate.KeyNotSaved(rig.first), draft.create(plan), "$why")
            assertEquals(SingleSigAdd.KeyNotSaved, rig.addOneKey(rig.first), "$why")
            assertTrue(rig.app.wallets.lockRead(lockPresent = true), "$why: the gate asks again")
            assertFalse(rig.app.wallets.savesPending, "$why: no save is owed on a guess, which would restart the gate's tries and stop a switch of network")

            rig.lockable.unavailable = null
            assertFalse(rig.app.wallets.lockRead(lockPresent = true), "$why: and stops once it knows")
            assertIs<VaultCreate.Made>(draft.create(plan), "$why")
            assertIs<SingleSigAdd.Added>(rig.addOneKey(rig.first), "$why")
            assertEquals(writes, rig.writes(), "$why: a healthy key was never written")
        }
    }

    @Test
    fun aWalletWithNoPhoneKeyNeverAsksTheStore(): Unit = runBlocking {
        val rig = rig(Os.Android)
        rig.lockable.unavailable = Why.TryLater
        val before = rig.lockable.probes
        assertNull(rig.app.wallets.notKept(rig.app.book.current.keys))
        assertIs<HardwareAdd.Added>(rig.app.hardware.add(WalletKind.JADE, AddressType.NATIVE_SEGWIT, rig.app.accountKey(JADE_KEY, AddressType.NATIVE_SEGWIT)))
        assertEquals(before, rig.lockable.probes)
    }

    // An empty store marks every key this run still holds, so a key that was deleted must not be among them.
    @Test
    fun aDeletedKeyNeverComesBackFromAnEmptyStore(): Unit = runBlocking {
        for (os in Os.entries) {
            val rig = rig(os)
            assertEquals(KeyRemoval.Removed, rig.app.wallets.removeKey(rig.first, rig.app.book, { true }))
            rig.lockable.cycleLock()
            repeat(2) {
                rig.app.wallets.lockRead(lockPresent = true)
                rig.lockable.keyReady()
            }
            assertEquals(listOf(rig.second.session.fingerprint), rig.phone.open().wallets.listed.map { it.session.fingerprint }, "$os: only the key that was kept")

            assertEquals(KeyRemoval.Removed, rig.app.wallets.removeKey(rig.second, rig.app.book, { true }))
            val writes = rig.writes()
            repeat(2) { rig.app.wallets.lockRead(lockPresent = true) }
            assertEquals(writes, rig.writes(), "$os: the last key deleted, nothing is written")
            assertEquals(emptyList(), rig.phone.open().wallets.listed, "$os")
        }
    }

    @Test
    fun aForgetOfEverythingIsFinalAlsoWhileItRuns(): Unit = runBlocking {
        for (os in Os.entries) {
            val rig = rig(os)
            val plan = rig.app.wizard().let { it to rig.app.planOf(rig.picks(rig.first), it) }
            val writes = rig.writes()
            var during: VaultCreate? = null
            rig.lockable.onErasedEvery = {
                rig.app.wallets.lockRead(lockPresent = true)
                during = plan.first.create(plan.second)
            }
            assertTrue(rig.app.wallets.forgetEvery())
            assertEquals(VaultCreate.KeyNotSaved(rig.first), during, "$os: a tap in the middle of the Forget")
            rig.app.wallets.lockRead(lockPresent = true)
            assertTrue(rig.phone.shelf.places.values.all { it.probe == StoreProbe.Empty }, "$os: nothing is on the phone")
            assertEquals(writes, rig.phone.shelf.places.values.sumOf { p -> p.writes.count { it.mode is WriteMode.Create } }, "$os: and no key was created again")
            assertEquals(emptyList(), rig.phone.open().wallets.listed, "$os")
        }
    }

    // Two runs of the app in one process share the store's copy count, as an old and a new instance of the activity do.
    @Test
    fun anotherInstancesForgetOrNewerCopyIsNeverUndone(): Unit = runBlocking {
        for (os in Os.entries) {
            val forgotten = rig(os)
            val other = forgotten.phone.open()
            assertTrue(other.wallets.forgetEvery())
            repeat(2) { forgotten.app.wallets.lockRead(lockPresent = true) }
            val draft = forgotten.app.wizard()
            assertEquals(VaultCreate.KeyNotSaved(forgotten.first), draft.create(forgotten.app.planOf(forgotten.picks(forgotten.first), draft)), "$os")
            assertTrue(forgotten.phone.shelf.places.values.all { it.probe == StoreProbe.Empty }, "$os: the other instance's Forget stands")

            val newer = rig(os)
            val second = newer.phone.open()
            second.wallets.at(newer.first.place).session.markBackupConfirmed()
            newer.lockable.cycleLock()
            repeat(2) {
                second.wallets.lockRead(lockPresent = true)
                newer.lockable.keyReady()
            }
            newer.app.wallets.lockRead(lockPresent = false) // this instance's memory is older, and it owes a save
            newer.app.wallets.lockRead(lockPresent = true)
            assertTrue(newer.phone.open().wallets.at(newer.first.place).session.backupConfirmed, "$os: the newer copy stands")
        }
    }

    // The new key can be ready before the gate asks, and the older copies are dead either way.
    @Test
    fun aKeyAddedAfterTheLockWasCycledRescuesTheOlderKeys(): Unit = runBlocking {
        for (readyFirst in listOf(false, true)) {
            val case = "the new key is ready first=$readyFirst"
            val rig = rig(Os.Android)
            rig.lockable.cycleLock()
            val added = rig.app.createKey(wordsOfKey(7))
            assertTrue(rig.app.wallets.savesPending, "$case: the state the gate's effect is keyed on")
            if (!readyFirst) assertTrue(rig.app.wallets.lockRead(lockPresent = true), case)
            rig.lockable.keyReady()
            assertFalse(rig.app.wallets.lockRead(lockPresent = true), "$case: every save landed")
            added.session.endFirstSetup()
            assertIs<SingleSigAdd.Added>(rig.addOneKey(rig.first), case)
            rig.app.book.sync()
            val later = rig.phone.open()
            assertEquals(3, later.wallets.listed.size, "$case: all three keys open")
            later.singleSigs.all.forEach { assertIs<PhoneKeyLink.Present>(later.singleSigs.keyLink(it), case) }
        }
    }

    // A dead copy this run never opened can only be deleted, so the store says KeyGone until then.
    @Test
    fun aDeadCopyNobodyHoldsNeverStopsTheOtherKeys(): Unit = runBlocking {
        val rig = rig(Os.Android)
        val stranger = Place.all.first { it !in listOf(rig.first.place, rig.second.place) }
        assertIs<WriteResult.Written>(rig.lockable.store(stranger).write(byteArrayOf(1), WriteMode.Create))
        rig.lockable.cycleLock()
        rig.app.wallets.lockRead(lockPresent = true)
        rig.lockable.keyReady()
        repeat(3) { assertFalse(rig.app.wallets.lockRead(lockPresent = true), "the gate stops, though the store still says KeyGone") }
        assertEquals(StoreProbe.KeyGone, rig.lockable.store(Place.FIRST).probe())
        val draft = rig.app.wizard()
        assertIs<VaultCreate.Made>(draft.create(rig.app.planOf(rig.picks(rig.first), draft)))
        assertIs<SingleSigAdd.Added>(rig.addOneKey(rig.second))
        assertFalse(rig.app.wallets.savesPending)
    }
}

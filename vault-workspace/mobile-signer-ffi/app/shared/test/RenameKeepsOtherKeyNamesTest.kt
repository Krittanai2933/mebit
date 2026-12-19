package com.mebit.app.data

import com.mebit.app.EraseResult
import com.mebit.app.Place
import com.mebit.app.ReadResult
import com.mebit.app.Why
import com.mebit.app.WriteMode
import com.mebit.app.WriteResult
import com.mebit.app.navigation.Boot
import com.mebit.app.navigation.WalletGateState
import com.mebit.ffi.signer.WalletKind
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A rename also drops the names of places that hold no key. So in every state the app can be in, a rename of another thing must leave
 * the name of each key that is on the phone, which the next launch where every key opens shows.
 */
class RenameKeepsOtherKeyNamesTest {
    private val first = NameTarget.PhoneKey(Place.FIRST)
    private val second = NameTarget.PhoneKey(Place.parse(2)!!)
    private val third = NameTarget.PhoneKey(Place.parse(3)!!)
    private val given = mapOf(first to "กุญแจแม่", second to "กุญแจพ่อ", third to "กุญแจยาย")

    private class Named(val phone: NamedPhone, val app: NamedApp, val jade: NameTarget, val wallet: NameTarget)

    /** Three phone keys with a name each, a Jade key and a wallet. */
    private suspend fun named(): Named {
        val phone = NamedPhone()
        val app = phone.open()
        for ((i, e) in given.entries.withIndex()) {
            assertEquals(e.key, app.importKey(i + 1))
            assertEquals(NameSave.Saved, app.names.rename(e.key, e.value))
        }
        val jade = app.addDeviceKey(WalletKind.JADE, "aaaa0001", "Jade")
        val wallet = NameTarget.SingleSig(app.addSingleSig("aaaa0001").id)
        return Named(phone, app, jade, wallet)
    }

    private fun NamedPhone.store(key: NameTarget.PhoneKey) = shelf.places.getValue(key.place)

    private suspend fun NamedPhone.namesAtTheNextLaunch(): Map<NameTarget.PhoneKey, String?> = open().let { app -> given.keys.associateWith { app.names.of(it) } }

    private fun NamedApp.renameBoth(n: Named, case: String) {
        assertEquals(NameSave.Saved, names.rename(n.jade, "Jade ในตู้"), case)
        assertEquals(NameSave.Saved, names.rename(n.wallet, "ค่าขนม"), case)
    }

    @Test
    fun aKeyThatDidNotOpenThisRunKeepsItsName(): Unit = runBlocking {
        val reads = mapOf<String, () -> ReadResult>(
            "cancelled" to { ReadResult.Cancelled },
            "denied" to { ReadResult.Denied },
            "locked out" to { ReadResult.LockedOut },
            "try later" to { ReadResult.Unavailable(Why.TryLater) },
            "another failure" to { ReadResult.Unavailable(Why.Other) },
            "no screen lock" to { ReadResult.Unavailable(Why.NoScreenLock) },
            "its key is gone" to { ReadResult.KeyGone },
            "damaged" to { ReadResult.Unreadable },
            "bytes that are no record" to { ReadResult.Bytes(byteArrayOf(1, 2, 3), ANY_VERSION) },
            "a newer app's record" to { ReadResult.Bytes(v1Bytes(version = 99), ANY_VERSION) },
            "the other network's record" to { ReadResult.Bytes(v1Bytes(network = 1), ANY_VERSION) },
            "words that make another key" to { ReadResult.Bytes(v1Bytes(), ANY_VERSION) },
        )
        for ((case, read) in reads) for (closed in listOf(listOf(second), listOf(first, third))) {
            val n = named()
            closed.forEach { n.phone.store(it).read = read() }
            val app = n.phone.open()
            assertEquals(closed.map { it.place }.toSet(), app.wallets.unopened.keys, case)
            app.renameBoth(n, "$case, $closed")
            val open = given.keys.first { it !in closed }
            assertEquals(NameSave.Saved, app.names.rename(open, "ชื่อใหม่"), case)
            closed.forEach { n.phone.store(it).read = null }
            assertEquals(given + (open to "ชื่อใหม่"), n.phone.namesAtTheNextLaunch(), "$case, $closed")
        }
    }

    @Test
    fun keysThatAllStoppedOpeningKeepTheirNamesWhileTheBookOpensAlone(): Unit = runBlocking {
        for (bad in listOf(ReadResult.KeyGone, ReadResult.Unreadable)) {
            val n = named()
            given.keys.forEach { n.phone.store(it).read = bad }
            val app = n.phone.open()
            app.renameBoth(n, "$bad")
            assertEquals(given.values.toList(), app.wallets.brokenKeys.map { it.name }, "$bad")
            assertEquals(given.values.toList(), n.phone.open().wallets.brokenKeys.map { it.name }, "$bad, the next launch")
            assertTrue(app.wallets.addRefusal() == null, "a key can still be added")
            app.importKey(4)
            app.renameBoth(n, "$bad, beside a new key")
            assertEquals(given.values.toList(), n.phone.open().wallets.brokenKeys.map { it.name }, "$bad, beside a new key")
        }
    }

    @Test
    fun nothingIsRenamedOrLostBeforeTheUnlockOrAfterOneThatDidNotPass(): Unit = runBlocking {
        val refusals = listOf(null, ReadResult.Cancelled, ReadResult.Denied, ReadResult.LockedOut, ReadResult.Unavailable(Why.TryLater), ReadResult.Unavailable(Why.NoScreenLock))
        for (refusal in refusals) {
            val n = named()
            val stored = n.phone.book.text
            val app = NamedApp(n.phone)
            fun refused(case: String) {
                for (target in given.keys + n.jade + n.wallet) assertEquals(NameSave.NotSaved, app.names.rename(target, "ชื่อใหม่"), "$refusal, $case, $target")
                assertEquals(stored, n.phone.book.text, "$refusal, $case")
            }
            refused("before the start")
            val gate = WalletGateState(app.wallets)
            app.book.sync()
            refused("at the unlock screen")
            if (refusal != null) {
                n.phone.shelf.refuse = refusal
                gate.unlock("test")
                assertEquals(Boot.Locked, gate.boot)
                app.book.sync()
                refused("after the unlock did not pass")
                n.phone.shelf.refuse = null
            }
            gate.unlock("test")
            app.book.sync()
            assertEquals(given, given.keys.associateWith { app.names.of(it) }, "$refusal, once it opens")
            app.renameBoth(n, "$refusal, once it opens")
            assertEquals(given, n.phone.namesAtTheNextLaunch(), "$refusal")
        }
    }

    @Test
    fun noNameIsLostWhileThePhonesScreenLockIsGone(): Unit = runBlocking {
        val n = named()
        given.keys.forEach { n.phone.store(it).write = WriteResult.Unavailable(Why.NoScreenLock) }
        n.app.wallets.lockRead(lockPresent = false)
        n.app.renameBoth(n, "the lock is gone")
        n.app.wallets.lockRead(lockPresent = true)
        assertTrue(n.app.wallets.savesPending, "the saves are still owed")
        assertEquals(NameSave.Saved, n.app.names.rename(n.jade, "Jade อีกชื่อ"))
        assertEquals(given, given.keys.associateWith { n.app.names.of(it) })
        given.keys.forEach { n.phone.store(it).write = null }
        n.app.wallets.lockRead(lockPresent = true)
        assertEquals(given, n.phone.namesAtTheNextLaunch())
    }

    @Test
    fun aKeyWhoseSaveFailedOrWhoseSetupIsUnfinishedKeepsItsName(): Unit = runBlocking {
        val failures = listOf(null, WriteResult.Unavailable(Why.Other), WriteResult.Unavailable(Why.NoScreenLock), WriteResult.Unavailable(Why.NotWired))
        for (failure in failures) {
            val n = named()
            val fourth = NameTarget.PhoneKey(Place.parse(4)!!)
            n.phone.store(fourth).write = failure
            val session = n.app.createKey(wordsOfKey(4)).session
            assertEquals(NameSave.Saved, n.app.names.rename(fourth, "กุญแจตา"))
            n.app.renameBoth(n, "$failure")
            assertEquals("กุญแจตา", n.app.names.of(fourth), "$failure")
            n.phone.store(fourth).write = null
            session.flushPendingSave()
            n.app.book.sync()
            if (failure != null && session.saved != SaveState.Saved) continue // a phone that can never keep it has nothing at the next launch

            n.phone.store(fourth).write = WriteResult.Unavailable(Why.Other)
            session.changeNewKeyPassphrase("one")
            n.app.book.sync()
            assertEquals(NameSave.Saved, n.app.names.rename(n.jade, "Jade อีกชื่อ"), "$failure")
            assertEquals("กุญแจตา", n.app.names.of(fourth), "$failure, a passphrase that could not be saved")
            assertEquals("กุญแจตา", n.phone.open().names.of(fourth), "$failure, the next launch")
            n.phone.store(fourth).write = null
            session.flushPendingSave()
            n.app.book.sync()
            assertEquals(NameSave.Saved, n.app.names.rename(n.wallet, "อีกชื่อ"), "$failure")
            assertEquals(given + (fourth to "กุญแจตา"), n.phone.open().let { app -> (given.keys + fourth).associateWith { app.names.of(it) } }, "$failure")
        }
    }

    @Test
    fun aSetupLeftUnfinishedAtALaunchKeepsTheName(): Unit = runBlocking {
        val n = named()
        // A key an older build left before Address Type.
        val record = testRecord(wordsOfKey(2), fingerprint = fingerprintOfKey(wordsOfKey(2)), addressTypeConfirmed = false)
        val old = FakeSecureStore().also { SavedWallet(it).save(record, WriteMode.Create) }.writes.single().bytes
        n.phone.store(second).read = ReadResult.Bytes(old, ANY_VERSION)
        val next = n.phone.open()
        assertFalse(next.wallets.at(second.place).session.addressTypeConfirmed)
        next.renameBoth(n, "the setup goes on")
        n.phone.store(second).read = null
        assertEquals(given, n.phone.namesAtTheNextLaunch())
    }

    @Test
    fun anImportThatWaitsForItsFingerprintCheckCostsNoKeyItsName(): Unit = runBlocking {
        val n = named()
        val w = n.app.wallets.beginAdd()!!
        w.session.restoreFromWords(wordsOfKey(4), "a passphrase", accepted = false)
        assertEquals(SaveState.Staged, w.session.saved)
        n.app.renameBoth(n, "staged")
        assertEquals(given, given.keys.associateWith { n.app.names.of(it) })
        w.session.clear()
        assertEquals(NameSave.Saved, n.app.names.rename(n.jade, "Jade อีกชื่อ"), "the import was turned down")
        assertEquals(given, n.phone.namesAtTheNextLaunch())
    }

    @Test
    fun aKeyWhoseDeleteDidNotHappenKeepsItsName(): Unit = runBlocking {
        val n = named()
        val w = n.app.wallets.at(second.place)
        assertEquals(KeyRemoval.Refused, n.app.wallets.removeKey(w, n.app.book, ownerCheck = { n.app.renameBoth(n, "the owner check is up"); false }))
        n.phone.store(second).erase = failedErase(Why.Other)
        assertEquals(KeyRemoval.NotErased, n.app.wallets.removeKey(w, n.app.book, ownerCheck = { true }))
        assertEquals(NameSave.Saved, n.app.names.rename(n.jade, "Jade อีกชื่อ"))
        assertEquals(given, n.phone.namesAtTheNextLaunch())

        n.phone.store(second).read = ReadResult.Unreadable
        val next = n.phone.open()
        assertEquals(KeyRemoval.NotErased, next.wallets.removeBrokenKey(second.place, next.book) { true })
        assertEquals(NameSave.Saved, next.names.rename(n.jade, "Jade อีกครั้ง"))
        assertEquals(listOf("กุญแจพ่อ"), n.phone.open().wallets.brokenKeys.map { it.name })
        n.phone.store(second).erase = EraseResult.Erased
    }

    @Test
    fun theNextRenameDropsTheNameOfAKeyThatIsGone(): Unit = runBlocking {
        for (renamesTheWallet in listOf(false, true)) {
            val phone = NamedPhone()
            val app = phone.open()
            app.importKey(1)
            app.importKey(2)
            val jade = app.addDeviceKey(WalletKind.JADE, "aaaa0001", "Jade")
            val wallet = NameTarget.SingleSig(app.addSingleSig("aaaa0001").id)
            app.names.rename(second, "กุญแจพ่อ")
            phone.book.failWrite = true
            assertEquals(KeyRemoval.Removed, app.wallets.removeKey(app.wallets.at(second.place), app.book, ownerCheck = { true }))
            phone.book.failWrite = false
            assertTrue("กุญแจพ่อ" in phone.book.text, "the drop failed, or this proves nothing")
            val next = phone.open()
            assertEquals(NameSave.Saved, next.names.rename(if (renamesTheWallet) wallet else jade, "ชื่อใหม่"))
            assertFalse("กุญแจพ่อ" in phone.book.text)
            assertTrue(phone.book.text.startsWith("MV3\n"), "no phone key has a name, so an older app reads the book")
        }
    }
}

package com.mebit.app.data

import com.mebit.app.Place
import com.mebit.app.VaultsStorage
import com.mebit.app.Why
import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.WalletKind
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private const val JADE_KEY = "cccc3333"
private const val TREZOR_KEY = "dddd4444"

/** What everything that cannot be saved or deleted says until the user starts a new list. */
private const val START_FIRST = "เปิดรายการ Wallet เดิมไม่ได้อีกแล้ว · กด “เริ่มรายการใหม่” ในหน้า Wallet ของคุณ ก่อน"

private val JADE = SavedKey("key_1_abcd0123", "Jade", "abcd0123", "tpub-a", "m/48'/1'/0'/2'", KeySourceLabel.Jade, verified = true)

private val addJade: (VaultBook) -> VaultBook = { it.copy(keys = it.keys + JADE) }

/** What the store holds and how often it was written and deleted, which only a confirmed start over may change. */
private fun FakeVaultsStorage.trace() = Triple(text, writes, deletes)

private fun SavedVaults.state() = "health=$health judged=$judged saving=$saving pending=$savePending"

private const val GONE = "health=KeyGone judged=false saving=Unjudged pending=false"
private const val GOOD = "health=Ok judged=true saving=Ready pending=false"

/**
 * GitHub issue #166: a phone whose phone key opens and whose saved list never will, as an app before the fix of #151 left an Android phone.
 * The old list held a Jade key and a wallet.
 */
class DeadBookBesideGoodKeyTest {
    /** [appLock] is the old list's answer, and [flagged] says whether the phone key's own record holds App Lock on. */
    private suspend fun deadListPhone(appLock: Boolean? = true, flagged: Boolean = false): NamedPhone = NamedPhone().also { phone ->
        val app = phone.open()
        val key = app.importKey(1)
        if (flagged) app.wallets.at(key.place).session.markAppLockEnabled()
        app.addDeviceKey(WalletKind.JADE, JADE_KEY)
        app.addSingleSig(app.fingerprintAt(key))
        app.book.edit { it.copy(appLock = appLock) }
        phone.book.dead = true
    }

    /** A list on [storage] of a phone that holds one key, as a process that starts now opens it. */
    private fun listOn(storage: VaultsStorage) = SavedVaults(storage, KeyNetwork.TEST, owners = { VaultOwners(listOf(TEST_CHECK), everyPlaceOpened = true) }).apply { sync() }

    @Test
    fun aListStartedOverKeepsEveryLaterWalletKeyAndNameAndTouchesNoPhoneKey(): Unit = runBlocking {
        val phone = deadListPhone()
        val app = phone.open()
        repeat(3) {
            app.wallets.lockRead(lockPresent = true)
            app.book.sync()
        }
        assertEquals(GONE, app.book.state())
        val phoneKey = app.wallets.listed.single().session.fingerprint
        val keyStore = phone.keyStoreActivity()

        assertTrue(app.book.startOver())
        assertEquals(GOOD, app.book.state())
        assertEquals(VaultBook(appLock = true), app.book.current, "nothing of the old list is guessed")
        assertEquals(keyStore, phone.keyStoreActivity(), "no phone key was written or deleted")

        app.addDeviceKey(WalletKind.JADE, JADE_KEY)
        app.addDeviceKey(WalletKind.TREZOR_SAFE7, TREZOR_KEY)
        app.addVault()
        app.addSingleSig(phoneKey)
        app.addHardware(WalletKind.JADE, JADE_KEY)
        assertEquals(NameSave.Saved, app.names.rename(NameTarget.PhoneKey(Place.FIRST), "กุญแจแม่"))
        val made = app.book.current
        repeat(2) {
            val later = phone.open()
            assertEquals(made, later.book.current, "start ${it + 1} after it")
            assertEquals(listOf(phoneKey), later.wallets.listed.map { w -> w.session.fingerprint }, "start ${it + 1} after it")
            assertEquals("กุญแจแม่", later.keyNames().first(), "start ${it + 1} after it")
        }
    }

    @Test
    fun aStartOverDropsNothingUnlessTheKeyIsGoneNowAndThisRunReadNoList(): Unit = runBlocking {
        class Case(val name: String, val atStart: FakeVaultsStorage.() -> Unit = {}, val then: FakeVaultsStorage.() -> Unit = {})
        val opens: FakeVaultsStorage.() -> Unit = { dead = false }
        val cases = Why.entries.map { Case("cannot answer now, $it", then = { cannotAnswer = it }) } + Why.entries.map { Case("could not answer at the start, $it", { cannotAnswer = it }) } + listOf(
            Case("opens", opens),
            Case("opens again", then = opens),
            Case("cannot be decrypted at the moment", {
                dead = false
                unreadable = true
            }),
            Case("is empty", { text = "" }),
            Case("is damaged", {
                dead = false
                text = "not a book"
            }),
            Case("is from a newer app", {
                dead = false
                text = "MV99\n"
            }),
            Case("was read, and its key died later", opens, then = { dead = true }),
            Case("was read as damaged, and its key died later", {
                dead = false
                text = "not a book"
            }, then = { dead = true }),
        )
        for (case in cases) {
            val phone = deadListPhone()
            case.atStart(phone.book)
            val app = phone.open()
            case.then(phone.book)
            val before = phone.book.trace()
            val shown = app.book.current to app.book.health
            assertFalse(app.book.startOver(), "a list that ${case.name}")
            assertEquals(before, phone.book.trace(), "a list that ${case.name}: nothing written or deleted")
            assertEquals(shown, app.book.current to app.book.health, "a list that ${case.name}: the screens stay as they are")
        }
    }

    @Test
    fun aStartOverWithNoOwnerOrNoStoreDropsNothing() {
        val storage = FakeVaultsStorage("an old list").apply { dead = true }
        val before = storage.trace()
        assertFalse(SavedVaults(storage, KeyNetwork.TEST, owners = { null }).apply { sync() }.startOver(), "no wallet is open, so nobody was asked for it")
        assertEquals(before, storage.trace())
        assertFalse(SavedVaults.memoryOnly().startOver())
    }

    @Test
    fun untilTheUserConfirmsNothingWritesOrDeletesTheOldList(): Unit = runBlocking {
        val phone = deadListPhone()
        val before = phone.book.trace()
        for (start in 1..2) {
            val app = phone.open()
            app.book.edit(addJade)
            app.book.edit { it.copy(appLock = false) }
            assertEquals(GONE, app.book.state(), "start $start: an edit is no reason to say that a later start saves it")
            assertFalse(app.book.editSaved { it.copy(vaults = emptyList()) }, "start $start: a change that must be saved is refused")
            assertEquals(KeyRemoval.NotErased, app.keyring.tryDelete(JADE.id) { true }, "start $start")
            assertEquals(KeyRemoval.NotErased, app.wallets.removeKey(app.wallets.listed.first(), app.book, { true }), "start $start")
            app.importKey(start + 1) // a new phone key is saved in its own place, and becomes an owner of the list
            repeat(3) {
                app.wallets.lockRead(lockPresent = true)
                app.book.sync()
            }
            assertEquals(GONE, app.book.state(), "start $start: also the gate does not go on asking")
            assertEquals(before, phone.book.trace(), "start $start")
        }
        assertEquals(3, phone.open().wallets.listed.size, "every phone key is there")
    }

    @Test
    fun aDeleteThatFailsChangesNothingAndTheNextTryWorks(): Unit = runBlocking {
        val phone = deadListPhone()
        val app = phone.open()
        val before = phone.book.trace()
        phone.book.failDelete = true
        assertFalse(app.book.startOver())
        assertEquals(before, phone.book.trace())
        assertEquals(GONE, app.book.state())
        assertEquals(VaultBook(), app.book.current)
        assertTrue(app.wallets.appLockInForce(app.book))

        phone.book.failDelete = false
        assertTrue(app.book.startOver())
        assertEquals(GOOD, app.book.state())
    }

    @Test
    fun aNewListThePhoneDoesNotTakeYetIsSavedByTheNextSyncOrTheNextStart(): Unit = runBlocking {
        for (restarted in listOf(false, true)) {
            val case = "restarted=$restarted"
            val phone = deadListPhone()
            val app = phone.open()
            phone.book.failWrite = true
            assertTrue(app.book.startOver(), "$case: the old list is dropped")
            assertEquals("", phone.book.text, case)
            assertEquals("health=SaveFailed judged=true saving=Ready pending=true", app.book.state(), "$case: the notice says so and the gate tries again")
            assertTrue(app.wallets.appLockInForce(app.book), case)

            phone.book.failWrite = false
            val next = if (restarted) phone.open() else app.apply { book.sync() }
            assertEquals(GOOD, next.book.state(), case)
            // What a killed app never saved is lost, so the next start shows the App Lock page and never takes it as off.
            assertEquals(!restarted, next.wallets.appLockAnswered(), case)
            next.addDeviceKey(WalletKind.JADE, JADE_KEY)
            assertEquals(1, phone.open().book.current.keys.size, case)
        }
    }

    @Test
    fun whateverLandsWhileAListStartsOverIsKeptAndTheOldListIsDroppedOnce() {
        // Each answers whether the app was told that its change was taken.
        val landings = mapOf<String, (SavedVaults) -> Boolean>(
            "a sync" to {
                it.sync()
                false
            },
            "an edit" to {
                it.edit(addJade)
                true
            },
            "a change that must be saved" to { it.editSaved(addJade) },
            "another start over and an edit" to {
                it.startOver()
                it.edit(addJade)
                true
            },
        )
        for ((name, land) in landings) for (afterTheDrop in listOf(false, true)) {
            val case = "$name, afterTheDrop=$afterTheDrop"
            val inner = FakeVaultsStorage("an old list").apply { dead = true }
            val storage = SlowProbe(inner)
            val list = listOn(storage)
            var taken = false
            storage.between = {
                // The second probe is the sync's that saves the new list, once the old one is dropped.
                if (afterTheDrop) storage.between = { taken = land(list) } else taken = land(list)
            }
            list.startOver()
            val expected = if (taken) listOf(JADE) else emptyList()
            assertEquals(GOOD, list.state(), case)
            assertEquals(1, inner.deletes, case)
            for ((where, book) in listOf("now" to list, "at the next start" to listOn(inner))) {
                assertEquals(expected, book.current.keys, "$case, $where")
                assertEquals(true, book.current.appLock, "$case, $where")
            }
        }
    }

    @Test
    fun aSyncThatHoldsTheOldAnswerNeverUndoesAListStartedMeanwhile() {
        val inner = FakeVaultsStorage("an old list").apply { dead = true }
        val storage = SlowProbe(inner)
        val list = listOn(storage)
        storage.between = {
            assertTrue(list.startOver())
            list.edit(addJade)
        }
        list.sync()
        assertEquals(GOOD, list.state())
        assertEquals(VaultBook(keys = listOf(JADE), appLock = true), list.current)
        assertEquals(list.current, listOn(inner).current, "at the next start")
        assertEquals(1, inner.deletes)
    }

    @Test
    fun theStateFollowsTheStoresAnswerWithAndWithoutAnEditWaiting(): Unit = runBlocking {
        for (waiting in listOf(false, true)) {
            val phone = deadListPhone()
            val app = phone.open()
            if (waiting) app.book.edit(addJade)
            val before = phone.book.trace()
            val unknown = if (waiting) "health=SaveFailed judged=false saving=Unjudged pending=true" else "health=Ok judged=false saving=Unjudged pending=false"
            fun answers(expected: String, case: String) {
                app.book.sync()
                assertEquals(expected, app.book.state(), "waiting=$waiting, $case")
                assertEquals(before, phone.book.trace(), "waiting=$waiting, $case: nothing written or deleted")
            }
            answers(GONE, "the key is gone")
            for (why in Why.entries) {
                phone.book.cannotAnswer = why
                answers(unknown, "$why")
                phone.book.cannotAnswer = null
                answers(GONE, "gone again after $why")
            }
            phone.book.dead = false
            phone.book.unreadable = true
            answers(unknown, "there, and not decrypted at the moment")

            phone.book.unreadable = false
            app.book.sync()
            assertEquals(GOOD, app.book.state(), "waiting=$waiting: the old list opened after all")
            assertEquals(listOf(JADE_KEY) + if (waiting) listOf(JADE.fingerprint) else emptyList(), app.book.current.keys.map { it.fingerprint }, "waiting=$waiting")
            assertEquals(app.book.current, phone.open().book.current, "waiting=$waiting: at the next start")
        }
    }

    @Test
    fun appLockStaysInForceThroughTheNewListAndAfterEveryPhoneKeyIsDeleted(): Unit = runBlocking {
        for (old in listOf(null, false, true)) for (flagged in listOf(false, true)) {
            val case = "the old answer=$old, the key's record=$flagged"
            val phone = deadListPhone(old, flagged)
            val app = phone.open()
            assertTrue(app.wallets.appLockInForce(app.book), "$case: before")
            assertTrue(app.book.startOver(), case)
            assertTrue(app.wallets.appLockInForce(app.book), "$case: after")

            val later = phone.open()
            assertTrue(later.wallets.appLockInForce(later.book), "$case: at the next start")
            assertTrue(later.wallets.appLockAnswered(), "$case: which does not ask for it again")
            assertEquals(KeyRemoval.Removed, later.wallets.removeKey(later.wallets.listed.single(), later.book, { true }), case)
            assertTrue(later.wallets.appLockInForce(later.book), "$case: with no phone key left")
            val last = phone.open()
            assertEquals(0, last.wallets.listed.size, case)
            assertTrue(last.wallets.appLockInForce(last.book), "$case: with no phone key left, at the next start")
        }
    }

    @Test
    fun everyRefusalSaysToStartANewListAndTheSameTapWorksOnceItIsStarted(): Unit = runBlocking {
        val phone = deadListPhone()
        val app = phone.open()
        assertEquals("ระบบล็อกของเครื่องเปิดรายการ Wallet เดิมไม่ได้อีกแล้ว กุญแจในเครื่องยังใช้ได้ และเหรียญไม่ได้ย้ายไปไหน", vaultsNoticeText(app.book.health))
        assertEquals(START_FIRST, walletNotSavedText(app.book))
        val own = NameTarget.PhoneKey(Place.FIRST)
        for (target in listOf(own, NameTarget.SavedKey("key_1"), NameTarget.SingleSig("sig_1"), NameTarget.Hardware("hw_1"), NameTarget.Vault("vault_1"))) {
            assertEquals(START_FIRST, nameSaveLine(target, NameSave.NotSaved, app.book.health), "$target")
        }
        assertEquals(NameSave.NotSaved, app.names.rename(own, "กุญแจแม่"))
        val fingerprint = app.fingerprintAt(own)
        assertEquals(SingleSigAdd.NotSaved, app.singleSigs.add(AddressType.NATIVE_SEGWIT, app.accountKey(fingerprint, AddressType.NATIVE_SEGWIT)))
        assertEquals(HardwareAdd.NotSaved, app.hardware.add(WalletKind.JADE, AddressType.NATIVE_SEGWIT, app.accountKey(JADE_KEY, AddressType.NATIVE_SEGWIT)))
        for ((kind, key) in listOf(WalletKind.JADE to JADE_KEY, WalletKind.TREZOR_SAFE7 to TREZOR_KEY)) {
            assertFalse(app.confirmDeviceKey(kind, key, null), "$kind")
            assertEquals(START_FIRST, app.keyring.lastError, "$kind")
            assertNotNull(app.keyring.pending, "$kind: the tap can be tried again")
            assertEquals(emptyMap(), phone.pairings.kept.toMap(), "$kind: no pairing of a key that was not saved")
        }
        assertEquals(VaultBook(), app.book.current, "nothing shows as saved")

        assertTrue(app.book.startOver())
        assertTrue(app.keyring.confirmFingerprint(TREZOR_KEY), "the key read before is saved by the same tap")
        assertEquals(NameSave.Saved, app.names.rename(own, "กุญแจแม่"))
        app.addSingleSig(fingerprint)
        app.addHardware(WalletKind.JADE, JADE_KEY)
        assertEquals(app.book.current, phone.open().book.current)
    }
}

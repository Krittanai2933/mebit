package com.mebit.app.data

import androidx.compose.runtime.snapshots.Snapshot
import com.mebit.app.Place
import com.mebit.app.ReadResult
import com.mebit.app.Why
import com.mebit.app.WriteResult
import com.mebit.app.feature.onboarding.saveNoticeText
import com.mebit.app.navigation.MovieRoute
import com.mebit.app.navigation.endSetup
import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.SoftwareAccountKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** GitHub issue #128: a passphrase change in setup is saved or undone, so the app never goes on with a key a restart does not open. */
class PassphraseSaveFailedTest {
    /** What the user does on Backup Words, from the passphrase [from] to [to]. */
    private enum class Change(val from: String, val to: String) { Set("", "pw"), Another("one", "two"), Clear("one", "") }

    /** How far setup is when the passphrase changes. */
    private enum class Setup { JustMade, BackedUp, TypeTapped, TypeConfirmed }

    /** One phone key still in its first setup, the phone's only one or added beside another. */
    private class Rig(val phone: NamedPhone, val app: NamedApp, val key: OpenWallet) {
        val session get() = key.session
        val stored get() = phone.shelf.places.getValue(key.place)

        fun refuse(why: Why? = Why.Other) {
            stored.write = why?.let { WriteResult.Unavailable(it) }
        }

        /** Everything the app shows of the key or decides by it. */
        fun shown(): List<Any?> = session.run {
            listOf(
                words, fingerprint, xpub, derivationPath, passphrase, addressType, addressTypeConfirmed, backupConfirmed, imported, keyName,
                saved, vaultsOwner(), earlierVaultsOwners(), app.wallets.ownKeys(), app.keyNames(), app.wallets.testnetKeyList(), app.wallets.vaultOwners(),
            )
        }

        fun copy(): WalletRecord = assertIs<UnlockResult.Opened>(SavedWallet(phone.shelf.store(key.place)).openNow(), "the copy on the phone").record

        /** All of [copy], to compare. */
        fun copied(): List<Any?> = copy().run {
            listOf(words, passphrase, network, fingerprint, backupConfirmed, imported, appLockEnabled, addressType, addressTypeConfirmed, earlierFingerprints)
        }

        /** The next launch, whose key must be [fingerprint] with [passphrase], whole. */
        suspend fun assertOpensAs(fingerprint: String, passphrase: String, case: String) {
            val later = phone.open()
            val session = later.wallets.at(key.place).session
            assertEquals(Triple(this.session.words, fingerprint, passphrase), Triple(session.words, session.fingerprint, session.passphrase), "$case: after a restart")
            assertEquals("tpub-$fingerprint", session.xpub, "$case: after a restart")
            assertEquals(listOf(fingerprint), later.wallets.listed.filter { it.place == key.place }.map { it.session.fingerprint }, "$case: the list after a restart")
        }
    }

    private suspend fun rig(later: Boolean, passphrase: String = "", setup: Setup = Setup.JustMade): Rig {
        val phone = NamedPhone()
        val app = phone.open()
        if (later) app.importKey(1)
        val key = app.createKey(wordsOfKey(7))
        assertEquals(NameSave.Saved, app.names.rename(NameTarget.PhoneKey(key.place), "กุญแจแม่"))
        key.session.run {
            if (passphrase.isNotEmpty()) changeNewKeyPassphrase(passphrase)
            assertEquals(fingerprintOfKey(words, passphrase), fingerprint)
            when (setup) {
                Setup.JustMade -> Unit
                Setup.BackedUp -> markBackupConfirmed()
                Setup.TypeTapped -> chooseAddressType(AddressType.TAPROOT)
                Setup.TypeConfirmed -> {
                    chooseAddressType(AddressType.NESTED_SEGWIT)
                    confirmAddressType()
                }
            }
        }
        app.book.sync()
        return Rig(phone, app, key)
    }

    private suspend fun everyCase(check: suspend Rig.(Change, String) -> Unit) {
        for (later in listOf(false, true)) for (setup in Setup.entries) for (change in Change.entries) {
            rig(later, change.from, setup).check(change, "$change, later=$later, $setup")
        }
    }

    @Test
    fun aChangeThePhoneDidNotSaveLeavesTheKeyTheRestartOpensAndSaysSo(): Unit = runBlocking {
        everyCase { change, case ->
            val before = shown()
            val copy = copied()
            refuse()
            repeat(2) {
                session.changeNewKeyPassphrase(change.to)
                assertEquals(NOT_SAVED_LINE, session.lastError, "$case: the line, try ${it + 1}")
                assertEquals(before, shown(), "$case: the key shown, try ${it + 1}")
            }
            assertTrue(session.inFirstSetup, "$case: the user can try again")
            assertEquals(copy, copied(), "$case: the copy on the phone")
            assertTrue(session.keptOnPhone, "$case: the phone holds the key shown")
            assertOpensAs(session.fingerprint, change.from, case)
        }
    }

    @Test
    fun theSameChangeWorksOnceThePhoneSavesAgain(): Unit = runBlocking {
        for (gateFirst in listOf(false, true)) everyCase { change, tested ->
            val case = "$tested, gateFirst=$gateFirst"
            val before = shown()
            val copy = copied()
            val type = session.addressType
            refuse()
            session.changeNewKeyPassphrase(change.to)
            refuse(null)
            if (gateFirst) {
                assertFalse(app.wallets.lockRead(lockPresent = true), "$case: the gate's own try saves what was owed")
                assertEquals(before, shown(), "$case: that save is of the key shown, never of the passphrase the user was told is not set")
                assertEquals(copy, copied(), case)
                assertFalse(session.lastSaveFailed, case)
            }

            session.changeNewKeyPassphrase(change.to)
            assertNull(session.lastError, case)
            val changed = fingerprintOfKey(session.words, change.to)
            assertEquals(listOf<Any?>(changed, change.to, "tpub-$changed", false, SaveState.Saved, "กุญแจแม่"), session.run { listOf(fingerprint, passphrase, xpub, backupConfirmed, saved, keyName) }, case)
            assertEquals(type, session.addressType, "$case: the type the user chose")
            assertTrue(session.keptOnPhone && !session.savePending && !session.lastSaveFailed, case)
            assertOpensAs(changed, change.to, case)
        }
    }

    /** The store wrote the change and could not prove it, as a read-back that fails on Android, so it answers that the write failed. */
    @Test
    fun aWriteThatLandedButWasReportedFailedIsOverwrittenByTheKeyShown(): Unit = runBlocking {
        val nextSaves = mapOf<String, Rig.() -> Unit>(
            "the gate" to { app.wallets.lockRead(lockPresent = true) },
            "Verify Words" to { session.markBackupConfirmed() },
            "a create" to { assertNull(app.wallets.notKept(app.wallets.ownKeys())) },
        )
        for ((name, save) in nextSaves) everyCase { change, tested ->
            val case = "$tested, saved by $name"
            stored.landsUnproved = true
            session.changeNewKeyPassphrase(change.to)
            assertEquals(change.from, session.passphrase, "$case: the user was told that it was not set")
            assertEquals(change.to, copy().passphrase, "$case: the change is on the phone, or this proves nothing")

            stored.landsUnproved = false
            save()
            assertFalse(session.savePending, case)
            assertEquals(change.from to session.fingerprint, copy().run { passphrase to fingerprint }, "$case: the copy on the phone")
            assertOpensAs(session.fingerprint, change.from, case)
        }
    }

    @Test
    fun aChangeThatMeetsAnotherInstancesCopyIsUndoneAndNeverWritesOverIt(): Unit = runBlocking {
        for (forgets in listOf(false, true)) for (later in listOf(false, true)) for (change in Change.entries) {
            val case = "$change, forgets=$forgets, later=$later"
            val rig = rig(later, change.from)
            val before = rig.session.run { listOf(words, fingerprint, xpub, passphrase) }
            val other = rig.phone.open().wallets.at(rig.key.place).session
            if (forgets) assertTrue(other.forgetSavedWallet(), case) else other.markBackupConfirmed()
            val writes = rig.stored.writes.size

            repeat(2) {
                rig.session.changeNewKeyPassphrase(change.to)
                assertEquals(STALE_LINE, rig.session.lastError, "$case: no try of this run can work, so the line says to reopen the app, try ${it + 1}")
                assertEquals(before, rig.session.run { listOf(words, fingerprint, xpub, passphrase) }, "$case, try ${it + 1}")
                assertEquals(SaveState.NotSaved, rig.session.saved, "$case: another copy is on the phone")
                assertFalse(rig.session.keptOnPhone, case)
            }
            rig.app.wallets.lockRead(lockPresent = true)
            assertEquals(writes + 1, rig.stored.writes.size, "$case: only the first try reached the store")
            if (forgets) {
                assertEquals(if (later) 1 else 0, rig.phone.open().wallets.listed.size, "$case: a forgotten key stays forgotten")
            } else {
                assertTrue(rig.copy().backupConfirmed, "$case: the other instance's copy")
                rig.assertOpensAs(rig.session.fingerprint, change.from, case)
            }
        }
    }

    /** The line is about Backup Words of that setup. What still matters after it, that the phone does not hold the key, has its own notice. */
    @Test
    fun theLineEndsWithTheSetupAndTheNoticeOfAKeyThePhoneDoesNotHoldStays(): Unit = runBlocking {
        for (stale in listOf(false, true)) for (later in listOf(false, true)) {
            val case = "stale=$stale, later=$later"
            val rig = rig(later)
            if (stale) rig.phone.open().wallets.at(rig.key.place).session.markBackupConfirmed() else rig.refuse()
            rig.session.changeNewKeyPassphrase("pw")
            assertEquals(if (stale) STALE_LINE else NOT_SAVED_LINE, rig.session.lastError, case)
            val shown = rig.shown()
            val owed = rig.session.savePending

            assertEquals(MovieRoute.Keyring, endSetup(rig.session), case)
            assertNull(rig.session.lastError, "$case: the setup is over")
            assertEquals(shown, rig.shown(), "$case: the end of setup changes nothing else")
            assertEquals(owed, rig.session.savePending, "$case: a save owed stays owed")
            assertEquals(stale, rig.app.wallets.notKept(rig.app.wallets.ownKeys()) != null, "$case: no wallet is made from a key the phone does not hold")
            assertNotNull(rig.session.run { saveNoticeText(saved, notSavedBecause, lastSaveFailed) }, "$case: the notice of a failed save stays")
        }
    }

    /** The screen lock was removed and set again, so the copy may not open, and the store has no new key yet. */
    @Test
    fun aChangeWhileTheCopyMayNotOpenIsUndoneAndTheOwedSaveIsOfTheKeyShown(): Unit = runBlocking {
        for (change in Change.entries) {
            val rig = rig(later = true, change.from)
            val before = rig.session.fingerprint
            rig.refuse(Why.TryLater)
            rig.stored.read = ReadResult.KeyGone
            rig.app.wallets.lockRead(lockPresent = false)
            rig.session.changeNewKeyPassphrase(change.to)
            assertEquals(NOT_SAVED_LINE, rig.session.lastError, "$change")
            assertEquals(before to change.from, rig.session.run { fingerprint to passphrase }, "$change")
            assertFalse(rig.session.keptOnPhone, "$change: no wallet is made from a key whose copy may not open")

            rig.refuse(null)
            rig.stored.read = null
            assertFalse(rig.app.wallets.lockRead(lockPresent = true), "$change")
            assertTrue(rig.session.keptOnPhone, "$change")
            rig.assertOpensAs(before, change.from, "$change")
        }
    }

    /** With no copy that opens, no restart can bring an earlier key back, so the change stays, and the app keeps saying that the phone does not hold it. */
    @Test
    fun aKeyWithNoCopyOnThePhoneKeepsItsChangeInMemoryAndTheNoticeStays(): Unit = runBlocking {
        for (lost in listOf(false, true)) {
            val case = "lost=$lost"
            val phone = NamedPhone()
            val app = phone.open()
            val stored = phone.shelf.places.getValue(Place.FIRST)
            if (!lost) stored.write = WriteResult.Unavailable(Why.Other)
            val rig = Rig(phone, app, app.createKey(wordsOfKey(7)))
            if (lost) {
                stored.read = ReadResult.KeyGone
                assertIs<UnlockResult.Unavailable>(rig.session.proveSavedCopy("test"), case) // App Lock's read-back
                rig.refuse()
            }
            rig.session.changeNewKeyPassphrase("pw")
            val changed = fingerprintOfKey(rig.session.words, "pw")
            assertEquals(changed to "pw", rig.session.run { fingerprint to passphrase }, case)
            assertNotNull(rig.session.run { saveNoticeText(saved, notSavedBecause, lastSaveFailed) }, "$case: nothing says the key is not saved")
            assertEquals(rig.key, app.wallets.notKept(app.wallets.ownKeys()), "$case: and no wallet is made from it")

            rig.refuse(null)
            stored.read = null
            assertFalse(app.wallets.lockRead(lockPresent = true), case)
            rig.assertOpensAs(changed, "pw", case)
        }
    }

    @Test
    fun aPassphraseOfAnotherKeyOnThePhoneIsRefusedAsBeforeWhileASaveIsOwed() {
        val store = FakeSecureStore()
        fun key(words: List<String>, passphrase: String) =
            fingerprintOfKey(words, passphrase).let { SoftwareAccountKey(words, it, "tpub-$it", "m/84'/1'/0'") }
        val session = OnboardingSession(
            SavedWallet(store),
            newKey = { p, _, _ -> key(PUBLIC_WORDS_24, p) },
            restoreKey = { w, p, _, _ -> key(w, p) },
            forgetScans = {},
            onPhone = { it == fingerprintOfKey(PUBLIC_WORDS_24, "taken") },
        )
        session.generateThisDevice()
        store.write = WriteResult.Unavailable(Why.Other)
        session.changeNewKeyPassphrase("pw")
        assertEquals(NOT_SAVED_LINE, session.lastError)
        val writes = store.writes.size
        session.changeNewKeyPassphrase("taken")
        assertEquals(ON_PHONE_LINE, session.lastError, "the refusal names its own reason")
        assertEquals("" to fingerprintOfKey(PUBLIC_WORDS_24), session.run { passphrase to fingerprint })
        assertEquals(writes, store.writes.size, "a refused passphrase was written")
        store.write = null
        session.flushPendingSave()
        assertEquals(session.fingerprint, assertIs<UnlockResult.Opened>(SavedWallet(store).openNow()).record.fingerprint)
    }

    /**
     * Issue #28: a sync on another thread may read the session between any two of its changes. Here one runs after every single change of
     * state, and none may lose the book or take a key for saved that the phone does not hold.
     */
    @Test
    fun aSyncAtAnyMomentOfAChangeKeepsTheBook(): Unit = runBlocking {
        for (saves in listOf(true, false)) for (change in Change.entries) {
            val case = "$change, saves=$saves"
            val rig = rig(later = false, change.from)
            rig.app.book.edit { it.copy(keys = listOf(SAVED_KEY)) }
            if (!saves) rig.refuse()
            var moments = 0
            var busy = false
            val problems = mutableSetOf<String>()
            val watch = Snapshot.registerGlobalWriteObserver {
                if (!busy) {
                    busy = true
                    moments++
                    if (rig.app.wallets.vaultOwners()?.fingerprints.isNullOrEmpty()) problems += "no owner"
                    if (rig.session.keptOnPhone && rig.copy().fingerprint != rig.session.fingerprint) problems += "a key the phone does not hold counts as kept"
                    rig.app.book.sync()
                    if (rig.app.book.current.keys != listOf(SAVED_KEY)) problems += "the book was dropped"
                    busy = false
                }
            }
            try {
                rig.session.changeNewKeyPassphrase(change.to)
            } finally {
                watch.dispose()
            }
            assertTrue(moments >= 3, "$case: the change was watched at $moments moments")
            assertEquals(emptySet(), problems, case)
            assertEquals(listOf(SAVED_KEY), rig.phone.open().book.current.keys, "$case: the book after a restart")
        }
    }

    /** The gate's retry of an owed save runs on another thread while the new key is being derived. */
    @Test
    fun anOwedSaveOnAnotherThreadWaitsForTheChangeAndNeitherIsLost(): Unit = runBlocking {
        for (saves in listOf(true, false)) {
            val store = FakeSecureStore()
            var whileDeriving: () -> Unit = {}
            fun key(words: List<String>, passphrase: String) =
                fingerprintOfKey(words, passphrase).let { SoftwareAccountKey(words, it, "tpub-$it", "m/84'/1'/0'") }
            val session = OnboardingSession(
                SavedWallet(store),
                newKey = { p, _, _ -> key(PUBLIC_WORDS_24, p) },
                restoreKey = { w, p, _, _ -> key(w, p).also { whileDeriving() } },
                forgetScans = {},
            )
            session.generateThisDevice()
            store.write = WriteResult.Unavailable(Why.Other)
            session.markAppLockEnabled()
            assertTrue(session.savePending)
            if (saves) store.write = null

            val background = CoroutineScope(Dispatchers.Default)
            var retry: Job? = null
            whileDeriving = {
                retry = background.launch { session.flushPendingSave() }
                runBlocking { withTimeoutOrNull(300) { retry?.join() } } // long enough for a retry that does not wait
            }
            session.changeNewKeyPassphrase("pw")
            assertNotNull(withTimeoutOrNull(10_000) { retry?.join() }, "saves=$saves: the retry never got its turn")

            val expected = if (saves) "pw" else ""
            assertEquals(expected to fingerprintOfKey(PUBLIC_WORDS_24, expected), session.run { passphrase to fingerprint }, "saves=$saves")
            assertEquals(SaveState.Saved, session.saved, "saves=$saves")
            assertEquals(if (saves) null else NOT_SAVED_LINE, session.lastError, "saves=$saves")
            store.write = null
            session.flushPendingSave()
            val copy = assertIs<UnlockResult.Opened>(SavedWallet(store).openNow()).record
            assertEquals(Triple(expected, session.fingerprint, true), Triple(copy.passphrase, copy.fingerprint, copy.appLockEnabled), "saves=$saves: the copy on the phone")
        }
    }

    private companion object {
        // The session's lines are private, and a user reads them, so a change of either must fail here.
        const val NOT_SAVED_LINE = "ยังไม่ได้เปลี่ยน passphrase · บันทึกลงเครื่องไม่สำเร็จ ลองตั้งอีกครั้ง"
        const val STALE_LINE = "ยังไม่ได้เปลี่ยน passphrase · กุญแจในเครื่องถูกแก้จากที่อื่นแล้ว ปิดแอปแล้วเปิดใหม่"
        const val ON_PHONE_LINE = "กระเป๋านี้อยู่ในเครื่องนี้แล้ว"
        val SAVED_KEY = SavedKey("key_1", "Jade", "cccc3333", "tpub-cccc3333", "m/48'/1'/0'/2'", KeySourceLabel.Jade, verified = true)
    }
}

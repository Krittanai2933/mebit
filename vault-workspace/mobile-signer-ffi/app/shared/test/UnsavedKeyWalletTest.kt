package com.mebit.app.data

import com.mebit.app.Place
import com.mebit.app.ReadResult
import com.mebit.app.StoreProbe
import com.mebit.app.Why
import com.mebit.app.WriteMode
import com.mebit.app.WriteResult
import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.SoftwareAccountKey
import com.mebit.ffi.signer.WalletFileFormat
import com.mebit.ffi.signer.WalletImport
import com.mebit.ffi.signer.WalletKey
import com.mebit.ffi.signer.WalletKind
import com.mebit.ffi.signer.WalletShape
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val JADE_KEY = "cccc3333"
private const val TREZOR_KEY = "dddd4444"

/** GitHub issue #29: no wallet is made from a phone key that this phone does not hold, so no wallet outlives its key. */
class UnsavedKeyWalletTest {
    /** The two ways a finished key is in memory only: its first save failed, and then with a passphrase set since, which has no copy to go back to. */
    private enum class Failure { FirstSave, Passphrase }

    /** A phone with a Jade and a Safe 7 key, one app run on it, and its phone key past setup and backed up. */
    private class Rig(val phone: NamedPhone, val app: NamedApp, val key: OpenWallet) {
        val fingerprint: String get() = key.session.fingerprint
        val stored get() = phone.shelf.places.getValue(key.place)

        /** The phone key with both devices' keys, as Choose Keys ticks them. */
        fun picks(vararg fingerprints: String = arrayOf(fingerprint, JADE_KEY, TREZOR_KEY)): List<SavedKey> =
            fingerprints.map { fp -> app.keyring.keys.single { it.fingerprint == fp } }

        fun refuse(why: Why? = Why.Other) {
            stored.write = why?.let { WriteResult.Unavailable(it) }
        }

        /** What every refusal must leave alone: the stored book, its writes, and the wallets on screen. */
        fun book() = Triple(phone.book.text, phone.book.writes, app.book.current)
    }

    private suspend fun finished(refuseFirstSave: Boolean = false, passphrase: String? = null): Rig {
        val phone = NamedPhone()
        val app = phone.open()
        app.addDeviceKey(WalletKind.JADE, JADE_KEY)
        app.addDeviceKey(WalletKind.TREZOR_SAFE7, TREZOR_KEY)
        if (refuseFirstSave) phone.shelf.places.values.forEach { it.write = WriteResult.Unavailable(Why.Other) }
        val rig = Rig(phone, app, app.createKey(wordsOfKey(7)))
        passphrase?.let(rig.key.session::changeNewKeyPassphrase)
        rig.key.session.markBackupConfirmed()
        rig.key.session.endFirstSetup()
        app.book.sync()
        return rig
    }

    private suspend fun unsaved(failure: Failure): Rig = when (failure) {
        Failure.FirstSave -> finished(refuseFirstSave = true)
        Failure.Passphrase -> finished(refuseFirstSave = true, passphrase = "pw").also { assertEquals("pw", it.key.session.passphrase) }
    }

    /** The next launch finds [vault], and its key [fingerprint] signs on this phone. */
    private suspend fun assertSurvives(rig: Rig, vault: CreatedVault, fingerprint: String, case: String = "") {
        val later = rig.phone.open()
        assertEquals(listOf(vault), later.book.current.vaults, "$case: the wallet after a restart")
        val signers = keySigners(vault, later.wallets.listed.map { it.session }, later.keyring.keys)
        assertIs<KeySigner.Phone>(signers[vault.keyFingerprints.indexOf(fingerprint)], "$case: this phone signs for its key after a restart")
        assertEquals(emptySet(), deletedKeys(vault, later.wallets.wholeKeyring(later.book)), "$case: no key of it is gone")
    }

    @Test
    fun aKeyThePhoneCouldNotKeepMakesNoWalletAndNoneShowsAfterARestart(): Unit = runBlocking {
        for (failure in Failure.entries) {
            val rig = unsaved(failure)
            val draft = rig.app.wizard()
            val plan = rig.app.planOf(rig.picks(), draft)
            val before = rig.book()

            repeat(2) { assertEquals(VaultCreate.KeyNotSaved(rig.key), draft.create(plan), "$failure, tap ${it + 1}") }
            assertEquals(before, rig.book(), "$failure: nothing was written")

            val later = rig.phone.open()
            assertEquals(emptyList(), later.book.current.vaults, "$failure: no wallet after a restart")
            assertEquals(listOf(JADE_KEY, TREZOR_KEY), later.book.current.keys.map { it.fingerprint }, "$failure: the devices' keys stay")
            assertFalse(later.wallets.listed.any { it.session.fingerprint == rig.fingerprint }, "$failure: the key never reached the phone")
        }
    }

    @Test
    fun theSameTapMakesTheWalletOnceTheStoreWorksAndItSurvivesARestart(): Unit = runBlocking {
        for (failure in Failure.entries) {
            for (refusedFirst in listOf(false, true)) {
                val case = "$failure, refusedFirst=$refusedFirst"
                val rig = unsaved(failure)
                val draft = rig.app.wizard()
                val plan = rig.app.planOf(rig.picks(), draft)
                if (refusedFirst) assertIs<VaultCreate.KeyNotSaved>(draft.create(plan), case)

                rig.refuse(null)
                val made = assertIs<VaultCreate.Made>(draft.create(plan), case).vault
                assertEquals(listOf(made), rig.app.book.current.vaults, case)
                assertSurvives(rig, made, rig.fingerprint, case)
            }
        }
    }

    @Test
    fun aKeyTheStoreCannotSealYetIsRefusedUntilItCan(): Unit = runBlocking {
        for (why in listOf(Why.TryLater, Why.NoScreenLock)) {
            val rig = unsaved(Failure.FirstSave)
            rig.refuse(why)
            val draft = rig.app.wizard()
            val plan = rig.app.planOf(rig.picks(), draft)
            assertIs<VaultCreate.KeyNotSaved>(draft.create(plan), "$why")
            assertEquals(why, rig.key.session.notSavedBecause, "Review's line names the reason of this tap's try")
            rig.refuse(null)
            assertSurvives(rig, assertIs<VaultCreate.Made>(draft.create(plan), "$why").vault, rig.fingerprint, "$why")
        }
    }

    /** The unsaved key is the later one, because no key can be added beside a first one the phone did not save. */
    @Test
    fun ofTwoPhoneKeysOnlyTheUnsavedOneStopsAWallet(): Unit = runBlocking {
        val phone = NamedPhone()
        val app = phone.open()
        app.addDeviceKey(WalletKind.JADE, JADE_KEY)
        app.addDeviceKey(WalletKind.TREZOR_SAFE7, TREZOR_KEY)
        val good = app.wallets.at(app.importKey(1).place).session.fingerprint
        phone.shelf.places.getValue(Place.all[1]).write = WriteResult.Unavailable(Why.Other)
        val key = app.createKey(wordsOfKey(7))
        assertEquals(Place.all[1] to SaveState.NotSaved, key.place to key.session.saved)
        val rig = Rig(phone, app, key)
        key.session.markBackupConfirmed()
        key.session.endFirstSetup()

        val draft = app.wizard()
        assertEquals(VaultCreate.KeyNotSaved(key), draft.create(app.planOf(rig.picks(good, rig.fingerprint, JADE_KEY), draft)))
        assertEquals(emptyList(), app.book.current.vaults)

        val made = app.addVault(rig.picks(good, JADE_KEY, TREZOR_KEY))
        assertSurvives(rig, made, good, "the saved key's wallet, with the unsaved key left out")
    }

    @Test
    fun aPassphraseClearedBackToNoneAfterItsSaveFailedLeavesTheKeyThePhoneHolds(): Unit = runBlocking {
        val phone = NamedPhone()
        val app = phone.open()
        app.addDeviceKey(WalletKind.JADE, JADE_KEY)
        app.addDeviceKey(WalletKind.TREZOR_SAFE7, TREZOR_KEY)
        val rig = Rig(phone, app, app.createKey(wordsOfKey(7)))
        val plain = rig.fingerprint
        rig.refuse()
        rig.key.session.changeNewKeyPassphrase("pw")
        rig.key.session.changeNewKeyPassphrase("")
        rig.key.session.endFirstSetup()
        assertEquals(plain, rig.fingerprint)
        assertTrue(rig.key.session.lastSaveFailed, "the store still refuses")
        rig.key.session.markBackupConfirmed()
        assertSurvives(rig, app.addVault(rig.picks()), plain)
    }

    /** GitHub issue #128: the change is undone, so the key shown is the one the phone holds, and its wallets outlive a restart. */
    @Test
    fun aPassphraseThatWasNotSavedLeavesAKeyThatMakesBothKindsOfWallet(): Unit = runBlocking {
        val rig = finished()
        val phone = rig.phone
        val key = rig.app.createKey(wordsOfKey(8))
        val later = Rig(phone, rig.app, key)
        val plain = later.fingerprint
        later.refuse()
        key.session.changeNewKeyPassphrase("pw")
        key.session.markBackupConfirmed()
        key.session.endFirstSetup()
        assertTrue(key.session.savePending, "the store still refuses")

        val single = assertIs<SingleSigAdd.Added>(rig.app.singleSigs.add(AddressType.NATIVE_SEGWIT, rig.app.accountKey(plain, AddressType.NATIVE_SEGWIT))).wallet
        assertSurvives(later, rig.app.addVault(later.picks()), plain)
        assertIs<PhoneKeyLink.Present>(phone.open().singleSigs.keyLink(single), "the one-key wallet's key is on the phone after a restart")
    }

    @Test
    fun aKeyThePhoneHoldsIsNotRefusedWhileAnotherSaveOfItIsOwed(): Unit = runBlocking {
        val rig = finished()
        rig.refuse()
        rig.key.session.markAppLockEnabled()
        assertTrue(rig.key.session.savePending && rig.key.session.lastSaveFailed)
        assertSurvives(rig, rig.app.addVault(rig.picks()), rig.fingerprint)
    }

    /** Another instance of the app erased the key, as a Forget does, so the phone no longer holds what this session last wrote. */
    @Test
    fun aKeyAnotherInstanceForgotMakesNoWalletAndIsNeverWrittenBack(): Unit = runBlocking {
        // The Replace that meets the change runs before the tap, or it is the tap's own retry.
        for (atTheTap in listOf(false, true)) {
            val case = "atTheTap=$atTheTap"
            val rig = finished()
            if (atTheTap) {
                rig.refuse()
                rig.key.session.markAppLockEnabled()
                rig.refuse(null)
            }
            rig.stored.erase()
            if (!atTheTap) rig.key.session.markAppLockEnabled()

            val draft = rig.app.wizard()
            val plan = rig.app.planOf(rig.picks(), draft)
            repeat(2) { assertEquals(VaultCreate.KeyNotSaved(rig.key), draft.create(plan), "$case, tap ${it + 1}") }
            assertEquals(SingleSigAdd.KeyNotSaved, rig.app.singleSigs.add(AddressType.NATIVE_SEGWIT, rig.app.accountKey(rig.fingerprint, AddressType.NATIVE_SEGWIT)), case)
            val later = rig.phone.open()
            assertEquals(emptyList(), later.wallets.listed, "$case: the forgotten key stays forgotten")
            assertEquals(emptyList(), later.book.current.vaults, case)
            assertEquals(emptyList(), later.book.current.singleSigs, case)
        }
    }

    /** App Lock's read-back found that no key opens the copy, as after the screen lock was removed. */
    @Test
    fun aKeyWhoseCopyNoLongerOpensMakesAWalletOnlyOnceItIsSavedAgain(): Unit = runBlocking {
        val rig = finished()
        rig.stored.read = ReadResult.KeyGone
        assertIs<UnlockResult.Unavailable>(rig.key.session.proveSavedCopy("test"))
        rig.refuse()
        val draft = rig.app.wizard()
        val plan = rig.app.planOf(rig.picks(), draft)
        assertEquals(VaultCreate.KeyNotSaved(rig.key), draft.create(plan))
        assertEquals(emptyList(), rig.app.book.current.vaults)

        rig.refuse(null)
        val made = assertIs<VaultCreate.Made>(draft.create(plan)).vault
        rig.stored.read = null // the copy just written opens
        assertSurvives(rig, made, rig.fingerprint)
    }

    /** How the app learns that the screen lock was removed and set again: it saw the phone without one, or its probe finds the copies' key gone. */
    private enum class LockSetAgain { Seen, WhileAway }

    /** The lock was removed and set again, so no key opens the copy, and [refused] is what the store answers to the save this owes. */
    private suspend fun lockSetAgain(how: LockSetAgain, refused: Why? = Why.TryLater): Rig {
        val rig = finished()
        rig.refuse(refused)
        rig.stored.read = ReadResult.KeyGone
        rig.returns(how)
        return rig
    }

    private fun Rig.returns(how: LockSetAgain) {
        if (how == LockSetAgain.Seen) app.wallets.lockRead(lockPresent = false) else phone.shelf.probe = StoreProbe.KeyGone
        app.wallets.lockRead(lockPresent = true)
        phone.shelf.probe = null // the first try made the store's new key, so the probe finds nothing wrong from here on, though the copy is dead
    }

    /** The store works again: the next save lands, and that copy opens. */
    private fun Rig.works() {
        refuse(null)
        stored.read = null
    }

    private suspend fun Rig.addOneKey(): SingleSigAdd =
        app.singleSigs.add(AddressType.NATIVE_SEGWIT, app.accountKey(fingerprint, AddressType.NATIVE_SEGWIT))

    @Test
    fun noWalletOfEitherKindIsMadeWhileTheCopyOfItsKeyMayNotOpen(): Unit = runBlocking {
        for (how in LockSetAgain.entries) {
            val rig = lockSetAgain(how)
            assertEquals(SaveState.Saved, rig.key.session.saved, "$how: the copy is still there")
            val draft = rig.app.wizard()
            val plan = rig.app.planOf(rig.picks(), draft)
            val before = rig.book()
            repeat(2) {
                rig.app.wallets.lockRead(lockPresent = true) // the gate's own tries fail between the taps
                assertEquals(VaultCreate.KeyNotSaved(rig.key), draft.create(plan), "$how, tap ${it + 1}")
                assertEquals(SingleSigAdd.KeyNotSaved, rig.addOneKey(), "$how, tap ${it + 1}")
            }
            assertEquals(before, rig.book(), "$how: nothing was written")

            val later = rig.phone.open()
            assertEquals(emptyList(), later.wallets.listed, "$how: the key is gone after a restart")
            assertEquals(emptyList(), later.book.current.vaults, "$how: and no wallet outlived it")
            assertEquals(emptyList(), later.book.current.singleSigs, "$how")
        }
    }

    @Test
    fun theSaveARemovedLockOwesLetsTheWalletBeMadeOnceItWorks(): Unit = runBlocking {
        for (how in LockSetAgain.entries) {
            for (byTheGate in listOf(true, false)) {
                for (refusedFirst in listOf(false, true)) {
                    val case = "$how, byTheGate=$byTheGate, refusedFirst=$refusedFirst"
                    val rig = lockSetAgain(how)
                    val draft = rig.app.wizard()
                    val plan = rig.app.planOf(rig.picks(), draft)
                    if (refusedFirst) assertIs<VaultCreate.KeyNotSaved>(draft.create(plan), case)

                    rig.works()
                    if (byTheGate) assertFalse(rig.app.wallets.lockRead(lockPresent = true), "$case: the gate's try saves it")
                    val writes = rig.stored.writes.size
                    val made = assertIs<VaultCreate.Made>(draft.create(plan), case).vault
                    assertIs<SingleSigAdd.Added>(rig.addOneKey(), case)
                    assertEquals(writes + if (byTheGate) 0 else 1, rig.stored.writes.size, "$case: one save in all")
                    assertSurvives(rig, made, rig.fingerprint, case)
                }
            }
        }
    }

    @Test
    fun aOneKeyWalletsOwnTapSavesTheKeyAgainAfterARemovedLock(): Unit = runBlocking {
        for (how in LockSetAgain.entries) {
            val rig = lockSetAgain(how)
            assertEquals(SingleSigAdd.KeyNotSaved, rig.addOneKey(), "$how")
            rig.works()
            val made = assertIs<SingleSigAdd.Added>(rig.addOneKey(), "$how").wallet
            val later = rig.phone.open()
            assertIs<PhoneKeyLink.Present>(later.singleSigs.keyLink(made), "$how: its key is on the phone after a restart")
        }
    }

    /** Any later save writes the whole record under the new key, so it ends the doubt too, and a key is never refused for good. */
    @Test
    fun aLockThatComesAndGoesNeverStopsAKeyWhoseSavesWork(): Unit = runBlocking {
        val rig = finished()
        repeat(3) { rig.returns(if (it % 2 == 0) LockSetAgain.Seen else LockSetAgain.WhileAway) }
        assertSurvives(rig, rig.app.addVault(rig.picks()), rig.fingerprint, "saves worked at every return")

        rig.refuse()
        rig.returns(LockSetAgain.Seen)
        assertFalse(rig.key.session.keptOnPhone)
        rig.refuse(null)
        rig.key.session.markAppLockEnabled()
        rig.refuse()
        rig.key.session.markBackupConfirmed()
        assertTrue(rig.key.session.lastSaveFailed, "an ordinary save is owed again")
        assertTrue(rig.key.session.keptOnPhone, "but the copy of the save before it opens")
    }

    @Test
    fun ofTwoKeysAfterARemovedLockOnlyTheOneNotSavedAgainStopsAWallet(): Unit = runBlocking {
        for (how in LockSetAgain.entries) {
            val rig = finished()
            val other = rig.app.wallets.at(rig.app.importKey(1).place)
            rig.refuse(Why.TryLater)
            rig.stored.read = ReadResult.KeyGone
            rig.returns(how)
            val draft = rig.app.wizard()
            assertEquals(VaultCreate.KeyNotSaved(rig.key), draft.create(rig.app.planOf(rig.picks(other.session.fingerprint, rig.fingerprint, JADE_KEY), draft)), "$how")
            val made = rig.app.addVault(rig.picks(other.session.fingerprint, JADE_KEY, TREZOR_KEY))
            assertSurvives(rig, made, other.session.fingerprint, "$how: the key saved again")
        }
    }

    /** iOS deletes the item itself when the passcode is removed. The app saw the phone without one, so it writes the key back. */
    @Test
    fun aKeyIosDeletedWithThePasscodeMakesAWalletOnlyOnceItIsWrittenBack(): Unit = runBlocking {
        val rig = finished()
        rig.stored.osDeletes()
        rig.refuse(Why.NoScreenLock)
        rig.app.wallets.lockRead(lockPresent = false)
        val draft = rig.app.wizard()
        val plan = rig.app.planOf(rig.picks(), draft)
        assertEquals(VaultCreate.KeyNotSaved(rig.key), draft.create(plan))
        rig.refuse(null)
        assertSurvives(rig, assertIs<VaultCreate.Made>(draft.create(plan)).vault, rig.fingerprint)
    }

    @Test
    fun aSessionWithNoStoreNeverCountsAsKept() {
        val session = OnboardingSession(newKey = { _, _, _ -> SoftwareAccountKey(wordsOfKey(7), JADE_KEY, "tpub-memory", multisigAccount(KeyNetwork.TEST)) })
        session.generateThisDevice()
        assertTrue(session.fingerprint.isNotEmpty())
        assertFalse(session.keptOnPhone)
        assertFalse(OnboardingSession().keptOnPhone, "nor one with no key at all")
    }

    /** An older build kept the pay-twice guard in the key's record, and the guard file cannot take it, so no save of the record may land. */
    @Test
    fun aGuardFileThatStopsTheSaveStopsNoWalletOfAKeyThePhoneHoldsAndTheGuardStays(): Unit = runBlocking {
        val words = wordsOfKey(3)
        val fingerprint = fingerprintOfKey(words)
        val phone = NamedPhone()
        val record = v1Bytes(words = words.joinToString(" ").encodeToByteArray(), flags = 8 or 1, fingerprint = fingerprint.encodeToByteArray())
        phone.shelf.places.getValue(Place.FIRST).write(record + sendSection(TEST_TXID.encodeToByteArray(), 900L), WriteMode.Create)
        phone.guards.failWrite = true
        val app = phone.open()
        val rig = Rig(phone, app, app.wallets.at(Place.FIRST))
        app.addDeviceKey(WalletKind.JADE, JADE_KEY)
        app.addDeviceKey(WalletKind.TREZOR_SAFE7, TREZOR_KEY)
        assertTrue(rig.key.session.backupConfirmed && rig.key.session.savePending, "the save waits for the guard file")

        val writes = rig.stored.writes.size
        val made = app.addVault(rig.picks())
        assertEquals(writes, rig.stored.writes.size, "no save dropped the guard from the record")
        assertSurvives(rig, made, fingerprint)
        assertEquals(TEST_TXID, (phone.open().wallets.at(Place.FIRST).session.unconfirmedSend() as? UnconfirmedSend)?.txid)
    }

    /** One phrase in a Jade and in the phone: the Keyring shows the Jade's key and hides the phone's, and the Jade can always sign. */
    @Test
    fun aDevicesKeyOfTheSameWordsIsNotRefusedForTheUnsavedPhoneKeyItHides(): Unit = runBlocking {
        for (failure in Failure.entries) {
            for (source in listOf(KeySourceLabel.Jade, KeySourceLabel.TrezorSafe7, KeySourceLabel.MebitOther)) {
                val case = "$failure, $source"
                val rig = unsaved(failure)
                val other = SavedKey("key_3_${rig.fingerprint}", "other", rig.fingerprint, "tpub-other", multisigAccount(KeyNetwork.TEST), source, verified = true)
                rig.app.book.edit { it.copy(keys = it.keys + other) }
                assertEquals(source, rig.picks().first().source, "$case: the phone's own key is hidden")

                val made = rig.app.addVault(rig.picks())
                val later = rig.phone.open()
                assertEquals(listOf(made), later.book.current.vaults, case)
                assertEquals(other, vaultKey(made, 0, xpubsIn(made.bsms).first(), later.keyring.keys), case)
            }
        }
    }

    @Test
    fun aDoubleTapThroughARefusalAndARetryMakesOneWallet(): Unit = runBlocking {
        val rig = unsaved(Failure.Passphrase)
        val draft = rig.app.wizard()
        val plan = rig.app.planOf(rig.picks(), draft)
        repeat(2) { assertIs<VaultCreate.KeyNotSaved>(draft.create(plan)) }
        rig.refuse(null)
        val first = draft.create(plan)
        val after = rig.book()
        assertEquals(first, draft.create(plan))
        // The key can stop being kept between two taps, here because another instance of the app forgot it. The wallet is there by then.
        rig.stored.erase()
        rig.key.session.markAppLockEnabled()
        assertFalse(rig.key.session.keptOnPhone)
        assertEquals(first, draft.create(plan), "a wallet already made stays made")
        assertEquals(after, rig.book(), "the later taps wrote nothing")
        assertEquals("vault_1", assertIs<VaultCreate.Made>(first).vault.id, "the refused taps used up no number")
        assertEquals(1, rig.app.book.current.vaults.size)
    }

    @Test
    fun onAPhoneThatSavesNothingChanges(): Unit = runBlocking {
        val rig = finished()
        val activity = rig.phone.keyStoreActivity()
        val made = rig.app.addVault(rig.picks())
        assertEquals("Wallet 1" to "vault_1", made.name to made.id)
        assertEquals(listOf(rig.fingerprint, JADE_KEY, TREZOR_KEY), made.keyFingerprints.sortedBy { it != rig.fingerprint })
        assertEquals(activity, rig.phone.keyStoreActivity(), "making a wallet wrote no key")
        assertSurvives(rig, made, rig.fingerprint)
    }

    @Test
    fun aOneKeyWalletIsMadeByTheTapThatFindsTheStoreWorking(): Unit = runBlocking {
        for (failure in Failure.entries) {
            val rig = unsaved(failure)
            val key = rig.app.accountKey(rig.fingerprint, AddressType.NATIVE_SEGWIT)
            val before = rig.book()
            assertEquals(SingleSigAdd.KeyNotSaved, rig.app.singleSigs.add(AddressType.NATIVE_SEGWIT, key), "$failure")
            assertEquals(before, rig.book(), "$failure: nothing was written")
            rig.refuse(null)
            val made = assertIs<SingleSigAdd.Added>(rig.app.singleSigs.add(AddressType.NATIVE_SEGWIT, key), "$failure").wallet
            val later = rig.phone.open()
            assertEquals(listOf(made), later.singleSigs.all, "$failure")
            assertIs<PhoneKeyLink.Present>(later.singleSigs.keyLink(made), "$failure: its key is on the phone after a restart")
        }
    }

    /** The wallet of a file exists already, somewhere else, so the phone lists it, and says after a restart that this key of it is gone. */
    @Test
    fun aWalletFileThatNamesAnUnsavedPhoneKeyStillComesInAndLaterShowsTheKeyGone(): Unit = runBlocking {
        val rig = unsaved(Failure.Passphrase)
        val picks = rig.picks()
        val shape = WalletShape(2u, picks.map { WalletKey(it.fingerprint, it.derivationPath, it.xpub) }, "addr-2-" + picks.joinToString("+") { it.xpub }, 0uL)
        val file = WalletImport(walletDescriptor(2, picks), shape, WalletFileFormat.BSMS, null)
        val added = assertIs<ImportSaved.Added>(rig.app.wizard().import(file, "shared.bsms", rig.app.keyring.keys)).vault

        val later = rig.phone.open()
        assertEquals(listOf(added), later.book.current.vaults)
        assertNull(vaultKey(added, 0, xpubsIn(added.bsms).first(), later.keyring.keys))
        assertEquals(setOf(0), deletedKeys(added, assertNotNull(later.wallets.wholeKeyring(later.book))))
    }
}

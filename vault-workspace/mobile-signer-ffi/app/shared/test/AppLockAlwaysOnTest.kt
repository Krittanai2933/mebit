package com.mebit.app.data

import com.mebit.app.BiometricResult
import com.mebit.app.Marker
import com.mebit.app.Place
import com.mebit.app.ReadResult
import com.mebit.app.Why
import com.mebit.app.WriteMode
import com.mebit.app.WriteResult
import com.mebit.app.feature.onboarding.readBackScan
import com.mebit.app.feature.onboarding.scanOpens
import com.mebit.app.navigation.Boot
import com.mebit.app.navigation.MovieRoute
import com.mebit.app.navigation.WalletGateState
import com.mebit.app.navigation.endSetup
import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.SoftwareAccountKey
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
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

/**
 * App Lock has no off. It covers the app after a minute away on every phone that holds something to use, and never over the 24 words of a
 * first setup before its App Lock step, because a phone that cannot check its owner would shut the user out of words that exist nowhere
 * else. Each [Run] is a process of the app over what the phone kept, wired as WalletGate wires it, with a fake derivation.
 */
class AppLockAlwaysOnTest {
    private val p1 = Place.FIRST

    private class Phone(val network: KeyNetwork = KeyNetwork.TEST) {
        val shelf = FakeShelf(Marker.Absent, network)
        val storage = FakeVaultsStorage()

        suspend fun open(): Run = Run(this).also { it.start() }
    }

    private class Run(private val phone: Phone) {
        lateinit var book: SavedVaults
        private val clock = TestTimeSource()
        private val lock = AppLockState(clock)
        private var fresh = 40

        private fun key(words: List<String>, passphrase: String) =
            fingerprintOfKey(words, passphrase).let { SoftwareAccountKey(words, it, "tpub-$it", multisigAccount(phone.network)) }

        val wallets = Wallets(
            phone.shelf,
            forgetBook = { phone.storage.delete() },
            forgetScans = {},
            newKey = { p, _, _ -> key(wordsOfKey(fresh++), p) },
            restoreKey = { w, p, _, _ -> key(w, p) },
            bookHardware = { book.current.hardware },
            bookKeyName = { book.current.phoneKeyNames[it] },
            bookAnswersAppLock = { book.answersAppLock() },
            probeBook = phone.storage::probe,
        )

        init {
            book = SavedVaults(
                phone.storage,
                phone.network,
                owners = { wallets.vaultOwners() },
                deriveAddress = { _, _ -> ADDR },
                describe = { _, _ -> WalletShape(1u, emptyList(), ADDR, 141uL) },
                onSaved = { phone.shelf.store(Place.FIRST).writeMarker(Marker.Kept) },
                afterSync = { wallets.moveAppLockInto(book) },
            )
        }

        val gate = WalletGateState(wallets)
        val names = Names(book, wallets)

        /** The screen this run opens on, or null while it stays locked. */
        var route: MovieRoute? = null

        suspend fun start() {
            if (gate.boot == Boot.Locked) gate.unlock("test")
            route = when (val boot = gate.boot) {
                Boot.Onboarding -> MovieRoute.Welcome
                is Boot.Open -> boot.route
                else -> null
            }
            if (route != null) book.sync()
        }

        /** Whether the lock covers the app when the user comes back after [away]. */
        fun coveredAfter(away: Duration): Boolean {
            lock.onBackground()
            clock += away
            lock.onForeground(wallets.appLockInForce(book))
            return lock.locked.also { lock.unlock() }
        }

        /** Shown after more than a minute away and not after less, which a rule that is not in force never is. */
        fun assertInForce(case: String) {
            assertTrue(wallets.appLockInForce(book), "$case: in force")
            assertTrue(coveredAfter(61.seconds), "$case: covered after 61 seconds away")
            assertFalse(coveredAfter(60.seconds), "$case: not after 60")
        }

        fun assertNotInForce(case: String) {
            assertFalse(wallets.appLockInForce(book), "$case: not in force")
            assertFalse(coveredAfter(1.hours), "$case: nothing covers the app after an hour away")
        }

        val session: OnboardingSession get() = wallets.at(Place.FIRST).session

        /**
         * The App Lock step of the key at [place], as AppLockScreen and NavGraph's onDone run it: a saved copy is read back, and [link] is
         * the passcode link. False while the step holds the user.
         */
        suspend fun appLockStep(place: Place = Place.FIRST, link: Boolean = false, owner: BiometricResult = BiometricResult.Success): Boolean {
            val w = wallets.at(place)
            val readBack = w.session.holdsCopy
            val result = if (readBack) readBackScan(w.session.proveSavedCopy("test")) else owner
            if (!scanOpens(result, enable = true, allowPasscode = link, copyGivenUp = readBack && !w.session.holdsCopy)) return false
            if (result == BiometricResult.Success) w.session.markAppLockEnabled()
            book.edit { it.copy(appLock = true) }
            endSetup(w.session)
            return true
        }

        /** Create from Add Key, up to Key Created. */
        fun addKey(): OpenWallet = assertNotNull(wallets.beginAdd(), "${wallets.addRefusal()}").also {
            it.session.generateThisDevice()
            assertEquals(SaveState.Saved, it.session.saved)
            book.sync()
        }

        /** Skips the backup of a key added after first setup, which ends its setup on the Keyring with no App Lock step. */
        fun endAdd(w: OpenWallet) {
            names.settlePhoneKey(w.place, isNew = false)
            endSetup(w.session)
            book.sync()
        }

        suspend fun delete(w: OpenWallet) = assertEquals(KeyRemoval.Removed, wallets.removeKey(w, book, ownerCheck = { true }))
    }

    /** What a book may hold for the user to use, one kind at a time. */
    private fun usable(network: KeyNetwork): List<Pair<String, (VaultBook) -> VaultBook>> {
        val jade = PUBLIC_JADE_WALLET.copy(address = ADDR, network = network)
        val sig = SingleSigRecord("sig_1", "กระเป๋า", AddressType.NATIVE_SEGWIT, PUBLIC_FINGERPRINT, jade.xpub, ADDR, network = network)
        val vault = CreatedVault(
            "vault_1", "Wallet 1", 2, 3, CustodyPolicy.PersonalCustody, ADDR,
            "BSMS 1.0\nwsh(sortedmulti(2,[aaaa0000/48'/1'/0'/2']tpubA,[bbbb0000/48'/1'/0'/2']tpubB,[cccc0000/48'/1'/0'/2']tpubC))\n/0/*,/1/*\n$ADDR",
            listOf("AAAA0000", "BBBB0000", "CCCC0000"),
        )
        return listOf(
            "a Jade's key" to { it.copy(keys = listOf(deviceKey(KeySourceLabel.Jade, network))) },
            "a Safe 7's key" to { it.copy(keys = listOf(deviceKey(KeySourceLabel.TrezorSafe7, network))) },
            "another phone's key" to { it.copy(keys = listOf(deviceKey(KeySourceLabel.MebitOther, network))) },
            "a Jade's wallet" to { it.copy(hardware = listOf(jade), lastHardwareNumber = 1) },
            "a Safe 7's wallet" to { it.copy(hardware = listOf(jade.copy(kind = WalletKind.TREZOR_SAFE7)), lastHardwareNumber = 1) },
            "a one-key wallet whose key is gone" to { it.copy(singleSigs = listOf(sig), lastSingleSigNumber = 1) },
            "a several-key wallet" to { it.copy(vaults = listOf(vault), lastVaultNumber = 1) },
        )
    }

    private fun deviceKey(source: KeySourceLabel, network: KeyNetwork) =
        SavedKey("key_1_aaaa0001", "Device", "aaaa0001", "tpub-device", multisigAccount(network), source, verified = true)

    // --- Not in force: an empty phone, and a first setup before its App Lock step.

    @Test
    fun nothingCoversAnEmptyPhoneOrTheWordsOfAFirstSetupBeforeItsAppLockStep(): Unit = runBlocking {
        for (network in KeyNetwork.entries) {
            val steps = listOf<Pair<String, Run.() -> Unit>>(
                "Welcome" to {},
                "Key Created" to { session.generateThisDevice() },
                "Key Created, once the book was read" to { book.sync() },
                "the key's name saved a book" to { assertEquals(NameSave.Saved, names.rename(NameTarget.PhoneKey(p1), "กุญแจแม่")) },
                "Backup Words after a passphrase" to { session.changeNewKeyPassphrase("a test passphrase"); book.sync() },
                "Verify Words passed" to { session.markBackupConfirmed() },
            )
            // Killed after each step: the next launch opens the App Lock step, which nothing covers either.
            for (stop in steps.indices) {
                val phone = Phone(network)
                val run = phone.open()
                assertEquals(MovieRoute.Welcome, run.route)
                for ((name, step) in steps.take(stop + 1)) {
                    run.step()
                    run.assertNotInForce("$network, $name")
                }
                if (stop == 0) continue
                repeat(2) {
                    val later = phone.open()
                    assertEquals(MovieRoute.AppLock, later.route, "$network, killed at ${steps[stop].first}")
                    later.assertNotInForce("$network, killed at ${steps[stop].first}, launch ${it + 2}")
                    assertEquals(run.session.words, later.session.words, "the words are there")
                }
            }
        }
    }

    @Test
    fun nothingCoversAFirstImportOrAKeyThePhoneCouldNotSaveBeforeTheAppLockStepAndTheStepPutsItInForce(): Unit = runBlocking {
        val imported = Phone().open()
        imported.session.restoreFromWords(wordsOfKey(1))
        imported.book.sync()
        imported.assertNotInForce("a first import")
        assertTrue(imported.appLockStep())
        imported.assertInForce("a first import, after its App Lock step")

        for (why in listOf(Why.NoScreenLock, Why.TryLater, Why.Other)) {
            val phone = Phone()
            phone.shelf.places.getValue(p1).write = WriteResult.Unavailable(why)
            val run = phone.open()
            run.session.generateThisDevice()
            assertEquals(SaveState.NotSaved, run.session.saved, "the words are in memory only, $why")
            run.book.sync()
            run.assertNotInForce("a key the phone could not save, $why")
            assertFalse(run.appLockStep(owner = BiometricResult.Unavailable("x")), "the first button waits, $why")
            run.assertNotInForce("still on the App Lock step, $why")
            assertTrue(run.appLockStep(link = true, owner = BiometricResult.Unavailable("x")), "the link goes on, $why")
            run.assertInForce("past the App Lock step, $why")
        }
    }

    @Test
    fun aForgetAndANewFirstSetupInTheSameRunAreNotInForceEither(): Unit = runBlocking {
        val phone = Phone()
        phone.open().run {
            session.generateThisDevice()
            assertTrue(appLockStep())
        }
        phone.shelf.refuse = ReadResult.Cancelled
        val run = phone.open()
        assertNull(run.route, "the owner cancelled the unlock")
        phone.shelf.refuse = null
        run.gate.forget("test")
        assertEquals(Boot.Onboarding, run.gate.boot)
        run.book.sync() // as the navigation host reads it when Welcome opens
        run.assertNotInForce("Welcome after a Forget")
        run.session.generateThisDevice()
        run.book.sync()
        run.assertNotInForce("the 24 words of the key made after a Forget")
    }

    // --- In force: everything the user can use.

    @Test
    fun anythingInTheBookIsInForceWhateverItsAnswerAndWithNoneOnlyAUsableKeyIs(): Unit = runBlocking {
        for (network in KeyNetwork.entries) for (answer in listOf(null, true, false)) {
            for ((name, put) in usable(network)) {
                val case = "$network, $name, answer $answer"
                val phone = Phone(network)
                phone.open().run {
                    book.edit { put(it).copy(appLock = answer) }
                    assertInForce(case)
                }
                repeat(2) {
                    val later = phone.open()
                    assertEquals(MovieRoute.VaultList, later.route, "$case, launch ${it + 2}")
                    assertTrue(later.book.judged && later.book.health == VaultsHealth.Ok, "$case: the book was read, or this proves nothing: ${later.book.health}")
                    assertEquals(answer, later.book.current.appLock, "$case: the answer is as it was stored")
                    later.assertInForce("$case, launch ${it + 2}")
                }
            }
            val empty = Phone(network).open()
            empty.book.edit { it.copy(appLock = answer, lastVaultNumber = 3, lastHardwareNumber = 2, lastSingleSigNumber = 1) }
            if (answer == null) empty.assertNotInForce("$network, only the numbers of wallets since removed") else empty.assertInForce("$network, only the answer $answer")
        }
    }

    /** The step writes the owner's match into the key's record first, then its answer into the book, and only then ends the setup. */
    @Test
    fun theOwnersMatchAtTheStepIsInForceBeforeTheBookHoldsItsAnswer(): Unit = runBlocking {
        Phone().open().run {
            session.generateThisDevice()
            book.sync()
            assertNotInForce("the App Lock step before the match")
            session.markAppLockEnabled()
            assertNull(book.current.appLock, "the book holds no answer yet")
            assertInForce("the owner matched")
        }
    }

    @Test
    fun aBookThatCannotBeJudgedIsInForceWithAndWithoutAPhoneKey(): Unit = runBlocking {
        val spoils = listOf<Pair<String, (FakeVaultsStorage) -> Unit>>(
            "damaged" to { it.text = "not a book" },
            "newer" to { it.text = it.text.replaceFirst(Regex("^MV\\d+"), "MV99") },
            "unreadable" to { it.unreadable = true },
        )
        for ((case, spoil) in spoils) for (withKey in listOf(true, false)) {
            val phone = Phone()
            phone.open().run {
                if (withKey) {
                    session.generateThisDevice()
                    assertTrue(appLockStep())
                } else {
                    book.edit { it.copy(keys = listOf(deviceKey(KeySourceLabel.Jade, KeyNetwork.TEST))) }
                }
            }
            spoil(phone.storage)
            val run = phone.open()
            assertFalse(run.book.judged, case)
            run.assertInForce("$case, a phone key: $withKey")
        }
    }

    // A device-first phone never sees the App Lock step, so nothing but what it holds puts App Lock in force.
    @Test
    fun aPhoneSetUpWithADeviceFirstIsInForceFromTheFirstKeyOnThroughEveryAddAndDelete(): Unit = runBlocking {
        val phone = Phone()
        val run = phone.open()
        val device = deviceKey(KeySourceLabel.Jade, KeyNetwork.TEST)
        run.book.edit { it.copy(keys = listOf(device)) }
        run.assertInForce("only a Jade's key")
        val added = run.addKey()
        run.assertInForce("the phone key's words, beside the Jade's key")
        run.endAdd(added)
        run.assertInForce("a phone key beside the Jade's key")
        assertTrue(run.book.editSaved { it.copy(keys = emptyList()) })
        assertNull(run.book.current.appLock, "nothing answered App Lock, or this proves nothing")
        run.assertInForce("the phone key alone, once the Jade's key is deleted")
        run.delete(added)
        assertEquals(emptyList(), run.wallets.listed)
        run.assertNotInForce("nothing left on the phone")
    }

    @Test
    fun aPhoneKeyAddedWhileTheBookIsEmptyIsInForceOnceItsSetupEndsAndNotOverItsWords(): Unit = runBlocking {
        val phone = Phone()
        phone.open().book.edit { it.copy(keys = listOf(deviceKey(KeySourceLabel.Jade, KeyNetwork.TEST))) }
        val run = phone.open()
        assertEquals(MovieRoute.VaultList, run.route)
        assertTrue(run.book.editSaved { it.copy(keys = emptyList()) }, "the only device key is deleted")
        val added = run.addKey()
        run.assertNotInForce("the words of the only key on the phone")
        run.endAdd(added)
        run.assertInForce("the key once its setup ended")

        val later = phone.open()
        assertEquals(MovieRoute.AppLock, later.route, "nothing answered App Lock yet")
        assertTrue(later.appLockStep(link = true))
        later.assertInForce("after the step")
        assertEquals(MovieRoute.VaultList, phone.open().route)
    }

    /** A record of a build before the key and wallet split, whose address type nobody confirmed: it opens on Address Type and ends on the Keyring. */
    @Test
    fun anOldSetupThatGoesOnFromAddressTypeIsInForceOnTheKeyringThoughItSawNoAppLockStep(): Unit = runBlocking {
        val phone = Phone()
        val words = wordsOfKey(5)
        assertIs<SaveResult.Written>(SavedWallet(phone.shelf.places.getValue(p1)).save(testRecord(words = words, fingerprint = fingerprintOfKey(words), addressTypeConfirmed = false), WriteMode.Create))
        phone.shelf.marker = Marker.Kept
        val run = phone.open()
        assertEquals(MovieRoute.AddressType, run.route)
        run.assertNotInForce("on Address Type")
        run.session.confirmAddressType()
        assertEquals(MovieRoute.Keyring, endSetup(run.session))
        assertNull(run.book.current.appLock)
        run.assertInForce("on the Keyring")
    }

    @Test
    fun aBookThatReadsAgainLaterInTheRunAndHoldsNoAnswerLeavesAUsableKeyInForce(): Unit = runBlocking {
        val phone = Phone()
        phone.open().run {
            session.generateThisDevice()
            assertEquals(NameSave.Saved, names.rename(NameTarget.PhoneKey(p1), "กุญแจแม่"))
        }
        phone.storage.unreadable = true
        val run = phone.open()
        assertEquals(MovieRoute.VaultList, run.route, "the book may hold an answer, so the step is not shown")
        run.assertInForce("while the book cannot be read")
        phone.storage.unreadable = false
        run.book.sync()
        assertTrue(run.book.judged)
        assertNull(run.book.current.appLock, "it holds no answer")
        run.assertInForce("once it reads and holds none")
    }

    // --- A stored off, which an earlier build left.

    @Test
    fun aStoredOffIsInForceAndNeverSendsTheUserBackToTheAppLockStepOnEitherNetwork(): Unit = runBlocking {
        for (network in KeyNetwork.entries) for (withWallet in listOf(true, false)) {
            val case = "$network, a wallet: $withWallet"
            val phone = Phone(network)
            phone.open().run {
                session.generateThisDevice()
                book.sync()
                endSetup(session)
                // What an earlier build stored: off in the book, and no flag in the key's record.
                val put: (VaultBook) -> VaultBook = if (withWallet) usable(network).last().second else { b -> b }
                assertTrue(book.editSaved { put(it).copy(appLock = false) })
            }
            val stored = phone.storage.text
            assertTrue(stored.endsWith("1 2\n"), "$case: the book's text says off")
            repeat(3) {
                val run = phone.open()
                assertEquals(MovieRoute.VaultList, run.route, "$case, launch ${it + 1} after the update")
                assertFalse(run.session.appLockEnabled, "$case: the record holds no flag")
                assertEquals(false, run.book.current.appLock, "$case: the old answer is read as it is")
                run.assertInForce("$case, launch ${it + 1} after the update")
                assertEquals(stored, phone.storage.text, "$case: nothing rewrites the book for this")
            }
        }
    }

    // --- The App Lock step on a phone that cannot check its owner.

    @Test
    fun whateverLetsTheUserPastTheStepStoresOnAndIsInForceAtOnceAndAtEveryLaunch(): Unit = runBlocking {
        val ways = listOf<Triple<String, Boolean, (Phone) -> Unit>>(
            Triple("the owner matched", false) {},
            Triple("the copy cannot be read now, by the link", true) { it.shelf.places.getValue(p1).read = ReadResult.Unavailable(Why.TryLater) },
            Triple("no screen lock, by the link", true) { it.shelf.places.getValue(p1).read = ReadResult.Unavailable(Why.NoScreenLock) },
            Triple("the copy is damaged and was given up", false) { it.shelf.places.getValue(p1).read = ReadResult.Unreadable },
        )
        for ((way, link, spoil) in ways) {
            val phone = Phone()
            val run = phone.open()
            run.session.generateThisDevice()
            run.book.sync()
            spoil(phone)
            val writes = phone.shelf.places.getValue(p1).writes.size
            assertTrue(run.appLockStep(link = link), way)
            assertEquals(true, run.book.current.appLock, way)
            run.assertInForce("$way, in this run")
            val verified = way == ways.first().first
            assertEquals(verified, run.session.appLockEnabled, "$way: only a match marks the key's record")
            assertEquals(if (verified) writes + 1 else writes, phone.shelf.places.getValue(p1).writes.size, "$way: the record is written only for a match")
            if (!way.contains("damaged")) phone.shelf.places.getValue(p1).read = null
            repeat(2) {
                val later = phone.open()
                assertEquals(MovieRoute.VaultList, later.route, "$way, launch ${it + 2}")
                assertEquals(true, later.book.current.appLock, "$way, launch ${it + 2}")
                later.assertInForce("$way, launch ${it + 2}")
            }
        }
    }

    @Test
    fun aStepWhoseAnswerTheBookCouldNotSaveIsInForceAtOnceAndIsAskedAgainWithTheWordsStillOpen(): Unit = runBlocking {
        val phone = Phone()
        val run = phone.open()
        run.session.generateThisDevice()
        run.book.sync()
        phone.shelf.places.getValue(p1).read = ReadResult.Unavailable(Why.TryLater)
        phone.storage.failWrite = true
        assertTrue(run.appLockStep(link = true))
        run.assertInForce("the running app, though nothing was saved")
        assertTrue(run.book.savePending, "the answer is still owed")

        phone.shelf.places.getValue(p1).read = null
        val killed = phone.open()
        assertEquals(MovieRoute.AppLock, killed.route, "the answer was lost with the process, so the step asks again")
        killed.assertNotInForce("on that step")

        phone.storage.failWrite = false
        run.book.sync()
        assertFalse(run.book.savePending, "a later save of the first run lands")
        assertEquals(MovieRoute.VaultList, phone.open().route)
    }

    private companion object {
        const val ADDR = "addr"
    }
}

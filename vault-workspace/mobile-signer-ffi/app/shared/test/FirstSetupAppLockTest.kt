package com.mebit.app.navigation

import com.mebit.app.Marker
import com.mebit.app.Place
import com.mebit.app.ReadResult
import com.mebit.app.WriteMode
import com.mebit.app.data.FakeShelf
import com.mebit.app.data.FakeVaultsStorage
import com.mebit.app.data.KeySourceLabel
import com.mebit.app.data.NameSave
import com.mebit.app.data.NameTarget
import com.mebit.app.data.Names
import com.mebit.app.data.OnboardingSession
import com.mebit.app.data.PUBLIC_FINGERPRINT
import com.mebit.app.data.PUBLIC_JADE_WALLET
import com.mebit.app.data.PUBLIC_WORDS_12
import com.mebit.app.data.PUBLIC_WORDS_24
import com.mebit.app.data.SaveResult
import com.mebit.app.data.SaveState
import com.mebit.app.data.SavedKey
import com.mebit.app.data.SavedVaults
import com.mebit.app.data.SavedWallet
import com.mebit.app.data.VaultOwners
import com.mebit.app.data.VaultsHealth
import com.mebit.app.data.Wallets
import com.mebit.app.data.WalletRecord
import com.mebit.app.data.UnlockResult
import com.mebit.app.data.testRecord
import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.KeyNetwork
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * First setup's last step is App Lock. A phone whose app stopped after the key was saved and before App Lock was answered, for example
 * killed on Key Created, must open App Lock at its next launch, never an empty Wallet list. Each [Launch] is a new process of this build
 * over what the phone kept, wired as WalletGate wires it. The real App Lock screen and its answer are driven in NavHostIosTest.
 */
class FirstSetupAppLockTest {
    @Test
    fun aCreateKilledOnKeyCreatedOpensAppLockUntilItIsPassedThenTheWalletList(): Unit = runBlocking {
        for (verified in listOf(true, false)) {
            val phone = Phone()
            phone.launch().run {
                assertEquals(MovieRoute.Welcome, start())
                session.generateThisDevice() // Key Source's phone row, which shows Key Created
                assertEquals(SaveState.Saved, session.saved, "the key is saved before Key Created shows")
            }
            // Killed on Key Created, and killed again on the App Lock that launch opened.
            repeat(2) {
                val killed = phone.launch()
                assertEquals(MovieRoute.AppLock, killed.start(), "verified $verified, launch ${it + 2}")
                assertFalse(killed.appLocked, "not in force before the step, launch ${it + 2}")
            }
            phone.launch().run {
                assertEquals(MovieRoute.AppLock, start())
                assertTrue(passAppLockStep(verified), "verified $verified: the answer is saved")
                assertTrue(appLocked, "verified $verified: in force at once")
            }
            repeat(2) {
                val later = phone.launch()
                assertEquals(MovieRoute.VaultList, later.start(), "verified $verified, launch ${it + 1} after")
                assertTrue(later.appLocked, "verified $verified: in force, launch ${it + 1} after")
            }
        }
    }

    @Test
    fun anImportKilledBeforeAppLockOpensAppLockUntilItIsPassedThenTheWalletList(): Unit = runBlocking {
        for (verified in listOf(true, false)) {
            val phone = Phone()
            phone.launch().run {
                assertEquals(MovieRoute.Welcome, start())
                session.restoreFromWords(PUBLIC_WORDS_24) // Import Seed's button, after which App Lock shows
                assertEquals(SaveState.Saved, session.saved)
            }
            repeat(2) { assertEquals(MovieRoute.AppLock, phone.launch().start(), "verified $verified, launch ${it + 2}") }
            phone.launch().run {
                start()
                assertTrue(passAppLockStep(verified))
            }
            repeat(2) {
                val later = phone.launch()
                assertEquals(MovieRoute.VaultList, later.start(), "verified $verified, launch ${it + 1} after")
                assertTrue(later.appLocked, "verified $verified, launch ${it + 1} after")
            }
        }
    }

    @Test
    fun aFirstSetupKilledOnBackupWordsOrVerifyWordsOpensAppLock(): Unit = runBlocking {
        // Typed as OnboardingSessionSaveTest types its steps: a list of the same Pair with a plain function type there breaks that file's compile.
        val steps = listOf<Pair<String, OnboardingSession.() -> Unit>>(
            // Backup Words shows the words already saved, and Verify Words writes only once the picks are right.
            "on Backup Words or on Verify Words" to {},
            "on Backup Words after adding a passphrase" to { changeNewKeyPassphrase("a test passphrase") },
            "after Verify Words passed, before App Lock showed" to { markBackupConfirmed() },
        )
        for ((case, step) in steps) {
            val phone = Phone()
            phone.launch().run {
                start()
                session.generateThisDevice()
                session.step()
                assertEquals(SaveState.Saved, session.saved, case)
            }
            repeat(2) { assertEquals(MovieRoute.AppLock, phone.launch().start(), "killed $case, launch ${it + 2}") }
        }
    }

    @Test
    fun aStepAVerifiedOwnerPassedOpensTheWalletListEvenWhenTheBookCouldNotTakeIt(): Unit = runBlocking {
        for (bookFails in listOf(false, true)) {
            val phone = Phone()
            phone.launch().run {
                start()
                session.restoreFromWords(PUBLIC_WORDS_24)
                phone.storage.failWrite = bookFails
                passAppLockStep(verified = true)
                phone.storage.failWrite = false
            }
            assertEquals(bookFails, phone.storage.text.isEmpty(), "the book was written: ${!bookFails}")
            assertTrue(phone.recordSaysAppLock(), "the key's record holds App Lock on")
            repeat(2) {
                val later = phone.launch()
                assertEquals(MovieRoute.VaultList, later.start(), "book write failed $bookFails, launch ${it + 1} after")
                assertTrue(later.appLocked, "book write failed $bookFails, launch ${it + 1} after")
            }
        }
    }

    @Test
    fun aStepPassedWithNoVerifiedOwnerIsOnInTheBookAloneAndOpensTheWalletList(): Unit = runBlocking {
        val phone = Phone()
        phone.launch().run {
            start()
            session.generateThisDevice()
            assertTrue(passAppLockStep(verified = false))
        }
        assertFalse(phone.recordSaysAppLock(), "nobody verified, so the key's record holds no flag")
        repeat(3) {
            val later = phone.launch()
            assertEquals(MovieRoute.VaultList, later.start(), "launch ${it + 1} after")
            assertTrue(later.appLocked, "launch ${it + 1} after")
            assertEquals(true, later.book.current.appLock, "launch ${it + 1} after")
        }
    }

    @Test
    fun anOffThatAnEarlierBuildStoredOpensTheWalletListWithAppLockInForce(): Unit = runBlocking {
        val phone = Phone()
        phone.launch().run {
            start()
            session.generateThisDevice()
            assertTrue(storeTheOldOff())
        }
        assertFalse(phone.recordSaysAppLock(), "that build wrote no flag into the key's record")
        repeat(3) {
            val later = phone.launch()
            assertEquals(MovieRoute.VaultList, later.start(), "launch ${it + 1} after")
            assertTrue(later.appLocked, "launch ${it + 1} after")
            assertEquals(false, later.book.current.appLock, "the old answer is read as it is, launch ${it + 1} after")
        }
    }

    @Test
    fun aStepWithNoVerifiedOwnerThatTheBookCouldNotSaveOpensAppLockAgainNextLaunch(): Unit = runBlocking {
        val phone = Phone()
        phone.launch().run {
            start()
            session.restoreFromWords(PUBLIC_WORDS_24)
            phone.storage.failWrite = true
            assertFalse(passAppLockStep(verified = false), "the answer is not saved")
            assertTrue(appLocked, "and yet it is in force in the running app")
            phone.storage.failWrite = false
        }
        val next = phone.launch()
        assertEquals(MovieRoute.AppLock, next.start(), "the answer was lost, so App Lock asks again")
        assertTrue(next.passAppLockStep(verified = false))
        assertEquals(MovieRoute.VaultList, phone.launch().start(), "answered the second time")
    }

    @Test
    fun anOldRecordWhoseAddressTypeIsPendingOpensAddressTypeBeforeAppLock(): Unit = runBlocking {
        val withBook = listOf(false, true)
        for (book in withBook) {
            val phone = Phone().saved(publicRecord(addressType = AddressType.TAPROOT, addressTypeConfirmed = false))
            if (book) phone.bookOnlyOf(appLock = true)
            assertEquals(MovieRoute.AddressType, phone.launch().start(), "a book there: $book")
        }
    }

    @Test
    fun aPhoneWhereNoKeyOpensButTheBookIsThereOpensTheWalletList(): Unit = runBlocking {
        for (appLock in listOf(true, null)) {
            val none = Phone().apply {
                shelf.marker = Marker.Kept
                bookOnlyOf(appLock)
            }
            assertEquals(MovieRoute.VaultList, none.launch().start(), "no key on the phone, book App Lock $appLock")

            // A record the phone can never open again, as after the screen lock was removed and set again.
            val gone = Phone().saved(publicRecord()).apply {
                bookOnlyOf(appLock)
                shelf.places.getValue(Place.FIRST).read = ReadResult.KeyGone
            }
            assertEquals(MovieRoute.VaultList, gone.launch().start(), "a key that never opens, book App Lock $appLock")
        }
    }

    // Naming the key on Key Created saves the book before App Lock shows, so a saved book is no answer. Import Seed offers no name, but the rule is the same.
    @Test
    fun aNamedKeyKilledBeforeAppLockOpensAppLockUntilItIsPassedAndKeepsItsName(): Unit = runBlocking {
        for ((case, setUp) in listOf<Pair<String, Launch.() -> Unit>>("created" to { createKey() }, "imported" to { importKey() })) for (verified in listOf(true, false)) {
            val phone = Phone()
            phone.launch().run {
                assertEquals(MovieRoute.Welcome, start())
                setUp()
                nameKey("กุญแจแม่")
            }
            assertNotEquals("", phone.storage.text, "$case: the name saved a book")
            repeat(3) {
                val killed = phone.launch()
                assertEquals(MovieRoute.AppLock, killed.start(), "$case, verified $verified, launch ${it + 2}")
                assertFalse(killed.appLocked, "$case: a name in the book is no answer, launch ${it + 2}")
                assertEquals("กุญแจแม่", killed.keyName, "$case, launch ${it + 2}")
            }
            phone.launch().run {
                start()
                assertTrue(passAppLockStep(verified), "$case, verified $verified: the answer is saved")
            }
            repeat(3) {
                val later = phone.launch()
                assertEquals(MovieRoute.VaultList, later.start(), "$case, verified $verified, launch ${it + 1} after")
                assertTrue(later.appLocked, "$case, verified $verified, launch ${it + 1} after")
                assertEquals("กุญแจแม่", later.keyName, "$case, launch ${it + 1} after")
            }
        }
    }

    // A passphrase on Backup Words makes another key, so the book the name saved is still owned by the key before it.
    @Test
    fun aNamedKeyThatThenTookAPassphraseOpensAppLockUntilItIsPassed(): Unit = runBlocking {
        for (verified in listOf(true, false)) for (passedInSetup in listOf(true, false)) {
            val case = "verified $verified, passed in setup: $passedInSetup"
            val phone = Phone()
            phone.launch().run {
                start()
                createKey()
                nameKey("กุญแจแม่")
                val named = session.fingerprint
                session.changeNewKeyPassphrase("a test passphrase")
                assertEquals(SaveState.Saved, session.saved, case)
                assertNotEquals(named, session.fingerprint, "the passphrase makes another key, or this proves nothing")
                if (passedInSetup) assertTrue(passAppLockStep(verified), case)
            }
            if (!passedInSetup) {
                repeat(2) { assertEquals(MovieRoute.AppLock, phone.launch().start(), "$case, launch ${it + 2}") }
                phone.launch().run {
                    start()
                    assertTrue(passAppLockStep(verified), case)
                }
            }
            repeat(2) {
                val later = phone.launch()
                assertEquals(MovieRoute.VaultList, later.start(), "$case, launch ${it + 1} after")
                assertTrue(later.appLocked, "$case, launch ${it + 1} after")
                assertEquals("กุญแจแม่", later.keyName, "$case, launch ${it + 1} after")
            }
        }
    }

    // Set up with a Jade first, the phone has no key and no App Lock step. The phone key added later takes a free name, which saves the book by itself.
    @Test
    fun aPhoneKeyAddedAfterAHardwareKeyOpensAppLockAtTheNextLaunchUntilItIsPassedAndIsInForceThroughout(): Unit = runBlocking {
        for (verified in listOf(true, false)) {
            val phone = Phone()
            phone.launch().run {
                assertEquals(MovieRoute.Welcome, start())
                book.edit { it.copy(keys = listOf(SavedKey("key_1_aaaa0001", "มือถือของฉัน", "aaaa0001", "tpub-jade", "m/48'/1'/0'/2'", KeySourceLabel.Jade, verified = true))) }
            }
            phone.launch().run {
                assertEquals(MovieRoute.VaultList, start(), "no phone key, so nothing of first setup is left to finish")
                assertTrue(appLocked, "only a Jade's key, and in force")
            }
            phone.launch().run {
                start()
                createKey()
                assertEquals("มือถือ 11", keyName, "the Jade has the automatic name, so the phone key was given a free one")
            }
            repeat(2) {
                val later = phone.launch()
                assertEquals(MovieRoute.AppLock, later.start(), "verified $verified, launch ${it + 1} with the key")
                assertTrue(later.appLocked, "the Jade's key is on the phone, launch ${it + 1} with the key")
            }
            phone.launch().run {
                start()
                assertTrue(passAppLockStep(verified))
            }
            repeat(2) {
                val later = phone.launch()
                assertEquals(MovieRoute.VaultList, later.start(), "verified $verified, launch ${it + 1} after")
                assertTrue(later.appLocked, "launch ${it + 1} after")
            }
        }
    }

    @Test
    fun anAnswerTheBookCouldNotTakeAfterTheNameWasSavedIsAskedAgainOnlyWhenNobodyVerified(): Unit = runBlocking {
        for (verified in listOf(true, false)) {
            val phone = Phone()
            phone.launch().run {
                start()
                createKey()
                nameKey("กุญแจแม่")
                phone.storage.failWrite = true // and still in the launches below
                passAppLockStep(verified)
                assertTrue(appLocked, "verified $verified: in force in this run either way")
            }
            assertEquals(verified, phone.recordSaysAppLock(), "a verified owner is in the key's record, no other answer is anywhere")
            repeat(2) {
                val later = phone.launch()
                assertEquals(if (verified) MovieRoute.VaultList else MovieRoute.AppLock, later.start(), "verified $verified, launch ${it + 2}")
                assertEquals(verified, later.appLocked, "verified $verified, launch ${it + 2}: not over the step that asks again")
                assertEquals("กุญแจแม่", later.keyName)
            }
        }
    }

    /** Every way a saved book cannot be judged, with the health a launch that reads it gives it. */
    private val unjudged = listOf<Triple<String, VaultsHealth, (FakeVaultsStorage) -> Unit>>(
        Triple("damaged", VaultsHealth.Damaged) { it.text = "not a book" },
        Triple("written by a newer app", VaultsHealth.Newer) { it.text = it.text.replaceFirst(Regex("^MV\\d+"), "MV99") },
        Triple("unreadable now", VaultsHealth.Ok) { it.unreadable = true },
    )

    @Test
    fun aBookThatCannotBeJudgedIsNotAskedOverAndKeepsAppLockOnThenTheAnswerItHoldsCounts(): Unit = runBlocking {
        for ((case, health, spoil) in unjudged) for (answer in listOf(true, false, null)) {
            val phone = Phone()
            phone.launch().run {
                start()
                createKey()
                nameKey("กุญแจแม่")
                when (answer) {
                    true -> assertTrue(passAppLockStep(verified = true))
                    false -> assertTrue(storeTheOldOff())
                    null -> Unit
                }
            }
            val saved = phone.storage.text
            val deletes = phone.storage.deletes // Welcome's own, before the key was made
            spoil(phone.storage)
            val spoiled = phone.storage.text
            repeat(2) {
                val run = phone.launch()
                assertEquals(MovieRoute.VaultList, run.start(), "$case, answered $answer: it may hold an answer, so nothing is asked over it, launch ${it + 1}")
                assertFalse(run.book.judged, "$case, or this proves nothing")
                assertEquals(health, run.book.health, case)
                assertTrue(run.appLocked, "$case, answered $answer: App Lock is in force, launch ${it + 1}")
            }
            assertEquals(spoiled, phone.storage.text, "$case: the stored book is left as it was")
            assertEquals(deletes, phone.storage.deletes, case)

            phone.storage.unreadable = false
            phone.storage.text = saved
            val run = phone.launch()
            assertEquals(if (answer == null) MovieRoute.AppLock else MovieRoute.VaultList, run.start(), "$case, answered $answer, once the book reads again")
            assertEquals(answer != null, run.appLocked, "$case, answered $answer, once the book reads again: an earlier build's off is in force too")
        }
    }

    @Test
    fun aBookThatCannotBeReadThisLaunchCountsAsAnswered(): Unit = runBlocking {
        val phone = Phone().saved(publicRecord()) // no App Lock flag in the record
        phone.bookOnlyOf(appLock = null)
        phone.storage.unreadable = true
        val run = phone.launch()
        assertEquals(MovieRoute.VaultList, run.start(), "a book that may hold the answer is never asked over")
        assertTrue(run.appLocked, "and App Lock stays on while the book cannot be read")
    }
}

/**
 * App Lock's Enable step passed as AppLockScreen and NavGraph's onDone do: the book takes on either way, and only an owner the step
 * [verified] also marks the key's record. True when the answer is saved somewhere a launch reads.
 */
internal fun passAppLockStep(session: OnboardingSession, book: SavedVaults, verified: Boolean): Boolean {
    if (verified) session.markAppLockEnabled()
    book.edit { it.copy(appLock = true) }
    return verified || !book.savePending
}

/** A record of the public 12 words, backed up and without App Lock, whose words derive to the fingerprint it carries. */
private fun publicRecord(addressType: AddressType = AddressType.NATIVE_SEGWIT, addressTypeConfirmed: Boolean = true) =
    testRecord(words = PUBLIC_WORDS_12, fingerprint = PUBLIC_FINGERPRINT, backupConfirmed = true, addressType = addressType, addressTypeConfirmed = addressTypeConfirmed)

/** What a phone keeps between processes: its key shelf and its book. It starts as a fresh install. */
private class Phone {
    val shelf = FakeShelf(marker = Marker.Absent)
    val storage = FakeVaultsStorage()

    fun launch() = Launch(this)

    /** A record a build before saved at the first place. */
    suspend fun saved(record: WalletRecord): Phone {
        val store = shelf.places.getValue(Place.FIRST)
        if (store.read("test") != ReadResult.NotFound) fail("the first place is taken")
        assertTrue(SavedWallet(store).save(record, WriteMode.Create) is SaveResult.Written)
        shelf.marker = Marker.Kept
        return this
    }

    /** A book saved for no phone key, holding a Jade wallet and [appLock]. */
    fun bookOnlyOf(appLock: Boolean?) {
        SavedVaults(storage, KeyNetwork.TEST, owners = { VaultOwners(emptyList(), everyPlaceOpened = true) })
            .apply { sync(); edit { it.copy(hardware = listOf(PUBLIC_JADE_WALLET), lastHardwareNumber = 1, appLock = appLock) } }
        assertNotEquals("", storage.text)
    }

    fun recordSaysAppLock(): Boolean = runBlocking {
        when (val r = SavedWallet(shelf.places.getValue(Place.FIRST)).open("test")) {
            is UnlockResult.Opened -> r.record.appLockEnabled
            else -> fail("the key does not open: $r")
        }
    }
}

private val FirstKey = NameTarget.PhoneKey(Place.FIRST)

/** One process over [phone], wired as WalletGate wires it. */
private class Launch(phone: Phone) {
    lateinit var book: SavedVaults
    val wallets = Wallets(
        phone.shelf,
        forgetBook = { phone.storage.delete() },
        forgetScans = {},
        bookHardware = { book.current.hardware },
        bookKeyName = { book.current.phoneKeyNames[it] },
        bookAnswersAppLock = { book.answersAppLock() },
        probeBook = phone.storage::probe,
    )

    init {
        book = SavedVaults(
            phone.storage,
            KeyNetwork.TEST,
            owners = { wallets.vaultOwners() },
            onSaved = { phone.shelf.store(Place.FIRST).writeMarker(Marker.Kept) },
            afterSync = { wallets.moveAppLockInto(book) },
        )
    }

    private val gate = WalletGateState(wallets)

    val session: OnboardingSession get() = wallets.at(Place.FIRST).session

    val appLocked: Boolean get() = wallets.appLockInForce(book)

    /** The screen this launch opens on: Welcome for a fresh phone, else the route after the owner's unlock. The book is then read, as the navigation host reads it. */
    suspend fun start(): MovieRoute {
        if (gate.boot == Boot.Locked) gate.unlock("test")
        book.sync()
        return when (val boot = gate.boot) {
            Boot.Onboarding -> MovieRoute.Welcome
            is Boot.Open -> boot.route
            else -> fail("the launch did not open: $boot")
        }
    }

    fun passAppLockStep(verified: Boolean) = passAppLockStep(session, book, verified)

    /** What an earlier build saved when its step could not check the owner. */
    fun storeTheOldOff(): Boolean = book.editSaved { it.copy(appLock = false) }

    private val names = Names(book, wallets)

    val keyName: String? get() = names.of(FirstKey)

    /** Key Source's phone row, up to Key Created: the key is made and [Names] settles its name. */
    fun createKey() {
        session.generateThisDevice()
        names.settlePhoneKey(Place.FIRST)
        assertEquals(SaveState.Saved, session.saved, "the key is saved before Key Created shows")
    }

    /** Import Seed's button, up to App Lock. */
    fun importKey() {
        session.restoreFromWords(PUBLIC_WORDS_24)
        names.settlePhoneKey(Place.FIRST)
        names.settlePhoneKey(Place.FIRST, isNew = false)
        assertEquals(SaveState.Saved, session.saved)
    }

    /** The name sheet's save. It writes the book. */
    fun nameKey(name: String) = assertEquals(NameSave.Saved, names.rename(FirstKey, name))
}

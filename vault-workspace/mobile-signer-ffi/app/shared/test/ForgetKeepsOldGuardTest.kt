package com.mebit.app.data

import com.mebit.app.EraseResult
import com.mebit.app.Place
import com.mebit.app.StoreProbe
import com.mebit.app.Why
import com.mebit.app.WriteMode
import com.mebit.app.WriteResult
import com.mebit.app.navigation.Boot
import com.mebit.app.navigation.WalletGateState
import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.HotSendResult
import com.mebit.ffi.signer.HotTx
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.MobileSignerException
import com.mebit.ffi.signer.SoftwareAccountKey
import com.mebit.ffi.signer.WalletKind
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Issue #126. A build before the guard file kept a payment that may be out inside the key's own record (flag 8). A Forget or a key delete
 * erases that record, so the guard must be in the guard file first, and a damaged guard file must not keep the user on the recovery screen
 * for good. Whatever that file held, the same words back on the phone refuse to pay. Run on the app as it is wired.
 */
class ForgetKeepsOldGuardTest {
    private val fp = fingerprintOfKey(wordsOfKey(1))
    private val otherFp = fingerprintOfKey(wordsOfKey(2))

    /** Every way to erase the record of key 1 that holds the older payment. */
    private enum class Way {
        /** The recovery screen's Forget. No record opens and no wallet is saved. */
        Recovery,

        /** The unlock screen's Forget, with a record that would open. */
        Locked,

        /** The delete of a key whose record never opens, from the Keyring. */
        BrokenKey,

        /** The delete of a key that is open. */
        OpenKey,
    }

    /**
     * What the guard file holds when the record is about to go. [mark] writes it. With [stopsTheKey] it has a line of the key already, so
     * nothing is written, and without [named] that line does not say which payment.
     */
    private class File(val name: String, val stopsTheKey: Boolean = false, val named: Boolean = true, val mark: (FakePlainFile) -> Unit) {
        override fun toString() = name
    }

    private fun File.text() = FakePlainFile().also(mark).text

    private val line = "$fp $SIGNED_TXID 900\n"

    /** A fee bump and a cancel of the record's payment in the file. */
    private val chains = listOf("", "* damaged\n", "* damaged\n$fp cleared\n").flatMap { head ->
        listOf("bump" to "", "cancel" to " cancel").map { (name, mark) ->
            File("${head.replace('\n', ' ')}$name", stopsTheKey = true) { it.text = "$head$fp $OTHER_SIGNED_TXID 950 $OTHER_SIGNED_HEX $SIGNED_TXID$mark\n" }
        }
    }

    /** The files the strict move refuses, each of which kept a user on the recovery screen. */
    private val damagedFiles = listOf(
        File("garbage") { it.text = "garbage\n" },
        File("a line cut short") { it.text = "aabb0009 $OTHER_SIGNED_TXID 900 $OTHER_SIGNED_HEX".dropLast(3) },
        File("unreadable") {
            it.text = "aabb0009 $OTHER_SIGNED_TXID 900 $OTHER_SIGNED_HEX\n"
            it.unreadable = true
        },
        // Release 1.0.0 wrote it for this key when another wallet's user cleared a damaged file. It names no payment.
        File("the key's own damaged line", stopsTheKey = true, named = false) { it.text = "$fp damaged\n" },
    )

    private val filesThatTakeIt = listOf(
        File("no file") { it.text = null },
        File("another wallet's payment") { it.text = "aabb0009 $OTHER_SIGNED_TXID 900 $OTHER_SIGNED_HEX\n" },
        File("damaged before, nobody cleared") { it.text = "* damaged\n" },
        File("damaged before, another wallet cleared") { it.text = "* damaged\naabb0009 cleared\n" },
        File("damaged before, this key cleared") { it.text = "* damaged\n$fp cleared\n" },
        File("the same payment already", stopsTheKey = true) { it.text = line },
        File("damaged before, the same payment already", stopsTheKey = true) { it.text = "* damaged\n$line" },
    )

    /** The phone, the app that runs on it, and every payment that reached the node over all launches. */
    private class Run {
        val phone = NamedPhone()
        val posts = mutableListOf<String>()
        lateinit var app: NamedApp
        lateinit var gate: WalletGateState

        /** Starts the app and stops at the unlock screen, or at Welcome. */
        fun start() {
            app = NamedApp(phone)
            app.next = OTHER_SIGNED_TXID to OTHER_SIGNED_HEX
            app.post = {
                posts += it
                HotSendResult(it)
            }
            gate = WalletGateState(app.wallets)
        }

        suspend fun launch() {
            start()
            if (gate.boot == Boot.Locked) gate.unlock("test")
            app.book.sync()
        }

        fun record(place: Int, words: Int, claims: Int, txid: String = SIGNED_TXID) {
            val bytes = v1Bytes(words = wordsOfKey(words).joinToString(" ").encodeToByteArray(), flags = 8 or 1, fingerprint = fingerprintOfKey(wordsOfKey(claims)).encodeToByteArray()) +
                sendSection(txid.encodeToByteArray(), 900L)
            assertIs<WriteResult.Written>(phone.shelf.places.getValue(Place.parse(place)!!).write(bytes, WriteMode.Create))
        }

        fun held(place: Int) = phone.shelf.places.getValue(Place.parse(place)!!).probe == StoreProbe.Present

        fun eraseFails(fails: Boolean) = phone.shelf.places.values.forEach { it.erase = if (fails) failedErase(Why.Other) else EraseResult.Erased }
    }

    /** A phone one step before [way] erases the record of key 1 at place 3, with the guard file as [file] says. */
    private suspend fun ready(way: Way, file: File, writable: Boolean = true): Run = Run().apply {
        if (way == Way.BrokenKey || way == Way.OpenKey) {
            launch()
            app.importKey(9)
        }
        record(place = 3, words = if (way == Way.Locked || way == Way.OpenKey) 1 else 5, claims = 1)
        file.mark(phone.guards)
        phone.guards.failWrite = !writable
        if (way == Way.Locked) start() else launch()
        when (way) {
            Way.Recovery -> assertIs<Boot.Broken>(gate.boot)
            Way.Locked -> assertEquals(Boot.Locked, gate.boot)
            Way.BrokenKey -> assertEquals(listOf(3), app.wallets.brokenKeys.map { it.place.number })
            Way.OpenKey -> assertTrue(app.wallets.listed.any { it.session.fingerprint == fp })
        }
    }

    /** Does [way] as its screen does. True when the record is gone and the screen moves on. */
    private suspend fun Run.erase(way: Way): Boolean = when (way) {
        Way.Recovery, Way.Locked -> {
            gate.forget("test")
            gate.boot == Boot.Onboarding
        }
        Way.BrokenKey -> app.wallets.removeBrokenKey(Place.parse(3)!!, app.book) { true } == KeyRemoval.Removed
        Way.OpenKey -> app.wallets.removeKey(app.wallets.listed.single { it.session.fingerprint == fp }, app.book, { true }) == KeyRemoval.Removed
    }

    private suspend fun Run.phoneChain(of: String = fp) = app.singleSigs.chain(app.singleSigs.all.single { it.fingerprint == of }).apply { refresh() }

    private suspend fun Run.jadeChain() = app.hardware.chain(app.hardware.all.single()).apply { refresh() }

    /** The same words back on the phone, with a phone wallet and a Jade wallet of them, and another key with a wallet of its own. */
    private suspend fun Run.wordsBack() {
        app.importKey(1)
        app.addSingleSig(fp)
        app.addHardware(WalletKind.JADE, fp, AddressType.TAPROOT)
        app.importKey(2)
        app.addSingleSig(otherFp)
    }

    private suspend fun Run.assertNothingGoes(story: String) {
        assertFalse(app.pay(app.singleSigs.all.single { it.fingerprint == fp }), "the phone wallet, $story")
        assertFalse(app.pay(app.hardware.all.single()), "the Jade wallet, $story")
        assertEquals(emptyList(), posts, story)
    }

    /** The user of [wallet] clears what Send shows until it shows nothing, and returns what each clear named, null for a damage. */
    private fun clearAll(wallet: GuardExits, story: String): List<String?> = buildList {
        while (true) {
            val guard = wallet.unconfirmedSend ?: return@buildList
            assertTrue(size < 5, "the clears end, $story")
            add((guard as? UnconfirmedSend)?.txid)
            assertEquals(ClearAnswer.Cleared, wallet.clearNow(guard), story)
        }
    }

    private suspend fun eachWay(files: List<File>, check: suspend (story: String, way: Way, file: File, run: Run) -> Unit) {
        for (way in Way.entries) for (file in files) check("$way, $file", way, file, ready(way, file))
    }

    @Test
    fun theRecoveryScreensForgetLeavesItWhateverDamagesTheGuardFile(): Unit = runBlocking {
        for (file in damagedFiles) {
            val run = ready(Way.Recovery, file)
            run.gate.forget("test")
            assertEquals(Boot.Onboarding, run.gate.boot, "$file")
            assertFalse(run.held(3), "$file")
            run.launch()
            assertEquals(Boot.Onboarding, run.gate.boot, "and the next launch starts at Welcome, $file")
        }
    }

    @Test
    fun aKeyThatNeverOpensIsDeletedWhateverDamagesTheGuardFile(): Unit = runBlocking {
        for (file in damagedFiles) {
            val run = ready(Way.BrokenKey, file)
            assertTrue(run.erase(Way.BrokenKey), "$file")
            assertFalse(run.held(3), "$file")
            run.launch()
            assertEquals(emptyList(), run.app.wallets.brokenKeys, "$file")
            assertEquals(1, run.app.wallets.listed.size, "the other key stays, $file")
        }
    }

    @Test
    fun anOpenKeyIsDeletedWhateverDamagesTheGuardFile(): Unit = runBlocking {
        for (file in damagedFiles) {
            val run = ready(Way.OpenKey, file)
            assertTrue(run.erase(Way.OpenKey), "$file")
            assertFalse(run.held(3), "$file")
            run.launch()
            assertEquals(1, run.app.wallets.listed.size, "the other key stays, $file")
        }
    }

    @Test
    fun theSameWordsBackOnThePhoneRefuseUntilTheirUserClearsTheOlderPayment(): Unit = runBlocking {
        for (restarts in listOf(false, true)) for (jadeClears in listOf(false, true)) eachWay(damagedFiles + filesThatTakeIt) { name, way, file, run ->
            val story = "$name, restarts=$restarts, jadeClears=$jadeClears"
            assertTrue(run.erase(way), story)
            if (restarts) run.launch()
            run.wordsBack()
            run.assertNothingGoes(story)
            if (restarts) run.launch()
            run.assertNothingGoes(story)

            clearAll(run.phoneChain(otherFp), story)
            assertTrue(run.app.pay(run.app.singleSigs.all.single { it.fingerprint == otherFp }), "another wallet pays after its own clear, $story")
            run.posts.clear()
            if (restarts) run.launch()
            run.assertNothingGoes("another wallet cleared, $story")

            val wallet: GuardExits = if (jadeClears) run.jadeChain() else run.phoneChain()
            val named = clearAll(wallet, story)
            assertEquals(file.named, SIGNED_TXID in named, "Send names the older payment, $story")
            if (restarts) run.launch()
            assertTrue(if (jadeClears) run.app.pay(run.app.hardware.all.single()) else run.app.pay(run.app.singleSigs.all.single { it.fingerprint == fp }), "its own user cleared it, $story")
            assertEquals(1, run.posts.size, story)
            run.launch()
            assertNull(if (jadeClears) run.jadeChain().unconfirmedSend else run.phoneChain().unconfirmedSend, "a restart brings nothing back, $story")
        }
    }

    // One damage is one question and one payment is one question, for whichever wallet of the words asks first and wherever the app dies.
    @Test
    fun aForgetOverADamagedFileAsksOnceAboutTheDamageAndOnceAboutThePayment(): Unit = runBlocking {
        val files = damagedFiles.filter { it.named } + filesThatTakeIt.filter { it.text().orEmpty().startsWith("* damaged") && fp !in it.text().orEmpty() }
        for (jadeAsks in listOf(false, true)) for (restarts in 0 until 32) eachWay(files) { name, way, _, run ->
            val story = "$name, jadeAsks=$jadeAsks, restarts=${restarts.toString(2)}"
            suspend fun between(step: Int) { if (restarts shr step and 1 == 1) run.launch() }
            suspend fun asks(): GuardExits = if (jadeAsks) run.jadeChain() else run.phoneChain()
            assertTrue(run.erase(way), story)
            between(0)
            run.wordsBack()
            between(1)
            assertEquals(DamagedGuard, asks().unconfirmedSend, story)
            assertEquals(ClearAnswer.Cleared, asks().clearNow(DamagedGuard), story)
            between(2)
            run.assertNothingGoes(story)
            val older = assertIs<UnconfirmedSend>(asks().unconfirmedSend, story)
            assertEquals(SIGNED_TXID, older.txid, story)
            assertEquals(ClearAnswer.Cleared, asks().clearNow(older), story)
            between(3)
            assertNull(asks().unconfirmedSend, "no third question, $story")
            between(4)
            val (phoneWallet, jadeWallet) = run.app.singleSigs.all.single { it.fingerprint == fp } to run.app.hardware.all.single()
            assertFalse(if (jadeAsks) run.app.pay(phoneWallet) else run.app.pay(jadeWallet), "the other wallet of the words has its own damage to clear, $story")
            assertFalse(run.app.pay(run.app.singleSigs.all.single { it.fingerprint == otherFp }), "the other key, $story")
            assertTrue(if (jadeAsks) run.app.pay(jadeWallet) else run.app.pay(phoneWallet), story)
            assertEquals(listOf<String?>(null), clearAll(if (jadeAsks) run.phoneChain() else run.jadeChain(), story), "the other wallet's one question, $story")
        }
    }

    @Test
    fun theDamageDoesNotComeBackWhenTheHistorySettlesTheOlderPayment(): Unit = runBlocking {
        for (jadeAsks in listOf(false, true)) eachWay(damagedFiles.filter { it.named }) { name, way, _, run ->
            val story = "$name, jadeAsks=$jadeAsks"
            suspend fun asks(): GuardExits = if (jadeAsks) run.jadeChain() else run.phoneChain()
            assertTrue(run.erase(way), story)
            run.wordsBack()
            assertEquals(ClearAnswer.Cleared, asks().clearNow(DamagedGuard), story)
            run.app.history = listOf(HotTx(SIGNED_TXID, -10_500, 0u, null))
            assertNull(asks().unconfirmedSend, story)
            run.launch()
            assertNull(asks().unconfirmedSend, "after a restart, $story")
        }
    }

    // A tap that lands late, from a screen that still shows the damage, answers that question and no other.
    @Test
    fun aLateOrRepeatedClearOfTheDamageDropsNoPaymentAndFreesNoOtherWallet(): Unit = runBlocking {
        eachWay(damagedFiles.filter { it.named }) { story, way, _, run ->
            assertTrue(run.erase(way), story)
            run.wordsBack()
            val late = run.phoneChain()
            assertEquals(ClearAnswer.Cleared, run.phoneChain().clearNow(DamagedGuard), story)
            val text = run.phone.guards.text
            repeat(3) { assertEquals(ClearAnswer.Cleared, late.clearNow(DamagedGuard), story) }
            assertEquals(text, run.phone.guards.text, "a repeat changes nothing, $story")
            assertEquals(SIGNED_TXID, assertIs<UnconfirmedSend>(late.unconfirmedSend, story).txid, story)
            run.assertNothingGoes(story)
            assertEquals(listOf<String?>(SIGNED_TXID), clearAll(late, story), story)

            run.app.next = SIGNED_TXID to SIGNED_HEX
            run.app.post = { throw MobileSignerException.BroadcastUnknown("timeout") }
            assertFalse(run.app.pay(run.app.singleSigs.all.single { it.fingerprint == fp }), story)
            assertEquals(ClearAnswer.Cleared, late.clearNow(DamagedGuard), story)
            assertEquals(SIGNED_TXID, assertIs<UnconfirmedSend>(run.phoneChain().unconfirmedSend, "the wallet's own payment after it, $story").txid, story)
            assertEquals(DamagedGuard, run.jadeChain().unconfirmedSend, story)
            assertEquals(DamagedGuard, run.phoneChain(otherFp).unconfirmedSend, story)
        }
    }

    // The clear is two writes, the wallet's line and its key's, so the app can die or the disk fill between them.
    @Test
    fun aClearCutShortBetweenItsTwoWritesKeepsTheOlderPayment(): Unit = runBlocking {
        for (restarts in listOf(false, true)) eachWay(damagedFiles.filter { it.named }) { name, way, _, run ->
            val story = "$name, restarts=$restarts"
            assertTrue(run.erase(way), story)
            run.wordsBack()
            val wallet = run.phoneChain()
            val writes = run.phone.guards.writes
            run.phone.guards.onRead = { run.phone.guards.failWrite = run.phone.guards.writes > writes }
            assertEquals(ClearAnswer.NotSaved, wallet.clearNow(DamagedGuard), "it could not finish, $story")
            assertEquals(writes + 2, run.phone.guards.writes, story)
            run.phone.guards.onRead = {}
            run.phone.guards.failWrite = false
            if (restarts) run.launch()
            run.assertNothingGoes(story)
            assertTrue(SIGNED_TXID in clearAll(run.phoneChain(), story), story)
            assertTrue(run.app.pay(run.app.singleSigs.all.single { it.fingerprint == fp }), story)
        }
    }

    // A fee bump or a cancel names the payment it replaces, so its line stops all the record's payment would.
    @Test
    fun aChainThatReplacedTheRecordsPaymentCountsAsHoldingIt(): Unit = runBlocking {
        for (restarts in listOf(false, true)) eachWay(chains) { name, way, file, run ->
            val story = "$name, restarts=$restarts"
            val before = run.phone.guards.text
            assertTrue(run.erase(way), story)
            assertEquals(before, run.phone.guards.text, "the chain is not rewritten, $story")
            if (restarts) run.launch()
            run.wordsBack()
            run.assertNothingGoes(story)
            for (wallet in listOf(run.phoneChain(), run.jadeChain())) {
                if (wallet.unconfirmedSend == DamagedGuard) assertEquals(ClearAnswer.Cleared, wallet.clearNow(DamagedGuard), story)
                val held = assertIs<UnconfirmedSend>(wallet.unconfirmedSend, story)
                assertEquals(OTHER_SIGNED_TXID to listOf(SIGNED_TXID), held.txid to held.replaces, story)
                assertEquals("cancel" in file.name, held.holdsCancel, story)
            }
            run.assertNothingGoes(story)
            val wasDamaged = before!!.startsWith("*")
            assertEquals(listOf<String?>(OTHER_SIGNED_TXID), clearAll(run.jadeChain(), story), story)
            if (wasDamaged) run.launch()
            assertNull(run.phoneChain().unconfirmedSend, "one clear settles the whole chain, $story")
        }
    }

    // Only a proven block settles a chain that holds a cancel, so the payment it cancels must not settle it from the mempool either.
    @Test
    fun aHistoryThatListsTheRecordsPaymentSettlesABumpAtOnceAndACancelOnlyInABlock(): Unit = runBlocking {
        eachWay(chains.filterNot { it.text()!!.startsWith("*") }) { story, way, file, run ->
            assertTrue(run.erase(way), story)
            run.wordsBack()
            run.app.history = listOf(HotTx(SIGNED_TXID, -10_500, 0u, null))
            assertEquals("cancel" in file.name, run.phoneChain().unconfirmedSend != null, story)
            run.app.history = listOf(HotTx(SIGNED_TXID, -10_500, 1u, 1_000uL))
            assertEquals("cancel" in file.name, run.phoneChain().unconfirmedSend != null, "in a block that nobody proved, $story")
            run.app.history = listOf(HotTx(SIGNED_TXID, -10_500, 1u, 1_000uL, blockProven = true))
            assertNull(run.phoneChain().unconfirmedSend, story)
        }
    }

    // The strict move drops the record's copy, so a launch may count the chain and then the chain alone must carry the stop.
    @Test
    fun aLaunchAndAnImportTakeAChainAsTheRecordsPayment(): Unit = runBlocking {
        for (way in listOf(Way.BrokenKey, Way.OpenKey)) for (file in chains) {
            val story = "$way, $file"
            val run = ready(way, file)
            val before = run.phone.guards.text
            if (way == Way.BrokenKey) run.app.importKey(1) // refused while the record holds a payment the file does not
            assertTrue(run.app.wallets.listed.any { it.session.fingerprint == fp }, "the key is in, $story")
            run.app.addSingleSig(fp)
            run.app.addHardware(WalletKind.JADE, fp, AddressType.TAPROOT)
            if (way == Way.OpenKey) assertFalse(SIGNED_TXID in run.phone.shelf.places.getValue(Place.parse(3)!!).writes.last().bytes.decodeToString(), "the record is saved without its copy, $story")
            repeat(2) {
                run.assertNothingGoes(story)
                assertEquals(before, run.phone.guards.text, story)
                run.launch()
            }
            assertTrue(OTHER_SIGNED_TXID in clearAll(run.phoneChain(), story), story)
        }
    }

    // The other way round says nothing about the record's payment, which may be a later one, so the record stays.
    @Test
    fun aRecordWhosePaymentIsTheNewerOneIsNotErased(): Unit = runBlocking {
        for (head in listOf("", "* damaged\n", "* damaged\n$fp cleared\n")) for (broken in listOf(false, true)) {
            val story = "${head.trim()} broken=$broken"
            val run = Run()
            run.launch()
            run.app.importKey(9)
            run.record(place = 3, words = if (broken) 5 else 1, claims = 1, txid = OTHER_SIGNED_TXID)
            run.phone.guards.text = "$head$fp $SIGNED_TXID 900 $SIGNED_HEX\n"
            val before = run.phone.guards.text
            run.launch()
            assertFalse(run.erase(if (broken) Way.BrokenKey else Way.OpenKey), story)
            assertTrue(run.held(3), story)
            assertEquals(before, run.phone.guards.text, story)
        }
    }

    // The clear of the damage must not speak for a payment the phone still knows by name.
    @Test
    fun aClearOfTheDamageAloneDoesNotFreeTheOlderPayment(): Unit = runBlocking {
        eachWay(damagedFiles.filter { it.named }) { story, way, _, run ->
            assertTrue(run.erase(way), story)
            run.wordsBack()
            for (wallet in listOf<GuardExits>(run.phoneChain(), run.jadeChain())) {
                assertEquals(DamagedGuard, wallet.unconfirmedSend, story)
                assertEquals(ClearAnswer.Cleared, wallet.clearNow(DamagedGuard), story)
                assertEquals(SIGNED_TXID, assertIs<UnconfirmedSend>(wallet.unconfirmedSend, story).txid, story)
            }
            run.assertNothingGoes(story)
            run.launch()
            run.assertNothingGoes(story)
        }
    }

    @Test
    fun aHistoryThatListsTheOlderPaymentSettlesItAfterAForget(): Unit = runBlocking {
        eachWay(damagedFiles.filter { it.named } + filesThatTakeIt.first()) { story, way, _, run ->
            assertTrue(run.erase(way), story)
            run.wordsBack()
            if (run.phoneChain().unconfirmedSend == DamagedGuard) assertEquals(ClearAnswer.Cleared, run.phoneChain().clearNow(DamagedGuard), story)
            run.app.history = listOf(HotTx(SIGNED_TXID, -10_500, 0u, null))
            assertTrue(run.phoneChain().unconfirmedSend !is UnconfirmedSend, "the history lists it, $story")
            run.app.history = emptyList()
            clearAll(run.phoneChain(), story).let { assertFalse(SIGNED_TXID in it, "a settled payment is not asked for again, $story") }
            assertTrue(run.app.pay(run.app.singleSigs.all.single { it.fingerprint == fp }), story)
        }
    }

    @Test
    fun aGuardFileThatCannotBeWrittenStillStopsTheEraseUntilItCan(): Unit = runBlocking {
        for (way in Way.entries) for (file in (damagedFiles + filesThatTakeIt).filterNot { it.stopsTheKey }) {
            val story = "$way, $file"
            val run = ready(way, file, writable = false)
            val before = run.phone.guards.text
            repeat(2) { assertFalse(run.erase(way), story) }
            assertTrue(run.held(3), "the record stays, $story")
            assertEquals(before, run.phone.guards.text, story)
            run.phone.guards.failWrite = false
            assertTrue(run.erase(way), "once the file can be written, $story")
            run.wordsBack()
            run.assertNothingGoes(story)
            assertTrue(SIGNED_TXID in clearAll(run.phoneChain(), story), story)
        }
    }

    // Only an erase or a user's clear may replace a damaged file, because one that cannot be read now may be read later.
    @Test
    fun aLaunchAPaymentAndAnImportLeaveADamagedFileAsItIs(): Unit = runBlocking {
        for (way in listOf(Way.BrokenKey, Way.OpenKey)) for (file in damagedFiles) {
            val story = "$way, $file"
            val run = ready(way, file)
            run.app.addHardware(WalletKind.JADE, fp, AddressType.TAPROOT)
            val before = run.phone.guards.text
            repeat(2) {
                assertFalse(run.app.pay(run.app.hardware.all.single()), story)
                run.app.wallets.all.forEach { it.session.flushPendingSave() }
                if (way == Way.BrokenKey) {
                    assertNotNull(run.app.wallets.beginAdd()).session.restoreFromWords(wordsOfKey(1), "", accepted = true)
                    assertFalse(run.app.wallets.listed.any { it.session.fingerprint == fp }, "the key stays out while its record holds the older payment, $story")
                }
                run.launch()
            }
            assertEquals(0, run.phone.guards.writes, story)
            assertEquals(before, run.phone.guards.text, story)
            if (!run.phone.guards.unreadable) continue
            run.phone.guards.unreadable = false
            assertEquals(OTHER_SIGNED_TXID, assertIs<UnconfirmedSend>(run.phone.guards.guardOf("aabb0009"), "the other wallet's payment is still there, $story").txid)
            run.launch()
            assertEquals(SIGNED_TXID, assertIs<UnconfirmedSend>(run.phone.guards.guardOf(fp), "and the file takes the key's older one, $story").txid)
        }
    }

    // A phone whose app folder cannot be made has nowhere to keep the guard.
    @Test
    fun aKeyWithAnOlderPaymentIsNotErasedOnAPhoneWithNoGuardFile() {
        val store = storeHolding(oldRecordBytes(UnconfirmedSend(SIGNED_TXID, 900L)))
        val session = OnboardingSession(SavedWallet(store), restoreKey = { w, _, _, _ -> SoftwareAccountKey(w, TEST_CHECK, "tpub", multisigAccount(KeyNetwork.TEST)) }, forgetScans = {}, payments = PendingPayments(null))
        val opened = assertIs<UnlockResult.Opened>(SavedWallet(store).openNow())
        assertTrue(session.install(opened.record, opened.version, opened.oldGuard))
        assertFalse(session.forgetSavedWallet())
        assertEquals(0, store.erases)
    }

    // Two payments under one key cannot both be kept, so the record stays and neither is lost.
    @Test
    fun anotherPaymentOfTheKeyInTheFileStillStopsTheErase(): Unit = runBlocking {
        val files = listOf("", "* damaged\n").flatMap { head ->
            listOf("", " $TEST_TXID", " $TEST_TXID cancel").map { chain -> File("${head.trim()} another payment of the key$chain") { it.text = "$head$fp $OTHER_SIGNED_TXID 950 $OTHER_SIGNED_HEX$chain\n" } }
        }
        eachWay(files) { story, way, _, run ->
            val before = run.phone.guards.text
            repeat(2) { assertFalse(run.erase(way), story) }
            assertTrue(run.held(3), story)
            assertEquals(before, run.phone.guards.text, story)
        }
    }

    @Test
    fun anEraseThatFailedOrAnAppThatDiedBeforeItKeepsTheOlderPaymentAndTheNextOneWorks(): Unit = runBlocking {
        for (dies in listOf(false, true)) eachWay(damagedFiles + filesThatTakeIt) { name, way, file, run ->
            val story = "$name, dies=$dies"
            run.eraseFails(true)
            assertFalse(run.erase(way), story)
            assertTrue(run.held(3), story)
            run.eraseFails(false)
            if (dies) if (way == Way.Locked) run.start() else run.launch()
            assertTrue(run.erase(way), "the next one, $story")
            assertFalse(run.held(3), story)
            run.wordsBack()
            run.assertNothingGoes(story)
            assertEquals(file.named, SIGNED_TXID in clearAll(run.phoneChain(), story), story)
        }
    }

    // The user stayed after a delete that failed, so the open key must still stop until the older payment itself is cleared.
    @Test
    fun aKeyWhoseDeleteFailedStillStopsAndItsClearHoldsAfterARestart(): Unit = runBlocking {
        for (file in damagedFiles) for (restarts in listOf(false, true)) {
            val story = "$file, restarts=$restarts"
            val run = ready(Way.OpenKey, file)
            run.app.addSingleSig(fp)
            run.app.addHardware(WalletKind.JADE, fp, AddressType.TAPROOT)
            run.eraseFails(true)
            assertFalse(run.erase(Way.OpenKey), story)
            run.eraseFails(false)
            if (restarts) run.launch()
            run.assertNothingGoes(story)
            assertTrue(SIGNED_TXID in clearAll(run.phoneChain(), story), "the record still names it, $story")
            run.launch()
            assertNull(run.phoneChain().unconfirmedSend, story)
            assertTrue(run.app.pay(run.app.singleSigs.all.single()), story)
        }
    }

    @Test
    fun aForgetKeepsTheOlderPaymentsOfEveryRecord(): Unit = runBlocking {
        for (file in damagedFiles + filesThatTakeIt) for (locked in listOf(false, true)) {
            val story = "$file, locked=$locked"
            val run = Run()
            run.record(place = 1, words = 6, claims = 2, txid = OTHER_SIGNED_TXID)
            run.record(place = 3, words = 5, claims = 1)
            file.mark(run.phone.guards)
            if (locked) run.start() else run.launch()
            run.gate.forget("test")
            assertEquals(Boot.Onboarding, run.gate.boot, story)
            run.launch()
            run.wordsBack()
            run.assertNothingGoes(story)
            assertFalse(run.app.pay(run.app.singleSigs.all.single { it.fingerprint == otherFp }), story)
            assertTrue(OTHER_SIGNED_TXID in clearAll(run.phoneChain(otherFp), story), "the other key's payment, $story")
            run.assertNothingGoes(story)
            assertEquals(file.named, SIGNED_TXID in clearAll(run.phoneChain(), story), story)
        }
    }

    @Test
    fun aForgetThatCanKeepOnlyOneOfTwoOlderPaymentsErasesNeitherRecord(): Unit = runBlocking {
        val run = Run()
        run.record(place = 1, words = 6, claims = 2)
        run.record(place = 3, words = 5, claims = 1)
        run.phone.guards.text = "* damaged\n$fp $OTHER_SIGNED_TXID 950 $OTHER_SIGNED_HEX\n"
        run.launch()
        repeat(2) {
            run.gate.forget("test")
            assertIs<Boot.Broken>(run.gate.boot)
            assertTrue(run.held(1) && run.held(3))
        }
        assertEquals(SIGNED_TXID, assertIs<UnconfirmedSend>(run.phone.guards.guardOf(otherFp)).txid)
        assertEquals(OTHER_SIGNED_TXID, assertIs<UnconfirmedSend>(run.phone.guards.guardOf(fp)).txid)
    }

    // A damaged file may hide any wallet's payment, so giving way to the kept one must free no wallet.
    @Test
    fun aForgetOverADamagedFileFreesNoOtherWallet(): Unit = runBlocking {
        for (way in listOf(Way.BrokenKey, Way.OpenKey)) for (file in damagedFiles.filter { it.named }) {
            val story = "$way, $file"
            val run = ready(way, file)
            val other = run.app.addSingleSig(fingerprintOfKey(wordsOfKey(9)))
            val vaultGuards = run.phone.vaultGuards.text
            assertTrue(run.erase(way), story)
            assertFalse(run.app.pay(other), story)
            run.launch()
            assertFalse(run.app.pay(run.app.singleSigs.all.single()), story)
            assertEquals(emptyList(), run.posts, story)
            assertEquals(vaultGuards, run.phone.vaultGuards.text, story)
            assertNotNull(run.phoneChain(other.fingerprint).unconfirmedSend, "and Send says why, $story")
        }
    }
}

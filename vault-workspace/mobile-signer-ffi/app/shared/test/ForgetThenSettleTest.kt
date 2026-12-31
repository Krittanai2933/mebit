package com.mebit.app.data

import com.mebit.app.Place
import com.mebit.app.WriteMode
import com.mebit.app.WriteResult
import com.mebit.app.navigation.Boot
import com.mebit.app.navigation.WalletGateState
import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.HotSendResult
import com.mebit.ffi.signer.HotTx
import com.mebit.ffi.signer.WalletKind
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Issues #120 and #126 together. A key's record names an older payment, the guard file is damaged, and the record is erased. The same words
 * come back, and the older payment then settles by its txid, by the list of the wallet that paid it, or by its user. The damage is one
 * question for each wallet, whether its user answers it before the erase, before the payment settles, or after.
 */
class ForgetThenSettleTest {
    private val fp = fingerprintOfKey(wordsOfKey(1))

    private enum class On(val kind: WalletKind?) { Phone(null), Jade(WalletKind.JADE), Safe7(WalletKind.TREZOR_SAFE7) }

    /** How the record goes: the recovery screen's Forget, the unlock screen's, the delete of a key that never opens, and of one that is open. */
    private enum class Way { Recovery, Locked, BrokenKey, OpenKey }

    private enum class Settles { ByLook, ByPayersList, ByUser }

    /** When the user of the wallet on screen clears the damage. */
    private enum class Cleared { BeforeTheErase, BeforeThePaymentSettles, AfterThePaymentSettled }

    private val damages = mapOf<String, (FakePlainFile) -> Unit>(
        "garbage" to { it.text = "garbage\n" },
        "unreadable" to { it.unreadable = true },
        "damaged before" to { it.text = "* damaged\naabb0009 cleared\n" },
    )

    private inner class Run(val on: On) {
        val phone = NamedPhone()
        val posts = mutableListOf<String>()
        val asked = mutableListOf<String>()

        /** The older payment as the explorer holds it, and whether the payer's list names it. */
        var known: HotTx? = null
        var listed = false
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
            app.lookUp = { _, txid ->
                asked += txid
                known?.takeIf { it.txid == txid }
            }
            app.historyOf = { d -> listOfNotNull(known.takeIf { listed && d == app.singleSigs.all.find { w -> w.addressType == AddressType.TAPROOT }?.descriptor }) }
            gate = WalletGateState(app.wallets)
        }

        suspend fun launch() {
            start()
            if (gate.boot == Boot.Locked) gate.unlock("test")
            app.book.sync()
        }

        /** The wallet on screen, and a Taproot wallet of the same key, which made the older payment. */
        suspend fun wallets() {
            if (app.singleSigs.all.none { it.addressType == AddressType.TAPROOT }) app.addSingleSig(fp, AddressType.TAPROOT)
            if (on == On.Phone && app.singleSigs.all.none { it.addressType == AddressType.NATIVE_SEGWIT }) app.addSingleSig(fp)
            if (on.kind != null && app.hardware.all.isEmpty()) app.addHardware(on.kind, fp, AddressType.LEGACY)
        }

        private fun single(type: AddressType) = app.singleSigs.all.single { it.addressType == type }

        suspend fun shown(): GuardExits =
            if (on == On.Phone) app.singleSigs.chain(single(AddressType.NATIVE_SEGWIT)).apply { refresh() } else app.hardware.chain(app.hardware.all.single()).apply { refresh() }

        suspend fun payer(): GuardExits = app.singleSigs.chain(single(AddressType.TAPROOT)).apply { refresh() }

        suspend fun pay(): Boolean = if (on == On.Phone) app.pay(single(AddressType.NATIVE_SEGWIT)) else app.pay(app.hardware.all.single())

        suspend fun payerPays(): Boolean = app.pay(single(AddressType.TAPROOT))

        suspend fun assertNothingGoes(story: String) {
            assertFalse(pay(), "the wallet on screen, $story")
            assertFalse(payerPays(), "the payer, $story")
            assertEquals(emptyList(), posts, story)
        }

        fun record(words: Int) {
            val bytes = v1Bytes(words = wordsOfKey(words).joinToString(" ").encodeToByteArray(), flags = 8 or 1, fingerprint = fp.encodeToByteArray()) + sendSection(SIGNED_TXID.encodeToByteArray(), 900L)
            assertIs<WriteResult.Written>(phone.shelf.places.getValue(Place.parse(3)!!).write(bytes, WriteMode.Create))
        }
    }

    private fun GuardExits.clears(guard: Unsettled, story: String) {
        assertEquals(guard, unconfirmedSend, story)
        assertEquals(ClearAnswer.Cleared, clearNow(guard), story)
    }

    /** A phone one step before [way] erases the record that names the older payment, over a guard file that [damage] damaged. */
    private suspend fun ready(on: On, way: Way, damage: (FakePlainFile) -> Unit): Run = Run(on).apply {
        if (way == Way.BrokenKey || way == Way.OpenKey) {
            launch()
            app.importKey(9)
        }
        record(words = if (way == Way.Locked || way == Way.OpenKey) 1 else 5)
        damage(phone.guards)
        if (way == Way.Locked) start() else launch()
    }

    private suspend fun Run.erase(way: Way): Boolean = when (way) {
        Way.Recovery, Way.Locked -> {
            gate.forget("test")
            gate.boot == Boot.Onboarding
        }
        Way.BrokenKey -> app.wallets.removeBrokenKey(Place.parse(3)!!, app.book) { true } == KeyRemoval.Removed
        Way.OpenKey -> app.wallets.removeKey(app.wallets.listed.single { it.session.fingerprint == fp }, app.book, { true }) == KeyRemoval.Removed
    }

    /** The whole story with a restart at each step that [restarts] names. */
    private suspend fun tell(on: On, way: Way, name: String, settles: Settles, cleared: Cleared, restarts: Int) {
        val story = "$on, $way, $name, $settles, damage cleared $cleared, restarts=${restarts.toString(2)}"
        val run = ready(on, way, damages.getValue(name))
        suspend fun between(step: Int) { if (restarts shr step and 1 == 1) run.launch() }
        if (cleared == Cleared.BeforeTheErase) {
            run.wallets()
            run.assertNothingGoes(story)
            run.shown().clears(DamagedGuard, story)
        }
        assertTrue(run.erase(way), story)
        between(0)
        run.app.importKey(1)
        run.wallets()
        between(1)
        run.assertNothingGoes(story)
        if (cleared == Cleared.BeforeThePaymentSettles) run.shown().clears(DamagedGuard, story)
        between(2)
        val early = cleared != Cleared.AfterThePaymentSettled
        if (early) assertEquals(SIGNED_TXID, assertIs<UnconfirmedSend>(run.shown().unconfirmedSend, story).txid, story) else assertEquals(DamagedGuard, run.shown().unconfirmedSend, story)
        run.known = HotTx(SIGNED_TXID, -10_500, 0u, null)
        run.assertNothingGoes("no block holds it and no list names it, $story")

        // The wallet on screen settles it by its txid once its own damage is cleared. Else the payer does, after its own question.
        val payerSettles = !early || settles == Settles.ByPayersList
        if (payerSettles) run.payer().clears(DamagedGuard, "the payer's one question, $story")
        between(3)
        run.assertNothingGoes(story)
        when (settles) {
            Settles.ByLook -> run.known = HotTx(SIGNED_TXID, -10_500, 1u, 1_790_000_000uL, blockProven = true)
            Settles.ByPayersList -> run.listed = true
            Settles.ByUser -> (if (payerSettles) run.payer() else run.shown()).let { it.clears(assertIs<UnconfirmedSend>(it.unconfirmedSend, story), story) }
        }
        if (payerSettles) assertNull(run.payer().unconfirmedSend, "the payer is free, $story") else assertNull(run.shown().unconfirmedSend, "it is settled, $story")
        between(4)
        if (!early) {
            assertFalse(run.pay(), "its own damage still stops it, $story")
            run.shown().clears(DamagedGuard, story)
        }
        assertNull(run.shown().unconfirmedSend, "nothing more is asked, $story")
        run.launch()
        assertNull(run.shown().unconfirmedSend, "and a restart asks nothing, $story")
        assertEquals(emptyList(), run.posts, story)
        assertTrue(run.pay(), story)
        if (!payerSettles) {
            assertFalse(run.payerPays(), "the payer's user has not answered for it, $story")
            run.payer().clears(DamagedGuard, "the payer's one question, $story")
        }
        assertNull(run.payer().unconfirmedSend, story)
        assertTrue(run.payerPays(), story)
        assertEquals(2, run.posts.size, story)
    }

    private fun tellAll(on: On) = runBlocking {
        for (way in Way.entries) for (name in damages.keys) for (settles in Settles.entries) for (cleared in Cleared.entries) {
            if (cleared == Cleared.BeforeTheErase && way != Way.BrokenKey && way != Way.OpenKey) continue // no wallet opens before that Forget
            for (restarts in 0 until 32) tell(on, way, name, settles, cleared, restarts)
        }
    }

    @Test
    fun aPhoneWalletAsksOnceAboutTheDamageAndWaitsForTheOlderPayment() = tellAll(On.Phone)

    @Test
    fun aJadeWalletAsksOnceAboutTheDamageAndWaitsForTheOlderPayment() = tellAll(On.Jade)

    @Test
    fun aSafe7WalletAsksOnceAboutTheDamageAndWaitsForTheOlderPayment() = tellAll(On.Safe7)

    // The file goes bad and the key is deleted while a device wallet shows the payment, with no restart. The delete names the payment in the new file.
    @Test
    fun aDeviceWalletKeepsThePaymentOnScreenWhileItsKeyIsDeletedOverADamagedFileAndThenAsksOnce(): Unit = runBlocking {
        for (on in listOf(On.Jade, On.Safe7)) for (byUser in listOf(false, true)) for (restarts in listOf(false, true)) for (bad in listOf("garbage", "unreadable")) {
            val story = "$on, byUser=$byUser, restarts=$restarts, $bad"
            val run = ready(on, Way.OpenKey) { it.failWrite = true } // the payment stays in the key's record
            run.wallets()
            val older = assertIs<UnconfirmedSend>(run.shown().unconfirmedSend, story)
            run.phone.guards.failWrite = false
            damages.getValue(bad)(run.phone.guards)
            assertEquals(older, run.shown().unconfirmedSend, story)
            assertTrue(run.erase(Way.OpenKey), story)
            assertEquals(older, run.shown().unconfirmedSend, "the same payment after the delete, $story")
            assertFalse(run.pay(), story)
            if (byUser) {
                run.shown().clears(older, story)
            } else {
                run.known = HotTx(SIGNED_TXID, -10_500, 1u, 1_790_000_000uL, blockProven = true)
                assertEquals(DamagedGuard, run.shown().unconfirmedSend, "a block settles it, $story")
            }
            if (restarts) run.launch()
            assertFalse(run.pay(), "the damage is still to answer, $story")
            run.shown().clears(DamagedGuard, story)
            if (restarts) run.launch()
            assertNull(run.shown().unconfirmedSend, story)
            assertEquals(emptyList(), run.posts, story)
            assertTrue(run.pay(), story)
        }
    }

    // The payment moved from the record to the file before the file went bad, so only the wallet's screen still names it when the key goes.
    @Test
    fun aDeviceWalletAloneStillNamesThePaymentAfterItsKeyIsDeletedAndTheWordsComeBack(): Unit = runBlocking {
        for (on in listOf(On.Jade, On.Safe7)) for (wordsBack in listOf(false, true)) for (bad in listOf("garbage", "unreadable")) {
            val story = "$on, wordsBack=$wordsBack, $bad"
            val run = ready(on, Way.OpenKey) {}
            run.wallets()
            val older = assertIs<UnconfirmedSend>(run.shown().unconfirmedSend, story)
            damages.getValue(bad)(run.phone.guards)
            assertEquals(older, run.shown().unconfirmedSend, story)
            assertTrue(run.erase(Way.OpenKey), story)
            assertEquals(older, run.shown().unconfirmedSend, "after the delete, $story")
            if (wordsBack) run.app.importKey(1)
            assertFalse(run.pay(), story)
            run.shown().clears(older, story)
            assertFalse(run.pay(), "the damage is still to answer, $story")
            run.shown().clears(DamagedGuard, story)
            assertNull(run.shown().unconfirmedSend, story)
            assertEquals(emptyList(), run.posts, story)
            assertTrue(run.pay(), story)
        }
    }
}

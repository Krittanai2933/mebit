package com.mebit.app.data

import com.mebit.app.WriteMode
import com.mebit.app.WriteResult
import com.mebit.app.Why
import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.TxSeen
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
 * The clear of a payment that a build before the wallets' own lines left for the whole key, in the guard file under the key's fingerprint or in the
 * key's own record. It may be of any wallet of that key, so it needs a block, and once cleared it is asked about before the next payment of each of
 * them. Run on the app as it is wired, with a phone wallet and a Jade's wallet of the key.
 */
class OlderGuardClearTest {
    private val fp = fingerprintOfKey(wordsOfKey(1))
    private val line = "$fp $SIGNED_TXID 900 $SIGNED_HEX\n"

    /** Where the phone still has the older payment. */
    private enum class Kept { File, Record, Both }

    /** Which wallet of the key its user clears it from. */
    private enum class By { Phone, Jade }

    private inner class Run(val phone: NamedPhone = NamedPhone()) {
        lateinit var app: NamedApp
        val asked = mutableListOf<String>()
        var node: (String) -> TxSeen = { TxSeen.NOT_KNOWN }
        val posts: List<String> get() = app.posts

        suspend fun launch() = apply {
            app = phone.open()
            app.next = OTHER_SIGNED_TXID to OTHER_SIGNED_HEX
            app.node = { _, txid ->
                asked += txid
                node(txid)
            }
        }

        suspend fun wallet(by: By): GuardExits = when (by) {
            By.Phone -> app.singleSigs.chain(app.singleSigs.all.single { it.fingerprint == fp }).apply { refresh() }
            By.Jade -> app.hardware.chain(app.hardware.all.single { it.fingerprint == fp }).apply { refresh() }
        }

        suspend fun pays(by: By): Boolean = when (by) {
            By.Phone -> app.pay(app.singleSigs.all.single { it.fingerprint == fp })
            By.Jade -> app.pay(app.hardware.all.single { it.fingerprint == fp })
        }

        fun lineOf(by: By): String? = when (by) {
            By.Phone -> (app.singleSigs.chain(app.singleSigs.all.single { it.fingerprint == fp })).lastError
            By.Jade -> (app.hardware.chain(app.hardware.all.single { it.fingerprint == fp })).lastError
        }
    }

    /** A phone with key 1 on it, its phone wallet and a Jade's wallet of the same words, whose older payment is kept in [kept]. */
    private suspend fun upgraded(kept: Kept): Run {
        val run = Run().launch()
        run.app.importKey(9)
        run.app.importKey(1)
        run.app.addSingleSig(fp)
        run.app.addHardware(WalletKind.JADE, fp, AddressType.TAPROOT)
        when (kept) {
            Kept.File -> run.phone.guards.text = line
            else -> {
                val place = run.phone.shelf.places.values.first { store -> store.writes.lastOrNull()?.bytes?.decodeToString().orEmpty().contains("word1") }
                place.erase()
                val old = v1Bytes(words = wordsOfKey(1).joinToString(" ").encodeToByteArray(), flags = 8 or 1, fingerprint = fp.encodeToByteArray()) + sendSection(SIGNED_TXID.encodeToByteArray(), 900L)
                assertIs<WriteResult.Written>(place.write(old, WriteMode.Create))
                if (kept == Kept.Record) run.phone.guards.failWrite = true else place.write = WriteResult.Unavailable(Why.TryLater)
            }
        }
        run.launch()
        run.phone.guards.failWrite = false
        run.phone.shelf.places.values.forEach { it.write = null }
        assertEquals(kept == Kept.Record, run.phone.guards.text == null, "$kept: the guard file")
        for (by in By.entries) assertEquals(SIGNED_TXID, assertIs<UnconfirmedSend>(run.wallet(by).unconfirmedSend, "$kept, $by").txid)
        return run
    }

    private suspend fun each(check: suspend (kept: Kept, by: By, where: String, run: Run) -> Unit) {
        for (kept in Kept.entries) for (by in By.entries) check(kept, by, "kept in $kept, cleared from the wallet of $by", upgraded(kept))
    }

    @Test
    fun anOlderPaymentThatANodeKnowsWaitsForItsBlock(): Unit = runBlocking {
        each { _, by, where, run ->
            val file = run.phone.guards.text
            run.node = { TxSeen.UNCONFIRMED }
            val exits = run.wallet(by)
            val guard = assertNotNull(exits.unconfirmedSend)
            val form = formOf("tb1qdest", 10_000L)
            assertEquals(ClearAnswer.Waits(SIGNED_TXID), exits.clearNow(guard, form), where)
            assertEquals(listOf(SIGNED_TXID), run.asked, where)
            assertEquals(file, run.phone.guards.text, "$where: the file")
            assertEquals("tb1qdest" to null, form.destination to form.found, "$where: the form")
            for (other in By.entries) {
                assertEquals(SIGNED_TXID, assertIs<UnconfirmedSend>(run.wallet(other).unconfirmedSend, where).txid)
                assertFalse(run.pays(other), "$where: a payment of the wallet of $other")
            }
            assertEquals(emptyList(), run.posts, where)

            run.node = { TxSeen.IN_BLOCK }
            assertEquals(ClearAnswer.Out(SIGNED_TXID), exits.clearNow(guard, form), "$where: in a block")
            assertEquals("" to SIGNED_TXID, form.destination to form.found?.txid, where)
            run.asked.clear()
            for (other in By.entries) {
                assertNull(run.wallet(other).unconfirmedSend, "$where: the wallet of $other")
                assertTrue(run.pays(other), "$where: the wallet of $other")
            }
            assertEquals(emptyList(), run.asked, "$where: nothing is left to ask about")
            assertNull(run.phone.guards.text, where)
            for (other in By.entries) assertNull(run.launch().wallet(other).unconfirmedSend, "$where: no restart brings it back")
        }
    }

    @Test
    fun anOlderPaymentThatNoNodeCanSpeakOfStays(): Unit = runBlocking {
        each { _, by, where, run ->
            val file = run.phone.guards.text
            run.node = { error("no connection") }
            val exits = run.wallet(by)
            assertEquals(ClearAnswer.NotAsked, exits.clearNow(assertNotNull(exits.unconfirmedSend)), where)
            assertEquals(file, run.phone.guards.text, where)
            for (other in By.entries) assertFalse(run.pays(other), "$where: $other")
            assertEquals(emptyList(), run.posts, where)
        }
    }

    // It may be any wallet's of the key, so each of them asks, in this run and the next, and a mempool is no word that it is settled.
    @Test
    fun aClearedOlderPaymentIsAskedAboutBeforeTheNextPaymentOfEachWalletOfTheKey(): Unit = runBlocking {
        for (restarts in listOf(false, true)) for (pays in By.entries) each { _, by, story, run ->
            val where = "$story, the wallet of $pays pays, restarts=$restarts"
            val exits = run.wallet(by)
            assertEquals(ClearAnswer.Cleared, exits.clearNow(assertNotNull(exits.unconfirmedSend)), where)
            assertEquals(unseenLine(fp, 1_000L, SIGNED_TXID), run.phone.guards.text, where)
            if (restarts) run.launch()
            run.asked.clear()
            for (other in By.entries) assertNull(run.wallet(other).unconfirmedSend, where)

            run.node = { TxSeen.UNCONFIRMED }
            assertFalse(run.pays(pays), where)
            assertEquals(EARLIER_WAITS, run.lineOf(pays), where)
            run.node = { error("no connection") }
            assertFalse(run.pays(pays), where)
            assertEquals(EARLIER_NOT_ASKED, run.lineOf(pays), where)
            run.node = { TxSeen.IN_BLOCK }
            assertFalse(run.pays(pays), "$where: its user reads first that it is out")
            assertEquals(emptyList(), run.posts, where)
            assertNull(run.phone.guards.text, where)
            assertEquals(List(3) { SIGNED_TXID }, run.asked, where)
            for (other in By.entries) assertTrue(run.pays(other), "$where: then the wallet of $other")
        }
    }

    @Test
    fun aClearedOlderPaymentHoldsUpNoWalletOfAnotherKey(): Unit = runBlocking {
        val run = upgraded(Kept.File)
        val exits = run.wallet(By.Phone)
        assertEquals(ClearAnswer.Cleared, exits.clearNow(assertNotNull(exits.unconfirmedSend)))
        val other = run.app.addSingleSig(fingerprintOfKey(wordsOfKey(9)))
        run.asked.clear()
        run.node = { TxSeen.UNCONFIRMED }
        assertTrue(run.app.pay(other))
        assertEquals(emptyList(), run.asked)
    }

    /**
     * The clear writes three times at most: the memory of the payment, the key's record without the guard, and the guard file without it. Each is made
     * to fail in turn, and the app then goes on or is killed there. Wherever it stopped, the phone still stops the payment, by its guard or by the
     * question, and a clear that says Cleared is one that did everything.
     */
    @Test
    fun aClearThatStopsAtAnyOfItsWritesNeverLetsAPaymentOverTheOlderOne(): Unit = runBlocking {
        for (step in Step.entries) for (killed in listOf(false, true)) for (pays in By.entries) each { kept, by, story, run ->
            val where = "$story, $step fails, killed=$killed, the wallet of $pays pays"
            val stores = run.phone.shelf.places.values
            var writes = 0
            run.phone.guards.onWrite = {
                writes++
                run.phone.guards.failWrite = step == Step.TheMemory && writes == 1 || step == Step.TheFile && writes == 2
            }
            if (step == Step.TheRecord) stores.forEach { it.write = WriteResult.Unavailable(Why.TryLater) }
            val exits = run.wallet(by)
            val answer = exits.clearNow(assertNotNull(exits.unconfirmedSend))
            run.phone.guards.onWrite = {}
            run.phone.guards.failWrite = false
            stores.forEach { it.write = null }

            // A guard that only the file holds takes one write, and one that only the record holds leaves the file nothing to drop.
            val fails = when (step) {
                Step.TheMemory -> true
                Step.TheRecord -> kept != Kept.File
                Step.TheFile -> kept == Kept.Both
            }
            assertEquals(if (fails) ClearAnswer.NotSaved else ClearAnswer.Cleared, answer, where)
            if (fails && !killed) assertNotNull(run.wallet(by).unconfirmedSend, "$where: the page still shows it")
            if (killed) run.launch()

            run.node = { TxSeen.UNCONFIRMED }
            assertFalse(run.pays(pays), where)
            assertEquals(emptyList(), run.posts, "$where: nothing leaves the phone")
            if (!fails) return@each
            run.node = { TxSeen.NOT_KNOWN }
            run.wallet(by).run { assertEquals(ClearAnswer.Cleared, clearNow(assertNotNull(unconfirmedSend, where)), "$where: the second try") }
            assertEquals(unseenLine(fp, 1_000L, SIGNED_TXID), run.phone.guards.text, "$where: remembered once")
            run.launch()
            for (other in By.entries) assertNull(run.wallet(other).unconfirmedSend, "$where: no restart brings it back")
            assertTrue(run.pays(pays), where)
        }
    }

    private enum class Step { TheMemory, TheRecord, TheFile }
}

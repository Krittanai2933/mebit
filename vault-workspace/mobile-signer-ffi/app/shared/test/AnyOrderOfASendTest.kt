package com.mebit.app.data

import com.mebit.ffi.signer.TxSeen
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * One wallet driven in any order: the user types, posts, clears a guard, posts a guard's bytes again and opens Send anew, while reads begin and
 * end around it. A post whose answer was lost may reach the nodes later, and the nodes may give no answer when they are asked. [Told] knows only
 * what the user typed and was told, and says after every step what may be paid and what the screens must hold.
 */
class AnyOrderOfASendTest {
    /** A payment that left the phone: what it asked for, whether the network has it at once or may get it later, and whether a read or a clear found it. */
    private class Sent(val tx: SignedTx, val payee: String, val sats: Long, val onChain: Boolean, val lost: Boolean) {
        var listed = false
    }

    private class Told(val wallet: PayingWallet, val random: Random, val story: String) {
        private val log = mutableListOf<String>()
        private val where get() = "$wallet, $story: ${log.joinToString()}"
        private var made = 0

        /** What the user typed and may still be paid, or null. */
        private var asked: Pair<String, Long>? = null

        /** The payment whose line the empty form shows, or null. */
        private var named: Sent? = null

        /** The payment whose outcome nobody knows and whose guard stands. */
        private var unknown: Sent? = null

        /** Every payment that left the phone and that the user was not told is out, a refused one and one whose guard they cleared included. */
        private val untold = mutableListOf<Sent>()

        /** Those of [untold] whose guard the user cleared because no node knew them, in that order. The nodes are asked about each before the next payment. */
        private val cleared = mutableListOf<Sent>()
        private val chain = mutableListOf<Sent>()
        private var readRuns = false
        var paid = 0
            private set

        /** How often the question before a payment stopped it, and how often the one of a clear found the payment. */
        var stopped = 0
            private set
        var foundByAClear = 0
            private set

        private fun next(): SignedTx = relocked(++made).let { (txid, hex) -> SignedTx(txid, hex) }

        private fun types() {
            val (payee, sats) = listOf(FIRST_PAYEE, OTHER_PAYEE).random(random) to listOf(PAID_SATS, 55_000L).random(random)
            log += "types ${payee.takeLast(4)} $sats"
            wallet.fills(payee, sats)
            asked = payee to sats
            named = null
        }

        private fun opens() {
            log += "opens Send"
            wallet.opensSend()
            asked = null
            named = null
        }

        /** Sets what the nodes say from now on: the truth, or nothing. Tells whether they answer. */
        private fun nodes(): Boolean {
            val answer = random.nextInt(4) != 0
            log += if (answer) "the nodes answer" else "no node answers"
            wallet.knows = { txid ->
                check(answer) { "no connection" }
                val sent = chain.indexOfFirst { it.tx.txid == txid }
                if (sent < 0) TxSeen.NOT_KNOWN else if (sent % 2 == 0) TxSeen.UNCONFIRMED else TxSeen.IN_BLOCK
            }
            return answer
        }

        private fun pays() {
            val tx = next()
            val request = asked
            if (request != null && unknown == null && cleared.isNotEmpty()) {
                val answer = nodes()
                val out = cleared.find { it in chain }
                if (!answer || out != null) {
                    log += "pays, stopped"
                    if (answer) stopped++
                    wallet.answer = { error("$where: a payment leaves the phone over one that may be out") }
                    val questions = wallet.asked.size
                    assertTrue(wallet.signs(tx), "$where: signed")
                    assertFalse(wallet.posts(), where)
                    assertTrue(wallet.asked.size > questions, "$where: the nodes were asked")
                    if (answer) isTold(listOfNotNull(out)) else assertEquals(EARLIER_NOT_ASKED, wallet.line, where)
                    return
                }
            }
            // A read listed it while the form held something else, so nobody was told, and the same payment may not go out before that.
            val known = untold.filter { it.listed && request == it.payee to it.sats }.takeIf { unknown == null }.orEmpty()
            val may = request != null && unknown == null && known.isEmpty()
            val end = random.nextInt(4)
            log += "pays ${tx.txid.take(4)} ${listOf("out", "unknown and out", "unknown and lost", "refused")[end]}"
            var reached = false
            wallet.answer = { txid ->
                assertTrue(may, "$where: a payment nobody asked for leaves the phone")
                assertEquals(tx.txid, txid, where)
                assertEquals(txid, (wallet.file.guardOf(guardKey) as? UnconfirmedSend)?.txid, "$where: it leaves with its guard on the phone")
                assertEquals(emptyList(), cleared.filter { it in chain }.map { it.tx.txid }, "$where: a payment whose guard the user cleared is out, and nobody told them")
                reached = true
                val sent = Sent(tx, request!!.first, request.second, onChain = end < 2, lost = end == 2)
                if (sent.onChain) chain += sent
                if (end != 3) unknown = sent
                untold += sent
                listOf(POST_OUT, POST_UNKNOWN, POST_UNKNOWN, POST_REFUSED)[end](txid)
            }
            val out = wallet.signs(tx) && wallet.posts()
            assertEquals(may, reached, "$where: whether the payment left the phone, with the line ${wallet.line}")
            assertEquals(may && end == 0, out, "$where: whether it reads as sent")
            if (reached) paid++
            if (known.isNotEmpty()) isTold(known)
            if (out) {
                unknown = null
                untold.removeAll { it.tx.txid == tx.txid }
                opens()
            }
        }

        private fun clears() {
            val guard = unknown ?: return
            val answer = nodes()
            log += "clears"
            val end = wallet.clearGuard()
            if (!answer) {
                assertEquals(ClearAnswer.NotAsked, end, where)
                return
            }
            unknown = null
            if (guard !in chain) {
                assertEquals(ClearAnswer.Cleared, end, where)
                cleared += guard
                return
            }
            assertEquals(ClearAnswer.Out(guard.tx.txid), end, where)
            guard.listed = true
            foundByAClear++
            // The clear's own page names it. The form does too, unless it holds or names another payment.
            if (named == null && (asked == null || asked == guard.payee to guard.sats)) isTold(listOf(guard))
        }

        /** A post whose answer was lost reaches the nodes only now, with its guard on the phone or not. */
        private fun arrives() {
            val late = untold.filter { it.lost && it !in chain }.randomOrNull(random) ?: return
            log += "${late.tx.txid.take(4)} arrives"
            chain += late
        }

        private fun reposts() {
            val guard = unknown ?: return
            val end = random.nextInt(3)
            log += "reposts ${listOf("out", "unknown", "refused")[end]}"
            var again = 0
            wallet.answer = { txid ->
                assertEquals(guard.tx.txid, txid, "$where: only the guard's own bytes go again")
                again++
                listOf(POST_OUT, POST_UNKNOWN, POST_REFUSED)[end](txid)
            }
            assertEquals(listOf(Repost.Out, Repost.Unknown, Repost.Refused)[end], wallet.reposts(), where)
            assertEquals(1, again, where)
            if (end != 0) return
            if (guard !in chain) chain += guard
            unknown = null
            untold -= guard
            // A one-key wallet's screen drops its form with a repost that went out, and a several-key send does it itself.
            if (wallet !is PayingVault) wallet.form.reset()
            asked = null
            named = null
        }

        /** A read of the wallet, with up to two steps of the user while its coins are read and two more while its history is. */
        private fun reads() {
            val steps = List(2) { random.nextInt(3) }
            log += "a read begins"
            readRuns = true
            wallet.onCoins = { repeat(steps[0]) { step() } }
            wallet.onHistory = {
                wallet.onHistory = {}
                log += "loads its history"
                repeat(steps[1]) { step() }
                wallet.listed = chain.flatMap { listing(it.tx) }
            }
            wallet.reads()
            readRuns = false
            log += "and ends"
            val listed = untold.filter { it in chain }.onEach { it.listed = true }
            if (unknown in listed) unknown = null
            val held = listed.filter { asked == null || asked == it.payee to it.sats }
            // An empty form that names one already keeps its line, and the next reads look for the others.
            if (held.isNotEmpty() && named == null) isTold(held)
        }

        /** The form is empty and names one of [out], which the user typed or could type now. The others are still to be told. */
        private fun isTold(out: List<Sent>) {
            assertEquals("" to 0L, wallet.form.destination to wallet.form.amountSats, "$where: a payment that is out stays in the form")
            named = assertNotNull(out.find { it.tx.txid == wallet.form.found?.txid }, "$where: the page names ${wallet.form.found?.txid}").also {
                untold -= it
                cleared -= it
            }
            asked = null
        }

        private fun step() {
            when (random.nextInt(9)) {
                0, 1 -> types()
                2, 3 -> pays()
                4 -> clears()
                5 -> reposts()
                6 -> opens()
                7 -> arrives()
                else -> if (!readRuns) reads()
            }
            holds()
        }

        /** What the screens hold of what the user was told. */
        private fun holds() {
            assertEquals(unknown?.tx?.txid, (wallet.guard as? UnconfirmedSend)?.txid, "$where: the guard on the screens")
            assertEquals(unknown?.tx?.txid, (wallet.file.guardOf(guardKey) as? UnconfirmedSend)?.txid, "$where: the guard on the phone")
            assertEquals(cleared.map { it.tx.txid }, wallet.payments.unseen(guardKey, wallet.clock).map { it.send.txid }, "$where: the cleared payments the phone remembers")
            named?.let { assertEquals(it.tx.txid, wallet.form.found?.txid, "$where: the line stays") }
            val now = asked ?: return
            assertEquals(now, wallet.form.destination to wallet.form.amountSats, "$where: what the user typed stays")
            assertNull(wallet.form.found, "$where: a line of an old payment over a new one")
        }

        private val guardKey = wallet.guardKey

        fun runs(steps: Int) = repeat(steps) { step() }
    }

    @Test
    fun noOrderOfStepsPaysWhatTheUserDidNotAskForOrKeepsAPaymentThatIsOut() {
        val walks = (0 until SEEDS).flatMap { seed -> everyPayer().map { Told(it, Random(seed), "seed $seed").apply { runs(STEPS) } } }
        val reached = listOf(walks.sumOf { it.paid }, walks.sumOf { it.stopped }, walks.sumOf { it.foundByAClear })
        assertTrue(reached[0] > SEEDS && reached.drop(1).all { it > SEEDS / 10 }, "payments that left the phone, stopped ones and clears that found theirs: $reached")
    }

    private companion object {
        const val SEEDS = 150
        const val STEPS = 25
    }
}

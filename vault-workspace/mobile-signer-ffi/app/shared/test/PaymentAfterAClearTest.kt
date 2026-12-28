package com.mebit.app.data

import com.mebit.ffi.signer.TxSeen
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The user cleared a payment that no node knew, and it reached a node after that: the post's answer was lost and the node took the bytes late. The
 * next payment asks the nodes about it once more, right before it would leave the phone, and never goes over one that is out.
 */
class PaymentAfterAClearTest {
    private val third = relocked(5).let { (txid, hex) -> SignedTx(txid, hex) }
    private val nothing = listOf<Any>("", "", 0L, false)
    private val silent: (String) -> TxSeen = { error("esplora get: no connection") }

    /** What the user pays next, beside what the first payment paid. */
    private val nexts = listOf(
        "the same payment" to (FIRST_PAYEE to PAID_SATS),
        "another recipient" to (OTHER_PAYEE to PAID_SATS),
        "the same recipient, another amount" to (FIRST_PAYEE to 55_000L),
    )

    /** How a wallet of each kind came to have a cleared payment, in this run of the app or an earlier one. */
    private val cleared = listOf<Pair<String, (PayingWallet) -> PayingWallet>>(
        "posted and cleared in this run" to { it.paysUnknown().clears() },
        "posted in an earlier run and cleared in this one" to { it.paysUnknown().nextRun().apply { opensSend() }.clears() },
        "posted and cleared in an earlier run" to { it.paysUnknown().clears().nextRun().apply { opensSend() } },
    )

    private fun PayingWallet.clears() = apply { assertEquals(ClearAnswer.Cleared, clearGuard(), "$this: the clear") }

    /** Every wallet kind, in each of the ways of [cleared], with each of [nexts] signed and one tap from its post. */
    private fun everyNext(check: PayingWallet.(where: String, request: Pair<String, Long>) -> Unit) {
        for (kind in everyPayer().indices) for ((how, clear) in cleared) for ((what, request) in nexts) {
            val wallet = clear(everyPayer()[kind])
            val where = "$wallet, $how, $what"
            assertNull(wallet.guard, "$where: the guard is gone")
            wallet.fills(request.first, request.second)
            assertTrue(wallet.signs(SECOND_TX), "$where: signed")
            wallet.check(where, request)
        }
    }

    @Test
    fun aClearedPaymentThatReachedANodeStopsTheNextOneBeforeItLeaves() = everyNext { where, request ->
        val before = posted
        val questions = asked.size
        knows = { txid -> if (txid == FIRST_TX.txid) TxSeen.UNCONFIRMED else TxSeen.NOT_KNOWN }
        assertFalse(posts(), "$where: the post")
        assertEquals(before, posted, "$where: nothing leaves the phone")
        assertEquals(listOf(FIRST_TX.txid), asked.drop(questions), "$where: who was asked about")
        assertEquals(nothing, typed(), "$where: the form")
        val found = assertNotNull(form.found, "$where: the page says where the first payment went")
        assertEquals(FIRST_TX.txid to false, found.txid to found.cancelled, where)
        // The figures the page keeps are those of the payment that was about to go, or of the first one when this run posted it and they are the same.
        assertEquals(request, found.request.destination to found.amountSats, where)
        assertFalse(ready, "$where: what was signed is gone")
        assertNull(line, "$where: no other line")
        assertNull(guard, where)
        assertNull(file.text, "$where: the user was told, so nothing is remembered")
        assertFalse(posts(), "$where: one more tap")
        assertEquals(before, posted, "$where: one more tap posts nothing")

        fills(OTHER_PAYEE, 44_000L)
        assertTrue(signs(third) && posts(), "$where: the payment after that")
        assertEquals(before + third.txid, posted, where)
        assertEquals(questions + 1, asked.size, "$where: nothing is left to ask about")
    }

    @Test
    fun aClearedPaymentInABlockStopsTheNextOneToo() = everyNext { where, _ ->
        val before = posted
        knows = { TxSeen.IN_BLOCK }
        assertFalse(posts(), where)
        assertEquals(before, posted, where)
        assertEquals(nothing to FIRST_TX.txid, typed() to form.found?.txid, where)
        assertNull(file.text, where)
    }

    @Test
    fun aClearedPaymentThatStillNoNodeKnowsLetsTheNextOneGoAndIsAskedAboutAgainForTheOneAfter() = everyNext { where, request ->
        val before = posted
        val questions = asked.size
        val memory = assertNotNull(file.text, where)
        knows = { TxSeen.NOT_KNOWN }
        assertTrue(posts(), "$where: the post")
        assertEquals(before + SECOND_TX.txid, posted, where)
        assertEquals(listOf(FIRST_TX.txid), asked.drop(questions), where)
        assertEquals(listOf(SECOND_TX.txid, request.second), slip().take(2), "$where: the slip")
        assertEquals(memory, file.text, "$where: the first payment is remembered still, and the second left no guard")

        opensSend()
        fills(OTHER_PAYEE, 44_000L)
        assertTrue(signs(third), where)
        knows = { TxSeen.UNCONFIRMED }
        assertFalse(posts(), "$where: the third stops, because the first is out by now")
        assertEquals(before + SECOND_TX.txid, posted, where)
        assertEquals(FIRST_TX.txid, form.found?.txid, where)
        assertNull(file.text, where)
    }

    // A device's signature costs a Bluetooth round, and each key of a several-key wallet its own, so none is asked for again.
    @Test
    fun whileNoNodeCanSayTheNextPaymentWaitsWithItsSignatures() = everyNext { where, request ->
        val before = posted
        val memory = file.text
        val form = typed()
        knows = silent
        repeat(2) {
            assertFalse(posts(), "$where: try ${it + 1}")
            assertEquals(before, posted, where)
            assertEquals(EARLIER_NOT_ASKED, line, where)
            assertEquals(memory, file.text, "$where: the memory stays")
            assertEquals(form, typed(), "$where: what is typed stays")
            assertNull(guard, where)
            if (this is PayingPhoneWallet) assertTrue(signs(SECOND_TX), "$where: the key on the phone signs again") else assertTrue(ready, "$where: the signatures stay")
        }
        knows = { TxSeen.NOT_KNOWN }
        assertTrue(posts(), "$where: once a node can say, with nothing signed again")
        assertEquals(before + SECOND_TX.txid, posted, where)
        assertEquals(SECOND_TX.txid to request.second, slip().let { it[0] to it[1] }, where)
    }

    /** A cancelled chain is settled by a block alone, because until then the payment it cancels may still confirm. */
    @Test
    fun aClearedCancelThatANodeKnowsHoldsTheNextPaymentUntilABlockTakesOneOfTheChain() {
        for (kind in everyPayer()) for ((known, cancelled) in listOf(FIRST_TX to false, CANCEL_TX to true)) {
            kind.file.text = unseenLine(kind.guardKey, 1_000L, FIRST_TX.txid, CANCEL_TX.txid, cancel = true)
            val memory = kind.file.text
            val wallet = kind.nextRun().apply { opensSend() }
            val where = "$wallet, ${if (cancelled) "the cancel" else "the payment"} is known"
            wallet.fills()
            assertTrue(wallet.signs(SECOND_TX), where)
            wallet.knows = { if (it == known.txid) TxSeen.UNCONFIRMED else TxSeen.NOT_KNOWN }
            assertFalse(wallet.posts(), where)
            assertEquals(EARLIER_WAITS, wallet.line, where)
            assertEquals(emptyList(), wallet.posted, where)
            assertEquals(memory, wallet.file.text, where)
            assertEquals(listOf<Any>(FIRST_PAYEE, "0.001", PAID_SATS, false), wallet.typed(), where)
            if (wallet is PayingPhoneWallet) assertTrue(wallet.signs(SECOND_TX), where) else assertTrue(wallet.ready, "$where: the signatures stay")
            wallet.knows = { if (it == known.txid) TxSeen.IN_BLOCK else TxSeen.NOT_KNOWN }
            assertFalse(wallet.posts(), where)
            assertEquals(emptyList(), wallet.posted, "$where: the user reads it first")
            assertEquals(known.txid to cancelled, wallet.form.found?.let { it.txid to it.cancelled }, where)
            assertNull(wallet.file.text, where)
        }
    }

    @Test
    fun ofSeveralClearedPaymentsTheOneThatIsOutStopsTheNextAndAMissingAnswerHoldsIt() {
        val fourth = relocked(7).first
        for (kind in everyPayer().indices) for (out in listOf(FIRST_TX.txid, fourth)) {
            val lines = everyPayer()[kind].let { unseenLine(it.guardKey, 1_000L, FIRST_TX.txid) to unseenLine(it.guardKey, 1_000L, fourth) }
            fun run() = everyPayer()[kind].apply { file.text = lines.first + lines.second }.nextRun().apply {
                opensSend()
                fills()
                assertTrue(signs(SECOND_TX), "$this: $line")
            }
            val wallet = run()
            wallet.knows = { if (it == out) TxSeen.UNCONFIRMED else error("no connection") }
            assertFalse(wallet.posts(), "$wallet")
            assertEquals(out, wallet.form.found?.txid, "$wallet")
            assertEquals(if (out == fourth) lines.first else lines.second, wallet.file.text, "$wallet: the other is remembered still")

            val held = run()
            held.knows = { if (it == out) error("no connection") else TxSeen.NOT_KNOWN }
            assertFalse(held.posts(), "$held")
            assertEquals(EARLIER_NOT_ASKED, held.line, "$held")
            assertEquals(lines.first + lines.second, held.file.text, "$held")
            assertEquals(emptyList(), wallet.posted + held.posted)
        }
    }

    @Test
    fun aWalletThatNeverClearedAPaymentAsksNobodyBeforeAPost() {
        for (wallet in everyPayer()) {
            wallet.knows = { error("a node was asked about $it") }
            wallet.fills()
            assertTrue(wallet.signs() && wallet.posts(), "$wallet: a first payment")
            wallet.opensSend()
            wallet.paysUnknown(SECOND_TX)
            assertEquals(Repost.Out, wallet.reposts(), "$wallet: a repost asks nobody either")
            wallet.opensSend()
            wallet.fills()
            wallet.answer = POST_REFUSED
            assertTrue(wallet.signs(third), "$wallet")
            assertFalse(wallet.posts(), "$wallet: refused")
            wallet.answer = POST_OUT
            assertTrue(wallet.signs(third) && wallet.posts(), "$wallet: and paid again")
            assertEquals(emptyList(), wallet.asked, "$wallet")
            assertNull(wallet.file.text, "$wallet")
        }
    }

    @Test
    fun anotherWalletsClearedPaymentHoldsUpNobody() {
        for (wallet in everyPayer()) {
            val other = unseenLine("0badc0de", 1_000L, FIRST_TX.txid)
            wallet.file.text = other
            wallet.fills()
            assertTrue(wallet.signs(SECOND_TX) && wallet.posts(), "$wallet")
            assertEquals(emptyList(), wallet.asked, "$wallet")
            assertEquals(other, wallet.file.text, "$wallet")
        }
    }

    @Test
    fun aPaymentClearedMoreThanFourteenDaysAgoIsAskedAboutNoMore() {
        for ((age, counts) in listOf(14 * 24 * 3600L to true, 14 * 24 * 3600L + 1 to false)) for (wallet in everyPayer()) {
            wallet.paysUnknown().clears()
            val questions = wallet.asked.size
            wallet.knows = { TxSeen.UNCONFIRMED }
            assertTrue(wallet.signs(SECOND_TX), "$wallet")
            wallet.clock += age
            assertEquals(!counts, wallet.posts(), "$wallet, $age s after the clear")
            assertEquals(if (counts) 1 else 0, wallet.asked.size - questions, "$wallet, $age s after the clear")
        }
    }

    /** A node's refusal of the second payment says nothing about the first. */
    @Test
    fun aRefusedPaymentLeavesTheClearedOneRemembered() {
        for (wallet in everyPayer()) {
            wallet.paysUnknown().clears()
            val memory = wallet.file.text
            assertTrue(wallet.signs(SECOND_TX), "$wallet")
            wallet.answer = POST_REFUSED
            assertFalse(wallet.posts(), "$wallet")
            assertEquals(memory, wallet.file.text, "$wallet")
            wallet.answer = POST_OUT
            wallet.knows = { TxSeen.UNCONFIRMED }
            assertTrue(wallet.signs(third), "$wallet")
            assertFalse(wallet.posts(), "$wallet")
            assertEquals(FIRST_TX.txid, wallet.form.found?.txid, "$wallet")
            assertEquals(listOf(FIRST_TX.txid, SECOND_TX.txid), wallet.posted, "$wallet")
        }
    }
}

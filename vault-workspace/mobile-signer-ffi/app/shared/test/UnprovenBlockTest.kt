package com.mebit.app.data

import com.mebit.ffi.signer.HotSendResult
import com.mebit.ffi.signer.HotTx
import com.mebit.ffi.signer.TxSeen
import com.mebit.ffi.signer.WalletKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Issue #185. A node can name a block that a reorg took, and the look that would show it can fail, so the wallet's history says of each row
 * whether its block is proven. Until a block of a payment or of its cancel is, the other one may still confirm, so the guard of a chain with a
 * cancel stays and no new payment goes. Every other guard goes once a history lists its payment. The key's older guard is in
 * [OlderGuardLookupTest].
 */
class UnprovenBlockTest {
    private val safe7 = PUBLIC_JADE_WALLET.copy(kind = WalletKind.TREZOR_SAFE7)

    /** The guard file's line of a payment and the cancel that replaced it. */
    private fun cancelLine(guardKey: String) = "$guardKey ${CANCEL_TX.txid} 1000 ${CANCEL_TX.hex} ${FIRST_TX.txid} cancel\n"

    /** A phone wallet, a Jade's, a Safe 7's and one of several keys, each in the next run of the app over [left], what the last one left in its guard file. */
    private fun afterARunThatLeft(left: (guardKey: String) -> String): List<PayingWallet> = (everyPayer() + PayingDeviceWallet(wallet = safe7)).map {
        it.file.text = left(it.guardKey)
        it.opened()
    }

    private fun PayingWallet.opened(): PayingWallet = nextRun().also {
        it.listed = listed
        it.opensSend()
    }

    /** The phone and the page keep the guard of [txid], and nothing new leaves the phone. */
    private fun PayingWallet.stops(where: String, txid: String = CANCEL_TX.txid) {
        opensSend()
        assertEquals(txid, (file.guardOf(guardKey) as? UnconfirmedSend)?.txid, "$this, $where: the phone")
        assertEquals(txid, (guard as? UnconfirmedSend)?.txid, "$this, $where: the page")
        val before = posted
        fills(OTHER_PAYEE)
        assertFalse(signs(SECOND_TX) && posts(), "$this, $where: a new payment")
        assertEquals(before, posted, "$this, $where: nothing reached a node")
        assertNull(payments.outTxid(file.guardOf(guardKey) as UnconfirmedSend), "$this, $where: nothing is said to be out")
        opensSend()
    }

    /** No guard is left, one new payment goes, and the same history read again takes nothing off the form of the one after it. */
    private fun PayingWallet.isFree(where: String) {
        opensSend()
        assertNull(guard, "$this, $where: the page")
        assertEquals(emptyList(), file.guardLines(), "$this, $where: the phone")
        val before = posted
        fills(OTHER_PAYEE)
        assertTrue(signs(SECOND_TX) && posts(), "$this, $where: a new payment, $line")
        assertEquals(before + SECOND_TX.txid, posted, "$this, $where: it went once")
        opensSend()
        fills()
        val typed = typed()
        reads()
        assertEquals(typed, typed(), "$this, $where: the next form")
        assertNull(form.found, "$this, $where: the next form")
    }

    @Test
    fun aBlockThatNobodyProvedSettlesNoCancelAndTheReadThatProvesItSettlesItOnce() {
        for (out in listOf(CANCEL_TX, FIRST_TX)) for (confirmations in listOf(1u, 5u, 6u)) for (first in afterARunThatLeft(::cancelLine)) {
            val where = "${if (out === CANCEL_TX) "the cancel" else "the payment"} in $confirmations blocks"
            first.listed = listing(out, confirmations, proven = false)
            repeat(2) {
                first.reads()
                first.stops(where)
            }
            assertEquals(cancelLine(first.guardKey), first.file.text, "$first, $where: the file")
            val wallet = first.opened()
            wallet.stops("$where, after a restart")
            wallet.reads()
            wallet.stops("$where, after a restart and a read")

            wallet.listed = listing(out, confirmations, proven = true)
            wallet.reads()
            assertEquals(out.txid, wallet.payments.foundUntold(CANCEL_TX.txid), "$wallet, $where: the transaction that is out")
            wallet.isFree("$where, proven")
            assertNull(wallet.opened().guard, "$wallet, $where: a restart brings nothing back")
        }
    }

    // The node named a block that was gone. Its next answers say so, and then the block that took the transaction for good.
    @Test
    fun aLostBlockLeavesTheGuardUntilALaterOneIsProven() {
        for (out in listOf(CANCEL_TX, FIRST_TX)) for (later in listOf(CANCEL_TX, FIRST_TX)) for (wallet in afterARunThatLeft(::cancelLine)) {
            val where = "${out.txid.take(4)} then ${later.txid.take(4)}"
            for ((step, listed) in listOf(
                "in a block nobody proved" to listing(out, 2u, proven = false),
                "back in the mempool" to listing(out),
                "nowhere" to emptyList(),
                "in the next block, not proven yet" to listing(later, 1u, proven = false),
            )) {
                wallet.listed = listed
                wallet.reads()
                wallet.stops("$where, $step")
            }
            wallet.listed = listing(later, 1u, proven = true)
            wallet.reads()
            assertEquals(later.txid, wallet.payments.foundUntold(CANCEL_TX.txid), "$wallet, $where")
            wallet.isFree(where)
        }
    }

    // The payment is still listed in the block that a reorg took, deeper than the one that holds its cancel, or the other way round.
    @Test
    fun ofTheTwoTransactionsOnlyTheOneInAProvenBlockIsSaidToBeOut() {
        for ((lost, out) in listOf(FIRST_TX to CANCEL_TX, CANCEL_TX to FIRST_TX)) for (wallet in afterARunThatLeft(::cancelLine)) {
            wallet.listed = listing(lost, 5u, proven = false) + listing(out, 1u, proven = true)
            wallet.reads()
            assertEquals(out.txid, wallet.payments.foundUntold(CANCEL_TX.txid), "$wallet, ${out.txid.take(4)} is in the proven block")
            wallet.isFree("${out.txid.take(4)} is in the proven block")
        }
    }

    /** A phone wallet's payment and its cancel, both of this run, and the Jade's wallet of the same key that shares their guard. */
    private fun cancelledHere(answer: (String) -> HotSendResult): List<PayingWallet> = twoOfOneKey().also { (phone) ->
        (phone as PayingPhoneWallet).paysUnknown()
        phone.answer = answer
        assertTrue(phone.chain.prepareReplacementNow(Replacement.Cancel, 20))
        assertEquals(if (answer === POST_OUT) Repost.Out else Repost.Unknown, phone.chain.postReplacementNow())
        phone.answer = POST_OUT
    }

    @Test
    fun theFormThatAskedForTheCancelledPaymentKeepsItUntilABlockIsProvenWhicheverWalletOfTheKeyReads() {
        for (answer in listOf(POST_OUT, POST_UNKNOWN)) for (out in listOf(CANCEL_TX, FIRST_TX)) for (reader in 0..1) {
            val two = cancelledHere(answer)
            val phone = two[0]
            val where = "wallet $reader reads ${out.txid.take(4)}, the cancel answered ${if (answer === POST_OUT) "out" else "unknown"}"
            val typed = phone.typed()
            for (listed in listOf(listing(out), listing(out, 3u, proven = false), listing(out))) {
                two[reader].listed = listed
                two[reader].reads()
                assertEquals(typed, phone.typed(), "$where: the form")
                assertNull(phone.form.found, "$where: the form")
                assertNull(phone.sent, "$where: no slip")
                for (wallet in two) assertNotNull(wallet.guard ?: wallet.file.guardOf(wallet.guardKey), "$where, $wallet")
            }
            two[reader].listed = listing(out, 1u, proven = true)
            two[reader].reads()
            assertEquals(out.txid to (out === CANCEL_TX), phone.form.found?.run { txid to cancelled }, "$where: what the form lost")
            assertEquals(if (out === FIRST_TX) FIRST_TX.txid else null, phone.sent?.txid, "$where: only the payment has a slip")
            for (wallet in two) wallet.reads()
            two[1 - reader].isFree(where)
        }
    }

    // No guard stands any more. What the phone remembers of the chain must not be told as out before its block is proven, and stops the next payment.
    @Test
    fun aClearedChainIsNotFoundInABlockThatNobodyProved() {
        for (out in listOf(CANCEL_TX, FIRST_TX)) for (reader in 0..1) {
            val two = cancelledHere(POST_UNKNOWN)
            val phone = two[0]
            val where = "wallet $reader reads ${out.txid.take(4)}"
            val chain = assertNotNull(phone.guard as? UnconfirmedSend)
            assertEquals(ClearAnswer.Cleared, phone.clearGuard(), where)
            val remembered = unseenLine(phone.guardKey, phone.clock, FIRST_TX.txid, CANCEL_TX.txid, cancel = true)
            assertEquals(remembered, phone.file.text, where)
            val typed = phone.typed()

            two[reader].listed = listing(out, 3u, proven = false)
            two[reader].reads()
            assertFalse(phone.payments.isFound(chain), where)
            assertNull(phone.payments.outTxid(chain), where)
            assertEquals(emptyMap(), phone.payments.untold, where)
            assertEquals(typed, phone.typed(), "$where: the form")
            assertNull(phone.form.found, where)
            assertEquals(remembered, phone.file.text, "$where: the phone still remembers it")

            // The nodes look at the block too, and theirs fails as well, so they know the transaction and cannot call it final.
            val before = phone.posted
            two.forEach { it.knows = { txid -> if (txid == out.txid) TxSeen.UNCONFIRMED else TxSeen.NOT_KNOWN } }
            assertTrue(phone.signs(SECOND_TX), where)
            assertFalse(phone.posts(), "$where: a new payment waits for the block")
            assertEquals(EARLIER_WAITS, phone.line, where)
            assertEquals(before, phone.posted, where)

            two[reader].listed = listing(out, 3u, proven = true)
            two[reader].reads()
            assertTrue(phone.payments.isFound(chain), "$where, proven")
            assertEquals(out.txid to (out === CANCEL_TX), phone.form.found?.run { txid to cancelled }, "$where, proven")
            assertFalse(phone.posts(), "$where, proven: the payment signed before that does not go")
            assertEquals(before, phone.posted, "$where, proven")
        }
    }

    // A payment that no cancel replaced is out once a node lists it, whatever its block is worth.
    @Test
    fun aPaymentWithNoCancelSettlesOnceItIsListedWhateverIsKnownOfItsBlock() {
        val rows = { tx: SignedTx -> listOf(listing(tx), listing(tx, 1u, proven = false), listing(tx, 5u, proven = false), listing(tx, 1u, proven = true), listing(tx, 6u, proven = true)) }
        for (row in rows(FIRST_TX)) {
            val where = "${row.single().confirmations} blocks, proven ${row.single().blockProven}"
            for (wallet in everyPayer() + PayingDeviceWallet(wallet = safe7)) {
                wallet.paysUnknown()
                val later = wallet.nextRun().apply { opensSend() }
                for (each in listOf(wallet, later)) {
                    each.listed = row
                    each.reads()
                }
                assertEquals(FIRST_TX.txid, wallet.form.found?.txid, "$wallet, $where: the form")
                assertEquals(FIRST_TX.txid, wallet.sent?.txid, "$wallet, $where: the slip")
                wallet.isFree(where)
                later.isFree("$where, after a restart")
            }
        }
        for (tx in listOf(FIRST_TX, BUMP_TX)) for (row in rows(tx)) {
            val phone = PayingPhoneWallet().apply { paysUnknown() }
            phone.answer = POST_UNKNOWN
            assertTrue(phone.chain.prepareReplacementNow(Replacement.FeeBump, 20))
            assertEquals(Repost.Unknown, phone.chain.postReplacementNow())
            phone.answer = POST_OUT
            phone.listed = row
            phone.reads()
            assertEquals(tx.txid, phone.form.found?.txid, "a new fee, $row")
            phone.isFree("a new fee, $row")
        }
    }

    // Each shape of line that an earlier build wrote. None says a word of blocks, and none is taken for damage.
    @Test
    fun everyLineAnEarlierBuildLeftStillReadsAndOnlyTheOneWithACancelWaitsForAProof() {
        val shapes = listOf<Pair<String, (String) -> String>>(
            "a txid and a time" to { "$it ${FIRST_TX.txid} 1000\n" },
            "the signed bytes too" to { "$it ${FIRST_TX.txid} 1000 ${FIRST_TX.hex}\n" },
            "a new fee" to { "$it ${BUMP_TX.txid} 1000 ${BUMP_TX.hex} ${FIRST_TX.txid}\n" },
            "a cancel" to ::cancelLine,
        )
        for ((shape, line) in shapes) for (wallet in afterARunThatLeft(line)) {
            val guard = assertNotNull(wallet.guard as? UnconfirmedSend, "$wallet, $shape")
            wallet.listed = emptyList()
            wallet.reads()
            wallet.stops(shape, guard.txid)
            wallet.listed = listing(FIRST_TX, 2u, proven = false)
            wallet.reads()
            if (guard.holdsCancel) {
                wallet.stops("$shape, not proven", guard.txid)
                wallet.listed = listing(FIRST_TX, 2u, proven = true)
                wallet.reads()
            }
            assertEquals(shape == "a cancel", guard.holdsCancel, shape)
            wallet.isFree(shape)
        }
    }

    // A row that says nothing of its block is in one that nobody proved, however deep.
    @Test
    fun aRowThatSaysNothingOfItsBlockIsNotProven() {
        assertFalse(HotTx(CANCEL_TX.txid, 0L, 100u, 1_790_000_000uL).blockProven)
    }
}

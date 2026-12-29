package com.mebit.app.data

import com.mebit.ffi.signer.HotSendResult
import com.mebit.ffi.signer.TxSeen
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What a wallet keeps of the last payment that went out ([HomeSource.lastSent]), from which every slip draws its figures, its rate and its time. */
class LastSentTest {
    /** The payment [tx] as the wallets of [PayingWallet] sign it at the normal rate. [feeSats] is the fake core's for its kind of wallet. */
    private fun out(tx: SignedTx, feeSats: Long = 1_128, payee: String = FIRST_PAYEE, sats: Long = PAID_SATS, at: Long, rateSatVb: Long? = 8) =
        PostedPayment(tx.txid, SendRequest(payee, sats, 8, sendAll = false), sats, feeSats, rateSatVb = rateSatVb, sinceSeconds = at)

    private val PayingWallet.feeSats get() = if (this is PayingVault) 1_608L else 1_128L

    /** The answer of a node that takes 90 seconds by the phone's clock. */
    private fun PayingWallet.after90Seconds(answer: (String) -> HotSendResult): (String) -> HotSendResult = { txid ->
        clock += 90
        answer(txid)
    }

    @Test
    fun aPaymentKeepsWhatWasSignedAndWhenItsPostBeganWhoeverSaysThatItIsOut() {
        for (found in listOf(false, true)) for (wallet in everyPayer()) {
            val where = "$wallet, found by a read: $found"
            wallet.clock = PRESSED
            wallet.answer = wallet.after90Seconds(if (found) POST_UNKNOWN else POST_OUT)
            wallet.fills()
            assertTrue(wallet.signs(), where)
            assertNull(wallet.sent, "$where: signed is not out")
            assertEquals(!found, wallet.posts(), where)
            assertEquals(PRESSED + 90, wallet.clock, where)
            val payment = out(FIRST_TX, wallet.feeSats, at = PRESSED)
            assertEquals(if (found) null else payment, wallet.handed, "$where: what the post answers")
            assertEquals(wallet.handed, wallet.sent, where)
            wallet.clock += 3_600
            wallet.listed = listing(FIRST_TX)
            repeat(2) { wallet.reads() }
            assertEquals(payment, wallet.sent, "$where: the read")
        }
    }

    // The post of the same bytes answers out. The page keeps its own line for that, so only what a post or a find recorded counts.
    @Test
    fun aRetryNeverMovesTheTimeOfItsPayment() {
        for (answer in listOf(POST_OUT, POST_UNKNOWN)) for (wallet in everyPayer()) {
            val where = "$wallet, the retry answered ${if (answer === POST_OUT) "out" else "unknown"}"
            wallet.clock = PRESSED
            wallet.paysUnknown()
            wallet.clock += 600
            wallet.answer = answer
            assertEquals(if (answer === POST_OUT) Repost.Out else Repost.Unknown, wallet.reposts(), where)
            if (answer === POST_OUT && wallet !is PayingVault) assertNull(wallet.sent, where)
            wallet.clock += 600
            wallet.listed = listing(FIRST_TX)
            wallet.reads()
            assertTrue(wallet.sent == null || wallet.sent?.sinceSeconds == PRESSED, "$where: ${wallet.sent}")
            if (answer === POST_UNKNOWN) assertEquals(out(FIRST_TX, wallet.feeSats, at = PRESSED), wallet.sent, where)
        }
    }

    // Only a several-key wallet's page posts the same payment again as its own post. The read finds it as the second one waits.
    @Test
    fun aSeveralKeyPaymentPostedAgainKeepsItsFirstTimeWhateverSaysThatItIsOut() {
        for (answer in listOf(POST_OUT, POST_UNKNOWN, POST_REFUSED)) for (found in listOf(true, false)) {
            if (!found && answer !== POST_OUT) continue
            val wallet = PayingVault()
            wallet.clock = PRESSED
            wallet.paysUnknown()
            wallet.clock += 600
            wallet.answer = { txid ->
                wallet.clock += 90
                if (found) {
                    wallet.listed = listing(FIRST_TX)
                    wallet.reads()
                }
                answer(txid)
            }
            assertTrue(wallet.posts(), "found $found")
            assertEquals(out(FIRST_TX, wallet.feeSats, at = PRESSED), wallet.sent, "found $found")
            assertEquals(listOf(FIRST_TX.txid, FIRST_TX.txid), wallet.posted, "the same bytes")
        }
    }

    @Test
    fun aSecondPaymentLeavesNothingOfTheFirstOne() {
        for (found in listOf(false, true)) for (wallet in oneKeyPayers()) {
            val where = "$wallet, the second found by a read: $found"
            wallet.clock = PRESSED
            wallet.fills(OTHER_PAYEE, 50_000L)
            wallet.form.chooseTier(FeeTier.Fast)
            assertTrue(wallet.signs(SECOND_TX) && wallet.posts(), where)
            val first = PostedPayment(SECOND_TX.txid, SendRequest(OTHER_PAYEE, 50_000L, 15, sendAll = false), 50_000L, 2_115, sinceSeconds = PRESSED)
            assertEquals(first, wallet.sent, where)

            wallet.opensSend()
            assertEquals(first, wallet.sent, "$where: a new form")
            wallet.clock += 600
            wallet.fills()
            assertTrue(wallet.signs(), where)
            if (found) wallet.answer = POST_UNKNOWN
            assertEquals(!found, wallet.posts(), where)
            if (found) {
                assertEquals(first, wallet.sent, "$where: nobody knows of the second")
                wallet.listed = listing(FIRST_TX)
                wallet.reads()
            }
            assertEquals(out(FIRST_TX, at = PRESSED + 600), wallet.sent, where)
        }
    }

    // A send all leaves the core to work out the amount, so the form's own figure is only an estimate.
    @Test
    fun aSendAllKeepsTheAmountThatWasSigned() {
        for (found in listOf(false, true)) for (wallet in everyPayer()) {
            val where = "$wallet, found by a read: $found"
            wallet.clock = PRESSED
            wallet.form.destination = FIRST_PAYEE
            wallet.form.setSendAll(995_000L)
            assertTrue(wallet.signs(), where)
            if (found) wallet.answer = POST_UNKNOWN
            assertEquals(!found, wallet.posts(), where)
            wallet.listed = listing(FIRST_TX)
            wallet.reads()
            val sent = assertNotNull(wallet.sent, where)
            assertEquals(listOf<Any?>(FIRST_TX.txid, ALL_SATS, wallet.feeSats, FIRST_PAYEE, 8L, PRESSED), wallet.slip(), where)
            assertTrue(sent.request.sendAll, where)
        }
    }

    // A read can end between a post and its answer. The slip that the post opens may not show the older payment that the read found.
    @Test
    fun aPostAnswersItsOwnPaymentThoughAReadFindsAnOlderOneMeanwhile() {
        for (inThePost in listOf(true, false)) for (answer in listOf(POST_OUT, POST_UNKNOWN)) for (wallet in oneKeyPayers()) {
            if (!inThePost && answer === POST_UNKNOWN) continue
            val where = "$wallet, found ${if (inThePost) "in the post" else "after it"}"
            wallet.clock = PRESSED - 600
            wallet.paysUnknown()
            assertEquals(ClearAnswer.Cleared, wallet.clearGuard(), where)
            wallet.clock = PRESSED
            val finds = {
                wallet.listed = listing(FIRST_TX) + if (answer === POST_UNKNOWN) listing(SECOND_TX) else emptyList()
                wallet.reads()
            }
            wallet.answer = { txid ->
                if (inThePost) finds() else wallet.onCoins = finds
                answer(txid)
            }
            wallet.fills()
            assertTrue(wallet.signs(SECOND_TX) && wallet.posts(), where)
            assertEquals(out(SECOND_TX, at = PRESSED), wallet.handed, where)
            assertEquals(listOf(FIRST_TX.txid, SECOND_TX.txid), wallet.posted, where)
        }
    }

    @Test
    fun aFoundPaymentThatNoFormLostAndOneOfAnEarlierRunAreNotTheLastOneOut() {
        for (wallet in oneKeyPayers()) {
            wallet.paysUnknown()
            wallet.form.destination = OTHER_PAYEE
            wallet.listed = listing(FIRST_TX)
            wallet.reads()
            assertNull(wallet.guard, "$wallet")
            assertNull(wallet.sent, "$wallet: the user has typed another one")
        }
        for (before in oneKeyPayers()) {
            before.paysUnknown()
            val wallet = before.nextRun()
            wallet.listed = listing(FIRST_TX)
            wallet.reads()
            assertNull(wallet.guard, "$wallet after a restart")
            assertNull(wallet.sent, "$wallet after a restart: nobody knows what it paid")
        }
    }

    // The page then says that the new payment did not go, so nothing may open the first one's slip in its place.
    @Test
    fun aPaymentThatTheQuestionBeforeANewPostFoundIsNotTheLastOneOut() {
        for (again in listOf(SECOND_TX, FIRST_TX)) for (wallet in oneKeyPayers()) {
            val where = "$wallet, signed again as ${again.txid.take(6)}"
            wallet.paysUnknown()
            assertEquals(ClearAnswer.Cleared, wallet.clearGuard(), where)
            wallet.fills()
            assertTrue(wallet.signs(again), where)
            wallet.knows = { TxSeen.UNCONFIRMED }
            assertFalse(wallet.posts(), where)
            assertEquals(FIRST_TX.txid, wallet.form.found?.txid, where)
            assertNull(wallet.sent, where)
            wallet.listed = listing(FIRST_TX)
            wallet.reads()
            assertNull(wallet.sent, "$where: and a read lists it")
        }
    }

    // The nodes know nothing of the cleared payment, and then a read finds it before the claim. Only the form that asks for it again loses it to that read.
    @Test
    fun theSamePaymentAgainStopsForTheOneAReadFindsRightAfterTheQuestionWhichIsThenTheLastOneOut() {
        for (again in listOf(SECOND_TX, FIRST_TX)) for (wallet in everyPayer()) {
            val where = "$wallet, signed again as ${again.txid.take(6)}"
            wallet.clearedAtPressed()
            wallet.fills()
            assertTrue(wallet.signs(again), where)
            wallet.afterTheQuestion { wallet.readEnds(FIRST_TX) }
            assertFalse(wallet.posts(), where)
            val first = out(FIRST_TX, wallet.feeSats, at = PRESSED)
            assertNull(wallet.handed, where)
            assertEquals(FIRST_TX.txid to false, wallet.form.found?.run { txid to earlier }, where)
            // A several-key wallet has its slip from what it signed, so only for those very bytes.
            val last = first.takeUnless { wallet is PayingVault && again === SECOND_TX }
            assertEquals(last, wallet.sent, where)
            wallet.listed = listing(FIRST_TX)
            wallet.reads()
            assertEquals(last, wallet.sent, "$where: a read lists it again")
            assertEquals(listOf(FIRST_TX.txid) to null, wallet.posted to wallet.guard, where)
            wallet.paysAnother("$where, the next payment")
        }
    }

    @Test
    fun anotherPaymentThatAFoundOneStopsIsNotTheLastOneOutAndNeitherIsTheFoundOne() {
        for ((payee, sats) in listOf(OTHER_PAYEE to PAID_SATS, FIRST_PAYEE to PAID_SATS + 1)) for (wallet in everyPayer()) {
            val where = "$wallet, $sats to $payee"
            wallet.clock = PRESSED - 86_400
            wallet.paysAnother("$where, the day before")
            val before = wallet.sent
            wallet.opensSend()
            wallet.clearedAtPressed()
            // A new way into a several-key send shows nothing of the last one.
            val last = before.takeUnless { wallet is PayingVault }
            wallet.fills(payee, sats)
            assertTrue(wallet.signs(SECOND_TX), where)
            wallet.afterTheQuestion { wallet.readEnds(FIRST_TX) }
            assertFalse(wallet.posts(), where)
            assertEquals(FIRST_TX.txid to true, wallet.form.found?.run { txid to earlier }, where)
            assertEquals(null to last, wallet.handed to wallet.sent, where)
            wallet.listed = listing(FIRST_TX)
            wallet.reads()
            assertEquals(last, wallet.sent, "$where: a read lists the first one")

            val posted = wallet.posted
            wallet.clock += 60
            wallet.fills(payee, sats)
            assertTrue(wallet.signs(SECOND_TX) && wallet.posts(), "$where: the next try")
            assertEquals(posted + SECOND_TX.txid, wallet.posted, where)
            assertEquals(out(SECOND_TX, wallet.feeSats, payee, sats, wallet.clock), wallet.sent, "$where: its own figures")
        }
    }

    // The payment that waits goes on waiting, so nothing is out here but the cleared one, which its page only names.
    @Test
    fun aRepostOrAFeeBumpHeldBackLeavesTheLastOneOutUntilItsOwnPaymentIsFound() {
        for (bump in listOf(false, true)) for (wallet in everyPayer()) {
            if (bump && wallet !is PayingPhoneWallet) continue
            val where = "$wallet, ${if (bump) "a fee bump" else "a repost"}"
            wallet.clearedAtPressed()
            wallet.paysUnknown(SECOND_TX, OTHER_PAYEE)
            val second = out(SECOND_TX, wallet.feeSats, OTHER_PAYEE, at = wallet.clock)
            if (bump) assertTrue((wallet as PayingPhoneWallet).chain.prepareReplacementNow(Replacement.FeeBump, 20), where)
            wallet.clock += 60
            wallet.afterTheQuestion { wallet.readEnds(FIRST_TX) }
            val end = if (bump) (wallet as PayingPhoneWallet).chain.postReplacementNow() else wallet.reposts()
            assertEquals<Repost>(Repost.Stopped(CLEARED_IS_OUT, FIRST_TX.txid), end, where)
            assertNull(wallet.sent, where)
            assertEquals(listOf(FIRST_TX.txid, SECOND_TX.txid), wallet.posted, where)

            wallet.listed = listing(SECOND_TX) + listing(FIRST_TX)
            wallet.reads()
            assertEquals(second, wallet.sent, "$where: a read finds the second one too")
            assertNull(wallet.guard, where)

            // The page named the first one under a payment that waited, so the next one is told of it, once.
            wallet.opensSend()
            wallet.fills(OTHER_PAYEE, 55_000L)
            assertTrue(wallet.signs(CANCEL_TX), where)
            assertFalse(wallet.posts(), "$where: the next payment")
            assertEquals(FIRST_TX.txid to true, wallet.form.found?.run { txid to earlier }, where)
            assertEquals(second.takeUnless { wallet is PayingVault }, wallet.sent, where)
            wallet.paysAnother("$where, the one after it")
        }
    }

    /** [FIRST_TX] posted at [PRESSED] with no answer, and cleared ten minutes later while no node knew it. */
    private fun PayingWallet.clearedAtPressed() {
        clock = PRESSED
        paysUnknown()
        clock += 600
        assertEquals(ClearAnswer.Cleared, clearGuard(), "$this")
    }

    /** A new payment, unlike every other of the test, goes with the first tap and is the last one out. */
    private fun PayingWallet.paysAnother(where: String) {
        opensSend()
        fills(OTHER_PAYEE, 44_000L)
        val tx = relocked(0x30).let { (txid, hex) -> SignedTx(txid, hex) }
        assertTrue(signs(tx) && posts(), "$where: $line, ${form.found}")
        assertEquals(out(tx, feeSats, OTHER_PAYEE, 44_000L, clock), sent, where)
        assertEquals(sent, handed, where)
    }

    @Test
    fun aPaymentThatOneWalletOfAKeyPostedIsNotTheOtherOnesLast() {
        for (first in 0..1) for (reader in 0..1) {
            val two = twoOfOneKey()
            two[first].clock = PRESSED
            two[first].paysUnknown()
            two[reader].listed = listing(FIRST_TX)
            two[reader].reads()
            assertEquals(out(FIRST_TX, at = PRESSED), two[first].sent, "${two[first]} posted, ${two[reader]} read")
            assertNull(two[1 - first].sent, "${two[1 - first]} posted nothing")
        }
    }

    @Test
    fun aFeeBumpKeepsItsOwnFiguresAndTimeWithNoRateAndACancelIsNeverTheLastOneOut(): Unit = runBlocking {
        for (kind in Replacement.entries) for (answer in listOf(POST_OUT, POST_UNKNOWN)) for (found in listOf(null, FIRST_TX, if (kind == Replacement.FeeBump) BUMP_TX else CANCEL_TX)) {
            val wallet = PayingPhoneWallet().apply { bumpSats = 99_000L }
            val where = "$kind answered ${if (answer === POST_OUT) "out" else "unknown"}, ${found?.txid?.take(6)} found"
            wallet.clock = PRESSED
            wallet.paysUnknown()
            wallet.clock += 600
            wallet.answer = wallet.after90Seconds(answer)
            assertTrue(wallet.chain.prepareReplacement(kind, 20), where)
            assertEquals(if (answer === POST_OUT) Repost.Out else Repost.Unknown, wallet.chain.postReplacement(), where)
            val bump = out(BUMP_TX, 2_820, at = PRESSED + 600, rateSatVb = null).copy(amountSats = 99_000L)
            assertEquals(bump.takeIf { kind == Replacement.FeeBump && answer === POST_OUT }, wallet.sent, "$where: once posted")
            if (found == null) continue
            wallet.clock += 600
            wallet.listed = listing(found, confirmations = 1u, proven = true)
            wallet.reads()
            val last = when {
                // An answered bump took the payment off the form, so a read that then lists either of them tells nobody.
                kind == Replacement.FeeBump && answer === POST_OUT -> bump
                found === FIRST_TX -> out(FIRST_TX, at = PRESSED)
                found === BUMP_TX -> bump
                else -> null
            }
            assertEquals(last, wallet.sent, where)
        }
    }

    private companion object {
        /** The phone clock as the user sends. */
        const val PRESSED = 1_792_740_720L
    }
}

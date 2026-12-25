package com.mebit.app.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A read of the chain finds a payment that its post left unknown. The pay-twice guard has done its work then, and so has the form that asked
 * for the payment: whatever the screens still hold of it would pay it a second time.
 */
class PaymentFoundByReadTest {
    private val nothing = listOf<Any>("", "", 0L, false)

    /** The payment [wallet]'s form lost, with the figures that were signed at the normal rate of a form that read no tiers. */
    private fun found(wallet: PayingWallet, tx: SignedTx = FIRST_TX, payee: String = FIRST_PAYEE, sats: Long = PAID_SATS) =
        PostedPayment(tx.txid, SendRequest(payee, sats, NORMAL_RATE, sendAll = false), sats, NORMAL_RATE * wallet.form.typicalVsize)

    private fun slip(wallet: PayingWallet, tx: SignedTx = FIRST_TX, payee: String = FIRST_PAYEE, sats: Long = PAID_SATS): List<Any> =
        listOf(tx.txid, sats, NORMAL_RATE * wallet.form.typicalVsize, payee, NORMAL_RATE)

    @Test
    fun aFoundPaymentLeavesWithItsGuardAndNothingIsLeftToPayAgain() {
        for (wallet in everyPayer()) {
            wallet.paysUnknown()
            wallet.listed = listing(FIRST_TX)
            wallet.reads()
            assertNull(wallet.guard, "$wallet: the guard")
            assertNull(wallet.file.text, "$wallet: the guard file")
            assertEquals(nothing, wallet.typed(), "$wallet: the form")
            assertEquals(found(wallet), wallet.form.found, "$wallet: the payment the screens name")
            assertEquals(FIRST_PAYEE, wallet.form.shown.destination, "$wallet: the recipient a page past the form shows")
            assertNull(wallet.line, "$wallet: no word of a payment that may be out")
            assertFalse(wallet.signs(SECOND_TX), "$wallet: the form has nothing to review")
            assertFalse(wallet.ready, "$wallet: nothing signed waits")
            assertFalse(wallet.posts(), "$wallet: a tap on send")
            assertEquals(listOf(FIRST_TX.txid), wallet.posted, "$wallet: the posts")
        }
    }

    @Test
    fun aPaymentFoundWhileItsPostWaitsIsOutOnceWhateverThePostIsAnswered() {
        for ((name, answer) in listOf("unknown" to POST_UNKNOWN, "refused" to POST_REFUSED, "out" to POST_OUT)) for (wallet in everyPayer()) {
            val where = "$wallet, a post answered $name"
            wallet.fills()
            assertTrue(wallet.signs(), where)
            wallet.listed = listing(FIRST_TX)
            wallet.answer = { txid ->
                wallet.reads()
                assertNull(wallet.guard, "$where: the guard once the read ended")
                assertEquals(nothing, wallet.typed(), "$where: the form once the read ended")
                answer(txid)
            }
            assertTrue(wallet.posts(), "$where: the payment is out")
            assertEquals(slip(wallet), wallet.slip(), "$where: the slip")
            assertNull(wallet.line, where)
            assertNull(wallet.guard, where)
            assertNull(wallet.file.text, where)
            assertEquals(listOf(FIRST_TX.txid), wallet.posted, where)

            wallet.fills()
            wallet.reads()
            assertEquals(listOf<Any>(FIRST_PAYEE, "0.001", PAID_SATS, false), wallet.typed(), "$where: a new payment like the first is not the first")
            assertNull(wallet.form.found, where)
        }
    }

    @Test
    fun aReadThatDoesNotFindThePaymentKeepsItsGuardAndItsForm() {
        for ((name, history) in listOf("an empty history" to { emptyList() }, "another payment" to { listing(SECOND_TX) }, "a failed history" to { error("no answer") })) for (wallet in everyPayer()) {
            val where = "$wallet, $name"
            wallet.paysUnknown()
            val guard = assertNotNull(wallet.guard)
            val typed = wallet.typed()
            val file = wallet.file.text
            wallet.onHistory = { wallet.listed = history() }
            wallet.reads()
            assertEquals(guard, wallet.guard, where)
            assertEquals(file, wallet.file.text, where)
            assertEquals(typed, wallet.typed(), where)
            assertNull(wallet.form.found, where)
            assertFalse(wallet is PayingVault && wallet.line == null, "$where: the send goes on saying that the payment may be out")
            assertFalse(wallet !is PayingVault && wallet.signs(SECOND_TX), "$where: no second payment")
        }
    }

    @Test
    fun aPaymentTheNodeRefusedStaysInTheFormAndGoesOutOnTheNextTry() {
        for (wallet in everyPayer()) {
            wallet.fills()
            val typed = wallet.typed()
            assertTrue(wallet.signs(), "$wallet")
            wallet.answer = POST_REFUSED
            assertFalse(wallet.posts(), "$wallet: refused")
            wallet.reads()
            assertNull(wallet.guard, "$wallet: nothing is out")
            assertNull(wallet.file.text, "$wallet")
            assertEquals(typed, wallet.typed(), "$wallet: the form")
            assertNull(wallet.form.found, "$wallet")

            wallet.answer = POST_OUT
            assertTrue(wallet.signs(SECOND_TX), "$wallet: the next try is signed")
            assertTrue(wallet.posts(), "$wallet: the next try")
            assertEquals(slip(wallet, SECOND_TX), wallet.slip(), "$wallet: its slip")
            assertEquals(listOf(FIRST_TX.txid, SECOND_TX.txid), wallet.posted, "$wallet")
        }
    }

    @Test
    fun aUserWhoClearedTheGuardCanPay() {
        for (wallet in everyPayer()) {
            wallet.paysUnknown()
            assertTrue(wallet.clearGuard(), "$wallet: the clear")
            wallet.reads()
            assertNull(wallet.guard, "$wallet")
            assertTrue(wallet.signs(SECOND_TX), "$wallet: signed")
            assertTrue(wallet.posts(), "$wallet: out")
            assertEquals(slip(wallet, SECOND_TX), wallet.slip(), "$wallet")
            assertEquals(listOf(FIRST_TX.txid, SECOND_TX.txid), wallet.posted, "$wallet")
        }
    }

    // The user looked before the explorer knew the payment, cleared the guard and signed it again. The read that began before the clear knows better.
    @Test
    fun aPaymentFoundAfterItsGuardWasClearedIsNotPaidAgain() {
        for (signedAgain in listOf(false, true)) for (wallet in oneKeyPayers()) {
            val where = "$wallet, signed again $signedAgain"
            wallet.paysUnknown()
            wallet.onHistory = {
                assertTrue(wallet.clearGuard(), where)
                if (signedAgain) assertTrue(wallet.signs(SECOND_TX), where)
                wallet.listed = listing(FIRST_TX)
            }
            wallet.reads()
            assertEquals(nothing, wallet.typed(), "$where: the form")
            assertEquals(found(wallet), wallet.form.found, where)
            assertFalse(wallet.ready, "$where: the second payment is dropped")
            assertFalse(wallet.posts(), where)
            assertEquals(listOf(FIRST_TX.txid), wallet.posted, "$where: paid once")
        }
    }

    @Test
    fun aPaymentFoundAfterItsGuardWasClearedLeavesAnotherPaymentAlone() {
        for ((payee, sats) in listOf(OTHER_PAYEE to PAID_SATS, FIRST_PAYEE to PAID_SATS + 1)) for (wallet in everyPayer()) {
            val where = "$wallet, $sats sats to $payee"
            wallet.paysUnknown()
            wallet.onHistory = {
                assertTrue(wallet.clearGuard(), where)
                wallet.fills(payee, sats)
                assertTrue(wallet.signs(SECOND_TX), where)
                wallet.listed = listing(FIRST_TX)
            }
            wallet.reads()
            assertEquals(listOf<Any>(payee, sats), listOf(wallet.form.destination, wallet.form.amountSats), "$where: the form")
            assertNull(wallet.form.found, "$where: no line of the old payment")
            assertEquals(SendRequest(payee, sats, NORMAL_RATE, sendAll = false), wallet.form.shown, "$where: no figure of the old payment")
            assertTrue(wallet.ready, "$where: the signed payment waits")
            assertTrue(wallet.posts(), "$where: and goes out")
            assertEquals(slip(wallet, SECOND_TX, payee, sats), wallet.slip(), where)
        }
    }

    // The post itself is answered while a read that judged its guard still loads the history. The user is on the next payment when that read ends.
    @Test
    fun aReadThatEndsAfterThePostWasAnsweredOutLeavesTheNextFormAlone(): Unit = runBlocking {
        for (sats in listOf(0L, PAID_SATS)) for (wallet in oneKeyPayers()) {
            val where = "$wallet, the next form to the same recipient with $sats sats"
            val judged = CompletableDeferred<Unit>()
            val typed = CompletableDeferred<Unit>()
            wallet.fills()
            assertTrue(wallet.signs(), where)
            wallet.listed = listing(FIRST_TX)
            wallet.onHistory = {
                judged.complete(Unit)
                runBlocking { typed.awaitSoon() }
            }
            var read = launch { }
            wallet.answer = { txid ->
                read = launch(Dispatchers.Default) { wallet.read() }
                runBlocking { judged.awaitSoon() }
                POST_OUT(txid)
            }
            assertTrue(wallet.post(), where)
            wallet.opensSend()
            wallet.fills(sats = sats)
            typed.complete(Unit)
            read.join()
            assertEquals(listOf<Any>(FIRST_PAYEE, sats), listOf(wallet.form.destination, wallet.form.amountSats), "$where: the form")
            assertNull(wallet.form.found, where)
            assertNull(wallet.guard, where)
        }
    }

    @Test
    fun aReadThatEndsAfterARepostWentOutLeavesTheNextFormAlone() {
        for (sats in listOf(0L, PAID_SATS)) for (wallet in everyPayer()) {
            val where = "$wallet, the next form to the same recipient with $sats sats"
            wallet.paysUnknown()
            wallet.onHistory = {
                wallet.onHistory = {}
                assertEquals(Repost.Out, wallet.reposts(), where)
                wallet.opensSend()
                wallet.fills(sats = sats)
                wallet.listed = listing(FIRST_TX)
            }
            wallet.reads()
            assertEquals(listOf<Any>(FIRST_PAYEE, sats), listOf(wallet.form.destination, wallet.form.amountSats), "$where: the form")
            assertNull(wallet.form.found, where)
            assertNull(wallet.guard, where)
        }
    }

    // The review of a several-key payment posts the same bytes again on a second tap.
    @Test
    fun aSecondTapThatPostsTheSameBytesWhileAReadFindsThemIsOutWhateverItIsAnswered() {
        for ((name, answer) in listOf("unknown" to POST_UNKNOWN, "refused" to POST_REFUSED, "out" to POST_OUT)) {
            val wallet = PayingVault().paysUnknown()
            wallet.listed = listing(FIRST_TX)
            wallet.answer = { txid ->
                wallet.reads()
                answer(txid)
            }
            assertTrue(wallet.posts(), name)
            assertEquals(slip(wallet), wallet.slip(), name)
            assertNull(wallet.guard, name)
            assertNull(wallet.line, name)
            assertNull(wallet.file.text, name)
        }
    }

    @Test
    fun aGuardThatThePhoneCannotDropKeepsItsFormUntilAReadThatCan() {
        for (wallet in everyPayer()) {
            wallet.paysUnknown()
            val typed = wallet.typed()
            wallet.listed = listing(FIRST_TX)
            wallet.file.failDelete = true
            wallet.reads()
            assertNotNull(wallet.guard, "$wallet: the guard")
            assertEquals(typed, wallet.typed(), "$wallet: the form")
            wallet.file.failDelete = false
            wallet.reads()
            assertNull(wallet.guard, "$wallet")
            assertEquals(nothing, wallet.typed(), "$wallet")
            assertEquals(found(wallet), wallet.form.found, "$wallet")
        }
    }

    @Test
    fun aRepostOfAPaymentThatAReadFoundMeanwhileSaysFoundWhateverItIsAnswered() {
        for ((name, answer) in listOf("unknown" to POST_UNKNOWN, "refused" to POST_REFUSED, "out" to POST_OUT)) for (wallet in everyPayer()) {
            val where = "$wallet, a repost answered $name"
            wallet.paysUnknown()
            wallet.listed = listing(FIRST_TX)
            wallet.answer = { txid ->
                wallet.reads()
                answer(txid)
            }
            assertEquals(Repost.Found, wallet.reposts(), where)
            assertNull(wallet.guard, "$where: the guard")
            assertNull(wallet.file.text, "$where: the guard file")
            assertEquals(nothing, wallet.typed(), "$where: the form")
            assertEquals(found(wallet), wallet.form.found, where)
        }
    }

    // The wallet list and the wallet's own page each hold a chain of one wallet over one guard file.
    @Test
    fun twoReadsThatBothFindAPaymentTellItsFormOnce() {
        val file = FakePlainFile()
        val payments = PendingPayments(file)
        val pairs: List<Pair<PayingWallet, PayingWallet>> = listOf(
            PayingPhoneWallet(file, payments).paysUnknown() to PayingPhoneWallet(file, payments),
            FakePlainFile().let { f -> PendingPayments(f).let { p -> PayingDeviceWallet(f, p).paysUnknown() to PayingDeviceWallet(f, p) } },
        )
        for ((sender, other) in pairs) {
            sender.listed = listing(FIRST_TX)
            other.listed = listing(FIRST_TX)
            sender.onHistory = {
                other.reads()
                assertEquals(found(sender), sender.form.found, "$sender: the other's read tells the form of the send that posted it")
                sender.fills(sats = 0)
            }
            sender.reads()
            assertEquals(FIRST_PAYEE, sender.form.destination, "$sender: the recipient typed since")
            assertNull(sender.form.found, "$sender")
            assertNull(sender.guard, "$sender")
            assertNull(other.guard, "$sender")
        }
    }

    // The user opens Send again, or stays on the page that named the payment and fills its empty form.
    @Test
    fun theNextPaymentAfterAFoundOneIsAPaymentLikeAnyOther() {
        for (opened in listOf(true, false)) for (wallet in everyPayer()) {
            val where = "$wallet, Send opened again $opened"
            wallet.paysUnknown()
            wallet.listed = listing(FIRST_TX)
            wallet.reads()

            if (opened) {
                wallet.opensSend()
                assertNull(wallet.form.found, "$where: a new send says nothing of the last one")
            }
            wallet.fills(OTHER_PAYEE, 55_000)
            assertNull(wallet.form.found, "$where")
            assertTrue(wallet.signs(SECOND_TX), "$where: signed")
            wallet.reads()
            assertTrue(wallet.ready, "$where: a read that lists the last payment again keeps the new one")
            wallet.answer = POST_UNKNOWN
            assertFalse(wallet.posts(), "$where: its post is unknown")
            wallet.reads()
            assertNotNull(wallet.guard, "$where: the last payment in the history is not this one")
            wallet.answer = POST_OUT
            assertEquals(Repost.Out, wallet.reposts(), "$where")
            assertNull(wallet.guard, "$where")

            wallet.opensSend()
            wallet.fills()
            assertTrue(wallet.signs(FIRST_TX), "$where: signed")
            assertTrue(wallet.posts(), "$where: out")
            assertEquals(slip(wallet), wallet.slip(), "$where")
            assertEquals(listOf(FIRST_TX, SECOND_TX, SECOND_TX, FIRST_TX).map { it.txid }, wallet.posted, "$where")
        }
    }

    // A mempool can drop a payment a read listed. The same form signs the same transaction again, and its own post decides then.
    @Test
    fun aFoundPaymentThatLeftTheMempoolAndIsPaidAgainMayBeOutLikeAnyOther() {
        for (wallet in everyPayer()) {
            wallet.paysUnknown()
            wallet.listed = listing(FIRST_TX)
            wallet.reads()
            wallet.listed = emptyList()
            wallet.opensSend()
            wallet.paysUnknown()
            val typed = wallet.typed()
            wallet.reads()
            assertNotNull(wallet.guard, "$wallet: the guard")
            assertEquals(typed, wallet.typed(), "$wallet: the form")
            assertEquals(Repost.Out, wallet.reposts(), "$wallet: a repost of it")
        }
    }

    // Only the run that posted a payment knows which form asked for it.
    @Test
    fun aGuardOfAnEarlierRunThatAReadFindsGoesAndLeavesTheFormAsItWas() {
        val before = everyPayer().map { it.paysUnknown() }
        val after = listOf(PayingPhoneWallet(before[0].file), PayingDeviceWallet(before[1].file), PayingVault(before[2].file))
        for (wallet in after) {
            wallet.opensSend()
            assertEquals(FIRST_TX.txid, (wallet.guard as? UnconfirmedSend)?.txid, "$wallet: the guard after the restart")
            wallet.fills()
            val typed = wallet.typed()
            wallet.listed = listing(FIRST_TX)
            wallet.reads()
            assertNull(wallet.file.text, "$wallet: the guard file")
            wallet.opensSend()
            assertNull(wallet.guard, "$wallet: the guard")
            wallet.fills()
            assertEquals(typed, wallet.typed(), "$wallet")
            assertNull(wallet.form.found, "$wallet")
        }
    }

    @Test
    fun aDamagedGuardFileIsNotSettledByAPaymentInTheHistory() {
        for (wallet in listOf(damaged(::PayingPhoneWallet), damaged(::PayingDeviceWallet), damaged(::PayingVault))) {
            wallet.opensSend()
            wallet.fills()
            val typed = wallet.typed()
            wallet.listed = listing(FIRST_TX)
            wallet.reads()
            assertEquals(DamagedGuard, wallet.guard, "$wallet")
            assertEquals(typed, wallet.typed(), "$wallet: the form")
            assertFalse(wallet.signs(), "$wallet: no payment starts")
        }
    }

    private fun damaged(wallet: (FakePlainFile, PendingPayments) -> PayingWallet): PayingWallet {
        val file = FakePlainFile().apply { text = "not a guard file" }
        return wallet(file, PendingPayments(file))
    }

    private companion object {
        val NORMAL_RATE = LiveFeeTiers.DEFAULT.rate(FeeTier.Normal)
    }
}

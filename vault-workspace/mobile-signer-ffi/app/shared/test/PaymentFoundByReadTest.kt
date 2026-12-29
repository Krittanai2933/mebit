package com.mebit.app.data

import com.mebit.ffi.signer.HotScan
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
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
        PostedPayment(tx.txid, SendRequest(payee, sats, NORMAL_RATE, sendAll = false), sats, NORMAL_RATE * wallet.form.typicalVsize, sinceSeconds = wallet.clock)

    private fun slip(wallet: PayingWallet, tx: SignedTx = FIRST_TX, payee: String = FIRST_PAYEE, sats: Long = PAID_SATS): List<Any?> =
        listOf(tx.txid, sats, NORMAL_RATE * wallet.form.typicalVsize, payee, NORMAL_RATE, wallet.clock)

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
            assertEquals(ClearAnswer.Cleared, wallet.clearGuard(), "$wallet: the clear")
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
                assertEquals(ClearAnswer.Cleared, wallet.clearGuard(), where)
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
    fun aSeveralKeyPaymentFoundAfterItsGuardWasClearedIsNotPaidAgain() {
        val wallet = PayingVault().paysUnknown()
        wallet.onHistory = {
            assertEquals(ClearAnswer.Cleared, wallet.clearGuard())
            assertTrue(wallet.signs(SECOND_TX))
            wallet.listed = listing(FIRST_TX)
        }
        wallet.reads()
        assertFalse(wallet.posts(), "the second payment is dropped")
        assertEquals(listOf(FIRST_TX.txid), wallet.posted, "paid once")
        assertEquals(nothing, wallet.typed(), "the form")
    }

    // The read leaves what is typed and signed for someone else. That one's post is where the user hears of the first payment, once.
    @Test
    fun aPaymentFoundAfterItsGuardWasClearedLeavesAnotherPaymentAloneUntilItsPostTellsOfIt() {
        for ((payee, sats) in listOf(OTHER_PAYEE to PAID_SATS, FIRST_PAYEE to PAID_SATS + 1)) for (wallet in everyPayer()) {
            val where = "$wallet, $sats sats to $payee"
            wallet.paysUnknown()
            wallet.onHistory = {
                assertEquals(ClearAnswer.Cleared, wallet.clearGuard(), where)
                wallet.fills(payee, sats)
                assertTrue(wallet.signs(SECOND_TX), where)
                wallet.listed = listing(FIRST_TX)
            }
            wallet.reads()
            assertEquals(listOf<Any>(payee, sats), listOf(wallet.form.destination, wallet.form.amountSats), "$where: the form")
            assertNull(wallet.form.found, "$where: no line of the old payment")
            assertEquals(SendRequest(payee, sats, NORMAL_RATE, sendAll = false), wallet.form.shown, "$where: no figure of the old payment")
            assertTrue(wallet.ready, "$where: the signed payment waits")
            val questions = wallet.asked.size
            assertFalse(wallet.posts(), "$where: and stops once")
            assertEquals(listOf(FIRST_TX.txid), wallet.posted, "$where: nothing leaves the phone")
            assertEquals(FIRST_TX.txid, wallet.form.found?.txid, "$where: the user is told of the first one")
            assertEquals(nothing, wallet.typed(), "$where: the form, for the user to fill once they read of it")
            wallet.fills(payee, sats)
            assertTrue(wallet.signs(SECOND_TX), where)
            assertTrue(wallet.posts(), "$where: and goes out, ${wallet.line}")
            assertEquals(questions, wallet.asked.size, "$where: the app knew, so no node was asked")
            assertEquals(listOf(FIRST_TX.txid, SECOND_TX.txid), wallet.posted, where)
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

    // A repost that ends after the read asks the record, and Send asks the state, to say where the payment went only when no form has said it.
    @Test
    fun onlyAFoundPaymentThatNoFormLostIsLeftToSay() {
        for ((lost, others) in everyPayer().zip(everyPayer())) {
            for (wallet in listOf(lost, others)) {
                wallet.paysUnknown()
                wallet.listed = listing(FIRST_TX)
            }
            others.fills(OTHER_PAYEE)
            for (wallet in listOf(lost, others)) {
                assertEquals(null to emptyMap(), wallet.payments.run { foundUntold(FIRST_TX.txid) to untold }, "$wallet: before the read")
                wallet.reads()
            }
            assertEquals(null to emptyMap(), lost.payments.run { foundUntold(FIRST_TX.txid) to untold }, "$lost: its form says it")
            val found = FoundTx(FIRST_TX.txid, cancelled = false)
            assertEquals<Any>(found to mapOf(FIRST_TX.txid to found), others.payments.run { foundUntold(FIRST_TX.txid) to untold }, "$others: its form holds another payment")
            others.opensSend()
            others.reads()
            assertEquals(FIRST_TX.txid, others.form.found?.txid, "$others")
            assertEquals(null to emptyMap(), others.payments.run { foundUntold(FIRST_TX.txid) to untold }, "$others: a form says it now")
        }
    }

    // The phone cannot drop the guard, so the payment stays on the screens with its panel, whose repost then says which transaction is out.
    @Test
    fun aFoundPaymentWhoseGuardThePhoneCannotDropIsLeftToSay() {
        for (wallet in everyPayer()) {
            wallet.paysUnknown()
            wallet.file.failDelete = true
            wallet.listed = listing(FIRST_TX)
            wallet.reads()
            assertNotNull(wallet.file.text, "$wallet: the guard file")
            assertEquals(mapOf(FIRST_TX.txid to FoundTx(FIRST_TX.txid, cancelled = false)), wallet.payments.untold, "$wallet")
            wallet.file.failDelete = false
            wallet.reads()
            assertNull(wallet.file.text, "$wallet: the guard file after the next read")
            assertEquals(FIRST_TX.txid, wallet.form.found?.txid, "$wallet")
            assertEquals(emptyMap(), wallet.payments.untold, "$wallet: its form says it")
        }
    }

    // The read that finds the payment can also say that the wallet's own history does not add up, which that payment does not answer.
    @Test
    fun aFoundPaymentTakesOnlyItsOwnLineOffAOneKeyWallet() {
        for (wallet in oneKeyPayers()) {
            wallet.paysUnknown()
            assertEquals(SEND_UNKNOWN, wallet.line, "$wallet")
            wallet.scan = HotScan.UNVERIFIED
            wallet.listed = listing(FIRST_TX)
            wallet.reads()
            assertNull(wallet.guard, "$wallet")
            assertEquals(FIRST_TX.txid, wallet.form.found?.txid, "$wallet")
            assertEquals(assertNotNull(scanErrorThai(HotScan.UNVERIFIED)), wallet.line, "$wallet")
        }
    }

    // 5.1 names a found payment when the form asks for another one, but never beside the panel of a payment that may still be out.
    @Test
    fun aSeveralKeySendNamesAFoundPaymentOnlyWhileNoOtherOneMayBeOut() {
        for (duringThePost in listOf(false, true)) {
            val where = "the read during the post $duringThePost"
            val vault = PayingVault().paysUnknown() as PayingVault
            assertEquals(ClearAnswer.Cleared, vault.clearGuard(), where)
            assertNull(vault.line, "$where: the clear takes the line of the panel too")
            vault.fills(OTHER_PAYEE)
            assertTrue(vault.signs(SECOND_TX), where)
            vault.listed = listing(FIRST_TX)
            vault.answer = { txid ->
                if (duringThePost) vault.reads()
                POST_UNKNOWN(txid)
            }
            assertFalse(vault.posts(), where)
            if (!duringThePost) vault.reads()
            assertEquals(SECOND_TX.txid, (vault.guard as? UnconfirmedSend)?.txid, "$where: the panel")
            assertNull(vault.send.repostedTxid, "$where: beside the panel")
            assertEquals(SEND_UNKNOWN, vault.line, where)

            assertEquals(ClearAnswer.Cleared, vault.clearGuard(), where)
            vault.reads()
            assertEquals(FIRST_TX.txid, vault.send.repostedTxid, "$where: once the panel is gone")
            assertNull(vault.form.found, where)
            assertEquals(OTHER_PAYEE, vault.form.destination, "$where: what is typed")
            assertTrue(vault.signs(SECOND_TX), where)
            assertNull(vault.send.repostedTxid, "$where: the next payment's own pages")
        }
    }

    // The repost ended with the payment out, and the phone could not drop its guard then. The read that drops it takes it off a one-key wallet's
    // screens too. 5.1 keeps its panel, whose repost cleans the file.
    @Test
    fun aGuardThatAOneKeyRepostHadToLeaveOnThePhoneLeavesTheScreenWithTheRead() {
        for (wallet in oneKeyPayers()) {
            wallet.paysUnknown()
            wallet.file.failDelete = true
            assertEquals(Repost.Out, wallet.reposts(), "$wallet")
            assertNotNull(wallet.file.text, "$wallet: the guard file")
            wallet.file.failDelete = false
            wallet.listed = listing(FIRST_TX)
            wallet.reads()
            assertNull(wallet.file.text, "$wallet: the guard file after the read")
            assertNull(wallet.guard, "$wallet: the screen")
        }
    }

    // The user looked the payment up and found none. Nothing on the screen may go on saying that it may be out.
    @Test
    fun theUsersClearTakesTheLineOfThePaymentAndTheNextOneGoesOut() {
        for (wallet in everyPayer()) {
            wallet.paysUnknown()
            assertEquals(SEND_UNKNOWN, wallet.line, "$wallet")
            assertEquals(ClearAnswer.Cleared, wallet.clearGuard(), "$wallet")
            assertNull(wallet.guard, "$wallet")
            assertNull(wallet.line, "$wallet")
            assertTrue(wallet.signs(SECOND_TX), "$wallet")
            assertTrue(wallet.posts(), "$wallet")
            assertEquals(listOf(FIRST_TX.txid, SECOND_TX.txid), wallet.posted, "$wallet")
            assertNull(wallet.line, "$wallet")
        }
    }

    @Test
    fun aSeveralKeySendWhoseFormLostThePaymentHasNoSecondLineForIt() {
        val vault = PayingVault().paysUnknown() as PayingVault
        vault.listed = listing(FIRST_TX)
        vault.reads()
        assertEquals(FIRST_TX.txid, vault.form.found?.txid)
        assertNull(vault.send.repostedTxid)
    }

    // The rates belong to the network, so the next payment is priced with them until they are fetched again. The tier was the user's choice for this one.
    @Test
    fun aFormThatLostAPaymentKeepsTheFeesItFetchedAndGoesBackToTheNormalOne() {
        val fetched = LiveFeeTiers(3, 7, 40, live = true)
        for (wallet in everyPayer()) {
            wallet.form.takeTiers(fetched)
            wallet.form.chooseTier(FeeTier.Fast)
            wallet.paysUnknown()
            wallet.listed = listing(FIRST_TX)
            wallet.reads()
            assertEquals(FIRST_TX.txid, wallet.form.found?.txid, "$wallet")
            assertEquals(fetched to FeeTier.Normal, wallet.form.tiers to wallet.form.tier, "$wallet")
        }
    }

    // The owner is asked before a repost, and a read can drop the guard meanwhile. The repost is still of that guard, so it says where that went.
    @Test
    fun aRepostOfAGuardThatAReadDroppedMeanwhilePostsNothingAndKnowsThatItIsOut() {
        for (typesAnother in listOf(false, true)) for (wallet in oneKeyPayers()) {
            val where = "$wallet, another payment typed $typesAnother"
            wallet.paysUnknown()
            val confirmed = assertIs<UnconfirmedSend>(wallet.guard, where)
            if (typesAnother) wallet.fills(OTHER_PAYEE)
            wallet.listed = listing(FIRST_TX)
            wallet.reads()
            assertNull(wallet.guard, where)
            val end = runBlocking { if (wallet is PayingPhoneWallet) wallet.chain.repost(confirmed) else (wallet as PayingDeviceWallet).chain.repost(confirmed) }
            assertEquals(if (typesAnother) Repost.Out else Repost.Found, end, where)
            assertEquals(listOf(FIRST_TX.txid), wallet.posted, "$where: nothing goes to the node")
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

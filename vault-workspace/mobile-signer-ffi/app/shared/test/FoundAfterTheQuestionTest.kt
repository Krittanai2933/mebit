package com.mebit.app.data

import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.TxSeen
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The nodes say that they do not know the payment that the user cleared, and before the next bytes leave the phone the app finds it out: a read
 * lists it, or a repost of the key's other wallet is told so. The app knows more than the nodes said, so those bytes stop as if the nodes had said it.
 */
class FoundAfterTheQuestionTest {
    private val nothing = listOf<Any>("", "", 0L, false)
    private val third = relocked(5).let { (txid, hex) -> SignedTx(txid, hex) }
    private val isOut = Repost.Stopped(CLEARED_IS_OUT, FIRST_TX.txid)
    private val nobodyIsAsked: (String) -> TxSeen = { error("the app knows, and asks about $it") }

    /** What the next payment asks for: the first one again, and two that a read of the first one takes nothing from. */
    private val nexts = listOf(FIRST_PAYEE to PAID_SATS, OTHER_PAYEE to 55_000L, FIRST_PAYEE to PAID_SATS + 1)

    /** Each kind of wallet, whose first payment had no answer and was cleared. */
    private fun cleared(): List<PayingWallet> = everyPayer().onEach {
        it.paysUnknown()
        assertEquals(ClearAnswer.Cleared, it.clearGuard(), "$it")
    }

    private fun PayingWallet.listsTheFirst() {
        listed = listing(FIRST_TX)
        reads()
    }

    /** The post that the first payment stops, which [wallet] tells of, and the next try, which goes with nobody asked. */
    private fun stopsOnce(wallet: PayingWallet, next: Pair<String, Long>, where: String, file: String? = null) {
        val before = wallet.posted
        assertFalse(wallet.posts(), "$where: the post")
        assertEquals(before, wallet.posted, "$where: nothing leaves the phone")
        assertEquals(FIRST_TX.txid, wallet.form.found?.txid, "$where: the payment the screens name")
        assertEquals(nothing, wallet.typed(), "$where: the form")
        assertFalse(wallet.ready, "$where: nothing signed is left")
        assertNull(wallet.line, "$where: no second line")
        assertNull(wallet.guard, "$where: no guard on the screen")
        assertEquals(file, wallet.file.text, "$where: no guard on the phone")
        assertFalse(wallet.posts(), "$where: one more tap")

        val questions = wallet.asked.size
        wallet.knows = nobodyIsAsked
        wallet.fills(next.first, next.second)
        assertTrue(wallet.signs(third) && wallet.posts(), "$where: the next try goes, ${wallet.line}")
        assertEquals(before + third.txid, wallet.posted, where)
        assertEquals(questions, wallet.asked.size, where)
        assertEquals(file, wallet.file.text, where)
    }

    @Test
    fun aReadRightAfterTheQuestionStopsTheNextPaymentOnceWhateverItPays() {
        for (next in nexts) for (wallet in cleared()) {
            val where = "$wallet, $next"
            wallet.fills(next.first, next.second)
            assertTrue(wallet.signs(SECOND_TX), where)
            val questions = wallet.asked.size
            wallet.afterTheQuestion { wallet.readEnds(FIRST_TX) }
            stopsOnce(wallet, next, where)
            assertEquals(listOf(FIRST_TX.txid), wallet.asked.drop(questions), "$where: the nodes were asked first")
        }
    }

    // The post reads the clock before its question and once more right before its claim. Nobody is asked about a clear this old.
    @Test
    fun aReadRightBeforeTheClaimStopsTheNextPaymentMoreThanFourteenDaysAfterTheClear() {
        for (later in listOf(0L, 14 * 24 * 3600L + 1)) for (next in nexts) for (wallet in cleared()) {
            val where = "$wallet, $next, $later s after the clear"
            wallet.fills(next.first, next.second)
            assertTrue(wallet.signs(SECOND_TX), where)
            wallet.clock += later
            val questions = wallet.asked.size
            wallet.onClock = { wallet.onClock = { wallet.listsTheFirst() } }
            stopsOnce(wallet, next, where)
            assertEquals(if (later == 0L) 1 else 0, wallet.asked.size - questions, where)
        }
    }

    // The two wallets of the key have a guard each. A repost in one of them hears from the nodes what they just denied to the other.
    @Test
    fun aClearedPaymentOfTheWholeKeyThatTheOtherWalletFoundStopsTheNextOneToo() {
        for (jadePays in listOf(false, true)) {
            val phone = phoneWallet()
            val taproot = PUBLIC_JADE_WALLET.copy(fingerprint = phone.fingerprint, addressType = AddressType.TAPROOT)
            val file = FakePlainFile()
            val text = "${if (jadePays) phone.guardKey else taproot.guardKey} ${SECOND_TX.txid} 1000 ${SECOND_TX.hex}\n" + unseenLine(phone.fingerprint, 1_000L, FIRST_TX.txid)
            file.text = text
            val payments = PendingPayments(file)
            val both = listOf(PayingPhoneWallet(file, payments), PayingDeviceWallet(file, payments, taproot))
            val (pays, waits) = if (jadePays) both.reversed() else both
            waits.knows = { if (it == FIRST_TX.txid) TxSeen.IN_BLOCK else TxSeen.NOT_KNOWN }
            pays.fills(OTHER_PAYEE, 55_000L)
            assertTrue(pays.signs(third), "$pays")
            pays.onClock = { pays.onClock = { assertEquals<Repost>(isOut, waits.reposts(), "$waits") } }
            // Its line stays for the guard of the other wallet, and this one is told once all the same.
            stopsOnce(pays, OTHER_PAYEE to 55_000L, "$pays", file = text)
            assertEquals<Repost>(isOut, waits.reposts(), "$waits")
            assertEquals(emptyList(), waits.posted, "$waits")
        }
    }

    // The user typed something else in that moment, so what was signed is let go, and nothing was said over the new payment.
    @Test
    fun aFormThatChangedMeanwhileIsToldNothingAndItsNextPostStops() {
        for (wallet in cleared()) {
            wallet.fills(OTHER_PAYEE, 55_000L)
            assertTrue(wallet.signs(SECOND_TX), "$wallet")
            wallet.afterTheQuestion {
                wallet.readEnds(FIRST_TX)
                wallet.fills(OTHER_PAYEE, 77_000L)
            }
            val text = wallet.file.text
            assertFalse(wallet.posts(), "$wallet")
            assertEquals(listOf(FIRST_TX.txid), wallet.posted, "$wallet")
            assertNull(wallet.form.found, "$wallet: nothing is said")
            assertEquals(listOf<Any>(OTHER_PAYEE, 77_000L), listOf(wallet.form.destination, wallet.form.amountSats), "$wallet: what is typed stays")
            assertEquals(text, wallet.file.text, "$wallet: the first one still waits to be told")
            wallet.knows = nobodyIsAsked
            assertTrue(wallet.signs(SECOND_TX), "$wallet, ${wallet.line}")
            stopsOnce(wallet, OTHER_PAYEE to 77_000L, "$wallet, the next try")
        }
    }

    /** Each kind of wallet with a second payment of unknown outcome, to [second], beside the cleared first one. */
    private fun waiting(second: Pair<String, Long>): List<PayingWallet> = cleared().onEach {
        it.fills(second.first, second.second)
        assertTrue(it.signs(SECOND_TX), "$it")
        it.answer = POST_UNKNOWN
        assertFalse(it.posts(), "$it")
        it.answer = POST_OUT
        assertEquals("${it.guardKey} ${SECOND_TX.txid} 1000 ${SECOND_TX.hex}\n" + unseenLine(it.guardKey, 1_000L, FIRST_TX.txid), it.file.text, "$it")
    }

    /** What a stopped repost may not change. */
    private fun PayingWallet.left(): List<Any?> = listOf(file.text, typed(), form.found, ready, line, posted, (guard as? UnconfirmedSend)?.txid)

    @Test
    fun aReadRightAfterTheQuestionStopsARepostAndChangesNothing() {
        for (second in nexts) for (wallet in waiting(second)) {
            val where = "$wallet, $second"
            val before = wallet.left()
            val questions = wallet.asked.size
            wallet.afterTheQuestion { wallet.readEnds(FIRST_TX) }
            assertEquals<Repost>(isOut, wallet.reposts(), where)
            assertEquals(listOf(FIRST_TX.txid), wallet.asked.drop(questions), "$where: the nodes were asked first")
            // The read itself takes the same payment off the form and says so.
            if (second != nexts[0]) assertEquals(before, wallet.left(), where)
            assertEquals(before.first() to listOf(FIRST_TX.txid, SECOND_TX.txid), wallet.file.text to wallet.posted, where)
            assertEquals(SECOND_TX.txid, assertIs<UnconfirmedSend>(wallet.guard, where).txid, where)
            wallet.knows = nobodyIsAsked
            assertEquals<Repost>(isOut, wallet.reposts(), "$where: once more")

            // The stopped repost does not hold the guard, so the user can clear it as the line says.
            wallet.knows = { TxSeen.NOT_KNOWN }
            wallet.clock += UNCONFIRMED_CLEAR_OFFER_SECONDS
            assertEquals(ClearAnswer.Cleared, wallet.clearGuard(), where)
            assertNull(wallet.guard, where)
        }
    }

    /** The review of a several-key wallet posts the same bytes with their guard on the phone, and keeps its signatures when it is stopped. */
    @Test
    fun aReadRightAfterTheQuestionStopsTheReviewOfASeveralKeyWallet() {
        val wallet = waiting(OTHER_PAYEE to 55_000L).last()
        assertTrue(wallet.ready, "$wallet")
        val (file, typed) = wallet.file.text to wallet.typed()
        wallet.afterTheQuestion { wallet.readEnds(FIRST_TX) }
        repeat(2) {
            assertFalse(wallet.posts())
            assertEquals(CLEARED_IS_OUT, wallet.line)
            assertEquals(listOf(FIRST_TX.txid, SECOND_TX.txid), wallet.posted)
            assertEquals(file to typed, wallet.file.text to wallet.typed())
            assertTrue(wallet.ready, "its signatures stay")
            wallet.knows = nobodyIsAsked
        }
    }

    @Test
    fun aReadBeforeTheSwapStopsAFeeBumpAndThePaymentKeepsItsOwnGuard() {
        val moments = listOf<Pair<String, PayingPhoneWallet.() -> Unit>>(
            "right after the question" to { afterTheQuestion { readEnds(FIRST_TX) } },
            "at the last look at the clock" to { onClock = { listsTheFirst() } },
        )
        for (second in nexts) for ((name, meanwhile) in moments) {
            val wallet = waiting(second).first() as PayingPhoneWallet
            val where = "$second, $name"
            assertTrue(wallet.chain.prepareReplacementNow(Replacement.FeeBump, 20), where)
            val before = wallet.left()
            val questions = wallet.asked.size
            wallet.meanwhile()
            assertEquals<Repost>(isOut, wallet.chain.postReplacementNow(), where)
            assertEquals(listOf(FIRST_TX.txid), wallet.asked.drop(questions), "$where: the nodes were asked first")
            if (second != nexts[0]) assertEquals(before, wallet.left(), where)
            assertEquals(before.first() to listOf(FIRST_TX.txid, SECOND_TX.txid), wallet.file.text to wallet.posted, where)

            wallet.knows = nobodyIsAsked
            assertTrue(wallet.chain.prepareReplacementNow(Replacement.FeeBump, 30), "$where: prepared again")
            assertEquals<Repost>(isOut, wallet.chain.postReplacementNow(), "$where: and stopped again")
            assertEquals(before.first() to listOf(FIRST_TX.txid, SECOND_TX.txid), wallet.file.text to wallet.posted, where)
        }
    }

    // A cancel pays this wallet alone. Held back, it would leave the payment it cancels free to go out beside the first one.
    @Test
    fun aCancelGoesThoughAReadFindsTheClearedPaymentRightBeforeIt() {
        val wallet = waiting(OTHER_PAYEE to 55_000L).first() as PayingPhoneWallet
        assertTrue(wallet.chain.prepareReplacementNow(Replacement.Cancel, 20))
        wallet.knows = nobodyIsAsked
        var read = false
        wallet.onClock = {
            wallet.listsTheFirst()
            read = wallet.payments.outTxid(UnconfirmedSend(FIRST_TX.txid, 1_000L)) == FIRST_TX.txid
        }
        assertEquals(Repost.Out, wallet.chain.postReplacementNow())
        assertTrue(read, "the app knew that the first one is out")
        assertEquals(listOf(FIRST_TX.txid, SECOND_TX.txid, CANCEL_TX.txid), wallet.posted)
        assertEquals("${wallet.guardKey} ${CANCEL_TX.txid} 1000 ${CANCEL_TX.hex} ${SECOND_TX.txid} cancel\n" + unseenLine(wallet.guardKey, 1_000L, FIRST_TX.txid), wallet.file.text)
    }

    private val one = UnconfirmedSend(FIRST_TX.txid, 1_000L)
    private val two = UnconfirmedSend(BUMP_TX.txid, 1_005L, replaces = listOf(third.txid))
    private val next = UnconfirmedSend(SECOND_TX.txid, 1_020L, SECOND_TX.hex)

    /** Two cleared payments of one wallet, the first of them on the line of its whole key. */
    private val text = unseenLine(TEST_CHECK, 1_000L, FIRST_TX.txid) + unseenLine(STRANGER, 1_005L, third.txid, BUMP_TX.txid)

    @Test
    fun aClaimStopsForAFoundPaymentThatNobodyAskedAboutAndNamesOnlyOne() {
        val (own, older) = Unseen(two, needsBlock = false) to Unseen(one, needsBlock = true)
        for (asked in listOf(emptyList(), listOf(own), listOf(older), listOf(own, older))) for (found in listOf(listOf(one), listOf(two), listOf(one, two))) {
            val where = "asked about ${asked.map { it.send.txid.take(4) }}, found ${found.map { it.txid.take(4) }}"
            val file = FakePlainFile().also { it.text = text }
            val payments = PendingPayments(file)
            val known = mutableListOf<Pair<UnconfirmedSend, String>>()
            fun claims() = payments.claim(STRANGER, next, asked = asked, older = TEST_CHECK) { earlier, txid -> known += earlier to txid }
            assertEquals(if (asked.size == 2) Claim.Written else Claim.Unasked, claims(), "$where: with nothing found")
            assertEquals(emptyList(), known, where)
            if (asked.size == 2) assertTrue(payments.settle(STRANGER, next), where)
            val writes = file.writes

            // What is out of the second chain is the transaction that its last one replaced.
            for (send in found) payments.found(send, if (send == two) third.txid else send.txid)
            assertEquals(Claim.Gone, claims(), where)
            assertEquals(listOf(if (two in found) two to third.txid else one to FIRST_TX.txid), known, where)
            assertEquals(writes to text, file.writes to file.text, "$where: nothing is written")
        }
    }

    // Nobody would read the word of the found one over what the form asks for now, so none is given and it goes on stopping.
    @Test
    fun aClaimForAPaymentThatItsFormHoldsNoMoreTellsNothingOfTheFoundOne() {
        val file = FakePlainFile().also { it.text = text }
        val payments = PendingPayments(file)
        payments.found(one, one.txid)
        val form = formOf(OTHER_PAYEE, 55_000L)
        val post = PostedSend(PostedPayment(next.txid, form.request, 55_000L, 141L), form) { _, _ -> error("nothing of this payment was found") }
        form.setAmountInSats(77_000L)
        assertEquals(Claim.Gone, payments.claim(STRANGER, next, post, older = TEST_CHECK) { _, _ -> error("nothing is told") })
        assertEquals(text, file.text)
        assertEquals(listOf(one), payments.unseen(STRANGER, 1_020L, older = TEST_CHECK).map { it.send }.filter { it == one }, "it still stops the next payment")
    }

    @Test
    fun theBytesOfAGuardGoOnlyWhileNoneOfThePaymentsBesideItWasFound() {
        val guard = "$STRANGER ${next.txid} 1020 ${next.hex}\n"
        val file = FakePlainFile().also { it.text = guard + text }
        val payments = PendingPayments(file)
        val beside = payments.unseenBeside(next, STRANGER, older = TEST_CHECK)
        assertEquals(setOf(one, two), beside.map { it.send }.toSet())
        // The count is one for the whole process, and other tests post this transaction too.
        val before = assertNotNull(payments.postsOf(next))
        assertEquals("posted ${next.hex}", payments.repost(STRANGER, next, beside, { error("nothing was found") }) { "posted $it" })
        payments.found(two, third.txid)
        assertEquals("stopped by ${third.txid}", payments.repost(STRANGER, next, beside, { "stopped by $it" }) { error("the bytes go") })
        assertEquals(guard + text, file.text)
        assertEquals(before + 1, payments.postsOf(next), "a stopped repost is no post")
        val bump = UnconfirmedSend(CANCEL_TX.txid, 1_030L, CANCEL_TX.hex, listOf(next.txid))
        assertEquals(third.txid, assertIs<Swap.Stopped>(payments.swap(STRANGER, next, bump, beside)).txid)
        assertEquals(guard + text, file.text)

        // Once the guard left there is nothing to stop, and the answer says so.
        assertTrue(payments.settle(STRANGER, next), "a stopped repost holds no guard")
        assertNull(payments.repost(STRANGER, next, beside, { error("there is no guard") }) { error("the bytes go") })
        assertNull(assertIs<Swap.Changed>(payments.swap(STRANGER, next, bump, beside)).now)
    }

    private companion object {
        const val STRANGER = "0badc0de"
    }
}

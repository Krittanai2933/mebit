package com.mebit.app.feature.send

import com.mebit.app.data.ASKS_NO_NODE
import com.mebit.app.data.DescribedCore
import com.mebit.app.data.FakePlainFile
import com.mebit.app.data.FakeSecureStore
import com.mebit.app.data.HeldReplacement
import com.mebit.app.data.OTHER_SIGNED_HEX
import com.mebit.app.data.OTHER_SIGNED_TXID
import com.mebit.app.data.OnboardingSession
import com.mebit.app.data.PUBLIC_WORDS_24
import com.mebit.app.data.PendingPayments
import com.mebit.app.data.PhoneSingleSigChain
import com.mebit.app.data.Replacement
import com.mebit.app.data.Repost
import com.mebit.app.data.SIGNED_HEX
import com.mebit.app.data.SIGNED_TXID
import com.mebit.app.data.SavedWallet
import com.mebit.app.data.SendDraft
import com.mebit.app.data.TEST_CHECK
import com.mebit.app.data.UnconfirmedSend
import com.mebit.app.data.linkTo
import com.mebit.app.data.payNow
import com.mebit.app.data.phoneWallet
import com.mebit.app.data.refreshNow
import com.mebit.ffi.signer.HotScan
import com.mebit.ffi.signer.HotSendResult
import com.mebit.ffi.signer.HotWalletSnapshot
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.MobileSignerException
import com.mebit.ffi.signer.PreparedSend
import com.mebit.ffi.signer.SoftwareAccountKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A repost from Send or Review (C2). The owner check that signing asks comes first, so a stranger holding the phone cannot push out
 * a payment the owner may have given up on, and one tap posts once.
 */
class RepostAttemptTest {
    @Test
    fun aRefusedOwnerCheckPostsNothing() = runBlocking {
        val attempt = RepostAttempt()
        var posts = 0
        attempt.run(TXID, confirm = { false }) {
            posts++
            Repost.Out
        }
        assertEquals(0, posts)
        assertNull(attempt.done)
        assertFalse(attempt.running)
    }

    @Test
    fun theOwnerIsAskedBeforeTheBytesArePostedAndTheEndIsKept() = runBlocking {
        val attempt = RepostAttempt()
        val events = mutableListOf<String>()
        attempt.run(TXID, confirm = { events += "asked"; true }) {
            events += "posted"
            Repost.Unknown
        }
        assertEquals(listOf("asked", "posted"), events)
        assertEquals(Reposted(TXID, Repost.Unknown), attempt.done)
        assertNull(attempt.outTxid, "a payment that is not out")
        attempt.run(TXID, confirm = { true }) { Repost.Out }
        assertEquals(TXID, attempt.outTxid)
    }

    @Test
    fun aSecondTapWhileTheFirstWaitsOnTheOwnerPostsNothing() = runBlocking {
        val attempt = RepostAttempt()
        val owner = CompletableDeferred<Boolean>()
        var asked = 0
        var posts = 0
        val confirm: suspend () -> Boolean = {
            asked++
            owner.await()
        }
        val first = launch {
            attempt.run(TXID, confirm) {
                posts++
                Repost.Out
            }
        }
        yield()
        assertTrue(attempt.running, "the first tap waits on the owner")
        attempt.run(TXID, confirm) {
            posts++
            Repost.Out
        }
        owner.complete(true)
        first.join()
        assertEquals(1, asked, "owner checks")
        assertEquals(1, posts, "posts")
    }

    // R8 O1, the review of 2026-11-06. Leaving Send while its repost waited on a slow node cancelled the screen's scope. The post still
    // put the payment out and dropped the guard, but the draft stayed, so Send offered the paid payment again and Review signed it from
    // other coins, and the payee was paid twice.
    @Test
    fun leavingSendWhileARepostRunsLeavesNoDraftOfThePaidPayment() = runBlocking {
        val phone = LostAnswer()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        phone.answer = { txid ->
            entered.complete(Unit)
            runBlocking { release.await() }
            HotSendResult(txid)
        }
        val send = CoroutineScope(coroutineContext + Job())
        val repost = phone.startOnSend(send)
        withTimeout(10_000) { entered.await() } // a repost that never posts fails here instead of hanging
        send.cancel() // the user taps รับ, and Send leaves the composition
        release.complete(Unit) // the node takes the bytes
        repost.join()
        assertNull(phone.wallet.unconfirmedSend, "the repost put the payment out")
        assertEquals("", phone.draft.destination, "a repost that put the payment out must leave Send with no draft of it")
        assertEquals(0L, phone.draft.amountSats, "the amount on Send after the repost")
        assertEquals(listOf(SIGNED_TXID, SIGNED_TXID), phone.posts, "the first post and its same bytes, and nothing else")
    }

    // The same way out with a fee bump on the post. The bump pays the draft's payee, so a second review of the draft would pay them twice.
    @Test
    fun leavingSendWhileAFeeBumpPostsLeavesNoDraftOfThePaidPayment() = runBlocking {
        val phone = LostAnswer()
        assertTrue(phone.wallet.prepareReplacement(Replacement.FeeBump, 20))
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        phone.answer = { txid ->
            entered.complete(Unit)
            runBlocking { release.await() }
            HotSendResult(txid)
        }
        val send = CoroutineScope(coroutineContext + Job())
        val bump = RepostAttempt().postReplacement(send, assertNotNull(phone.wallet.heldReplacement), phone.draft) { phone.wallet.postReplacement() }
        withTimeout(10_000) { entered.await() }
        send.cancel()
        release.complete(Unit)
        bump.join()
        assertNull(phone.wallet.unconfirmedSend, "the bump put the payment out")
        assertEquals("", phone.draft.destination, "a bump that put the payment out must leave Send with no draft of it")
        assertEquals(listOf(SIGNED_TXID, OTHER_SIGNED_TXID), phone.posts)
    }

    // The post cannot be cancelled once it began, so a cancel before that must still stop it: the owner refused, the user left while
    // the owner was asked, or the system's sheet said yes after Send was gone.
    @Test
    fun aRepostWhoseOwnerRefusedOrWhoseScreenWasLeftBeforeItBeganPostsNothing() = runBlocking {
        for ((case, leaves, confirm) in earlyEnds()) {
            val phone = LostAnswer()
            val send = CoroutineScope(coroutineContext + Job())
            val asked = CompletableDeferred<Unit>()
            val repost = RepostAttempt().start(send, SIGNED_TXID, { asked.complete(Unit); confirm() }, phone.draft) { phone.wallet.repost() }
            withTimeout(10_000) { asked.await() }
            if (leaves) send.cancel()
            withTimeout(10_000) { repost.join() }
            assertEquals(listOf(SIGNED_TXID), phone.posts, "only the first post, $case")
            assertEquals(SIGNED_TXID, (phone.wallet.unconfirmedSend as? UnconfirmedSend)?.txid, "the guard stays, $case")
            assertEquals("tb1qthepayee", phone.draft.destination, "the draft of a payment that is not known to be out stays, $case")
        }
    }

    // The same for a replacement. The owner is asked before it is signed, and its card's confirm posts it, so each step is left once.
    @Test
    fun aReplacementWhoseOwnerRefusedOrWhoseScreenWasLeftBeforeItsPostPostsNothing() = runBlocking {
        for (kind in Replacement.entries) {
            for ((case, leaves, confirm) in earlyEnds()) {
                val phone = LostAnswer()
                val send = CoroutineScope(coroutineContext + Job())
                val asked = CompletableDeferred<Unit>()
                val signing = RepostAttempt().startReplacement(send, kind, SIGNED_TXID, { asked.complete(Unit); confirm() }) {
                    phone.wallet.prepareReplacement(kind, 20)
                    null
                }
                withTimeout(10_000) { asked.await() }
                if (leaves) send.cancel()
                withTimeout(10_000) { signing.join() }
                assertNull(phone.wallet.heldReplacement, "nothing signed, $kind, $case")
                assertEquals(listOf(SIGNED_TXID), phone.posts, "$kind, $case")
            }
            val phone = LostAnswer()
            assertTrue(phone.wallet.prepareReplacement(kind, 20), "$kind")
            val send = CoroutineScope(coroutineContext + Job())
            val posting = RepostAttempt().postReplacement(send, assertNotNull(phone.wallet.heldReplacement), phone.draft) { phone.wallet.postReplacement() }
            send.cancel() // Send leaves in the same frame as the tap on the card, before the post began
            withTimeout(10_000) { posting.join() }
            assertEquals(listOf(SIGNED_TXID), phone.posts, "a $kind left before its post")
            assertEquals(SIGNED_TXID, (phone.wallet.unconfirmedSend as? UnconfirmedSend)?.txid, "the first payment's guard stays, $kind")
            assertEquals("tb1qthepayee", phone.draft.destination, "$kind")
        }
    }

    // R8 O1. Send waits while a repost runs, as Review does, so its back chip and its รับ switch go nowhere until the repost ends.
    @Test
    fun leavingWaitsWhileARepostRuns() = runBlocking {
        val attempt = RepostAttempt()
        var left = 0
        val leave = attempt.unlessRunning { left++ }
        val node = CompletableDeferred<Unit>()
        val repost = launch {
            attempt.run(TXID, confirm = { true }) {
                runBlocking { node.await() }
                Repost.Out
            }
        }
        yield()
        val running = attempt.running
        leave()
        val leftWhileRunning = left
        // The node answers before any assertion, so a failing one cannot leave the post blocked and the test hanging.
        node.complete(Unit)
        repost.join()
        leave()
        assertTrue(running, "the repost waits on the node")
        assertEquals(0, leftWhileRunning, "a tap while the repost runs")
        assertEquals(1, left, "a tap once the repost ended")
    }

    // The control, the same repost while the user stays on Send. The draft goes, so the cancelled scope is what kept it above.
    @Test
    fun stayingOnSendWhileARepostRunsResetsTheDraft() = runBlocking {
        val phone = LostAnswer()
        phone.answer = { txid -> HotSendResult(txid) }
        phone.startOnSend(CoroutineScope(coroutineContext + Job())).join()
        assertNull(phone.wallet.unconfirmedSend, "the repost put the payment out")
        assertEquals("", phone.draft.destination)
    }

    // C3 and option (a). Signing a replacement signs a new transaction, so the owner check comes first, and a refused one signs nothing.
    @Test
    fun aReplacementIsSignedOnlyAfterTheOwnerCheck() = runBlocking {
        val scope = CoroutineScope(coroutineContext + Job())
        val attempt = RepostAttempt()
        val events = mutableListOf<String>()
        attempt.startReplacement(scope, Replacement.FeeBump, TXID, confirm = { events += "asked"; false }) {
            events += "signed"
            null
        }.join()
        assertEquals(listOf("asked"), events, "a refused owner check")
        assertNull(attempt.signFailure)
        attempt.startReplacement(scope, Replacement.Cancel, TXID, confirm = { events += "asked"; true }) {
            events += "signed"
            "ยอดที่เหลือหลังหักค่าธรรมเนียมใหม่ต่ำกว่า 294 sat ซึ่งเครือข่ายไม่รับ"
        }.join()
        assertEquals(listOf("asked", "asked", "signed"), events, "a passed owner check")
        assertEquals(SignFailure(TXID, "ยอดที่เหลือหลังหักค่าธรรมเนียมใหม่ต่ำกว่า 294 sat ซึ่งเครือข่ายไม่รับ"), attempt.signFailure)
        assertFalse(attempt.running)
    }

    // Option (a), A4. A cancel is offered at once, before any retry, because a retry could put out the payment the user wants to cancel.
    // C3. A fee bump only once the node refused the guard's bytes on this screen, because a refusal is when a higher fee helps. A chain
    // that holds a cancel gets only another cancel, on the same gate.
    @Test
    fun aCancelIsOfferedAtOnceAndABumpOrASecondCancelOnlyAfterTheNodeRefusedTheBytesHere() = runBlocking {
        val guard = UnconfirmedSend(TXID, 1_792_740_720L, SIGNED_HEX)
        val cancelled = UnconfirmedSend(BUMP_TXID, 1_792_741_020L, SIGNED_HEX, listOf(TXID), holdsCancel = true)
        val fresh = RepostAttempt()
        assertEquals(listOf(Replacement.Cancel), fresh.offers(guard), "a guard with its bytes, before any retry")
        assertEquals(emptyList<Replacement>(), fresh.offers(guard.copy(hex = null)), "a guard without bytes")
        assertEquals(emptyList<Replacement>(), fresh.offers(cancelled), "a chain that holds a cancel, before a refusal")
        for (outcome in listOf(Repost.Unknown, Repost.Failed, Repost.Out)) {
            val attempt = RepostAttempt()
            attempt.run(TXID, confirm = { true }) { outcome }
            assertEquals(listOf(Replacement.Cancel), attempt.offers(guard), "after a retry that ended $outcome")
        }
        val refused = RepostAttempt()
        refused.run(TXID, confirm = { true }) { Repost.Refused }
        assertEquals(listOf(Replacement.FeeBump, Replacement.Cancel), refused.offers(guard), "after a refused retry")
        assertEquals(listOf(Replacement.Cancel), refused.offers(guard.copy(txid = BUMP_TXID)), "a refusal of another guard's bytes")
        val scope = CoroutineScope(coroutineContext + Job())
        val bumpRefused = RepostAttempt()
        bumpRefused.postReplacement(scope, held(Replacement.FeeBump), SendDraft()) { Repost.Refused }.join()
        assertEquals(listOf(Replacement.FeeBump, Replacement.Cancel), bumpRefused.offers(guard.copy(txid = BUMP_TXID, replaces = listOf(TXID))), "after a refused bump")
        val cancelRefused = RepostAttempt()
        cancelRefused.postReplacement(scope, held(Replacement.Cancel), SendDraft()) { Repost.Refused }.join()
        assertEquals(listOf(Replacement.Cancel), cancelRefused.offers(cancelled), "after a refused cancel")
        val cancelOut = RepostAttempt()
        cancelOut.postReplacement(scope, held(Replacement.Cancel), SendDraft()) { Repost.Out }.join()
        assertEquals(emptyList<Replacement>(), cancelOut.offers(cancelled), "after a cancel that is out")
    }

    // C3 and A4. A replacement that is out drops the draft in the step that learns it, as a repost does, because the draft may hold that
    // payment and a second review of it would pay twice. One that is not out keeps it.
    @Test
    fun theDraftGoesWithAReplacementThatIsOut() = runBlocking {
        val scope = CoroutineScope(coroutineContext + Job())
        for (kind in Replacement.entries) for (outcome in EVERY_END) {
            val draft = SendDraft().apply {
                destination = "tb1qthepayee"
                setAmountInSats(100_000)
            }
            val attempt = RepostAttempt()
            attempt.postReplacement(scope, held(kind), draft) { outcome }.join()
            assertEquals(Replaced(kind, TXID, BUMP_TXID, outcome), attempt.replaced, "$kind $outcome")
            assertEquals(if (outcome == Repost.Out) "" else "tb1qthepayee", draft.destination, "$kind $outcome")
            assertEquals(outcome == Repost.Out, attempt.wentOut, "$kind $outcome")
        }
    }

    /** #156. Review quoted the emptied draft, so it called a payment that had just gone out a failed one of 0 BTC. */
    @Test
    fun thePaymentThatWentOutOutlivesItsDraftForReview() = runBlocking {
        val scope = CoroutineScope(coroutineContext + Job())
        fun draft() = SendDraft().apply {
            destination = "tb1qthepayee"
            setAmountInSats(100_000)
        }
        val payment = draft().request
        for (outcome in EVERY_END) {
            val left = payment.takeIf { outcome == Repost.Out }
            val reposted = RepostAttempt().apply { start(scope, TXID, { true }, draft()) { outcome }.join() }
            assertEquals(left, reposted.sent, "a repost, $outcome")
            for (kind in Replacement.entries) {
                val replaced = RepostAttempt().apply { postReplacement(scope, held(kind), draft()) { outcome }.join() }
                assertEquals(left, replaced.sent, "$kind, $outcome")
            }
        }
        val draft = draft()
        val cancel = RepostAttempt()
        cancel.postReplacement(scope, held(Replacement.Cancel), draft) { Repost.Out }.join()
        cancel.start(scope, BUMP_TXID, { true }, draft) { Repost.Out }.join()
        assertEquals("", draft.destination)
        assertEquals(payment, cancel.sent, "a cancel that went out twice")
    }

    /** #156. Sign stays off by [RepostAttempt.wentOut] once a payment is out, because Review still shows it and signing it again could pay twice. */
    @Test
    fun aLaterPostThatFailsDoesNotUndoOneThatWentOut() = runBlocking {
        val scope = CoroutineScope(coroutineContext + Job())
        for (later in EVERY_END) {
            val retried = RepostAttempt()
            retried.postReplacement(scope, held(Replacement.Cancel), SendDraft()) { Repost.Unknown }.join()
            assertFalse(retried.wentOut, "nothing is out yet")
            retried.start(scope, BUMP_TXID, { true }, SendDraft()) { Repost.Out }.join()
            retried.start(scope, BUMP_TXID, { true }, SendDraft()) { later }.join()
            assertTrue(retried.wentOut, "a cancel that is out, then a retry of it: $later")
            retried.postReplacement(scope, held(Replacement.Cancel), SendDraft()) { later }.join()
            assertTrue(retried.wentOut, "then a second cancel: $later")
        }
    }

    /** #156. Review shows what the fee bump paid, also when the bump's own post did not get it out and a repost of its bytes did. */
    @Test
    fun aFeeBumpCountsAsSentOnceItsOwnBytesAreOut() = runBlocking {
        val scope = CoroutineScope(coroutineContext + Job())
        val bump = held(Replacement.FeeBump)
        for (first in EVERY_END) {
            val attempt = RepostAttempt()
            attempt.postReplacement(scope, bump, SendDraft()) { first }.join()
            assertEquals(bump.prepared.takeIf { first == Repost.Out }, attempt.figures(null), "the bump's own post: $first")
            if (first == Repost.Out) continue
            attempt.start(scope, BUMP_TXID, { true }, SendDraft()) { Repost.Out }.join()
            assertEquals(bump.prepared, attempt.figures(null), "$first, then a repost of the bump")
            val payment = PreparedSend(TXID, SIGNED_HEX, 1_500uL, 100_000uL)
            val original = RepostAttempt().apply { keep(payment) }
            original.postReplacement(scope, bump, SendDraft()) { first }.join()
            original.start(scope, TXID, { true }, SendDraft()) { Repost.Out }.join()
            assertEquals(payment, original.figures(null), "$first, then a repost of the payment it did not replace")
        }
    }

    @Test
    fun aBumpThatWasNeverPostedDoesNotHideTheOneThatWentOut() = runBlocking {
        val scope = CoroutineScope(coroutineContext + Job())
        val first = held(Replacement.FeeBump)
        val second = first.copy(prepared = first.prepared.copy(txid = "d".repeat(64), feeSats = 4_000uL))
        val attempt = RepostAttempt()
        attempt.postReplacement(scope, first, SendDraft()) { Repost.Refused }.join()
        attempt.postReplacement(scope, second, SendDraft()) { Repost.Failed }.join()
        attempt.start(scope, BUMP_TXID, { true }, SendDraft()) { Repost.Out }.join()
        assertEquals(first.prepared.feeSats, attempt.figures(null)?.feeSats, "the fee Review shows for the first bump")
    }

    @Test
    fun aPaymentWhoseAnswerIsLostShowsWhatWasSigned() = runBlocking {
        val phone = LostAnswer()
        val payment = PreparedSend(SIGNED_TXID, SIGNED_HEX, 5_000uL, 98_000uL)
        val attempt = RepostAttempt().apply { keep(payment) }
        assertNull(attempt.figures(null), "with nothing waiting and nothing out, Review shows its quote")
        assertEquals(payment, attempt.figures(phone.wallet.unconfirmedSend), "the answer is lost")
        phone.answer = { HotSendResult(it) }
        attempt.start(this, SIGNED_TXID, { true }, phone.draft) { phone.wallet.repost() }.join()
        assertNull(phone.wallet.unconfirmedSend, "the repost put it out")
        assertEquals(payment, attempt.figures(null), "it is out")
    }

    @Test
    fun aCancelShowsThePaymentItTakesBack() = runBlocking {
        val scope = CoroutineScope(coroutineContext + Job())
        val payment = PreparedSend(TXID, SIGNED_HEX, 1_500uL, 100_000uL)
        val first = held(Replacement.Cancel)
        val waiting = first.replaces.copy(txid = BUMP_TXID)
        val second = first.copy(prepared = first.prepared.copy(txid = "d".repeat(64)), replaces = waiting)
        val attempt = RepostAttempt().apply { keep(payment) }
        attempt.postReplacement(scope, first, SendDraft()) { Repost.Refused }.join()
        assertEquals(payment, attempt.figures(waiting), "the first cancel waits")
        attempt.postReplacement(scope, second, SendDraft()) { Repost.Out }.join()
        assertEquals(payment, attempt.figures(null), "a second cancel is out")
    }

    // C3 and A4. Back, รับ and cancel wait while a replacement signs or posts, as they do while a repost runs.
    @Test
    fun leavingWaitsWhileAReplacementSignsOrPosts() = runBlocking {
        val scope = CoroutineScope(coroutineContext + Job())
        val attempt = RepostAttempt()
        var left = 0
        val leave = attempt.unlessRunning { left++ }
        val owner = CompletableDeferred<Boolean>()
        val signing = attempt.startReplacement(scope, Replacement.Cancel, TXID, confirm = { owner.await() }) { null }
        yield()
        val whileSigning = attempt.step
        leave()
        owner.complete(true)
        signing.join()
        val node = CompletableDeferred<Unit>()
        val posting = attempt.postReplacement(scope, held(Replacement.FeeBump), SendDraft()) {
            runBlocking { node.await() }
            Repost.Unknown
        }
        yield()
        val whilePosting = attempt.step
        leave()
        // The node answers before any assertion, so a failing one cannot leave the post blocked and the test hanging.
        node.complete(Unit)
        posting.join()
        leave()
        assertEquals(Step.Sign(Replacement.Cancel), whileSigning)
        assertEquals(Step.Post(Replacement.FeeBump), whilePosting)
        assertEquals(1, left, "only the tap after both ended left")
    }

}

/** Every way a repost or the post of a replacement can end, a stop beside each kind of cleared payment included. */
private val EVERY_END: List<Repost> = listOf(
    Repost.Out, Repost.Found, Repost.Unknown, Repost.Refused, Repost.Failed, Repost.Stopped("it is out", "e".repeat(64)), Repost.Stopped("no node could say"),
).also { ends ->
    // A new way does not compile here, and one that is missing above stops the class.
    fun way(end: Repost): Int = when (end) {
        Repost.Out -> 0
        Repost.Found -> 1
        Repost.Unknown -> 2
        Repost.Refused -> 3
        Repost.Failed -> 4
        is Repost.Stopped -> 5
    }
    check(ends.map(::way).toSet() == (0..5).toSet())
}

private const val TXID = "c5ed075ef44b807f51123cf0c6e53c75385a17a510f995b560bf73b1102d5474"

/** A replacement's txid. The attempt only carries it, so any 64 digits do. */
private val BUMP_TXID = "b".repeat(64)

/** Each way an owner check ends with nothing to post: its name, whether the screen is left while it asks, and the check. */
private fun earlyEnds(): List<Triple<String, Boolean, suspend () -> Boolean>> = listOf(
    Triple("the owner refused", false, { false }),
    Triple("left while the owner is asked", true, { awaitCancellation() }),
    Triple("the sheet said yes after the screen was left", true, { withContext(NonCancellable) { yield(); true } }),
)

/** A held [kind] replacement [BUMP_TXID] of the guard [TXID], as the card hands it to the attempt. */
private fun held(kind: Replacement) = HeldReplacement(
    PreparedSend(BUMP_TXID, SIGNED_HEX, 2_820uL, 100_000uL),
    KeyNetwork.TEST,
    UnconfirmedSend(TXID, 1_792_740_720L, SIGNED_HEX),
    kind,
    15,
)

/**
 * A live wallet with a draft of 100,000 sats to a payee, whose first post of [SIGNED_HEX] ended with its answer lost, so the guard
 * keeps the bytes and Send offers ส่งรายการเดิมอีกครั้ง. Every post lands in [posts], and the node then answers [answer].
 */
private class LostAnswer {
    val posts = mutableListOf<String>()
    var answer: (String) -> HotSendResult = { throw MobileSignerException.BroadcastUnknown("unknown") }
    private val guards = FakePlainFile()
    private val session = OnboardingSession(
        SavedWallet(FakeSecureStore()),
        restoreKey = { w, _, _, _ -> SoftwareAccountKey(w, TEST_CHECK, "tpub-test", "m/48'/1'/0'/2'") },
        payments = PendingPayments(guards),
    ).apply { restoreFromWords(PUBLIC_WORDS_24) }
    val wallet = PhoneSingleSigChain(
        phoneWallet(),
        keyLink = linkTo { session },
        payments = PendingPayments(guards),
        core = DescribedCore(
            snapshot = { _, _ -> HotWalletSnapshot("tb1qreceive", 1_000_000uL, 1_000_000uL, KeyNetwork.TEST, HotScan.COMPLETE) },
            history = { _, _ -> emptyList() },
            detail = { _, _, _ -> null },
            postHex = { _, _, txid ->
                posts += txid
                answer(txid)
            },
            lastReceive = { _, _ -> "tb1qoffline" },
            findTx = ASKS_NO_NODE,
        ),
        nowSeconds = { 1_792_740_720L },
        prepareAtRate = { _, _, _, _, _, _, _ -> PreparedSend(SIGNED_TXID, SIGNED_HEX, 1_128uL, 100_000uL) },
        prepareAll = { _, _, _, _, _, _ -> error("not used") },
        bumpAtRate = { _, _, _, _, _, _ -> PreparedSend(OTHER_SIGNED_TXID, OTHER_SIGNED_HEX, 2_820uL, 100_000uL) },
        cancelAtRate = { _, _, _, _, _, _ -> PreparedSend(OTHER_SIGNED_TXID, OTHER_SIGNED_HEX, 2_200uL, 98_000uL) },
    )
    val draft = SendDraft().apply {
        destination = "tb1qthepayee"
        setAmountInSats(100_000)
    }

    init {
        wallet.refreshNow()
        assertFalse(wallet.payNow(draft.amountSats, draft.rateSatVb, draft.destination, form = draft), "the first post")
        assertEquals(SIGNED_HEX, (wallet.unconfirmedSend as? UnconfirmedSend)?.hex, "the guard keeps the bytes")
    }

    /** Send's ส่งรายการเดิมอีกครั้ง, run in [scope] as the screen runs it, with an owner who passes. */
    fun startOnSend(scope: CoroutineScope): Job = RepostAttempt().start(scope, SIGNED_TXID, { true }, draft) { wallet.repost() }
}

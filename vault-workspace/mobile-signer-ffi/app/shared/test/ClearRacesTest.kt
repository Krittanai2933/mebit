package com.mebit.app.data

import com.mebit.ffi.signer.MobileSignerException
import com.mebit.ffi.signer.TxSeen
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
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
 * What else the user or another wallet does while a clear asks the nodes, or between their answer and the drop of the guard. A phone wallet and a
 * Jade's wallet of the same key and address type share one guard and one Send form, so each of them can come between the other's steps too.
 */
class ClearRacesTest {
    private val third = relocked(5).let { (txid, hex) -> SignedTx(txid, hex) }
    private val text = "${phoneWallet().guardKey} ${FIRST_TX.txid} 1000 ${FIRST_TX.hex}\n"

    /** When something happens: while a node is asked, or once every node answered and before the clear drops anything. */
    private enum class Moment { AtTheQuestion, AfterTheAnswer }

    /** Runs [step] once, at [moment] of the next clear of this wallet. */
    private fun PayingWallet.at(moment: Moment, step: () -> Unit) {
        var runs = step
        val once = { runs.also { runs = {} }() }
        when (moment) {
            Moment.AtTheQuestion -> knows = { TxSeen.NOT_KNOWN.also { once() } }
            Moment.AfterTheAnswer -> onClock = { once() }
        }
    }

    /** The two wallets of one key, first the one that posted, and each of the pairs of one that clears and one that acts, the same wallet included. */
    private fun eachPair(check: (clears: PayingWallet, acts: PayingWallet, moment: Moment, where: String) -> Unit) {
        for (clearsFirst in listOf(true, false)) for (same in listOf(false, true)) for (phonePosts in listOf(true, false)) for (moment in Moment.entries) {
            val two = twoOfOneKey().let { if (phonePosts) it else it.reversed() }
            two[0].paysUnknown()
            two[1].reads()
            assertEquals(two[0].guard, two[1].guard)
            val clears = if (clearsFirst) two[0] else two[1]
            val acts = if (same) clears else two.first { it !== clears }
            acts.answer = POST_UNKNOWN
            check(clears, acts, moment, "${two[0]} posted, $clears clears, $acts acts, $moment")
        }
    }

    // The nodes' word is older than those bytes on their way, so it says nothing about them.
    @Test
    fun aRepostThatBeginsWhileTheNodesAreAskedKeepsTheGuard() = eachPair { clears, acts, moment, where ->
        val before = acts.posted.size
        clears.at(moment) { assertEquals(Repost.Unknown, acts.reposts(), where) }
        assertEquals(ClearAnswer.NotAsked, clears.clearGuard(), where)
        assertEquals(1, acts.posted.size - before, "$where: it posted")
        assertEquals(text, clears.file.text, "$where: the file")
        assertEquals(FIRST_TX.txid, assertIs<UnconfirmedSend>(clears.guard, where).txid)
        assertEquals(ClearAnswer.Cleared, clears.clearGuard(), "$where: a question from after that post")
    }

    @Test
    fun aClearThatStartsWhileARepostRunsAsksNobodyAndKeepsTheGuard() = eachPair { clears, acts, _, where ->
        val questions = clears.asked.size
        acts.answer = { txid ->
            assertEquals(ClearAnswer.NotAsked, clears.clearGuard(), where)
            POST_UNKNOWN(txid)
        }
        assertEquals(Repost.Unknown, acts.reposts(), where)
        assertEquals(questions, clears.asked.size, where)
        assertEquals(text, clears.file.text, where)
    }

    // The bytes left the phone with the guard, so there is nothing to post for a wallet that still shows it.
    @Test
    fun aRepostAfterTheClearPostsNothing() = eachPair { clears, acts, _, where ->
        val before = acts.posted.size
        val guard = assertIs<UnconfirmedSend>(acts.guard)
        assertEquals(ClearAnswer.Cleared, clears.clearGuard(), where)
        val again = runBlocking { if (acts is PayingPhoneWallet) acts.chain.repost(guard) else (acts as PayingDeviceWallet).chain.repost(guard) }
        assertEquals(Repost.Failed, again, where)
        assertEquals(before, acts.posted.size, where)
        assertEquals(unseenLine(clears.guardKey, 1_000L, FIRST_TX.txid), clears.file.text, where)
    }

    // A read finds the payment and takes it off the form meanwhile. Whatever the clear then answers, nothing may bring the payment back.
    @Test
    fun aReadThatFindsThePaymentWhileTheNodesAreAskedWins() = eachPair { clears, acts, moment, where ->
        val posted = clears.posted + acts.posted
        clears.at(moment) {
            acts.listed = listing(FIRST_TX)
            acts.reads()
        }
        clears.clearGuard()
        assertNull(clears.file.text, "$where: nothing is remembered of a payment that a read found")
        assertEquals(FIRST_TX.txid, clears.form.found?.txid, "$where: the page names it")
        assertEquals(listOf<Any>("", "", 0L, false), clears.typed(), where)
        assertFalse(clears.signs(SECOND_TX) && clears.posts(), where)
        assertEquals(posted, clears.posted + (acts.posted.takeIf { acts !== clears } ?: clears.posted), "$where: paid once")
    }

    @Test
    fun twoClearsAtOnceDropTheGuardOnceAndRememberItOnce() = eachPair { clears, acts, moment, where ->
        clears.at(moment) { assertEquals(ClearAnswer.Cleared, acts.clearGuard(), where) }
        clears.clearGuard()
        assertEquals(unseenLine(clears.guardKey, 1_000L, FIRST_TX.txid), clears.file.text, where)
        assertNull(clears.guard, where)
    }

    /** While one wallet's payment asks about the cleared one, the other wallet of the key pays, or clears a payment of its own. */
    @Test
    fun aPaymentThatTheOtherWalletMadeWhileTheNodesWereAskedStopsThisOne() {
        for (alsoCleared in listOf(false, true)) for (phonePays in listOf(true, false)) {
            val wallets = twoOfOneKey()
            val pays = wallets.first { (it is PayingPhoneWallet) == phonePays }
            val other = wallets.first { it !== pays }
            val where = "$pays asks, $other paid meanwhile, cleared $alsoCleared"
            assertEquals(ClearAnswer.Cleared, pays.paysUnknown().clearGuard())
            other.reads()
            pays.fills(OTHER_PAYEE, 55_000L)
            assertTrue(pays.signs(SECOND_TX), where)
            other.fills(OTHER_PAYEE, 55_000L)
            assertTrue(other.signs(third), where)
            other.answer = POST_UNKNOWN
            var asked = false
            pays.knows = {
                if (!asked) {
                    asked = true
                    assertFalse(other.posts(), "$where: its outcome is unknown")
                    if (alsoCleared) assertEquals(ClearAnswer.Cleared, other.clearGuard(), where)
                }
                TxSeen.NOT_KNOWN
            }
            assertFalse(pays.posts(), where)
            assertEquals(listOf(FIRST_TX.txid), pays.posted, "$where: only the first payment ever left this one")
            assertEquals(listOf(third.txid), other.posted, where)
            assertEquals(if (alsoCleared) EARLIER_NOT_ASKED else EARLIER_UNSETTLED, pays.line, where)
            if (alsoCleared && pays is PayingDeviceWallet) assertTrue(pays.ready, "$where: the device's signature stays for the next try")
        }
    }

    // One of the two finds the cleared payment for both, because they ask over one file and one form.
    @Test
    fun aClearedPaymentThatOneWalletWasToldOfStopsWhatTheOtherSigned() {
        for (phoneTold in listOf(true, false)) {
            val wallets = twoOfOneKey()
            val told = wallets.first { (it is PayingPhoneWallet) == phoneTold }
            val other = wallets.first { it !== told }
            assertEquals(ClearAnswer.Cleared, told.paysUnknown().clearGuard())
            other.reads()
            assertTrue(told.signs(SECOND_TX) && other.signs(third))
            told.knows = { TxSeen.UNCONFIRMED }
            assertFalse(told.posts(), "$told")
            assertFalse(other.posts(), "$other holds a payment that no form asks for")
            assertEquals(listOf(FIRST_TX.txid) to emptyList(), told.posted to other.posted)
            assertEquals(FIRST_TX.txid, other.form.found?.txid)
        }
    }

    /** Leaving the page and closing the confirm both cancel the question. Whatever the nodes then say changes nothing. */
    @Test
    fun aClearTheUserLeftDropsNothingWhateverTheNodesSayLater() {
        for (answersFirst in listOf(false, true)) for (seen in listOf(TxSeen.NOT_KNOWN, TxSeen.UNCONFIRMED, TxSeen.IN_BLOCK)) for (wallet in everyPayer()) runBlocking {
            val where = "$wallet, $seen, the answer came ${if (answersFirst) "before" else "after"} the clear had ended"
            wallet.paysUnknown()
            val before = wallet.file.text
            val typed = wallet.typed()
            val begun = CompletableDeferred<Unit>()
            val answer = CompletableDeferred<Unit>()
            wallet.knows = {
                begun.complete(Unit)
                runBlocking { answer.awaitSoon() }
                seen
            }
            val clear = launch(Dispatchers.Default) { wallet.asksToClear() }
            begun.awaitSoon()
            clear.cancel()
            if (!answersFirst) clear.join() // it leaves at once, though the node has not answered
            answer.complete(Unit)
            clear.join()
            assertEquals(before, wallet.file.text, where)
            wallet.knows = { TxSeen.NOT_KNOWN }
            if (wallet is PayingVault) assertNull(wallet.send.busy, "$where: the send is free")
            assertEquals(before, wallet.file.text, where)
            assertEquals(typed, wallet.typed(), where)
            assertNull(wallet.form.found, where)
            assertNotNull(wallet.guard, where)
            assertEquals(Repost.Out, wallet.reposts(), "$where: the bytes can still go")
        }
    }

    @Test
    fun aPostTheUserLeftWhileTheNodesAreAskedPostsNothing() {
        for (seen in listOf(TxSeen.NOT_KNOWN, TxSeen.UNCONFIRMED)) for (wallet in oneKeyPayers()) runBlocking {
            val where = "$wallet, $seen"
            assertEquals(ClearAnswer.Cleared, wallet.paysUnknown().clearGuard(), where)
            assertTrue(wallet.review() && wallet.also { it.signsNext(SECOND_TX) }.sign(), where)
            val begun = CompletableDeferred<Unit>()
            val answer = CompletableDeferred<Unit>()
            wallet.knows = {
                begun.complete(Unit)
                runBlocking { answer.awaitSoon() }
                seen
            }
            val post = launch(Dispatchers.Default) { wallet.post() }
            begun.awaitSoon()
            post.cancel()
            answer.complete(Unit)
            post.join()
            assertEquals(listOf(FIRST_TX.txid), wallet.posted, "$where: nothing left the phone")
            wallet.knows = { TxSeen.UNCONFIRMED }
            assertFalse(wallet.signs(SECOND_TX) && wallet.posts(), "$where: the next try asks again")
            assertEquals(listOf(FIRST_TX.txid), wallet.posted, where)
        }
    }

    // The device's screen was left while the nodes were asked, which lets the signed payment go.
    @Test
    fun aDevicePaymentLetGoWhileTheNodesAreAskedIsNotPosted() {
        val wallet = PayingDeviceWallet().paysUnknown() as PayingDeviceWallet
        assertEquals(ClearAnswer.Cleared, wallet.clearGuard())
        assertTrue(wallet.signs(SECOND_TX))
        wallet.knows = { TxSeen.NOT_KNOWN.also { wallet.chain.dropPayment() } }
        assertFalse(wallet.posts())
        assertEquals(listOf(FIRST_TX.txid), wallet.posted)
        assertNull(wallet.guard)
        assertNull(wallet.line)
    }

    private suspend fun PayingWallet.asksToClear(): ClearAnswer = when (this) {
        is PayingPhoneWallet -> chain.clearUnconfirmedSend(assertNotNull(guard), form)
        is PayingDeviceWallet -> chain.clearUnconfirmedSend(assertNotNull(guard), form)
        else -> (this as PayingVault).send.clearGuard()
    }

    /** A several-key send in the middle of a clear, which holds it: every other step is refused and leaves nothing behind. */
    @Test
    fun aSeveralKeySendRefusesEveryOtherStepWhileItsClearAsksAndIsFreeAfterEveryEnd() = runBlocking {
        val ends = mapOf<ClearAnswer, () -> TxSeen>(
            ClearAnswer.Cleared to { TxSeen.NOT_KNOWN },
            ClearAnswer.Out(FIRST_TX.txid) to { TxSeen.UNCONFIRMED },
            ClearAnswer.NotAsked to { error("no connection") },
        )
        for ((end, node) in ends) {
            val wallet = PayingVault().paysUnknown() as PayingVault
            val send = wallet.send
            val begun = CompletableDeferred<Unit>()
            val answer = CompletableDeferred<Unit>()
            wallet.knows = {
                begun.complete(Unit)
                runBlocking { answer.awaitSoon() }
                node()
            }
            val clear = async(Dispatchers.Default) { send.clearGuard() }
            begun.awaitSoon()
            assertEquals(VaultBusy.Asking, send.busy)
            assertTrue(send.mayLeave, "Back and รับ may go")
            val file = wallet.file.text
            val signedBefore = send.signedFingerprints
            wallet.onWords = { error("the core signs nothing") }
            assertEquals(ClearAnswer.NotAsked, send.clearGuard(), "a second tap")
            assertEquals(Repost.Failed, send.repostGuarded(), "a repost")
            assertFalse(send.prepare(), "ตรวจสอบ")
            assertFalse(send.broadcast(), "ส่งธุรกรรม")
            assertFalse(send.sign(wallet.words(0)) { true }, "a phone key")
            assertFalse(send.signOnDevice(wallet.device, JADE_FOUND, NO_CODES, NO_STEPS), "a device")
            send.load() // 5.1 opened on another send of the wallet
            assertEquals(VaultBusy.Asking, send.busy, "the clear still holds the send")
            assertEquals(signedBefore, send.signedFingerprints)
            assertEquals(file, wallet.file.text)
            assertEquals(listOf(FIRST_TX.txid), wallet.posted)
            answer.complete(Unit)
            assertEquals(end, clear.await())
            assertNull(send.busy, "free after $end")
            assertTrue(send.mayLeave)
        }
    }

    // Back from 5.1 cancels the question, and the user opens Send anew before the node ever answers.
    @Test
    fun aSeveralKeySendOpenedAnewAfterACancelledClearStillHoldsTheGuard() = runBlocking {
        val wallet = PayingVault().paysUnknown() as PayingVault
        val begun = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<Unit>()
        wallet.knows = {
            begun.complete(Unit)
            runBlocking { answer.awaitSoon() }
            TxSeen.NOT_KNOWN
        }
        val old = wallet.send
        val clear = launch(Dispatchers.Default) { old.clearGuard() }
        begun.awaitSoon()
        clear.cancelAndJoin()
        wallet.opensSend()
        answer.complete(Unit)
        assertNull(old.busy)
        assertEquals(FIRST_TX.txid, assertIs<UnconfirmedSend>(wallet.guard).txid)
        wallet.fills()
        assertFalse(wallet.review(), "and it still stops a payment")
        assertEquals(EARLIER_UNSETTLED, wallet.line)
    }

    // The chain has a transaction then that no node was asked about, so the guard that names it stays.
    @Test
    fun aCancelThatTakesTheGuardsPlaceWhileTheNodesAreAskedStays() {
        for (moment in Moment.entries) {
            val wallet = PayingPhoneWallet().paysUnknown() as PayingPhoneWallet
            wallet.answer = POST_UNKNOWN
            assertTrue(wallet.chain.prepareReplacementNow(Replacement.Cancel, 20))
            wallet.at(moment) { assertEquals(Repost.Unknown, wallet.chain.postReplacementNow()) }
            wallet.clearGuard()
            val held = assertIs<UnconfirmedSend>(wallet.guard, "$moment: the wallet shows the cancel's guard")
            assertEquals(CANCEL_TX.txid to listOf(FIRST_TX.txid), held.txid to held.replaces)
            assertEquals(held, wallet.file.guardOf(wallet.guardKey))
            assertFalse("unseen" in wallet.file.text.orEmpty(), "$moment: nothing is remembered as cleared")
            assertFalse(wallet.signs(SECOND_TX), "$moment: and no payment starts")
        }
    }

    /** The post's answer was lost, and the node took the bytes after it said that it knows nothing of them. */
    @Test
    fun aPaymentANodeTakesOnlyAfterItsNoIsFoundBeforeTheNextOneGoes() {
        for (wallet in everyPayer()) {
            var arrived = false
            wallet.knows = { if (arrived) TxSeen.UNCONFIRMED else TxSeen.NOT_KNOWN.also { arrived = true } }
            wallet.paysUnknown()
            assertEquals(ClearAnswer.Cleared, wallet.clearGuard(), "$wallet: the node knew nothing yet")
            assertTrue(wallet.signs(SECOND_TX), "$wallet")
            assertFalse(wallet.posts(), "$wallet: the second payment")
            assertEquals(listOf(FIRST_TX.txid), wallet.posted, "$wallet: paid once")
            assertEquals(FIRST_TX.txid, wallet.form.found?.txid, "$wallet")
        }
    }

    // A post whose guard is on the phone always goes: the look before it reads the same file the claim wrote.
    @Test
    fun aPostWithItsGuardOnThePhoneIsNeverRefused() {
        val other = "0badc0de $OTHER_SIGNED_TXID 1000 $OTHER_SIGNED_HEX\n"
        val beside = listOf("", other, unseenLine("0badc0de", 1_000L, OTHER_SIGNED_TXID))
        for (kind in everyPayer().indices) for (text in beside + "* damaged\n") {
            val wallet = everyPayer()[kind]
            wallet.file.text = if (text.startsWith("*")) "$text${wallet.guardKey} cleared\n${if (wallet is PayingVault) "" else "$TEST_CHECK cleared\n${PUBLIC_JADE_WALLET.fingerprint} cleared\n"}" else text
            val before = wallet.file.text
            wallet.opensSend()
            wallet.reads()
            wallet.fills()
            wallet.answer = { txid ->
                assertEquals(txid, assertIs<UnconfirmedSend>(wallet.file.guardOf(wallet.guardKey)).txid)
                POST_OUT(txid)
            }
            assertTrue(wallet.signs() && wallet.posts(), "$wallet over '$text': ${wallet.line}")
            assertEquals(before?.ifEmpty { null }, wallet.file.text, "$wallet over '$text'")
        }
    }

    // The look right before the post is the first read after the claim's write. Without a guard on the phone the post must not go, and one that the
    // phone cannot read then may be gone. A payment that never left the phone may leave its guard there, which costs its user a clear and no coins.
    @Test
    fun aPostWhoseGuardThePhoneCannotSeeRightBeforeItIsNotMade() {
        val losses = mapOf<String, FakePlainFile.() -> Unit>(
            "the line is gone" to { text = null },
            "unreadable once" to {
                unreadable = true
                onRead = { unreadable = false }
            },
            "unreadable from then on" to { unreadable = true },
        )
        for ((loss, happens) in losses) for (wallet in everyPayer()) {
            wallet.fills()
            assertTrue(wallet.signs(), "$wallet, $loss")
            wallet.file.onWritten = {
                wallet.file.onWritten = {}
                wallet.file.happens()
            }
            assertFalse(wallet.posts(), "$wallet, $loss")
            wallet.file.onRead = {}
            wallet.file.unreadable = false
            assertEquals(emptyList(), wallet.posted, "$wallet, $loss: nothing left the phone")
            assertEquals(GUARD_NOT_SAVED, wallet.line, "$wallet, $loss")
            if (loss != "unreadable from then on") assertNull(wallet.file.text, "$wallet, $loss: and nothing says that it may have")

            wallet.opensSend()
            wallet.reads()
            if (wallet.guard != null) assertEquals(ClearAnswer.Cleared, wallet.clearGuard(), "$wallet, $loss")
            wallet.fills()
            assertTrue(wallet.signs(SECOND_TX) && wallet.posts(), "$wallet, $loss: the next one goes, ${wallet.line}")
        }
    }

    @Test
    fun aNodeThatRefusesTheBytesOfAClearedPaymentIsNotAWordOnWhetherItIsOut() {
        for (wallet in everyPayer()) {
            wallet.paysUnknown()
            wallet.answer = POST_REFUSED
            assertEquals(Repost.Refused, wallet.reposts(), "$wallet")
            wallet.knows = { throw MobileSignerException.InvalidPsbtJson("invalid PSBT json: esplora get: status code 500") }
            assertEquals(ClearAnswer.NotAsked, wallet.clearGuard(), "$wallet")
            assertNotNull(wallet.guard, "$wallet")
        }
    }
}

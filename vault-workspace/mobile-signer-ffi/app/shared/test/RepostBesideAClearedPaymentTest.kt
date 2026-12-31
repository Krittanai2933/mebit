package com.mebit.app.data

import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.TxSeen
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

private val SILENT: (String) -> TxSeen = { error("esplora get: no connection") }

/** Nodes that say [seen] of [txid] and know no other transaction. */
private fun only(txid: String, seen: TxSeen): (String) -> TxSeen = { if (it == txid) seen else TxSeen.NOT_KNOWN }

/**
 * The user cleared a payment that no node knew, paid again, and that post got no answer either. The guard on the phone is then the second payment's
 * and says nothing of the first, so before the second one's own bytes go again, or a fee bump of it goes, the nodes are asked about the first. Both
 * out is paid twice.
 */
class RepostBesideAClearedPaymentTest {
    private val third = relocked(5).let { (txid, hex) -> SignedTx(txid, hex) }
    private val isOut = Repost.Stopped("รายการที่ล้างสถานะไปก่อนหน้านี้ส่งออกไปแล้ว จึงไม่ส่งรายการนี้ซ้ำ ถ้าเป็นคนละรายการ กด \"ตรวจแล้วว่ายังไม่ออก ส่งใหม่ได้\" แล้วส่งใหม่", FIRST_TX.txid)
    private val notAsked = Repost.Stopped("ยังถามโหนดไม่ได้ว่ารายการที่ล้างสถานะไปก่อนหน้านี้ออกไปแล้วหรือยัง จึงยังส่งรายการนี้อีกครั้งไม่ได้ ลองใหม่ หรือเปลี่ยนโหนดในหน้าตั้งค่า")
    private val waits =
        "โหนดเห็นรายการที่ล้างสถานะไปก่อนหน้านี้แล้ว รอยืนยันในบล็อก ระหว่างนี้ยังส่งรายการนี้อีกครั้งไม่ได้ ถ้ารอนานแล้วยังไม่ยืนยัน ลองเปลี่ยนโหนดในหน้าตั้งค่า"

    /** What the second payment asks for. The same payment typed again is the one that a second copy of hurts most. */
    private val seconds = listOf("the same payment" to (FIRST_PAYEE to PAID_SATS), "another payment" to (OTHER_PAYEE to 55_000L))

    /** Where the app was closed and opened again between the first payment and the repost of the second. */
    private val runs = listOf<Pair<String, (PayingWallet, Pair<String, Long>) -> PayingWallet>>(
        "all in one run" to { it, second -> it.paysUnknown().clears().paysUnknownAgain(second) },
        "the clear in an earlier run" to { it, second -> it.paysUnknown().clears().restarted().paysUnknownAgain(second) },
        "both payments in an earlier run" to { it, second -> it.paysUnknown().clears().paysUnknownAgain(second).restarted() },
    )

    private fun PayingWallet.clears() = apply { assertEquals(ClearAnswer.Cleared, clearGuard(), "$this: the clear") }

    private fun PayingWallet.restarted() = nextRun().apply { opensSend() }

    private fun PayingWallet.paysUnknownAgain(second: Pair<String, Long>) = apply {
        fills(second.first, second.second)
        assertTrue(signs(SECOND_TX), "$this: signed")
        answer = POST_UNKNOWN
        assertFalse(posts(), "$this: the second post got no answer")
        answer = POST_OUT
    }

    /** The guard file once [SECOND_TX] waits beside the cleared [FIRST_TX]. */
    private fun both(wallet: PayingWallet) = "${wallet.guardKey} ${SECOND_TX.txid} 1000 ${SECOND_TX.hex}\n" + unseenLine(wallet.guardKey, 1_000L, FIRST_TX.txid)

    private fun eachKind(check: PayingWallet.(where: String) -> Unit) {
        for (kind in everyPayer().indices) for ((how, comes) in runs) for ((what, second) in seconds) {
            val wallet = comes(everyPayer()[kind], second)
            val where = "$wallet, $how, $what"
            assertEquals(both(wallet), wallet.file.text, where)
            assertEquals(SECOND_TX.txid, assertIs<UnconfirmedSend>(wallet.guard, where).txid, where)
            wallet.check(where)
        }
    }

    /** What a stopped repost may not change: the phone, the form, the signatures, the wallet's own line and what left the phone. */
    private fun PayingWallet.left(): List<Any?> = listOf(file.text, typed(), form.found, ready, line, posted, (guard as? UnconfirmedSend)?.txid)

    @Test
    fun theBytesOfTheSecondPaymentStayWhileTheClearedOneIsOutOrNobodyCanSay() {
        val cases = listOf(
            Triple("in a mempool", only(FIRST_TX.txid, TxSeen.UNCONFIRMED), isOut),
            Triple("in a block", only(FIRST_TX.txid, TxSeen.IN_BLOCK), isOut),
            Triple("no node answers", SILENT, notAsked),
        )
        for ((seen, says, end) in cases) eachKind { kind ->
            val where = "$kind, the first one $seen"
            val before = left()
            val questions = asked.size
            knows = says
            repeat(3) {
                assertEquals<Repost>(end, reposts(), "$where, tap ${it + 1}")
                assertEquals(before, left(), "$where, tap ${it + 1}")
                if (it == 0) assertEquals(listOf(FIRST_TX.txid), asked.drop(questions), "$where: who was asked about")
            }
        }
    }

    @Test
    fun theBytesGoOnceTheNodesKnowNothingOfTheClearedPaymentAndItStaysRemembered() = eachKind { where ->
        val before = posted
        val questions = asked.size
        knows = SILENT
        assertEquals<Repost>(notAsked, reposts(), where)
        knows = { TxSeen.NOT_KNOWN }
        answer = POST_UNKNOWN
        assertEquals(Repost.Unknown, reposts(), where)
        answer = POST_REFUSED
        assertEquals(Repost.Refused, reposts(), where)
        assertEquals(both(this), file.text, where)
        answer = POST_OUT
        assertEquals(Repost.Out, reposts(), where)
        assertEquals(before + List(3) { SECOND_TX.txid }, posted, where)
        assertEquals(List(4) { FIRST_TX.txid }, asked.drop(questions), "$where: asked before each")
        assertNull(guard, where)
        assertEquals(unseenLine(guardKey, 1_000L, FIRST_TX.txid), file.text, "$where: the first one may still come")
    }

    // The payment that the node once showed is out. A node that lost it since, or another one, does not take that back.
    @Test
    fun aClearedPaymentThatWasSeenOutGoesOnStoppingTheSecondOneWhateverTheNodesSayLater() = eachKind { where ->
        knows = only(FIRST_TX.txid, TxSeen.UNCONFIRMED)
        assertEquals<Repost>(isOut, reposts(), where)
        val before = left()
        for ((later, says) in listOf("404" to { _: String -> TxSeen.NOT_KNOWN }, "no answer" to SILENT)) {
            knows = says
            assertEquals<Repost>(isOut, reposts(), "$where, then $later")
            assertEquals(before, left(), "$where, then $later")
        }
    }

    // A chain that holds a cancel is settled by a block alone, and so is a payment kept for the whole key.
    @Test
    fun aClearedChainThatWaitsForItsBlockSaysToWaitAndNamesTheOneTheNodesKnow() {
        for (kind in everyPayer().indices) for ((known, name) in listOf(FIRST_TX to "the payment", CANCEL_TX to "its cancel")) {
            val before = everyPayer()[kind]
            before.file.text = "${before.guardKey} ${SECOND_TX.txid} 1000 ${SECOND_TX.hex}\n" + unseenLine(before.guardKey, 1_000L, FIRST_TX.txid, CANCEL_TX.txid, cancel = true)
            val wallet = before.restarted()
            val where = "$wallet, a node knows $name"
            val left = wallet.left()
            wallet.knows = only(known.txid, TxSeen.UNCONFIRMED)
            repeat(2) { assertEquals<Repost>(Repost.Stopped(waits, known.txid), wallet.reposts(), where) }
            assertEquals(left, wallet.left(), where)
            assertEquals(setOf(FIRST_TX.txid, CANCEL_TX.txid), wallet.asked.toSet(), where)
            // It only waits, so a node that lost it lets the bytes go, and one that holds it in a block does not.
            wallet.knows = only(known.txid, TxSeen.IN_BLOCK)
            assertEquals<Repost>(isOut.copy(txid = known.txid), wallet.reposts(), where)
            assertEquals(left, wallet.left(), where)
        }
    }

    // One of the two clears the key's older guard. It may have been the payment of either, so it stops the bytes of both.
    @Test
    fun aClearedPaymentOfTheWholeKeyStopsTheSecondOneInEveryWalletOfThatKey() {
        val phone = phoneWallet()
        val taproot = PUBLIC_JADE_WALLET.copy(fingerprint = phone.fingerprint, addressType = AddressType.TAPROOT)
        for ((seen, end) in listOf(TxSeen.UNCONFIRMED to Repost.Stopped(waits, FIRST_TX.txid), TxSeen.IN_BLOCK to isOut)) {
            val file = FakePlainFile()
            file.text = "${phone.guardKey} ${SECOND_TX.txid} 1000 ${SECOND_TX.hex}\n${taproot.guardKey} ${third.txid} 1000 ${third.hex}\n" + unseenLine(phone.fingerprint, 1_000L, FIRST_TX.txid)
            val text = file.text
            val payments = PendingPayments(file)
            val wallets = listOf(PayingPhoneWallet(file, payments), PayingDeviceWallet(file, payments, taproot))
            for ((says, stop) in listOf(SILENT to notAsked, only(FIRST_TX.txid, seen) to end)) for (wallet in wallets) {
                val where = "$wallet, $seen"
                assertEquals(if (wallet is PayingPhoneWallet) SECOND_TX.txid else third.txid, assertIs<UnconfirmedSend>(wallet.guard, where).txid)
                wallet.knows = says
                assertEquals<Repost>(stop, wallet.reposts(), where)
                assertEquals(emptyList<String>() to text, wallet.posted to file.text, where)
            }
        }
    }

    // The user reads that the first one is out, checks that the second is another payment, clears it as the line says, and pays it anew.
    @Test
    fun afterTheStopTheSecondOneIsClearedAndTheNextPaymentTellsOfTheFirstOnceAndThenGoes() = eachKind { where ->
        val before = posted
        knows = only(FIRST_TX.txid, TxSeen.UNCONFIRMED)
        assertEquals<Repost>(isOut, reposts(), where)
        clock += UNCONFIRMED_CLEAR_OFFER_SECONDS
        assertEquals(ClearAnswer.Cleared, clearGuard(), "$where: no node knows the second one")
        assertNull(guard, where)
        opensSend()
        fills(OTHER_PAYEE, 44_000L)
        assertTrue(signs(third), "$where: $line")
        assertFalse(posts(), "$where: the first one is told of again")
        assertEquals(FIRST_TX.txid, form.found?.txid, where)
        assertEquals(before, posted, where)
        fills(OTHER_PAYEE, 44_000L)
        assertTrue(signs(third) && posts(), "$where: and the next try goes, $line")
        assertEquals(before + third.txid, posted, where)
        assertEquals(unseenLine(guardKey, clock, SECOND_TX.txid), file.text, "$where: the second one stays remembered")
    }

    /** A read finds the first payment while the second one's guard stands. The form that asks for the same payment loses it, and is told. */
    @Test
    fun aReadThatFoundTheClearedPaymentFirstLeavesItStoppingTheSecondOneInThisRunAndTheNext() = eachKind { where ->
        val before = posted
        listed = listing(FIRST_TX)
        reads()
        knows = only(FIRST_TX.txid, TxSeen.UNCONFIRMED)
        assertEquals(both(this), file.text, "$where: the second one still waits, so the first one is remembered, told or not")
        assertEquals<Repost>(isOut, reposts(), "$where, after a read")
        val next = restarted()
        next.knows = SILENT
        assertEquals<Repost>(notAsked, next.reposts(), "$where, in the next run")
        next.knows = only(FIRST_TX.txid, TxSeen.IN_BLOCK)
        assertEquals<Repost>(isOut, next.reposts(), "$where, in the next run")
        assertEquals(before to emptyList(), posted to next.posted, where)
        assertEquals(both(this), next.file.text, where)
    }

    /** What told of the first payment, and how the second one's guard then leaves. The first one leaves the file with it, and another wallet's lines stay. */
    @Test
    fun aClearedPaymentTheUserWasToldOfLeavesThePhoneWithTheSecondOnesGuard() {
        val ends = listOf<Pair<String, (PayingWallet) -> String>>(
            "a read finds the second one" to { wallet ->
                wallet.listed = listing(FIRST_TX) + listing(SECOND_TX)
                wallet.reads()
                ""
            },
            "a clear finds the second one" to { wallet ->
                wallet.knows = { TxSeen.UNCONFIRMED }
                assertEquals(ClearAnswer.Out(SECOND_TX.txid), wallet.clearGuard(), "$wallet")
                ""
            },
            "a clear that no node objects to" to { wallet ->
                wallet.knows = only(FIRST_TX.txid, TxSeen.UNCONFIRMED)
                assertEquals(ClearAnswer.Cleared, wallet.clearGuard(), "$wallet")
                unseenLine(wallet.guardKey, wallet.clock, SECOND_TX.txid)
            },
        )
        val others = "0badc0de ${third.txid} 1000 ${third.hex}\n" + unseenLine("0badc0de", 1_000L, relocked(7).first)
        for (kind in everyPayer().indices) for ((how, end) in ends) {
            val wallet = everyPayer()[kind].paysUnknown().clears().paysUnknownAgain(FIRST_PAYEE to PAID_SATS)
            val where = "$wallet, $how"
            wallet.listed = listing(FIRST_TX)
            wallet.reads()
            assertEquals(FIRST_TX.txid, wallet.form.found?.txid, "$where: the user was told")
            wallet.file.text = wallet.file.text + others
            val left = end(wallet)
            assertNull(wallet.guard, where)
            assertEquals((left + others).lines().sorted(), wallet.file.text.orEmpty().lines().sorted(), where)
            wallet.opensSend()
            wallet.fills(OTHER_PAYEE, 44_000L)
            wallet.knows = only(FIRST_TX.txid, TxSeen.UNCONFIRMED)
            assertTrue(wallet.signs(third) && wallet.posts(), "$where: the next payment goes without a second word of the first, ${wallet.line}")
        }
    }

    // The two can never both be out: the same transaction signed again, or a fee bump of the one that was cleared.
    @Test
    fun aClearedPaymentOfTheSameChainNeverHoldsItsOwnBytesBack() {
        val cases = listOf<Pair<String, (String) -> String>>(
            "the same transaction" to { "$it ${FIRST_TX.txid} 1000 ${FIRST_TX.hex}\n" },
            "a fee bump of it" to { "$it ${SECOND_TX.txid} 1000 ${SECOND_TX.hex} ${FIRST_TX.txid}\n" },
        )
        for (kind in everyPayer().indices) for ((what, guard) in cases) {
            val before = everyPayer()[kind]
            before.file.text = guard(before.guardKey) + unseenLine(before.guardKey, 1_000L, FIRST_TX.txid)
            val wallet = before.restarted()
            wallet.knows = { error("a node was asked about $it") }
            assertEquals(Repost.Out, wallet.reposts(), "$wallet, $what")
            assertEquals(emptyList(), wallet.asked, "$wallet, $what")
            assertNull(wallet.file.text, "$wallet, $what: it is out, so nothing is left to remember")
        }
        // The same words and the same coins sign the same transaction again.
        for (wallet in everyPayer()) {
            wallet.paysUnknown().clears().paysUnknown()
            val questions = wallet.asked.size
            wallet.knows = { TxSeen.UNCONFIRMED }
            assertEquals(Repost.Out, wallet.reposts(), "$wallet")
            assertEquals(questions, wallet.asked.size, "$wallet")
        }
    }

    // A fee bump pays the recipient as the payment it replaces does, so it is held back as that one's bytes are.
    @Test
    fun aFeeBumpIsStoppedWithTheGuardStillThePaymentsOwn() {
        val cases = listOf(
            Triple("in a mempool", only(FIRST_TX.txid, TxSeen.UNCONFIRMED), isOut),
            Triple("in a block", only(FIRST_TX.txid, TxSeen.IN_BLOCK), isOut),
            Triple("no node answers", SILENT, notAsked),
        )
        for ((seen, says, end) in cases) for ((how, comes) in runs) for ((what, second) in seconds) {
            val wallet = comes(PayingPhoneWallet(), second) as PayingPhoneWallet
            val where = "$how, $what, the first one $seen"
            wallet.knows = says
            assertTrue(wallet.chain.prepareReplacementNow(Replacement.FeeBump, 20), "$where: ${wallet.line}")
            val before = wallet.left()
            assertEquals<Repost>(end, wallet.chain.postReplacementNow(), where)
            assertEquals(before, wallet.left(), where)
            assertNull(wallet.chain.heldReplacement, "$where: the card is gone, and the next one signs anew")
            assertEquals<Repost>(end, wallet.reposts(), "$where: and the payment's own bytes stay too")

            wallet.knows = { TxSeen.NOT_KNOWN }
            assertTrue(wallet.chain.prepareReplacementNow(Replacement.FeeBump, 20), where)
            assertEquals(if (end == isOut) isOut else Repost.Out, wallet.chain.postReplacementNow(), "$where, and no node knows it later")
            assertEquals(BUMP_TX.txid in wallet.posted, end != isOut, where)
        }
    }

    /** A cancel pays this wallet alone, and held back it would leave the second payment free to go out beside the first. */
    @Test
    fun aCancelOfTheSecondPaymentAndItsRepostGoAndAskNobody() {
        for ((how, comes) in runs) {
            val wallet = comes(PayingPhoneWallet(), seconds[0].second) as PayingPhoneWallet
            val before = wallet.posted
            val questions = wallet.asked.size
            wallet.knows = { TxSeen.UNCONFIRMED }
            wallet.answer = POST_UNKNOWN
            assertTrue(wallet.chain.prepareReplacementNow(Replacement.Cancel, 20), "$how: ${wallet.line}")
            assertEquals(Repost.Unknown, wallet.chain.postReplacementNow(), how)
            wallet.answer = POST_OUT
            assertEquals(Repost.Out, wallet.reposts(), how)
            assertEquals(before + List(2) { CANCEL_TX.txid }, wallet.posted, how)
            assertEquals(questions, wallet.asked.size, "$how: nobody was asked")
            assertTrue(unseenLine(wallet.guardKey, 1_000L, FIRST_TX.txid) in wallet.file.text.orEmpty(), "$how: the first one stays remembered: ${wallet.file.text}")

            // A block takes the cancel, and the payment after that is told of the first one.
            wallet.listed = listing(CANCEL_TX, confirmations = 1u, proven = true)
            wallet.reads()
            assertNull(wallet.guard, how)
            wallet.opensSend()
            wallet.fills()
            assertTrue(wallet.signs(third), how)
            assertFalse(wallet.posts(), how)
            assertEquals(FIRST_TX.txid, wallet.form.found?.txid, how)
        }
    }

    // The answer about the first payment is late, and by then a read knows more of the second.
    @Test
    fun aReadThatFindsTheSecondPaymentDuringTheQuestionSaysThatItIsOut() {
        for (alsoFirst in listOf(false, true)) eachKind { where ->
            var began = false
            val before = posted
            knows = { txid ->
                if (!began) {
                    began = true
                    listed = listing(SECOND_TX)
                    reads()
                }
                if (alsoFirst && txid == FIRST_TX.txid) TxSeen.UNCONFIRMED else TxSeen.NOT_KNOWN
            }
            val end = reposts()
            assertTrue(end == Repost.Out || end == Repost.Found, "$where, the first out too $alsoFirst: $end")
            assertNull(guard, where)
            assertFalse(SECOND_TX.txid in file.text.orEmpty(), "$where: ${file.text}")
            assertEquals(before, posted, "$where: nothing more left the phone")
        }
    }

    // Another wallet of the key, or another page of the same several-key wallet, clears the second payment while the nodes are asked about the first.
    @Test
    fun aSecondPaymentClearedDuringTheQuestionIsNotPosted() {
        val file = FakePlainFile()
        val ofOneVault = PendingPayments(file).let { payments -> List(2) { PayingVault(file, payments) } }
        for ((asks, clears) in listOf(twoOfOneKey(), twoOfOneKey().reversed(), ofOneVault)) {
            asks.paysUnknown().clears().paysUnknownAgain(OTHER_PAYEE to 55_000L)
            clears.opensSend()
            clears.reads()
            val where = "$asks asks, $clears clears"
            assertEquals(SECOND_TX.txid, assertIs<UnconfirmedSend>(clears.guard, where).txid)
            val before = asks.posted
            asks.knows = {
                asks.knows = { TxSeen.NOT_KNOWN }
                assertEquals(ClearAnswer.Cleared, clears.clearGuard(), where)
                TxSeen.NOT_KNOWN
            }
            assertEquals(Repost.Failed, asks.reposts(), where)
            assertEquals(before to emptyList(), asks.posted to clears.posted, where)
            assertEquals(unseenLine(asks.guardKey, 1_000L, FIRST_TX.txid) + unseenLine(asks.guardKey, 1_000L, SECOND_TX.txid), asks.file.text, where)
        }
    }

    // The review's own button posts the same signed bytes too, once the first try got no answer.
    @Test
    fun theReviewOfASeveralKeyWalletStopsTheSameBytesAndKeepsItsSignatures() {
        for ((what, second) in seconds) {
            val wallet = PayingVault().paysUnknown().clears().paysUnknownAgain(second) as PayingVault
            val send = wallet.send
            val signed = send.signedFingerprints
            assertTrue(send.readyToBroadcast(), what)
            val before = Triple(wallet.posted, wallet.file.text, wallet.typed())
            fun kept(line: String, txid: String?) {
                assertFalse(send.broadcast(), what)
                assertEquals(line to txid, send.lastError to send.lastErrorTxid, what)
                assertEquals(before, Triple(wallet.posted, wallet.file.text, wallet.typed()), "$what, $line")
                assertEquals(signed to true, send.signedFingerprints to send.readyToBroadcast(), "$what, $line")
                assertEquals(SECOND_TX.txid, assertIs<UnconfirmedSend>(send.guard).txid, "$what, $line")
                assertNull(send.busy)
                assertNull(send.repostedTxid)
            }
            wallet.knows = SILENT
            kept(notAsked.line, null)
            wallet.knows = only(FIRST_TX.txid, TxSeen.UNCONFIRMED)
            kept(isOut.line, FIRST_TX.txid)
            // 5.1 opens under the same guard, and its own refusal names no other payment.
            assertFalse(send.prepare(), what)
            assertEquals(EARLIER_UNSETTLED to null, send.lastError to send.lastErrorTxid, what)
            wallet.knows = SILENT
            kept(isOut.line, FIRST_TX.txid)
        }
        val wallet = PayingVault().paysUnknown().clears().paysUnknownAgain(seconds[1].second) as PayingVault
        wallet.knows = { TxSeen.NOT_KNOWN }
        assertTrue(wallet.send.broadcast(), "no node knows the first one, so the same bytes go")
        assertEquals(listOf(FIRST_TX.txid, SECOND_TX.txid, SECOND_TX.txid), wallet.posted)
        assertNull(wallet.send.lastErrorTxid)
    }

    @Test
    fun withNothingClearedNobodyIsAskedBeforeARepostAFeeBumpOrTheSameBytesOnTheReview() {
        for (wallet in everyPayer()) {
            wallet.knows = { error("a node was asked about $it") }
            wallet.paysUnknown()
            wallet.answer = POST_UNKNOWN
            assertEquals(Repost.Unknown, wallet.reposts(), "$wallet")
            if (wallet is PayingVault) assertFalse(wallet.posts(), "$wallet: the review posts the same bytes")
            if (wallet is PayingPhoneWallet) {
                assertTrue(wallet.chain.prepareReplacementNow(Replacement.FeeBump, 20))
                assertEquals(Repost.Unknown, wallet.chain.postReplacementNow())
            }
            assertEquals(emptyList(), wallet.asked, "$wallet")
            assertEquals(3 - (if (wallet is PayingDeviceWallet) 1 else 0), wallet.posted.size, "$wallet: ${wallet.posted}")
        }
    }

    /** Lines of many cleared payments, the oldest first. */
    private fun many(guardKey: String) = (1..MANY).joinToString("") { unseenLine(guardKey, 1_000L, relocked(0x30 + it).first) }

    // One after another these would hold "กำลังส่ง…" for the sum of all of them.
    @Test
    fun manyClearedPaymentsTakeAsLongAsTheSlowestOfThem() {
        val each = 0.4.seconds
        val calls = listOf<Pair<String, (PayingWallet) -> Unit>>(
            "a repost" to { wallet -> assertEquals(Repost.Out, wallet.reposts(), "$wallet") },
            "a first post" to { wallet ->
                wallet.fills()
                assertTrue(wallet.signs(FIRST_TX) && wallet.posts(), "$wallet: ${wallet.line}")
            },
        )
        for (kind in everyPayer().indices) for ((what, call) in calls) {
            val before = everyPayer()[kind]
            before.file.text = (if (what == "a repost") "${before.guardKey} ${SECOND_TX.txid} 1000 ${SECOND_TX.hex}\n" else "") + many(before.guardKey)
            val wallet = before.restarted()
            wallet.knows = {
                runBlocking { delay(each) }
                TxSeen.NOT_KNOWN
            }
            val took = measureTime { call(wallet) }
            assertEquals((1..MANY).map { relocked(0x30 + it).first }.sorted(), wallet.asked.sorted(), "$wallet, $what")
            assertTrue(took < each * MANY / 2, "$wallet, $what: $took")
        }
    }

    // Each of many has to be answered for. One that nobody could say, or that a node knows, is never lost among the others.
    @Test
    fun oneSilentOrKnownPaymentAmongManyIsNeverReadAsUnknownToAllNodes() {
        val txids = (1..MANY).map { relocked(0x30 + it).first }
        for (kind in everyPayer().indices) for (at in txids.indices) {
            val before = everyPayer()[kind]
            before.file.text = "${before.guardKey} ${SECOND_TX.txid} 1000 ${SECOND_TX.hex}\n" + many(before.guardKey)
            val wallet = before.restarted()
            val where = "$wallet, number ${at + 1}"
            wallet.knows = { if (it == txids[at]) SILENT(it) else TxSeen.NOT_KNOWN }
            assertEquals<Repost>(notAsked, wallet.reposts(), where)
            // One that is out says more than the others that no node could answer for.
            wallet.knows = { if (it == txids[at]) TxSeen.UNCONFIRMED else SILENT(it) }
            assertEquals<Repost>(isOut.copy(txid = txids[at]), wallet.reposts(), where)
            assertEquals(emptyList(), wallet.posted, where)
            assertNotNull(wallet.guard, where)
        }
    }

    private companion object {
        const val MANY = 8
    }
}

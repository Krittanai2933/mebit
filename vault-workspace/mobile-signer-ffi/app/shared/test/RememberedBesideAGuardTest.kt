package com.mebit.app.data

import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.TxSeen
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val TWO_WEEKS = 14 * 24 * 3600L
private const val STRANGER = "0badc0de"

/** Nodes that say [seen] of the first payment and know no other transaction. */
private fun first(seen: TxSeen): (String) -> TxSeen = { if (it == FIRST_TX.txid) seen else TxSeen.NOT_KNOWN }

private val UNREACHED: (String) -> TxSeen = { error("esplora get: no connection") }

/**
 * How long the phone remembers a payment that the user cleared. It stops a new payment for 14 days, by which time a node dropped it or a block holds
 * it. It stops the bytes of a guard for as long as that guard stands, because the user can send them again on any later day, and by then a block may
 * hold the cleared one for long.
 */
class RememberedBesideAGuardTest {
    private val third = relocked(5).let { (txid, hex) -> SignedTx(txid, hex) }
    private val fourth = relocked(8).let { (txid, hex) -> SignedTx(txid, hex) }
    private val isOut = Repost.Stopped(CLEARED_IS_OUT, FIRST_TX.txid)
    private val notAsked = Repost.Stopped(CLEARED_NOT_ASKED)

    private fun line(guardKey: String) = unseenLine(guardKey, 1_000L, FIRST_TX.txid)
    private fun guardLine(guardKey: String, tx: SignedTx, at: Long = 1_000L) = "$guardKey ${tx.txid} $at ${tx.hex}\n"

    /** This wallet in the next run of the app, with the phone's clock as it was. */
    private fun PayingWallet.restarted() = nextRun().also {
        it.clock = clock
        it.opensSend()
    }

    /** Each kind of wallet with a second payment of unknown outcome beside a first one that the user cleared at 1000, in a run after both. */
    private fun waiting(): List<PayingWallet> = everyPayer().map { before ->
        before.file.text = guardLine(before.guardKey, SECOND_TX) + line(before.guardKey)
        before.restarted().apply { knows = first(TxSeen.IN_BLOCK) }
    }

    private fun PayingWallet.pays(tx: SignedTx, payee: String = OTHER_PAYEE, sats: Long = 44_000L): Boolean {
        fills(payee, sats)
        assertTrue(signs(tx), "$this signs, $line")
        return posts()
    }

    /** What a stopped repost may not change. */
    private fun PayingWallet.left(): List<Any?> = listOf(file.text, typed(), form.found, ready, line, posted, (guard as? UnconfirmedSend)?.txid)

    /** Days on which the user comes back to the second payment, with the app closed in between or not. */
    private fun later(check: (wallet: PayingWallet, where: String) -> Unit) {
        for (age in listOf(TWO_WEEKS, TWO_WEEKS + 1, 30 * TWO_WEEKS)) for (restarts in listOf(false, true)) for (kind in everyPayer().indices) {
            val wallet = waiting()[kind].apply { clock += age }.let { if (restarts) it.restarted() else it }
            check(wallet, "$wallet, $age s after the clear, restarts=$restarts")
        }
    }

    @Test
    fun aRepostAsksAboutTheClearedPaymentHoweverLongAgoTheClearWas() = later { wallet, where ->
        val before = wallet.left()
        wallet.knows = UNREACHED
        assertEquals<Repost>(notAsked, wallet.reposts(), where)
        for ((says, seen) in listOf(first(TxSeen.IN_BLOCK) to "in a block", first(TxSeen.NOT_KNOWN) to "a 404 after that", UNREACHED to "no answer after that")) {
            wallet.knows = says
            assertEquals<Repost>(isOut, wallet.reposts(), "$where, $seen")
        }
        assertEquals(before, wallet.left(), where)
        assertEquals(guardLine(wallet.guardKey, SECOND_TX) + line(wallet.guardKey), wallet.file.text, where)
    }

    @Test
    fun aRepostGoesOnAnyLaterDayWhileNoNodeKnowsTheClearedPayment() = later { wallet, where ->
        wallet.knows = first(TxSeen.NOT_KNOWN)
        wallet.answer = POST_UNKNOWN
        repeat(2) { assertEquals(Repost.Unknown, wallet.reposts(), where) }
        assertEquals(List(2) { SECOND_TX.txid } to List(2) { FIRST_TX.txid }, wallet.posted to wallet.asked, "$where: asked before each")
        assertEquals(guardLine(wallet.guardKey, SECOND_TX) + line(wallet.guardKey), wallet.file.text, "$where: the guard stands, so the first one stays remembered")
        wallet.knows = first(TxSeen.UNCONFIRMED)
        assertEquals<Repost>(isOut, wallet.reposts(), "$where: it came after all")
    }

    @Test
    fun aFeeBumpAsksAboutTheClearedPaymentHoweverLongAgoTheClearWasAndSoDoesItsOwnRepost() = later { wallet, where ->
        if (wallet !is PayingPhoneWallet) return@later
        val before = wallet.left()
        for ((says, end) in listOf(UNREACHED to notAsked, first(TxSeen.IN_BLOCK) to isOut)) {
            wallet.knows = says
            assertTrue(wallet.chain.prepareReplacementNow(Replacement.FeeBump, 20), where)
            assertEquals<Repost>(end, wallet.chain.postReplacementNow(), where)
            assertEquals(before, wallet.left(), where)
        }
        // In a run that did not see the first one out, the bump goes, and it stands beside the first one as the payment did.
        val next = wallet.restarted() as PayingPhoneWallet
        next.answer = POST_UNKNOWN
        assertTrue(next.chain.prepareReplacementNow(Replacement.FeeBump, 20), where)
        assertEquals(Repost.Unknown, next.chain.postReplacementNow(), where)
        assertEquals(listOf(BUMP_TX.txid), next.posted, where)
        next.knows = first(TxSeen.IN_BLOCK)
        assertEquals<Repost>(isOut, next.reposts(), "$where: the bump goes again")
        assertEquals(listOf(BUMP_TX.txid), next.posted, where)
    }

    /** What another wallet of the same guard file does while the phone's clock reads [at]. */
    private val elsewhere = listOf<Pair<String, PendingPayments.(at: Long) -> Unit>>(
        "another wallet's payment has no answer" to { at -> assertEquals(Claim.Written, claim(STRANGER, UnconfirmedSend(third.txid, at, third.hex))) },
        "another wallet's payment went out" to { at ->
            val send = UnconfirmedSend(third.txid, at, third.hex)
            assertEquals(Claim.Written, claim(STRANGER, send))
            assertTrue(settle(STRANGER, send))
            answered(STRANGER, send)
        },
        "another wallet cleared its payment" to { at ->
            val send = UnconfirmedSend(third.txid, at, third.hex)
            assertEquals(Claim.Written, claim(STRANGER, send))
            assertTrue(settle(STRANGER, send, NotKnown(at, checkNotNull(postsOf(send)))))
        },
    )

    // The phone's clock can jump ahead for an hour, and every write of the file looks at how old its lines are.
    @Test
    fun whatAnotherWalletWritesWithTheClockAheadTakesNothingFromBesideAGuard() {
        for ((what, writes) in elsewhere) for (back in listOf(false, true)) for (restarts in listOf(false, true)) for (kind in everyPayer().indices) {
            val before = waiting()[kind]
            val where = "$before, $what, the clock comes back=$back, restarts=$restarts"
            val ahead = 1_000L + 2 * TWO_WEEKS
            before.payments.writes(ahead)
            before.clock = if (back) 2_000L else ahead
            val wallet = if (restarts) before.restarted() else before
            wallet.knows = first(TxSeen.IN_BLOCK)
            assertTrue(line(wallet.guardKey) in wallet.file.text.orEmpty(), "$where: ${wallet.file.text}")
            assertEquals<Repost>(isOut, wallet.reposts(), where)
            if (wallet is PayingPhoneWallet) {
                assertTrue(wallet.chain.prepareReplacementNow(Replacement.FeeBump, 20), where)
                assertEquals<Repost>(isOut, wallet.chain.postReplacementNow(), where)
            }
            assertEquals(emptyList(), wallet.posted, where)
        }
    }

    // The user reads that the first one is out, clears the second one, and types the same payment again.
    @Test
    fun aPaymentThatARepostSawOutIsToldOnceBeforeTheNextOneOnAnyLaterDayAndWhateverTheNodesSayByThen() {
        val nodes = listOf("404" to first(TxSeen.NOT_KNOWN), "no answer" to UNREACHED, "in a block" to first(TxSeen.IN_BLOCK))
        for ((then, says) in nodes) for (age in listOf(0L, TWO_WEEKS + 1, 30 * TWO_WEEKS)) for (wallet in waiting()) {
            val where = "$wallet, $age s after the clear, then $then"
            wallet.clock += age + UNCONFIRMED_CLEAR_OFFER_SECONDS
            assertEquals<Repost>(isOut, wallet.reposts(), where)
            assertEquals(ClearAnswer.Cleared, wallet.clearGuard(), where)
            wallet.opensSend()
            // Who stops this payment is the first one. The nodes know nothing of the second.
            wallet.knows = { if (it == SECOND_TX.txid) TxSeen.NOT_KNOWN else says(it) }
            assertFalse(wallet.pays(third, FIRST_PAYEE, PAID_SATS), "$where: the same payment waits for a word of the first one")
            assertEquals(FIRST_TX.txid, wallet.form.found?.txid, where)
            assertEquals(emptyList(), wallet.posted, where)
            assertTrue(wallet.pays(third, FIRST_PAYEE, PAID_SATS), "$where: told once, ${wallet.line}")
            assertEquals(listOf(third.txid), wallet.posted, where)
            assertEquals(unseenLine(wallet.guardKey, wallet.clock, SECOND_TX.txid), wallet.file.text, "$where: only the second one is still open")
        }
    }

    /** The phone's wallet and a Jade's wallet of the same key at another address type, so with a guard each, and the first payment cleared for the whole key. The second one waits in the Jade's. */
    private fun twoGuards(): Pair<PayingWallet, PayingWallet> {
        val phone = phoneWallet()
        val taproot = PUBLIC_JADE_WALLET.copy(fingerprint = phone.fingerprint, addressType = AddressType.TAPROOT)
        val file = FakePlainFile()
        file.text = guardLine(taproot.guardKey, SECOND_TX) + line(phone.fingerprint)
        val payments = PendingPayments(file)
        return (PayingPhoneWallet(file, payments) to PayingDeviceWallet(file, payments, taproot)).also { for (it in it.toList()) it.knows = first(TxSeen.IN_BLOCK) }
    }

    @Test
    fun aKeysClearedPaymentToldInOneWalletStopsTheOthersRepostAndLeavesWithTheLastGuard() {
        val (one, two) = twoGuards()
        val whole = line(TEST_CHECK)
        assertFalse(one.pays(third))
        assertEquals(FIRST_TX.txid, one.form.found?.txid, "$one tells of it")
        assertTrue(whole in one.file.text.orEmpty(), "the other wallet's guard stands")
        repeat(2) { assertEquals<Repost>(isOut, two.reposts(), "$two") }
        assertEquals(emptyList(), two.posted)
        // Who read of it pays on, and hears no more of it.
        val questions = one.asked.size
        assertTrue(one.pays(third), "$one was told, ${one.line}")
        assertNull(one.form.found?.takeIf { it.txid == FIRST_TX.txid })
        one.answer = POST_UNKNOWN
        assertFalse(one.pays(fourth))
        assertEquals(SEND_UNKNOWN, one.line, "$one: its post had no answer, and no question stopped it")
        assertEquals(questions, one.asked.size, "$one asks nobody about it any more")
        assertEquals(listOf(third.txid, fourth.txid), one.posted)

        two.clock += UNCONFIRMED_CLEAR_OFFER_SECONDS
        assertEquals(ClearAnswer.Cleared, two.clearGuard())
        assertTrue(whole in one.file.text.orEmpty(), "a guard still stands")
        one.clock = two.clock
        assertEquals(ClearAnswer.Cleared, one.clearGuard())
        assertEquals(unseenLine(two.guardKey, two.clock, SECOND_TX.txid) + unseenLine(one.guardKey, one.clock, fourth.txid), one.file.text, "it left with the last guard")
    }

    // The first payment is paid again from one wallet and goes out as its fee bump, so no node knows the transaction that the key's line names.
    @Test
    fun aKeysClearedPaymentThatWentOutAsItsFeeBumpStopsTheOthersRepostThoughTheNodesDoNotKnowItsOwnTransaction() {
        val (one, two) = twoGuards()
        one.knows = first(TxSeen.NOT_KNOWN)
        one.answer = POST_UNKNOWN
        assertFalse(one.pays(FIRST_TX, FIRST_PAYEE, PAID_SATS))
        assertEquals(listOf(FIRST_TX.txid), one.posted, "$one: ${one.line}")
        one.answer = POST_OUT
        val phone = (one as PayingPhoneWallet).chain
        assertTrue(phone.prepareReplacementNow(Replacement.FeeBump, 20))
        assertEquals(Repost.Out, phone.postReplacementNow())
        assertEquals(listOf(FIRST_TX.txid, BUMP_TX.txid), one.posted)

        two.knows = { if (it == BUMP_TX.txid) TxSeen.IN_BLOCK else TxSeen.NOT_KNOWN }
        assertEquals<Repost>(Repost.Stopped(CLEARED_IS_OUT, BUMP_TX.txid), two.reposts())
        assertEquals(emptyList(), two.posted)
    }

    // A node can drop the payment that the user was told of, and the wallet then signs the same bytes again. Their own post decides from there.
    @Test
    fun theSameBytesPaidAgainAfterTheUserWasToldOfThemCountAsNeverTold() {
        for (wallet in everyPayer()) {
            wallet.paysUnknown()
            assertEquals(ClearAnswer.Cleared, wallet.clearGuard(), "$wallet")
            wallet.answer = POST_UNKNOWN
            assertFalse(wallet.pays(SECOND_TX, FIRST_PAYEE, PAID_SATS))
            wallet.listed = listing(FIRST_TX)
            wallet.reads()
            assertEquals(FIRST_TX.txid, wallet.form.found?.txid, "$wallet: told while the second one waits")
            assertTrue(line(wallet.guardKey) in wallet.file.text.orEmpty(), "$wallet: ${wallet.file.text}")
            wallet.listed = emptyList()
            assertEquals(ClearAnswer.Cleared, wallet.clearGuard(), "$wallet")

            assertFalse(wallet.pays(FIRST_TX, FIRST_PAYEE, PAID_SATS), "$wallet")
            assertEquals(SEND_UNKNOWN, wallet.line, "$wallet: the first one again, and no answer")
            assertEquals(ClearAnswer.Cleared, wallet.clearGuard(), "$wallet")
            val before = wallet.posted
            wallet.answer = POST_OUT
            wallet.knows = first(TxSeen.UNCONFIRMED)
            assertFalse(wallet.pays(third), "$wallet: the nodes know it again")
            assertEquals(FIRST_TX.txid, wallet.form.found?.txid, "$wallet")
            assertEquals(before, wallet.posted, "$wallet")
        }
    }

    // A payment of a wallet's own line can only be paid twice by that wallet.
    @Test
    fun anotherWalletsGuardKeepsNoPaymentThatTheUserWasToldOf() {
        for (age in listOf(0L, TWO_WEEKS)) for (before in everyPayer()) {
            val stranger = guardLine(STRANGER, SECOND_TX)
            before.file.text = stranger + line(before.guardKey)
            before.clock += age
            val wallet = before.restarted().apply { knows = first(TxSeen.UNCONFIRMED) }
            assertFalse(wallet.pays(third), "$wallet")
            assertEquals(FIRST_TX.txid, wallet.form.found?.txid, "$wallet")
            assertEquals(stranger, wallet.file.text, "$wallet")
            assertTrue(wallet.pays(third), "$wallet: ${wallet.line}")
            assertEquals(stranger, wallet.file.text, "$wallet")
        }
    }

    @Test
    fun anOldClearedPaymentLeavesWithTheNextPaymentOrClearOnceNoGuardStandsAndNotBefore() {
        val ways = listOf<Pair<String, (PayingWallet) -> String?>>(
            "a payment that is out" to {
                assertTrue(it.pays(third), "$it, ${it.line}")
                null
            },
            "a payment with no answer" to {
                it.answer = POST_UNKNOWN
                assertFalse(it.pays(third), "$it")
                guardLine(it.guardKey, third, it.clock)
            },
            "another wallet's payment" to {
                elsewhere[1].second(it.payments, it.clock)
                null
            },
            "another wallet's clear" to {
                elsewhere[2].second(it.payments, it.clock)
                unseenLine(STRANGER, it.clock, third.txid)
            },
        )
        for ((what, leaves) in ways) for (before in waiting()) {
            before.clock += TWO_WEEKS + 1
            val where = "$before, $what"
            // While the second one waits, nothing takes the first one away.
            before.knows = first(TxSeen.NOT_KNOWN)
            val both = before.file.text
            before.listed = emptyList()
            before.reads()
            assertEquals(both, before.file.text, "$where: a read")
            assertEquals(Repost.Out, before.reposts(), where)
            assertEquals(line(before.guardKey), before.file.text, "$where: the end of the guard alone takes nothing")
            val wallet = before.restarted().apply { reads() }
            assertEquals(line(wallet.guardKey), wallet.file.text, "$where: neither does a start of the app or a read")
            wallet.knows = { error("$where: nobody asks about a payment cleared this long ago before a new one") }
            assertEquals(leaves(wallet), wallet.file.text, where)
        }
    }

    @Test
    fun anOldClearedPaymentLeavesWithTheClearOfTheLastGuardBesideIt() {
        for (wallet in waiting()) {
            wallet.clock += TWO_WEEKS + 1
            wallet.knows = first(TxSeen.NOT_KNOWN)
            assertEquals(ClearAnswer.Cleared, wallet.clearGuard(), "$wallet")
            assertEquals(unseenLine(wallet.guardKey, wallet.clock, SECOND_TX.txid), wallet.file.text, "$wallet")
        }
    }

    // Its own bytes paid again cannot go out beside it, so their guard keeps no memory of it.
    @Test
    fun anOldClearedPaymentIsNotKeptForAGuardOfItsOwnBytes() {
        for (before in everyPayer()) {
            before.file.text = guardLine(before.guardKey, FIRST_TX) + line(before.guardKey)
            val wallet = before.restarted()
            elsewhere[1].second(wallet.payments, 1_000L + TWO_WEEKS)
            assertEquals(guardLine(before.guardKey, FIRST_TX) + line(before.guardKey), wallet.file.text, "$wallet: 14 days are not over")
            elsewhere[1].second(wallet.payments, 1_000L + TWO_WEEKS + 1)
            assertEquals(guardLine(before.guardKey, FIRST_TX), wallet.file.text, "$wallet")
        }
    }

    // The history can list the cleared payment while the nodes are still being asked about it, and a node of another view then says 404.
    @Test
    fun aReadThatFindsTheClearedPaymentDuringTheQuestionStopsAFirstPostAndARepost() {
        for ((then, says) in listOf("404" to first(TxSeen.NOT_KNOWN), "no answer" to UNREACHED)) for (same in listOf(true, false)) for (kind in everyPayer().indices) {
            val (payee, sats) = if (same) FIRST_PAYEE to PAID_SATS else OTHER_PAYEE to 55_000L
            fun PayingWallet.readsMeanwhile() = apply {
                var reads = false
                knows = {
                    if (!reads) {
                        reads = true
                        listed = listing(FIRST_TX)
                        reads()
                    }
                    says(it)
                }
            }
            val where = "a read during the question, then $then, same=$same"

            val new = everyPayer()[kind].paysUnknown().apply { assertEquals(ClearAnswer.Cleared, clearGuard()) }.readsMeanwhile()
            assertFalse(new.pays(SECOND_TX, payee, sats), "$new, $where")
            assertEquals(listOf(FIRST_TX.txid), new.posted, "$new, $where")
            assertEquals(FIRST_TX.txid, new.form.found?.txid, "$new, $where: the user reads of it")
            assertNull(new.file.text, "$new, $where: told, so forgotten")
            new.knows = first(TxSeen.IN_BLOCK)
            assertTrue(new.pays(SECOND_TX, payee, sats), "$new, $where: the next try goes, ${new.line}")

            val again = everyPayer()[kind].paysUnknown().apply { assertEquals(ClearAnswer.Cleared, clearGuard()) }
            again.answer = POST_UNKNOWN
            assertFalse(again.pays(SECOND_TX, payee, sats), "$again, $where")
            val file = again.file.text
            again.answer = POST_OUT
            again.readsMeanwhile()
            assertEquals<Repost>(isOut, again.reposts(), "$again, $where")
            assertEquals(listOf(FIRST_TX.txid, SECOND_TX.txid), again.posted, "$again, $where")
            assertEquals(file, again.file.text, "$again, $where")
            assertEquals(SECOND_TX.txid, assertIs<UnconfirmedSend>(again.guard).txid)
        }
    }
}

package com.mebit.app.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val SENT_AT = 1_792_740_720L
private const val OTHER_CHECK = "9f8e7d6c"

/**
 * What the guard file remembers of the payments that a user cleared. No node knew them then, but one may still be on its way, so the nodes are
 * asked about each again before the wallet's next payment goes ([PendingPayments.unseen]).
 */
class ClearedPaymentFileTest {
    private val clearedAt = SENT_AT + 600
    private val days14 = 14 * 24 * 3600L
    private val first = relocked(1)
    private val bump = relocked(2)
    private val cancel = relocked(3)
    private val secondCancel = relocked(4)

    /** Every shape of a guard that names a payment, by the text of its line after the wallet's key. */
    private val guards = listOf(
        "a payment with its bytes" to "${first.first} $SENT_AT ${first.second}",
        "a payment of a build that kept no bytes" to "${first.first} $SENT_AT",
        "a fee bump" to "${bump.first} $SENT_AT ${bump.second} ${first.first}",
        "a cancel" to "${cancel.first} $SENT_AT ${cancel.second} ${first.first} cancel",
        "a second cancel of a fee bump" to "${secondCancel.first} $SENT_AT ${secondCancel.second} ${first.first},${bump.first},${cancel.first} cancel",
    )

    private fun fileOf(text: String) = FakePlainFile().apply { this.text = text }

    /** The user's clear of [wallet]'s guard, once no node knew it at [at]. */
    private fun PendingPayments.clears(wallet: String, at: Long = clearedAt): Boolean {
        val guard = assertIs<UnconfirmedSend>(of(wallet))
        return settle(wallet, guard, NotKnown(at, assertNotNull(postsOf(guard))))
    }

    private fun unseen(at: Long, vararg chain: String, cancel: Boolean = false) =
        Unseen(UnconfirmedSend(chain.last(), at, null, chain.dropLast(1), cancel), needsBlock = cancel)

    @Test
    fun aClearedPaymentIsALineOfItsWholeChainWithNoBytesAndReadsBackInTheNextRun() {
        for ((shape, line) in guards) {
            val file = fileOf("$TEST_CHECK $line\n")
            val guard = assertIs<UnconfirmedSend>(file.guardOf(), shape)
            assertTrue(PendingPayments(file).clears(TEST_CHECK), shape)
            val chain = guard.chain.toTypedArray()
            assertEquals(unseenLine(TEST_CHECK, clearedAt, *chain, cancel = guard.holdsCancel), file.text, shape)
            val next = PendingPayments(file)
            assertNull(next.of(TEST_CHECK), "$shape: the guard is gone")
            assertEquals(listOf(unseen(clearedAt, *chain, cancel = guard.holdsCancel)), next.unseen(TEST_CHECK, clearedAt), "$shape, in the next run")
            assertEquals(emptyList(), next.unseen(OTHER_CHECK, clearedAt), "$shape: another wallet cleared nothing")
        }
    }

    // One wallet can clear several payments, and the lines stand beside every other kind of line the file has.
    @Test
    fun aFileOfSeveralWalletsAndChainsKeepsEveryLineWholeThroughEveryWrite() {
        val held = "$OTHER_CHECK $OTHER_SIGNED_TXID $SENT_AT $OTHER_SIGNED_HEX\n"
        val cleared = unseenLine(TEST_CHECK, clearedAt, first.first) + unseenLine(TEST_CHECK, clearedAt + 5, bump.first, cancel.first, cancel = true) +
            unseenLine(OTHER_CHECK, clearedAt + 9, secondCancel.first)
        val mine = UnconfirmedSend(SIGNED_TXID, clearedAt + 20, SIGNED_HEX)
        for (damage in listOf("", "* damaged\n$TEST_CHECK cleared\n$OTHER_CHECK cleared\n")) {
            val file = fileOf(damage + held + cleared)
            val payments = PendingPayments(file)
            val asked = listOf(unseen(clearedAt, first.first), unseen(clearedAt + 5, bump.first, cancel.first, cancel = true))
            assertEquals(asked, payments.unseen(TEST_CHECK, clearedAt + 20))
            assertEquals(listOf(unseen(clearedAt + 9, secondCancel.first)), payments.unseen(OTHER_CHECK, clearedAt + 20))
            assertEquals(UnconfirmedSend(OTHER_SIGNED_TXID, SENT_AT, OTHER_SIGNED_HEX), payments.of(OTHER_CHECK))
            assertNull(payments.of(TEST_CHECK), "a payment that was cleared is no guard")

            assertEquals(Claim.Written, payments.claim(TEST_CHECK, mine, asked = asked))
            assertEquals("$damage$held$TEST_CHECK $SIGNED_TXID ${clearedAt + 20} $SIGNED_HEX\n$cleared", file.text, "after a claim")
            assertTrue(payments.settle(TEST_CHECK, mine))
            assertEquals(damage + held + cleared, file.text, "after that payment settled")
        }
    }

    @Test
    fun aNewPaymentIsClaimedOnlyWithEveryClearedPaymentOfItsWalletAskedAbout() {
        val next = UnconfirmedSend(SIGNED_TXID, clearedAt + 20, SIGNED_HEX)
        val text = unseenLine(TEST_CHECK, clearedAt, first.first) + unseenLine(TEST_CHECK, clearedAt + 5, bump.first)
        val one = unseen(clearedAt, first.first)
        val two = unseen(clearedAt + 5, bump.first)
        for (asked in listOf(emptyList(), listOf(one), listOf(two), listOf(one, unseen(clearedAt + 6, bump.first)))) {
            val file = fileOf(text)
            assertEquals(Claim.Unasked, PendingPayments(file).claim(TEST_CHECK, next, asked = asked), "$asked")
            assertEquals(text, file.text, "nothing is written, $asked")
            assertEquals(0, file.writes, "$asked")
            assertEquals(Claim.Written, PendingPayments(file).claim(OTHER_CHECK, next), "another wallet is not held up, $asked")
        }
        assertEquals(Claim.Written, PendingPayments(fileOf(text)).claim(TEST_CHECK, next, asked = listOf(two, one)))
    }

    /** [TEST_CHECK] as the key of an older guard, which may be any wallet's of that key, so what was cleared of it stops them all and needs a block. */
    @Test
    fun aPaymentClearedOnTheKeysOwnLineStopsEveryWalletOfThatKeyAndAlwaysNeedsABlock() {
        val wallet = "0badc0de"
        val text = unseenLine(TEST_CHECK, clearedAt, first.first)
        val next = UnconfirmedSend(SIGNED_TXID, clearedAt + 20, SIGNED_HEX)
        val payments = PendingPayments(fileOf(text))
        val older = unseen(clearedAt, first.first).copy(needsBlock = true)
        assertEquals(listOf(older), payments.unseen(wallet, clearedAt, older = TEST_CHECK))
        assertEquals(emptyList(), payments.unseen(wallet, clearedAt), "a wallet with no such key")
        assertEquals(Claim.Unasked, payments.claim(wallet, next, older = TEST_CHECK))
        assertEquals(Claim.Written, payments.claim(wallet, next, asked = listOf(older), older = TEST_CHECK))
    }

    @Test
    fun aClearedPaymentCountsForFourteenDaysFromTheClearAndNotFromItsPost() {
        val next = { at: Long -> UnconfirmedSend(SIGNED_TXID, at, SIGNED_HEX) }
        val file = fileOf("$TEST_CHECK ${first.first} $SENT_AT ${first.second}\n")
        val late = SENT_AT + 30 * 24 * 3600L
        assertTrue(PendingPayments(file).clears(TEST_CHECK, at = late), "cleared a month after its post")
        val line = unseenLine(TEST_CHECK, late, first.first)
        assertEquals(line, file.text)
        for ((clock, counts) in listOf(late to true, late + days14 - 1 to true, late + days14 to true, late + days14 + 1 to false, late + 365 * days14 to false)) {
            val run = PendingPayments(fileOf(line))
            val told = "${clock - late} s after the clear"
            assertEquals(if (counts) listOf(unseen(late, first.first)) else emptyList(), run.unseen(TEST_CHECK, clock), told)
            assertEquals(if (counts) Claim.Unasked else Claim.Written, run.claim(TEST_CHECK, next(clock)), told)
        }
        // A clock that went back says nothing about how long ago the clear was, so the payment goes on counting.
        for (clock in listOf(late - 1, late - 365 * days14, 0L)) {
            val run = PendingPayments(fileOf(line))
            assertEquals(listOf(unseen(late, first.first)), run.unseen(TEST_CHECK, clock), "the clock reads $clock")
            assertEquals(Claim.Unasked, run.claim(TEST_CHECK, next(clock)), "the clock reads $clock")
        }
    }

    @Test
    fun aClearWhileTheClockIsBehindThePostCountsFromThePost() {
        val file = fileOf("$TEST_CHECK ${first.first} $SENT_AT ${first.second}\n")
        assertTrue(PendingPayments(file).clears(TEST_CHECK, at = SENT_AT - 365 * days14))
        assertEquals(unseenLine(TEST_CHECK, SENT_AT, first.first), file.text)
        assertEquals(1, PendingPayments(file).unseen(TEST_CHECK, SENT_AT + days14).size, "14 days after the post")
        assertEquals(0, PendingPayments(file).unseen(TEST_CHECK, SENT_AT + days14 + 1).size)
    }

    @Test
    fun aWriteDropsOnlyTheClearedPaymentsThatCountNoMore() {
        val old = unseenLine(TEST_CHECK, clearedAt, first.first) + unseenLine(OTHER_CHECK, clearedAt, cancel.first)
        val young = unseenLine(OTHER_CHECK, clearedAt + 1, bump.first)
        val file = fileOf(old + young)
        val next = UnconfirmedSend(SIGNED_TXID, clearedAt + days14 + 1, SIGNED_HEX)
        assertEquals(Claim.Written, PendingPayments(file).claim(TEST_CHECK, next))
        assertEquals("$TEST_CHECK $SIGNED_TXID ${next.sinceSeconds} $SIGNED_HEX\n$young", file.text)
    }

    // The same payment can be cleared twice, by a wallet that shows the older copy of its guard, or once more after a fee bump of it.
    @Test
    fun aChainClearedAgainOrGrownSinceIsRememberedOnce() {
        val file = fileOf("$TEST_CHECK ${first.first} $SENT_AT ${first.second}\n" + unseenLine(TEST_CHECK, SENT_AT, first.first) + unseenLine(TEST_CHECK, SENT_AT, cancel.first))
        assertTrue(PendingPayments(file).clears(TEST_CHECK))
        assertEquals(unseenLine(TEST_CHECK, SENT_AT, cancel.first) + unseenLine(TEST_CHECK, clearedAt, first.first), file.text, "it counts from the last clear")
        file.text = "$TEST_CHECK ${bump.first} $SENT_AT ${bump.second} ${first.first}\n${file.text}"
        assertTrue(PendingPayments(file).clears(TEST_CHECK, clearedAt + 60))
        assertEquals(unseenLine(TEST_CHECK, SENT_AT, cancel.first) + unseenLine(TEST_CHECK, clearedAt + 60, first.first, bump.first), file.text)
    }

    @Test
    fun aLineThatIsNotAsTheAppWritesItMakesTheWholeFileDamaged() {
        val txid = first.first
        val lines = mapOf(
            "no txid" to "$TEST_CHECK unseen $clearedAt\n",
            "an empty txid" to "$TEST_CHECK unseen $clearedAt \n",
            "a short txid" to "$TEST_CHECK unseen $clearedAt ${txid.drop(1)}\n",
            "a long txid" to "$TEST_CHECK unseen $clearedAt ${txid}0\n",
            "a txid in uppercase" to "$TEST_CHECK unseen $clearedAt ${SIGNED_TXID.uppercase()}\n",
            "a txid that is not hex" to "$TEST_CHECK unseen $clearedAt ${"g".repeat(64)}\n",
            "a txid twice" to "$TEST_CHECK unseen $clearedAt $txid,$txid\n",
            "a comma after the chain" to "$TEST_CHECK unseen $clearedAt $txid,\n",
            "a comma before the chain" to "$TEST_CHECK unseen $clearedAt ,$txid\n",
            "only a comma" to "$TEST_CHECK unseen $clearedAt ,\n",
            "a space in the chain" to "$TEST_CHECK unseen $clearedAt $txid ${bump.first}\n",
            "no time" to "$TEST_CHECK unseen $txid\n",
            "an empty time" to "$TEST_CHECK unseen  $txid\n",
            "a time that is no number" to "$TEST_CHECK unseen soon $txid\n",
            "a time too large" to "$TEST_CHECK unseen 99999999999999999999 $txid\n",
            "the mark alone" to "$TEST_CHECK unseen\n",
            "the mark in uppercase" to "$TEST_CHECK UNSEEN $clearedAt $txid\n",
            "a cancel mark on a payment alone" to "$TEST_CHECK unseen $clearedAt $txid cancel\n",
            "another word for the cancel mark" to "$TEST_CHECK unseen $clearedAt $txid,${bump.first} bump\n",
            "an empty cancel mark" to "$TEST_CHECK unseen $clearedAt $txid,${bump.first} \n",
            "a field after the cancel mark" to "$TEST_CHECK unseen $clearedAt $txid,${bump.first} cancel cancel\n",
            "the same chain twice" to unseenLine(TEST_CHECK, clearedAt, txid) + unseenLine(TEST_CHECK, clearedAt + 1, txid),
            "every wallet's" to "* unseen $clearedAt $txid\n",
            "a wallet of 7 hex" to "${TEST_CHECK.drop(1)} unseen $clearedAt $txid\n",
            "no wallet" to " unseen $clearedAt $txid\n",
            "no newline at its end" to "$TEST_CHECK unseen $clearedAt $txid",
            "cut short" to "$TEST_CHECK unseen $clearedAt ${txid.take(20)}",
            "before the mark of a damaged file" to unseenLine(TEST_CHECK, clearedAt, txid) + "* damaged\n",
        )
        val next = UnconfirmedSend(SIGNED_TXID, clearedAt, SIGNED_HEX)
        for ((case, line) in lines) for (beside in listOf("", unseenLine(OTHER_CHECK, clearedAt, cancel.first))) {
            val file = fileOf(beside + line)
            val payments = PendingPayments(file)
            for (wallet in listOf(TEST_CHECK, OTHER_CHECK, "0badc0de")) {
                assertEquals(DamagedGuard, payments.of(wallet), "$case, $wallet")
                assertEquals(Claim.Damaged, payments.claim(wallet, next), "$case, $wallet")
            }
            assertEquals(emptyList(), payments.unseen(TEST_CHECK, clearedAt), case)
            assertEquals(beside + line, file.text, "$case: nothing is written")
        }
    }

    @Test
    fun aClearThePhoneCannotWriteKeepsTheGuardAndRemembersNothing() {
        for ((shape, line) in guards) {
            val text = "$TEST_CHECK $line\n"
            val file = fileOf(text)
            val payments = PendingPayments(file)
            file.failWrite = true
            assertFalse(payments.clears(TEST_CHECK), shape)
            assertEquals(text, file.text, shape)
            assertEquals(emptyList(), payments.unseen(TEST_CHECK, clearedAt), shape)
            file.failWrite = false
            assertTrue(payments.clears(TEST_CHECK), "$shape, the second try")
        }
    }

    // The nodes' answer is older than that post, so it says nothing about where those bytes are now.
    @Test
    fun aClearDropsNothingOnAnAnswerFromBeforeAPostOfTheChain() {
        val text = "$TEST_CHECK ${bump.first} $SENT_AT ${bump.second} ${first.first}\n"
        val file = fileOf(text)
        val payments = PendingPayments(file)
        val guard = assertIs<UnconfirmedSend>(payments.of(TEST_CHECK))
        val before = NotKnown(clearedAt, assertNotNull(payments.postsOf(guard)))
        payments.repost(TEST_CHECK, guard) {
            assertNull(payments.postsOf(guard), "the nodes cannot say yet what becomes of a post that runs")
            assertFalse(payments.settle(TEST_CHECK, guard, before), "while it posts")
        }
        assertFalse(PendingPayments(file).settle(TEST_CHECK, guard, before), "once it posted, from another instance too")
        assertFalse(payments.remember(TEST_CHECK, guard, before), "and nothing is remembered of it")
        assertEquals(text, file.text)
        assertTrue(payments.clears(TEST_CHECK), "on an answer from after that post")
        assertEquals(unseenLine(TEST_CHECK, clearedAt, first.first, bump.first), file.text)
    }

    // A read or the nodes' answer to another wallet may have found the payment, or a fee bump may have taken its place, while the nodes were asked.
    @Test
    fun aClearOfAGuardThatThePhoneHoldsNoMoreWritesNothing() {
        val shown = UnconfirmedSend(first.first, SENT_AT, first.second)
        val after = mapOf(
            "gone" to null,
            "another payment's" to "$TEST_CHECK $SIGNED_TXID $SENT_AT $SIGNED_HEX\n",
            "a fee bump of it" to "$TEST_CHECK ${bump.first} $SENT_AT ${bump.second} ${first.first}\n",
        )
        for ((case, text) in after) {
            val file = FakePlainFile().apply { this.text = text }
            val payments = PendingPayments(file)
            payments.settle(TEST_CHECK, shown, NotKnown(clearedAt, assertNotNull(payments.postsOf(shown))))
            assertEquals(text, file.text, case)
            assertEquals(0, file.writes, case)
        }
    }

    // A guard shown before its fee bump: the wallet that shows it asked the nodes about the first payment alone.
    @Test
    fun aClearThatAskedAboutPartOfTheChainDropsNothing() {
        val text = "$TEST_CHECK ${bump.first} $SENT_AT ${bump.second} ${first.first}\n"
        val file = fileOf(text)
        val payments = PendingPayments(file)
        val part = UnconfirmedSend(bump.first, SENT_AT, bump.second)
        assertFalse(payments.settle(TEST_CHECK, part, NotKnown(clearedAt, assertNotNull(payments.postsOf(part)))))
        assertEquals(text, file.text)
    }

    @Test
    fun onceAChainIsAnsweredEveryLineThatSharesATransactionWithItGoes() {
        val other = unseenLine(OTHER_CHECK, clearedAt, cancel.first)
        val file = fileOf(unseenLine(TEST_CHECK, clearedAt, first.first) + unseenLine(OTHER_CHECK, clearedAt, first.first, bump.first) + other)
        PendingPayments(file).answered(TEST_CHECK, UnconfirmedSend(first.first, SENT_AT))
        assertEquals(other, file.text)
        PendingPayments(file).answered(TEST_CHECK, UnconfirmedSend(cancel.first, SENT_AT))
        assertNull(file.text, "the file goes with its last line")
    }
}

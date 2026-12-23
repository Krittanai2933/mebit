package com.mebit.app.data

import com.mebit.app.data.SingleSigWallet.DamagedGuard
import com.mebit.app.data.SingleSigWallet.UnconfirmedSend
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The guard file when the phone holds a damaged one: a file that is there but cannot be read, or holds text no build writes. It
 * cannot say which wallet's payment may be out, so it stops every wallet's payments. A user's clear speaks for one wallet, and the
 * file that replaces the damaged one stops every other, a wallet that is not on the phone at the clear included (issue #119).
 */
class PendingPaymentsTest {
    private val send = UnconfirmedSend(TEST_TXID, SENT_AT)

    /** Each kind of damage, on its own file: one that cannot be read, and texts the encoder never writes. */
    private fun damagedFiles(): List<Pair<String, FakePlainFile>> = listOf(
        "unreadable" to FakePlainFile().apply {
            text = "$TEST_CHECK $TEST_TXID $SENT_AT\n"
            unreadable = true
        },
        "garbage" to FakePlainFile().apply { text = "garbage\n" },
        "a short txid" to FakePlainFile().apply { text = "$TEST_CHECK abc $SENT_AT\n" },
        "no final newline" to FakePlainFile().apply { text = "$TEST_CHECK $TEST_TXID $SENT_AT" },
        // C2. Bytes beside a guard that are not the line's own transaction could be another payment.
        "another transaction's bytes" to FakePlainFile().apply { text = "$TEST_CHECK $SIGNED_TXID $SENT_AT $OTHER_SIGNED_HEX\n" },
        "an output changed" to FakePlainFile().apply { text = "$TEST_CHECK $SIGNED_TXID $SENT_AT ${SIGNED_HEX.replace("899f0500", "899f0600")}\n" },
        "bytes cut short" to FakePlainFile().apply { text = "$TEST_CHECK $SIGNED_TXID $SENT_AT ${SIGNED_HEX.dropLast(2)}\n" },
        "a byte after the transaction" to FakePlainFile().apply { text = "$TEST_CHECK $SIGNED_TXID $SENT_AT ${SIGNED_HEX}00\n" },
        "uppercase bytes" to FakePlainFile().apply { text = "$TEST_CHECK $SIGNED_TXID $SENT_AT ${SIGNED_HEX.uppercase()}\n" },
        "an empty fourth field" to FakePlainFile().apply { text = "$TEST_CHECK $SIGNED_TXID $SENT_AT \n" },
        "a fifth field" to FakePlainFile().apply { text = "$TEST_CHECK $SIGNED_TXID $SENT_AT $SIGNED_HEX $SENT_AT\n" },
        "bytes under no txid" to FakePlainFile().apply { text = "$TEST_CHECK  $SENT_AT $SIGNED_HEX\n" },
        // C3. The payments a replacement replaces, which only a line with its bytes names.
        "a fifth field without bytes" to FakePlainFile().apply { text = "$TEST_CHECK $SIGNED_TXID $SENT_AT  $OTHER_SIGNED_TXID\n" },
        "a replaced txid in uppercase" to FakePlainFile().apply { text = "$TEST_CHECK $SIGNED_TXID $SENT_AT $SIGNED_HEX ${OTHER_SIGNED_TXID.uppercase()}\n" },
        "a short replaced txid" to FakePlainFile().apply { text = "$TEST_CHECK $SIGNED_TXID $SENT_AT $SIGNED_HEX abc\n" },
        "a replaced txid twice" to FakePlainFile().apply { text = "$TEST_CHECK $SIGNED_TXID $SENT_AT $SIGNED_HEX $OTHER_SIGNED_TXID,$OTHER_SIGNED_TXID\n" },
        "the line's own txid as replaced" to FakePlainFile().apply { text = "$TEST_CHECK $SIGNED_TXID $SENT_AT $SIGNED_HEX $SIGNED_TXID\n" },
        "an empty list of replaced" to FakePlainFile().apply { text = "$TEST_CHECK $SIGNED_TXID $SENT_AT $SIGNED_HEX \n" },
        "a list of empty txids" to FakePlainFile().apply { text = "$TEST_CHECK $SIGNED_TXID $SENT_AT $SIGNED_HEX ,\n" },
        // Option (a). The cancel mark, which only follows the payments it replaces.
        "a cancel mark without a list" to FakePlainFile().apply { text = "$TEST_CHECK $SIGNED_TXID $SENT_AT $SIGNED_HEX cancel\n" },
        "a sixth field that is not the mark" to FakePlainFile().apply { text = "$TEST_CHECK $SIGNED_TXID $SENT_AT $SIGNED_HEX $OTHER_SIGNED_TXID Cancel\n" },
        "a seventh field" to FakePlainFile().apply { text = "$TEST_CHECK $SIGNED_TXID $SENT_AT $SIGNED_HEX $OTHER_SIGNED_TXID cancel cancel\n" },
        // A wallet's "damaged" line, which only stands alone.
        "a damaged mark with another field" to FakePlainFile().apply { text = "$TEST_CHECK damaged $SENT_AT\n" },
        "a wallet's damaged mark beside its guard" to FakePlainFile().apply { text = "$TEST_CHECK damaged\n$TEST_CHECK $TEST_TXID $SENT_AT\n" },
        // The marks a clear of a damaged file leaves ("* damaged", then one "cleared" line for each wallet that cleared), cut or mixed up.
        "the mark with no final newline" to FakePlainFile().apply { text = "* damaged" },
        "the mark twice" to FakePlainFile().apply { text = "* damaged\n* damaged\n" },
        "the mark after another line" to FakePlainFile().apply { text = "$TEST_CHECK cleared\n* damaged\n" },
        "the mark after a guard" to FakePlainFile().apply { text = "$TEST_CHECK $TEST_TXID $SENT_AT\n* damaged\n" },
        "the mark after a blank line" to FakePlainFile().apply { text = "\n* damaged\n" },
        "the mark with a space after it" to FakePlainFile().apply { text = "* damaged \n$TEST_CHECK cleared\n" },
        "every wallet cleared" to FakePlainFile().apply { text = "* cleared\n" },
        "the mark with every wallet cleared" to FakePlainFile().apply { text = "* damaged\n* cleared\n" },
        "every wallet's guard" to FakePlainFile().apply { text = "* $TEST_TXID $SENT_AT\n" },
        "a cleared line without the mark" to FakePlainFile().apply { text = "$TEST_CHECK cleared\n" },
        "a cleared line twice" to FakePlainFile().apply { text = "* damaged\n$TEST_CHECK cleared\n$TEST_CHECK cleared\n" },
        "a cleared line cut short" to FakePlainFile().apply { text = "* damaged\n$TEST_CHECK clea" },
        "a cleared line with another field" to FakePlainFile().apply { text = "* damaged\n$TEST_CHECK cleared $SENT_AT\n" },
        "a cleared line in uppercase" to FakePlainFile().apply { text = "* damaged\n${TEST_CHECK.uppercase()} cleared\n" },
        "a cleared line of no wallet" to FakePlainFile().apply { text = "* damaged\n cleared\n" },
        "a cleared line of 7 hex" to FakePlainFile().apply { text = "* damaged\n${TEST_CHECK.drop(1)} cleared\n" },
        "a cleared wallet's guard twice" to FakePlainFile().apply { text = "* damaged\n$TEST_CHECK cleared\n$TEST_CHECK $TEST_TXID $SENT_AT\n$TEST_CHECK $SIGNED_TXID $SENT_AT\n" },
    )

    private val signed = UnconfirmedSend(SIGNED_TXID, SENT_AT, SIGNED_HEX)

    // C2. A guard written from now on keeps its signed transaction as a fourth field. A line of three, as an earlier build and the move
    // from an older record write it, still reads, with no bytes.
    @Test
    fun aGuardKeepsItsSignedTransactionAsAFourthFieldAndALineOfThreeStillReads() {
        val file = FakePlainFile()
        val payments = PendingPayments(file)
        assertEquals(Claim.Written, payments.claim(TEST_CHECK, signed))
        assertEquals("$TEST_CHECK $SIGNED_TXID $SENT_AT $SIGNED_HEX\n", file.text)
        assertEquals(signed, payments.of(TEST_CHECK))
        assertEquals(Claim.Written, payments.claim(OTHER_CHECK, send))
        assertEquals("$TEST_CHECK $SIGNED_TXID $SENT_AT $SIGNED_HEX\n$OTHER_CHECK $TEST_TXID $SENT_AT\n", file.text)
        assertEquals(send, payments.of(OTHER_CHECK), "a line of three keeps no bytes")
        assertEquals(signed, PendingPayments(file).of(TEST_CHECK), "the line with bytes, read by a new instance")
    }

    // C3 and option (a). A replacement's line names every payment of its chain as a fifth field, and a sixth marks a chain that holds a
    // cancel, which only a block settles. Each reads back whole in a new instance.
    @Test
    fun aReplacementKeepsItsChainAsAFifthFieldAndACancelAsASixth() {
        val file = FakePlainFile()
        val payments = PendingPayments(file)
        assertEquals(Claim.Written, payments.claim(TEST_CHECK, signed))
        val bump = UnconfirmedSend(OTHER_SIGNED_TXID, SENT_AT + 60, OTHER_SIGNED_HEX, listOf(SIGNED_TXID))
        assertEquals(Swap.Written, payments.swap(TEST_CHECK, signed, bump))
        assertEquals("$TEST_CHECK $OTHER_SIGNED_TXID ${SENT_AT + 60} $OTHER_SIGNED_HEX $SIGNED_TXID\n", file.text)
        assertEquals(bump, PendingPayments(file).of(TEST_CHECK), "the chain, read by a new instance")
        val cancel = UnconfirmedSend(COINBASE_TXID, SENT_AT + 120, COINBASE_HEX, listOf(SIGNED_TXID, OTHER_SIGNED_TXID), holdsCancel = true)
        assertEquals(Swap.Written, payments.swap(TEST_CHECK, bump, cancel))
        assertEquals("$TEST_CHECK $COINBASE_TXID ${SENT_AT + 120} $COINBASE_HEX $SIGNED_TXID,$OTHER_SIGNED_TXID cancel\n", file.text)
        assertEquals(cancel, PendingPayments(file).of(TEST_CHECK), "the cancel mark, read by a new instance")
    }

    // C3. A swap writes the replacement only while the wallet's line still names the payment it replaces. Otherwise it writes nothing
    // and says what the file holds, so the wallet takes that.
    @Test
    fun aSwapWritesOnlyWhileTheLineStillNamesThePaymentItReplaces() {
        val bump = UnconfirmedSend(OTHER_SIGNED_TXID, SENT_AT + 60, OTHER_SIGNED_HEX, listOf(SIGNED_TXID))
        val another = UnconfirmedSend(COINBASE_TXID, SENT_AT, COINBASE_HEX)
        val otherLine = FakePlainFile().also { assertEquals(Claim.Written, PendingPayments(it).claim(TEST_CHECK, another)) }
        val noLine = FakePlainFile()
        val cases = listOf("another payment's line" to otherLine, "no line" to noLine) + damagedFiles()
        for ((case, file) in cases) {
            val text = file.text
            val writes = file.writes
            val now = assertIs<Swap.Changed>(PendingPayments(file).swap(TEST_CHECK, signed, bump), case).now
            assertEquals(PendingPayments(file).of(TEST_CHECK), now, "what the file holds, $case")
            assertEquals(writes, file.writes, "no write, $case")
            assertEquals(text, file.text, case)
        }
        assertEquals(another, assertIs<Swap.Changed>(PendingPayments(otherLine).swap(TEST_CHECK, signed, bump)).now)
        assertNull(assertIs<Swap.Changed>(PendingPayments(noLine).swap(TEST_CHECK, signed, bump)).now)
        val file = FakePlainFile()
        assertEquals(Claim.Written, PendingPayments(file).claim(TEST_CHECK, signed))
        assertEquals(Claim.Written, PendingPayments(file).claim(OTHER_CHECK, another))
        assertEquals(Swap.Written, PendingPayments(file).swap(TEST_CHECK, signed, bump))
        assertEquals(bump, PendingPayments(file).of(TEST_CHECK))
        assertEquals(another, PendingPayments(file).of(OTHER_CHECK), "another wallet's line stays whole")
        val late = UnconfirmedSend(COINBASE_TXID, SENT_AT + 90, COINBASE_HEX, listOf(SIGNED_TXID))
        assertEquals(bump, assertIs<Swap.Changed>(PendingPayments(file).swap(TEST_CHECK, signed, late), "a second swap from the same guard").now)
        assertEquals(bump, PendingPayments(file).of(TEST_CHECK), "the first swap stays")
    }

    // C3 and option (a). A replacement must keep its bytes, name the whole chain it replaces and keep the chain's cancel mark, because
    // any payment of the chain may be the one that is out and only a block settles a cancel. Anything else writes nothing.
    @Test
    fun aSwapThatIsNotTheChainsNextLineOrCannotBeWrittenSavesNothing() {
        val bump = UnconfirmedSend(OTHER_SIGNED_TXID, SENT_AT + 60, OTHER_SIGNED_HEX, listOf(SIGNED_TXID))
        val notNext = listOf(
            "no bytes" to bump.copy(hex = null),
            "bytes of another transaction" to bump.copy(hex = COINBASE_HEX),
            "a txid that is not one" to bump.copy(txid = "abc"),
            "no payment replaced" to bump.copy(replaces = emptyList()),
            "a payment the chain never had" to bump.copy(replaces = listOf(COINBASE_TXID, SIGNED_TXID)),
            "itself among the replaced" to bump.copy(replaces = listOf(SIGNED_TXID, OTHER_SIGNED_TXID)),
        )
        for ((case, next) in notNext) {
            val file = FakePlainFile()
            assertEquals(Claim.Written, PendingPayments(file).claim(TEST_CHECK, signed))
            val writes = file.writes
            assertEquals(Swap.NotSaved, PendingPayments(file).swap(TEST_CHECK, signed, next), case)
            assertEquals(writes, file.writes, "no write, $case")
            assertEquals(signed, PendingPayments(file).of(TEST_CHECK), case)
        }
        val file = FakePlainFile()
        assertEquals(Claim.Written, PendingPayments(file).claim(TEST_CHECK, signed))
        val cancel = bump.copy(holdsCancel = true)
        assertEquals(Swap.Written, PendingPayments(file).swap(TEST_CHECK, signed, cancel))
        val again = UnconfirmedSend(COINBASE_TXID, SENT_AT + 120, COINBASE_HEX, listOf(SIGNED_TXID, OTHER_SIGNED_TXID))
        assertEquals(Swap.NotSaved, PendingPayments(file).swap(TEST_CHECK, cancel, again), "a replacement that drops the cancel mark")
        assertEquals(cancel, PendingPayments(file).of(TEST_CHECK))
        assertEquals(Swap.Written, PendingPayments(file).swap(TEST_CHECK, cancel, again.copy(holdsCancel = true)), "one that keeps it")
        assertEquals(Swap.NotSaved, PendingPayments(null).swap(TEST_CHECK, signed, bump), "no file")
        val failing = FakePlainFile()
        assertEquals(Claim.Written, PendingPayments(failing).claim(TEST_CHECK, signed))
        failing.failWrite = true
        assertEquals(Swap.NotSaved, PendingPayments(failing).swap(TEST_CHECK, signed, bump), "a write that fails")
        assertEquals(signed, PendingPayments(failing).of(TEST_CHECK))
    }

    @Test
    fun aClaimNeverWritesBytesThatAreNotItsTransaction() {
        val file = FakePlainFile()
        for (hex in listOf(OTHER_SIGNED_HEX, SIGNED_HEX.dropLast(2), SIGNED_HEX.uppercase(), "zz", "")) {
            assertEquals(Claim.NotSaved, PendingPayments(file).claim(TEST_CHECK, UnconfirmedSend(SIGNED_TXID, SENT_AT, hex)), hex.take(16))
        }
        assertEquals(0, file.writes)
    }

    // C2. The bytes leave with their line, so nothing on the phone can post a payment whose guard settled or that the user gave up on.
    @Test
    fun aSettleTakesTheBytesWithTheLineAndLeavesAnotherWalletsLineWhole() {
        val file = FakePlainFile()
        val payments = PendingPayments(file)
        val other = UnconfirmedSend(OTHER_SIGNED_TXID, SENT_AT + 60, OTHER_SIGNED_HEX)
        assertEquals(Claim.Written, payments.claim(TEST_CHECK, signed))
        assertEquals(Claim.Written, payments.claim(OTHER_CHECK, other))
        assertTrue(payments.settle(TEST_CHECK, signed))
        assertEquals("$OTHER_CHECK $OTHER_SIGNED_TXID ${SENT_AT + 60} $OTHER_SIGNED_HEX\n", file.text, "only the other wallet's line")
        assertTrue(payments.settle(OTHER_CHECK, other))
        assertNull(file.text, "the file once no line is left")
    }

    // R8 S2, the review of 2026-11-06. A settle whose write failed said true, so the screen cleared while the phone still held the
    // guard, and the payment was refused only at the claim, after the owner check and the signing.
    @Test
    fun aSettleWhoseWriteFailsSaysSoAndKeepsTheGuard() {
        val file = FakePlainFile()
        val p = PendingPayments(file)
        val a = UnconfirmedSend(TEST_TXID, SENT_AT)
        assertEquals(Claim.Written, p.claim(TEST_CHECK, a))
        assertEquals(Claim.Written, p.claim(OTHER_CHECK, UnconfirmedSend(TEST_TXID, SENT_AT)))
        file.failWrite = true
        val ok = p.settle(TEST_CHECK, a)
        assertEquals(a, PendingPayments(file).of(TEST_CHECK), "guard still on the file")
        assertFalse(ok, "settle said true although the guard is still on the phone")
    }

    @Test
    fun aSettleWhoseDeleteFailsSaysSoAndKeepsTheGuard() {
        val file = FakePlainFile()
        val payments = PendingPayments(file)
        assertEquals(Claim.Written, payments.claim(TEST_CHECK, send))
        file.failDelete = true
        assertFalse(payments.settle(TEST_CHECK, send), "the settle of the last line, whose delete failed")
        assertEquals(send, payments.of(TEST_CHECK), "the guard after the failed delete")
        for ((case, damaged) in damagedFiles()) {
            damaged.failWrite = true
            assertFalse(PendingPayments(damaged).settle(TEST_CHECK, DamagedGuard), "the clear of a damaged file whose write failed, $case")
            assertEquals(DamagedGuard, PendingPayments(damaged).of(TEST_CHECK), case)
            assertEquals(Claim.Damaged, PendingPayments(damaged).claim(TEST_CHECK, send), case)
            damaged.failWrite = false
            assertTrue(PendingPayments(damaged).settle(TEST_CHECK, DamagedGuard), "the clear once the write works, $case")
            assertNull(PendingPayments(damaged).of(TEST_CHECK), case)
        }
        file.failDelete = false
        assertTrue(payments.settle(TEST_CHECK, send), "the settle once the delete works")
        assertNull(file.text, "the file after the settle")
    }

    @Test
    fun theTxidOfATransactionIsTheOneTheChainGivesIt() {
        assertEquals(SIGNED_TXID, txidOf(SIGNED_HEX), "a P2WPKH payment")
        assertEquals(OTHER_SIGNED_TXID, txidOf(OTHER_SIGNED_HEX), "a taproot spend with a long witness")
        assertEquals(COINBASE_TXID, txidOf(COINBASE_HEX), "a segwit coinbase")
        assertEquals(SIGNED_TXID, txidOf(SIGNED_WITHOUT_WITNESS), "the same payment written without its witness")
        val notOne = listOf(
            "empty" to "",
            "an odd length" to SIGNED_HEX.dropLast(1),
            "uppercase" to SIGNED_HEX.uppercase(),
            "not hex" to "g" + SIGNED_HEX.drop(1),
            "cut short" to SIGNED_HEX.dropLast(2),
            "a byte after it" to SIGNED_HEX + "00",
            "only a version" to "02000000",
            "a count past the end" to "02000000fdffff",
            "a huge count" to "02000000ffffffffffffffffff",
        )
        for ((case, hex) in notOne) assertNull(txidOf(hex), case)
    }

    @Test
    fun aRepostGetsTheBytesOnlyWhileTheFileHoldsThatGuardWithThem() {
        val file = FakePlainFile()
        val payments = PendingPayments(file)
        assertNull(payments.repost(TEST_CHECK, signed) { fail("no line") })
        assertEquals(Claim.Written, payments.claim(TEST_CHECK, signed))
        assertEquals(SIGNED_HEX, payments.repost(TEST_CHECK, signed) { it })
        assertNull(payments.repost(TEST_CHECK, UnconfirmedSend("f".repeat(64), SENT_AT, null)) { fail("another payment of the wallet") })
        assertNull(payments.repost(OTHER_CHECK, signed) { fail("another wallet") })
        val lineOfThree = FakePlainFile().apply { text = "$TEST_CHECK $SIGNED_TXID $SENT_AT\n" }
        assertNull(PendingPayments(lineOfThree).repost(TEST_CHECK, signed) { fail("a line of three") }, "a line of three")
        for ((case, damaged) in damagedFiles()) assertNull(PendingPayments(damaged).repost(TEST_CHECK, signed) { fail(case) }, case)
        assertNull(PendingPayments(null).repost(TEST_CHECK, signed) { fail("no file") })
    }

    // C2, decision 4. While a repost of a payment runs, no settle drops its guard, so no clear can let another payment start while
    // its bytes may still land. Another wallet's guard settles as before, and a repost that threw leaves no mark behind.
    @Test
    fun noSettleDropsAGuardWhileARepostOfItRuns() {
        val file = FakePlainFile()
        val payments = PendingPayments(file)
        val other = UnconfirmedSend(TEST_TXID, SENT_AT)
        assertEquals(Claim.Written, payments.claim(TEST_CHECK, signed))
        assertEquals(Claim.Written, payments.claim(OTHER_CHECK, other))
        payments.repost(TEST_CHECK, signed) {
            assertFalse(PendingPayments(file).settle(TEST_CHECK, signed), "a settle from another instance during the repost")
            assertEquals(signed, payments.of(TEST_CHECK), "the guard during the repost")
            assertTrue(PendingPayments(file).settle(OTHER_CHECK, other), "another wallet's settle during the repost")
        }
        assertFailsWith<IllegalStateException> { payments.repost(TEST_CHECK, signed) { throw IllegalStateException("the post broke") } }
        assertTrue(payments.settle(TEST_CHECK, signed), "the settle once no repost runs")
        assertNull(file.text)
    }

    @Test
    fun aDamagedFileIsAPaymentOfUnknownOutcomeForEveryWallet() {
        for ((case, file) in damagedFiles()) {
            val payments = PendingPayments(file)
            assertEquals(DamagedGuard, payments.of(TEST_CHECK), case)
            assertEquals(DamagedGuard, payments.of(OTHER_CHECK), "another wallet, $case")
        }
    }

    @Test
    fun aClaimOnADamagedFileIsRefusedForEveryWalletAndWritesNothing() {
        for ((case, file) in damagedFiles()) {
            val before = file.text
            assertEquals(Claim.Damaged, PendingPayments(file).claim(TEST_CHECK, send), case)
            assertEquals(Claim.Damaged, PendingPayments(file).claim(OTHER_CHECK, send), "another wallet, $case")
            assertEquals(0, file.writes, "writes, $case")
            assertEquals(before, file.text, "the damaged file, $case")
        }
    }

    // Issue #119. The lost guard may be of a wallet the phone no longer holds, so nothing names it at the clear.
    @Test
    fun theClearOfADamagedFileFreesThatWalletAloneAndEachOtherNeedsItsOwnClearOnce() {
        val bump = UnconfirmedSend(OTHER_SIGNED_TXID, SENT_AT + 60, OTHER_SIGNED_HEX, listOf(SIGNED_TXID))
        for ((case, file) in damagedFiles()) {
            val payments = PendingPayments(file)
            assertTrue(payments.settle(TEST_CHECK, send), "a payment's settle finds no line of its own, $case")
            assertEquals(DamagedGuard, payments.of(TEST_CHECK), "and leaves the damaged file, $case")

            assertTrue(payments.settle(TEST_CHECK, DamagedGuard), case)
            assertNull(payments.of(TEST_CHECK), "the wallet that cleared it, $case")
            assertEquals(Claim.Written, payments.claim(TEST_CHECK, signed), "that wallet pays again, $case")
            assertEquals(DamagedGuard, payments.of(OTHER_CHECK), case)
            assertEquals(Claim.Damaged, payments.claim(OTHER_CHECK, send), case)
            assertEquals(DamagedGuard, assertIs<Swap.Changed>(payments.swap(OTHER_CHECK, signed, bump), case).now)
            assertNull(payments.repost(OTHER_CHECK, signed) { fail(case) }, case)

            assertTrue(payments.settle(OTHER_CHECK, DamagedGuard), case)
            assertEquals(signed, payments.of(TEST_CHECK), "the first wallet's payment outlives the other's clear, $case")
            assertEquals(Claim.Written, payments.claim(OTHER_CHECK, send), case)
            assertTrue(payments.settle(OTHER_CHECK, send), case)
            assertTrue(payments.settle(TEST_CHECK, signed), case)
            val later = PendingPayments(file)
            assertNull(later.of(TEST_CHECK), "one clear is enough, $case")
            assertNull(later.of(OTHER_CHECK), "one clear is enough, $case")
            assertEquals(DamagedGuard, later.of(THIRD_CHECK), "a wallet that comes to the phone once every payment settled, $case")
        }
    }

    // The bytes on the phone, because the next build must read them and an earlier one must find them damaged.
    @Test
    fun theFileAClearLeavesNamesTheDamageFirstThenTheClearedWalletsThenTheGuards() {
        val file = FakePlainFile().apply { text = "garbage\n" }
        val payments = PendingPayments(file)
        assertTrue(payments.settle(TEST_CHECK, DamagedGuard))
        assertEquals("* damaged\n$TEST_CHECK cleared\n", file.text)
        assertEquals(Claim.Written, payments.claim(TEST_CHECK, signed))
        assertTrue(payments.settle(OTHER_CHECK, DamagedGuard))
        assertEquals("* damaged\n$TEST_CHECK cleared\n$OTHER_CHECK cleared\n$TEST_CHECK $SIGNED_TXID $SENT_AT $SIGNED_HEX\n", file.text)
    }

    // A cut at a line's end leaves text that reads, so the mark has to stop every wallet by itself.
    @Test
    fun theMarkAloneStopsEveryWallet() {
        val payments = PendingPayments(FakePlainFile().apply { text = "* damaged\n" })
        for (wallet in listOf(TEST_CHECK, OTHER_CHECK)) {
            assertEquals(DamagedGuard, payments.of(wallet))
            assertEquals(Claim.Damaged, payments.claim(wallet, send))
        }
    }

    @Test
    fun aFileDamagedAgainStopsTheWalletsThatClearedItBeforeToo() {
        for ((case, again) in damagedFiles()) {
            val file = FakePlainFile().apply { text = "garbage\n" }
            val payments = PendingPayments(file)
            for (wallet in listOf(TEST_CHECK, OTHER_CHECK)) assertTrue(payments.settle(wallet, DamagedGuard))
            assertEquals(Claim.Written, payments.claim(TEST_CHECK, signed))
            file.text = again.text
            file.unreadable = again.unreadable
            assertTrue(payments.settle(OTHER_CHECK, DamagedGuard), case)
            assertNull(payments.of(OTHER_CHECK), case)
            assertEquals(DamagedGuard, payments.of(TEST_CHECK), "the clear before spoke for the damage before, $case")
            assertEquals(Claim.Damaged, payments.claim(TEST_CHECK, send), case)
        }
    }

    // A payment's whole life in a file that was damaged: claimed, replaced, posted again and settled, with the damage never lost.
    @Test
    fun noStepOfAPaymentInAFileThatWasDamagedFreesAnotherWallet() {
        val file = FakePlainFile().apply { text = "garbage\n" }
        val payments = PendingPayments(file)
        fun step(name: String, wallet: SingleSigWallet.Unsettled?) {
            assertEquals(wallet, PendingPayments(file).of(TEST_CHECK), name)
            assertEquals(Claim.Damaged, PendingPayments(file).claim(OTHER_CHECK, send), "another wallet, $name")
        }
        assertTrue(payments.settle(TEST_CHECK, DamagedGuard))
        step("cleared", null)
        assertEquals(Claim.Written, payments.claim(TEST_CHECK, signed))
        step("claimed", signed)
        assertIs<Claim.Taken>(payments.claim(TEST_CHECK, send), "a second payment")
        val cancel = UnconfirmedSend(OTHER_SIGNED_TXID, SENT_AT + 60, OTHER_SIGNED_HEX, listOf(SIGNED_TXID), holdsCancel = true)
        assertEquals(Swap.Written, payments.swap(TEST_CHECK, signed, cancel))
        step("replaced", cancel)
        assertEquals(OTHER_SIGNED_HEX, payments.repost(TEST_CHECK, cancel) { hex -> hex.also { assertFalse(payments.settle(TEST_CHECK, cancel)) } })
        step("posted again", cancel)
        assertTrue(payments.settle(TEST_CHECK, signed), "a late settle of the payment it replaced")
        step("settled late", cancel)
        file.failWrite = true
        assertFalse(payments.settle(TEST_CHECK, cancel))
        step("a settle whose write failed", cancel)
        file.failWrite = false
        assertTrue(payments.settle(TEST_CHECK, cancel))
        step("settled", null)
    }

    // The bytes on the phone. Builds from issue #119 on read a cleared wallet's payment beside its "cleared" line.
    @Test
    fun aClearOfTheDamageKeepsTheWalletsOwnPaymentAndMarksItOnce() {
        val bump = UnconfirmedSend(OTHER_SIGNED_TXID, SENT_AT + 60, OTHER_SIGNED_HEX, listOf(SIGNED_TXID))
        for (held in listOf(send, signed, bump, bump.copy(holdsCancel = true))) {
            val file = FakePlainFile().apply { text = "garbage\n" }
            assertTrue(PendingPayments(file).keptForErase(TEST_CHECK, held))
            val line = file.text!!.removePrefix("* damaged\n")
            assertTrue(PendingPayments(file).settle(OTHER_CHECK, DamagedGuard), "another wallet's clear")
            assertEquals("* damaged\n$OTHER_CHECK cleared\n$line", file.text)
            assertTrue(PendingPayments(file).settle(TEST_CHECK, DamagedGuard))
            assertEquals("* damaged\n$OTHER_CHECK cleared\n$TEST_CHECK cleared\n$line", file.text)
            assertEquals(held, PendingPayments(file).of(TEST_CHECK), "it reads back the same")
            val writes = file.writes
            assertTrue(PendingPayments(file).settle(TEST_CHECK, DamagedGuard), "a repeat")
            assertEquals(writes, file.writes, "a repeat writes nothing")
            assertTrue(PendingPayments(file).settle(TEST_CHECK, held))
            assertNull(PendingPayments(file).of(TEST_CHECK), "the damage does not come back")
            assertEquals(DamagedGuard, PendingPayments(file).of("aabb0009"), "every other wallet still stops")
        }
    }

    @Test
    fun aLateClearOfTheDamageChangesNothingInAFileThatWasNeverDamaged() {
        val file = FakePlainFile()
        assertEquals(Claim.Written, PendingPayments(file).claim(TEST_CHECK, signed))
        val before = file.text
        for (wallet in listOf(TEST_CHECK, OTHER_CHECK)) assertTrue(PendingPayments(file).settle(wallet, DamagedGuard))
        assertEquals(before to 1, file.text to file.writes)
    }

    @Test
    fun aFailedClearInAFileThatWasDamagedKeepsThatWalletStoppedAndTheOthersPayments() {
        val file = FakePlainFile().apply { text = "garbage\n" }
        val payments = PendingPayments(file)
        assertTrue(payments.settle(TEST_CHECK, DamagedGuard))
        assertEquals(Claim.Written, payments.claim(TEST_CHECK, signed))
        file.failWrite = true
        assertFalse(payments.settle(OTHER_CHECK, DamagedGuard))
        assertEquals(DamagedGuard, payments.of(OTHER_CHECK))
        assertEquals(signed, payments.of(TEST_CHECK))
        file.failWrite = false
        assertTrue(payments.settle(OTHER_CHECK, DamagedGuard))
        assertNull(payments.of(OTHER_CHECK))
        assertEquals(signed, payments.of(TEST_CHECK))
    }

    // An older record's payment is the one the damage may have hidden, so the file takes it for a wallet whose user cleared nothing yet.
    @Test
    fun anOlderRecordsPaymentMovesIntoAFileThatWasDamagedAndTheWalletIsDamagedAgainOnceItSettlesUnlessItsUserClearedThat() {
        for (clearedFirst in listOf(false, true)) for ((name, file) in damagedFiles()) {
            val case = "$name, clearedFirst=$clearedFirst"
            val payments = PendingPayments(file)
            assertFalse(payments.moved(TEST_CHECK, send), "a damaged file takes nothing, $case")
            assertTrue(payments.settle(OTHER_CHECK, DamagedGuard), case)
            file.failWrite = true
            assertFalse(payments.moved(TEST_CHECK, send), "a write that failed, $case")
            assertEquals(DamagedGuard, payments.of(TEST_CHECK), case)
            file.failWrite = false
            assertTrue(payments.moved(TEST_CHECK, send), case)
            assertTrue(payments.moved(TEST_CHECK, send), "again, as after a save that failed, $case")
            assertFalse(payments.moved(TEST_CHECK, signed), "another payment of the wallet, $case")
            assertEquals(send, payments.of(TEST_CHECK), case)
            assertEquals(send, assertIs<Claim.Taken>(payments.claim(TEST_CHECK, signed), case).earlier)
            if (clearedFirst) {
                assertTrue(payments.settle(TEST_CHECK, DamagedGuard), "a late clear of the damage, $case")
                assertEquals(send, payments.of(TEST_CHECK), "leaves the payment, $case")
            }
            assertTrue(payments.settle(TEST_CHECK, send), case)
            if (!clearedFirst) {
                assertEquals(DamagedGuard, payments.of(TEST_CHECK), case)
                assertEquals(Claim.Damaged, payments.claim(TEST_CHECK, signed), case)
                assertTrue(payments.settle(TEST_CHECK, DamagedGuard), case)
            }
            assertEquals(Claim.Written, payments.claim(TEST_CHECK, signed), case)
        }
    }

    // What the build before issue #119 wrote: a "damaged" line for each wallet it knew of, and nothing for the rest.
    @Test
    fun theDamagedLinesAnEarlierBuildWroteStillStopTheirWalletsAlone() {
        val file = FakePlainFile().apply { text = "$TEST_CHECK damaged\n$OTHER_CHECK damaged\n$THIRD_CHECK $SIGNED_TXID $SENT_AT $SIGNED_HEX\n" }
        val payments = PendingPayments(file)
        assertEquals(DamagedGuard, payments.of(TEST_CHECK))
        assertEquals(Claim.Damaged, payments.claim(TEST_CHECK, send))
        assertFalse(payments.moved(TEST_CHECK, send), "a line of its own that says damaged")
        assertEquals(signed, payments.of(THIRD_CHECK))
        assertNull(payments.of("77777777"), "a wallet with no line")
        assertTrue(payments.settle(TEST_CHECK, DamagedGuard))
        assertNull(payments.of(TEST_CHECK))
        assertEquals(DamagedGuard, payments.of(OTHER_CHECK), "the other line stays")
        assertTrue(payments.settle(OTHER_CHECK, DamagedGuard))
        assertTrue(payments.settle(THIRD_CHECK, signed))
        assertNull(file.text, "the file once no line is left")
    }

    @Test
    fun aPhoneWhoseFileWasNeverDamagedKeepsNothingOnceItsPaymentsSettle() {
        val file = FakePlainFile()
        val payments = PendingPayments(file)
        assertTrue(payments.settle(TEST_CHECK, DamagedGuard), "a clear with nothing to clear")
        assertTrue(payments.settle(TEST_CHECK, send), "a settle with nothing to settle")
        assertEquals(0, file.writes)
        assertEquals(Claim.Written, payments.claim(TEST_CHECK, signed))
        assertNull(payments.of(OTHER_CHECK))
        assertTrue(payments.settle(TEST_CHECK, DamagedGuard), "a late clear of a damage that is gone")
        assertEquals("$TEST_CHECK $SIGNED_TXID $SENT_AT $SIGNED_HEX\n", file.text)
        assertTrue(payments.settle(TEST_CHECK, signed))
        assertNull(file.text, "no file stays")
    }

    @Test
    fun aKeyThatIsNoFingerprintNeverPaysAndFreesNoOtherWallet() {
        for (key in listOf("", "*", TEST_CHECK.uppercase(), TEST_CHECK.drop(1), "${TEST_CHECK}0", "0a1b 3d4", "zzzzzzzz")) {
            for ((case, file) in listOf("a new file" to FakePlainFile()) + damagedFiles()) {
                val payments = PendingPayments(file)
                val before = payments.of(OTHER_CHECK)
                assertTrue(payments.claim(key, send) != Claim.Written, "'$key', $case")
                assertFalse(payments.moved(key, send), "'$key', $case")
                payments.settle(key, DamagedGuard)
                assertTrue(payments.claim(key, send) != Claim.Written, "'$key' after its clear, $case")
                assertEquals(before, payments.of(OTHER_CHECK), "another wallet after the clear of '$key', $case")
            }
        }
    }

    // A wallet took the damaged guard at its bind, and another wallet cleared the file and posted since. The late clear must leave the
    // file that reads again, because it now names a payment that may be out.
    @Test
    fun aLateClearOfADamagedGuardKeepsAFileThatReadsAgain() {
        val file = FakePlainFile()
        val payments = PendingPayments(file)
        assertEquals(Claim.Written, payments.claim(OTHER_CHECK, send))
        payments.settle(TEST_CHECK, DamagedGuard)
        assertEquals(send, payments.of(OTHER_CHECK), "the other wallet's guard")
        assertEquals(send, assertIs<Claim.Taken>(payments.claim(OTHER_CHECK, UnconfirmedSend("f".repeat(64), SENT_AT))).earlier, "a second payment of that wallet")
    }

    @Test
    fun aPhoneWithNoFileHasNoGuardAndKeepsNone() {
        val payments = PendingPayments(null)
        assertNull(payments.of(TEST_CHECK))
        assertEquals(Claim.NotSaved, payments.claim(TEST_CHECK, send))
    }
}

private const val SENT_AT = 1_792_740_720L

/** Another wallet's fingerprint, distinct from [TEST_CHECK]. */
private const val OTHER_CHECK = "9f8e7d6c"

/** A third wallet's fingerprint. */
private const val THIRD_CHECK = "5e4d3c2b"

/** [SIGNED_HEX] with no segwit marker, flag or witness, which are the bytes its txid is the hash of. Cut from it by a Python run. */
private const val SIGNED_WITHOUT_WITNESS =
    "02000000014e1476a453b5bf2d197fe1c55d7d77c578b4eea36cdf114063c882814ec3b2280100000000fdffffff02899f050000000000160014f922f0c9f366" +
        "db682ab541cdcd4de10b289b14bbe8030000000000001600145d8e5de55dc968ddfc31227f5014930f0c7d9a5c06640200"

/** The coinbase of block 481,824, the first block of segwit's period, from `rust/fixtures/proof/mainnet_481824_coinbase_hex_real.txt`. */
private const val COINBASE_HEX =
    "010000000001010000000000000000000000000000000000000000000000000000000000000000ffffffff6403205a07f4d3f9da09acf878c2c9c96c410d6975" +
        "8f0eae0e479184e0564589052e832c42899c867100010000000000000000db9901006052ce25d80acfde2f425443432f20537570706f7274202f4e59412f00" +
        "000000000000000000000000000000000000000000025d322c57000000001976a9142c30a6aaac6d96687291475d7d52f4b469f665a688ac000000000000000026" +
        "6a24aa21a9ed6c3c4dff76b5760d58694147264d208689ee07823e5694c4872f856eacf5a5d801200000000000000000000000000000000000000000000000000000" +
        "00000000000000000000"
private const val COINBASE_TXID = "da917699942e4a96272401b534381a75512eeebe8403084500bd637bd47168b3"

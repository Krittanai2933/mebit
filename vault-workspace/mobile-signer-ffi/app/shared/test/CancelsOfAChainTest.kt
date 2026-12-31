package com.mebit.app.data

import com.mebit.ffi.signer.HotSendResult
import com.mebit.ffi.signer.TxSeen
import com.mebit.ffi.signer.WalletKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Nodes that say [seen] of [tx] and know no other transaction. */
private fun only(tx: SignedTx, seen: TxSeen): (String) -> TxSeen = { if (it == tx.txid) seen else TxSeen.NOT_KNOWN }

/**
 * A user can cancel a payment of unknown outcome more than once, each time for a higher fee, and any transaction of that chain may be the one that a
 * block takes. The guard file says how many of them come before the first cancel ([UnconfirmedSend.beforeCancel]), so a later run of the app never
 * reads a cancel as the payment that it took back, nor a payment or a fee bump of it as cancelled.
 */
class CancelsOfAChainTest {
    /** The transactions of the longest chain here, a payment first. */
    private val txs = listOf(FIRST_TX) + (0x31..0x35).map { n -> relocked(n).let { (txid, hex) -> SignedTx(txid, hex) } }

    /** The guard file's line of a chain of [size] transactions that ends with [mark], and the line on which the file remembers it once its user cleared it. */
    private fun guardLine(guardKey: String, size: Int, mark: String): String =
        "$guardKey ${txs[size - 1].txid} 1000 ${txs[size - 1].hex}" + (if (size > 1) " " + txs.take(size - 1).joinToString(",") { it.txid } else "") + "$mark\n"

    private fun clearedLine(guardKey: String, size: Int, mark: String): String = "$guardKey unseen 1000 ${txs.take(size).joinToString(",") { it.txid }}$mark\n"

    /** The replacements that the user [made] of a payment, oldest first, and the [mark] that ends the line of that chain. */
    private inner class Story(val mark: String, vararg val made: Replacement) {
        val size = made.size + 1
        fun cancels(at: Int) = at > 0 && made[at - 1] == Replacement.Cancel
        override fun toString() = "a payment" + made.joinToString("") { if (it == Replacement.Cancel) ", a cancel" else ", a fee bump" }
    }

    private val stories = listOf(
        Story("", Replacement.FeeBump, Replacement.FeeBump),
        Story(" cancel", Replacement.Cancel),
        Story(" cancel 1", Replacement.Cancel, Replacement.Cancel),
        Story(" cancel 1", Replacement.Cancel, Replacement.Cancel, Replacement.Cancel),
        Story(" cancel 2", Replacement.FeeBump, Replacement.Cancel),
        Story(" cancel 2", Replacement.FeeBump, Replacement.Cancel, Replacement.Cancel),
        Story(" cancel 3", Replacement.FeeBump, Replacement.FeeBump, Replacement.Cancel),
        Story(" cancel 3", Replacement.FeeBump, Replacement.FeeBump, Replacement.Cancel, Replacement.Cancel),
    )

    /** The user replaces the payment that this wallet holds, which the core signs as [tx] and the node answers with [answers]. */
    private fun PayingPhoneWallet.replaces(kind: Replacement, tx: SignedTx, answers: (String) -> HotSendResult = POST_UNKNOWN) {
        if (kind == Replacement.Cancel) cancel = tx else bump = tx
        answer = answers
        assertTrue(chain.prepareReplacementNow(kind, 20), "$this: the core signs the $kind, ${chain.lastError}")
        assertEquals(if (answers === POST_REFUSED) Repost.Refused else Repost.Unknown, chain.postReplacementNow(), "$this: the $kind")
        answer = POST_OUT
    }

    /** A phone wallet after [story]. The node refused each replacement but the last, whose answer was lost. With [restarts] the app was closed before each. */
    private fun after(story: Story, restarts: Boolean = false): PayingPhoneWallet {
        var wallet = PayingPhoneWallet().paysUnknown() as PayingPhoneWallet
        story.made.forEachIndexed { i, kind ->
            if (restarts) wallet = wallet.nextRun() as PayingPhoneWallet
            wallet.replaces(kind, txs[i + 1], if (i == story.made.lastIndex) POST_UNKNOWN else POST_REFUSED)
        }
        assertEquals(guardLine(wallet.guardKey, story.size, story.mark), wallet.file.text, "$story, restarts $restarts: the file")
        return wallet
    }

    /**
     * A new run of the app over the guard file that [file] gives for a wallet's guard key, by the wallet that shows it: a phone wallet, a Jade's and a
     * Safe 7's of that one key, which share the line, and with [several] a several-key wallet, which makes no replacement itself. Each has a phone of its own.
     */
    private fun nextRuns(several: Boolean = false, file: (guardKey: String) -> String): List<Pair<String, PayingWallet>> {
        val phone = phoneWallet()
        val jade = PUBLIC_JADE_WALLET.copy(fingerprint = phone.fingerprint, xpub = phone.xpub)
        fun on(guardKey: String) = FakePlainFile().apply { text = file(guardKey) }
        val oneKey = listOf(
            "a phone wallet" to PayingPhoneWallet(on(phone.guardKey)),
            "a Jade's wallet" to PayingDeviceWallet(on(phone.guardKey), wallet = jade),
            "a Safe 7's wallet" to PayingDeviceWallet(on(phone.guardKey), wallet = jade.copy(kind = WalletKind.TREZOR_SAFE7)),
        )
        for ((name, wallet) in oneKey) assertEquals(phone.guardKey, wallet.guardKey, "$name shares the line")
        val vault = if (several) listOf("a several-key wallet" to PayingVault(on(vaultGuardKey(PayingVault().vault)))) else emptyList()
        return (oneKey + vault).onEach { (_, wallet) ->
            wallet.opensSend()
            wallet.fills(OTHER_PAYEE, 70_000L)
        }
    }

    private val typed = listOf<Any>(OTHER_PAYEE, "0.0007", 70_000L, false)

    /** What the pages of this wallet are told of the guard [txid] when no form lost its payment. */
    private fun PayingWallet.foundUntold(txid: String): FoundTx? = when (this) {
        is PayingPhoneWallet -> chain.foundUntold(txid)
        is PayingDeviceWallet -> chain.foundUntold(txid)
        else -> payments.untold[txid]
    }

    /** The user of a later run reads that [tx] is out, and that it is a cancel when [cancelled] says so. */
    private fun PayingWallet.tells(tx: SignedTx, cancelled: Boolean, where: String) {
        val found = assertNotNull(form.found, "$where: the form names it")
        assertEquals(listOf<Any>(tx.txid, cancelled, true), listOf(found.txid, found.cancelled, found.earlier), "$where: which one, a cancel, of an earlier run")
        assertNull(sent, "$where: nothing for a slip")
        assertEquals(emptyList(), posted, "$where: what this run posted")
    }

    /**
     * In a new run over [chain] of [size] transactions, each of them in a block once. A read of the wallet and the user's clear say the same of it: that
     * it is out, and that it is a cancel when [cancels] says so of its place.
     */
    private fun aReadAndAClearSay(size: Int, story: String, chain: (guardKey: String) -> String, cancels: (at: Int) -> Boolean) {
        val last = txs[size - 1].txid
        for (at in 0 until size) {
            val tx = txs[at]
            for ((name, wallet) in nextRuns(file = chain)) {
                val where = "$story, number ${at + 1} in a block, a read of $name"
                wallet.listed = listing(tx, confirmations = 1u)
                wallet.reads()
                assertNull(wallet.guard, "$where: the guard")
                assertNull(wallet.file.text, "$where: the file")
                assertEquals(FoundTx(tx.txid, cancels(at)), wallet.foundUntold(last), where)
                assertEquals(typed, wallet.typed(), "$where: what is typed")
                assertNull(wallet.form.found, where)
                assertNull(wallet.sent, "$where: nothing for a slip")
            }
            for ((name, wallet) in nextRuns(several = true, chain)) {
                val where = "$story, number ${at + 1} in a block, a clear of $name"
                wallet.knows = only(tx, TxSeen.IN_BLOCK)
                assertEquals(ClearAnswer.Out(tx.txid), wallet.clearGuard(), where)
                assertNull(wallet.guard, "$where: the guard")
                assertNull(wallet.file.text, "$where: the file")
                wallet.tells(tx, cancels(at), where)
            }
        }
    }

    /**
     * In a new run whose file remembers [cleared], a chain of [size] transactions that its user cleared, each of them in a block once. The next payment
     * stops before it leaves, and its user reads the same as in [aReadAndAClearSay]. While a chain with a cancel waits in a mempool nobody says anything.
     */
    private fun theNextPaymentIsTold(size: Int, story: String, cleared: (guardKey: String) -> String, cancels: (at: Int) -> Boolean) {
        for (at in 0 until size) for ((name, wallet) in nextRuns(several = true, cleared)) {
            val where = "$story, cleared, number ${at + 1} in a block, $name"
            assertNull(wallet.guard, "$where: no guard")
            assertTrue(wallet.signs(SECOND_TX), "$where: ${wallet.line}")
            if (cancels(size - 1)) {
                wallet.knows = only(txs[at], TxSeen.UNCONFIRMED)
                assertFalse(wallet.posts(), "$where: in a mempool")
                assertNull(wallet.form.found, "$where: in a mempool")
                assertEquals(EARLIER_WAITS, wallet.line, "$where: in a mempool")
                // A stopped post uses up what a phone wallet signed.
                if (wallet is PayingPhoneWallet) assertTrue(wallet.signs(SECOND_TX), "$where: ${wallet.line}") else assertTrue(wallet.ready, "$where: the signatures stay")
            }
            wallet.knows = only(txs[at], TxSeen.IN_BLOCK)
            assertFalse(wallet.posts(), where)
            wallet.tells(txs[at], cancels(at), where)
            assertNull(wallet.file.text, "$where: once told, nothing is remembered")
        }
    }

    @Test
    fun theNextRunTellsACancelFromAPaymentWhicheverOfThemABlockTook() {
        for (story in stories) for (restarts in listOf(false, true)) {
            after(story, restarts)
            aReadAndAClearSay(story.size, "$story, restarts $restarts", { guardLine(it, story.size, story.mark) }, story::cancels)
        }
    }

    @Test
    fun aChainThatItsUserClearedIsRememberedWithItsCancelsAndStopsTheNextPaymentWithTheRightWords() {
        for (story in stories) {
            val clearsLater = listOf("in the same run" to listOf("" to after(story)), "in the next run" to nextRuns { guardLine(it, story.size, story.mark) })
            for ((run, wallets) in clearsLater) for ((name, wallet) in wallets) {
                assertEquals(ClearAnswer.Cleared, wallet.clearGuard(), "$story, cleared $run $name")
                assertEquals(clearedLine(wallet.guardKey, story.size, story.mark), wallet.file.text, "$story, cleared $run $name")
            }
            theNextPaymentIsTold(story.size, "$story", { clearedLine(it, story.size, story.mark) }, story::cancels)
        }
    }

    // The run that posted the chain knows what each of them was, and its pages have to say the same as a later run's.
    @Test
    fun theRunThatPostedTheChainSaysTheSameWhateverItsFormHolds() {
        for (story in stories) for (at in 0 until story.size) {
            val tx = txs[at]
            for (typesAnother in listOf(true, false)) {
                val where = "$story, number ${at + 1} in a block, another payment typed $typesAnother"
                val wallet = after(story)
                if (typesAnother) wallet.fills(OTHER_PAYEE, 70_000L)
                wallet.listed = listing(tx, confirmations = 1u)
                wallet.reads()
                assertNull(wallet.guard, where)
                assertNull(wallet.file.text, where)
                if (typesAnother) {
                    assertEquals(FoundTx(tx.txid, story.cancels(at)), wallet.foundUntold(txs[story.size - 1].txid), where)
                    assertEquals(typed, wallet.typed(), "$where: what is typed")
                    assertNull(wallet.form.found, where)
                    assertNull(wallet.sent, "$where: nothing for a slip")
                } else {
                    val found = assertNotNull(wallet.form.found, where)
                    assertEquals(listOf<Any>(tx.txid, story.cancels(at), false), listOf(found.txid, found.cancelled, found.earlier), where)
                    assertEquals(emptyMap(), wallet.payments.untold, "$where: the form says it")
                    assertEquals(found.takeUnless { story.cancels(at) }, wallet.sent, "$where: a cancel is nothing for a slip")
                }
            }
            for (typesAnother in listOf(true, false)) {
                val where = "$story, cleared, number ${at + 1} in a block, another payment typed $typesAnother"
                val wallet = after(story)
                assertEquals(ClearAnswer.Cleared, wallet.clearGuard(), where)
                if (typesAnother) wallet.fills(OTHER_PAYEE, 70_000L)
                assertTrue(wallet.signs(SECOND_TX), where)
                wallet.knows = only(tx, TxSeen.IN_BLOCK)
                val before = wallet.posted
                assertFalse(wallet.posts(), where)
                val found = assertNotNull(wallet.form.found, where)
                assertEquals(listOf<Any>(tx.txid, story.cancels(at)), listOf(found.txid, found.cancelled), where)
                assertEquals(before, wallet.posted, "$where: the next payment stays")
                if (story.cancels(at)) assertNull(wallet.sent, "$where: a cancel is nothing for a slip")
            }
        }
    }

    // Which transactions are cancels changes what the pages say, and never when a guard may go: once the chain holds a cancel, only on a block.
    @Test
    fun aChainThatHoldsACancelKeepsItsGuardUntilABlockTakesOneOfItWhateverItsLineSaysOfItsCancels() {
        val chains = stories.map { it.size to it.mark }.filter { it.second.isNotEmpty() } + listOf(3 to " cancel", 4 to " cancel", 4 to " cancel 1-2", 5 to " cancel 1-3")
        for ((size, mark) in chains) for (at in 0 until size) for ((name, wallet) in nextRuns(several = true) { guardLine(it, size, mark) }) {
            val where = "a chain of $size with '$mark', number ${at + 1} in a mempool, $name"
            val guard = assertIs<UnconfirmedSend>(wallet.guard, where)
            val text = guardLine(wallet.guardKey, size, mark)
            fun stays(what: String) {
                assertEquals<Unsettled?>(guard, wallet.guard, "$where, $what: the guard")
                assertEquals(text, wallet.file.text, "$where, $what: the file, byte for byte")
                assertEquals(typed, wallet.typed(), "$where, $what: what is typed")
                assertNull(wallet.form.found, "$where, $what")
                assertEquals(emptyMap(), wallet.payments.untold, "$where, $what")
            }
            wallet.listed = listing(txs[at])
            wallet.reads()
            stays("a read")
            wallet.knows = only(txs[at], TxSeen.UNCONFIRMED)
            assertEquals(ClearAnswer.Waits(txs[at].txid), wallet.clearGuard(), where)
            stays("a clear")
            assertFalse(wallet.signs(SECOND_TX) && wallet.posts(), "$where: no new payment")
            if (wallet is PayingPhoneWallet) assertFalse(wallet.chain.prepareReplacementNow(Replacement.FeeBump, 40), "$where: no fee bump of a cancel")
            // A several-key wallet's send holds no chain with a cancel, so what its repost would do with one is not said here.
            if (wallet !is PayingVault) {
                assertEquals(Repost.Out, wallet.reposts(), "$where: the last cancel goes again")
                assertEquals(listOf(txs[size - 1].txid), wallet.posted, where)
                stays("a repost that is out")
            }
            wallet.listed = listing(txs[at], confirmations = 1u)
            wallet.reads()
            assertNull(wallet.file.text, "$where, then a block")
        }
    }

    private val otherWallet = "9f8e7d6c"
    private val thirdWallet = "5e4d3c2b"

    /** Every end that a line can have, by the size of its chain and what it says of the cancels. */
    private val marks = listOf(
        Triple(2, " cancel", 1..1), Triple(3, " cancel", 1..2), Triple(4, " cancel", 1..3),
        Triple(3, " cancel 1", 1..1), Triple(4, " cancel 1", 1..1), Triple(3, " cancel 2", 2..2), Triple(4, " cancel 2", 2..2), Triple(4, " cancel 3", 3..3),
        Triple(4, " cancel 1-2", 1..2), Triple(5, " cancel 1-2", 1..2), Triple(5, " cancel 1-3", 1..3),
    )

    @Test
    fun aLineReadsBackAsItWasWrittenAndEveryLaterWriteKeepsIt() {
        for ((size, mark, before) in marks) for (damage in listOf("", "* damaged\n$TEST_CHECK cleared\n$otherWallet cleared\n$thirdWallet cleared\n")) {
            val where = "a chain of $size with '$mark'${if (damage.isEmpty()) "" else ", in a file that was damaged"}"
            val guardText = guardLine(TEST_CHECK, size, mark)
            val clearedText = clearedLine(otherWallet, size, mark)
            val file = FakePlainFile().apply { text = damage + guardText + clearedText }
            val chain = txs.take(size).map { it.txid }
            val guard = UnconfirmedSend(chain.last(), 1_000L, txs[size - 1].hex, chain.dropLast(1), holdsCancel = true, beforeCancel = before)
            val payments = PendingPayments(file)
            assertEquals(guard, payments.of(TEST_CHECK), where)
            assertEquals(listOf(Unseen(guard.copy(hex = null), needsBlock = true)), payments.unseen(otherWallet, 1_000L), where)

            val next = UnconfirmedSend(SECOND_TX.txid, 1_000L, SECOND_TX.hex)
            assertEquals(Claim.Written, payments.claim(thirdWallet, next), where)
            assertEquals("$damage$guardText$thirdWallet ${SECOND_TX.txid} 1000 ${SECOND_TX.hex}\n$clearedText", file.text, "$where: once another wallet wrote its guard")
            assertTrue(PendingPayments(file).settle(thirdWallet, next), where)
            assertEquals(damage + guardText + clearedText, file.text, "$where: once that one settled")
            assertEquals(guard, PendingPayments(file).of(TEST_CHECK), where)

            assertTrue(PendingPayments(file).run { settle(TEST_CHECK, guard, NotKnown(1_000L, assertNotNull(postsOf(guard)))) }, where)
            assertEquals(damage + clearedText + clearedLine(TEST_CHECK, size, mark), file.text, "$where: once its user cleared it")
        }
    }

    // The build before wrote the word alone for every chain that holds a cancel. These are its lines, and nothing here writes one with this build.
    @Test
    fun aFileOfTheBuildBeforeTellsAPaymentFromItsOneCancelAndOfALongerChainOnlyThatTheLastOneIsACancel() {
        for (size in 2..4) {
            val onlyTheLast = { at: Int -> at == size - 1 }
            aReadAndAClearSay(size, "a chain of $size of the build before", { guardLine(it, size, " cancel") }, onlyTheLast)
            theNextPaymentIsTold(size, "a chain of $size of the build before", { clearedLine(it, size, " cancel") }, onlyTheLast)
        }
    }

    @Test
    fun everyCancelThatThisBuildAddsToAChainOfTheBuildBeforeIsKnownAndSoIsTheLastOneOfThatBuild() {
        for ((old, mark) in listOf(2 to " cancel 1", 3 to " cancel 1-2", 4 to " cancel 1-3")) {
            val known = { at: Int -> at >= old - 1 }
            val wallet = nextRuns { guardLine(it, old, " cancel") }.first().second as PayingPhoneWallet
            for (size in listOf(old + 1, old + 2)) {
                val where = "a chain of $old of the build before with ${size - old} more"
                wallet.replaces(Replacement.Cancel, txs[size - 1])
                assertEquals(guardLine(wallet.guardKey, size, mark), wallet.file.text, where)
                aReadAndAClearSay(size, where, { guardLine(it, size, mark) }, known)
            }
            assertEquals(ClearAnswer.Cleared, wallet.clearGuard(), mark)
            assertEquals(clearedLine(wallet.guardKey, old + 2, mark), wallet.file.text)
            theNextPaymentIsTold(old + 2, "a chain of $old of the build before with 2 more", { clearedLine(it, old + 2, mark) }, known)
        }
        // A fee bump of the build before, which this build cancels: nothing is unknown of it.
        val wallet = nextRuns { guardLine(it, 2, "") }.first().second as PayingPhoneWallet
        wallet.replaces(Replacement.Cancel, txs[2])
        assertEquals(guardLine(wallet.guardKey, 3, " cancel 2"), wallet.file.text)
    }

    // A cleared chain that the file keeps beside the guard of another payment hears which of its transactions is out from the send that knows it, here one
    // of another line. Of a chain of the build before, that send can know more than the line does.
    @Test
    fun aClearedChainKeptBesideAnotherGuardHearsFromTheSendThatIsOutWhetherItIsACancel() {
        val first = UnconfirmedSend(txs[0].txid, 1_000L, txs[0].hex)
        val cancel = UnconfirmedSend(txs[1].txid, 1_000L, txs[1].hex, listOf(txs[0].txid), holdsCancel = true)
        for (mark in listOf(" cancel 1", " cancel")) for ((out, cancelled) in listOf(first to false, cancel to true)) {
            val where = "a chain that ends '$mark', ${out.txid} is out"
            val file = FakePlainFile().apply { text = "$thirdWallet ${SECOND_TX.txid} 1000 ${SECOND_TX.hex}\n" + clearedLine(TEST_CHECK, 3, mark) }
            val text = file.text
            val payments = PendingPayments(file)
            payments.answered(otherWallet, out)
            assertEquals(text, file.text, "$where: the line stays while the other guard stands")
            assertEquals(FoundTx(out.txid, cancelled), payments.foundUntold(txs[2].txid), where)
        }
    }

    /** By the size of a chain, ends that no build writes. A number that says no more than the word alone does is one of them. */
    private val notWritten = mapOf(
        1 to listOf(" cancel", " cancel 0", " cancel 1", " cancel 1-1"),
        2 to listOf(" cancel 1", " cancel 1-1", " cancel 0", " cancel 2", " cancel 1-2", " cancel 0-1"),
        3 to listOf(
            " cancel 0", " cancel 3", " cancel 1-2", " cancel 2-1", " cancel 01", " cancel x", " cancel +2", " cancel 1-2-3",
            " cancel 1 1", " cancel 2 2", " cancel 1 cancel", " cancel 1 ", " cancel  1", " cancel ", " cancel cancel", " 1", " 2 cancel",
            " cancel 1-1", " cancel 2-2", " cancel 0-1", " cancel 1-3", " cancel -1", " cancel -2", " cancel 1-", " cancel 2-", " cancel 1--2", " cancel -",
            " cancel 1,2", " cancel 1.0", " cancel 1x", " cancel 0x1", " cancel 001", " cancel \u0E51", " cancel 4294967297", " cancel 99999999999999999999",
            " Cancel 1", " CANCEL 1", " cancel1", " cancel\t1", " cancel 1\r",
        ),
        4 to listOf(" cancel 4", " cancel 1-3", " cancel 1-2-3", " cancel 1-1-2", " cancel 1-4", " cancel 3-1", " cancel 01-2", " cancel 1-02", " cancel +1-2", " cancel 1-2 1", " cancel 1- 2"),
    )

    @Test
    fun aLineWhoseNumberNoBuildWritesIsDamagedAndNeverReadsAsNoGuard() {
        val next = UnconfirmedSend(SECOND_TX.txid, 1_000L, SECOND_TX.hex)
        for ((size, ends) in notWritten) for (mark in ends) for ((kind, line) in listOf("a guard" to ::guardLine, "a cleared payment" to ::clearedLine)) {
            val where = "$kind of $size ending '$mark'"
            for (beside in listOf("", "$otherWallet ${SIGNED_TXID.reversed()} 1000\n")) {
                val text = beside + line(TEST_CHECK, size, mark)
                val file = FakePlainFile().apply { this.text = text }
                val payments = PendingPayments(file)
                for (wallet in listOf(TEST_CHECK, otherWallet, thirdWallet)) {
                    assertEquals(DamagedGuard, payments.of(wallet), "$where, $wallet")
                    assertEquals(Claim.Damaged, payments.claim(wallet, next), "$where, $wallet")
                    assertEquals(DamagedGuard, assertIs<Swap.Changed>(payments.swap(wallet, next, next), where).now, "$where, $wallet")
                }
                assertEquals(text to 0, file.text to file.writes, "$where: nothing is written")
            }
            for ((name, wallet) in nextRuns(several = true) { line(it, size, mark) }) {
                val text = wallet.file.text
                assertEquals(DamagedGuard, wallet.guard, "$where, $name")
                wallet.listed = listing(txs[0], confirmations = 1u)
                wallet.reads()
                assertFalse(wallet.signs(SECOND_TX) && wallet.posts(), "$where, $name: no payment")
                assertEquals(DamagedGuard to text, wallet.guard to wallet.file.text, "$where, $name: after a read and a payment that did not go")
                assertEquals(emptyList(), wallet.posted, "$where, $name")
            }
        }
    }
}

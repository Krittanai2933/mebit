package com.mebit.app.data

import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.TxSeen
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.update
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A node that could not say what it knows. */
private val SILENT: (String) -> TxSeen = { error("esplora get: no connection") }

/**
 * The user looked a payment of unknown outcome up in an explorer, found nothing and asks to clear its guard. The app asks the nodes too, about every
 * transaction of the chain, and drops the guard only on their word: that one is out, or that none is known. A wallet of each kind.
 */
class ClearAsksTheNodesTest {
    private val txs = (1..4).map { n -> relocked(n).let { (txid, hex) -> SignedTx(txid, hex) } }

    /** A guard as the file holds it: the transactions of its chain, oldest first, whether the last one is a cancel, and how many come before the first cancel when the file says it. */
    private class Chain(val name: String, val txs: List<SignedTx>, val cancel: Boolean = false, val beforeCancel: Int? = null) {
        val txids = txs.map { it.txid }
        fun line(guardKey: String) = "$guardKey ${txids.last()} 1000 ${txs.last().hex}" +
            (if (txs.size > 1) " ${txids.dropLast(1).joinToString(",")}" else "") + (if (cancel) " cancel" else "") + beforeCancel?.let { " $it" }.orEmpty() + "\n"

        /** Whether the one at [at] is known to be a cancel. */
        fun cancels(at: Int) = cancel && at >= (beforeCancel ?: txs.lastIndex)
    }

    private val chains = listOf(
        Chain("a payment", txs.take(1)),
        Chain("a fee bump", txs.take(2)),
        Chain("a cancel", txs.take(2), cancel = true),
        Chain("a second cancel of a fee bump, in the file of an older build", txs, cancel = true),
        Chain("a second cancel of a fee bump", txs, cancel = true, beforeCancel = 2),
    )

    /** A wallet of each kind in the first moment of a run whose guard file holds [chain], with another payment typed. */
    private fun payersOn(chain: Chain): List<PayingWallet> = everyPayer().map { kind ->
        kind.file.text = chain.line(kind.guardKey)
        kind.nextRun().apply {
            opensSend()
            fills(OTHER_PAYEE, 70_000L)
            clock = 2_000L
            assertEquals(chain.txids.last(), assertIs<UnconfirmedSend>(guard, "$this, ${chain.name}").txid)
        }
    }

    /** What one clear left, against what it found: nothing of a guard that stays may change, and its bytes can still go again. */
    private fun PayingWallet.keeps(chain: Chain, where: String) {
        assertEquals(chain.line(guardKey), file.text, "$where: the file, byte for byte")
        assertEquals(chain.txids.last(), assertIs<UnconfirmedSend>(guard, where).txid, "$where: the guard")
        assertEquals(listOf<Any>(OTHER_PAYEE, "0.0007", 70_000L, false), typed(), "$where: what is typed")
        assertNull(form.found, where)
        assertNull(line, where)
        answer = POST_UNKNOWN
        assertEquals(Repost.Unknown, reposts(), "$where: its bytes go again")
        assertEquals(listOf(chain.txids.last()), posted, where)
        assertEquals(chain.line(guardKey), file.text, "$where: the file after that")
    }

    @Test
    fun aClearThatNoNodeKnowsAnythingAboutDropsTheGuardAndRemembersTheWholeChain() {
        for (chain in chains) for (wallet in payersOn(chain)) {
            val where = "$wallet, ${chain.name}"
            assertEquals(ClearAnswer.Cleared, wallet.clearGuard(), where)
            assertEquals(chain.txids.sorted(), wallet.asked.sorted(), "$where: every transaction is asked about, each once")
            assertNull(wallet.guard, where)
            assertEquals(unseenLine(wallet.guardKey, 2_000L, *chain.txids.toTypedArray(), cancel = chain.cancel, beforeCancel = chain.beforeCancel), wallet.file.text, where)
            assertEquals(listOf<Any>(OTHER_PAYEE, "0.0007", 70_000L, false), wallet.typed(), "$where: what is typed")
            assertEquals(emptyList(), wallet.posted, where)
        }
    }

    // Any transaction of the chain may be the one that is out: the first payment, a fee bump of it, or a cancel.
    @Test
    fun aClearWhoseNodesKnowOneTransactionOfTheChainNamesThatOne() {
        for (chain in chains) for (at in chain.txids.indices) for (seen in listOf(TxSeen.UNCONFIRMED, TxSeen.IN_BLOCK)) for (othersSilent in listOf(false, true)) for (wallet in payersOn(chain)) {
            val out = chain.txids[at]
            val where = "$wallet, ${chain.name}, number ${at + 1} is $seen, others silent $othersSilent"
            wallet.knows = { txid -> if (txid == out) seen else if (othersSilent) SILENT(txid) else TxSeen.NOT_KNOWN }
            val waits = chain.cancel && seen == TxSeen.UNCONFIRMED
            assertEquals(if (waits) ClearAnswer.Waits(out) else ClearAnswer.Out(out), wallet.clearGuard(), where)
            assertEquals(chain.txids.sorted(), wallet.asked.sorted(), "$where: every transaction is asked about, each once, whatever one of them answers")
            if (waits) {
                wallet.keeps(chain, where)
                continue
            }
            assertNull(wallet.guard, "$where: the guard")
            assertNull(wallet.file.text, "$where: the file")
            assertEquals(listOf<Any>("", "", 0L, false), wallet.typed(), "$where: this run cannot know what that payment paid, so the user types anew")
            val found = assertNotNull(wallet.form.found, where)
            assertEquals(out to chain.cancels(at), found.txid to found.cancelled, where)
            assertTrue(found.earlier, where)
            val asked = wallet.asked
            wallet.fills(OTHER_PAYEE, 70_000L)
            assertTrue(wallet.signs(SECOND_TX) && wallet.posts(), "$where: the next payment goes")
            assertEquals(asked, wallet.asked, "$where: with nothing left to ask about")
        }
    }

    @Test
    fun aClearWithOneTransactionThatNoNodeCouldSayChangesNothing() {
        for (chain in chains) for (at in chain.txids.indices) for (wallet in payersOn(chain)) {
            val where = "$wallet, ${chain.name}, no word of number ${at + 1}"
            wallet.knows = { txid -> if (txid == chain.txids[at]) SILENT(txid) else TxSeen.NOT_KNOWN }
            assertEquals(ClearAnswer.NotAsked, wallet.clearGuard(), where)
            assertEquals(chain.txids.sorted(), wallet.asked.sorted(), "$where: another one may still be known")
            wallet.keeps(chain, where)
            wallet.knows = { TxSeen.NOT_KNOWN }
            assertEquals(ClearAnswer.Cleared, wallet.clearGuard(), "$where: once they can say")
        }
    }

    @Test
    fun aClearOfThisRunsOwnPaymentThatIsOutTakesItOffTheForm() {
        for (seen in listOf(TxSeen.UNCONFIRMED, TxSeen.IN_BLOCK)) for (wallet in everyPayer()) {
            val where = "$wallet, $seen"
            wallet.paysUnknown()
            wallet.knows = { seen }
            assertEquals(ClearAnswer.Out(FIRST_TX.txid), wallet.clearGuard(), where)
            assertEquals(listOf<Any>("", "", 0L, false), wallet.typed(), where)
            val found = assertNotNull(wallet.form.found, where)
            assertEquals(listOf(FIRST_TX.txid, FIRST_PAYEE, PAID_SATS, false), listOf(found.txid, found.request.destination, found.amountSats, found.earlier), where)
            assertNull(wallet.guard, where)
            assertNull(wallet.file.text, where)
            assertNull(wallet.line, "$where: no line of a payment that may be out")
            assertEquals(listOf(FIRST_TX.txid), wallet.posted, where)
        }
    }

    // A payment of a build before the txid was kept, and a record that is damaged, name nothing to ask about.
    @Test
    fun aGuardWithNoTxidAndADamagedRecordClearOnTheUsersWordAndAskNobody() {
        for ((name, text) in listOf<Pair<String, (String) -> String>>("no txid" to { "$it  1000\n" }, "damaged" to { "not a guard file" })) for (kind in everyPayer()) {
            kind.file.text = text(kind.guardKey)
            val wallet = kind.nextRun().apply { opensSend() }
            assertNotNull(wallet.guard, "$wallet, $name")
            wallet.knows = SILENT
            assertEquals(ClearAnswer.Cleared, wallet.clearGuard(), "$wallet, $name")
            assertEquals(emptyList(), wallet.asked, "$wallet, $name")
            assertNull(wallet.guard, "$wallet, $name")
            wallet.fills()
            assertTrue(wallet.signs() && wallet.posts(), "$wallet, $name: the next payment")
            assertEquals(emptyList(), wallet.asked, "$wallet, $name: nothing is remembered of a payment that nobody can name")
        }
    }

    // Nodes of another network do not know the payment either, and on their word it would be paid twice.
    @Test
    fun everyQuestionGoesToTheNodesOfTheWalletsOwnNetwork() {
        for (on in KeyNetwork.entries) {
            val wallets = listOf(PayingPhoneWallet(network = on), PayingDeviceWallet(wallet = PUBLIC_JADE_WALLET.copy(network = on)), PayingVault(network = on))
            for (wallet in wallets) {
                val where = "$wallet on $on"
                assertEquals(ClearAnswer.Cleared, wallet.paysUnknown().clearGuard(), where)
                wallet.fills(OTHER_PAYEE)
                assertTrue(wallet.signs(SECOND_TX) && wallet.posts(), "$where: ${wallet.line}")
                assertEquals(listOf(FIRST_TX.txid, FIRST_TX.txid), wallet.asked, where)
            }
        }
    }

    // The rule itself, against a model of it, over every mix of answers for chains of one to four transactions.
    @Test
    fun aChainIsWhatItsBestKnownTransactionIsAndNeverUnknownWhileOneHasNoAnswer() {
        val answers = listOf(TxSeen.IN_BLOCK, TxSeen.UNCONFIRMED, TxSeen.NOT_KNOWN, null)
        for (size in 1..4) for (mix in 0 until answers.pow(size)) for (needsBlock in listOf(false, true)) {
            val said = List(size) { i -> answers[mix / answers.pow(i) % answers.size] }
            val chain = txs.take(size).map { it.txid }
            // Several are asked about at the same time, each on a thread of its own.
            val asked = atomic(emptyList<String>())
            val core = DescribedCore(findTx = { network, txid ->
                assertEquals(KeyNetwork.TEST, network)
                asked.update { it + txid }
                said[chain.indexOf(txid)] ?: error("no answer")
            })
            val send = UnconfirmedSend(chain.last(), 1_000L, replaces = chain.dropLast(1), holdsCancel = size > 1)
            val block = said.lastIndexOf(TxSeen.IN_BLOCK)
            val pool = said.lastIndexOf(TxSeen.UNCONFIRMED)
            val expected = when {
                block >= 0 -> "out ${chain[block]}"
                pool >= 0 -> (if (needsBlock) "waits " else "out ") + chain[pool]
                null in said -> "no answer"
                else -> "not known"
            }
            val seen = when (val s = core.askNodes(KeyNetwork.TEST, send, needsBlock)) {
                is ChainSeen.Out -> "out ${s.txid}"
                is ChainSeen.Waits -> "waits ${s.txid}"
                ChainSeen.NoAnswer -> "no answer"
                ChainSeen.NotKnown -> "not known"
            }
            assertEquals(expected, seen, "$said, needs a block $needsBlock")
            assertEquals(chain.sorted(), asked.value.sorted(), "$said: each is asked about once")
        }
    }

    private fun List<*>.pow(n: Int): Int = (1..n).fold(1) { p, _ -> p * size }
}

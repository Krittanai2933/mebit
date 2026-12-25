package com.mebit.app.data

import androidx.compose.runtime.snapshots.Snapshot
import com.mebit.ffi.signer.HotTx
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [PaymentFoundByReadTest] with the reads and the posts on threads of their own. Each test runs a bounded number of rounds,
 * each on its own phone. A race that needs one instruction of the other thread shows in a few of them, not in every one.
 */
class PaymentFoundByReadConcurrencyTest {
    /** What one frame of the screens would show of [wallet]: whether its guard is up, and whether its form still holds the payment to [payee]. */
    private fun frameOf(wallet: PayingWallet, payee: String = FIRST_PAYEE): Pair<Boolean, Boolean> {
        val frame = Snapshot.takeSnapshot()
        try {
            return frame.enter { (wallet.guard != null) to (wallet.form.destination == payee) }
        } finally {
            frame.dispose()
        }
    }

    /** [wallet]'s payment posted with its answer lost, while one thread reads the wallet and one looks at its frames. Returns whether the post said it is out. */
    private fun answerLostWhileReadsRun(wallet: PayingWallet, where: String): Boolean {
        wallet.fills()
        assertTrue(wallet.signs(), where)
        wallet.answer = { txid ->
            wallet.listed = listing(FIRST_TX)
            POST_UNKNOWN(txid)
        }
        val over = AtomicBoolean(false)
        val out = AtomicBoolean(false)
        val halfDone = AtomicReference<String?>(null)
        atOnce(
            {
                out.set(wallet.post())
                wallet.read()
                over.set(true)
            },
            { while (!over.get()) wallet.read() },
            {
                var stopped = false
                while (!over.get()) {
                    val (guarded, held) = frameOf(wallet)
                    if (guarded) stopped = true else if (stopped && held) halfDone.set("$where: the guard is gone and the form still holds the paid payment")
                }
            },
        )
        assertNull(halfDone.get())
        assertNull(wallet.file.text, "$where: the guard file")
        assertEquals(listOf(FIRST_TX.txid), wallet.posted, where)
        return out.get()
    }

    private fun PayingWallet.lostItsForm(where: String) {
        assertEquals(listOf<Any>("", "", 0L, false), typed(), "$where: the form")
        assertEquals(FIRST_TX.txid, form.found?.txid, where)
    }

    @Test
    fun aPostWhoseAnswerIsLostWhileReadsRunLeavesNeitherGuardNorForm() {
        repeat(ROUNDS) { round ->
            for (wallet in oneKeyPayers()) {
                val where = "$wallet, round $round"
                answerLostWhileReadsRun(wallet, where)
                assertNull(wallet.guard, "$where: the guard")
                assertNull(wallet.line, where)
                wallet.lostItsForm(where)
            }
        }
    }

    @Test
    fun aSeveralKeyPostWhoseAnswerIsLostWhileReadsRunIsSentOnce() {
        repeat(ROUNDS) { round ->
            val wallet = PayingVault()
            val where = "round $round"
            val out = answerLostWhileReadsRun(wallet, where)
            assertTrue(wallet.send.state is VaultSendState.Sent, "$where: ${wallet.send.state}")
            assertFalse(wallet.posts(), "$where: a second tap")
            assertEquals(listOf(FIRST_TX.txid), wallet.posted, where)
            // A post that the read answered for in its last moment opens the slip over the filled form, as any post that went out does.
            if (!out || wallet.form.found != null) wallet.lostItsForm(where)
        }
    }

    @Test
    fun aPostTheNodeRefusedWhileReadsRunIsEitherFoundOrStaysInTheForm() {
        repeat(ROUNDS) { round ->
            for (wallet in everyPayer()) {
                val where = "$wallet, round $round"
                wallet.fills()
                assertTrue(wallet.signs(), where)
                wallet.answer = { txid ->
                    wallet.listed = listing(FIRST_TX)
                    POST_REFUSED(txid)
                }
                val over = AtomicBoolean(false)
                atOnce(
                    {
                        wallet.post()
                        over.set(true)
                    },
                    { while (!over.get()) wallet.read() },
                )
                assertNull(wallet.guard, "$where: the guard")
                assertNull(wallet.file.text, "$where: the guard file")
                if (wallet.form.found == null) {
                    assertEquals(listOf<Any>(FIRST_PAYEE, PAID_SATS), listOf(wallet.form.destination, wallet.form.amountSats), "$where: the form")
                } else {
                    assertEquals("", wallet.form.destination, "$where: the form")
                }
            }
        }
    }

    // Two objects of one wallet share its line of the guard file. A phone wallet and a Jade wallet of the same words have a line each.
    @Test
    fun twoWalletsOfOneKeyPostingAndReadingAtOnceNeverPostOverAGuardOrMixTheirForms() {
        val pairs = listOf<(FakePlainFile, PendingPayments) -> List<PayingWallet>>(
            { f, p -> List(2) { PayingPhoneWallet(f, p) } },
            { f, p -> List(2) { PayingDeviceWallet(f, p) } },
            { f, p -> listOf(PayingPhoneWallet(f, p, PUBLIC_FINGERPRINT), PayingDeviceWallet(f, p)) },
        )
        repeat(ROUNDS) { round ->
            for (make in pairs) {
                val file = FakePlainFile()
                val (one, other) = make(file, PendingPayments(file))
                val chain = AtomicReference(emptyList<HotTx>())
                val unguarded = AtomicReference<String?>(null)
                fun pays(wallet: PayingWallet, tx: SignedTx, payee: String) {
                    wallet.fills(payee)
                    assertTrue(wallet.signs(tx))
                    wallet.answer = { txid ->
                        if ((file.guardOf(guardKeyOf(wallet)) as? UnconfirmedSend)?.txid != txid) unguarded.set("$wallet, round $round: $txid posted without its guard")
                        chain.updateAndGet { it + listing(tx) }
                        POST_UNKNOWN(txid)
                    }
                    wallet.onHistory = { wallet.listed = chain.get() }
                }
                pays(one, FIRST_TX, FIRST_PAYEE)
                pays(other, SECOND_TX, OTHER_PAYEE)
                atOnce(
                    { one.post() },
                    { other.post() },
                    { repeat(3) { one.read() } },
                    { repeat(3) { other.read() } },
                )
                assertNull(unguarded.get())
                repeat(2) {
                    one.reads()
                    other.reads()
                }
                assertNull(file.text, "$one and $other, round $round")
                val oneLine = guardKeyOf(one) == guardKeyOf(other)
                for ((wallet, tx, payee) in listOf(Triple(one, FIRST_TX, FIRST_PAYEE), Triple(other, SECOND_TX, OTHER_PAYEE))) {
                    val where = "$wallet, round $round, $oneLine"
                    assertNull(wallet.guard, "$where: the guard")
                    val out = wallet.posted.isNotEmpty()
                    // The run remembers one post for a line, and the other object's replaced it.
                    if (oneLine && one.posted.isNotEmpty() && other.posted.isNotEmpty()) continue
                    assertEquals(if (out) "" else payee, wallet.form.destination, "$where: the form")
                    assertEquals(tx.txid.takeIf { out }, wallet.form.found?.txid, where)
                }
            }
        }
    }

    private fun guardKeyOf(wallet: PayingWallet) = when (wallet) {
        is PayingPhoneWallet -> wallet.chain.wallet.guardKey
        is PayingDeviceWallet -> wallet.chain.wallet.guardKey
        else -> error("a several-key wallet's object is one send")
    }

    private companion object {
        const val ROUNDS = 400
    }
}

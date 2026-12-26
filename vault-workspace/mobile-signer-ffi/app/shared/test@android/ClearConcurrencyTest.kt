package com.mebit.app.data

import com.mebit.ffi.signer.TxSeen
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * [ClearRacesTest] with the clear and the posts on threads of their own, over nodes that always tell the truth: they know every transaction from the
 * moment it reached them. Each round is a phone of its own, and the two threads start a different distance apart in each.
 */
class ClearConcurrencyTest {
    /** The transactions that reached the nodes, which [wallets] post to and ask. No post gets its answer. */
    private fun nodesOf(wallets: List<PayingWallet>): MutableSet<String> {
        val landed = ConcurrentHashMap.newKeySet<String>()
        for (wallet in wallets) {
            wallet.knows = { if (it in landed) TxSeen.UNCONFIRMED else TxSeen.NOT_KNOWN }
            wallet.answer = { txid ->
                landed += txid
                POST_UNKNOWN(txid)
            }
        }
        return landed
    }

    private fun spin(turns: Int) = repeat(turns) { Thread.onSpinWait() }

    // A clear that no node objects to lets another payment go. Bytes of the first one that another button or wallet sends meanwhile must not join it.
    @Test
    fun noSecondPaymentGoesOutBesideARepostThatRanDuringItsClear() {
        var (second, again) = 0 to 0
        repeat(ROUNDS) { round ->
            for (wallets in everyPayer().map { listOf(it, it) } + listOf(twoOfOneKey(), twoOfOneKey().reversed())) {
                val (clears, acts) = wallets
                val where = "$clears clears, $acts posts again, round $round"
                clears.paysUnknown()
                acts.reads()
                val landed = nodesOf(wallets)
                val end = AtomicReference<ClearAnswer?>(null)
                atOnce(
                    {
                        spin(round % 40 * 25)
                        end.set(clears.clearGuard())
                        if (end.get() == ClearAnswer.Cleared) {
                            clears.fills(OTHER_PAYEE, 55_000L)
                            if (clears.signs(SECOND_TX)) clears.post()
                        }
                    },
                    {
                        spin(round / 40 * 100)
                        acts.postAgain()
                    },
                )
                assertFalse(landed.containsAll(listOf(FIRST_TX.txid, SECOND_TX.txid)), "$where: paid twice")
                if (FIRST_TX.txid in landed) {
                    again++
                    val held = (clears.file.guardOf(clears.guardKey) as? UnconfirmedSend)?.txid
                    // A clear that asked late enough hears of it, and the clear or the repost, whichever ends last, tells the user. Else its guard stays.
                    val told = clears.form.found?.txid
                    assertEquals(FIRST_TX.txid, if (held == null) told else held, "$where: bytes that went with no guard and nobody told, the clear said ${end.get()}")
                }
                if (SECOND_TX.txid in landed) second++
            }
        }
        assertTrue(second > ROUNDS / 10 && again > ROUNDS / 10, "second payments $second, reposts $again")
    }

    // The cancel takes the guard's place, so the clear of the payment that it cancels drops nothing of it.
    @Test
    fun aClearNeverDropsTheGuardOfACancelThatIsPostedMeanwhile() {
        var cancelled = 0
        repeat(ROUNDS) { round ->
            val wallet = PayingPhoneWallet().paysUnknown() as PayingPhoneWallet
            val landed = nodesOf(listOf(wallet))
            assertTrue(wallet.chain.prepareReplacementNow(Replacement.Cancel, 20))
            atOnce(
                {
                    spin(round % 40 * 25)
                    if (wallet.clearGuard() == ClearAnswer.Cleared && wallet.guard == null) {
                        wallet.fills(OTHER_PAYEE, 55_000L)
                        if (wallet.signs(SECOND_TX)) wallet.post()
                    }
                },
                {
                    spin(round / 40 * 100)
                    wallet.chain.postReplacement()
                },
            )
            val where = "round $round, on the nodes ${landed.size}"
            if (CANCEL_TX.txid !in landed) return@repeat
            cancelled++
            val held = assertIs<UnconfirmedSend>(wallet.file.guardOf(wallet.guardKey), where)
            assertEquals(CANCEL_TX.txid to listOf(FIRST_TX.txid), held.txid to held.replaces, where)
            assertFalse(SECOND_TX.txid in landed, "$where: another payment beside a cancel that is not settled")
        }
        assertTrue(cancelled > ROUNDS / 10, "only $cancelled cancels")
    }

    private companion object {
        const val ROUNDS = 400
    }
}

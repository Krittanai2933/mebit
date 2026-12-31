package com.mebit.app.data

import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.HotSendResult
import com.mebit.ffi.signer.HotTx
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.MobileSignerException
import com.mebit.ffi.signer.WalletKind
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Issue #120 with a phone wallet and a Jade wallet of one key at work at the same time, over an older payment that only the explorer
 * knows. Each test runs a bounded number of rounds, each on its own phone, and starts its threads on one latch.
 */
class OlderGuardLookupConcurrencyTest {
    private val fp = fingerprintOfKey(wordsOfKey(1))

    /** Runs every body at once. A thread that fails fails the test, and one that does not end in 30 s is a deadlock. */
    private fun atOnce(vararg bodies: suspend () -> Unit) {
        val go = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>(null)
        val threads = bodies.map { body ->
            thread(isDaemon = true) {
                go.await()
                try {
                    runBlocking { body() }
                } catch (e: Throwable) {
                    failure.set(e)
                }
            }
        }
        go.countDown()
        threads.forEach {
            it.join(30_000)
            check(!it.isAlive) { "a thread did not end in 30 s: deadlock at ${it.stackTrace.take(6)}" }
        }
        failure.get()?.let { throw AssertionError("a thread failed: $it", it) }
    }

    /** Key 1 with a phone wallet and a Jade wallet, and an older payment under its fingerprint that the explorer holds with [confirmations], in a block that is proven, or not at all while null. The Jade wallet's list names it too once [jadeLists]. */
    private inner class TwoWallets {
        val phone = NamedPhone()
        val posts = CopyOnWriteArrayList<String>()
        val confirmations = AtomicReference<UInt?>(null)
        @Volatile var jadeLists = false
        lateinit var app: NamedApp
        lateinit var own: SingleSigRecord
        lateinit var jade: HardwareWallet

        suspend fun open() = apply {
            app = phone.open()
            app.importKey(1)
            own = app.addSingleSig(fp)
            jade = app.addHardware(WalletKind.JADE, fp, AddressType.TAPROOT)
            phone.guards.text = "$fp $SIGNED_TXID 900 $SIGNED_HEX\n"
            app.lookUp = { _, txid -> confirmations.get()?.takeIf { txid == SIGNED_TXID }?.let { HotTx(txid, 0, it, null, blockProven = it > 0u) } }
            app.historyOf = { d -> if (jadeLists && d == jade.descriptor) listOfNotNull(app.lookUp(KeyNetwork.TEST, SIGNED_TXID)) else emptyList() }
            app.post = {
                posts += it
                HotSendResult(it)
            }
        }

        val phoneChain get() = app.singleSigs.chain(own)
        val jadeChain get() = app.hardware.chain(jade)
    }

    @Test
    fun noWalletOfTheKeyPaysBeforeTheExplorerKnowsTheOlderPaymentAndBothPayAfter() = runBlocking {
        repeat(ROUNDS) {
            val p = TwoWallets().open()
            p.app.next = NEW_TXID to NEW_HEX
            val known = AtomicBoolean(false)
            val early = AtomicBoolean(false)
            p.app.post = { txid ->
                if (!known.get()) early.set(true)
                HotSendResult(txid)
            }
            atOnce(
                {
                    Thread.sleep(0, 200_000)
                    known.set(true)
                    p.confirmations.set(1u)
                },
                { repeat(6) { p.app.pay(p.own) } },
                { repeat(6) { p.app.pay(p.jade) } },
            )
            assertFalse(early.get(), "a payment before the explorer knew the older one")
            assertTrue(p.app.pay(p.own) && p.app.pay(p.jade))
            assertNull(p.phone.guards.text)
        }
    }

    // Both cannot be on the way: the cancel is only for a payment that still stops the key, and until a block holds one of the two nothing else may go.
    @Test
    fun aCancelInOneWalletAndASettleInTheOtherNeverLetBothTheCancelAndANewPaymentOut() = runBlocking {
        var cancels = 0
        var payments = 0
        repeat(ROUNDS) { round ->
            val p = TwoWallets().open()
            p.phoneChain.refresh()
            p.jadeChain.refresh()
            p.app.next = OTHER_SIGNED_TXID to OTHER_SIGNED_HEX
            assertTrue(p.phoneChain.prepareReplacement(Replacement.Cancel, 9L))
            p.app.next = NEW_TXID to NEW_HEX
            p.confirmations.set(0u)
            p.jadeLists = true
            atOnce(
                {
                    if (round % 2 == 0) Thread.sleep(0, 1 + round * 700)
                    p.phoneChain.postReplacement()
                },
                { p.app.pay(p.jade) },
            )
            val cancelled = OTHER_SIGNED_TXID in p.posts
            val paid = NEW_TXID in p.posts
            assertFalse(cancelled && paid, "the cancel and a new payment both went to the node: ${p.posts}")
            if (cancelled) {
                cancels++
                assertFalse(p.app.pay(p.jade), "the older payment may still confirm")
                assertEquals(OTHER_SIGNED_TXID, (PendingPayments(p.phone.guards).of(fp) as? UnconfirmedSend)?.txid)
                p.confirmations.set(1u)
                p.phoneChain.refresh()
                assertTrue(p.app.pay(p.jade), "a block holds the older payment")
            }
            if (paid) payments++
        }
        println("rounds where the cancel went: $cancels, where the new payment went: $payments, of $ROUNDS")
    }

    // The refresh and the fee bump both write what the screen shows. Whichever ends last, the file decides, and the next refresh shows what it holds.
    @Test
    fun aRefreshAndAFeeBumpAtOnceNeverLetANewPaymentGoAndTheNextRefreshShowsTheReplacement() = runBlocking {
        var behind = 0
        repeat(ROUNDS) { round ->
            val p = TwoWallets().open()
            p.phoneChain.refresh()
            p.jadeChain.refresh()
            p.app.next = OTHER_SIGNED_TXID to OTHER_SIGNED_HEX
            assertTrue(p.phoneChain.prepareReplacement(Replacement.FeeBump, 9L))
            p.app.next = NEW_TXID to NEW_HEX
            p.app.post = {
                p.posts += it
                throw MobileSignerException.BroadcastUnknown("answer lost")
            }
            atOnce(
                {
                    if (round % 2 == 0) Thread.sleep(0, 1 + round * 300)
                    assertEquals(Repost.Unknown, p.phoneChain.postReplacement())
                },
                { repeat(4) { p.phoneChain.refresh() } },
                { repeat(4) { p.app.pay(p.jade) } },
            )
            assertEquals(listOf(OTHER_SIGNED_TXID), p.posts, "the replacement alone went to the node")
            if ((p.phoneChain.unconfirmedSend as? UnconfirmedSend)?.txid != OTHER_SIGNED_TXID) behind++
            assertFalse(p.app.pay(p.own) || p.app.pay(p.jade))
            for (shown in listOf(p.phoneChain.unconfirmedSend, p.jadeChain.unconfirmedSend)) {
                assertEquals(OTHER_SIGNED_HEX, (shown as? UnconfirmedSend)?.hex)
            }
        }
        println("rounds whose screen was one refresh behind the file: $behind of $ROUNDS")
    }

    private companion object {
        const val ROUNDS = 400
        val NEW_HEX: String = "02000000" + "01" + "11".repeat(32) + "00000000" + "00" + "fdffffff" + "01" + "e803000000000000" + "00" + "00000000"
        val NEW_TXID: String = txidOf(NEW_HEX)!!
    }
}

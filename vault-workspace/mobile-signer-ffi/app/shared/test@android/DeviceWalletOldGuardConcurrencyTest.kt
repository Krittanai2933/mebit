package com.mebit.app.data

import com.mebit.app.Place
import com.mebit.app.WriteMode
import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.HotSendResult
import com.mebit.ffi.signer.MobileSignerException
import com.mebit.ffi.signer.WalletKind
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Issue #125 with a phone wallet and a Jade wallet of one key at work at the same time, over the older payment they share. Each test runs
 * a bounded number of rounds, each on its own phone, and starts its threads on one latch.
 */
class DeviceWalletOldGuardConcurrencyTest {
    private val fp = fingerprintOfKey(wordsOfKey(1))
    private val line = "$fp $SIGNED_TXID 900 $SIGNED_HEX\n"

    /** A phone wallet of key 1 and a Jade wallet of the same words in another address type. */
    private inner class TwoWallets {
        val phone = NamedPhone()
        val posts = CopyOnWriteArrayList<String>()
        lateinit var app: NamedApp
        lateinit var own: SingleSigRecord
        lateinit var jade: HardwareWallet

        suspend fun open(node: (String) -> HotSendResult = { HotSendResult(it) }) = apply {
            app = phone.open()
            app.post = {
                posts += it
                node(it)
            }
            if (app.wallets.listed.isEmpty()) {
                app.importKey(1)
                app.addSingleSig(fp)
                app.addHardware(WalletKind.JADE, fp, AddressType.TAPROOT)
            }
            own = app.singleSigs.all.single()
            jade = app.hardware.all.single()
            app.next = OTHER_SIGNED_TXID to OTHER_SIGNED_HEX
        }

        val phoneChain get() = app.singleSigs.chain(own)
        val jadeChain get() = app.hardware.chain(jade)

        /** Both wallets hold a signed payment, one tap from the node, and neither has met a guard. */
        suspend fun bothSigned() {
            phoneChain.refresh()
            jadeChain.refresh()
            assertTrue(phoneChain.prepare(10_000L, 5L, "tb1qdest"))
            assertTrue(app.signOnDevice(jade))
        }
    }

    @Test
    fun aPhoneWalletAndAJadeOfOneKeyPostingAtOnceNeitherPayOverTheOlderPayment() = runBlocking {
        repeat(ROUNDS) {
            val p = TwoWallets().open()
            p.bothSigned()
            p.phone.guards.text = line
            atOnce({ assertNull(p.phoneChain.post(formOf("tb1qdest", 10_000L))) }, { assertNull(p.jadeChain.post(formOf("tb1qdest", 10_000L))) })
            assertEquals(emptyList(), p.posts.toList())
            assertEquals(line, p.phone.guards.text)
        }
    }

    @Test
    fun postingAtOnceWithNoOlderPaymentBothPayAndLeaveNothingBehind() = runBlocking {
        repeat(ROUNDS) {
            val p = TwoWallets().open()
            p.bothSigned()
            atOnce({ assertNotNull(p.phoneChain.post(formOf("tb1qdest", 10_000L))) }, { assertNotNull(p.jadeChain.post(formOf("tb1qdest", 10_000L))) })
            assertEquals(2, p.posts.size)
            assertNull(p.phone.guards.text)
        }
    }

    /** The clear is one user's word that the older payment is not out, so whichever comes first, nothing goes to the node before it and no guard comes back after it. */
    @Test
    fun aClearInOneWhileTheOtherRefreshesAndPaysNeverBringsTheGuardBack() = runBlocking {
        repeat(ROUNDS) { round ->
            val p = TwoWallets().open()
            p.phone.guards.text = line
            p.phoneChain.refresh()
            p.jadeChain.refresh()
            val cleared = AtomicBoolean(false)
            val early = AtomicBoolean(false)
            p.app.post = {
                if (!cleared.get()) early.set(true)
                HotSendResult(it)
            }
            val exits: GuardExits = if (round % 2 == 0) p.jadeChain else p.phoneChain
            val guard = assertNotNull(exits.unconfirmedSend)
            atOnce(
                {
                    cleared.set(true)
                    assertEquals(ClearAnswer.Cleared, exits.clearNow(guard))
                },
                { repeat(3) { if (round % 2 == 0) p.phoneChain.refresh() else p.jadeChain.refresh() } },
                { if (round % 2 == 0) p.app.pay(p.own) else p.app.pay(p.jade) },
            )
            assertFalse(early.get(), "a payment before the clear")
            p.phoneChain.refresh()
            p.jadeChain.refresh()
            assertNull(p.phoneChain.unconfirmedSend)
            assertNull(p.jadeChain.unconfirmedSend)
            assertEquals(emptyList(), p.phone.guards.guardLines())
            assertTrue(p.app.pay(p.own) && p.app.pay(p.jade))
        }
    }

    /** While the older payment's bytes are on the way to the node, no clear in either wallet can let another payment start. */
    @Test
    fun aClearWhileTheOtherWalletPostsTheOlderPaymentAgainIsRefused() = runBlocking {
        for (byJade in listOf(true, false)) for (lost in listOf(true, false)) {
            val story = "byJade=$byJade, lost=$lost"
            val inNode = CountDownLatch(1)
            val answer = CountDownLatch(1)
            val p = TwoWallets().open { txid ->
                if (txid == SIGNED_TXID) {
                    inNode.countDown()
                    check(answer.await(20, TimeUnit.SECONDS))
                    if (lost) throw MobileSignerException.BroadcastUnknown("answer lost")
                }
                HotSendResult(txid)
            }
            p.phone.guards.text = line
            p.phoneChain.refresh()
            p.jadeChain.refresh()
            val reposter: GuardExits = if (byJade) p.jadeChain else p.phoneChain
            atOnce(
                { assertEquals(if (lost) Repost.Unknown else Repost.Out, reposter.repost(), story) },
                {
                    check(inNode.await(20, TimeUnit.SECONDS))
                    for (exits in listOf<GuardExits>(p.jadeChain, p.phoneChain)) assertEquals(ClearAnswer.NotAsked, exits.clearNow(assertNotNull(exits.unconfirmedSend, story)), story)
                    assertFalse(p.app.pay(p.jade), story)
                    assertFalse(p.app.pay(p.own), story)
                    answer.countDown()
                },
            )
            assertEquals(listOf(SIGNED_TXID), p.posts.toList(), story)
            assertEquals(!lost, p.app.pay(p.jade), story)
            assertEquals(!lost, p.app.pay(p.own), story)
        }
    }

    /**
     * Every call that takes the held-back guards' lock, the session's or the guard file's, from both wallets and from the wallet list at
     * once. The guard is held back in a record that did not install and in the key's own record, so each lock is reached inside the others.
     */
    @Test
    fun theThreeLocksNeverWaitForEachOther() = runBlocking {
        repeat(40) {
            val p = TwoWallets().open()
            val record = v1Bytes(words = wordsOfKey(5).joinToString(" ").encodeToByteArray(), flags = 9, fingerprint = fp.encodeToByteArray()) + sendSection(TEST_TXID.encodeToByteArray(), 900L)
            p.phone.shelf.places.getValue(Place.parse(4)!!).write(record, WriteMode.Create)
            p.phone.guards.text = line
            p.open()
            val session = p.app.wallets.listed.single().session
            val stop = AtomicBoolean(false)
            fun loop(body: suspend () -> Unit): suspend () -> Unit = { while (!stop.get()) body() }
            atOnce(
                {
                    Thread.sleep(50)
                    stop.set(true)
                },
                loop { p.jadeChain.run { refresh(); unconfirmedSend?.let { clearNow(it) } } },
                loop { p.phoneChain.run { refresh(); unconfirmedSend?.let { clearNow(it) } } },
                loop { p.app.pay(p.jade) },
                loop { session.markBackupConfirmed() },
                loop { PendingPayments(p.phone.guards).moved(fp, UnconfirmedSend(SIGNED_TXID, 900L, SIGNED_HEX)) },
                loop { p.app.wallets.unlockEvery("t") },
            )
        }
    }

    private companion object {
        const val ROUNDS = 400
    }
}

/** Runs every body at once. A thread that fails fails the test, and one that does not end in 30 s is a deadlock. */
internal fun atOnce(vararg bodies: suspend () -> Unit) {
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

package com.mebit.app.data

import com.mebit.app.Place
import com.mebit.app.data.SingleSigWallet.UnconfirmedSend
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The held-back older guards ([Wallets] `oldGuards`) are read and written by every send that asks for its guard and by every unlock, on
 * different threads. Each test runs a bounded number of rounds, and each round starts its threads on one latch. The window of a lost
 * update is a few instructions wide, so a round makes one thread hammer the read-and-write for the whole round and the other do the one
 * step that must not be lost. With the lock none of the rounds can lose or bring back a guard. Without it a round does so now and then,
 * so [ROUNDS] is enough to see it. The guard file is never touched by two tests, and each round builds its own phone.
 */
class OldGuardsConcurrencyTest {
    private val g1 = UnconfirmedSend(TEST_TXID, 1_000L)
    private val g2 = UnconfirmedSend(SIGNED_TXID, 2_000L)
    private val other = UnconfirmedSend(OTHER_SIGNED_TXID, 3_000L)

    /** Runs [body] on a new thread and keeps what it throws, so a failure on a worker thread fails the test and not only the worker. */
    private class Worker(body: () -> Unit) {
        private val failure = AtomicReference<Throwable?>(null)
        private val t = thread(start = false) { try { body() } catch (e: Throwable) { failure.set(e) } }
        fun start() = t.start()
        fun join() {
            t.join(30_000)
            check(!t.isAlive) { "a worker did not end in 30 s: deadlock" }
            failure.get()?.let { throw AssertionError("a worker failed: $it", it) }
        }
    }

    private fun guardOf(session: OnboardingSession) = session.unconfirmedSend() as? UnconfirmedSend

    /**
     * A guard that moved and settled, read again by another thread's older copy of the map, must not move back. Thread B asks for the
     * guard of a key whose guard can never move (the file holds another payment of it), so each of its calls reads and writes the map
     * and keeps its stale copy until the store. Thread A moves its own guard once, in the middle of that. Then A's payment settles and
     * its guard is asked for again: the file must not take it a second time.
     */
    @Test
    fun aGuardThatMovedAndSettledNeverComesBackFromAnotherThreadsOlderMap() = runBlocking {
        var comeBack = 0
        var lost = 0
        repeat(ROUNDS) {
            val p = OldGuardPhone().goodKey(1).goodKey(2).oldRecord(3, claims = 1, guard = g1).oldRecord(4, claims = 2, guard = g2)
            assertEquals(Claim.Written, PendingPayments(p.guards).claim(p.fp(2), other))
            p.guards.failWrite = true
            val wallets = p.wallets()
            p.unlock(wallets)
            assertEquals(2, wallets.listed.size)
            val a = wallets.at(Place.FIRST).session
            val b = wallets.at(Place.parse(2)!!).session
            p.guards.failWrite = false

            val ready = AtomicInteger(0)
            val stop = java.util.concurrent.atomic.AtomicBoolean(false)
            val go = CountDownLatch(1)
            val hammer = Worker { go.await(); while (!stop.get()) { b.unconfirmedSend(); ready.incrementAndGet() } }
            val mover = Worker { go.await(); while (ready.get() < 50) Thread.onSpinWait(); a.unconfirmedSend() }
            hammer.start(); mover.start(); go.countDown()
            mover.join(); stop.set(true); hammer.join()

            val pp = PendingPayments(p.guards)
            if (pp.of(p.fp(1)) == null) lost++
            pp.settle(p.fp(1), g1)
            a.unconfirmedSend()
            if (pp.of(p.fp(1)) != null) comeBack++
        }
        assertEquals(0, lost, "a guard that was asked for never reached the file")
        assertEquals(0, comeBack, "a guard that moved and settled came back from an older map")
    }

    /** Two sends at once, each asking for its own guard and moving it: both reach the file, and neither comes back once settled. */
    @Test
    fun twoThreadsMovingTheirOwnGuardsLoseNoneAndBringNoneBack() = runBlocking {
        var lost = 0
        var comeBack = 0
        repeat(ROUNDS) {
            val p = OldGuardPhone().goodKey(1).goodKey(2).oldRecord(3, claims = 1, guard = g1).oldRecord(4, claims = 2, guard = g2)
            p.guards.failWrite = true
            val wallets = p.wallets()
            p.unlock(wallets)
            assertEquals(2, wallets.listed.size)
            val s1 = wallets.at(Place.FIRST).session
            val s2 = wallets.at(Place.parse(2)!!).session
            p.guards.failWrite = false

            val go = CountDownLatch(1)
            val t1 = Worker { go.await(); s1.unconfirmedSend() }
            val t2 = Worker { go.await(); s2.unconfirmedSend() }
            t1.start(); t2.start(); go.countDown(); t1.join(); t2.join()

            val pp = PendingPayments(p.guards)
            if (pp.of(p.fp(1)) == null || pp.of(p.fp(2)) == null) lost++
            pp.settle(p.fp(1), g1)
            pp.settle(p.fp(2), g2)
            s1.unconfirmedSend(); s2.unconfirmedSend()
            if (pp.of(p.fp(1)) != null || pp.of(p.fp(2)) != null) comeBack++
        }
        assertEquals(0, lost, "a guard did not reach the file")
        assertEquals(0, comeBack, "a settled guard moved back into the file")
    }

    /**
     * An unlock installs the guards it read and replaces the whole map. Thread B asks for a held guard again and again, each call
     * storing the map it read. The second unlock finds one more held-back guard, at another place, and that one must still be held when
     * B is done: once the file can take it, the next ask moves it. A guard B's older map overwrote would never move, and its key could be
     * imported and pay twice.
     */
    @Test
    fun anUnlockRunningWhileAnotherThreadAsksForAGuardNeverLosesTheGuardItInstalls() = runBlocking {
        var lost = 0
        repeat(ROUNDS) {
            val p = OldGuardPhone().goodKey(1).goodKey(2).oldRecord(3, claims = 1, guard = g1)
            p.guards.failWrite = true
            val wallets = p.wallets()
            p.unlock(wallets)
            assertEquals(2, wallets.listed.size)
            val s1 = wallets.at(Place.FIRST).session
            val s2 = wallets.at(Place.parse(2)!!).session
            p.oldRecord(4, claims = 2, guard = g2)

            val ready = AtomicInteger(0)
            val stop = java.util.concurrent.atomic.AtomicBoolean(false)
            val go = CountDownLatch(1)
            val hammer = Worker { go.await(); while (!stop.get()) { s1.unconfirmedSend(); ready.incrementAndGet() } }
            hammer.start(); go.countDown()
            while (ready.get() < 50) Thread.onSpinWait()
            val reread = wallets.unlockEvery("t")
            stop.set(true); hammer.join()
            assertTrue(reread is Every.Open, "the second unlock opened: $reread")

            p.guards.failWrite = false
            val held = guardOf(s2)
            if (held?.txid != g2.txid || PendingPayments(p.guards).of(p.fp(2)) == null) lost++
        }
        assertEquals(0, lost, "a guard the unlock installed was lost to another thread's older map")
    }

    /** The unlock and the ask for a guard of its own key at the same moment: whichever comes first, the guard ends up in the file once. */
    @Test
    fun anUnlockAndTheAskForItsOwnGuardAtOnceMoveItOnce() = runBlocking {
        repeat(ROUNDS) {
            val p = OldGuardPhone().goodKey(1).oldRecord(3, claims = 1, guard = g1)
            p.guards.failWrite = true
            val wallets = p.wallets()
            p.unlock(wallets)
            val s1 = wallets.at(Place.FIRST).session
            p.guards.failWrite = false

            val go = CountDownLatch(1)
            val ask = Worker { go.await(); s1.unconfirmedSend() }
            ask.start(); go.countDown()
            val reread = wallets.unlockEvery("t")
            ask.join()
            assertTrue(reread is Every.Open)

            val inFile = assertNotNull(PendingPayments(p.guards).of(p.fp(1)), "the guard is in the file")
            assertEquals(g1.txid, (inFile as UnconfirmedSend).txid)
            assertEquals(1, Regex(g1.txid).findAll(p.guards.text.orEmpty()).count(), "once")
            assertEquals(g1.txid, (s1.unconfirmedSend() as UnconfirmedSend).txid, "and the wallet shows it")
        }
    }

    private companion object {
        const val ROUNDS = 2000
    }
}

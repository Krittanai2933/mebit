package com.mebit.app.data

import com.mebit.ffi.signer.TxSeen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * A repost asks the nodes about each cleared payment on a thread of its own, and a several-key send holds its lock until they all answered. So
 * nothing that has to end before that answer may wait on that lock, and nothing may run under it meanwhile.
 */
class RepostQuestionThreadsTest {
    private val cleared = (1..4).map { relocked(0x30 + it).first }

    /** [kind]'s wallet with a payment of unknown outcome beside [cleared]. */
    private fun waiting(kind: Int): PayingWallet = everyPayer()[kind].run {
        file.text = "$guardKey ${SECOND_TX.txid} 1000 ${SECOND_TX.hex}\n" + cleared.joinToString("") { unseenLine(guardKey, 1_000L, it) }
        nextRun().apply { opensSend() }
    }

    /** The lock that [VaultSend] holds, for [Thread.holdsLock]. */
    private fun lockOf(send: VaultSend): Any = VaultSend::class.java.getDeclaredField("lock").apply { isAccessible = true }.get(send)

    @Test
    fun noThreadThatAsksHoldsTheSendsLockAndNoOtherWorkRunsUnderIt() {
        val wallet = waiting(2) as PayingVault
        val lock = lockOf(wallet.send)
        val askers = ConcurrentHashMap.newKeySet<String>()
        val under = AtomicInteger(0)
        val asking = CountDownLatch(cleared.size)
        val open = CountDownLatch(1)
        wallet.knows = {
            askers += Thread.currentThread().name
            asking.countDown()
            if (Thread.holdsLock(lock)) under.incrementAndGet()
            check(open.await(10, SECONDS)) { "never let go" }
            TxSeen.NOT_KNOWN
        }
        // One thread runs the repost and a hundred other pieces of work, which wait in its queue while it waits for the nodes.
        val one = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val ran = AtomicInteger(0)
        try {
            runBlocking {
                withTimeout(30_000) {
                    val repost = async(one) { wallet.send.repostGuarded() }
                    check(asking.await(10, SECONDS)) { "all are asked at the same time" }
                    val others = List(100) {
                        launch(one) {
                            ran.incrementAndGet()
                            if (Thread.holdsLock(lock)) under.incrementAndGet()
                        }
                    }
                    Thread.sleep(50)
                    assertEquals(0, ran.get(), "work of that thread ran inside the repost")
                    open.countDown()
                    assertEquals(Repost.Out, repost.await())
                    others.forEach { it.join() }
                }
            }
        } finally {
            one.close()
        }
        assertEquals(cleared.size, askers.size, "each on a thread of its own: $askers")
        assertEquals(0, under.get(), "work that ran under the send's lock")
    }

    // The app reposts on Dispatchers.Default. What the same thread started just before waits in that thread's own queue, and may run anywhere but
    // under the lock.
    @Test
    fun workThatTheRepostingThreadStartedBeforeNeverRunsUnderItsLock() {
        val under = AtomicInteger(0)
        val ran = AtomicInteger(0)
        repeat(20) {
            val wallet = waiting(2) as PayingVault
            val lock = lockOf(wallet.send)
            val work: () -> Unit = {
                ran.incrementAndGet()
                if (Thread.holdsLock(lock)) under.incrementAndGet()
            }
            wallet.knows = {
                Thread.sleep(5)
                if (Thread.holdsLock(lock)) under.incrementAndGet()
                TxSeen.NOT_KNOWN
            }
            runBlocking(Dispatchers.Default) {
                withTimeout(30_000) {
                    repeat(50) { launch(if (it % 2 == 0) Dispatchers.Default else Dispatchers.IO) { work() } }
                    assertEquals(Repost.Out, wallet.send.repostGuarded())
                }
            }
        }
        assertEquals(20 * 50 to 0, ran.get() to under.get(), "all of it ran, and none under the send's lock")
    }

    // What else the app does with this wallet while the nodes are asked: a read of it, 5.1 opened anew, the guard file, and another wallet's payment.
    @Test
    fun everythingButTheSendItselfGoesOnWhileTheNodesAreAsked() {
        val file = FakePlainFile()
        val payments = PendingPayments(file)
        val wallet = PayingVault(file, payments)
        file.text = "${wallet.guardKey} ${SECOND_TX.txid} 1000 ${SECOND_TX.hex}\n" + cleared.joinToString("") { unseenLine(wallet.guardKey, 1_000L, it) }
        wallet.opensSend()
        val phone = PayingPhoneWallet(file, payments).apply { fills() }
        val asking = CountDownLatch(cleared.size)
        val open = CountDownLatch(1)
        val send = wallet.send
        wallet.knows = {
            asking.countDown()
            check(open.await(10, SECONDS)) { "never let go" }
            TxSeen.NOT_KNOWN
        }
        runBlocking {
            withTimeout(30_000) {
                val repost = async(Dispatchers.Default) { send.repostGuarded() }
                check(asking.await(10, SECONDS)) { "all are asked at the same time" }
                withTimeout(5_000) {
                    async(Dispatchers.Default) {
                        assertEquals(VaultBusy.Posting to false, send.busy to send.mayLeave)
                        wallet.reads()
                        wallet.opensSend() // another 5.1 of the wallet, which reads the file and follows its payments
                        assertEquals(SECOND_TX.txid, assertIs<UnconfirmedSend>(wallet.guard).txid)
                        assertEquals(cleared.size, payments.unseen(wallet.guardKey, 1_000L).size)
                        assertTrue(phone.signs() && phone.posts(), "a payment of another wallet")
                    }.await()
                }
                assertFalse(repost.isCompleted, "the question is still open")
                open.countDown()
                assertEquals(Repost.Out, repost.await())
            }
        }
        assertEquals(listOf(SECOND_TX.txid), wallet.posted)
    }

    // More reposts at once than threads to run them on, while others hold every thread that the questions use.
    @Test
    fun theQuestionsEndThoughEveryThreadIsTaken() {
        val cores = Runtime.getRuntime().availableProcessors()
        val wallets = List(4 * cores) { waiting(it % 3) }
        for (wallet in wallets) wallet.knows = {
            Thread.sleep(20)
            TxSeen.NOT_KNOWN
        }
        runBlocking {
            withTimeout(60_000) {
                val busy = List(80) { launch(Dispatchers.IO) { Thread.sleep(300) } }
                assertEquals(List(wallets.size) { Repost.Out as Repost }, wallets.map { async(Dispatchers.Default) { it.postAgain() } }.awaitAll())
                busy.forEach { it.join() }
            }
        }
        for (wallet in wallets) assertEquals(cleared.sorted(), wallet.asked.sorted(), "$wallet")
    }

    // The first payment is out from the start. Whatever buttons and reads meet, the second one's bytes leave no more, and no third payment goes untold.
    @Test
    fun noButtonsAtOncePostBesideAClearedPaymentThatIsOut() {
        val stopped = AtomicInteger(0)
        repeat(ROUNDS) { round ->
            for (wallets in everyPayer().map { listOf(it, it) } + listOf(twoOfOneKey(), twoOfOneKey().reversed())) {
                val (first, other) = wallets
                val where = "$first and $other, round $round"
                assertEquals(ClearAnswer.Cleared, first.paysUnknown().clearGuard(), where)
                first.paysUnknown(SECOND_TX, OTHER_PAYEE)
                if (other !== first) other.reads()
                for (wallet in wallets) {
                    wallet.knows = { if (it == FIRST_TX.txid) TxSeen.UNCONFIRMED else TxSeen.NOT_KNOWN }
                    wallet.listed = listing(FIRST_TX)
                }
                fun waits(turns: Int) = repeat(turns) { Thread.onSpinWait() }
                atOnce(
                    { if (first.postAgain() is Repost.Stopped) stopped.incrementAndGet() },
                    {
                        waits(round % 20 * 50)
                        if (other.postAgain() is Repost.Stopped) stopped.incrementAndGet()
                    },
                    {
                        waits(round / 20 * 100)
                        if (other.guard != null && other.clearGuard() == ClearAnswer.Cleared) {
                            other.fills(OTHER_PAYEE, 44_000L)
                            if (other.signs(SignedTx(relocked(9).first, relocked(9).second)) && other.post()) error("$where: a payment that nobody was told of the first one for")
                        }
                    },
                    { if (round % 2 == 0) first.read() },
                )
                assertEquals(listOf(FIRST_TX.txid, SECOND_TX.txid), (first.posted + (if (other === first) emptyList() else other.posted)), "$where: only what left before")
            }
        }
        assertTrue(stopped.get() > ROUNDS, "only $stopped stops")
    }

    private companion object {
        const val ROUNDS = 200
    }
}

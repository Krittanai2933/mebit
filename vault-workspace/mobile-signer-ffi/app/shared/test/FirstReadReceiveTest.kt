package com.mebit.app.data

import com.mebit.ffi.signer.HotScan
import com.mebit.ffi.signer.HotWalletSnapshot
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.MobileSignerException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val KEPT = "tb1qkeptbythescanofthelastrun"
private const val NEWER = "tb1qhandedoutbythefirstread"
private const val LATER = "tb1qhandedoutbythesecondread"

private fun answer(address: String, scan: HotScan = HotScan.COMPLETE): () -> HotWalletSnapshot =
    { HotWalletSnapshot(address, 50_000uL, 40_000uL, KeyNetwork.TEST, scan) }

/** One read of a wallet by the core, which blocks its thread from [began] until the test gives its [answer], as a host that hangs does. */
internal class SlowRead {
    val began = CompletableDeferred<Unit>()
    val answer = CompletableDeferred<() -> HotWalletSnapshot>()

    fun run(): HotWalletSnapshot {
        began.complete(Unit)
        return runBlocking { withTimeout(10_000) { answer.await() } }()
    }
}

/** A core whose every read of a wallet hangs until the test answers it, and which gives [kept] with no request. [asked] is what it was asked, in order. */
internal class SlowCore(var kept: () -> String) {
    val reads = List(4) { SlowRead() }
    val asked = mutableListOf<String>()
    private var next = 0

    val core = DescribedCore(
        snapshot = { descriptor, network ->
            asked += "snapshot $descriptor $network"
            reads[next++].run()
        },
        history = { _, _ -> emptyList() },
        lastReceive = { descriptor, network ->
            asked += "lastReceive $descriptor $network"
            kept()
        },
        findTx = ASKS_NO_NODE,
    )
}

/**
 * GitHub issue #152 on a phone: a wallet's first read of a run can wait on a host for minutes, and Receive showed address 0, an already used
 * one, until it ended. A phone key's wallet and a device's are two classes with the same promise, so each test runs on both.
 */
class FirstReadReceiveTest {
    private class Case(val name: String, val descriptor: String, val address0: String, val slow: SlowCore, val wallet: HomeSource) {
        fun refreshIn(scope: CoroutineScope): Job = scope.launch(Dispatchers.Default) { wallet.refresh() }

        suspend fun began(read: Int) = slow.reads[read].began.awaitSoon()

        fun answer(read: Int, with: () -> HotWalletSnapshot) = slow.reads[read].answer.complete(with)

        fun timesAskedForTheKeptOne() = slow.asked.count { it.startsWith("lastReceive") }
    }

    /** [test] on a wallet of each class made as an app start makes it, whose core gives what [kept] gives for the wallet's address 0. */
    private fun onBothKinds(kept: (address0: String) -> String = { KEPT }, test: suspend CoroutineScope.(Case) -> Unit) = runBlocking {
        val record = phoneWallet()
        val ofThePhone = SlowCore { kept(record.address) }
        val phone = PhoneSingleSigChain(record, keyLink = { PhoneKeyLink.Missing }, payments = PendingPayments(FakePlainFile()), core = ofThePhone.core, nowSeconds = { 1_000L })
        test(Case("a phone key's wallet", record.descriptor, record.address, ofThePhone, phone))

        val ofTheJade = SlowCore { kept(PUBLIC_JADE_WALLET.address) }
        val jade = DescribedWallet(PUBLIC_JADE_WALLET, PendingPayments(FakePlainFile()), HardwareLink(null, KeyNetwork.TEST) { error("no device") }, ofTheJade.core, { 1_000L })
        test(Case("a Jade's wallet", PUBLIC_JADE_WALLET.descriptor, PUBLIC_JADE_WALLET.address, ofTheJade, jade))
    }

    @Test
    fun receiveShowsTheKeptAddressWhileTheFirstReadHangs() = onBothKinds { case ->
        val refresh = case.refreshIn(this)
        case.began(0)
        assertEquals(KEPT, case.wallet.receiveAddress, "${case.name}: while no host has answered")
        assertTrue(case.wallet.addressIsReal, case.name)
        assertEquals(WalletMode.Demo, case.wallet.mode, "${case.name}: nothing was read yet")
        assertFalse(case.wallet.balanceKnown, case.name)
        assertEquals(listOf("lastReceive ${case.descriptor} TEST", "snapshot ${case.descriptor} TEST"), case.slow.asked, case.name)

        case.answer(0, answer(NEWER))
        refresh.join()
        assertEquals(NEWER to WalletMode.Live, case.wallet.receiveAddress to case.wallet.mode, "${case.name}: the read's own address once it ends")
    }

    @Test
    fun aWalletNothingHasReadHasNoAddress() = onBothKinds { case ->
        assertEquals("", case.wallet.receiveAddress, "${case.name}: address 0 may be a used one, so it is not shown before the core is asked")
        assertFalse(case.wallet.addressIsReal, case.name)
        assertEquals(WalletMode.Demo, case.wallet.mode, case.name)
    }

    @Test
    fun aNewWalletShowsAddress0WithoutAnAnswer() = onBothKinds(kept = { address0 -> address0 }) { case ->
        val refresh = case.refreshIn(this)
        case.began(0)
        assertEquals(case.address0, case.wallet.receiveAddress, case.name)
        case.answer(0, answer(case.address0))
        refresh.join()
        assertEquals(case.address0, case.wallet.receiveAddress, case.name)
    }

    @Test
    fun aCoreThatCannotSayLeavesAddress0WithoutAnAnswer() = onBothKinds(kept = { throw MobileSignerException.InvalidPsbtJson("descriptor: no") }) { case ->
        val refresh = case.refreshIn(this)
        case.began(0)
        assertEquals(case.address0, case.wallet.receiveAddress, case.name)
        case.answer(0) { throw MobileSignerException.Network("esplora: unreachable") }
        refresh.join()
        assertEquals(case.address0 to WalletMode.Unavailable, case.wallet.receiveAddress to case.wallet.mode, case.name)
    }

    @Test
    fun aKeptAddressNeverReplacesTheOneAReadGave() = onBothKinds { case ->
        val first = case.refreshIn(this)
        case.answer(0, answer(NEWER))
        first.join()
        val second = case.refreshIn(this)
        case.began(1)
        assertEquals(NEWER, case.wallet.receiveAddress, "${case.name}: while the second read hangs")
        case.answer(1, answer(LATER))
        second.join()
        assertEquals(LATER, case.wallet.receiveAddress, case.name)
        assertEquals(1, case.timesAskedForTheKeptOne(), "${case.name}: only while no address is known")
    }

    @Test
    fun refreshesThatOverlapRunInTurnAndOnlyMoveTheAddressOn() = onBothKinds { case ->
        val both = listOf(case.refreshIn(this), case.refreshIn(this))
        case.began(0)
        assertEquals(KEPT, case.wallet.receiveAddress, case.name)
        assertFalse(case.slow.reads[1].began.isCompleted, "${case.name}: the second waits for the first")
        case.answer(0, answer(NEWER, HotScan.CONTINUING))
        case.began(1)
        assertEquals(NEWER, case.wallet.receiveAddress, "${case.name}: the second starts from what the first read")
        case.answer(1, answer(LATER))
        both.forEach { it.join() }
        assertEquals(LATER, case.wallet.receiveAddress, case.name)
        assertEquals(1, case.timesAskedForTheKeptOne(), case.name)
    }

    @Test
    fun aReadThePageLeftGoesOnAndTheNextVisitShowsTheKeptAddressThenItsAnswer() = onBothKinds { case ->
        val left = case.refreshIn(this)
        case.began(0)
        left.cancel()
        val back = case.refreshIn(this)
        assertEquals(KEPT, case.wallet.receiveAddress, "${case.name}: back on Receive during the read")
        case.answer(0, answer(NEWER))
        case.began(1)
        assertEquals(NEWER to WalletMode.Live, case.wallet.receiveAddress to case.wallet.mode, "${case.name}: the read that the page left still counts")
        case.answer(1, answer(LATER))
        back.join()
        assertEquals(LATER, case.wallet.receiveAddress, case.name)
    }

    @Test
    fun aRefreshLeftWhileItWaitsForAnotherChangesNothing() = onBothKinds { case ->
        val first = case.refreshIn(this)
        case.began(0)
        val waiting = case.refreshIn(this)
        waiting.cancelAndJoin()
        case.answer(0, answer(NEWER))
        first.join()
        assertEquals(NEWER to WalletMode.Live, case.wallet.receiveAddress to case.wallet.mode, case.name)
        assertFalse(case.slow.reads[1].began.isCompleted, case.name)
    }

    /** A read cut short can prove a payment before it fails, and the core's kept address then moves past it. */
    @Test
    fun aFirstReadThatFailsShowsTheAddressTheCoreKeepsAfterIt() = onBothKinds { case ->
        val refresh = case.refreshIn(this)
        case.began(0)
        assertEquals(KEPT, case.wallet.receiveAddress, case.name)
        case.slow.kept = { NEWER }
        case.answer(0) { throw MobileSignerException.Network("esplora: unreachable") }
        refresh.join()
        assertEquals(NEWER to WalletMode.Unavailable, case.wallet.receiveAddress to case.wallet.mode, case.name)
    }

    /** The core answers from the scan file, which can take a moment. No address is shown until it does, never a guess of address 0. */
    @Test
    fun whileTheCoreCannotAnswerYetThereIsNoAddress() = onBothKinds { case ->
        val asked = CompletableDeferred<Unit>()
        val free = CompletableDeferred<Unit>()
        case.slow.kept = {
            asked.complete(Unit)
            runBlocking { free.awaitSoon() }
            KEPT
        }
        val refresh = case.refreshIn(this)
        asked.awaitSoon()
        assertEquals("" to false, case.wallet.receiveAddress to case.wallet.addressIsReal, case.name)
        free.complete(Unit)
        case.began(0)
        assertEquals(KEPT, case.wallet.receiveAddress, case.name)
        case.answer(0, answer(NEWER))
        refresh.join()
    }
}

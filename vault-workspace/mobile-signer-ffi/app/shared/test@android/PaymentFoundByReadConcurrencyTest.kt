package com.mebit.app.data

import androidx.compose.runtime.snapshots.Snapshot
import com.mebit.ffi.signer.HotTx
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport
import kotlin.concurrent.thread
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
        // Compose takes longer over a step the more snapshots were made since it began, and frames with no pause between them make a million a second.
        LockSupport.parkNanos(1_000)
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

    /** The next post of [wallet] gets no answer, and [chain], which its reads list, has it from then on. [unguarded] says that it left with no guard. */
    private fun PayingWallet.postsTo(chain: AtomicReference<List<HotTx>>, tx: SignedTx, unguarded: AtomicReference<String?>, where: String) {
        answer = { txid ->
            if ((file.guardOf(guardKeyOf(this)) as? UnconfirmedSend)?.txid != txid) unguarded.set("$where: $txid posted without its guard")
            chain.updateAndGet { it + listing(tx) }
            POST_UNKNOWN(txid)
        }
        onHistory = { listed = chain.get() }
    }

    // Two wallets of one key, a line of the guard file and a form each.
    @Test
    fun twoWalletsOfOneKeyPostingAndReadingAtOnceNeverPostOverAGuardOrMixTheirForms() {
        repeat(ROUNDS) { round ->
            val file = FakePlainFile()
            val payments = PendingPayments(file)
            val one = PayingPhoneWallet(file, payments, PUBLIC_FINGERPRINT)
            val other = PayingDeviceWallet(file, payments)
            val chain = AtomicReference(emptyList<HotTx>())
            val unguarded = AtomicReference<String?>(null)
            val sends = listOf(Triple(one, FIRST_TX, FIRST_PAYEE), Triple(other, SECOND_TX, OTHER_PAYEE))
            for ((wallet, tx, payee) in sends) {
                wallet.fills(payee)
                assertTrue(wallet.signs(tx))
                wallet.postsTo(chain, tx, unguarded, "$wallet, round $round")
            }
            atOnce({ one.post() }, { other.post() }, { repeat(3) { one.read() } }, { repeat(3) { other.read() } })
            assertNull(unguarded.get())
            repeat(2) { sends.forEach { it.first.reads() } }
            assertNull(file.text, "round $round")
            for ((wallet, tx, _) in sends) {
                val where = "$wallet, round $round"
                assertNull(wallet.guard, "$where: the guard")
                assertEquals(listOf(tx.txid), wallet.posted, where)
                assertEquals("", wallet.form.destination, "$where: the form")
                assertEquals(tx.txid, wallet.form.found?.txid, where)
            }
        }
    }

    // A read can still run for the object of a wallet that was removed, and its last post too. The wallet added in its place holds the same payment, signed again.
    @Test
    fun twoObjectsOfOneWalletThatPostTheirFormsPaymentAtOncePayItOnce() {
        val ofPhonesKey = phoneWallet().let { PUBLIC_JADE_WALLET.copy(fingerprint = it.fingerprint, xpub = it.xpub) }
        val pairs = listOf<(FakePlainFile, PendingPayments) -> List<PayingWallet>>(
            { f, p -> List(2) { PayingPhoneWallet(f, p) } },
            { f, p -> List(2) { PayingDeviceWallet(f, p) } },
            { f, p -> listOf(PayingPhoneWallet(f, p), PayingDeviceWallet(f, p, ofPhonesKey)) },
        )
        repeat(ROUNDS) { round ->
            for (make in pairs) {
                val file = FakePlainFile()
                val (one, other) = make(file, PendingPayments(file))
                val chain = AtomicReference(emptyList<HotTx>())
                val unguarded = AtomicReference<String?>(null)
                val where = "$one and $other, round $round"
                one.fills()
                for ((wallet, tx) in listOf(one to FIRST_TX, other to SECOND_TX)) {
                    assertTrue(wallet.signs(tx), where)
                    wallet.postsTo(chain, tx, unguarded, where)
                }
                atOnce({ one.post() }, { other.post() }, { repeat(3) { one.read() } }, { repeat(3) { other.read() } })
                assertNull(unguarded.get())
                repeat(2) {
                    one.reads()
                    other.reads()
                }
                val out = one.posted + other.posted
                assertEquals(1, out.distinct().size, "$where: paid once, not $out")
                assertNull(file.text, where)
                for (wallet in listOf(one, other)) {
                    assertNull(wallet.guard, "$where: the guard")
                    assertEquals("", wallet.form.destination, "$where: the form")
                    assertEquals(out.first(), wallet.form.found?.txid, where)
                }
            }
        }
    }

    private fun PayingWallet.chainOf(): GuardExits = when (this) {
        is PayingPhoneWallet -> chain
        is PayingDeviceWallet -> chain
        else -> error("a several-key wallet's object is one send")
    }

    private fun guardKeyOf(wallet: PayingWallet) = when (wallet) {
        is PayingPhoneWallet -> wallet.chain.wallet.guardKey
        is PayingDeviceWallet -> wallet.chain.wallet.guardKey
        is PayingVault -> vaultGuardKey(wallet.vault)
        else -> error("no other kind")
    }

    @Test
    fun aSeveralKeyPostWhoseAnswerIsLostWhileReadsRunHoldsNoGuard() {
        repeat(10 * ROUNDS) { round ->
            val wallet = PayingVault()
            answerLostWhileReadsRun(wallet, "round $round")
            assertNull(wallet.guard, "round $round: the guard, with ${wallet.send.state::class.simpleName} and nothing in the file")
            assertNull(wallet.line, "round $round")
        }
    }

    @Test
    fun aSeveralKeyPostTheNodeRefusedWhileReadsRunIsSentOnceAReadFoundIt() {
        repeat(10 * ROUNDS) { round ->
            val wallet = PayingVault().apply { fills() }
            assertTrue(wallet.signs(), "round $round")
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
            if (wallet.form.found != null) assertTrue(wallet.send.state is VaultSendState.Sent, "round $round: a payment that is out is ${wallet.send.state}")
        }
    }

    // The guard stands until a read finds the payment, and the form is empty from that moment on. A user who taps on through it finds no gap.
    // A tap that writes the wallet's line while the read writes its balance can make that read count as failed, and then the next one finds it.
    @Test
    fun aPaymentWhoseGuardStandsIsNeverPaidAgainByTapsWhileReadsFindIt() {
        repeat(ROUNDS) { round ->
            for (wallet in everyPayer()) {
                val where = "$wallet, round $round"
                wallet.paysUnknown()
                wallet.listed = listing(FIRST_TX)
                wallet.signsNext(SECOND_TX)
                val over = AtomicBoolean(false)
                atOnce(
                    {
                        var reads = 0
                        do wallet.read() while (wallet.file.text != null && ++reads < 50)
                        over.set(true)
                    },
                    {
                        var after = 0
                        while (after < 3) {
                            if (over.get()) after++
                            if (wallet.review() && wallet.sign()) wallet.post()
                        }
                    },
                )
                assertEquals(listOf(FIRST_TX.txid), wallet.posted, where)
                assertNull(wallet.file.text, "$where: the guard file")
                wallet.lostItsForm(where)
            }
        }
    }

    // After the clear the user may pay again, until the read that began before it takes the payment off the form.
    @Test
    fun aPaymentSignedAgainIsClaimedOnlyWhileItsFormStillHoldsIt() {
        repeat(ROUNDS) { round ->
            for (wallet in everyPayer()) {
                val where = "$wallet, round $round"
                wallet.paysUnknown()
                val signed = CountDownLatch(1)
                val judged = CountDownLatch(1)
                wallet.onHistory = {
                    judged.countDown()
                    signed.await()
                    wallet.listed = listing(FIRST_TX)
                }
                val late = AtomicReference<String?>(null)
                atOnce(
                    { wallet.read() },
                    {
                        judged.await()
                        check(wallet.clearGuard() == ClearAnswer.Cleared && wallet.signs(SECOND_TX)) { where }
                        // A claim writes inside the lock, so what the form holds here is what it held when the claim asked it.
                        wallet.file.onText = { next ->
                            val claims = SECOND_TX.txid in next && SECOND_TX.txid !in wallet.file.text.orEmpty()
                            if (claims && wallet.form.destination.isEmpty()) late.set("$where: a guard is written for a payment that its form lost")
                        }
                        signed.countDown()
                        repeat(round % 40) { Thread.onSpinWait() }
                        wallet.post()
                    },
                )
                assertNull(late.get())
                val second = SECOND_TX.txid in wallet.posted
                assertNull(wallet.guard, "$where: the guard")
                assertNull(wallet.file.text, "$where: the guard file")
                if (!second) wallet.lostItsForm(where)
            }
        }
    }

    // The wallets of one phone share the guard file and its lock, and a several-key send holds one of its own. The main thread calls some of these,
    // so every order in which they take the locks must come back, and no payment may leave without its guard on the way.
    @Test
    fun everyOrderOfTheLocksComesBack() {
        repeat(ROUNDS / 4) { round ->
            val file = FakePlainFile()
            val payments = PendingPayments(file)
            val wallets = listOf(PayingPhoneWallet(file, payments), PayingDeviceWallet(file, payments), PayingVault(file, payments))
            val unguarded = AtomicReference<String?>(null)
            val firsts = wallets.mapIndexed { i, wallet -> wallet to relocked(0x30 + i).let { (txid, hex) -> SignedTx(txid, hex) } }.toMap()
            for ((i, wallet) in wallets.withIndex()) {
                // Two wallets never post one transaction, and a repost of it holds every guard that names it.
                wallet.paysUnknown(firsts.getValue(wallet))
                wallet.listed = listing(firsts.getValue(wallet))
                wallet.signsNext(relocked(0x40 + i).let { (txid, hex) -> SignedTx(txid, hex) })
                wallet.answer = { txid ->
                    // The same bytes sent once more need no guard. The file is read first, because an answer to those bytes drops the guard at any moment.
                    val guarded = (file.guardOf(guardKeyOf(wallet)) as? UnconfirmedSend)?.txid == txid
                    if (!guarded && wallet.posted.count { it == txid } == 1) unguarded.set("$wallet, round $round: $txid posted without its guard")
                    POST_OUT(txid)
                }
            }
            val bodies = wallets.flatMap { wallet ->
                listOf<suspend () -> Unit>(
                    { repeat(5) { wallet.read() } },
                    {
                        repeat(5) {
                            wallet.fills()
                            if (wallet.review() && wallet.sign()) wallet.post()
                        }
                    },
                    {
                        repeat(5) {
                            wallet.postAgain()
                            // No screen offers the clear while the second payment is on its way.
                            val first = (wallet.guard as? UnconfirmedSend)?.takeIf { it.txid == firsts.getValue(wallet).txid }
                            if (first != null) if (wallet is PayingVault) wallet.clearGuard() else wallet.chainOf().clearNow(first)
                        }
                    },
                    {
                        repeat(20) {
                            wallet.form.takeTiers(LiveFeeTiers(1, 2L + it, 40, live = true), 1_000_000)
                            wallet.form.destination = FIRST_PAYEE
                            wallet.payments.run { untold[firsts.getValue(wallet).txid] ?: foundUntold(firsts.getValue(wallet).txid) }
                            frameOf(wallet)
                        }
                    },
                )
            }
            atOnce(*bodies.toTypedArray())
            assertNull(unguarded.get())
            for (wallet in wallets) {
                wallet.reads()
                assertEquals((file.guardOf(guardKeyOf(wallet)) as? UnconfirmedSend)?.txid, (wallet.guard as? UnconfirmedSend)?.txid, "$wallet, round $round: the guard here and on the phone")
            }
        }
    }

    // Two threads that write one state at once can leave it unreadable, but only once in thousands of rounds, so this asks for the wait itself.
    @Test
    fun aWriteOfAWalletsStateWaitsForTheStepOfAnotherThread() {
        var line: String by SteppedState("before")
        lateinit var writes: Thread
        inOneStep {
            writes = thread(isDaemon = true) { line = "after" }
            writes.join(200)
            assertTrue(writes.isAlive, "the write went into the other thread's step")
            assertEquals("before", line)
        }
        writes.join(5_000)
        assertEquals("after", line)
    }

    /** What the form shows and what it pays name one amount. */
    private fun SendDraft.amountsAgree(where: String) = assertEquals(parseBtc(amountText) ?: 0L, amountSats, "$where: the amount typed \"$amountText\" and the one paid")

    /** [form]'s payment waits behind its guard while [types] changes the form over and over, and a read that lists it ends meanwhile. */
    private fun aReadFindsWhatIsTyped(form: SendDraft, types: (time: Int) -> Unit) {
        val payments = PendingPayments(FakePlainFile())
        val guard = UnconfirmedSend(FIRST_TX.txid, 1_000L, FIRST_TX.hex)
        assertEquals(Claim.Written, payments.claim(TEST_CHECK, guard, PostedSend(PostedPayment(FIRST_TX.txid, form.request, form.amountSats, 1_128), form) { _, _ -> }))
        atOnce({ repeat(20) { types(it) } }, { payments.letGo(TEST_CHECK, guard, FIRST_TX.txid) })
    }

    // The fee tiers come back while the read finds the payment, so the send all is worked out again at the same moment. A write of one of the two
    // that got lost would leave the paid payment in the form, or a form that throws when it is read.
    @Test
    fun aSendAllWorkedOutAgainWhileAReadFindsItStillLeavesTheForm() {
        var held = 0
        var unnamed = 0
        repeat(TYPING_ROUNDS) {
            val form = formOf(FIRST_PAYEE, 900_000, sendAll = true)
            val entry = AmountEntry(form)
            aReadFindsWhatIsTyped(form) { entry.applyTiers(LiveFeeTiers(1, 2L + it, 40, live = true), 1_000_000) }
            if (form.destination == FIRST_PAYEE) held++ else if (form.found == null) unnamed++
        }
        assertEquals(0 to 0, held to unnamed, "of $TYPING_ROUNDS forms, those that still hold the paid payment, and those that hold an amount again and name no payment")
    }

    @Test
    fun anAmountTypedWhileAReadFindsThePaymentIsTheAmountPaid() {
        repeat(TYPING_ROUNDS) { round ->
            val form = formOf(FIRST_PAYEE, PAID_SATS)
            aReadFindsWhatIsTyped(form) { form.setAmountBtc("0.001") }
            form.amountsAgree("round $round")
        }
    }

    // A read takes the guard file's lock and then changes a form. A form that asked for that lock while it changes would leave both waiting for
    // each other, so every change here must end while another thread holds the lock.
    @Test
    fun noChangeOfAFormWaitsForTheGuardFile() {
        val changes = listOf<Pair<String, SendDraft.() -> Unit>>(
            "an address" to { destination = OTHER_PAYEE },
            "a pasted link" to { enterDestination("bitcoin:$OTHER_PAYEE?amount=0.002") { true } },
            "an amount in BTC" to { setAmountBtc("0.002") },
            "an amount in sats" to { setAmountInSats(5_000) },
            "a send all" to { setSendAll(ALL_SATS) },
            "a send all of the balance" to { sendAllOf(1_000_000) },
            "a fee tier" to { chooseTier(FeeTier.Fast, 1_000_000) },
            "the fee tiers" to { takeTiers(LiveFeeTiers(1, 2, 40, live = true), 1_000_000) },
            "the fee tiers of the entry" to { AmountEntry(this).applyTiers(LiveFeeTiers(1, 2, 40, live = true), 1_000_000) },
            "a new payment" to { reset() },
            "the claim's question" to { holds(request) },
            "a payment found" to { takeFound(PostedPayment(FIRST_TX.txid, request, PAID_SATS, 1_128)) },
        )
        for ((name, change) in changes) {
            val form = formOf(FIRST_PAYEE, PAID_SATS, sendAll = true)
            var ended = false
            val file = FakePlainFile()
            // The write of a claim runs with the lock held, and nothing else.
            file.onWrite = {
                val changing = thread(isDaemon = true) { form.change() }
                changing.join(5_000)
                assertFalse(changing.isAlive, "$name waits for the guard file's lock at ${changing.stackTrace.take(4)}")
                ended = true
            }
            assertEquals(Claim.Written, PendingPayments(file).claim(TEST_CHECK, UnconfirmedSend(FIRST_TX.txid, 1_000L, FIRST_TX.hex)))
            assertTrue(ended, name)
        }
    }

    private companion object {
        const val ROUNDS = 400
        const val TYPING_ROUNDS = 5_000
    }
}

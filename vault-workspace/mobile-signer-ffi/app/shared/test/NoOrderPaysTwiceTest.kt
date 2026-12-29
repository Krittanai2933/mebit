package com.mebit.app.data

import com.mebit.ffi.signer.HotSendResult
import com.mebit.ffi.signer.TxSeen
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.update
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * What a user can do from the worst place: one payment cleared while it was still on its way, and a second one whose post got no answer either. Every
 * order of [Step]s up to a length is run on a wallet of each kind and on two wallets of one key, and longer ones at random.
 *
 * [World] is the truth, kept apart from the app: what each payment signed, what the nodes have, and what the user was told and when. No two
 * payments share a coin, so nothing but the app keeps two of them from both confirming. After every step:
 * - No bytes that pay a recipient leave the phone while an earlier payment is on the nodes, unless the user was told of that one before they began the
 *   payment those bytes are of. Nor while an earlier one was cleared and no node can say. A clear counts for 14 days of the phone's clock. The
 *   next payment that takes its guard after them, or the next clear, may drop it, and that lets out no payment that took its guard before.
 * - Bytes leave only with their guard on the phone.
 * - What a slip draws from ([PayingWallet.sent], [PayingWallet.handed]) is a payment that the nodes took, with the recipient, the amount and the time
 *   of that one, and never a cancel. The pages open one slip at most of each payment.
 * - A page that emptied its form for a payment that is out said so for good: no new payment of that run stops for it again.
 * - A read says that a chain with a cancel is out, and drops its guard, only once a block that the nodes could show holds one of the two.
 *
 * At the end of every order the nodes answer and blocks come, and the user must get out by what the pages offer: the read, the clear, and a new payment.
 */
class NoOrderPaysTwiceTest {
    private enum class Step {
        /** The guard's own bytes go again: they arrive, they arrive with their answer lost, they get lost, or the node refuses them. */
        RepostOut, RepostArrives, RepostLost, RepostRefused,

        /** A replacement of the guard's payment, which only a phone key signs, with its answer lost: it arrived or it did not. */
        BumpArrives, BumpLost, CancelArrives, CancelLost,

        /** The button on the review of a several-key wallet, which posts the same bytes, whether their guard still stands or the user cleared it. */
        ReviewArrives, ReviewLost,

        /** The user's clear, a read of the wallet, a new way into Send, Send of the key's other wallet, and the app closed and opened again. */
        Clear, Read, Opens, OtherWallet, Restart,

        /** With no guard, the first payment typed again or another one, with its answer lost. */
        PaySameArrives, PaySameLost, PayOtherLost,

        /** Bytes that were lost reach the nodes only now: those of the oldest payment, or of the newest. */
        OldestLands, NewestLands,

        /** The nodes stop answering questions, or answer again. A block takes everything the nodes have. They cannot show that a block is on the best chain, or can again. */
        Silence, Block, LooksFail,

        /** More than 14 days pass, or the phone's clock jumps as far ahead and at the next such step comes back. */
        Weeks, ClockJumps,

        /** In the next post that asks the nodes, the oldest payment reaches them right after they answered, and a read that lists it ends before the bytes go. */
        Meanwhile,
    }

    private class Tx(val signed: SignedTx, val pays: Boolean)

    /**
     * One payment the user began at [begun], with every transaction signed for it, of which one can be out. [left] are those whose bytes left the
     * phone. One that was held back is a payment too, because a several-key wallet keeps its signatures and its review can post it later. [cleared] is
     * when it was, by the phone's clock, and [forgotAt] is the step at which the phone could first drop it. [guardedAt] is the one at which its guard
     * went to the phone.
     */
    private class Payment(val txs: MutableList<Tx>, val begun: Int, val payee: String, val sats: Long) {
        var toldAt: Int? = null
        var cleared: Long? = null
        var forgotAt: Int? = null
        var guardedAt: Int? = null
        val left = mutableSetOf<String>()

        /** By txid, the phone's clock as the last guard of it was written. */
        val sentAt = mutableMapOf<String, Long>()
        var slips = 0
        var saidByForm = false
    }

    /** [wallets] are one wallet, or the two of one key, whose Send the user has open for one of them at a time. */
    private class World(private var wallets: List<PayingWallet>, private val story: () -> String) {
        private var wallet = wallets[0]
        private val payments = mutableListOf<Payment>()
        private val onNodes = atomic(emptySet<String>())
        private val inBlock = mutableSetOf<String>()

        /** Every transaction the nodes ever took, though a replacement can have taken its place since. */
        private val taken = atomic(emptySet<String>())

        /** The payment whose slip the page would open now, as [com.mebit.app.feature.send.SlipOnceFound] asks for it. */
        private var slip: PostedPayment? = null
        private val silent = atomic(false)
        private val looksFail = atomic(false)
        private var time = 0
        private var made = 0x40
        private var clock = 1_000L
        private var jumped = 0L
        private var meanwhile = false
        var posts = 0
            private set
        var stops = 0
            private set

        private fun sign(): SignedTx = relocked(made++).let { (txid, hex) -> SignedTx(txid, hex) }

        // It has to stop the test, because the wallet takes every exception of a post for a lost answer.
        private fun of(txid: String): Payment = payments.find { p -> p.txs.any { it.signed.txid == txid } } ?: wrong("nothing signed $txid")
        private val guard: UnconfirmedSend? get() = wallet.guard as? UnconfirmedSend
        private fun wrong(what: String): Nothing = fail("$wallet of ${wallets.size}, ${story()}: $what")

        init {
            meets()
            pays(FIRST_PAYEE, PAID_SATS, arrives = false)
            clears()
            pays(FIRST_PAYEE, PAID_SATS, arrives = false)
            check(guard != null && payments.size == 2 && payments[0].cleared != null)
        }

        /** The phone writes its file with no guard of an earlier payment in it, so it may drop the clears that are too old. */
        private fun dropsOld() = payments.forEach { if (it.forgotAt == null && clock - (it.cleared ?: clock) > TWO_WEEKS) it.forgotAt = time }

        private fun passes(seconds: Long) {
            clock += seconds
            wallets.forEach { it.clock = clock }
        }

        private fun meets() = wallets.forEach { each ->
            each.clock = clock
            each.knows = { txid ->
                check(!silent.value) { "no connection" }
                if (txid !in onNodes.value) TxSeen.NOT_KNOWN else if (txid in inBlock && !looksFail.value) TxSeen.IN_BLOCK else TxSeen.UNCONFIRMED
            }
            each.answer = { wrong("$it leaves the phone in a step that posts nothing") }
        }

        private fun restarts() {
            wallets = if (wallets.size == 1) listOf(wallet.nextRun()) else {
                val left = FakePlainFile().also { it.text = wallet.file.text }
                val payments = PendingPayments(left)
                listOf(PayingPhoneWallet(left, payments), PayingDeviceWallet(left, payments, wallets.firstNotNullOf { (it as? PayingDeviceWallet)?.chain?.wallet }))
            }
            wallet = wallets.first { it::class == wallet::class }
            // The run that knew what it had said is gone, and so is what its slip drew from.
            payments.forEach { it.saidByForm = false }
            slip = null
            meets()
        }

        /** The nodes take [txid] in place of any other transaction of its payment, unless a block holds one of them. */
        private fun land(txid: String): Boolean {
            val chain = of(txid).txs.map { it.signed.txid }
            if (chain.any { it in inBlock && it != txid }) return false
            onNodes.update { it - chain.toSet() + txid }
            taken.update { it + txid }
            return true
        }

        /** Runs [post], whose bytes the nodes take when [arrives] is true, refuse when it is null, and never see when it is false. Its answer is lost unless [answers]. */
        private fun <T> posting(arrives: Boolean?, answers: Boolean = false, post: () -> T): T {
            wallet.answer = { txid ->
                left(txid)
                val refused = arrives == null || of(txid).txs.any { it.signed.txid in inBlock && it.signed.txid != txid }
                if (refused) POST_REFUSED(txid)
                if (arrives == true) land(txid)
                if (answers) HotSendResult(txid) else POST_UNKNOWN(txid)
            }
            if (meanwhile) wallet.afterTheQuestion(::findsTheOldest)
            meanwhile = false
            return try {
                post()
            } finally {
                wallet.file.beforeRead = {}
                meets()
            }
        }

        /** The rule. Bytes of [txid] leave the phone now. */
        private fun left(txid: String) {
            posts++
            val payment = of(txid)
            payment.left += txid
            val guardedAt = payment.guardedAt ?: time.also {
                payment.guardedAt = it
                payment.sentAt.clear()
                // The user pays it again, and its last clear with that counts no more.
                payment.cleared = null
                payment.forgotAt = null
                dropsOld()
            }
            payment.sentAt.getOrPut(txid) { clock }
            val held = wallet.file.guardOf(wallet.guardKey) as? UnconfirmedSend
            if (held?.txid != txid) wrong("$txid leaves with the guard of ${held?.txid}")
            if (!payment.txs.first { it.signed.txid == txid }.pays) return
            for (earlier in payments) {
                if (earlier === payment || (earlier.toldAt ?: Int.MAX_VALUE) < payment.begun || (earlier.forgotAt ?: Int.MAX_VALUE) <= guardedAt) continue
                val out = earlier.txs.find { it.signed.txid in onNodes.value }
                if (out != null) wrong("paid twice: ${name(payment)} leaves beside ${name(earlier)}, which is out and was told at ${earlier.toldAt}")
                if (earlier.cleared != null && silent.value) wrong("${name(payment)} leaves while no node can say of ${name(earlier)}")
            }
        }

        private fun name(payment: Payment) = "payment ${payments.indexOf(payment) + 1}"

        private fun told(txid: String?) {
            if (txid != null) of(txid).run { if (toldAt == null) toldAt = time }
        }

        /** What the pages say of a payment that is out. */
        private fun reads(): String? = wallet.form.found?.txid.also(::told).also { if (it != null) of(it).saidByForm = true }

        /** What a slip shows as [sent] is right. */
        private fun drawn(sent: PostedPayment) {
            val payment = of(sent.txid)
            val what = "the slip of ${name(payment)}"
            if (sent.cancelled || sent.earlier || payment.txs.none { it.signed.txid == sent.txid && it.pays }) wrong("$what shows no payment: $sent")
            if (sent.txid !in taken.value) wrong("$what shows a payment that no node took: $sent")
            val truth = listOf(payment.payee, payment.sats, payment.sentAt[sent.txid])
            if (listOf<Any?>(sent.request.destination, sent.amountSats, sent.sinceSeconds) != truth) wrong("$what is wrong: $sent, and not $truth")
        }

        private fun opensSlip(sent: PostedPayment) = of(sent.txid).run { if (++slips > 1) wrong("${name(this)} opens $slips slips, now with $sent") }

        /**
         * The slip that the page of a one-key wallet opens once a read or a clear found its payment, as if that page had signed every payment, so it
         * opens here more often than in the app. A several-key wallet's slip is of the payment it holds signed.
         */
        private fun looksForASlip() {
            wallets.mapNotNull { it.sent }.forEach(::drawn)
            val now = wallet.sent?.takeIf { if (wallet is PayingVault) true else it == wallet.form.found && wallet.guard == null }
            if (now != null && now != slip) opensSlip(now)
            slip = now
        }

        private fun pays(payee: String, sats: Long, arrives: Boolean, answers: Boolean = false): Boolean {
            val payment = Payment(mutableListOf(Tx(sign(), pays = true)), ++time, payee, sats)
            wallet.fills(payee, sats)
            if (!wallet.signs(payment.txs[0].signed)) wrong("the core signs nothing: ${wallet.line}")
            payments += payment
            val said = payments.filter { it.saidByForm }
            val out = posting(arrives, answers) { wallet.posts() }
            if (payment.left.isEmpty()) stops++
            if (out) told(payment.txs[0].signed.txid)
            time++
            wallet.form.found?.let { of(it.txid) }?.let { if (it in said) wrong("${name(payment)} stops for ${name(it)}, which the form named before") }
            // A several-key wallet's slip opens from what it holds, below.
            if (out && wallet !is PayingVault) opensSlip(checkNotNull(wallet.handed).also(::drawn))
            reads()
            return out
        }

        private fun reposts(arrives: Boolean?, answers: Boolean, post: () -> Repost) {
            val txid = guard?.txid ?: return
            when (val end = posting(arrives, answers, post)) {
                Repost.Out, Repost.Found -> told(of(txid).txs.firstOrNull { it.signed.txid in onNodes.value }?.signed?.txid ?: wrong("$txid reads as out, and no node has it"))
                is Repost.Stopped -> {
                    stops++
                    told(end.txid?.takeIf { end.line == CLEARED_IS_OUT })
                }
                Repost.Unknown, Repost.Refused, Repost.Failed -> Unit
            }
            // A one-key wallet's page empties its form with a repost that went out.
            if (guard == null && wallet !is PayingVault && wallet.form.found == null) wallet.form.reset()
        }

        private fun replaces(phone: PayingPhoneWallet, kind: Replacement, arrives: Boolean): Boolean {
            val held = guard ?: return false
            val tx = sign()
            if (kind == Replacement.Cancel) phone.cancel = tx else phone.bump = tx
            phone.bumpSats = of(held.txid).sats
            val signed = phone.chain.prepareReplacementNow(kind, 20)
            if (!signed) return if (kind == Replacement.FeeBump && held.holdsCancel) false else wrong("no replacement: ${phone.line}")
            of(held.txid).txs += Tx(tx, pays = kind == Replacement.FeeBump)
            reposts(arrives, answers = false) { phone.chain.postReplacementNow() }
            return true
        }

        /**
         * Whether the page shows a guard that came after [held], as one of a key's two wallets can: it keeps what it showed until its own next step
         * looks at the phone. Meanwhile the other wallet replaced the payment of [held], or settled it and began a new one.
         */
        private fun newerThan(held: UnconfirmedSend): Boolean {
            val now = guard ?: return false
            val (old, new) = of(held.txid) to of(now.txid)
            return held.txid in now.replaces || new.begun > old.begun && (old.cleared != null || old.toldAt != null)
        }

        private fun clears(): ClearAnswer? {
            val held = guard ?: return null
            val end = wallet.clearGuard()
            when (end) {
                is ClearAnswer.Out -> told(end.txid)
                ClearAnswer.Cleared -> if (guard == null) {
                    of(held.txid).run {
                        cleared = maxOf(clock, held.sinceSeconds)
                        forgotAt = null
                        guardedAt = null
                    }
                    dropsOld()
                } else if (!newerThan(held)) {
                    wrong("cleared, and the guard of ${guard?.txid} stands")
                }
                is ClearAnswer.Waits, ClearAnswer.NotAsked -> Unit
                ClearAnswer.NotSaved -> wrong("the phone writes, and the clear says it did not")
            }
            reads()
            return end
        }

        private fun looks() {
            fun kept() = wallet.file.guardOf(wallet.guardKey) as? UnconfirmedSend
            val held = kept()
            val said = wallet.form.found?.txid
            wallet.listed = onNodes.value.flatMap { txid ->
                val tx = payments.flatMap { it.txs }.first { it.signed.txid == txid }.signed
                if (txid in inBlock) listing(tx, confirmations = 1u, proven = !looksFail.value) else listing(tx)
            }
            wallet.reads()
            if (held != null && held.holdsCancel && kept() == null && (looksFail.value || held.chain.none { it in inBlock })) wrong("the guard of ${held.txid} left with no block proven")
            wallet.form.found?.txid?.takeIf { it != said && looksFail.value && of(it).txs.any { tx -> !tx.pays } }?.let { wrong("a read with no block proven says that $it is out, and a cancel may still take its place") }
            // The page that loses its guard to a read names the transaction that settled it, and after a restart the history on the page does.
            if (held != null && kept() == null) told(of(held.txid).txs.firstOrNull { it.signed.txid in onNodes.value }?.signed?.txid ?: wrong("a guard left with nothing on the nodes"))
            reads()
        }

        private fun late(payment: Payment?): SignedTx? = payment?.txs?.lastOrNull { it.signed.txid in payment.left && it.signed.txid !in onNodes.value }?.signed

        private fun lands(payment: Payment?): Boolean = late(payment)?.let { land(it.txid) } ?: false

        /** The oldest payment reaches the nodes and a read finds it, which it does only in the run that posted it, and once a block holds one of a chain with a cancel. */
        private fun findsTheOldest() {
            val tx = late(payments.first()) ?: return
            val send = wallet.payments.awaited(wallet.guardKey).lastOrNull { tx.txid in it.chain } ?: return
            if (send.holdsCancel || !land(tx.txid)) return
            wallet.readEnds(tx)
            if (of(tx.txid).txs.any { it.signed.txid == guard?.txid }) told(tx.txid)
            reads()
        }

        /** Whether [step] did something here, so a longer order that begins with one that did not is the same as a shorter one. */
        fun does(step: Step): Boolean = steps(step).also { looksForASlip() }

        private fun steps(step: Step): Boolean {
            time++
            val phone = wallet as? PayingPhoneWallet
            val vault = wallet as? PayingVault
            when (step) {
                Step.RepostOut, Step.RepostArrives, Step.RepostLost, Step.RepostRefused -> {
                    if (guard == null) return false
                    reposts(if (step == Step.RepostRefused) null else step != Step.RepostLost, answers = step == Step.RepostOut) { wallet.reposts() }
                }
                Step.BumpArrives, Step.BumpLost -> return replaces(phone ?: return false, Replacement.FeeBump, step == Step.BumpArrives)
                Step.CancelArrives, Step.CancelLost -> return replaces(phone ?: return false, Replacement.Cancel, step == Step.CancelArrives)
                Step.ReviewArrives, Step.ReviewLost -> {
                    val txid = vault?.takeIf { it.ready }?.send?.payment?.txid ?: return false
                    if (posting(step == Step.ReviewArrives) { vault.posts() }) told(txid) else told(vault.send.lastErrorTxid.takeIf { vault.send.lastError == CLEARED_IS_OUT })
                    reads()
                }
                Step.Clear -> if (clears() == null) return false
                Step.Read -> looks()
                Step.Opens -> wallet.opensSend()
                Step.OtherWallet -> {
                    wallet = wallets.firstOrNull { it !== wallet } ?: return false
                    wallet.opensSend()
                }
                Step.Restart -> {
                    restarts()
                    wallet.opensSend()
                }
                Step.PaySameArrives, Step.PaySameLost, Step.PayOtherLost -> {
                    if (guard != null) return false
                    if (step == Step.PayOtherLost) pays(OTHER_PAYEE, 55_000L, arrives = false) else pays(FIRST_PAYEE, PAID_SATS, arrives = step == Step.PaySameArrives)
                }
                Step.OldestLands -> return lands(payments.first())
                Step.NewestLands -> return lands(payments.last { it.left.isNotEmpty() }.takeIf { it !== payments.first() })
                Step.Silence -> silent.value = !silent.value
                Step.Block -> {
                    if (inBlock.containsAll(onNodes.value)) return false
                    inBlock += onNodes.value
                }
                Step.LooksFail -> looksFail.value = !looksFail.value
                Step.Weeks -> passes(TWO_WEEKS + 1)
                Step.ClockJumps -> {
                    jumped = if (jumped == 0L) 2 * TWO_WEEKS else 0L
                    passes(if (jumped > 0L) jumped else -2 * TWO_WEEKS)
                }
                Step.Meanwhile -> {
                    if (meanwhile) return false
                    meanwhile = true
                }
            }
            return true
        }

        /** The nodes answer and time passes. Only what the pages offer may be used, and a new payment has to go in the end. */
        fun getsOut() {
            silent.value = false
            looksFail.value = false
            passes(UNCONFIRMED_CLEAR_OFFER_SECONDS)
            repeat(TRIES) {
                time++
                val held = guard
                if (held != null) {
                    val offered = when (val w = wallet) {
                        is PayingPhoneWallet -> w.chain.unconfirmedClearOffered()
                        is PayingDeviceWallet -> w.chain.unconfirmedClearOffered()
                        else -> (w as PayingVault).send.clearOffered()
                    }
                    if (!offered) wrong("no clear is offered for the guard of ${held.txid}")
                    when (val end = clears().also { looksForASlip() }) {
                        ClearAnswer.Cleared -> Unit
                        ClearAnswer.NotAsked -> wrong("the nodes answer, and the clear says they do not")
                        is ClearAnswer.Waits -> {
                            // Only a cancel waits, and only for a block.
                            if (guard?.holdsCancel != true) wrong("$end holds a payment with no cancel")
                            inBlock += onNodes.value
                        }
                        else -> if (guard != null && !newerThan(held)) wrong("the clear ended $end and the guard stands")
                    }
                } else {
                    wallet.opensSend()
                    looksForASlip()
                    if (pays(OTHER_PAYEE, 44_000L, arrives = true, answers = true)) return looksForASlip()
                    looksForASlip()
                    // Stopped, so the page says which payment is out, or shows the guard that the key's other wallet holds, or says that one waits for its block.
                    if (wallet.form.found != null || guard != null && wallet.line == EARLIER_UNSETTLED) return@repeat
                    if (wallet.line != EARLIER_WAITS) wrong("a payment that did not go says ${wallet.line}")
                    inBlock += onNodes.value
                }
            }
            wrong("no way out in $TRIES tries, with ${wallet.file.text}")
        }
    }

    /** A new wallet of each kind, and the two wallets of one key with either of them open first. */
    private fun payers(kind: Int): List<PayingWallet> = everyPayer().getOrNull(kind)?.let(::listOf) ?: if (kind == 3) twoOfOneKey() else twoOfOneKey().reversed()

    /** Runs [steps] on a new wallet of [kind] and gets out of them. False when the last one did nothing, so nothing longer begins with them. */
    private fun runs(kind: Int, steps: List<Step>, tally: IntArray): Boolean {
        val world = World(payers(kind)) { steps.joinToString() }
        steps.forEachIndexed { i, step -> if (!world.does(step) && i == steps.lastIndex) return false }
        world.getsOut()
        tally[0]++
        tally[1] += world.posts
        tally[2] += world.stops
        return true
    }

    private fun walk(kind: Int, before: List<Step>, length: Int, tally: IntArray) {
        if (before.size == length) return
        for (step in Step.entries) (before + step).let { if (runs(kind, it, tally)) walk(kind, it, length, tally) }
    }

    /** Every order of up to [length] steps. Three take a minute on a simulator, so only the Android suite runs them. */
    fun everyOrder(length: Int) {
        for (kind in 0 until KINDS) {
            val tally = IntArray(3)
            walk(kind, emptyList(), length, tally)
            val (orders, posts, stops) = tally.toList()
            assertTrue(orders > 100 && posts > orders && stops > orders / 10, "wallet $kind: $orders orders, $posts posts, $stops stops")
        }
    }

    @Test
    fun noOrderOfTwoStepsPaysTwiceOrLocksTheWallet() = everyOrder(2)

    @Test
    fun noLongOrderPaysTwiceOrLocksTheWallet() {
        val tally = IntArray(3)
        for (kind in 0 until KINDS) for (seed in 0 until SEEDS) {
            val random = Random(seed)
            runs(kind, List(14) { Step.entries.random(random) } + Step.Read, tally)
        }
        assertEquals(KINDS * SEEDS, tally[0])
    }

    private companion object {
        const val KINDS = 5
        const val SEEDS = 150
        const val TRIES = 25
        const val TWO_WEEKS = 14 * 24 * 3600L
    }
}

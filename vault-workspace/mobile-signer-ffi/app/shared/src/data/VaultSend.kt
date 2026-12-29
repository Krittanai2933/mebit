package com.mebit.app.data

import com.mebit.app.sha256
import com.mebit.ffi.signer.FoundWallet
import com.mebit.ffi.signer.HotScan
import com.mebit.ffi.signer.BleException
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.MobileSignerException
import com.mebit.ffi.signer.PairingCodes
import com.mebit.ffi.signer.SignSteps
import com.mebit.ffi.signer.SpendReview
import com.mebit.ffi.signer.WalletKind
import com.mebit.ffi.signer.WalletShape
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext
import kotlin.time.Clock

/**
 * One several-key payment as Rust's latest review of its PSBT reads it, prepared for [request], what the user typed on 5.1. Made only by
 * [VaultSend], from a [SpendReview] of its wallet. It pays exactly one output that is not the wallet's change, to the typed destination
 * or its lowercase, so 5.2, 5.8 and 5.9 never show an address the PSBT does not pay. wallet_draft pays only the typed destination and
 * every later answer keeps its unsigned txid, so this throws only for an answer that broke those rules, and the call that got it keeps nothing.
 * [toSelf] says the destination is the wallet's own ([DescribedCore.toSelf]).
 */
class VaultPayment internal constructor(internal val review: SpendReview, internal val request: SendRequest, val toSelf: Boolean = false) {
    val destination: String get() = request.destination
    private val paid = review.payments.single()

    init {
        require(paid.address == destination || paid.address == destination.lowercase()) { "the payment is not to the destination typed" }
    }

    val amountSats: ULong get() = paid.sats
    val changeSats: ULong get() = review.changeSats
    val feeSats: ULong get() = review.feeSats

    /** The unsigned txid, which is the sent transaction's id for the wallet's P2WSH inputs: 5.9's slip and the guard line name it. */
    val txid: String get() = review.unsignedTxid

    /** The master fingerprints Rust found with a valid signature on every input, uppercase, as the book names keys. */
    val signed: Set<String> = review.signed_.map { it.uppercase() }.toSet()
}

/** Where one send from a several-key wallet stands. A new send is a new [VaultSend]. */
sealed interface VaultSendState {
    /** Penpot 5.1's form, with nothing prepared. */
    data object Form : VaultSendState

    /**
     * Penpot 5.2: [payment] is what the user reviews and keys sign, and its [VaultPayment.signed] is the only record of who signed.
     * [stale] once the node refused it, because these bytes can never go out, so 5.1 prepares another.
     */
    data class Collecting(val payment: VaultPayment, val stale: Boolean = false) : VaultSendState

    /** The node took [payment]'s transaction, or a read found it on the chain. The review still draws it while it leaves. Its first post began at [atSeconds], when the user sent it: 5.9's date. */
    data class Sent(val payment: VaultPayment, val atSeconds: Long) : VaultSendState
}

/**
 * What a [VaultSend] call is doing. One runs at a time, and the screens hold every button while one runs. [Signing] is held for a
 * signature's whole length, a device's PIN and registration included.
 */
sealed interface VaultBusy {
    data object Preparing : VaultBusy

    data class Signing(val keyIndex: Int) : VaultBusy

    data object Posting : VaultBusy

    /** The user's clear of the guard asks the nodes. The user may leave 5.1 meanwhile, which gives the clear up ([VaultSend.mayLeave]). */
    data object Asking : VaultBusy
}

/**
 * One send from [vault], fixed for its life, so no screen can change the wallet under a prepared payment or count another wallet's key.
 * [draft] is 5.1's form, priced at the wallet's own size. [prepare] makes the unsigned payment, each signature, a phone key's ([sign]) or
 * a device key's ([signOnDevice]), enters through one gate, and [broadcast] finishes it and posts it behind the wallet's pay-twice guard in
 * [guards]. Who signed is what Rust read from the PSBT it returned, never a list kept here. Every Rust call goes through [core] with the
 * wallet's BSMS line 2, so tests need no native library, and every device through [link]. One call changes the send at a time: [busy] is
 * its claim, taken and dropped under the lock and held without it for as long as a signature takes, so a prepare, a broadcast or a second
 * signature meanwhile is refused before Rust, and each signature builds on the PSBT the last one returned. [sign] runs Rust on [worker]
 * after the owner check, and [clearGuard] its question to the nodes. A read that finds a payment of [vault] on the chain takes it off this send at any of these moments ([lost]).
 */
class VaultSend internal constructor(
    val vault: CreatedVault,
    private val guards: PendingPayments,
    /** The network of the book that holds [vault]: every read, signature and post of this send is on it. */
    val network: KeyNetwork,
    private val nowSeconds: () -> Long = { Clock.System.now().epochSeconds },
    private val worker: CoroutineContext = Dispatchers.Default,
    private val core: DescribedCore = DescribedCore(),
    /** The one way to a Jade or a Safe 7: [HardwareWallets.link], which is the fake device's in a debug build launched with it. */
    private val link: HardwareLink = HardwareLink(pairings = null, network),
) {
    private val descriptor = descriptorIn(vault.bsms)

    /** The book's key fingerprints, uppercase, in BSMS order: what a row is, and the only fingerprints that count. */
    private val fingerprints = vault.keyFingerprints.map { it.uppercase() }
    private val guardKey = vaultGuardKey(vault)
    private val lock = SynchronizedObject()

    /**
     * Rust's reading of BSMS line 2. Throws for a wallet the core cannot read, and for one it reads as another than the book's: another m,
     * other fingerprints or another order of them, or another receive address 0. So the guard, made from that address, the rows, made from
     * those fingerprints, and every Rust call name one wallet, and a device is read at the account path the descriptor gives its key
     * (m/48'/c'/a'/2', c the network's coin type), the one Rust checks the device against.
     */
    private val shape: WalletShape = core.describe(descriptor, network).also { shape ->
        require(shape.needed.toInt() == vault.m && shape.keys.map { it.fingerprint.uppercase() } == fingerprints && shape.firstAddress == vault.address) {
            "the core reads another wallet than the book's"
        }
    }

    /** What a Jade registers for this wallet before it first signs, for 5.3.2.0's card, or null for a wallet it does not register. */
    fun jadeRegistration(): com.mebit.ffi.signer.JadeRegistration? = com.mebit.ffi.signer.jadeWalletRegistration(descriptor, network)

    /** The account path key [index] is read at, the same one Rust checks the device against. */
    fun derivationOf(index: Int): String = shape.keys[index].path

    /** 5.1's form, blank at the normal tier and priced at the wallet's own size, 201 vB for a 2-of-3. */
    val draft: SendDraft = SendDraft(shape.typicalVsize.toLong())

    var state: VaultSendState by SteppedState(VaultSendState.Form)
        private set

    /** When this phone signed the payment held, in epoch seconds by uppercase fingerprint: the time on 5.2's rows, which counts no signer. */
    var signedAt: Map<String, Long> by SteppedState(emptyMap())
        private set

    var busy: VaultBusy? by SteppedState(null)
        private set

    /** Whether 5.1's Back and รับ may go: not while a call runs that would leave a payment half made. */
    val mayLeave: Boolean get() = busy == null || busy == VaultBusy.Asking

    /** [lastError] and [lastErrorTxid], or null. */
    private var failure: Pair<String, String?>? by SteppedState(null)

    /** Thai: why the last call did not go through, or null. */
    var lastError: String?
        get() = failure?.first
        private set(line) {
            failure = line?.let { it to null }
        }

    /** The whole txid of the cleared payment that [lastError] speaks of, for the user to look up, or null. */
    val lastErrorTxid: String? get() = failure?.second

    /** This wallet's payment that may be out, as the guard file last said. While it is set no new payment starts and 5.1 says why. */
    var guard: Unsettled? by SteppedState(null)
        private set

    /**
     * The payment that 5.1's line says went out: [repostGuarded] ended with it out, or a read found it while [draft] asked for another ([lost]).
     * Until the next [prepare], or until another payment may be out ([stopped]).
     */
    var repostedTxid: String? by SteppedState(null)
        private set

    /** What a payment could spend, null until [load] read a scan that reached the end of both chains. 5.1's ใช้ได้ and ส่งทั้งหมด. */
    var spendableSats: Long? by SteppedState(null)
        private set

    init {
        // Every way into 5.1 makes a new send, and the last one's payment may still wait for a read to find it.
        guards.follow(guardKey, draft, ::lost)
    }

    /** The payment 5.2 and the review show: the one held for signatures, or the one that went out. */
    val payment: VaultPayment?
        get() = when (val now = state) {
            is VaultSendState.Collecting -> now.payment
            is VaultSendState.Sent -> now.payment
            VaultSendState.Form -> null
        }

    /** The uppercase fingerprints of the wallet's keys that Rust found signed on every input of [payment], each once. Any other counts nothing. */
    val signedFingerprints: Set<String>
        get() = payment?.signed.orEmpty() intersect fingerprints.toSet()

    /** 5.2's "ต้องเซ็นอีก k ดอก". */
    val signaturesNeeded: Int get() = (vault.m - signedFingerprints.size).coerceAtLeast(0)

    /** The organize-vault-send property: a payment the node may still take, signed by at least m distinct fingerprints of this wallet. */
    fun readyToBroadcast(): Boolean = (state as? VaultSendState.Collecting)?.stale == false && signedFingerprints.size >= vault.m

    /** Whether key [index]'s signature would still count toward m: fewer than m distinct fingerprints signed, none of them that key's. */
    fun needsKey(index: Int): Boolean {
        val fingerprint = vault.keyFingerprints.getOrNull(index)?.uppercase() ?: return false
        return signedFingerprints.size < vault.m && fingerprint !in signedFingerprints
    }

    /** 5.1's read on open: the guard file, what the wallet can spend, and the fee tiers, the board's fixed ones when the fetch fails. Blocks. */
    fun load(): LiveFeeTiers {
        guards.step { guard = guards.of(guardKey) }
        spendableSats = try {
            core.snapshot(descriptor, network).takeIf { it.scan == HotScan.COMPLETE }?.spendableSats?.toLong()
        } catch (e: Exception) {
            null
        }
        return try {
            LiveFeeTiers.of(core.feeTiers(network))
        } catch (e: Exception) {
            LiveFeeTiers.DEFAULT
        }
    }

    /**
     * 5.1's ตรวจสอบ: the unsigned payment of [draft]'s request, held for 5.2 with no signature. A payment held before goes with its
     * signatures, which signed other bytes. Refused while the guard file holds a payment of this wallet, and while a signature holds the
     * send. False with [lastError], and whatever was held stays held. False with no error once a read took it off [draft]. Blocks.
     */
    fun prepare(): Boolean = synchronized(lock) {
        lastError = null
        repostedTxid = null
        if (busy != null) return@synchronized fail(BUSY)
        guards.step { guard = guards.of(guardKey) }
        if (guard != null) return@synchronized fail(EARLIER_UNSETTLED)
        val request = draft.request
        busy = VaultBusy.Preparing
        try {
            val amount = request.amountSats.toULong().takeUnless { request.sendAll }
            val review = core.draft(descriptor, network, request.destination, amount, request.rateSatVb.toULong())
            val prepared = VaultPayment(review, request, core.toSelf(descriptor, network, request.destination))
            guards.step {
                if (!draft.holds(request)) return@step false
                state = VaultSendState.Collecting(prepared)
                signedAt = emptyMap()
                true
            }
        } catch (e: Exception) {
            fail(sendErrorThai(e.message))
        } finally {
            busy = null
        }
    }

    /**
     * 5.2's เซ็น on a row this phone signs. Asks the owner first ([confirm], once per signature), then Rust on [worker], through the gate a
     * device's signature passes too ([collect]). Rust signs with whichever key of the wallet the words make, so words of another row's key
     * keep nothing. False, with Rust never asked, when the owner check fails. False, with neither asked, once the payment no longer
     * [needsKey] [signer]'s key, and with Rust never asked while another signature holds the send, both checked again as the gate claims
     * the send, because another signature can end during the owner check. Never throws: a failure is false with its Thai [lastError].
     */
    suspend fun sign(signer: KeySigner.Phone, confirm: suspend () -> Boolean): Boolean {
        if (heldFor(signer.index) == null) return false
        if (!confirm()) return fail(OWNER_NOT_CONFIRMED)
        return try {
            collect(signer) { held ->
                withContext(worker) { core.signWithWords(descriptor, network, held.review.psbt, held.txid, signer.words, signer.passphrase) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: AnswerRefused) {
            fail(NOT_SIGNED)
        } catch (e: Exception) {
            fail(sendErrorThai(e.message))
        }
    }

    /**
     * 5.3.2 and 5.3.3: the device [found] signs the payment held with vault key [device]'s key, and the signature counts toward m exactly
     * as a phone key's does, through [collect]. [HardwareLink.use] reads the key at the account path the wallet's descriptor gives it and
     * refuses a device of another key before anything shows on it, after a Jade's PIN. Rust then checks the payment is the one shown,
     * has a Jade register the wallet the first time ([steps] hears registering, then showing), and checks the device's answer. Never
     * finishes: only [broadcast] makes bytes, at m distinct fingerprints.
     *
     * True once the key's signature counts. False, with nothing asked of the device, when no payment is held, it is stale, it no longer
     * [needsKey] the key, or another signature holds the send. Throws, with the payment and its signatures as they were: the link's
     * BleException, which the screen reads with the step it came at, and [AnswerRefused].
     */
    suspend fun signOnDevice(device: KeySigner.Device, found: FoundWallet, codes: PairingCodes, steps: SignSteps): Boolean =
        collect(device) { held ->
            val key = shape.keys[device.index]
            link.use(found, key.path, expect = key.fingerprint, codes) { it.link.signWalletPsbt(descriptor, held.review.psbt, held.txid, steps) }
        }

    /**
     * The one way a signature enters the payment. [begin] claims the send for [signer]'s key under the lock, [signature] runs with no lock
     * held for as long as it takes, [keep] stores its answer under the lock, and the claim ends whatever happened, a cancel included.
     * False when [begin] refused. Throws what [signature] throws, and [AnswerRefused].
     */
    private suspend fun collect(signer: KeySigner.Signable, signature: suspend (VaultPayment) -> SpendReview): Boolean {
        val held = begin(signer.index) ?: return false
        try {
            keep(held, signer.index, signature(held))
            return true
        } finally {
            synchronized(lock) { busy = null }
        }
    }

    /** Under the lock: the payment key [index] may sign now ([heldFor]), with the send claimed for it, or null while another call holds it. */
    private fun begin(index: Int): VaultPayment? = synchronized(lock) {
        if (busy != null) return@synchronized null
        heldFor(index)?.also {
            lastError = null
            busy = VaultBusy.Signing(index)
        }
    }

    /**
     * Under the lock. Keeps [review], Rust's answer for key [index] on [held], only while [held] is still the payment held, and only when
     * the answer is that payment, its unsigned txid the same, with exactly [held]'s signers and that key's fingerprint: a key newly signed,
     * as [begin] found it needed, and no other. Then [signedAt] takes the phone's clock for it. Else throws [AnswerRefused], keeping nothing.
     */
    private fun keep(held: VaultPayment, index: Int, review: SpendReview): Unit = synchronized(lock) {
        val next = runCatching { VaultPayment(review, held.request, held.toSelf) }.getOrElse { throw AnswerRefused("the answer does not pay the destination typed, and only it") }
        if (next.txid != held.txid) throw AnswerRefused("the answer is payment ${next.txid}, not ${held.txid}")
        val key = fingerprints[index]
        if (next.signed != held.signed + key) throw AnswerRefused("the answer is signed by ${next.signed}, not ${held.signed + key}")
        guards.step {
            val current = state as? VaultSendState.Collecting
            if (current == null || current.stale || current.payment !== held) throw AnswerRefused("another payment is held now")
            state = VaultSendState.Collecting(next)
            signedAt = signedAt + (key to nowSeconds())
        }
    }

    /**
     * The review's ส่งธุรกรรม, only while [readyToBroadcast]. Rust finishes the transaction, and its guard reaches the phone before the post,
     * as a one-key [PhoneSingleSigChain.post] does. A finished transaction of another txid than the one 5.2 showed is neither guarded nor posted.
     * A guard that already names this txid means these same bytes may be out, so they go again, as in [repostGuarded], and any other guard
     * refuses. The screen asks the owner first while a guard stands. Out: the guard goes and [state] is [VaultSendState.Sent]. An unknown
     * outcome keeps the guard. The node's refusal of a first post drops the guard and makes the payment stale, with no [lastError]. Refused
     * while a signature holds the send, and with no error once a read took the payment off [draft]. A payment that a read of the wallet found
     * on the chain meanwhile is out whatever its post was answered. Before a first post the nodes are asked about each payment the user cleared
     * here ([earlierStops]). Once one is out, [draft] and the signatures go and [SendDraft.found] names it. While nobody can say, [lastError]
     * says so and the signatures stay for the next try. Blocks.
     */
    fun broadcast(): Boolean = synchronized(lock) {
        lastError = null
        if (busy != null) return@synchronized fail(BUSY)
        if (state is VaultSendState.Sent) return@synchronized fail(ALREADY_SENT)
        val held = (state as? VaultSendState.Collecting)?.payment
        if (held == null || !readyToBroadcast()) return@synchronized fail(NOT_ENOUGH_SIGNATURES)
        busy = VaultBusy.Posting
        try {
            val ready = core.finish(descriptor, network, held.review.psbt, held.txid)
            if (ready.txid != held.txid) return@synchronized fail(PAYMENT_CHANGED)
            val payment = PostedPayment(held.txid, held.request, held.amountSats.toLong(), held.feeSats.toLong())
            // Under a guard there is nothing to ask here: it refuses another payment, and [repostAsked] asks before the same bytes go again.
            val unseen = if (guards.of(guardKey) == null) guards.unseen(guardKey, nowSeconds()) else emptyList()
            val known = { earlier: UnconfirmedSend, txid: String -> guards.tell(guardKey, earlier, txid, payment, draft, ::dropHeld) }
            val stop = core.earlierStops(network, guards, unseen, known)
            if (stop != null) return@synchronized postedLine(stop)?.let(::fail) ?: false
            val pending = UnconfirmedSend(ready.txid, nowSeconds(), ready.hex.takeIf { txidOf(it) == ready.txid })
            val post = PostedSend(payment.copy(sinceSeconds = pending.sinceSeconds), draft, ::lost)
            val claim = guards.claim(guardKey, pending, post, unseen, known = known)
            val out = when (claim) {
                Claim.Written -> firstPost(held, pending, ready.hex)
                is Claim.Taken -> if (claim.earlier.txid == ready.txid) repostSame(held, claim.earlier) else return@synchronized stopped(claim.earlier, EARLIER_UNSETTLED)
                Claim.Damaged -> return@synchronized stopped(DamagedGuard, EARLIER_UNSETTLED)
                Claim.NotSaved -> return@synchronized fail(GUARD_NOT_SAVED)
                Claim.Gone -> return@synchronized false
                Claim.Unasked -> return@synchronized fail(EARLIER_NOT_ASKED)
            }
            // A read can find the payment while its answer is written down. It is out then, whatever the answer was, and one posted again keeps its first time.
            val sent = (claim as? Claim.Taken)?.earlier ?: pending
            out || guards.isFound(sent) && out(held, sent)
        } catch (e: Exception) {
            fail(sendErrorThai(e.message))
        } finally {
            busy = null
        }
    }

    /**
     * 5.1's way out of a payment of unknown outcome: posts the guard's own signed bytes again ([PendingPayments.repost]), which can never pay
     * twice, unless a payment that the user cleared before may be out beside it ([repostAsked]). Out, which it also is once a read found the
     * payment, drops the guard, [draft] and the payment held for signatures, because either may be the payment that is out and a second review
     * of it would pay twice. Found when that read took it off [draft] itself ([lost]), so what [draft] holds was typed since. Every other end
     * keeps them all, a refusal included, because the payment may have confirmed. The screen asks the owner first. Failed while a signature
     * holds the send, whose claim this would end. Blocks.
     */
    fun repostGuarded(): Repost = synchronized(lock) {
        if (busy != null) return@synchronized Repost.Failed
        val earlier = guard as? UnconfirmedSend ?: return@synchronized Repost.Failed
        busy = VaultBusy.Posting
        try {
            val answer = repostAsked(earlier)
            if (answer == Repost.Out || guards.isFound(earlier)) {
                guards.letGo(guardKey, earlier) { guard = null }
                guards.answered(guardKey, earlier)
            }
            val outcome = guards.ended(earlier, answer)
            if (outcome == Repost.Out) {
                draft.reset()
                dropHeld()
                lastError = null
                repostedTxid = guards.foundUntold(earlier.txid)?.txid ?: earlier.txid
            }
            outcome
        } finally {
            busy = null
        }
    }

    /** Whether 5.1 offers the clear: at once for a damaged guard file, else once the guard is old enough by [offersUnconfirmedClear]. */
    fun clearOffered(): Boolean = when (val pending = guard) {
        null -> false
        DamagedGuard -> true
        is UnconfirmedSend -> offersUnconfirmedClear(pending.sinceSeconds, nowSeconds())
    }

    /**
     * The user checked the explorer and found no such transaction: asks the nodes too ([clearAsked]), and drops the guard here with its line, and in
     * the file, so a payment can start, only when they do not know it. Once they know it, [draft] loses the payment as after a read ([lost]), or
     * with one of an earlier run whatever it holds, the payment held for signatures included. A damaged file stays damaged for every other
     * several-key wallet, since any of them may have a payment out. The send is [VaultBusy.Asking] meanwhile, without [lock], so no other call
     * starts, and [ClearAnswer.NotAsked] while another one runs. Cancelled, it ends the claim and drops nothing.
     */
    suspend fun clearGuard(): ClearAnswer {
        val pending = guard ?: return ClearAnswer.Cleared
        val claimed = synchronized(lock) { (busy == null).also { if (it) busy = VaultBusy.Asking } }
        if (!claimed) return ClearAnswer.NotAsked
        try {
            val needsBlock = pending is UnconfirmedSend && pending.holdsCancel
            return core.clearAsked(pending, needsBlock, network, guards, nowSeconds, worker) { txid, notKnown ->
                synchronized(lock) {
                    guards.letGo(guardKey, pending, txid, notKnown, draft) {
                        if (guard == pending) guard = null
                        lastError = null
                        if (draft.found?.earlier == true) dropHeld()
                    }
                }
            }
        } finally {
            synchronized(lock) { busy = null }
        }
    }

    /** Lets the payment held go with its signatures. */
    private fun dropHeld() {
        state = VaultSendState.Form
        signedAt = emptyMap()
    }

    /** The payment key [index] may sign now: held, one the node may still take, and still needing that key. */
    private fun heldFor(index: Int): VaultPayment? =
        (state as? VaultSendState.Collecting)?.takeIf { !it.stale && needsKey(index) }?.payment

    /**
     * A read of the wallet found [payment] on the chain, which this send posted, or the last one before it ([PendingPayments.follow]), and
     * [formLost] says that [draft] held it and lost it. The guard and the lines go, and [repostedTxid] names it when [draft] asks for another one,
     * the guard cleared before or not. The payment held is [VaultSendState.Sent], or goes with its signatures when it is the same payment made
     * again. Changes only state ([PostedSend.onFound]), on the read's thread, and never takes [lock], which a post holds while it waits.
     */
    private fun lost(payment: PostedPayment, formLost: Boolean) {
        val guarded = (guard as? UnconfirmedSend)?.txid == payment.txid
        if (guarded) guard = null
        if (guarded || formLost) lastError = null
        // Beside the panel of another payment that may be out, the line would read as the answer to that one.
        repostedTxid = payment.txid.takeIf { !formLost && guard == null }
        val held = (state as? VaultSendState.Collecting)?.payment ?: return
        if (held.txid == payment.txid) {
            state = VaultSendState.Sent(held, payment.sinceSeconds)
        } else if (held.request.samePayment(payment.request)) {
            dropHeld()
        }
    }

    private fun firstPost(held: VaultPayment, pending: UnconfirmedSend, hex: String): Boolean = try {
        if (guards.posting(guardKey, pending.txid) { core.postHex(network, hex, pending.txid) } != null) {
            out(held, pending)
        } else {
            // Its guard left the phone again before the post, so nothing was posted.
            guards.settle(guardKey, pending)
            fail(GUARD_NOT_SAVED)
        }
    } catch (e: MobileSignerException.BroadcastUnknown) {
        unknown(held, pending)
    } catch (e: MobileSignerException.InvalidPsbtJson) {
        if (guards.isFound(pending)) return out(held, pending)
        // Nothing is out: the node refused these bytes, or the core refused before it posted anything.
        guards.settle(guardKey, pending)
        if (refusedByNode(e)) {
            // 5.2 says it as 5.8.1, so no line stays behind for 5.1 to show.
            state = VaultSendState.Collecting(held, stale = true)
            false
        } else {
            fail(sendErrorThai(e.message))
        }
    } catch (e: Exception) {
        unknown(held, pending)
    }

    private fun repostSame(held: VaultPayment, earlier: UnconfirmedSend): Boolean {
        val answer = repostAsked(earlier)
        return when (val outcome = if (guards.isFound(earlier)) Repost.Found else answer) {
            Repost.Out, Repost.Found -> out(held, earlier)
            Repost.Unknown -> unknown(held, earlier)
            Repost.Refused, Repost.Failed -> stopped(earlier, REPOST_NOT_TAKEN)
            is Repost.Stopped -> stopped(earlier, outcome.line, outcome.txid)
        }
    }

    /** Posts the bytes of the guard [earlier] again, unless a payment that the user cleared before may be out beside it ([repostStops]). */
    private fun repostAsked(earlier: UnconfirmedSend): Repost {
        val beside = guards.unseenBeside(earlier, guardKey)
        return core.repostStops(network, guards, beside)
            ?: guards.repost(guardKey, earlier, beside, ::clearedIsOut) { hex -> posted(hex, earlier.txid) }
            ?: Repost.Failed
    }

    /** [held] is out, which a read that found it first may have said already ([lost]). */
    private fun out(held: VaultPayment, sent: UnconfirmedSend): Boolean {
        guards.settle(guardKey, sent)
        guards.answered(guardKey, sent)
        guard = null
        lastError = null
        if (state !is VaultSendState.Sent) state = VaultSendState.Sent(held, sent.sinceSeconds)
        return true
    }

    private fun unknown(held: VaultPayment, pending: UnconfirmedSend): Boolean {
        if (guards.isFound(pending)) return out(held, pending)
        return stopped(pending, SEND_UNKNOWN)
    }

    /** 5.1 stops for [earlier], which may be out, and [line] says why, with the payment [txid] when it speaks of another one. */
    private fun stopped(earlier: Unsettled, line: String, txid: String? = null): Boolean = guards.step {
        guard = earlier
        repostedTxid = null
        fail(line, txid)
    }

    /** Posts [hex], whose txid is [txid], and says how it ended, as [PhoneSingleSigChain.repost] reads the core's answers. */
    private fun posted(hex: String, txid: String): Repost = try {
        core.postHex(network, hex, txid)
        Repost.Out
    } catch (e: MobileSignerException.BroadcastUnknown) {
        Repost.Unknown
    } catch (e: MobileSignerException.InvalidPsbtJson) {
        if (refusedByNode(e)) Repost.Refused else Repost.Failed
    } catch (e: Exception) {
        Repost.Failed
    }

    private fun refusedByNode(e: MobileSignerException.InvalidPsbtJson): Boolean =
        e.message.orEmpty().removePrefix("invalid PSBT json: ").startsWith("esplora post:")

    private fun fail(line: String, txid: String? = null): Boolean {
        // Once a read took the payment off [draft], where it went ([SendDraft.found]) is all that is left to say.
        guards.step { if (draft.found == null) failure = line to txid }
        return false
    }

    private companion object {
        const val OWNER_NOT_CONFIRMED = "ยืนยันตัวตนไม่สำเร็จ ลองอีกครั้ง · ยังไม่มีอะไรถูกเซ็น"
        const val NOT_ENOUGH_SIGNATURES = "ลายเซ็นยังไม่ครบ"
        const val ALREADY_SENT = "ส่งธุรกรรมนี้ไปแล้ว"
        const val SEND_UNKNOWN = "ยังไม่ทราบว่าการส่งออกไปแล้วหรือยัง อย่าส่งซ้ำ"
        const val REPOST_NOT_TAKEN = "เครือข่ายไม่รับรายการเดิม อาจยืนยันไปแล้ว ตรวจรายการของ Wallet หรือใน explorer"
    }
}

/** Who can sign vault key [index] on this phone. Made only by [keySigners], so a signature always names a key the rule allowed. */
sealed interface KeySigner {
    val index: Int

    /** A key this phone can ask for one signature, through [VaultSend.sign] or [VaultSend.signOnDevice], which share one gate. */
    sealed interface Signable : KeySigner

    /** A wallet whose words are in memory and whose key is vault key [index]: its [words] and [passphrase] sign. */
    class Phone internal constructor(override val index: Int, val words: List<String>, val passphrase: String) : Signable

    /**
     * Vault key [index] is a keyring key read from a [kind] device, which [VaultSend.signOnDevice] reaches over Bluetooth. It carries no
     * path and no fingerprint: the send reads both from the wallet's descriptor, the one Rust checks the device against, so a row can never
     * point a device at another key. No owner check: the device's PIN and button are the confirmation.
     */
    class Device internal constructor(override val index: Int, val kind: WalletKind) : Signable

    /** Nothing on this phone can sign key [index] now. [reason] is the row's short line, draft copy no board draws. */
    class Elsewhere internal constructor(override val index: Int, val reason: String) : KeySigner
}

/** Rust answered a signature, and the answer is not the payment held with the row's key newly signed, so nothing of it was kept. */
internal class AnswerRefused(message: String) : Exception(message)

/**
 * One rule for every row of 5.2: vault key i is [KeySigner.Phone] when a wallet of [listed] ([Wallets.listed]: past setup, words in memory)
 * has fingerprint == keyFingerprints[i], ignoring case, and xpub == xpubsIn(bsms)[i], the pair [vaultKeyRows] names a key by. Otherwise the
 * [keyring] entry of that pair decides: [KeySigner.Device] for a real Jade or Safe 7 key, else [KeySigner.Elsewhere] with why, a stand-in,
 * another phone's, or none.
 */
internal fun keySigners(vault: CreatedVault, listed: List<OnboardingSession>, keyring: List<SavedKey>): List<KeySigner> {
    val xpubs = xpubsIn(vault.bsms)
    return vault.keyFingerprints.mapIndexed { i, fingerprint ->
        val xpub = xpubs.getOrNull(i)
        val phone = listed.firstOrNull { xpub != null && it.xpub == xpub && it.fingerprint.equals(fingerprint, ignoreCase = true) }
        if (phone != null) return@mapIndexed KeySigner.Phone(i, phone.words, phone.passphrase)
        val key = vaultKey(vault, i, xpub, keyring)
        when {
            key?.isMock == true -> KeySigner.Elsewhere(i, STAND_IN_KEY)
            key?.source == KeySourceLabel.Jade -> KeySigner.Device(i, WalletKind.JADE)
            key?.source == KeySourceLabel.TrezorSafe7 -> KeySigner.Device(i, WalletKind.TREZOR_SAFE7)
            key?.source == KeySourceLabel.MebitOther -> KeySigner.Elsewhere(i, KEY_ON_ANOTHER_PHONE)
            else -> KeySigner.Elsewhere(i, KEY_NOT_HERE)
        }
    }
}

/**
 * The [keyring] entry of vault key [i]: the key picked at creation ([CreatedVault.keyIds]) while it still holds that xpub and fingerprint, so a
 * Jade and a Safe 7 restored from one phrase each keep the wallets they were picked for; else the first entry holding the pair, for a wallet
 * saved before MV2 or a picked key since deleted.
 */
internal fun vaultKey(vault: CreatedVault, i: Int, xpub: String?, keyring: List<SavedKey>): SavedKey? {
    val fingerprint = vault.keyFingerprints.getOrNull(i) ?: return null
    if (xpub == null) return null
    fun SavedKey.holdsIt() = this.xpub == xpub && this.fingerprint.equals(fingerprint, ignoreCase = true)
    return vault.keyIds.getOrNull(i)?.let { id -> keyring.find { it.id == id && it.holdsIt() } } ?: keyring.find { it.holdsIt() }
}

/**
 * The indices of [vault]'s keys that were in the keyring when the wallet was created or imported ([CreatedVault.keyIds]) and are in none of
 * [wholeKeyring] now, so deleted from this phone. Read from the keyring each time, so a key that comes back leaves the set. Empty while
 * [wholeKeyring] is null ([Wallets.wholeKeyring]), and never holds a key that was not here, one of a wallet saved before MV2, or one whose
 * xpub cannot be read. It says nothing of who can sign, which [keySigners] decides.
 */
internal fun deletedKeys(vault: CreatedVault, wholeKeyring: List<SavedKey>?): Set<Int> {
    if (wholeKeyring == null) return emptySet()
    val xpubs = xpubsIn(vault.bsms)
    return vault.keyIds.indices.filter { i ->
        val xpub = xpubs.getOrNull(i)
        vault.keyIds[i].isNotEmpty() && xpub != null && vaultKey(vault, i, xpub, wholeKeyring) == null
    }.toSet()
}

internal const val KEY_ON_ANOTHER_PHONE = "กุญแจนี้อยู่บนมือถืออีกเครื่อง"
internal const val STAND_IN_KEY = "กุญแจจำลอง เซ็นไม่ได้"
internal const val KEY_NOT_HERE = "ไม่พบกุญแจนี้ในเครื่อง"

// The lines of the signing failures, as the approved boards 5.3.2.2 to 5.3.x.6 write them.

/** A prepare, a broadcast or a signature tried while a signature holds the send, and 5.2's line while a device still holds it after the user left its screen. */
internal const val BUSY = "รอให้การเซ็นที่ค้างอยู่จบก่อน · ยกเลิกบนอุปกรณ์ได้"

/** More than one device of the kind in range, so the app cannot tell which one holds the key. */
internal const val SEVERAL_DEVICES_LINE = "เจออุปกรณ์ชนิดเดียวกันมากกว่าหนึ่งเครื่อง ปิดเครื่องที่ไม่ใช้ แล้วลองใหม่"
internal const val SEVERAL_DEVICES_NOTE = "ยังไม่มีอะไรถูกส่งไปที่อุปกรณ์ · เงินยังไม่ถูกส่ง"

/** The device refused before it showed anything: a locked device, a wrong PIN, no internet for a Jade's PIN, or a busy device. [word] names it; only a Jade's PIN needs the internet. */
internal fun notReadyLine(word: String): String =
    if (word == "Jade") "ปลดล็อก Jade ด้วย PIN บนตัวเครื่อง และให้มือถือต่ออินเทอร์เน็ต แล้วลองใหม่" else "ปลดล็อก $word บนตัวเครื่อง แล้วลองใหม่"
internal const val NOT_READY_NOTE = "ไม่มีลายเซ็นถูกบันทึก · เงินยังไม่ถูกส่ง"

/**
 * Whether [error] is a Jade saying its wallet is pinned to the other network, which its first unlock sets for good. vault-core words it
 * "Jade: network mismatch: …" (`jade.rs`), and a Trezor's mismatch says "Trezor: …", so this matches the Jade's prefix only.
 */
internal fun isJadeOtherNetwork(error: Throwable): Boolean = error is BleException.Refused && error.message.orEmpty().startsWith("Jade: network mismatch")

/** Adding a key from a Jade that is pinned to the other network. Awaiting design review, no board. */
internal fun jadeOtherNetworkLine(network: KeyNetwork): String =
    if (network == KeyNetwork.MAIN) "Jade เครื่องนี้ผูกกับเครือข่ายทดสอบตั้งแต่ปลดล็อกครั้งแรก จึงใช้กับ Mainnet ไม่ได้"
    else "Jade เครื่องนี้ผูกกับ Mainnet ตั้งแต่ปลดล็อกครั้งแรก จึงใช้กับ Testnet4 ไม่ได้"

/** The device answered, and mebit refused the answer: not the device's refusal. */
internal const val ANSWER_REFUSED_LINE = "ลายเซ็นที่อุปกรณ์ส่งกลับมาไม่ตรงกับรายการที่คุณเห็น mebit จึงไม่นับ"
internal const val BAD_ANSWER_NOTE = "ไม่มีลายเซ็นถูกบันทึก · ลองเซ็นอีกครั้ง"

/** The user declined the Jade's registration of the wallet. */
internal const val REGISTRATION_DECLINED_LINE = "คุณกดปฏิเสธการลงทะเบียนบน Jade จึงยังเซ็นไม่ได้ ไม่มีลายเซ็นถูกบันทึก"
internal const val REGISTRATION_DECLINED_NOTE = "Jade ต้องรู้จัก Wallet ก่อนจึงจะเซ็นได้ · ลองอีกครั้ง"

/** The Jade cannot register the wallet [name]: its list is full, another wallet holds the name, or the wallet has more than seven signers. */
internal fun cannotRegisterLine(name: String): String = "Jade เต็ม หรือมี Wallet อื่นใช้ชื่อ $name อยู่แล้ว mebit จึงไม่เซ็น"
internal const val CANNOT_REGISTER_NOTE = "ลบ Wallet ที่ไม่ใช้ออกจาก Jade แล้วลองใหม่"

/**
 * The key of [vault]'s line in the vault guard file: 8 lowercase hex of SHA-256 over a tag and its receive address, the shape the guard file's
 * key takes, so the file holds no address. Only its keys and m make the address, so a book edit that renumbers ids never moves a guard. Two
 * wallets that met on these 32 bits would share one guard, which only refuses a payment.
 */
internal fun vaultGuardKey(vault: CreatedVault): String =
    sha256("mebit/vault-guard/v1 ${vault.address}".encodeToByteArray()).take(4).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

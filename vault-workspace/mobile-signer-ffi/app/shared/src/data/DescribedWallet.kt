package com.mebit.app.data

import com.mebit.ffi.signer.FeeTiers
import com.mebit.ffi.signer.FoundWallet
import com.mebit.ffi.signer.HotScan
import com.mebit.ffi.signer.HotSendResult
import com.mebit.ffi.signer.HotTx
import com.mebit.ffi.signer.HotTxDetail
import com.mebit.ffi.signer.HotWalletSnapshot
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.PairingCodes
import com.mebit.ffi.signer.PreparedSend
import com.mebit.ffi.signer.SignSteps
import com.mebit.ffi.signer.SpendReview
import com.mebit.ffi.signer.TxSeen
import com.mebit.ffi.signer.WalletBalance
import com.mebit.ffi.signer.WalletShape
import com.mebit.ffi.signer.chainFindTx
import com.mebit.ffi.signer.hotBroadcast
import com.mebit.ffi.signer.hotFeeTiers
import com.mebit.ffi.signer.walletBalance
import com.mebit.ffi.signer.walletDescribe
import com.mebit.ffi.signer.walletDraft
import com.mebit.ffi.signer.walletFinish
import com.mebit.ffi.signer.walletHistory
import com.mebit.ffi.signer.walletSignWithWords
import com.mebit.ffi.signer.walletLastReceiveAddress
import com.mebit.ffi.signer.walletOwnsAddress
import com.mebit.ffi.signer.walletSnapshot
import com.mebit.ffi.signer.walletTxDetail
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Clock

/** [read]'s answer as the detail screen's: Loaded, NotFound when the explorer does not know the txid, or Failed with the core's message. */
internal inline fun detailLoad(read: () -> HotTxDetail?): TxDetailLoad.Done = try {
    read()?.let { TxDetailLoad.Loaded(it) } ?: TxDetailLoad.NotFound
} catch (e: Exception) {
    TxDetailLoad.Failed(e.message ?: e.toString())
}

/**
 * What Home 4.1, Receive, Send and the slip 4.6 read of a one-key wallet, whichever signs its payments: [PhoneSingleSigChain] for the
 * phone's own key, [DescribedWallet] for a Jade or a Safe 7. Each says how to pay.
 */
interface HomeSource {
    /** [WalletMode.Demo] until the first refresh ends, then Live or Unavailable. */
    val mode: WalletMode
    val scan: HotScan
    val balanceSats: Long
    val spendableSats: Long

    /** False until a refresh read the whole wallet: screens show a dash, not [balanceSats], and no payment can start. */
    val balanceKnown: Boolean

    /** Empty until the first [refresh] of this run asked the scan this phone keeps: receive address 0 may be a used one. */
    val receiveAddress: String
    val addressIsReal: Boolean
    val history: List<HotTx>
    val lastError: String?
    val lastFailure: String?
    val unconfirmedSend: Unsettled?

    /**
     * The last payment of this wallet that this run knows went out, with what was signed: its post or its fee bump was answered so, or a read of
     * the chain or the user's clear found it and its form lost it. Never a cancel. Null before the first one, and after a fee bump of a payment
     * that an earlier run posted, because this run does not know its address. It can change while a slip is open, so a slip keeps its own.
     * Wallets of one key share what this run posted, so one that was found can be another wallet's payment, and a page asks too whether it signed it.
     */
    val lastSent: PostedPayment?

    fun unconfirmedClearOffered(): Boolean

    fun boundWithin(seconds: Long): Boolean

    suspend fun refresh()
}

/**
 * The wallet_* calls, the fee tiers and the post, for every wallet the book describes by a descriptor: a Jade or Safe 7 one-key
 * wallet ([DescribedWallet], [HardwareWallets]) and a several-key wallet ([VaultSend], [Wallets]' reads of one). Tests pass fakes,
 * so they need no native library and no network.
 */
internal class DescribedCore(
    val snapshot: (String, KeyNetwork) -> HotWalletSnapshot = { d, n -> walletSnapshot(d, n) },
    val history: (String, KeyNetwork) -> List<HotTx> = { d, n -> walletHistory(d, n) },
    val detail: (String, KeyNetwork, String) -> HotTxDetail? = { d, n, txid -> walletTxDetail(d, n, txid) },
    val draft: (String, KeyNetwork, String, ULong?, ULong) -> SpendReview = { d, n, to, sats, rate -> walletDraft(d, n, to, sats, rate) },
    val finish: (String, KeyNetwork, String, String) -> PreparedSend = { d, n, psbt, txid -> walletFinish(d, n, psbt, txid) },
    val feeTiers: (KeyNetwork) -> FeeTiers = { hotFeeTiers(it) },
    val postHex: (KeyNetwork, String, String) -> HotSendResult = { n, hex, txid -> hotBroadcast(n, hex, txid) },
    val describe: (String, KeyNetwork) -> WalletShape = { d, n -> walletDescribe(d, n) },
    /** A balance from the scan alone, with no coin list: the wallet list's figure and a several-key wallet's detail. */
    val balance: (String, KeyNetwork) -> WalletBalance = { d, n -> walletBalance(d, n) },
    /** The receive address the scan this phone keeps gives, with no request. It never waits for a read of the wallet in progress. */
    val lastReceive: (String, KeyNetwork) -> String = { d, n -> walletLastReceiveAddress(d, n) },
    private val ownsAddress: (String, KeyNetwork, String) -> Boolean = { d, n, address -> walletOwnsAddress(d, n, address) },
    /** (descriptor, network, psbt, the unsigned txid the user was shown, words, passphrase). */
    val signWithWords: (String, KeyNetwork, String, String, List<String>, String) -> SpendReview =
        { d, n, psbt, txid, words, passphrase -> walletSignWithWords(d, n, psbt, txid, words, passphrase) },
    /** What the nodes in use know of a txid. Throws when none could say. Asked through [askNodes]. */
    val findTx: (KeyNetwork, String) -> TxSeen = { n, txid -> chainFindTx(txid, n) },
) {
    /** [lastReceive], or [first], the wallet's receive address 0, when the core cannot say. */
    fun keptReceive(descriptor: String, network: KeyNetwork, first: String): String =
        try {
            lastReceive(descriptor, network)
        } catch (_: Exception) {
            first
        }

    /** Whether [destination] is the wallet's own, so a payment to it leaves only the fee. False when the core cannot say, because Review's figures must not stop a payment. */
    fun toSelf(descriptor: String, network: KeyNetwork, destination: String): Boolean =
        try {
            ownsAddress(descriptor, network, destination)
        } catch (_: Exception) {
            false
        }
}

/** What a payment takes out of its wallet, in sats: the fee alone when it pays the wallet itself ([toSelf]). */
internal fun leavingSats(amountSats: Long, feeSats: Long, toSelf: Boolean): Long = if (toSelf) feeSats else amountSats + feeSats

/** A payment of a [DescribedWallet], from Review to the post. */
sealed interface DevicePayment {
    /** What it was drafted for, so it cannot go for a form that asks for something else. */
    val request: SendRequest

    /** The payment as wallet_draft built it, and as the device will show it. */
    val review: SpendReview

    /** Whether it pays the wallet's own address ([DescribedCore.toSelf]). */
    val toSelf: Boolean

    /** Review 4.5's payment. Nothing is signed. */
    data class Drafted(override val request: SendRequest, override val review: SpendReview, override val toSelf: Boolean = false) : DevicePayment

    /** The device signed it and the core finished it into [prepared], the bytes [DescribedWallet.post] sends. */
    data class Signed(override val request: SendRequest, override val review: SpendReview, val prepared: PreparedSend, override val toSelf: Boolean = false) : DevicePayment
}

/**
 * The chain side of a one-key hardware wallet: what [PhoneSingleSigChain] is to a phone wallet, with the device signing in place of the
 * phone's key, and no fee bump or cancel. Every call that reaches Rust or the network suspends and runs on [io], off the main thread.
 * The pay-twice guard is [OneKeyGuard], as a phone wallet's: this wallet's own, and an older one of a phone key of the same words.
 */
class DescribedWallet internal constructor(
    wallet: HardwareWallet,
    private val payments: PendingPayments,
    private val link: HardwareLink,
    private val core: DescribedCore = DescribedCore(),
    private val nowSeconds: () -> Long = { Clock.System.now().epochSeconds },
    private val io: CoroutineDispatcher = Dispatchers.Default,
    private val saved: () -> HardwareWallet? = { null },
    keyGuards: KeyGuards,
) : HomeSource, GuardExits {
    private val made = wallet
    private val guards = OneKeyGuard(payments, keyGuards, wallet.guardKey, wallet.fingerprint)

    /** The wallet as the book names it now ([saved], of the same descriptor), and as this was made with once it is removed. */
    val wallet: HardwareWallet get() = saved() ?: made

    /** The network of the book that holds [wallet], which every read, post and device call of it is on. */
    val network: KeyNetwork get() = wallet.network

    override var mode: WalletMode by SteppedState(WalletMode.Demo)
        private set
    override var scan: HotScan by SteppedState(HotScan.COMPLETE)
        private set
    override var balanceSats: Long by SteppedState(0L)
        private set
    override var spendableSats: Long by SteppedState(0L)
        private set

    override var receiveAddress: String by SteppedState("")
        private set
    override var history: List<HotTx> by SteppedState(emptyList())
        private set
    override var lastError: String? by SteppedState(null)
        private set

    /** The Rust text of what the last refresh could not load, for a debug build's line. */
    override var lastFailure: String? by SteppedState(null)
        private set

    /** The payment that may be out, as [PhoneSingleSigChain.unconfirmedSend] is for a phone wallet: set before the post, so no second payment can start. */
    override var unconfirmedSend: Unsettled? by SteppedState(null)
        private set
    override var lastSent: PostedPayment? by SteppedState(null)
        private set

    /** The payment between Review and the post, or null. Nothing of it is guarded or out. */
    var payment: DevicePayment? by SteppedState(null)
        private set

    override val balanceKnown: Boolean get() = figuresKnown(mode, scan)

    /** Every address comes from the key, so money sent to it arrives. */
    override val addressIsReal: Boolean get() = receiveAddress.isNotEmpty()

    /** Counts the drops of [payment], so a draft or a sign that returns after [dropPayment] holds nothing. */
    private var paymentEpoch: Int by SteppedState(0)

    /** Runs Home's refresh and a list's refresh one after the other, so an older one can never end last. */
    private val refreshLock = Mutex()

    private var lastBoundSeconds: Long? = null

    override fun boundWithin(seconds: Long): Boolean = lastBoundSeconds?.let { nowSeconds() - it in 0..seconds } == true

    override fun unconfirmedClearOffered(): Boolean = clearOffered(unconfirmedSend, nowSeconds())

    /**
     * Snapshot, then history, as [PhoneSingleSigChain.refresh] reads a phone wallet. A wallet with no guard takes the one the phone keeps
     * for it ([OneKeyGuard.held]), and [OneKeyGuard.foundIn] settles it. A failed snapshot leaves no figures and the address the scan this phone keeps gives, receive address 0 when that fails.
     */
    override suspend fun refresh(): Unit = refreshLock.withLock {
        withContext(io) {
            lastError = null
            lastFailure = null
            // The wallets of one key share its older guard, so another of them may have cleared or replaced it since.
            val shown = unconfirmedSend
            val held = guards.heldAfter(shown)
            // In one step, because a post that claims its guard between the test and the write would lose it here.
            inOneStep { if (unconfirmedSend == shown) unconfirmedSend = held }
            // Before the read, which can wait on a host for minutes, and which holds the scan this asks.
            if (receiveAddress.isEmpty()) receiveAddress = core.keptReceive(wallet.descriptor, network, wallet.address)
            try {
                show(core.snapshot(wallet.descriptor, network))
                val awaited = payments.awaited(wallet.guardKey, unconfirmedSend)
                // A history failure is not the wallet's, so its own try keeps it from changing the mode or reaching lastError.
                val loaded = try {
                    core.history(wallet.descriptor, network)
                } catch (e: Exception) {
                    lastFailure = "history: ${e.message ?: e}"
                    null
                }
                history = loaded ?: emptyList()
                if (loaded != null) for (send in awaited + payments.postedSince(wallet.guardKey, awaited)) guards.foundIn(send, loaded) { core.detail(wallet.descriptor, network, it) }?.let { letGo(send, it) }
            } catch (e: Exception) {
                // Mode first, so no frame shows the cleared balance as a known one.
                mode = WalletMode.Unavailable
                lastError = readErrorThai(e.message)
                lastFailure = "snapshot: ${e.message ?: e}"
                balanceSats = 0L
                spendableSats = 0L
                history = emptyList()
                receiveAddress = core.keptReceive(wallet.descriptor, network, wallet.address)
            }
            lastBoundSeconds = nowSeconds()
        }
    }

    /** Takes [snap]'s figures and status in one snapshot of the state, so no frame pairs a new partial sum with an old complete status. */
    private fun show(snap: HotWalletSnapshot) = inOneStep {
        scan = snap.scan
        receiveAddress = snap.receiveAddress
        balanceSats = snap.balanceSats.toLong()
        spendableSats = snap.spendableSats.toLong()
        mode = WalletMode.Live
        lastError = scanErrorThai(snap.scan)
    }

    /** What the detail screen knows of [txid] beyond its row. Writes no wallet state, because the screen owns the answer. */
    suspend fun detail(txid: String): TxDetailLoad.Done = withContext(io) {
        detailLoad { core.detail(wallet.descriptor, network, txid) }
    }

    /** The Send screen's fee tiers, the fixed ones when the network cannot be reached. */
    suspend fun feeTiers(): LiveFeeTiers = withContext(io) {
        try {
            LiveFeeTiers.of(core.feeTiers(network))
        } catch (e: Exception) {
            LiveFeeTiers.DEFAULT
        }
    }

    /**
     * Builds the unsigned payment of [amountSats] to [destination], or of the whole spendable balance when [amountSats] is null, at
     * [rateSatVb], and holds it in [payment] for Review in place of one held. Signs and posts nothing. False with a Thai [lastError]
     * while an earlier payment may be out, while the balance is not known, or when the core refuses, and false with no error when
     * [dropPayment] ran meanwhile.
     */
    suspend fun draft(destination: String, amountSats: Long?, rateSatVb: Long): Boolean {
        lastError = null
        payment = null
        val epoch = paymentEpoch
        if (unconfirmedSend != null) {
            lastError = EARLIER_UNSETTLED
            return false
        }
        if (!balanceKnown) {
            lastError = BALANCE_UNKNOWN
            return false
        }
        val drafted = try {
            withContext(io) {
                val review = core.draft(wallet.descriptor, network, destination, amountSats?.toULong(), rateSatVb.toULong())
                val request = SendRequest(destination, amountSats ?: review.payments.sumOf { it.sats }.toLong(), rateSatVb, sendAll = amountSats == null)
                DevicePayment.Drafted(request, review, core.toSelf(wallet.descriptor, network, destination))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            lastError = sendErrorThai(e.message)
            return false
        }
        if (epoch != paymentEpoch) return false
        payment = drafted
        return true
    }

    /**
     * Has the device [found] sign the drafted payment. [HardwareLink] refuses a device that does not hold this wallet's key before
     * anything shows on it, signWalletPsbt shows the payment the draft named by its unsigned txid, and wallet_finish, given that same
     * txid, makes the bytes [post] sends. True once [payment] is [DevicePayment.Signed]. False, with nothing asked of the device, when
     * no payment is drafted, and false when [dropPayment] ran meanwhile. Throws the link's BleException and the core's refusal, and the
     * payment stays drafted. [steps] hears showing from Rust, off the main thread, just before the device shows the payment, for Sign
     * 4.5.3. A one-key wallet registers nothing.
     */
    suspend fun sign(found: FoundWallet, codes: PairingCodes, steps: SignSteps): Boolean {
        val drafted = payment as? DevicePayment.Drafted ?: return false
        val epoch = paymentEpoch
        val review = drafted.review
        val signed = link.use(found, wallet.path, expect = wallet.fingerprint, codes) {
            it.link.signWalletPsbt(wallet.descriptor, review.psbt, review.unsignedTxid, steps)
        }
        val prepared = withContext(io) { core.finish(wallet.descriptor, network, signed.psbt, review.unsignedTxid) }
        if (epoch != paymentEpoch) return false
        payment = DevicePayment.Signed(drafted.request, review, prepared, drafted.toSelf)
        return true
    }

    /** Lets the payment go without posting it, a draft or a sign still running included. Nothing of it was guarded or posted. */
    fun dropPayment() {
        paymentEpoch++
        payment = null
    }

    /**
     * Posts the signed payment once the user confirmed it and only while [form] still asks for it, through [postWithGuard] under this wallet's
     * guard key. Answers it once it is out, or once a [refresh] found it on the chain while the post waited, for the slip to show, and keeps it
     * in [lastSent]. Null with a Thai [lastError] whenever it is not out, and null with nothing posted and no error when no payment is signed or
     * a [refresh] took it off [form].
     * Before all that the nodes are asked about each payment the user cleared here, as in [PhoneSingleSigChain.post]. While nobody can say, the
     * signed payment stays in [payment], so the next try needs no device.
     */
    suspend fun post(form: SendDraft): PostedPayment? = withContext(io) {
        lastError = null
        // Another payment may be out: this one must not go, and that payment's guard must not be overwritten.
        if (unconfirmedSend != null) {
            lastError = EARLIER_UNSETTLED
            return@withContext null
        }
        val signed = payment as? DevicePayment.Signed ?: return@withContext null
        val (request, _, prepared) = signed
        val next = PostedPayment(prepared.txid, request, prepared.amountSats.toLong(), prepared.feeSats.toLong())
        val unseen = guards.unseen(nowSeconds())
        val known = { earlier: UnconfirmedSend, txid: String -> payments.tell(wallet.guardKey, earlier, txid, next, form) { guardLeft(formLost = true) } }
        val stop = core.earlierStops(network, payments, unseen, known)
        ensureActive()
        // It can be let go while the nodes are asked.
        if (stop != null || payment !== signed) {
            lastError = stop?.let(::postedLine)
            return@withContext null
        }
        payment = null
        val pending = UnconfirmedSend(prepared.txid, nowSeconds(), prepared.hex.takeIf { txidOf(it) == prepared.txid })
        val sent = next.copy(sinceSeconds = pending.sinceSeconds)
        val post = PostedSend(sent, form, ::found)
        val posted = postWithGuard(
            pending,
            prepared.hex,
            network,
            postHex = { net, hex, txid -> payments.posting(wallet.guardKey, txid) { core.postHex(net, hex, txid) } },
            claim = { send ->
                guards.claim(send, post, unseen, known).also {
                    if (it == Claim.Written) unconfirmedSend = send
                    // Another wallet of this key cleared a payment meanwhile, and the next try asks about it.
                    if (it == Claim.Unasked) payment = signed
                }
            },
            clear = { letGo(it) },
        )
        when (posted) {
            is Posted.Taken -> unconfirmedSend = posted.earlier
            Posted.Damaged -> unconfirmedSend = DamagedGuard
            else -> Unit
        }
        lastError = postedLine(posted)
        if (posted != Posted.Out && !(posted.began && payments.isFound(pending))) return@withContext null
        payments.answered(wallet.guardKey, pending)
        lastError = null
        lastSent = sent
        // Its own try: the payment is out, and reading it as failed invites a retry that pays twice.
        try {
            show(core.snapshot(wallet.descriptor, network))
        } catch (e: Exception) {
        }
        // Not [lastSent], which a read that ended meanwhile can have moved to an older payment.
        sent
    }

    /** Posts the guarded payment's own bytes again, as [PhoneSingleSigChain.repost] does: the same transaction, so it can never pay twice, and not beside a cleared payment that may be out. Only [Repost.Out] and [Repost.Found] drop the guard. */
    override suspend fun repost(guard: UnconfirmedSend?): Repost = withContext(io) {
        val pending = guard ?: unconfirmedSend as? UnconfirmedSend ?: return@withContext Repost.Failed
        val beside = guards.unseenBeside(pending)
        val outcome = core.repostStops(network, payments, beside)
            ?: payments.repost(guards.lineOf(pending), pending, beside, ::clearedIsOut) { hex -> postAgain(core.postHex, network, hex, pending.txid) }
            ?: Repost.Failed
        if (payments.isFound(pending) || outcome == Repost.Out && !pending.holdsCancel) {
            // It is out, so its guard has nothing left to say here, even while the phone keeps it for another repost that still runs.
            if (!letGo(pending) && unconfirmedSend == pending) unconfirmedSend = null
            payments.answered(wallet.guardKey, pending)
        }
        payments.ended(pending, outcome)
    }

    override fun foundUntold(txid: String): FoundTx? = payments.untold[txid]

    override suspend fun clearUnconfirmedSend(guard: Unsettled, form: SendDraft): ClearAnswer =
        core.clearAsked(guard, guards.needsBlock(guard), network, payments, nowSeconds, io) { txid, notKnown -> letGo(guard, txid, notKnown, form) }

    /** As [PhoneSingleSigChain.letGo]: another guard the phone still keeps for this wallet shows in place of [guard], and the payment [txid] that is out leaves its form in the same step. */
    private fun letGo(guard: Unsettled, txid: String? = null, notKnown: NotKnown? = null, form: SendDraft? = null): Boolean = guards.letGo(guard, txid, notKnown, form) { kept, formLost ->
        if (unconfirmedSend == guard) unconfirmedSend = kept
        guardLeft(formLost)
    }

    /** As [PhoneSingleSigChain.found]. */
    private fun found(payment: PostedPayment, formLost: Boolean) {
        if (formLost && !payment.cancelled) lastSent = payment
        guardLeft(formLost)
    }

    /**
     * What this wallet shows because of a guard, which leaves in the step that drops the guard. Another wallet of the same key, removed since,
     * may have posted the payment. Once the form lost it, only what the last read said of the wallet itself stays.
     */
    private fun guardLeft(formLost: Boolean) {
        // The same payment signed again, after the user cleared its guard, must not follow the one that is out.
        if (formLost) dropPayment()
        if (formLost || unconfirmedSend == null && (lastError == SEND_UNKNOWN || lastError == EARLIER_UNSETTLED)) lastError = scanErrorThai(scan)
    }
}

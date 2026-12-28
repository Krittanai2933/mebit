package com.mebit.app.data

import com.mebit.app.Place
import com.mebit.app.sha256
import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.HotScan
import com.mebit.ffi.signer.HotTx
import com.mebit.ffi.signer.HotWalletSnapshot
import com.mebit.ffi.signer.HwAccountKey
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.PreparedSend
import com.mebit.ffi.signer.QuotedSend
import com.mebit.ffi.signer.WalletShape
import com.mebit.ffi.signer.hotPrepareCancel
import com.mebit.ffi.signer.hotPrepareFeeBump
import com.mebit.ffi.signer.hotPrepareSendAll
import com.mebit.ffi.signer.hotPrepareSendAtRate
import com.mebit.ffi.signer.hotQuoteSend
import com.mebit.ffi.signer.walletDescribe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Clock

data class SingleSigRecord(
    val id: String,
    val name: String,
    val addressType: AddressType,
    val fingerprint: String,
    val xpub: String,
    val address: String,
    val pending: String = "",
    val network: KeyNetwork,
) {
    val path: String get() = oneKeyPath(addressType, network)

    val descriptor: String get() = oneKeyDescriptor(addressType, network, fingerprint, xpub)

    val guardKey: String
        get() = sha256(descriptor.encodeToByteArray()).take(4).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
}

/** "กระเป๋าใช้จ่าย", then "กระเป๋า 2" and on: one past the highest number a [saved] name carries, past every name in [taken]. */
internal fun singleSigWalletName(saved: List<SingleSigRecord>, taken: List<String> = saved.map { it.name }): String {
    if ("กระเป๋าใช้จ่าย" !in taken) return "กระเป๋าใช้จ่าย"
    val highest = saved.mapNotNull { numberAfter("กระเป๋า", it.name) }.maxOrNull() ?: 1
    return freeNumbered("กระเป๋า", maxOf(highest, 1) + 1L, taken)
}

/** The wallet of [key] in [type], with no id and no name yet, and receive address 0 as [describe] reads it. Throws when the key is from another path or the core refuses it. */
internal fun unnamedSingleSig(type: AddressType, key: HwAccountKey, network: KeyNetwork, describe: (String, KeyNetwork) -> WalletShape): SingleSigRecord {
    require(key.derivationPath == oneKeyPath(type, network)) { "the key was read at ${key.derivationPath}, not ${oneKeyPath(type, network)}" }
    val wallet = SingleSigRecord("", "", type, key.masterFingerprint.lowercase(), key.xpub, address = "", network = network)
    return wallet.copy(address = describe(wallet.descriptor, network).firstAddress)
}

/** This book with [wallet] numbered, and named unless its name is set and free. Unchanged, with a Duplicate, when a phone or hardware wallet has its key and address type. */
internal fun VaultBook.withSingleSig(wallet: SingleSigRecord): Pair<VaultBook, SingleSigAdd> {
    val taken = hardware.firstOrNull { it.fingerprint.equals(wallet.fingerprint, ignoreCase = true) && it.addressType == wallet.addressType }?.name
        ?: singleSigs.firstOrNull { it.fingerprint.equals(wallet.fingerprint, ignoreCase = true) && it.addressType == wallet.addressType }?.name
    if (taken != null) return this to SingleSigAdd.Duplicate(taken)
    val number = nextNumber(lastSingleSigNumber, singleSigs.map { it.id }, "sig_")
    val name = wallet.name.takeIf { own -> own.isNotEmpty() && own !in walletNames } ?: singleSigWalletName(singleSigs, walletNames)
    val made = wallet.copy(id = "sig_$number", name = name)
    return copy(singleSigs = singleSigs + made, lastSingleSigNumber = number) to SingleSigAdd.Added(made)
}

sealed interface PhoneKeyLink {
    data class Present(val key: OpenWallet) : PhoneKeyLink

    data object Missing : PhoneKeyLink

    /**
     * No open key is this wallet's, but this run could not open every key on the phone, so its key may be one of those. A key that did not
     * open has no known fingerprint, so the app cannot say more. [mayOpenLater] while one of them may still open at the next launch.
     */
    data class Unopened(val mayOpenLater: Boolean) : PhoneKeyLink
}

/** The key line of a wallet's card. A draft: no board draws the unopened one. */
internal fun PhoneKeyLink.keyLine(): String = when (this) {
    is PhoneKeyLink.Present -> key.session.keyName
    PhoneKeyLink.Missing -> "ไม่มีกุญแจในเครื่อง"
    is PhoneKeyLink.Unopened -> "เปิดกุญแจไม่ได้"
}

/** Pure. Why this wallet cannot send and what to do about it, or null when its key is open. */
internal fun PhoneKeyLink.cannotSend(): CannotSend? = when (this) {
    is PhoneKeyLink.Present -> null
    PhoneKeyLink.Missing -> CannotSend("ไม่พบกุญแจนี้ในเครื่อง", "นำเข้า 24 คำเดิมเข้าคลังกุญแจเพื่อส่งเงิน", still = "กระเป๋านี้ดูยอดและรับเงินได้เท่านั้น")
    is PhoneKeyLink.Unopened -> CannotSend("เปิดกุญแจไม่ได้", if (mayOpenLater) "ปิดแล้วเปิดแอปใหม่ก่อนส่งเงิน" else "นำเข้า 24 คำเดิมเพื่อส่งเงิน")
}

/** [still] is what the wallet can do without its key, for the Send screen's banner. */
internal data class CannotSend(val why: String, val fix: String, val still: String? = null) {
    val line: String get() = "$why · $fix"
    val message: String get() = listOfNotNull(still, fix).joinToString(" · ")
}

sealed interface SingleSigAdd {
    data class Added(val wallet: SingleSigRecord) : SingleSigAdd

    data class Duplicate(val name: String) : SingleSigAdd

    data class Unreadable(val message: String) : SingleSigAdd

    /** The wallet's key is on this phone in memory only, so the saved wallet would outlive it. Nothing is written. */
    data object KeyNotSaved : SingleSigAdd

    data object NotSaved : SingleSigAdd
}

enum class SingleSigRemoval {
    Removed,
    Refused,
    NotSaved,
}

class SingleSigWallets internal constructor(
    private val book: SavedVaults,
    private val phoneKeys: () -> List<OpenWallet>,
    /** [Wallets.notKept]. No default, as in [CreateWalletDraft]. */
    private val notKept: (List<SavedKey>) -> OpenWallet?,
    private val payments: PendingPayments = PendingPayments(null),
    /** [Wallets.unopened]. No default, so no caller forgets it and calls such a key deleted. */
    private val unopened: () -> Map<Place, UnlockResult>,
    private val describe: (String, KeyNetwork) -> WalletShape = { d, n -> walletDescribe(d, n) },
    private val core: DescribedCore = DescribedCore(),
    private val nowSeconds: () -> Long = { Clock.System.now().epochSeconds },
    private val io: CoroutineDispatcher = Dispatchers.Default,
    private val quoteSend: (words: List<String>, passphrase: String, network: KeyNetwork, addressType: AddressType, destination: String, amountSats: ULong?, feeRateSatVb: ULong) -> QuotedSend = ::hotQuoteSend,
    private val prepareAtRate: (words: List<String>, passphrase: String, network: KeyNetwork, addressType: AddressType, destination: String, amountSats: ULong, feeRateSatVb: ULong) -> PreparedSend = ::hotPrepareSendAtRate,
    private val prepareAll: (words: List<String>, passphrase: String, network: KeyNetwork, addressType: AddressType, destination: String, feeRateSatVb: ULong) -> PreparedSend = ::hotPrepareSendAll,
    private val bumpAtRate: (words: List<String>, passphrase: String, network: KeyNetwork, addressType: AddressType, earlierHex: String, feeRateSatVb: ULong) -> PreparedSend = ::hotPrepareFeeBump,
    private val cancelAtRate: (words: List<String>, passphrase: String, network: KeyNetwork, addressType: AddressType, earlierHex: String, feeRateSatVb: ULong) -> PreparedSend = ::hotPrepareCancel,
) {
    private val chains = mutableMapOf<String, PhoneSingleSigChain>()

    val all: List<SingleSigRecord> get() = book.current.singleSigs

    fun find(id: String?): SingleSigRecord? = all.find { it.id == id }

    fun keyLink(wallet: SingleSigRecord): PhoneKeyLink =
        phoneKeys().firstOrNull { it.session.fingerprint.equals(wallet.fingerprint, ignoreCase = true) }
            ?.let { PhoneKeyLink.Present(it) }
            ?: unopened().values.takeIf { it.isNotEmpty() }?.let { left -> PhoneKeyLink.Unopened(mayOpenLater = left.any { it !is UnlockResult.Broken }) }
            ?: PhoneKeyLink.Missing

    fun chain(wallet: SingleSigRecord): PhoneSingleSigChain = chains.getOrPut(wallet.descriptor) {
        val descriptor = wallet.descriptor
        PhoneSingleSigChain(
            wallet = wallet,
            saved = { all.find { it.descriptor == descriptor } },
            keyLink = { keyLink(wallet) },
            payments = payments,
            core = core,
            nowSeconds = nowSeconds,
            io = io,
            quoteSend = quoteSend,
            prepareAtRate = prepareAtRate,
            prepareAll = prepareAll,
            bumpAtRate = bumpAtRate,
            cancelAtRate = cancelAtRate,
        )
    }

    fun sendDraft(wallet: SingleSigRecord): SendDraft = payments.sendDraft(wallet.guardKey, wallet.addressType)

    suspend fun add(type: AddressType, key: HwAccountKey): SingleSigAdd = withContext(io) {
        val wallet = try {
            unnamedSingleSig(type, key, book.network, describe)
        } catch (e: Exception) {
            return@withContext SingleSigAdd.Unreadable(e.message ?: e.toString())
        }
        val phoneKey = (keyLink(wallet) as? PhoneKeyLink.Present)?.key?.session?.ownKey()
        if (notKept(listOfNotNull(phoneKey)) != null) return@withContext SingleSigAdd.KeyNotSaved
        var outcome: SingleSigAdd = SingleSigAdd.NotSaved
        val saved = book.editSaved { b ->
            val (next, added) = b.withSingleSig(wallet)
            outcome = added
            next
        }
        if (saved) outcome else SingleSigAdd.NotSaved
    }

    suspend fun remove(id: String, ownerCheck: suspend () -> Boolean): SingleSigRemoval {
        if (book.saving != BookSaving.Ready) return SingleSigRemoval.NotSaved
        val gone = all.find { it.id == id } ?: return SingleSigRemoval.Removed
        if (!ownerCheck()) return SingleSigRemoval.Refused
        if (!book.editSaved { b -> b.copy(singleSigs = b.singleSigs.filterNot { it.id == id }) }) return SingleSigRemoval.NotSaved
        // Its form stays ([PendingPayments.sendDraft]), because a payment of it may still be found.
        chains.remove(gone.descriptor)
        return SingleSigRemoval.Removed
    }

    suspend fun refreshBalances() {
        for (wallet in all) {
            val chain = chain(wallet)
            if (chain.boundWithin(BALANCE_FRESH_SECONDS)) continue
            chain.refresh()
            if (chain.scan == HotScan.CONTINUING) return
        }
    }

    private companion object {
        const val BALANCE_FRESH_SECONDS = 60L
    }
}

/**
 * The chain side of a phone key's one-key wallet: its balance and history by [wallet]'s descriptor, and its payments, signed with the words
 * of the key [keyLink] finds. Every call that reaches Rust or the network suspends and runs on [io], off the main thread. The pay-twice guard
 * is [OneKeyGuard]. [nowSeconds] is the phone clock in Unix seconds.
 */
class PhoneSingleSigChain internal constructor(
    wallet: SingleSigRecord,
    private val keyLink: () -> PhoneKeyLink,
    private val payments: PendingPayments,
    private val core: DescribedCore = DescribedCore(),
    private val nowSeconds: () -> Long = { Clock.System.now().epochSeconds },
    private val io: CoroutineDispatcher = Dispatchers.Default,
    private val quoteSend: (words: List<String>, passphrase: String, network: KeyNetwork, addressType: AddressType, destination: String, amountSats: ULong?, feeRateSatVb: ULong) -> QuotedSend = ::hotQuoteSend,
    private val prepareAtRate: (words: List<String>, passphrase: String, network: KeyNetwork, addressType: AddressType, destination: String, amountSats: ULong, feeRateSatVb: ULong) -> PreparedSend = ::hotPrepareSendAtRate,
    private val prepareAll: (words: List<String>, passphrase: String, network: KeyNetwork, addressType: AddressType, destination: String, feeRateSatVb: ULong) -> PreparedSend = ::hotPrepareSendAll,
    private val bumpAtRate: (words: List<String>, passphrase: String, network: KeyNetwork, addressType: AddressType, earlierHex: String, feeRateSatVb: ULong) -> PreparedSend = ::hotPrepareFeeBump,
    private val cancelAtRate: (words: List<String>, passphrase: String, network: KeyNetwork, addressType: AddressType, earlierHex: String, feeRateSatVb: ULong) -> PreparedSend = ::hotPrepareCancel,
    private val saved: () -> SingleSigRecord? = { null },
) : HomeSource, GuardExits {
    private val made = wallet

    /** The wallet as the book names it now ([saved], of the same descriptor), and as this was made with once it is removed. */
    val wallet: SingleSigRecord get() = saved() ?: made

    val network: KeyNetwork get() = wallet.network

    val link: PhoneKeyLink get() = keyLink()

    val keyPresent: Boolean get() = link is PhoneKeyLink.Present

    val keySession: OnboardingSession? get() = (link as? PhoneKeyLink.Present)?.key?.session

    /** The key's own session also knows an older guard still in its record. */
    private val keyGuards = object : KeyGuards {
        override fun of(fingerprint: String): Unsettled? = keySession?.unconfirmedSend() ?: payments.of(fingerprint)

        override fun settle(fingerprint: String, guard: Unsettled, notKnown: NotKnown?): Boolean =
            keySession?.clearUnconfirmedSend(guard, notKnown) ?: payments.settle(fingerprint, guard, notKnown)
    }
    private val guards = OneKeyGuard(payments, keyGuards, wallet.guardKey, wallet.fingerprint)

    override var mode: WalletMode by SteppedState(WalletMode.Demo)
        private set
    override var scan: HotScan by SteppedState(HotScan.COMPLETE)
        private set
    override var balanceSats: Long by SteppedState(0L)
        private set

    /** What a payment could spend now, from the same coin lists the core spends: the Send screen's figure. At most [balanceSats]. */
    override var spendableSats: Long by SteppedState(0L)
        private set
    override var receiveAddress: String by SteppedState("")
        private set
    override var history: List<HotTx> by SteppedState(emptyList())
        private set
    override var lastError: String? by SteppedState(null)
        private set
    override var lastFailure: String? by SteppedState(null)
        private set

    /**
     * The payment that may be out, or null. [post] writes its guard to the phone and sets it here before the post, and while it is set
     * [prepare] refuses, because the same payment could go out twice. It clears when the post returns or the node refuses, when a [repost] or
     * a fee bump is out, when a [refresh] finds it settled ([OneKeyGuard.foundIn]), which also takes the payment off its form
     * ([SendDraft.found]), and when the user clears it after checking the explorer.
     * Never by the clock. A chain that holds a cancel clears only by the user or by a block. Every clear names the guard it settles, so a
     * replacement's guard that took that one's place meanwhile stays.
     */
    override var unconfirmedSend: Unsettled? by SteppedState(null)
        private set
    override var lastSent: PostedPayment? by SteppedState(null)
        private set

    /**
     * The payment [prepare] signed and holds for the Review screen, or null. Nothing of it is out. The guard is written only in [post], after
     * the user confirmed, and [post] posts only once that write succeeded, so no guard names a payment the user did not confirm, and no payment
     * is posted without its guard on the phone first.
     */
    var heldSend: HeldSend? by SteppedState(null)
        private set

    /** Counts the drops of a held payment, so a [prepare] that returns after [dropHeldSend] ran holds nothing. */
    private var heldEpoch: Int by SteppedState(0)

    /** The replacement [prepareReplacement] signed and holds for the screen's card, or null. Nothing of it is written or out. */
    var heldReplacement: HeldReplacement? by SteppedState(null)
        private set

    /** Counts the drops of a held replacement, as [heldEpoch] does for a payment. */
    private var replacementEpoch: Int by SteppedState(0)

    override val balanceKnown: Boolean get() = figuresKnown(mode, scan)

    override val addressIsReal: Boolean get() = receiveAddress.isNotEmpty()

    /** Runs Home's refresh and a list's refresh one after the other, so an older one can never end last. */
    private val refreshLock = Mutex()
    private var lastBoundSeconds: Long? = null

    override fun boundWithin(seconds: Long): Boolean = lastBoundSeconds?.let { nowSeconds() - it in 0..seconds } == true

    override fun unconfirmedClearOffered(): Boolean = clearOffered(unconfirmedSend, nowSeconds())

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

    /** Takes [snap]'s figures and status in one snapshot of the state, so no frame shows a new partial sum with the old status as the balance. */
    private fun show(snap: HotWalletSnapshot) = inOneStep {
        scan = snap.scan
        receiveAddress = snap.receiveAddress
        balanceSats = snap.balanceSats.toLong()
        spendableSats = snap.spendableSats.toLong()
        mode = WalletMode.Live
        lastError = scanErrorThai(snap.scan)
    }

    suspend fun detail(txid: String): TxDetailLoad.Done = withContext(io) {
        detailLoad { core.detail(wallet.descriptor, network, txid) }
    }

    suspend fun feeTiers(): LiveFeeTiers = withContext(io) {
        try {
            LiveFeeTiers.of(core.feeTiers(network))
        } catch (_: Exception) {
            LiveFeeTiers.DEFAULT
        }
    }

    /** What [prepare] would sign for [request] now, read without signing, or the line [prepare] would refuse with. Never an estimate. */
    suspend fun quote(request: SendRequest): QuoteLoad.Done = withContext(io) {
        if (unconfirmedSend != null) return@withContext QuoteLoad.Failed(EARLIER_UNSETTLED)
        if (!balanceKnown) return@withContext QuoteLoad.Failed(BALANCE_UNKNOWN)
        val k = keySession ?: return@withContext QuoteLoad.Failed(link.cannotSend()?.line.orEmpty())
        try {
            val amountSats = request.amountSats.toULong().takeUnless { request.sendAll }
            val quoted = quoteSend(k.words, k.passphrase, network, wallet.addressType, request.destination, amountSats, request.rateSatVb.toULong())
            QuoteLoad.Quoted(SendQuote(request, quoted, core.toSelf(wallet.descriptor, network, request.destination)))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            QuoteLoad.Failed(sendErrorThai(e.message))
        }
    }

    /**
     * Signs the payment and holds it in [heldSend], with no guard written and nothing posted. With [sendAll] the core pays the balance less the
     * real fee, so [amountSats] is only the Send screen's estimate. False with no error when [dropHeldSend] ran while the core was signing.
     */
    suspend fun prepare(
        amountSats: Long,
        feeRateSatVb: Long,
        destination: String,
        sendAll: Boolean = false,
    ): Boolean = withContext(io) {
        lastError = null
        heldSend = null
        val epoch = heldEpoch
        if (unconfirmedSend != null) {
            lastError = EARLIER_UNSETTLED
            return@withContext false
        }
        if (!balanceKnown) {
            lastError = BALANCE_UNKNOWN
            return@withContext false
        }
        val k = keySession ?: run {
            lastError = link.cannotSend()?.line
            return@withContext false
        }
        val prepared = try {
            if (sendAll) {
                prepareAll(k.words, k.passphrase, network, wallet.addressType, destination, feeRateSatVb.toULong())
            } else {
                prepareAtRate(k.words, k.passphrase, network, wallet.addressType, destination, amountSats.toULong(), feeRateSatVb.toULong())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            lastError = sendErrorThai(e.message)
            return@withContext false
        }
        if (epoch != heldEpoch) return@withContext false
        heldSend = HeldSend(prepared, network, SendRequest(destination, amountSats, feeRateSatVb, sendAll))
        true
    }

    fun heldQuestion(shown: SendQuote): Pair<PreparedSend, FeeQuestion>? =
        heldSend?.prepared?.let { held -> feeQuestion(held, shown)?.let { held to it } }

    fun dropHeldSend() {
        heldEpoch++
        heldSend = null
    }

    /**
     * Posts the payment [prepare] holds, once the user confirmed it and only while [form] still asks for it: the guard goes to the phone first,
     * then the post ([postWithGuard]). Answers the payment once it is out, for its slip, and keeps it in [lastSent]. So it does when a [refresh]
     * found the payment on the chain while the post waited, whatever the post was answered then. Null with nothing posted while another guard is
     * set, which stays, and with no error once a [refresh] took the payment off [form].
     * Before all that the nodes are asked about each payment the user cleared here ([earlierStops]), and nothing is posted once one is out, which
     * empties [form], or while nobody can say. A caller cancelled meanwhile posts nothing.
     */
    suspend fun post(form: SendDraft): PostedPayment? = withContext(io) {
        lastError = null
        if (unconfirmedSend != null) {
            lastError = EARLIER_UNSETTLED
            return@withContext null
        }
        if (keySession == null) {
            heldSend = null
            lastError = link.cannotSend()?.line
            return@withContext null
        }
        val (prepared, net, request) = heldSend ?: return@withContext null
        heldSend = null
        val payment = PostedPayment(prepared.txid, request, prepared.amountSats.toLong(), prepared.feeSats.toLong())
        val unseen = guards.unseen(nowSeconds())
        val known = { earlier: UnconfirmedSend, txid: String -> payments.tell(wallet.guardKey, earlier, txid, payment, form) { guardLeft(formLost = true) } }
        val stop = core.earlierStops(net, payments, unseen, known)
        ensureActive()
        if (stop != null) {
            lastError = postedLine(stop)
            return@withContext null
        }
        // It keeps the signed bytes only when they are this txid's transaction. Without them the payment still goes, with no repost.
        val pending = UnconfirmedSend(prepared.txid, nowSeconds(), prepared.hex.takeIf { txidOf(it) == prepared.txid })
        val sent = payment.copy(sinceSeconds = pending.sinceSeconds)
        val post = PostedSend(sent, form, ::found)
        val posted = postWithGuard(
            pending,
            prepared.hex,
            net,
            postHex = { net, hex, txid -> payments.posting(wallet.guardKey, txid) { core.postHex(net, hex, txid) } },
            claim = { send -> guards.claim(send, post, unseen, known).also { if (it == Claim.Written) unconfirmedSend = send } },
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
        // Its own try: the payment is out once the post returns, and reading it as failed invites a retry that pays twice.
        try {
            show(core.snapshot(wallet.descriptor, network))
        } catch (_: Exception) {
        }
        // Not [lastSent], which a read that ended meanwhile can have moved to an older payment.
        sent
    }

    /**
     * Posts the guarded payment's own bytes again: the same transaction, so it can never pay twice. Every end but [Repost.Out] and [Repost.Found]
     * keeps the guard, a refusal included, because it can mean that the payment confirmed or that another transaction spent its coins. A chain that holds a
     * cancel keeps its guard on [Repost.Out] too, because the payment it cancels may still confirm, until a [refresh] finds one of the chain in a block.
     * [Repost.Stopped] posts nothing, because a payment that the user cleared before this one may be out ([repostStops]).
     */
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

    /**
     * Signs a [kind] replacement of the guarded payment, at [feeRateSatVb] or the lowest rate the network takes for it, and holds it in
     * [heldReplacement] with nothing written or posted. A chain that holds a cancel takes no fee bump, because that would pay the destination
     * the cancel took back.
     */
    suspend fun prepareReplacement(kind: Replacement, feeRateSatVb: Long): Boolean = withContext(io) {
        lastError = null
        heldReplacement = null
        val epoch = replacementEpoch
        val pending = unconfirmedSend as? UnconfirmedSend ?: return@withContext false
        val hex = pending.hex ?: return@withContext false
        if (kind == Replacement.FeeBump && pending.holdsCancel) return@withContext false
        if (stoppedByKey(pending)) return@withContext false
        if (!balanceKnown) {
            lastError = BALANCE_UNKNOWN
            return@withContext false
        }
        val k = keySession ?: run {
            lastError = link.cannotSend()?.line
            return@withContext false
        }
        val sign = when (kind) {
            Replacement.FeeBump -> bumpAtRate
            Replacement.Cancel -> cancelAtRate
        }
        val prepared = try {
            sign(k.words, k.passphrase, network, wallet.addressType, hex, feeRateSatVb.toULong())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            lastError = sendErrorThai(e.message)
            return@withContext false
        }
        if (epoch != replacementEpoch) return@withContext false
        heldReplacement = HeldReplacement(prepared, network, pending, kind, feeRateSatVb)
        true
    }

    fun dropHeldReplacement() {
        replacementEpoch++
        heldReplacement = null
    }

    /**
     * Posts the replacement [prepareReplacement] holds, once the user confirmed it. The file first swaps the guard it replaces for one that names
     * the whole chain and keeps a cancel mark ([PendingPayments.swap]), so whichever payment of the chain is out, the guard stays until a
     * history settles it. A fee bump that is out drops the guard and counts as the last payment ([lastSent]). A cancel that is out keeps it,
     * because until a block holds one transaction of the chain the payment it cancels may confirm. [Repost.Failed] posts nothing, and neither
     * does an end where a read found the payment before the swap. A fee bump first asks about the payments that the user cleared, as a [repost]
     * does. A cancel does not, because it pays this wallet alone and holding it back is what could let two payments out.
     */
    suspend fun postReplacement(): Repost = withContext(io) {
        val held = heldReplacement ?: return@withContext Repost.Failed
        heldReplacement = null
        if (keySession == null) {
            lastError = link.cannotSend()?.line
            return@withContext Repost.Failed
        }
        val earlier = held.replaces
        val prepared = held.prepared
        val beside = if (held.kind == Replacement.FeeBump) guards.unseenBeside(earlier) else emptyList()
        val stop = core.repostStops(held.network, payments, beside)
        // Once a read found the payment meanwhile, the swap below says so.
        if (stop != null && !payments.isFound(earlier)) return@withContext stop
        val next = UnconfirmedSend(prepared.txid, nowSeconds(), prepared.hex, earlier.replaces + earlier.txid, earlier.holdsCancel || held.kind == Replacement.Cancel)
        if (stoppedByKey(earlier)) return@withContext Repost.Failed
        var replacement: PostedPayment? = null
        val swap = payments.swap(guards.lineOf(earlier), earlier, next, beside) {
            val own = it.copy(txid = prepared.txid, sinceSeconds = next.sinceSeconds)
            when (held.kind) {
                Replacement.FeeBump -> own.copy(amountSats = prepared.amountSats.toLong(), feeSats = prepared.feeSats.toLong(), rateSatVb = null)
                Replacement.Cancel -> own.copy(cancelled = true)
            }.also { posted -> replacement = posted }
        }
        when (swap) {
            Swap.Written -> unconfirmedSend = next
            is Swap.Changed -> {
                unconfirmedSend = swap.now
                if (payments.isFound(next)) payments.answered(wallet.guardKey, next)
                return@withContext payments.ended(next, Repost.Failed)
            }
            is Swap.Stopped -> return@withContext clearedIsOut(swap.txid)
            Swap.NotSaved -> return@withContext Repost.Failed
        }
        val outcome = payments.repost(guards.lineOf(next), next) { hex -> postAgain(core.postHex, held.network, hex, next.txid) } ?: Repost.Failed
        if (payments.isFound(next)) {
            letGo(next)
            payments.answered(wallet.guardKey, next)
            return@withContext payments.ended(next, outcome)
        }
        if (outcome == Repost.Out && !next.holdsCancel) {
            letGo(next)
            payments.answered(wallet.guardKey, next)
            lastSent = replacement
        }
        outcome
    }

    override fun foundUntold(txid: String): String? = payments.untold[txid]

    override suspend fun clearUnconfirmedSend(guard: Unsettled, form: SendDraft): ClearAnswer =
        core.clearAsked(guard, guards.needsBlock(guard), network, payments, nowSeconds, io) { txid, notKnown -> letGo(guard, txid, notKnown, form) }

    /** Whether an older guard of the key ([OneKeyGuard.ofKey]) other than [pending] stops the replacement of [pending]. It then shows in [pending]'s place, so the user can settle it. */
    private fun stoppedByKey(pending: UnconfirmedSend): Boolean {
        val earlier = guards.ofKey() ?: return false
        if ((earlier as? UnconfirmedSend)?.txid == pending.txid) return false
        unconfirmedSend = earlier
        lastError = EARLIER_UNSETTLED
        return true
    }

    /**
     * Drops [guard] on the phone and here, takes the other guard the phone may still hold for this wallet, and takes the payment [txid] that a
     * [refresh] or the user's clear found out off its form, all in one step. [notKnown] and [form] are that clear's ([PendingPayments.letGo]).
     */
    private fun letGo(guard: Unsettled, txid: String? = null, notKnown: NotKnown? = null, form: SendDraft? = null): Boolean = guards.letGo(guard, txid, notKnown, form) { kept, formLost ->
        if (unconfirmedSend == guard) unconfirmedSend = kept
        guardLeft(formLost)
    }

    /**
     * A read of the chain or the user's clear found [payment] out, which this wallet or another of its key posted, and [formLost] says that its
     * form lost it in this step ([PostedSend.onFound]). So a page that sees it gone from the form sees it in [lastSent] too.
     */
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
        if (formLost) dropHeldSend()
        if (formLost || unconfirmedSend == null && (lastError == SEND_UNKNOWN || lastError == EARLIER_UNSETTLED)) lastError = scanErrorThai(scan)
    }
}

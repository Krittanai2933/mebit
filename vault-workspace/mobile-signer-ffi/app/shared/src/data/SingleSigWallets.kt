package com.mebit.app.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import com.mebit.app.Place
import com.mebit.app.data.SingleSigWallet.DamagedGuard
import com.mebit.app.data.SingleSigWallet.HeldReplacement
import com.mebit.app.data.SingleSigWallet.HeldSend
import com.mebit.app.data.SingleSigWallet.UnconfirmedSend
import com.mebit.app.data.SingleSigWallet.Unsettled
import com.mebit.app.data.SingleSigWallet.WalletMode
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
    private val guardKeys: () -> List<String>? = { emptyList() },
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
    private val drafts = mutableMapOf<String, SendDraft>()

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
            others = { guardKeys()?.minus(wallet.guardKey) },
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

    fun sendDraft(wallet: SingleSigRecord): SendDraft = drafts.getOrPut(wallet.descriptor) { SendDraft(wallet.addressType) }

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
        chains.remove(gone.descriptor)
        drafts.remove(gone.descriptor)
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

class PhoneSingleSigChain internal constructor(
    wallet: SingleSigRecord,
    private val keyLink: () -> PhoneKeyLink,
    private val payments: PendingPayments,
    private val others: () -> List<String>?,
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

    override var mode: WalletMode by mutableStateOf(WalletMode.Demo)
        private set
    override var scan: HotScan by mutableStateOf(HotScan.COMPLETE)
        private set
    override var balanceSats: Long by mutableStateOf(0L)
        private set
    override var spendableSats: Long by mutableStateOf(0L)
        private set
    override var receiveAddress: String by mutableStateOf(wallet.address)
        private set
    override var history: List<HotTx> by mutableStateOf(emptyList())
        private set
    override var lastError: String? by mutableStateOf(null)
        private set
    override var lastFailure: String? by mutableStateOf(null)
        private set
    override var unconfirmedSend: Unsettled? by mutableStateOf(null)
        private set
    override var lastTxid: String by mutableStateOf("")
        private set
    override var lastFeeSats: Long by mutableStateOf(0L)
        private set
    override var lastAmountSats: Long by mutableStateOf(0L)
        private set
    override var lastSentAtSeconds: Long by mutableStateOf(0L)
        private set

    var heldSend: HeldSend? by mutableStateOf(null)
        private set

    private var heldEpoch: Int by mutableStateOf(0)

    var heldReplacement: HeldReplacement? by mutableStateOf(null)
        private set

    private var replacementEpoch: Int by mutableStateOf(0)

    override val balanceKnown: Boolean get() = mode == WalletMode.Live && scan == HotScan.COMPLETE

    override val addressIsReal: Boolean get() = receiveAddress.isNotEmpty()

    private val refreshLock = Mutex()
    private var lastBoundSeconds: Long? = null

    override fun boundWithin(seconds: Long): Boolean = lastBoundSeconds?.let { nowSeconds() - it in 0..seconds } == true

    override fun unconfirmedClearOffered(): Boolean = clearOffered(unconfirmedSend, nowSeconds())

    suspend fun refresh(): Unit = refreshLock.withLock {
        withContext(io) {
            lastError = null
            lastFailure = null
            // The wallets of one key share its older guard, so another of them may have cleared it since.
            val held = unconfirmedSend
            val kept = guardOnPhone()
            if (unconfirmedSend == held && (held == null || kept == null)) unconfirmedSend = kept
            try {
                show(core.snapshot(wallet.descriptor, network))
                val judged = unconfirmedSend as? UnconfirmedSend
                val loaded = try {
                    core.history(wallet.descriptor, network)
                } catch (e: Exception) {
                    lastFailure = "history: ${e.message ?: e}"
                    null
                }
                history = loaded ?: emptyList()
                if (loaded != null && judged?.settledBy(loaded) == true) clearUnconfirmedSend(judged)
            } catch (e: Exception) {
                mode = WalletMode.Unavailable
                lastError = readErrorThai(e.message)
                lastFailure = "snapshot: ${e.message ?: e}"
                balanceSats = 0L
                spendableSats = 0L
                history = emptyList()
                receiveAddress = try {
                    core.lastReceive(wallet.descriptor, network)
                } catch (_: Exception) {
                    wallet.address
                }
            }
            lastBoundSeconds = nowSeconds()
        }
    }

    private fun show(snap: HotWalletSnapshot) = Snapshot.withMutableSnapshot {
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

    suspend fun quote(request: SendRequest): QuoteLoad.Done = withContext(io) {
        if (unconfirmedSend != null) return@withContext QuoteLoad.Failed(EARLIER_UNSETTLED)
        if (!balanceKnown) return@withContext QuoteLoad.Failed(BALANCE_UNKNOWN)
        val k = keySession ?: return@withContext QuoteLoad.Failed(link.cannotSend()?.line.orEmpty())
        try {
            val amountSats = request.amountSats.toULong().takeUnless { request.sendAll }
            val quoted = quoteSend(k.words, k.passphrase, network, wallet.addressType, request.destination, amountSats, request.rateSatVb.toULong())
            QuoteLoad.Quoted(SendQuote(request, quoted))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            QuoteLoad.Failed(sendErrorThai(e.message))
        }
    }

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
        heldSend = HeldSend(prepared, network)
        true
    }

    fun heldQuestion(shown: SendQuote): Pair<PreparedSend, FeeQuestion>? =
        heldSend?.prepared?.let { held -> feeQuestion(held, shown)?.let { held to it } }

    fun dropHeldSend() {
        heldEpoch++
        heldSend = null
    }

    suspend fun post(): Boolean = withContext(io) {
        lastError = null
        if (unconfirmedSend != null) {
            lastError = EARLIER_UNSETTLED
            return@withContext false
        }
        if (keySession == null) {
            heldSend = null
            lastError = link.cannotSend()?.line
            return@withContext false
        }
        val (prepared, net) = heldSend ?: return@withContext false
        heldSend = null
        val pending = UnconfirmedSend(prepared.txid, nowSeconds(), prepared.hex.takeIf { txidOf(it) == prepared.txid })
        val posted = postWithGuard(
            pending,
            prepared.hex,
            net,
            core.postHex,
            claim = { send -> claim(send).also { if (it == Claim.Written) unconfirmedSend = send } },
            clear = { clearUnconfirmedSend(it) },
        )
        when (posted) {
            is Posted.Taken -> unconfirmedSend = posted.earlier
            Posted.Damaged -> unconfirmedSend = DamagedGuard
            else -> Unit
        }
        lastError = postedLine(posted)
        if (posted != Posted.Out) return@withContext false
        lastTxid = prepared.txid
        lastFeeSats = prepared.feeSats.toLong()
        lastAmountSats = prepared.amountSats.toLong()
        lastSentAtSeconds = nowSeconds()
        try {
            show(core.snapshot(wallet.descriptor, network))
        } catch (_: Exception) {
        }
        true
    }

    override suspend fun repost(): Repost = withContext(io) {
        val pending = unconfirmedSend as? UnconfirmedSend ?: return@withContext Repost.Failed
        val outcome = payments.repost(lineOf(pending), pending) { hex -> postAgain(core.postHex, network, hex, pending.txid) } ?: Repost.Failed
        if (outcome == Repost.Out && !pending.holdsCancel) {
            settle(pending)
            letGo(pending)
        }
        outcome
    }

    suspend fun prepareFeeBump(feeRateSatVb: Long): Boolean = prepareReplacement(Replacement.FeeBump, feeRateSatVb)

    suspend fun prepareCancel(feeRateSatVb: Long): Boolean = prepareReplacement(Replacement.Cancel, feeRateSatVb)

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

    suspend fun postReplacement(): Repost = withContext(io) {
        val held = heldReplacement ?: return@withContext Repost.Failed
        heldReplacement = null
        if (keySession == null) {
            lastError = link.cannotSend()?.line
            return@withContext Repost.Failed
        }
        val earlier = held.replaces
        if ((unconfirmedSend as? UnconfirmedSend)?.txid != earlier.txid) return@withContext Repost.Failed
        val prepared = held.prepared
        val next = UnconfirmedSend(prepared.txid, nowSeconds(), prepared.hex, earlier.replaces + earlier.txid, earlier.holdsCancel || held.kind == Replacement.Cancel)
        if (stoppedByKey(earlier)) return@withContext Repost.Failed
        when (val swap = payments.swap(lineOf(earlier), earlier, next)) {
            Swap.Written -> unconfirmedSend = next
            is Swap.Changed -> {
                unconfirmedSend = swap.now
                return@withContext Repost.Failed
            }
            Swap.NotSaved -> return@withContext Repost.Failed
        }
        val outcome = payments.repost(lineOf(next), next) { hex -> postAgain(core.postHex, held.network, hex, next.txid) } ?: Repost.Failed
        if (outcome == Repost.Out && !next.holdsCancel) {
            clearUnconfirmedSend(next)
            lastTxid = prepared.txid
            lastFeeSats = prepared.feeSats.toLong()
            lastAmountSats = prepared.amountSats.toLong()
            lastSentAtSeconds = nowSeconds()
        }
        outcome
    }

    override fun clearUnconfirmedSend(guard: Unsettled): Boolean {
        if (!settle(guard)) return false
        letGo(guard)
        return true
    }

    /**
     * The guard that a build before [SingleSigRecord] kept for the key, under its master fingerprint in the guard file, or still in the
     * key's record. It does not say which of the key's wallets paid, so it stops all of them.
     */
    private fun keyGuard(): Unsettled? = keySession?.unconfirmedSend() ?: payments.of(wallet.fingerprint)

    private fun guardOnPhone(): Unsettled? = payments.of(wallet.guardKey) ?: keyGuard()

    /** Whether a [keyGuard] other than [pending] stops the replacement of [pending]. It then shows in [pending]'s place, so the user can settle it. */
    private fun stoppedByKey(pending: UnconfirmedSend): Boolean {
        val earlier = keyGuard() ?: return false
        if ((earlier as? UnconfirmedSend)?.txid == pending.txid) return false
        unconfirmedSend = earlier
        lastError = EARLIER_UNSETTLED
        return true
    }

    private fun claim(send: UnconfirmedSend): Claim = when (val earlier = keyGuard()) {
        null -> payments.claim(wallet.guardKey, send)
        is UnconfirmedSend -> Claim.Taken(earlier)
        DamagedGuard -> Claim.Damaged
    }

    /** The guard file's key for the line that holds [guard]: the fingerprint for an older one ([keyGuard]), else this wallet's own. */
    private fun lineOf(guard: UnconfirmedSend): String =
        if ((payments.of(wallet.fingerprint) as? UnconfirmedSend)?.txid == guard.txid) wallet.fingerprint else wallet.guardKey

    /** Drops [guard] from this wallet's line and from the key's, whichever holds it. A settle of a line that does not hold it changes nothing. */
    private fun settle(guard: Unsettled): Boolean = payments.settle(wallet.guardKey, guard, others()) && when (guard) {
        is UnconfirmedSend -> keySession?.clearUnconfirmedSend(guard) ?: payments.settle(wallet.fingerprint, guard)
        DamagedGuard -> payments.settle(wallet.fingerprint, guard, others())
    }

    /** Forgets [guard] here, then takes the other guard the phone may still hold for this wallet. */
    private fun letGo(guard: Unsettled) {
        if (unconfirmedSend == guard) unconfirmedSend = guardOnPhone().takeUnless { it == guard }
    }
}

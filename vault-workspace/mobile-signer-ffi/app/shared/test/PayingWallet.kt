package com.mebit.app.data

import com.mebit.ffi.signer.HotScan
import com.mebit.ffi.signer.HotSendResult
import com.mebit.ffi.signer.HotTx
import com.mebit.ffi.signer.HotWalletSnapshot
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.MobileSignerException
import com.mebit.ffi.signer.PreparedSend
import com.mebit.ffi.signer.QuotedSend
import com.mebit.ffi.signer.SoftwareAccountKey
import com.mebit.ffi.signer.SpendOutput
import com.mebit.ffi.signer.SpendReview
import com.mebit.ffi.signer.WalletBalance
import com.mebit.ffi.signer.WalletKey
import com.mebit.ffi.signer.WalletShape
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.update
import kotlinx.coroutines.runBlocking
import kotlin.coroutines.EmptyCoroutineContext

/** A transaction the fake core signs. The guard file keeps its bytes, because [hex] is [txid]'s own. */
internal class SignedTx(val txid: String, val hex: String)

internal val FIRST_TX = SignedTx(SIGNED_TXID, SIGNED_HEX)
internal val SECOND_TX = SignedTx(OTHER_SIGNED_TXID, OTHER_SIGNED_HEX)

/** What the core signs to cancel [FIRST_TX]. */
internal val CANCEL_TX = relocked(0x20).let { (txid, hex) -> SignedTx(txid, hex) }

internal const val FIRST_PAYEE = "tb1qthepayee"
internal const val OTHER_PAYEE = "tb1qsomeoneelse"

/** The one amount [PayingWallet.fills] types unless a test says another, and what a send all pays. */
internal const val PAID_SATS = 100_000L
internal const val ALL_SATS = 990_000L

internal val POST_OUT: (String) -> HotSendResult = { HotSendResult(it) }
internal val POST_UNKNOWN: (String) -> HotSendResult = { throw MobileSignerException.BroadcastUnknown("unknown") }
internal val POST_REFUSED: (String) -> HotSendResult = { throw MobileSignerException.InvalidPsbtJson("invalid PSBT json: esplora post: bad-txns-inputs-missingorspent") }

/** [tx] in a history, in a block with [confirmations], in the mempool with none. */
internal fun listing(tx: SignedTx, confirmations: UInt = 0u) = listOf(HotTx(tx.txid, -101_128L, confirmations, null))

/**
 * One wallet over a fake core, driven as its screens drive it: the user fills [form], the key [signs] what Review shows, and the post goes
 * out behind the pay-twice guard in [file]. A post lands in [posted] and is answered by [answer]. A read runs [onHistory] and then lists
 * [listed]. [payments] may be shared, as the wallets of one app share it.
 */
internal abstract class PayingWallet(private val name: String, val file: FakePlainFile, protected val payments: PendingPayments) {
    private val posts = atomic(emptyList<String>())
    val posted: List<String> get() = posts.value
    var answer = POST_OUT
    var listed: List<HotTx> = emptyList()
    var onHistory: () -> Unit = {}
    private var next = FIRST_TX

    /** Every draft this core answered, by its PSBT text. */
    private val drafts = mutableMapOf<String, Pair<SignedTx, SpendReview>>()

    abstract val form: SendDraft
    abstract val guard: Unsettled?
    abstract val line: String?

    /** Whether a signed payment waits, so one tap posts it. */
    abstract val ready: Boolean

    abstract suspend fun review(): Boolean
    abstract suspend fun sign(): Boolean
    abstract suspend fun post(): Boolean
    abstract suspend fun read()
    abstract suspend fun postAgain(): Repost
    abstract fun clearGuard(): Boolean

    /** What a way into Send leaves of the last one. */
    abstract fun opensSend()

    /** The slip's txid, amount and fee. */
    protected abstract fun slipOf(): Triple<String, Long, Long>

    /** The slip's txid, amount, fee, recipient and rate. */
    fun slip(): List<Any> = slipOf().toList() + listOf(form.shown.destination, form.shown.rateSatVb)

    fun fills(payee: String = FIRST_PAYEE, sats: Long = PAID_SATS) {
        form.destination = payee
        form.setAmountInSats(sats)
    }

    /** The core signs the next payment as [tx], on a screen too. */
    fun signsNext(tx: SignedTx) {
        next = tx
    }

    /** Whether the wallet reviewed and signed the payment the form holds now, which the core signs as [tx]. */
    fun signs(tx: SignedTx = FIRST_TX): Boolean = runBlocking {
        signsNext(tx)
        review() && sign()
    }

    fun posts(): Boolean = runBlocking { post() }

    fun reads() = runBlocking { read() }

    fun reposts(): Repost = runBlocking { postAgain() }

    /** What the form holds: nothing once a read took the payment off it. */
    fun typed(): List<Any> = listOf(form.destination, form.amountText, form.amountSats, form.sendAllMarked)

    /** A payment whose post got no answer. */
    fun paysUnknown(tx: SignedTx = FIRST_TX, payee: String = FIRST_PAYEE) = apply {
        fills(payee)
        check(signs(tx)) { "$name signed" }
        answer = POST_UNKNOWN
        check(!posts()) { "$name: the post is not out" }
        checkNotNull(guard) { "$name holds its guard" }
        answer = POST_OUT
    }

    override fun toString() = name

    protected fun prepared(tx: SignedTx, sats: Long, rate: ULong, vsize: ULong = 141uL) = PreparedSend(tx.txid, tx.hex, rate * vsize, sats.toULong())

    protected fun next(): SignedTx = next

    protected fun core(needed: UByte = 1u, vsize: ULong = 141uL, keys: List<WalletKey> = emptyList(), address: String = "tb1qreceive") = DescribedCore(
        describe = { _, _ -> WalletShape(needed, keys, address, vsize) },
        lastReceive = { _, _ -> address },
        snapshot = { _, n -> HotWalletSnapshot(address, 1_000_000uL, 1_000_000uL, n, HotScan.COMPLETE) },
        balance = { _, _ -> WalletBalance(1_000_000uL, HotScan.COMPLETE) },
        history = { _, _ ->
            onHistory()
            listed
        },
        detail = { _, _, _ -> null },
        feeTiers = { error("no network") },
        draft = { _, _, to, sats, rate ->
            val tx = next
            SpendReview("psbt ${tx.txid}", tx.txid, listOf(SpendOutput(to, sats ?: ALL_SATS.toULong())), 1_000uL, rate * vsize, emptyList(), needed).also { drafts[it.psbt] = tx to it }
        },
        signWithWords = { _, _, psbt, _, words, _ -> signedBy(psbt, words.single()) },
        finish = { _, _, psbt, _ ->
            val (tx, review) = drafts.getValue(psbt)
            PreparedSend(tx.txid, tx.hex, review.feeSats, review.payments.single().sats)
        },
        postHex = { _, _, txid ->
            posts.update { it + txid }
            answer(txid)
        },
    )

    /** The draft [psbt] with [fingerprint]'s signature on it too. */
    protected fun signedBy(psbt: String, fingerprint: String): SpendReview {
        val (tx, review) = drafts.getValue(psbt)
        val signed = review.signed_ + fingerprint
        return SpendReview("$psbt $fingerprint", tx.txid, review.payments, review.changeSats, review.feeSats, signed, review.needed).also { drafts[it.psbt] = tx to it }
    }
}

/** The wallet of the phone key [fingerprint], which a [PayingDeviceWallet] of the same words shares. */
internal class PayingPhoneWallet(file: FakePlainFile = FakePlainFile(), payments: PendingPayments = PendingPayments(file), fingerprint: String = TEST_CHECK) : PayingWallet("a phone wallet", file, payments) {
    override val form = SendDraft(141L)
    private val key = OnboardingSession(
        SavedWallet(FakeSecureStore()),
        restoreKey = { w, _, _, _ -> SoftwareAccountKey(w, fingerprint, "tpub-test", "m/48'/1'/0'/2'") },
        payments = payments,
    ).apply { restoreFromWords(PUBLIC_WORDS_24) }
    val chain = PhoneSingleSigChain(
        phoneWallet(fingerprint),
        keyLink = linkTo { key },
        payments = payments,
        core = core(),
        nowSeconds = { 1_000L },
        prepareAtRate = { _, _, _, _, _, sats, rate -> prepared(next(), sats.toLong(), rate) },
        prepareAll = { _, _, _, _, _, rate -> prepared(next(), ALL_SATS, rate) },
        quoteSend = { _, _, _, _, _, sats, rate -> QuotedSend(rate * 141uL, sats ?: ALL_SATS.toULong(), 0uL, 141uL) },
        cancelAtRate = { _, _, _, _, _, rate -> prepared(CANCEL_TX, PAID_SATS, rate) },
    )

    init {
        chain.refreshNow()
    }

    override val guard get() = chain.unconfirmedSend
    override val line get() = chain.lastError
    override val ready get() = chain.heldSend != null

    override suspend fun review() = form.destination.isNotEmpty() && form.amountSats > 0
    override suspend fun sign() = form.request.let { chain.prepare(it.amountSats, it.rateSatVb, it.destination, it.sendAll) }
    override suspend fun post() = chain.post(form)
    override suspend fun read() = chain.refresh()
    override suspend fun postAgain() = chain.repost()
    override fun clearGuard() = chain.clearUnconfirmedSend(checkNotNull(guard))
    override fun opensSend() {
        form.reset()
        chain.dropHeldSend()
    }

    override fun slipOf() = Triple(chain.lastTxid, chain.lastAmountSats, chain.lastFeeSats)
}

/** The path of a Jade and of a Safe 7 alike: [DescribedWallet] knows them apart only by the link. */
internal class PayingDeviceWallet(file: FakePlainFile = FakePlainFile(), payments: PendingPayments = PendingPayments(file)) : PayingWallet("a device wallet", file, payments) {
    override val form = SendDraft(141L)
    private val device = FakeDeviceLink(sign = { _, psbt, _ -> signedBy(psbt, PUBLIC_FINGERPRINT) })
    val chain = DescribedWallet(PUBLIC_JADE_WALLET, payments, HardwareLink(null, KeyNetwork.TEST) { device }, core(), { 1_000L })

    init {
        runBlocking { chain.refresh() }
    }

    override val guard get() = chain.unconfirmedSend
    override val line get() = chain.lastError
    override val ready get() = chain.payment is DevicePayment.Signed

    override suspend fun review() = form.destination.isNotEmpty() && form.amountSats > 0 &&
        form.request.let { chain.draft(it.destination, it.amountSats.takeUnless { _ -> it.sendAll }, it.rateSatVb) }

    override suspend fun sign() = chain.sign(JADE_FOUND, NO_CODES, NO_STEPS)
    override suspend fun post() = chain.post(form)
    override suspend fun read() = chain.refresh()
    override suspend fun postAgain() = chain.repost()
    override fun clearGuard() = chain.clearUnconfirmedSend(checkNotNull(guard))
    override fun opensSend() {
        form.reset()
        chain.dropPayment()
    }

    override fun slipOf() = Triple(chain.lastTxid, chain.lastAmountSats, chain.lastFeeSats)
}

/** A 2-of-3 wallet whose first two keys sign from their words. The Wallet detail's read is the one that finds its payments. */
internal class PayingVault(file: FakePlainFile = FakePlainFile(), payments: PendingPayments = PendingPayments(file)) : PayingWallet("a several-key wallet", file, payments) {
    private val keys = listOf("aaaa0000", "bbbb0000", "cccc0000")
    val vault = CreatedVault(
        "vault_1", "Wallet 1", 2, 3, CustodyPolicy.PersonalCustody, "tb1qvault1",
        "BSMS 1.0\nwsh(sortedmulti(2,${keys.joinToString(",") { "[$it/48'/1'/0'/2']tpub$it" }}))\n/0/*,/1/*\ntb1qvault1",
        keys.map { it.uppercase() },
    )
    private val core = core(2u, 201uL, keys.map { WalletKey(it, "m/48'/1'/0'/2'", "tpub$it") }, vault.address)
    val wallets = Wallets(FakeShelf(), vaultCore = core, nowSeconds = { 1_000L }, vaultPayments = payments)
    var send = newSend()
        private set

    private fun newSend() = VaultSend(vault, payments, KeyNetwork.TEST, nowSeconds = { 1_000L }, worker = EmptyCoroutineContext, core = core)

    override val form get() = send.draft
    override val guard get() = send.guard
    override val line get() = send.lastError
    override val ready get() = send.readyToBroadcast()

    override suspend fun review() = form.destination.isNotEmpty() && form.amountSats > 0 && send.prepare()
    override suspend fun sign() = (0..1).all { send.sign(KeySigner.Phone(it, listOf(keys[it]), "")) { true } }
    override suspend fun post() = send.broadcast()
    override suspend fun read() = wallets.readVaultDetail(vault, force = true)
    override suspend fun postAgain() = send.repostGuarded()
    override fun clearGuard() = send.clearGuard()

    /** Every way into 5.1 makes a new send, which reads the guard file as it opens. */
    override fun opensSend() {
        send = newSend().also { it.load() }
    }

    override fun slipOf() = (send.state as VaultSendState.Sent).payment.let { Triple(it.txid, it.amountSats.toLong(), it.feeSats.toLong()) }
}

/** A wallet of each kind that posts a payment its own way, each on its own phone. */
internal fun oneKeyPayers(): List<PayingWallet> = listOf(PayingPhoneWallet(), PayingDeviceWallet())
internal fun everyPayer(): List<PayingWallet> = oneKeyPayers() + PayingVault()

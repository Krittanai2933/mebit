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
import com.mebit.ffi.signer.TxSeen
import com.mebit.ffi.signer.WalletBalance
import com.mebit.ffi.signer.WalletKey
import com.mebit.ffi.signer.WalletKind
import com.mebit.ffi.signer.WalletShape
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.update
import kotlinx.coroutines.runBlocking
import kotlin.coroutines.EmptyCoroutineContext

/** A transaction the fake core signs. The guard file keeps its bytes, because [hex] is [txid]'s own. */
internal class SignedTx(val txid: String, val hex: String)

internal val FIRST_TX = SignedTx(SIGNED_TXID, SIGNED_HEX)
internal val SECOND_TX = SignedTx(OTHER_SIGNED_TXID, OTHER_SIGNED_HEX)

/** What the core signs to cancel the payment of a guard, and to pay it again for a higher fee. */
internal val CANCEL_TX = relocked(0x20).let { (txid, hex) -> SignedTx(txid, hex) }
internal val BUMP_TX = relocked(0x10).let { (txid, hex) -> SignedTx(txid, hex) }

internal const val FIRST_PAYEE = "tb1qthepayee"
internal const val OTHER_PAYEE = "tb1qsomeoneelse"

/** The one amount [PayingWallet.fills] types unless a test says another, and what a send all pays. */
internal const val PAID_SATS = 100_000L
internal const val ALL_SATS = 990_000L

internal val POST_OUT: (String) -> HotSendResult = { HotSendResult(it) }
internal val POST_UNKNOWN: (String) -> HotSendResult = { throw MobileSignerException.BroadcastUnknown("unknown") }
internal val POST_REFUSED: (String) -> HotSendResult = { throw MobileSignerException.InvalidPsbtJson("invalid PSBT json: esplora post: bad-txns-inputs-missingorspent") }

/** How far a read of the wallet is when its user clears the guard of a payment that the read then lists. */
internal enum class ReadIs { NotBegun, AtItsCoins, AtItsHistory }

/** [tx] in a history, in the mempool. */
internal fun listing(tx: SignedTx) = listOf(HotTx(tx.txid, -101_128L, 0u, null))

/** [tx] in a history, in a block with [confirmations]. Not [proven] is a block that no look showed on the best chain, so a test says which of the two it means. */
internal fun listing(tx: SignedTx, confirmations: UInt, proven: Boolean) = listOf(HotTx(tx.txid, -101_128L, confirmations, null, proven))

/**
 * One wallet over a fake core, driven as its screens drive it: the user fills [form], the key [signs] what Review shows, and the post goes
 * out behind the pay-twice guard in [file]. A post lands in [posted] and is answered by [answer]. A read runs [onHistory] and then lists
 * [listed]. [payments] may be shared, as the wallets of one app share it.
 */
internal abstract class PayingWallet(private val name: String, val file: FakePlainFile, val payments: PendingPayments, val network: KeyNetwork = KeyNetwork.TEST) {
    private val posts = atomic(emptyList<String>())
    val posted: List<String> get() = posts.value
    var answer = POST_OUT
    var listed: List<HotTx> = emptyList()

    private val questions = atomic(emptyList<String>())

    /** Every txid the nodes were asked about, in order. Those of one question come in any order. */
    val asked: List<String> get() = questions.value

    /** What the nodes say of a txid. One that throws could not be asked. Two questions can run it at the same time on threads of their own. */
    var knows: (txid: String) -> TxSeen = { TxSeen.NOT_KNOWN }

    /** What a read says of the wallet's own history. */
    var scan = HotScan.COMPLETE
    var onHistory: () -> Unit = {}

    /** The phone's clock, in seconds. */
    var clock = 1_000L

    /** Runs once, as the next read asks for the wallet's coins, before its history. */
    var onCoins: () -> Unit = {}

    /** Runs while the core builds the next payment, signed or not. */
    var onBuild: () -> Unit = {}

    /** Runs while the core signs with a phone key's words for a several-key wallet. */
    var onWords: () -> Unit = {}

    /** Runs once, the next time the wallet reads the clock, which a post does after its last look at its own state and before it claims its guard. */
    var onClock: () -> Unit = {}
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
    abstract fun clearGuard(): ClearAnswer

    /** What a way into Send leaves of the last one. */
    abstract fun opensSend()

    /** The last payment this wallet knows is out, or null. */
    abstract val sent: PostedPayment?

    /** What the last [post] answered for the slip to show, or null when it answered that nothing is out. */
    var handed: PostedPayment? = null
        protected set

    /** The slip's txid, amount, fee, recipient, rate and time. */
    fun slip(): List<Any?> = checkNotNull(sent) { "$name sent nothing" }.run { listOf(txid, amountSats, feeSats, request.destination, rateSatVb, sinceSeconds) }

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

    /**
     * Runs [then] once, when the nodes were asked and before the app reads its guard file again, which every step that lets a payment go does first.
     * The app holds the lock of that file then, so [then] may do only what needs no other thread: [readEnds], and not a whole read.
     */
    fun afterTheQuestion(then: () -> Unit) {
        val says = knows
        knows = { txid ->
            file.beforeRead = {
                file.beforeRead = {}
                knows = says
                then()
            }
            says(txid)
        }
    }

    /** The last step of a read that found [tx], a payment this run posted: what [read] does with it once the history loaded. */
    fun readEnds(tx: SignedTx) {
        val send = payments.awaited(guardKey).last { tx.txid in it.chain }
        check(payments.letGo(guardKey, send, tx.txid)) { "$name drops the guard" }
    }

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

    /** The payment the core builds now to [destination], which it refuses when there is none. */
    protected fun next(destination: String): SignedTx {
        require(destination.isNotEmpty()) { "no address" }
        onBuild()
        return next
    }

    private fun coinsAsked() {
        val run = onCoins
        onCoins = {}
        run()
    }

    protected fun now(): Long {
        val run = onClock
        onClock = {}
        run()
        return clock
    }

    protected fun core(needed: UByte = 1u, vsize: ULong = 141uL, keys: List<WalletKey> = emptyList(), address: String = "tb1qreceive") = DescribedCore(
        describe = { _, _ -> WalletShape(needed, keys, address, vsize) },
        lastReceive = { _, _ -> address },
        snapshot = { _, n ->
            coinsAsked()
            HotWalletSnapshot(address, 1_000_000uL, 1_000_000uL, n, scan)
        },
        balance = { _, _ ->
            coinsAsked()
            WalletBalance(1_000_000uL, HotScan.COMPLETE)
        },
        history = { _, _ ->
            onHistory()
            listed
        },
        detail = { _, _, _ -> null },
        feeTiers = { error("no network") },
        draft = { _, _, to, sats, rate ->
            val tx = next(to)
            SpendReview("psbt ${tx.txid}", tx.txid, listOf(SpendOutput(to, sats ?: ALL_SATS.toULong())), 1_000uL, rate * vsize, emptyList(), needed).also { drafts[it.psbt] = tx to it }
        },
        signWithWords = { _, _, psbt, _, words, _ ->
            onWords()
            signedBy(psbt, words.single())
        },
        finish = { _, _, psbt, _ ->
            val (tx, review) = drafts.getValue(psbt)
            PreparedSend(tx.txid, tx.hex, review.feeSats, review.payments.single().sats)
        },
        postHex = { _, _, txid ->
            posts.update { it + txid }
            answer(txid)
        },
        findTx = { on, txid ->
            check(on == network) { "$name of $network asked $on" }
            questions.update { it + txid }
            knows(txid)
        },
    )

    /** The draft [psbt] with [fingerprint]'s signature on it too. */
    protected fun signedBy(psbt: String, fingerprint: String): SpendReview {
        val (tx, review) = drafts.getValue(psbt)
        val signed = review.signed_ + fingerprint
        return SpendReview("$psbt $fingerprint", tx.txid, review.payments, review.changeSats, review.feeSats, signed, review.needed).also { drafts[it.psbt] = tx to it }
    }
}

/** The wallet of the phone key [fingerprint], which a [PayingDeviceWallet] of the same words shares. Two objects of one wallet over one [payments] share its [form], as in the app. */
internal class PayingPhoneWallet(
    file: FakePlainFile = FakePlainFile(),
    payments: PendingPayments = PendingPayments(file),
    fingerprint: String = TEST_CHECK,
    network: KeyNetwork = KeyNetwork.TEST,
    override val form: SendDraft = phoneWallet(fingerprint).let { payments.sendDraft(it.guardKey, it.addressType) },
) : PayingWallet("a phone wallet", file, payments, network) {
    private val key = OnboardingSession(
        SavedWallet(FakeSecureStore()),
        restoreKey = { w, _, _, _ -> SoftwareAccountKey(w, fingerprint, "tpub-test", "m/48'/1'/0'/2'") },
        payments = payments,
    ).apply { restoreFromWords(PUBLIC_WORDS_24) }

    /** What the core signs as the next cancel and as the next fee bump. */
    var cancel = CANCEL_TX
    var bump = BUMP_TX

    /** What the core signs as the next fee bump pays, less than [PAID_SATS] when its fee came out of the amount. */
    var bumpSats = PAID_SATS

    /** Runs while the core signs the next fee bump or cancel. */
    var onReplace: () -> Unit = {}

    /** Runs while the core quotes the payment for Review. */
    var onQuote: () -> Unit = {}
    val chain = PhoneSingleSigChain(
        phoneWallet(fingerprint, network),
        keyLink = linkTo { key },
        payments = payments,
        core = core(),
        nowSeconds = ::now,
        prepareAtRate = { _, _, _, _, to, sats, rate -> prepared(next(to), sats.toLong(), rate) },
        prepareAll = { _, _, _, _, to, rate -> prepared(next(to), ALL_SATS, rate) },
        quoteSend = { _, _, _, _, _, sats, rate ->
            onQuote()
            QuotedSend(rate * 141uL, sats ?: ALL_SATS.toULong(), 0uL, 141uL)
        },
        bumpAtRate = { _, _, _, _, _, rate ->
            onReplace()
            prepared(bump, bumpSats, rate)
        },
        cancelAtRate = { _, _, _, _, _, rate ->
            onReplace()
            prepared(cancel, PAID_SATS, rate)
        },
    )

    init {
        chain.refreshNow()
    }

    override val guard get() = chain.unconfirmedSend
    override val line get() = chain.lastError
    override val ready get() = chain.heldSend != null

    override suspend fun review() = form.destination.isNotEmpty() && form.amountSats > 0
    override suspend fun sign() = form.request.let { chain.prepare(it.amountSats, it.rateSatVb, it.destination, it.sendAll) }
    override suspend fun post(): Boolean {
        handed = chain.post(form)
        return handed != null
    }

    override suspend fun read() = chain.refresh()
    override suspend fun postAgain() = chain.repost()
    override fun clearGuard() = chain.clearNow(checkNotNull(guard), form)
    override fun opensSend() {
        form.reset()
        chain.dropHeldSend()
    }

    override val sent get() = chain.lastSent
}

/** The path of a Jade and of a Safe 7 alike: [DescribedWallet] knows them apart only by the link. [wallet] may be the one a [PayingPhoneWallet] was. */
internal class PayingDeviceWallet(
    file: FakePlainFile = FakePlainFile(),
    payments: PendingPayments = PendingPayments(file),
    wallet: HardwareWallet = PUBLIC_JADE_WALLET,
    override val form: SendDraft = payments.sendDraft(wallet.guardKey, wallet.addressType),
) : PayingWallet("a device wallet", file, payments, wallet.network) {

    /** What the device waits for while it shows the payment. */
    var onDevice: suspend () -> Unit = {}
    private val device = FakeDeviceLink(wallet.fingerprint, sign = { _, psbt, _ ->
        onDevice()
        signedBy(psbt, wallet.fingerprint)
    })
    val chain = DescribedWallet(wallet, payments, HardwareLink(null, network) { device }, core(), ::now)

    init {
        runBlocking { chain.refresh() }
    }

    override val guard get() = chain.unconfirmedSend
    override val line get() = chain.lastError
    override val ready get() = chain.payment is DevicePayment.Signed

    override suspend fun review() = form.destination.isNotEmpty() && form.amountSats > 0 &&
        form.request.let { chain.draft(it.destination, it.amountSats.takeUnless { _ -> it.sendAll }, it.rateSatVb) }

    override suspend fun sign() = chain.sign(JADE_FOUND, NO_CODES, NO_STEPS)
    override suspend fun post(): Boolean {
        handed = chain.post(form)
        return handed != null
    }

    override suspend fun read() = chain.refresh()
    override suspend fun postAgain() = chain.repost()
    override fun clearGuard() = chain.clearNow(checkNotNull(guard), form)
    override fun opensSend() {
        form.reset()
        chain.dropPayment()
    }

    override val sent get() = chain.lastSent
}

/**
 * A 2-of-3 wallet whose first two keys sign from their words ([words]), and whose first can sign on a device too ([device]). The Wallet detail's
 * read is the one that finds its payments.
 */
internal class PayingVault(
    file: FakePlainFile = FakePlainFile(),
    payments: PendingPayments = PendingPayments(file),
    network: KeyNetwork = KeyNetwork.TEST,
) : PayingWallet("a several-key wallet", file, payments, network) {
    private val keys = listOf("aaaa0000", "bbbb0000", "cccc0000")
    val vault = CreatedVault(
        "vault_1", "Wallet 1", 2, 3, CustodyPolicy.PersonalCustody, "tb1qvault1",
        "BSMS 1.0\nwsh(sortedmulti(2,${keys.joinToString(",") { "[$it/48'/1'/0'/2']tpub$it" }}))\n/0/*,/1/*\ntb1qvault1",
        keys.map { it.uppercase() },
    )
    private val core = core(2u, 201uL, keys.map { WalletKey(it, "m/48'/1'/0'/2'", "tpub$it") }, vault.address)
    val wallets = Wallets(FakeShelf(), vaultCore = core, nowSeconds = { clock }, vaultPayments = payments)

    /** What the device waits for while it shows the payment. */
    var onDevice: suspend () -> Unit = {}
    private val link = HardwareLink(null, network) {
        FakeDeviceLink(keys[0], sign = { _, psbt, _ ->
            onDevice()
            signedBy(psbt, keys[0])
        })
    }
    val device = KeySigner.Device(0, WalletKind.TREZOR_SAFE7)

    fun words(index: Int) = KeySigner.Phone(index, listOf(keys[index]), "")

    private fun newSend() = VaultSend(vault, payments, network, nowSeconds = ::now, worker = EmptyCoroutineContext, core = core, link = link)

    var send = newSend()
        private set

    override val form get() = send.draft
    override val guard get() = send.guard
    override val line get() = send.lastError
    override val ready get() = send.readyToBroadcast()

    override suspend fun review() = form.destination.isNotEmpty() && form.amountSats > 0 && send.prepare()
    override suspend fun sign() = (0..1).all { send.sign(words(it)) { true } }
    override suspend fun post(): Boolean = send.broadcast().also { handed = sent.takeIf { _ -> it } }
    override suspend fun read() = wallets.readVaultDetail(vault, force = true)
    override suspend fun postAgain() = send.repostGuarded()
    override fun clearGuard() = runBlocking { send.clearGuard() }

    /** Every way into 5.1 makes a new send, which reads the guard file as it opens. */
    override fun opensSend() {
        send = newSend().also { it.load() }
    }

    override val sent get() = (send.state as? VaultSendState.Sent)?.let { PostedPayment(it.payment.txid, it.payment.request, it.payment.amountSats.toLong(), it.payment.feeSats.toLong(), sinceSeconds = it.atSeconds) }
}

/** A wallet of each kind that posts a payment its own way, each on its own phone. */
internal fun oneKeyPayers(): List<PayingWallet> = listOf(PayingPhoneWallet(), PayingDeviceWallet())
internal fun everyPayer(): List<PayingWallet> = oneKeyPayers() + PayingVault()

/** A phone wallet and a Jade's wallet of the same key and type, so they share one guard, one Send form and what the phone remembers of cleared payments. */
internal fun twoOfOneKey(): List<PayingWallet> {
    val file = FakePlainFile()
    val payments = PendingPayments(file)
    val phone = phoneWallet()
    val two = listOf(PayingPhoneWallet(file, payments), PayingDeviceWallet(file, payments, PUBLIC_JADE_WALLET.copy(fingerprint = phone.fingerprint, xpub = phone.xpub)))
    check(two[0].guardKey == two[1].guardKey) { "two wallets, two guards" }
    return two
}

/** The key of this wallet's own line in the guard file. */
internal val PayingWallet.guardKey: String
    get() = when (this) {
        is PayingPhoneWallet -> chain.wallet.guardKey
        is PayingDeviceWallet -> chain.wallet.guardKey
        is PayingVault -> vaultGuardKey(vault)
        else -> error("no other kind")
    }

/** This wallet in the next run of the app, over the guard file as this run leaves it and with nothing in memory. */
internal fun PayingWallet.nextRun(): PayingWallet = FakePlainFile().let { left ->
    left.text = file.text
    when (this) {
        is PayingPhoneWallet -> PayingPhoneWallet(left)
        is PayingDeviceWallet -> PayingDeviceWallet(left, wallet = chain.wallet)
        else -> PayingVault(left)
    }
}

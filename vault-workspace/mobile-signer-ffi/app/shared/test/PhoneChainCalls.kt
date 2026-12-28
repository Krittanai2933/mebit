package com.mebit.app.data

import com.mebit.app.Place
import com.mebit.app.PlainFile
import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.HotScan
import com.mebit.ffi.signer.HotSendResult
import com.mebit.ffi.signer.HotWalletSnapshot
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.PreparedSend
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** A session holding [words] and [passphrase]. Each platform makes it its own way, because the host JVM test has no native library. */
internal expect fun sessionWithWords(words: List<String>, passphrase: String): OnboardingSession

/** The one-key wallet a test pays from, of the phone key [fingerprint]. Its chain is driven over fakes, so nothing reads its made-up xpub or address. */
internal fun phoneWallet(fingerprint: String = TEST_CHECK, network: KeyNetwork = KeyNetwork.TEST) =
    SingleSigRecord("sig_1", "กระเป๋าใช้จ่าย", AddressType.NATIVE_SEGWIT, fingerprint, "tpub-test", "tb1qreceivezero", network = network)

/** What [SingleSigWallets.keyLink] gives a wallet whose key [session] holds now, or whose key is gone when it is null. */
internal fun linkTo(session: () -> OnboardingSession?): () -> PhoneKeyLink =
    { session()?.let { PhoneKeyLink.Present(OpenWallet(Place.FIRST, it)) } ?: PhoneKeyLink.Missing }

// The calls a screen makes on a phone wallet, each run to its end before it returns, so a fake node can make one from inside another's post.

internal fun PhoneSingleSigChain.refreshNow() = runBlocking { refresh() }

internal fun PhoneSingleSigChain.prepareNow(amountSats: Long, feeRateSatVb: Long, destination: String, sendAll: Boolean = false): Boolean =
    runBlocking { prepare(amountSats, feeRateSatVb, destination, sendAll) }

/** The form of a payment of [amountSats] to [destination], as the user filled it on Send and as Review hands it to the post. Priced without the native library. */
internal fun formOf(destination: String, amountSats: Long, sendAll: Boolean = false) = SendDraft(141L).apply {
    this.destination = destination
    if (sendAll) setSendAll(amountSats) else setAmountInSats(amountSats)
}

/** Whether the payment is out. The one a slip then shows is what [PhoneSingleSigChain.post] answers, and here [PhoneSingleSigChain.lastSent] too. */
internal fun PhoneSingleSigChain.postNow(form: SendDraft): Boolean = runBlocking { post(form) } != null

/** Prepare, then post with no question between, as the Review screen does when the fee needs none ([feeQuestion]), from [form], a screen's own or one filled with just this payment. */
internal fun PhoneSingleSigChain.payNow(amountSats: Long, feeRateSatVb: Long, destination: String, sendAll: Boolean = false, form: SendDraft = formOf(destination, amountSats, sendAll)): Boolean =
    prepareNow(amountSats, feeRateSatVb, destination, sendAll) && postNow(form)

internal fun PhoneSingleSigChain.quoteNow(request: SendRequest): QuoteLoad.Done = runBlocking { quote(request) }

internal fun PhoneSingleSigChain.repostNow(): Repost = runBlocking { repost() }

internal fun PhoneSingleSigChain.prepareReplacementNow(kind: Replacement, feeRateSatVb: Long): Boolean = runBlocking { prepareReplacement(kind, feeRateSatVb) }

internal fun PhoneSingleSigChain.postReplacementNow(): Repost = runBlocking { postReplacement() }

internal fun PhoneSingleSigChain.detailNow(txid: String): TxDetailLoad.Done = runBlocking { detail(txid) }

/**
 * The payment that stops a new one of the wallet of [session]'s key on the phone of [guards], or null when the new one went out. The node takes
 * whatever reaches it, so only the wallet's own refusal can stop it.
 */
internal fun stopsANewPayment(session: OnboardingSession, guards: PlainFile): Unsettled? {
    val posts = mutableListOf<String>()
    val chain = PhoneSingleSigChain(
        phoneWallet(session.fingerprint),
        keyLink = linkTo { session },
        payments = PendingPayments(guards),
        core = DescribedCore(
            lastReceive = { _, _ -> "tb1qreceive" },
            snapshot = { _, network -> HotWalletSnapshot("tb1qreceive", 1_000_000uL, 1_000_000uL, network, HotScan.COMPLETE) },
            history = { _, _ -> emptyList() },
            detail = { _, _, _ -> null },
            postHex = { _, _, txid ->
                posts += txid
                HotSendResult(txid)
            },
            findTx = ASKS_NO_NODE,
        ),
        prepareAtRate = { _, _, _, _, _, amount, _ -> PreparedSend(OTHER_SIGNED_TXID, OTHER_SIGNED_HEX, 1_128uL, amount) },
    )
    chain.refreshNow()
    val paid = chain.payNow(50_000, 8, "tb1qthepayee")
    assertEquals(if (paid) listOf(OTHER_SIGNED_TXID) else emptyList(), posts, "the posts of a payment that ended $paid")
    return if (paid) null else assertNotNull(chain.unconfirmedSend, "a refused payment names what stops it")
}

/** Waits for a step of another call, and fails after ten seconds instead of hanging the run when that step never comes. */
internal suspend fun CompletableDeferred<Unit>.awaitSoon() = withTimeout(10_000) { await() }

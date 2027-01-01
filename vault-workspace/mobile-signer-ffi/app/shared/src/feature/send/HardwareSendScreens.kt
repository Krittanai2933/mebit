package com.mebit.app.feature.send

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.mebit.app.data.DescribedWallet
import com.mebit.app.data.DevicePayment
import com.mebit.app.data.PostedPayment
import com.mebit.app.data.QuoteCache
import com.mebit.app.data.SendDraft
import com.mebit.app.data.leavingSats
import com.mebit.app.data.rememberFiatQuote
import com.mebit.app.feature.vault.deviceWord
import com.mebit.app.ui.components.BottomActions
import com.mebit.app.ui.components.IssueBanner
import com.mebit.app.ui.components.PrimaryCta
import com.mebit.app.ui.components.SecondaryCta
import com.mebit.app.ui.components.rememberAnswerScroll
import com.mebit.app.ui.theme.MbBody
import com.mebit.ffi.signer.FoundWallet
import com.mebit.ffi.signer.SpendReview
import kotlinx.coroutines.launch

/** Pure. What a drafted payment pays, all its outputs to others: the amount Review, Sign and the device show. */
internal fun SpendReview.paidSats(): Long = payments.sumOf { it.sats.toLong() }

/**
 * Penpot 4.5.2 Review & Sign of a Jade or Safe 7 one-key wallet: Review 4.5 over the payment wallet_draft builds as Review opens, with
 * "เซ็นบน Jade" or "เซ็นบน Trezor" in place of Face ID. Nothing is signed here: the button opens Sign ([onSign]), which takes the draft
 * to the device. A draft that is refused, or a payment that may be out, says why where Review 4.5 says it, and the button stays off. So it
 * does once a read of the chain found the payment out ([SendDraft.found]): Review then shows what was signed and drafts nothing.
 */
@Composable
fun HardwareReviewScreen(
    wallet: DescribedWallet,
    draft: SendDraft,
    quotes: QuoteCache,
    onSign: () -> Unit,
    onBack: (() -> Unit)?,
    onOpenCatalog: () -> Unit,
) {
    val quote = rememberFiatQuote(quotes)
    var retries by remember { mutableIntStateOf(0) }
    var redrafting by remember { mutableStateOf(false) }
    val answers = rememberAnswerScroll()
    val answer = remember { BringIntoViewRequester() }
    var drafting by remember { mutableStateOf(true) }
    val found = draft.found
    val request = draft.shown
    LaunchedEffect(request, retries) {
        drafting = true
        if (draft.found == null) wallet.draft(request.destination, if (request.sendAll) null else request.amountSats, request.rateSatVb)
        drafting = false
        if (redrafting) {
            redrafting = false
            answers.show(answer)
        }
    }
    val payment = wallet.payment
    val review = payment?.review
    // The draft Review built goes with it, so a Sign it never reached cannot sign it later.
    val leave = onBack?.let { back ->
        {
            wallet.dropPayment()
            back()
        }
    }
    ReviewPage(
        tag = "screen_hw/review",
        onBack = leave,
        onOpenCatalog = onOpenCatalog,
        amountSats = found?.amountSats ?: review?.paidSats() ?: request.amountSats,
        sendAll = request.sendAll,
        // Send all before its draft: the Send screen's one-coin estimate, which the draft replaces with what leaves. Open item 76.
        estimate = request.sendAll && review == null && found == null,
        destination = request.destination,
        from = wallet.wallet.name,
        fee = found?.let { realFeeText(it.feeSats, quote) } ?: if (drafting) "กำลังคำนวณ…" else review?.let { realFeeText(it.feeSats.toLong(), quote) } ?: "—",
        leavingSats = payment?.let { leavingSats(it.review.paidSats(), it.review.feeSats.toLong(), it.toSelf) },
        balanceSats = wallet.balanceSats.takeIf { wallet.balanceKnown },
        quote = quote,
        bottom = {
            BottomActions(
                primaryLabel = "เซ็นบน ${deviceWord(wallet.wallet.kind)}",
                primaryTag = "cta_hw_review_sign",
                onPrimary = onSign,
                linkLabel = "ยกเลิก",
                linkTag = "cta_hw_review_cancel",
                onLink = leave,
                enabled = !drafting && wallet.payment is DevicePayment.Drafted && wallet.unconfirmedSend == null && found == null,
                linkColor = MbBody,
            )
        },
    ) {
        val notDrafted = if (!drafting && review == null) wallet.lastError else null
        reviewIssue(refused = false, failed = false, unconfirmedSend = wallet.unconfirmedSend != null, notQuoted = notDrafted, reposted = found != null)?.let {
            Spacer(modifier = Modifier.height(20.dp))
            Column(modifier = Modifier.bringIntoViewRequester(answer)) {
                IssueBanner(it.title, it.message, it.tag)
                if (it.retry) {
                    Spacer(modifier = Modifier.height(6.dp))
                    LinkRow("ลองอีกครั้ง", "cta_hw_review_redraft") {
                        redrafting = true
                        retries++
                    }
                }
            }
        }
        found?.let { PaymentFoundNote(it) }
    }
}

/**
 * Penpot 4.5.3 Sign on Jade and 4.5.4 Sign on Trezor, then 4.5.5 once the device signed, and 5.3.2.1's and 5.3.3.1's shapes when it did
 * not. It looks for the wallet's device ([nearest]) and has it sign Review's draft as soon as it opens, through
 * [DescribedWallet.sign], which refuses a device of another key before anything shows on it. A Safe 7 that asks for its code gets the field
 * of 2.3.4, or 2.3.6's when this phone kept a pairing it forgot ([pairingKept]). "ส่งธุรกรรม" posts the signed payment, and [onSent] then
 * shows the slip; until then nothing is out, and Back or "ยกเลิกการเซ็น" lets the payment go. A post that ends unknown keeps its guard, and
 * under its banner come the retry of the kept bytes behind [confirmRepost] and the clear, as under a phone wallet's on Review 4.5. The post let
 * the signed payment go, so once the user cleared its guard the page goes Back to Review by itself, which drafts the form again and signs
 * nothing. Once a read of the chain found that payment out ([SendDraft.found]), [onSent] shows its slip too ([SlipOnceFound]), and while the
 * page must wait for that, the details of what was signed and a line of where it went take their place. When this page posted nothing
 * [SignFound] does, because the device then shows the same payment a second time.
 */
@Composable
fun HardwareSignScreen(
    wallet: DescribedWallet,
    keyName: String,
    nearest: suspend () -> FoundWallet,
    pairingKept: Boolean,
    draft: SendDraft,
    confirmRepost: suspend () -> Boolean,
    onSent: (PostedPayment) -> Unit,
    onBack: (() -> Unit)?,
    onOpenCatalog: () -> Unit,
) {
    val hw = wallet.wallet
    val scope = rememberCoroutineScope()
    val repost = remember { RepostAttempt() }
    val answers = rememberAnswerScroll()
    val answer = remember { BringIntoViewRequester() }
    val run = remember {
        DeviceSignRun(scope, hw.kind, if (wallet.payment is DevicePayment.Signed) SignStage.Signed else SignStage.Connecting) { codes, steps ->
            wallet.sign(nearest(), codes, steps)
        }
    }
    var posting by remember { mutableStateOf(false) }
    var postFailed by remember { mutableStateOf(false) }
    // The post lets the payment go, so the page keeps what it showed for a payment found out later, and that it signed that one.
    var posted by remember { mutableStateOf<DevicePayment.Signed?>(null) }
    // Back waits while the payment or its kept bytes are posted, because leaving would hide one that still goes out.
    val leave = onBack?.let { back ->
        {
            if (!posting && !repost.running) {
                run.cancel()
                back()
            }
        }
    }
    draft.found?.takeIf { posted == null }?.let { return SignFound(it, "screen_hw/sign", leave, onOpenCatalog) }
    // Only a drafted payment goes to the device; the debug catalog opens this screen with none. The run ends with what it draws.
    LaunchedEffect(Unit) { if (wallet.payment is DevicePayment.Drafted) run.start() }
    DisposableEffect(Unit) { onDispose(run::cancel) }
    SlipOnceFound(wallet, draft, running = posting || repost.running, signedHere = { it == posted?.prepared?.txid }, open = onSent)
    DeviceSignPage(
        run = run,
        word = deviceWord(hw.kind),
        keyName = keyName,
        fingerprint = hw.fingerprint,
        eyebrow = "SIGN · ${hw.name}",
        signedSubtitle = "${deviceWord(hw.kind)} เซ็นแล้ว ตรวจรายการด้านล่างอีกครั้ง ส่งแล้วยกเลิกไม่ได้",
        review = wallet.payment?.review ?: posted?.review.takeIf { draft.found != null },
        changeTo = hw.name,
        pairingKept = pairingKept,
        tag = "screen_hw/sign",
        onBack = leave,
        onOpenCatalog = onOpenCatalog,
        bottom = {
            Spacer(modifier = Modifier.height(12.dp))
            when {
                run.stage == SignStage.Signed -> PrimaryCta(
                    if (posting) "กำลังส่ง…" else "ส่งธุรกรรม",
                    "cta_hw_send",
                    {
                        if (!posting) {
                            posting = true
                            postFailed = false
                            posted = wallet.payment as? DevicePayment.Signed
                            scope.launch {
                                val out = wallet.post(draft)
                                // The post of one that is out never ends here, so its slip opens once and not from [SlipOnceFound] too.
                                if (out != null) onSent(out) else {
                                    // As on Review 4.5, a post that left a guard has not failed, and the guard says that its outcome is unknown.
                                    postFailed = wallet.unconfirmedSend == null
                                    posting = false
                                    answers.show(repost.outAnswer, answer)
                                }
                            }
                        }
                    },
                    enabled = !posting && wallet.payment is DevicePayment.Signed && wallet.unconfirmedSend == null,
                )
                run.stage is SignStage.Failed -> {
                    PrimaryCta("ลองอีกครั้ง", "cta_hw_sign_retry", run::start, enabled = wallet.payment is DevicePayment.Drafted)
                    Spacer(modifier = Modifier.height(16.dp))
                    SecondaryCta("ยกเลิกการเซ็น", "cta_hw_sign_cancel", { leave?.invoke() })
                }
                else -> SecondaryCta("ยกเลิกการเซ็น", "cta_hw_sign_cancel", { leave?.invoke() })
            }
            Spacer(modifier = Modifier.height(SIGN_BOTTOM_GAP))
        },
    ) {
        if (posted != null && !posting) {
            reviewIssue(refused = false, failed = postFailed, unconfirmedSend = wallet.unconfirmedSend != null, failure = wallet.lastError, reposted = repost.running || repost.wentOut || draft.found != null)?.let {
                Spacer(modifier = Modifier.height(12.dp))
                Column(modifier = Modifier.bringIntoViewRequester(answer)) { IssueBanner(it.title, it.message, it.tag) }
            }
        }
        if (!posting) {
            UnconfirmedClearControl(wallet, draft, repost, scope, confirmRepost, onCleared = {
                // A payment still held is sent from here, another guard has its ways out here, and a form that lost its payment has a line or a slip.
                if (wallet.payment == null && wallet.unconfirmedSend == null && draft.destination.isNotEmpty()) leave?.invoke()
            })
        }
        RepostedNote(repost, wallet, draft)
    }
}

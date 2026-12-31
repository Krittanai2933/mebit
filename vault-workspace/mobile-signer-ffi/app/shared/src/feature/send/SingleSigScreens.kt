package com.mebit.app.feature.send

import com.mebit.app.ui.components.ShrinkText
import com.mebit.app.data.amountNumber
import com.mebit.app.data.amountText
import com.mebit.app.data.LocalBtcUnit
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.mebit.app.data.FiatQuote
import com.mebit.app.data.GUARD_NOT_SAVED
import com.mebit.app.feature.onboarding.LockWords
import com.mebit.app.getPlatform
import com.mebit.app.data.NodeSetting
import com.mebit.app.data.PhoneSingleSigChain
import com.mebit.app.data.PostedPayment
import com.mebit.app.data.QuoteCache
import com.mebit.app.data.QuoteLoad
import com.mebit.app.data.Replacement
import com.mebit.app.data.SendDraft
import com.mebit.app.data.FeeQuestion
import com.mebit.app.data.leavingSats
import com.mebit.app.data.rememberFiatQuote
import com.mebit.app.ui.theme.amountFontFamily
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.PreparedSend
import com.mebit.app.ui.components.MebitScreen
import com.mebit.app.ui.components.PrimaryCta
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp
import com.mebit.app.data.EARLIER_NOT_ASKED
import com.mebit.app.data.EARLIER_WAITS
import com.mebit.app.ui.components.BottomActions
import com.mebit.app.ui.components.IssueBanner
import com.mebit.app.ui.components.rememberAnswerScroll
import com.mebit.app.ui.theme.MbBody
import com.mebit.app.ui.theme.MbBorder
import com.mebit.app.ui.theme.MbNavy
import com.mebit.app.ui.theme.MbNavyInk
import com.mebit.app.ui.theme.MbWhite

/**
 * Penpot 4.5 Review & Sign of a phone wallet: signs and posts what it quoted, and hands [onSigned] the payment once it is out, for its slip. After
 * a post of unknown outcome come the ways out of its guard ([UnconfirmedClearControl]), and the slip opens too once that payment is found
 * ([SlipOnceFound]). A retry, a fee bump or a cancel that a node took keeps the page, with a line of where it went.
 */
@Composable
fun S5ReviewSignScreen(
    wallet: PhoneSingleSigChain,
    draft: SendDraft,
    quotes: QuoteCache,
    confirm: suspend () -> Boolean,
    confirmRepost: suspend () -> Boolean,
    confirmReplacement: suspend (Replacement) -> Boolean,
    onSigned: (PostedPayment) -> Unit,
    onBack: (() -> Unit)?,
    onOpenCatalog: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val quote = rememberFiatQuote(quotes)
    var refused by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var notSigned by remember { mutableStateOf(false) }
    val attempt = remember { SignAttempt() }
    val repost = remember { RepostAttempt() }
    val answers = rememberAnswerScroll()
    // Where the page answers a tap on this payment: the question about its fee, or the banner.
    val answer = remember { BringIntoViewRequester() }
    // The payment signed here, once a read of the chain found it: no longer in the draft, so Review shows what was signed.
    val found = draft.found
    // A repost or a replacement that runs, or put a transaction out, settles this draft, and so does a read that found it out. Signing it
    // again could pay twice, and its first failure no longer stands. Running counts too, because the guard leaves a moment before the
    // screen learns that the post is out.
    val reposted = repost.running || repost.wentOut || found != null
    // Back and cancel wait while a payment is in flight, because leaving would hide one that still goes out. The back chip stays so the header does not shift.
    val leave = onBack?.let { back -> { if (!attempt.running && !repost.running) back() } }
    // A payment held for the fee question, or a replacement held for its card, is signed and nothing more, so leaving the screen lets it
    // go and none waits here stale. The draft of a payment a post here put out went already, when the post learned it was out.
    DisposableEffect(wallet) {
        onDispose {
            wallet.dropHeldSend()
            wallet.dropHeldReplacement()
        }
    }
    var retries by remember { mutableIntStateOf(0) }
    var requoting by remember { mutableStateOf(false) }
    val request = repost.sent ?: draft.shown
    var load by remember(request) { mutableStateOf<QuoteLoad>(QuoteLoad.Loading) }
    LaunchedEffect(request, retries) {
        load = QuoteLoad.Loading
        load = withContext(Dispatchers.IO) { wallet.quote(request) }
        if (requoting) {
            requoting = false
            answers.show(answer)
        }
    }
    // Review signs only what it quoted, so no quote, no Sign.
    val shown = (load as? QuoteLoad.Quoted)?.quote
    val question = shown?.let { wallet.heldQuestion(it) }
    val signed = repost.figures(wallet.unconfirmedSend)
    // An earlier payment's own figures are not known, so the page keeps those of the payment that did not go because of it.
    val paid = found?.takeUnless { it.earlier }
    val amountSats = paid?.amountSats ?: signed?.amountSats?.toLong() ?: shown?.amountSats ?: request.amountSats
    val feeSats = paid?.feeSats ?: signed?.feeSats?.toLong() ?: shown?.feeSats ?: found?.feeSats

    // Answers the payment once it is out. The attempt of one that is out never ends, so its slip opens here and not from [SlipOnceFound] too.
    fun attemptTo(step: suspend () -> PostedPayment?) {
        if (!attempt.begin()) return
        scope.launch {
            failed = false
            notSigned = false
            val out = step()
            out?.let(onSigned)
            attempt.end(paid = out != null)
            if (out == null) answers.show(repost.outAnswer, answer)
        }
    }

    // A post that left a guard has not failed. Its outcome is unknown, which the guard says while it stands, and once the user clears it no line of that post is left.
    suspend fun post(): PostedPayment? = wallet.post(draft).also { failed = it == null && wallet.unconfirmedSend == null }
    SlipOnceFound(wallet, draft, running = attempt.running || repost.running, signedHere = repost::signed, open = onSigned)
    ReviewPage(
        tag = "screen_send/s5",
        onBack = leave,
        onOpenCatalog = onOpenCatalog,
        amountSats = amountSats,
        sendAll = request.sendAll,
        estimate = request.sendAll && shown == null && signed == null && found == null,
        destination = request.destination,
        from = wallet.wallet.name,
        fee = feeSats?.let { realFeeText(it, quote) } ?: if (load == QuoteLoad.Loading) "กำลังคำนวณ…" else "—",
        leavingSats = shown?.let { leavingSats(amountSats, feeSats ?: it.feeSats, it.toSelf) },
        // The balance the read that found the payment gave may already be without it, so what is left after it is not known.
        balanceSats = wallet.balanceSats.takeIf { wallet.balanceKnown && found == null },
        quote = quote,
        bottom = {
            BottomActions(
                primaryLabel = if (attempt.running && found == null) "กำลังส่ง…" else LockWords(getPlatform().biometricName).signCta,
                primaryTag = "cta_s5_sign",
                onPrimary = {
                    shown?.let { quoted ->
                        attemptTo {
                            refused = !confirm()
                            // A read can find the payment while the owner is asked, and what was quoted for it then is never signed.
                            if (refused || !draft.holds(quoted.request)) return@attemptTo null
                            val r = quoted.request
                            notSigned = !wallet.prepare(r.amountSats, r.rateSatVb, r.destination, sendAll = r.sendAll)
                            if (notSigned) return@attemptTo null
                            wallet.heldSend?.let { repost.keep(it.prepared) }
                            if (wallet.heldQuestion(quoted) != null) return@attemptTo null
                            post()
                        }
                    }
                },
                linkLabel = "ยกเลิก",
                linkTag = "cta_s5_cancel",
                onLink = leave,
                enabled = wallet.keyPresent && shown != null && !attempt.running && wallet.balanceKnown && wallet.unconfirmedSend == null && wallet.heldSend == null && !reposted,
                linkColor = MbBody,
            )
        },
    ) {
        question?.let { (held, why) ->
            HighFeeConfirm(
                held,
                why,
                quote = quote,
                onConfirm = { attemptTo { post() } },
                onCancel = {
                    wallet.dropHeldSend()
                    retries++
                },
                modifier = Modifier.bringIntoViewRequester(answer),
            )
        }
        reviewIssue(refused, failed, wallet.unconfirmedSend != null, wallet.lastError, notSigned, (load as? QuoteLoad.Failed)?.line, reposted)?.let {
            Spacer(modifier = Modifier.height(20.dp))
            Column(modifier = Modifier.bringIntoViewRequester(answer)) {
                IssueBanner(it.title, it.message, it.tag)
                if (it.retry) {
                    Spacer(modifier = Modifier.height(6.dp))
                    LinkRow("ลองอีกครั้ง", "cta_s5_requote") {
                        requoting = true
                        retries++
                    }
                }
            }
        }
        // The guard of this screen's own post has no answer yet, and only a guard of unknown outcome takes a retry, a replacement or a clear.
        if (!attempt.running) UnconfirmedClearControl(wallet, draft, quote, repost, scope, confirmRepost, confirmReplacement)
        RepostedNote(repost, wallet, draft)
        if (shown != null && !reposted && shown.totalSats > wallet.spendableSats) {
            Spacer(modifier = Modifier.height(12.dp))
            Text("ยอดไม่พอ", color = MaterialTheme.colorScheme.error)
        }
    }
}

/**
 * Penpot 4.5's page, which S5 and a several-key wallet's review draw alike: the header, the navy card of what leaves and where to, and the
 * rows จาก, ค่าธรรมเนียม, หักจากกระเป๋ารวม ([leavingSats]) and คงเหลือ ([keptText] of [balanceSats]), a dash while unknown, over [bottom],
 * with [content] under the rows. The tags are S5's on both screens, which their screen tags tell apart.
 */
@Composable
internal fun ReviewPage(
    tag: String,
    onBack: (() -> Unit)?,
    onOpenCatalog: () -> Unit,
    amountSats: Long,
    sendAll: Boolean,
    estimate: Boolean,
    destination: String,
    from: String,
    fee: String,
    leavingSats: Long?,
    balanceSats: Long?,
    quote: FiatQuote?,
    bottom: @Composable ColumnScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    MebitScreen(
        eyebrow = "SEND · ตรวจสอบ",
        title = "ตรวจก่อนส่ง",
        onBack = onBack,
        onOpenCatalog = onOpenCatalog,
        subtitle = "ส่งแล้วยกเลิกไม่ได้ เทียบที่อยู่กับคนรับอีกครั้ง",
        tag = tag,
        bottom = bottom,
    ) {
        Spacer(modifier = Modifier.height(27.dp))
        SendSummary(amountSats, sendAll, estimate, destination, quote)
        Spacer(modifier = Modifier.height(14.dp))
        val rows = RoundedCornerShape(20.dp)
        Column(
            modifier = Modifier.fillMaxWidth().height(196.dp).clip(rows).background(MbWhite).border(1.dp, MbBorder, rows).padding(start = 16.dp, end = 16.dp, top = 6.dp),
        ) {
            ReviewRow("จาก", from, isName = true)
            ReviewDivider()
            ReviewRow("ค่าธรรมเนียม", fee)
            ReviewDivider()
            ReviewRow("หักจากกระเป๋ารวม", leavingSats?.let { amountText(it, LocalBtcUnit.current) } ?: "—", bold = true)
            ReviewDivider()
            ReviewRow("คงเหลือ", keptText(balanceSats, leavingSats, LocalBtcUnit.current))
        }
        content()
    }
}

/** [retry] offers ลองอีกครั้ง under the banner. */
internal data class ReviewIssue(val title: String, val message: String, val tag: String, val retry: Boolean = false) {
    companion object {
        val SignRefused = ReviewIssue("ส่งไม่สำเร็จ", "ยืนยันตัวตนไม่สำเร็จ ลองอีกครั้ง · ยังไม่มีอะไรถูกเซ็นหรือส่ง", "sign_refused")
        val BroadcastFailed = ReviewIssue("ส่งไม่สำเร็จ", "ลองอีกครั้ง · ตรวจยอดคงเหลือก่อนส่งซ้ำ", "error")
        // The phone could not keep the payment's guard, so nothing was posted and a later try is safe.
        val GuardNotSaved = ReviewIssue("ยังไม่ได้ส่ง", GUARD_NOT_SAVED, "guard_not_saved")
        // Not "failed", because the payment may be out.
        val BroadcastUnknown = ReviewIssue("ยังไม่ทราบผลการส่ง", "ไม่ทราบว่าการส่งล่าสุดออกไปแล้วหรือยัง อย่าส่งซ้ำ · เปิดหน้าแรกเพื่อตรวจยอดคงเหลือและรายการ", "send_unknown")

        /** Nothing was posted, because an earlier payment that the user cleared may be out. [line] says what is missing ([EARLIER_WAITS], [EARLIER_NOT_ASKED]). */
        fun earlierPayment(line: String) = ReviewIssue("ยังไม่ได้ส่ง", line, "earlier_payment")

        /** A sign the core or the wallet refused, nothing signed or posted, with the wallet's [line] for why, a limit of the network included. */
        fun notSigned(line: String) = ReviewIssue("ยังไม่ได้ส่ง", line, "not_signed")

        /** Review could not quote the payment, so it shows no fee and Sign stays off. [line] says why. Draft copy awaiting design review. */
        fun notQuoted(line: String) = ReviewIssue("ยังคำนวณค่าธรรมเนียมไม่ได้", line, "not_quoted", retry = true)
    }
}

/**
 * One attempt at a time on Review, to sign and post, or on a several-key wallet's review to post. It runs through the owner's question too. A
 * tap while one runs, or after one paid, starts nothing, so a double tap asks once and cannot pay twice. A refusal or a failed broadcast frees
 * the button for another try.
 */
internal class SignAttempt {
    var running by mutableStateOf(false)
        private set

    /** True when the caller may start an attempt now. */
    fun begin(): Boolean {
        if (running) return false
        running = true
        return true
    }

    /** [paid] keeps the button locked: the screen is left a moment later and a queued tap must not pay again. */
    fun end(paid: Boolean) {
        running = paid
    }
}

/**
 * The question the Review screen asks about the signed payment, worded by [question]: the real fee, what leaves and the total, a
 * confirm that posts and a cancel that lets the payment go, nothing posted and no guard written until the confirm. The shape of the
 * clear control in UnconfirmedClear.kt. There is no board; the copy is a default awaiting design review (docs/04-open-items.md items 77 and 85).
 */
@Composable
private fun HighFeeConfirm(held: PreparedSend, question: FeeQuestion, quote: FiatQuote?, onConfirm: () -> Unit, onCancel: () -> Unit, modifier: Modifier) {
    val feeSats = held.feeSats.toLong()
    val amountSats = held.amountSats.toLong()
    Spacer(modifier = Modifier.height(12.dp))
    val shape = RoundedCornerShape(16.dp)
    Column(modifier = modifier.fillMaxWidth().clip(shape).background(MbWhite).border(1.dp, MbBorder, shape).padding(16.dp).testTag("high_fee")) {
        Text(question.title, color = MbNavyInk, fontSize = 13.5.sp, fontWeight = FontWeight.Bold, lineHeight = 18.sp)
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            question.message,
            color = MbNavyInk,
            fontSize = 14.sp,
            lineHeight = 20.sp,
        )
        Spacer(modifier = Modifier.height(6.dp))
        ReviewRow("ค่าธรรมเนียมจริง", realFeeText(feeSats, quote), tag = "high_fee_fee")
        ReviewDivider()
        ReviewRow(question.amountLabel, amountText(amountSats, LocalBtcUnit.current), tag = "high_fee_amount")
        ReviewDivider()
        ReviewRow("หักจากกระเป๋ารวม", amountText(amountSats + feeSats, LocalBtcUnit.current), bold = true, tag = "high_fee_total")
        Spacer(modifier = Modifier.height(12.dp))
        PrimaryCta("ส่งด้วยค่าธรรมเนียมนี้", "high_fee_confirm", onConfirm, height = 44.dp)
        Spacer(modifier = Modifier.height(4.dp))
        LinkRow("ยกเลิก", "high_fee_cancel", color = MbBody, onClick = onCancel)
    }
}

/**
 * A payment that may be out ([unconfirmedSend]) wins over everything, because sending again could pay twice. A refusal wins over a
 * failed broadcast, because nothing was signed. [failure] is the wallet's line for the failed attempt, so a guard the phone could not
 * keep ([GUARD_NOT_SAVED]) names its own reason, and so do an earlier payment that may be out ([ReviewIssue.earlierPayment]) and a sign that
 * [notSigned] refused. That one has no line when the user left while it ran, and then there is nothing to say. A quote that failed ([notQuoted], its line) comes last, because nothing was signed.
 * Once a repost, a replacement or a read that found it settled the payment ([reposted]), only a guard that is still set has anything to say.
 */
internal fun reviewIssue(refused: Boolean, failed: Boolean, unconfirmedSend: Boolean = false, failure: String? = null, notSigned: Boolean = false, notQuoted: String? = null, reposted: Boolean = false): ReviewIssue? = when {
    unconfirmedSend -> ReviewIssue.BroadcastUnknown
    reposted -> null
    refused -> ReviewIssue.SignRefused
    notSigned && failure != null -> ReviewIssue.notSigned(failure)
    failed && failure == GUARD_NOT_SAVED -> ReviewIssue.GuardNotSaved
    failed && (failure == EARLIER_WAITS || failure == EARLIER_NOT_ASKED) -> ReviewIssue.earlierPayment(failure)
    failed -> ReviewIssue.BroadcastFailed
    notQuoted != null -> ReviewIssue.notQuoted(notQuoted)
    else -> null
}

/** Penpot 4.5: what leaves, in the first 4 decimals, its baht when there is a price, and where to. [estimate] marks a send all not yet quoted. */
@Composable
private fun SendSummary(amountSats: Long, sendAll: Boolean, estimate: Boolean, destination: String, quote: FiatQuote?) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(168.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(MbNavy)
            .padding(horizontal = 22.dp)
            .testTag("send_summary"),
    ) {
        Spacer(modifier = Modifier.height(20.dp))
        val label = when {
            estimate -> "ส่งทั้งหมด · จำนวนโดยประมาณ"
            sendAll -> "ส่งทั้งหมด"
            else -> "ส่ง"
        }
        Text(label, color = MbWhite.copy(alpha = 0.7f), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, lineHeight = 16.sp)
        val unit = LocalBtcUnit.current
        Row(verticalAlignment = Alignment.Bottom) {
            ShrinkText((if (estimate) "≈ " else "") + amountNumber(amountSats, unit), color = MbWhite, fontSize = 38.sp, fontWeight = FontWeight.Bold, fontFamily = amountFontFamily(), lineHeight = 50.sp, modifier = Modifier.weight(1f, fill = false).testTag("send_amount"))
            Spacer(modifier = Modifier.width(8.dp))
            Text(unit.label, color = MbWhite.copy(alpha = 0.8f), fontSize = 15.sp, fontWeight = FontWeight.Bold, lineHeight = 20.sp, modifier = Modifier.padding(bottom = 5.dp))
        }
        // The room stays when there is no price, so the card keeps its height.
        Box(modifier = Modifier.fillMaxWidth().height(34.dp)) {
            fiatLine(amountSats, quote)?.let {
                Text(it, color = SummaryGold, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, lineHeight = 19.sp, modifier = Modifier.testTag("send_fiat"))
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("ถึง", color = MbWhite.copy(alpha = 0.7f), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, lineHeight = 16.sp)
            Spacer(modifier = Modifier.width(18.dp))
            Text(groupedAddress(destination), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, lineHeight = 19.sp, modifier = Modifier.testTag("send_to"))
        }
    }
}

private val SummaryGold = Color(0xFFEEB42A)

/** "tb1q 9h7a 2kxv 7tq3 … 4e8s m4kz": four-letter groups from each end, the middle left out, the ends picked out in gold. */
internal fun groupedAddress(address: String): AnnotatedString = buildAnnotatedString {
    val long = address.length > 24
    val head = (if (long) address.take(16) else address).chunked(4)
    val tail = if (long) address.takeLast(8).chunked(4) else emptyList()
    fun group(text: String, gold: Boolean) = withStyle(SpanStyle(color = if (gold) SummaryGold else Color.White)) { append(text) }
    head.forEachIndexed { i, g ->
        if (i > 0) append(' ')
        group(g, gold = i in 1..2)
    }
    if (long) {
        group(" … ", gold = false)
        tail.forEachIndexed { i, g ->
            if (i > 0) append(' ')
            group(g, gold = true)
        }
    }
}

/** [isName]: a name a user gave, cut to one line. An amount is never cut. */
@Composable
internal fun ReviewRow(label: String, value: String, bold: Boolean = false, tag: String? = null, isName: Boolean = false) {
    Row(
        modifier = Modifier.fillMaxWidth().height(45.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = MbBody, fontSize = 13.5.sp, lineHeight = 19.sp)
        Text(
            value,
            color = MbNavyInk,
            fontSize = 14.sp,
            fontWeight = if (bold) FontWeight.Bold else FontWeight.SemiBold,
            lineHeight = 19.sp,
            maxLines = if (isName) 1 else Int.MAX_VALUE,
            overflow = if (isName) TextOverflow.Ellipsis else TextOverflow.Clip,
            modifier = Modifier.weight(1f, fill = false).padding(start = 12.dp).then(tag?.let { Modifier.testTag(it) } ?: Modifier),
        )
    }
}

@Composable
internal fun ReviewDivider() {
    Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(MbBorder))
}

/** The slip of a phone wallet's payment [sent], or the [variant] of it that only the debug catalog opens. The catalog can open each with nothing sent. */
@Composable
fun S6SentScreen(
    sent: PostedPayment?,
    quotes: QuoteCache,
    walletName: String,
    variant: String,
    node: NodeSetting,
    network: KeyNetwork,
    onHome: () -> Unit,
    onBack: (() -> Unit)?,
    onOpenCatalog: () -> Unit,
) {
    if (variant == "slip") {
        SentSlip(
            tag = "screen_send/s6_slip",
            sent = sent,
            walletName = walletName,
            node = node,
            network = network,
            quotes = quotes,
            onHome = onHome,
            onOpenCatalog = onOpenCatalog,
        )
        return
    }
    val eyebrow = when (variant) {
        "slip" -> "SENT · SLIP"
        "block" -> "SENT · BLOCK"
        "poster" -> "SENT · POSTER"
        else -> "SENT"
    }
    MebitScreen(
        eyebrow = eyebrow,
        title = "ส่งสำเร็จ",
        onBack = onBack,
        onOpenCatalog = onOpenCatalog,
        subtitle = "เหรียญออกจากกระเป๋าของคุณแล้ว",
        tag = "screen_send/s6_$variant",
    ) {
        Text("txid · ${sent?.txid.orEmpty()}", modifier = Modifier.testTag("s6_txid"))
        Text("${sent?.amountSats ?: 0} sats → ${sent?.request?.destination.orEmpty().take(20)}…")
        Spacer(modifier = Modifier.height(12.dp))
        Text("รูปแบบแชร์ · $variant", style = MaterialTheme.typography.labelLarge)
        Spacer(modifier = Modifier.height(20.dp))
        PrimaryCta("กลับหน้า single-sig", "cta_s6_home", onHome)
    }
}

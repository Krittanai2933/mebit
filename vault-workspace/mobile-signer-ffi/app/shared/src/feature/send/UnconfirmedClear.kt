package com.mebit.app.feature.send

import com.mebit.app.data.amountText
import com.mebit.app.data.LocalBtcUnit
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mebit.app.Copier
import com.mebit.app.data.CLEAR_LINK
import com.mebit.app.data.ClearAnswer
import com.mebit.app.data.DamagedGuard
import com.mebit.app.data.EARLIER_NOT_ASKED
import com.mebit.app.data.EARLIER_UNSETTLED
import com.mebit.app.data.EARLIER_WAITS
import com.mebit.app.data.FiatQuote
import com.mebit.app.data.GuardExits
import com.mebit.app.data.HeldReplacement
import com.mebit.app.data.HomeSource
import com.mebit.app.data.PhoneSingleSigChain
import com.mebit.app.data.PostedPayment
import com.mebit.app.data.Replacement
import com.mebit.app.data.Repost
import com.mebit.app.data.SendDraft
import com.mebit.app.data.SendRequest
import com.mebit.app.data.UnconfirmedSend
import com.mebit.app.data.Unsettled
import com.mebit.app.data.amountCutLine
import com.mebit.app.data.replacementQuestion
import com.mebit.app.rememberCopier
import com.mebit.app.ui.components.PrimaryCta
import com.mebit.app.ui.components.rememberAnswerScroll
import com.mebit.app.ui.theme.MbBody
import com.mebit.app.ui.theme.MbBorder
import com.mebit.app.ui.theme.MbEyebrow
import com.mebit.app.ui.theme.MbNavy
import com.mebit.app.ui.theme.MbNavyInk
import com.mebit.app.ui.theme.MbWhite
import com.mebit.ffi.signer.PreparedSend
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The ways out of a payment guard that nothing settles, for a phone wallet: those of [GuardExits], with the phone key's [PhoneReplacementControls]
 * after the retry.
 */
@Composable
internal fun UnconfirmedClearControl(
    wallet: PhoneSingleSigChain,
    draft: SendDraft,
    quote: FiatQuote?,
    repost: RepostAttempt,
    scope: CoroutineScope,
    confirmRepost: suspend () -> Boolean,
    confirmReplacement: suspend (Replacement) -> Boolean,
) {
    // A guard of the whole key that stops a replacement takes the place of the payment the lines below are keyed to, and may keep no bytes.
    val shown = wallet.unconfirmedSend
    val from = repost.signFailure?.from ?: repost.replaced?.from
    val stopped = shown != null && from != null && from != (shown as? UnconfirmedSend)?.txid && wallet.lastError == EARLIER_UNSETTLED
    if (stopped) Note(EARLIER_UNSETTLED, "replacement_stopped", Modifier.bringIntoViewRequester(repost.signAnswer).bringIntoViewRequester(repost.postAnswer))
    UnconfirmedClearControl(wallet, draft, repost, scope, confirmRepost) { pending ->
        if (wallet.keyPresent) {
            PhoneReplacementControls(wallet, draft, quote, repost, scope, confirmReplacement, pending)
        }
    }
}

/**
 * The ways out of a payment guard that nothing settles. First the retry ([retryCopy]), offered at once when the guard keeps the signed
 * bytes, which posts those bytes again behind [confirmRepost] and says how the last one ended ([repost]). Then [replacements], which only
 * a key on the phone can sign. Then a text link, offered once the guard is old enough by the phone clock, or at once for a damaged guard
 * file ([GuardExits.unconfirmedClearOffered]), that opens an inline confirm showing every txid of the guard's chain whole, each with its
 * copy chip, or saying the record is damaged ([clearConfirm]), whose confirm asks the nodes and then clears that guard in memory and on the
 * phone ([ClearExit]). While a repost or a replacement runs the link waits, and while the nodes are asked none of those starts. Nothing here,
 * so no screen that shows the guard is left showing it. Every post runs in the screen's [scope], so its result outlives the guard it
 * settled. [onCleared] runs in the moment a clear ended as [ClearAnswer.Cleared], for a page with nothing left to do then, though another
 * guard may stand in place of the one that went. The words are a default awaiting design review (docs/04-open-items.md).
 */
@Composable
internal fun UnconfirmedClearControl(
    exits: GuardExits,
    draft: SendDraft,
    repost: RepostAttempt,
    scope: CoroutineScope,
    confirmRepost: suspend () -> Boolean,
    onCleared: () -> Unit = {},
    replacements: @Composable (UnconfirmedSend) -> Unit = {},
) {
    val pending = exits.unconfirmedSend ?: return
    val answers = rememberAnswerScroll()
    var offered by remember(pending) { mutableStateOf(exits.unconfirmedClearOffered()) }
    // The clock decides only when to offer the link, and a tick keeps that offer honest while the screen stays open.
    LaunchedEffect(pending) {
        while (!offered) {
            delay(1_000)
            offered = exits.unconfirmedClearOffered()
        }
    }
    if (pending is UnconfirmedSend && pending.hex != null) {
        val copy = retryCopy(pending)
        Spacer(modifier = Modifier.height(12.dp))
        PrimaryCta(
            if (repost.step == Step.Retry) copy.running else copy.label,
            "unconfirmed_repost",
            {
                val retry = repost.start(scope, pending.txid, confirmRepost, draft, cancel = pending.holdsCancel) { exits.repost(pending) }
                scope.launch {
                    retry.join()
                    answers.show(repost.outAnswer, repost.retryAnswer)
                }
            },
            enabled = !repost.running && !repost.asking,
            height = 44.dp,
        )
        RetryNote(repost, pending, copy)
        replacements(pending)
    }
    if (!offered || repost.running) return
    ClearExit(
        pending,
        onAsking = {
            repost.asking = it
            // Where the payment went stands on the page and not in the card, which left with the guard.
            if (!it && exits.unconfirmedSend != pending) scope.launch { answers.show(repost.outAnswer) }
        },
    ) { exits.clearUnconfirmedSend(pending, draft).also { if (it == ClearAnswer.Cleared) onCleared() } }
}

/** Under the retry of the guard [pending], how the last one ended that did not put it out, in the words of [copy]. */
@Composable
internal fun RetryNote(repost: RepostAttempt, pending: UnconfirmedSend, copy: RetryCopy) {
    val here = Modifier.bringIntoViewRequester(repost.retryAnswer)
    when (val end = repost.done?.takeIf { it.txid == pending.txid }?.outcome) {
        Repost.Unknown -> Note(copy.unknown, "unconfirmed_repost_unknown", here)
        Repost.Refused -> Note(copy.refused, "unconfirmed_repost_refused", here)
        Repost.Failed -> Note(copy.failed, "unconfirmed_repost_failed", here)
        is Repost.Stopped -> NoteWithTxid(end.line, end.txid, "unconfirmed_repost_stopped", modifier = here)
        Repost.Out, Repost.Found, null -> Unit
    }
}

/**
 * The text link that opens the clear of the guard [pending], then the confirm in its place ([clearConfirm]). Its button runs [clear], which asks
 * the nodes first, and stays off with a running line until they answered, with [onAsking] told both ends. ยกเลิก closes the confirm and gives the
 * question up, as leaving the page does. An answer that keeps the guard shows under the button. As the confirm opens the page scrolls to its
 * end, the warning that stops a second payment and both buttons, so where the card is taller than the page it is cut at its top, through the
 * txids. An answer scrolls into view with ยกเลิก under it.
 */
@Composable
internal fun ClearExit(pending: Unsettled, onAsking: (Boolean) -> Unit = {}, clear: suspend () -> ClearAnswer) {
    var confirming by remember(pending) { mutableStateOf(false) }
    var asking by remember(pending) { mutableStateOf(false) }
    var answer by remember(pending) { mutableStateOf<ClearAnswer?>(null) }
    var question by remember(pending) { mutableStateOf<Job?>(null) }
    // Another guard in this one's place ends the question about this one.
    val scope = key(pending) { rememberCoroutineScope() }
    val text = clearConfirm(pending)
    val copier = rememberCopier()
    val answers = rememberAnswerScroll()
    val card = remember { BringIntoViewRequester() }
    val end = remember { BringIntoViewRequester() }
    val said = remember { BringIntoViewRequester() }
    Spacer(modifier = Modifier.height(12.dp))
    if (!confirming) {
        LinkRow(text.link, "unconfirmed_clear") {
            confirming = true
            // The end first. A card taller than the page then stays there, because all of it cannot show, and a card that fits shows whole.
            scope.launch { answers.show(end, card) }
        }
        return
    }
    val shape = RoundedCornerShape(16.dp)
    Column(modifier = Modifier.bringIntoViewRequester(card).fillMaxWidth().clip(shape).background(MbWhite).border(1.dp, MbBorder, shape).padding(start = 16.dp, top = 16.dp, end = 16.dp)) {
        text.named?.let { Text(it, color = MbNavyInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, lineHeight = 18.sp, modifier = Modifier.testTag(text.tag)) }
        text.txids.forEachIndexed { i, txid ->
            if (i > 0) Spacer(modifier = Modifier.height(12.dp))
            TxidToCopy("txid", txid, "${text.tag}_$i", copier, which = "txid ${i + 1} จาก ${text.txids.size}".takeIf { text.txids.size > 1 })
        }
        Spacer(modifier = Modifier.height(6.dp))
        Column(modifier = Modifier.bringIntoViewRequester(end)) {
            Text(text.warning, color = MbNavyInk, fontSize = 14.sp, lineHeight = 20.sp)
            Spacer(modifier = Modifier.height(12.dp))
            PrimaryCta(
                if (asking) CLEAR_ASKING else text.confirm,
                "unconfirmed_clear_confirm",
                {
                    if (question?.isActive != true) question = scope.launch {
                        asking = true
                        onAsking(true)
                        answer = null
                        try {
                            answer = clear()
                        } finally {
                            asking = false
                            onAsking(false)
                        }
                        // On its own, because the button takes no tap while the question runs.
                        scope.launch { answers.show(said) }
                    }
                },
                enabled = !asking,
                height = 44.dp,
            )
            Column(modifier = Modifier.bringIntoViewRequester(said).padding(bottom = 16.dp)) {
                when (val kept = answer) {
                    ClearAnswer.NotSaved -> Note(text.failed, "unconfirmed_clear_failed")
                    ClearAnswer.NotAsked -> Note(EARLIER_NOT_ASKED, "unconfirmed_clear_not_asked")
                    is ClearAnswer.Waits -> NoteWithTxid(EARLIER_WAITS, kept.txid, "unconfirmed_clear_waits", copier)
                    ClearAnswer.Cleared, is ClearAnswer.Out, null -> Unit
                }
                Spacer(modifier = Modifier.height(4.dp))
                LinkRow("ยกเลิก", "unconfirmed_clear_cancel", color = MbBody) {
                    question?.cancel()
                    answer = null
                    confirming = false
                }
            }
        }
    }
}

/** The clear's button while the nodes are asked. Draft copy awaiting design review (open item 119). */
private const val CLEAR_ASKING = "กำลังถามโหนด…"

/** The words of the retry of a guard's own bytes, a draft awaiting design review. */
internal class RetryCopy(val label: String, val running: String, val unknown: String, val refused: String, val failed: String)

/** The retry's words for the guard [pending]. On a chain that holds a cancel its bytes are the cancel, so the words name the cancel. */
internal fun retryCopy(pending: UnconfirmedSend): RetryCopy = if (pending.holdsCancel) CANCEL_RETRY_COPY else RETRY_COPY

private val RETRY_COPY = RetryCopy(
    label = "ส่งรายการเดิมอีกครั้ง",
    running = "กำลังส่งรายการเดิม…",
    unknown = "ยังไม่ทราบผลเหมือนเดิม ส่งรายการเดิมอีกครั้งภายหลังได้",
    refused = "เครือข่ายไม่รับรายการเดิม อาจยืนยันไปแล้วหรือเหรียญถูกใช้ไปแล้ว ตรวจประวัติในหน้าแรกหรือใน explorer ก่อนล้างสถานะ",
    failed = "ส่งรายการเดิมไม่สำเร็จ ลองใหม่ภายหลัง",
)

private val CANCEL_RETRY_COPY = RetryCopy(
    label = "ส่งรายการยกเลิกอีกครั้ง",
    running = "กำลังส่งรายการยกเลิก…",
    unknown = "ยังไม่ทราบผลของรายการยกเลิก ส่งรายการยกเลิกอีกครั้งภายหลังได้",
    refused = "เครือข่ายไม่รับรายการยกเลิก รายการเดิมอาจยืนยันไปแล้ว ตรวจประวัติในหน้าแรกหรือใน explorer",
    failed = "ส่งรายการยกเลิกไม่สำเร็จ ลองใหม่ภายหลัง",
)

/**
 * What the clear's confirm shows. Any transaction of a chain may be the one that is out, so [txids] holds the whole txid of every one,
 * oldest first, and the user must check them all. A guard from an older record may know none. A damaged record has none, and says [named]
 * in their place. [tag] marks that sentence, and begins the tags of each txid. [warning] is the line under them, [link] opens the confirm,
 * [confirm] is its button, and [failed] says that the phone could not finish the clear. Its words are a draft awaiting design review.
 */
internal class ClearConfirm(
    val txids: List<String>,
    val named: String?,
    val tag: String,
    val warning: String,
    val link: String = CLEAR_LINK,
    val confirm: String = "ยืนยันส่งใหม่",
    val failed: String = "ล้างสถานะการส่งครั้งก่อนไม่สำเร็จ ลองใหม่ภายหลัง",
)

/** The clear's confirm for the guard [pending]. */
internal fun clearConfirm(pending: Unsettled): ClearConfirm = when (pending) {
    is UnconfirmedSend -> ClearConfirm(
        (pending.replaces + pending.txid).filter { it.isNotEmpty() },
        null,
        "unconfirmed_clear_txid",
        if (pending.replaces.isEmpty()) ONE_PAYMENT_WARNING else CHAIN_WARNING,
    )
    DamagedGuard -> ClearConfirm(
        emptyList(),
        "ยืนยันว่า Wallet นี้ไม่มีรายการค้าง",
        "unconfirmed_clear_damaged",
        "ถ้าเคยส่งจาก Wallet นี้ ให้ตรวจใน explorer ก่อน ถ้ามีรายการที่ส่งไปแล้วจะจ่ายซ้ำ",
        link = "ไม่มีรายการค้าง ส่งต่อได้",
        confirm = "ยืนยันและส่งต่อ",
        failed = "บันทึกไม่สำเร็จ ลองใหม่ภายหลัง",
    )
}

/**
 * Over the Send form while the guard file is damaged, where [IssueBanner] says a key is missing: no payment can start, so the form cannot
 * either, and [exits], the ways out, sit in the panel whose words say the user can go on. A damaged file stops every wallet, one that never
 * paid included, so the words speak of the phone's record and not of an earlier payment. A draft awaiting design review.
 */
@Composable
internal fun DamagedGuardPanel(guard: Unsettled?, exits: @Composable () -> Unit) {
    if (guard != DamagedGuard) return
    IssuePanel("PAYMENT RECORD DAMAGED", "บันทึกการส่งในเครื่องนี้เคยเสียหาย แอปจึงไม่รู้ว่า Wallet นี้มีรายการค้างหรือไม่ ถ้ายังไม่เคยส่งจาก Wallet นี้ ส่งต่อได้", exits)
    Spacer(modifier = Modifier.height(16.dp))
}

/** Under the Send form, why it stops for a payment that may be out ([message]), then [exits], the ways out. [DamagedGuardPanel] says the other reason. */
@Composable
internal fun UnconfirmedPanel(guard: Unsettled?, message: String, exits: @Composable () -> Unit) {
    if (guard == DamagedGuard) return
    Spacer(modifier = Modifier.height(20.dp))
    IssuePanel("PAYMENT UNCONFIRMED", message)
    exits()
}

private const val ONE_PAYMENT_WARNING = "กดต่อเมื่อตรวจใน explorer แล้วว่าไม่มีธุรกรรมนี้ ถ้าส่งไปแล้วจะจ่ายซ้ำ"
private const val CHAIN_WARNING = "กดต่อเมื่อตรวจใน explorer แล้วว่าไม่มีธุรกรรมใดในนี้ ถ้ามีรายการใดส่งไปแล้วจะจ่ายซ้ำ"

/**
 * The replacements of the guard [pending], each spending every coin of it, so a chain pays at most once. Which links show is
 * [RepostAttempt.offers]. A tap asks the owner through [confirmReplacement] and signs at the fast rate off the main thread. The card
 * that follows shows what it pays, and its confirm posts it with no second owner check, as the high-fee card does. Each step shows a
 * running line, and the last post here a line of how it ended, under the guard it started from or the one it left. All of them are off while
 * the clear asks the nodes.
 */
@Composable
private fun PhoneReplacementControls(
    wallet: PhoneSingleSigChain,
    draft: SendDraft,
    quote: FiatQuote?,
    repost: RepostAttempt,
    scope: CoroutineScope,
    confirmReplacement: suspend (Replacement) -> Boolean,
    pending: UnconfirmedSend,
) {
    val answers = rememberAnswerScroll()
    repost.replaced?.takeIf { pending.txid == it.from || pending.txid == it.txid }?.let { last ->
        val copy = last.kind.copy
        val here = Modifier.bringIntoViewRequester(repost.postAnswer)
        when (val end = last.outcome) {
            Repost.Unknown -> Note(copy.unknown, "replacement_unknown", here)
            Repost.Refused -> Note(copy.refused, "replacement_refused", here)
            Repost.Failed -> Note(copy.failed, "replacement_failed", here)
            is Repost.Stopped -> NoteWithTxid(end.line, end.txid, "replacement_cleared", modifier = here)
            Repost.Out, Repost.Found -> Unit
        }
    }
    repost.signFailure?.takeIf { it.from == pending.txid && it.line != EARLIER_UNSETTLED }?.let { Note(it.line, "replacement_not_signed", Modifier.bringIntoViewRequester(repost.signAnswer)) }
    when (val step = repost.step) {
        is Step.Sign -> Note(step.kind.copy.signing, "replacement_signing")
        is Step.Post -> Note(step.kind.copy.posting, "replacement_posting")
        Step.Retry, null -> Unit
    }
    if (repost.running) return
    val held = wallet.heldReplacement?.takeIf { it.replaces.txid == pending.txid }
    if (held != null) {
        ReplacementCard(
            held,
            quote,
            enabled = !repost.asking,
            onConfirm = {
                val post = repost.postReplacement(scope, held, draft) { wallet.postReplacement() }
                scope.launch {
                    post.join()
                    answers.show(repost.outAnswer, repost.postAnswer)
                }
            },
            onDrop = wallet::dropHeldReplacement,
            modifier = Modifier.bringIntoViewRequester(repost.signAnswer),
        )
        return
    }
    for (kind in repost.offers(pending)) {
        val label = if (kind == Replacement.Cancel && pending.holdsCancel) "ยกเลิกอีกครั้งด้วยค่าธรรมเนียมที่สูงขึ้น" else kind.copy.link
        Spacer(modifier = Modifier.height(12.dp))
        LinkRow(label, kind.copy.tag, enabled = !repost.asking) {
            val signing = repost.startReplacement(scope, kind, pending.txid, { confirmReplacement(kind) }) {
                if (wallet.prepareReplacement(kind, wallet.feeTiers().fast)) null else wallet.lastError ?: "เตรียมรายการใหม่ไม่สำเร็จ ลองใหม่ภายหลัง"
            }
            scope.launch {
                signing.join()
                answers.show(repost.signAnswer)
            }
        }
    }
}

/** The card of a signed replacement before its post. It shows what it pays, its new fee and what the user must know, with the confirm and a way back. */
@Composable
private fun ReplacementCard(held: HeldReplacement, quote: FiatQuote?, enabled: Boolean, onConfirm: () -> Unit, onDrop: () -> Unit, modifier: Modifier) {
    val amount = amountText(held.prepared.amountSats.toLong(), LocalBtcUnit.current)
    val copy = held.kind.copy
    Spacer(modifier = Modifier.height(12.dp))
    val shape = RoundedCornerShape(16.dp)
    Column(modifier = modifier.fillMaxWidth().clip(shape).background(MbWhite).border(1.dp, MbBorder, shape).padding(16.dp).testTag("replacement_card")) {
        when (held.kind) {
            Replacement.FeeBump -> ReviewRow("ผู้รับเดิม", amount, tag = "replacement_amount")
            Replacement.Cancel -> Text("คืน $amount เข้ากระเป๋านี้", color = MbNavyInk, fontSize = 14.sp, fontWeight = FontWeight.Bold, lineHeight = 20.sp, modifier = Modifier.testTag("replacement_amount"))
        }
        amountCutLine(held)?.let {
            Spacer(modifier = Modifier.height(6.dp))
            Text(it, color = MbNavyInk, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.testTag("replacement_amount_cut"))
        }
        ReviewDivider()
        ReviewRow("ค่าธรรมเนียมใหม่", realFeeText(held.prepared.feeSats.toLong(), quote), tag = "replacement_fee")
        replacementQuestion(held)?.let {
            Spacer(modifier = Modifier.height(6.dp))
            Text(it.message, color = MbNavyInk, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.testTag("replacement_reason"))
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(copy.warning, color = MbNavyInk, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.testTag("replacement_warning"))
        Spacer(modifier = Modifier.height(12.dp))
        PrimaryCta(copy.confirm, "replacement_confirm", onConfirm, enabled = enabled, height = 44.dp)
        Spacer(modifier = Modifier.height(4.dp))
        LinkRow(copy.drop, "replacement_drop", color = MbBody, onClick = onDrop)
    }
}

/** The words of one [Replacement] on the screens, a draft awaiting design review. [out] comes before the txid in the note. */
internal class ReplacementCopy(
    val link: String,
    val tag: String,
    val signing: String,
    val posting: String,
    val warning: String,
    val confirm: String,
    val drop: String,
    val unknown: String,
    val refused: String,
    val failed: String,
    val out: String,
)

internal val Replacement.copy: ReplacementCopy
    get() = when (this) {
        Replacement.FeeBump -> FEE_BUMP_COPY
        Replacement.Cancel -> CANCEL_COPY
    }

private val FEE_BUMP_COPY = ReplacementCopy(
    link = "เพิ่มค่าธรรมเนียมแล้วส่งใหม่",
    tag = "unconfirmed_bump",
    signing = "กำลังเตรียมรายการค่าธรรมเนียมใหม่…",
    posting = "กำลังส่งด้วยค่าธรรมเนียมใหม่…",
    warning = "รายการนี้ใช้เหรียญชุดเดียวกับรายการเดิม จึงออกได้เพียงรายการเดียว",
    confirm = "ส่งด้วยค่าธรรมเนียมนี้",
    drop = "ยกเลิก",
    unknown = "ยังไม่ทราบผลของรายการค่าธรรมเนียมใหม่ ส่งรายการเดิมอีกครั้งภายหลังได้",
    refused = "เครือข่ายไม่รับรายการค่าธรรมเนียมใหม่ รายการเดิมอาจยืนยันไปแล้ว ตรวจประวัติในหน้าแรกหรือใน explorer ก่อนล้างสถานะ",
    failed = "ส่งรายการค่าธรรมเนียมใหม่ไม่สำเร็จ ลองใหม่ภายหลัง",
    out = "ส่งด้วยค่าธรรมเนียมใหม่แล้ว",
)

private val CANCEL_COPY = ReplacementCopy(
    link = "ยกเลิกรายการนี้",
    tag = "unconfirmed_cancel",
    signing = "กำลังเตรียมรายการยกเลิก…",
    posting = "กำลังส่งรายการยกเลิก…",
    warning = "ถ้ารายการเดิมยืนยันก่อน การยกเลิกจะไม่สำเร็จ ผู้รับอาจเห็นรายการเดิมแล้วระหว่างรอ",
    confirm = "ยกเลิกด้วยค่าธรรมเนียมนี้",
    drop = "ไม่ยกเลิก",
    unknown = "ยังไม่ทราบผลของรายการยกเลิก ส่งรายการยกเลิกอีกครั้งภายหลังได้",
    refused = "เครือข่ายไม่รับรายการยกเลิก รายการเดิมอาจยืนยันไปแล้ว ตรวจประวัติในหน้าแรกหรือใน explorer",
    failed = "ส่งรายการยกเลิกไม่สำเร็จ ลองใหม่ภายหลัง",
    out = "ส่งรายการยกเลิกแล้ว รอยืนยันในบล็อก ระหว่างนี้ยังส่งรายการใหม่ไม่ได้",
)

/** One line under a control, in the colour of the screen's warnings. */
@Composable
private fun Note(line: String, tag: String, modifier: Modifier = Modifier) {
    Spacer(modifier = Modifier.height(6.dp))
    NoteText(line, tag, modifier)
}

@Composable
private fun NoteText(line: String, tag: String, modifier: Modifier = Modifier) {
    Text(line, color = MbEyebrow, fontSize = 12.sp, fontWeight = FontWeight.Medium, lineHeight = 17.sp, modifier = modifier.testTag(tag))
}

/** A [Note], and the whole [txid] of the payment it speaks of under it when there is one, whose tag is [tag] and "_txid". */
@Composable
private fun NoteWithTxid(line: String, txid: String?, tag: String, copier: Copier = rememberCopier(), modifier: Modifier = Modifier) {
    Spacer(modifier = Modifier.height(6.dp))
    Column(modifier = modifier) {
        NoteText(line, tag)
        if (txid != null) {
            Spacer(modifier = Modifier.height(6.dp))
            TxidToCopy("txid", txid, "${tag}_txid", copier)
        }
    }
}

/**
 * What a screen shows once a read of the chain found the payment its form held ([SendDraft.found]), or a post on it ended with the payment out.
 * After a repost or a fee bump the guard and its controls are gone, so this line says where the payment went. What a read found with no form to
 * tell ([GuardExits.foundUntold]) is named here in place of what was posted, and so is that of the last guard the page showed, which may be of
 * an earlier run. A cancel that is out keeps its guard until a block holds it, so the line says to wait, and says nothing once that guard is gone.
 * It stands at [RepostAttempt.outAnswer].
 */
@Composable
internal fun RepostedNote(repost: RepostAttempt, wallet: GuardExits, draft: SendDraft) {
    val guard = wallet.unconfirmedSend as? UnconfirmedSend
    SideEffect { if (guard != null) repost.shown = guard }
    val here = Modifier.bringIntoViewRequester(repost.outAnswer)
    draft.found?.let { return PaymentFoundNote(it, here) }
    val replaced = repost.replaced?.takeIf { it.outcome == Repost.Out }
    val posted = replaced?.txid ?: repost.outTxid
    val left = repost.shown?.takeIf { posted == null && guard == null }
    val last = posted ?: left?.txid ?: return
    val cancel = left?.holdsCancel ?: if (replaced != null) replaced.kind == Replacement.Cancel else repost.done?.cancel == true
    val found = wallet.foundUntold(last)
    when {
        found != null -> if (cancel && found == last) OutNote(CANCELLED, found, "payment_found_cancelled", here) else RepostOutNote(found, here)
        posted == null -> Unit
        !cancel -> if (replaced != null) OutNote(FEE_BUMP_COPY.out, posted, "replacement_out", here) else RepostOutNote(posted, here)
        posted == guard?.txid -> OutNote(CANCEL_COPY.out, posted, "replacement_out", here)
    }
}

/** What a screen shows once a repost on it ended with the payment [txid] out, or a read found that payment while the form asks for another. */
@Composable
internal fun RepostOutNote(txid: String, modifier: Modifier = Modifier) = OutNote(REPOST_OUT, txid, "unconfirmed_repost_out", modifier)

/**
 * What a screen shows in place of a payment of unknown outcome that is out, [found] by a read of the chain or when the nodes were asked: that it
 * went out, or that its cancel did. One marked [PostedPayment.earlier] may be another than the user typed, so the line speaks of the earlier
 * payment, and a second one says that what was typed did not go. No Penpot board has these lines yet (open item 119).
 */
@Composable
internal fun PaymentFoundNote(found: PostedPayment, modifier: Modifier = Modifier) {
    Spacer(modifier = Modifier.height(12.dp))
    Column(modifier = modifier) {
        when {
            found.cancelled -> OutLine(CANCELLED, found.txid, "payment_found_cancelled")
            found.earlier -> OutLine(REPOST_OUT, found.txid, "unconfirmed_repost_out")
            else -> OutLine("รายการนี้ส่งออกไปแล้ว", found.txid, "payment_found_out")
        }
        if (found.earlier && (found.request.destination.isNotEmpty() || found.request.amountSats > 0)) Note(TYPED_NOT_SENT, "payment_found_typed")
    }
}

/**
 * Opens the slip of a payment of unknown outcome, once, when a read of the chain or the user's clear found it out: a one-key page that posts then
 * goes where a post that is out goes ([open]). [draft] must have lost it, and it must be the last payment of [wallet] ([HomeSource.lastSent]), so
 * a found cancel and an earlier payment that stopped a new one open nothing. [signedHere] says of a txid whether this visit of the page signed
 * it, so a payment of another wallet of the key opens nothing either. The page waits, with [PaymentFoundNote], while [running] says that it signs
 * or posts something, and while any guard is left, because another payment may be out then.
 */
@Composable
internal fun SlipOnceFound(wallet: HomeSource, draft: SendDraft, running: Boolean, signedHere: (txid: String) -> Boolean, open: (PostedPayment) -> Unit) {
    val sent = draft.found?.takeIf { !running && it == wallet.lastSent && wallet.unconfirmedSend == null && signedHere(it.txid) }
    LaunchedEffect(sent) { sent?.let(open) }
}

private const val TYPED_NOT_SENT = "รายการที่กรอกไว้ยังไม่ได้ส่ง ถ้าเป็นคนละรายการกับรายการเดิม ให้กรอกแล้วส่งใหม่ได้"

private const val REPOST_OUT = "ส่งรายการเดิมออกไปแล้ว"
private const val CANCELLED = "ยกเลิกรายการนี้แล้ว"

@Composable
private fun OutNote(line: String, txid: String, tag: String, modifier: Modifier) {
    Spacer(modifier = Modifier.height(12.dp))
    Column(modifier = modifier) { OutLine(line, txid, tag) }
}

@Composable
private fun OutLine(line: String, txid: String, tag: String) = TxidToCopy("$line · txid", txid, tag, rememberCopier())

/**
 * [words], a chip that copies [txid] at their right, and the whole txid under them, for the user to find in an explorer. Lines that share
 * a [copier] say คัดลอกแล้ว one at a time. Where several stand in one card, [which] tells a screen reader their chips apart ([CopyChip]).
 */
@Composable
internal fun TxidToCopy(words: String, txid: String, tag: String, copier: Copier = rememberCopier(), which: String? = null) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(words, color = MbNavyInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, lineHeight = 18.sp, modifier = Modifier.weight(1f).testTag(tag))
        Spacer(modifier = Modifier.width(12.dp))
        CopyChip(copier.copied == txid, "cta_copy_$tag", which) { copier.copy(txid) }
    }
    Spacer(modifier = Modifier.height(6.dp))
    WholeTxid(txid, "${tag}_full")
}

/** How one repost on a screen ended, with the [txid] of the guard it posted again, and whether those bytes were a [cancel]. */
internal data class Reposted(val txid: String, val outcome: Repost, val cancel: Boolean = false)

/** How the post of a [kind] replacement on a screen ended. [from] is the guard it replaced and [txid] its own. */
internal data class Replaced(val kind: Replacement, val from: String, val txid: String, val outcome: Repost)

/** Why the core signed no replacement of the guard [from], in the wallet's Thai. */
internal data class SignFailure(val from: String, val line: String)

/** What runs on a screen, a repost of the guard's own bytes or the signing or the post of a replacement. */
internal sealed interface Step {
    data object Retry : Step

    data class Sign(val kind: Replacement) : Step

    data class Post(val kind: Replacement) : Step
}

/**
 * One repost or replacement at a time on a screen. A tap while one runs starts nothing, so a double tap posts once, and a refused
 * owner check posts and signs nothing. The screen owns it, so its result outlives the guard it settled.
 */
internal class RepostAttempt {
    /** What runs now, or null. */
    var step: Step? by mutableStateOf(null)
        private set

    val running: Boolean get() = step != null

    /** Whether the user's clear asks the nodes now ([ClearExit]). No repost or replacement starts meanwhile, because the answer would not know of it. Back does not wait for it. */
    var asking: Boolean by mutableStateOf(false)

    /** The last repost that passed the owner check, or null. */
    var done: Reposted? by mutableStateOf(null)
        private set

    /** The last replacement posted here, or null. */
    var replaced: Replaced? by mutableStateOf(null)
        private set

    /** The last replacement the core would not sign here, or null. */
    var signFailure: SignFailure? by mutableStateOf(null)
        private set

    /** The last guard this screen showed, for the line that says a read of the chain found its payment once it is gone, or null. */
    var shown: UnconfirmedSend? by mutableStateOf(null)

    /** The draft as it was when a post here first put a transaction out, or null. The draft is empty from then on, so Review shows this in its place. */
    var sent: SendRequest? by mutableStateOf(null)
        private set

    /** What Review shows for each txid, the payment signed here under it or, for a cancel, the payment that it takes back. */
    private val figuresByTxid = mutableMapOf<String, PreparedSend>()

    /** Where the page shows what a tap came to, for [AnswerScroll][com.mebit.app.ui.components.AnswerScroll]: under the retry, a replacement signed or why not, and under its post. */
    val retryAnswer = BringIntoViewRequester()
    val signAnswer = BringIntoViewRequester()
    val postAnswer = BringIntoViewRequester()

    /** Where the page says that a payment is out, whichever tap or read said so ([RepostedNote]). */
    val outAnswer = BringIntoViewRequester()

    fun keep(payment: PreparedSend) {
        figuresByTxid[payment.txid] = payment
    }

    /** Whether the transaction [txid] was signed on this screen: a payment ([keep]) or a replacement of one. */
    fun signed(txid: String): Boolean = txid in figuresByTxid

    /** The figures of the payment that waits as [guard], or else of the one a post here put out. Null when it was not signed here. */
    fun figures(guard: Unsettled?): PreparedSend? {
        val txid = (guard as? UnconfirmedSend)?.txid ?: outTxid ?: replaced?.takeIf { it.outcome == Repost.Out }?.txid
        return txid?.let { figuresByTxid[it] }
    }

    /** The txid of the payment a repost on this screen put out, or null. */
    val outTxid: String? get() = done?.takeIf { it.outcome == Repost.Out }?.txid

    /** True from the first repost or replacement here that put a transaction out. A later one that fails does not undo it, or Review would sign [sent] again. */
    val wentOut: Boolean get() = sent != null

    /** Whether the node last refused the bytes of the guard [txid] here, on a repost of them or on the post of the replacement that made them. */
    fun refused(txid: String): Boolean =
        done?.let { it.txid == txid && it.outcome == Repost.Refused } == true || replaced?.let { it.txid == txid && it.outcome == Repost.Refused } == true

    /**
     * The replacements this screen offers for the guard [pending], in the order of their links. A cancel at once on a chain with no
     * cancel, because a retry could put out the payment the user wants to cancel. A fee bump only once the node refused the guard's
     * bytes here, because a refusal is when a higher fee helps. On a chain that holds a cancel, only another cancel, on that same gate.
     */
    fun offers(pending: UnconfirmedSend): List<Replacement> = when {
        pending.hex == null -> emptyList()
        pending.holdsCancel -> listOfNotNull(Replacement.Cancel.takeIf { refused(pending.txid) })
        refused(pending.txid) -> listOf(Replacement.FeeBump, Replacement.Cancel)
        else -> listOf(Replacement.Cancel)
    }

    /**
     * Asks the owner through [confirm], the check signing asks, because this signs a new transaction, and only then signs a [kind]
     * replacement of the guard [from] off the main thread through [sign]. [sign] holds it for the card and answers null, or answers the
     * line that says why not.
     */
    fun startReplacement(scope: CoroutineScope, kind: Replacement, from: String, confirm: suspend () -> Boolean, sign: suspend () -> String?): Job = scope.launch {
        if (running || asking) return@launch
        step = Step.Sign(kind)
        signFailure = null
        try {
            if (confirm()) withContext(Dispatchers.Default) { sign() }?.let { signFailure = SignFailure(from, it) }
        } finally {
            step = null
        }
    }

    /**
     * Posts [held] through [post] off the main thread, with no second owner check because the user passed one to sign it. One that is
     * out drops [draft] in the same step, as [start] does, because a second review of that payment would pay twice.
     */
    fun postReplacement(scope: CoroutineScope, held: HeldReplacement, draft: SendDraft, post: suspend () -> Repost): Job = scope.launch {
        if (running || asking) return@launch
        step = Step.Post(held.kind)
        val figures = if (held.kind == Replacement.Cancel) figuresByTxid[held.replaces.txid] else held.prepared
        if (figures != null) figuresByTxid[held.prepared.txid] = figures
        try {
            val outcome = withContext(Dispatchers.Default) { postDropping(draft, post) }
            replaced = Replaced(held.kind, held.replaces.txid, held.prepared.txid, outcome)
        } finally {
            step = null
        }
    }

    /** Asks the owner through [confirm], the check that signing asks, and only then runs [post] off the main thread for the guard [txid]. */
    suspend fun run(txid: String, confirm: suspend () -> Boolean, cancel: Boolean = false, post: suspend () -> Repost) {
        if (running || asking) return
        step = Step.Retry
        try {
            if (confirm()) done = Reposted(txid, withContext(Dispatchers.Default) { post() }, cancel)
        } finally {
            step = null
        }
    }

    /**
     * [run] in [scope], for Send and Review. A repost that puts the payment out drops [draft] in the same step off the main thread
     * that learns it is out, because the draft may hold that payment and a second review of it would pay twice. Leaving the screen
     * cancels [scope], which can keep the post from starting but never keeps the draft of a payment that went out.
     */
    fun start(scope: CoroutineScope, txid: String, confirm: suspend () -> Boolean, draft: SendDraft, cancel: Boolean = false, post: suspend () -> Repost): Job =
        scope.launch { run(txid, confirm, cancel) { postDropping(draft, post) } }

    /**
     * [post], then the drop of [draft] once it is out. Not cancellable, because a cancelled [post] still finishes and clears the guard, and then
     * throws before the drop. [sent] is set before the drop, so no frame shows the empty draft, and once, because a cancel can go out again.
     */
    private suspend fun postDropping(draft: SendDraft, post: suspend () -> Repost): Repost = withContext(NonCancellable) {
        post().also {
            if (it == Repost.Out) {
                sent = sent ?: draft.shown
                draft.reset()
            }
        }
    }

    /** [go], unless a repost runs here, because leaving the screen meanwhile would hide a payment that may still go out. */
    fun unlessRunning(go: () -> Unit): () -> Unit = { if (!running) go() }
}

/** The text link of BottomActions, on its own. */
@Composable
internal fun LinkRow(label: String, tag: String, color: androidx.compose.ui.graphics.Color = MbNavy, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        modifier = Modifier.fillMaxWidth().height(29.dp).clickable(enabled = enabled, role = Role.Button, onClick = onClick).testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (enabled) color else color.copy(alpha = 0.4f), fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
}

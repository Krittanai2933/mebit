package com.mebit.app.feature.send

import com.mebit.app.ui.components.ShrinkText
import com.mebit.app.data.amountNumber
import com.mebit.app.data.amountText
import com.mebit.app.data.LocalBtcUnit
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mebit.app.QrScanSheet
import com.mebit.app.data.AmountEntry
import com.mebit.app.data.BUSY
import com.mebit.app.data.KeySigner
import com.mebit.app.data.NodeSetting
import com.mebit.app.data.QuoteCache
import com.mebit.app.data.SavedKey
import com.mebit.app.data.SendIssue
import com.mebit.app.data.UnconfirmedSend
import com.mebit.app.data.VaultBusy
import com.mebit.app.data.VaultPayment
import com.mebit.app.data.VaultSend
import com.mebit.app.data.VaultSendState
import com.mebit.app.data.acceptsScan
import com.mebit.app.data.enterDestination
import com.mebit.app.data.leavingSats
import com.mebit.app.data.rememberFiatQuote
import com.mebit.app.data.sendIssue
import com.mebit.app.data.vaultKey
import com.mebit.app.data.xpubsIn
import com.mebit.app.feature.keys.KeyLogo
import com.mebit.app.feature.vault.deviceWord
import com.mebit.app.feature.vault.vaultKeyRows
import com.mebit.app.formatThaiTime
import com.mebit.app.rememberCameraAvailable
import com.mebit.app.ui.components.BottomActions
import com.mebit.app.ui.components.KeyboardDismissBox
import com.mebit.app.ui.components.MebitScreen
import com.mebit.app.ui.components.PrimaryCta
import com.mebit.app.ui.components.rememberAnswerScroll
import com.mebit.app.ui.theme.MbBody
import com.mebit.app.ui.theme.MbBorder
import com.mebit.app.ui.theme.MbBtcOrange
import com.mebit.app.ui.theme.MbChip
import com.mebit.app.ui.theme.MbEyebrow
import com.mebit.app.ui.theme.MbGreenWash
import com.mebit.app.ui.theme.MbIconWash
import com.mebit.app.ui.theme.MbNavy
import com.mebit.app.ui.theme.MbNavyInk
import com.mebit.app.ui.theme.MbSlate
import com.mebit.app.ui.theme.MbSuccess
import com.mebit.app.ui.theme.MbWhite
import com.mebit.app.ui.theme.amountFontFamily
import com.mebit.ffi.signer.isValidAddress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.mebit.app.ui.components.IssueBanner
import com.mebit.app.resources.Res
import com.mebit.app.resources.ic_warning_state

private val SummaryGold = Color(0xFFEEB42A)

/**
 * Penpot 5.1 Send · wallet: Penpot 4.4's form for a several-key wallet, priced at its own size, with what it can spend
 * ([VaultSend.spendableSats]) and 5.1's orange banner of how many keys must sign. ตรวจสอบ prepares the unsigned payment off the main thread
 * ([VaultSend.prepare]) and opens 5.2. While the wallet's guard is set, PaymentUnconfirmed's panel shows with [VaultGuardControl]. A null
 * [send], as the route catalog or a wallet the core cannot read leaves it, shows one line and nothing to send.
 */
@Composable
fun VaultSendScreen(
    send: VaultSend?,
    quotes: QuoteCache,
    confirmRepost: suspend () -> Boolean,
    onReview: () -> Unit,
    onReceive: () -> Unit,
    onBack: (() -> Unit)?,
    onOpenCatalog: () -> Unit,
) {
    if (send == null) {
        MebitScreen(eyebrow = "SEND · WALLET", title = "ส่งจาก Wallet", onBack = onBack, onOpenCatalog = onOpenCatalog, tag = "screen_send/m1") {
            Text(NO_SEND, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("m1_none"))
        }
        return
    }
    val draft = send.draft
    val quote = rememberFiatQuote(quotes)
    val entry = remember(send) { AmountEntry(draft) }
    val scope = rememberCoroutineScope()
    // Where the page answers a tap: why the call did not go through, and which payment is out.
    val error = remember { BringIntoViewRequester() }
    val out = remember { BringIntoViewRequester() }
    // Until the first read lands nothing is known, and an unknown balance is not yet one that could not be read.
    var loading by remember(send) { mutableStateOf(true) }
    LaunchedEffect(send) {
        val tiers = withContext(Dispatchers.Default) { send.load() }
        entry.applyTiers(tiers, send.spendableSats ?: 0L)
        loading = false
    }
    val spendable = send.spendableSats
    val addressOk = if (draft.destination.isEmpty()) null else isValidAddress(draft.destination, send.network)
    val issue = if (loading) {
        SendIssue.InvalidAddress.takeIf { addressOk == false }
    } else {
        sendIssue(addressOk, draft.amountSats, draft.feeSats, spendable ?: 0L, spendable != null, send.guard != null)
    }
    val enter = { text: String -> draft.enterDestination(text) { isValidAddress(it, send.network) } }
    val cameraAvailable = rememberCameraAvailable()
    var scanning by remember { mutableStateOf(false) }
    if (scanning) {
        QrScanSheet(
            accepts = { acceptsScan(it) { address -> isValidAddress(address, send.network) } },
            onAddress = { scanned ->
                scanning = false
                enter(scanned)
            },
            onClose = { scanning = false },
        )
        return
    }
    KeyboardDismissBox {
        val answers = rememberAnswerScroll()
        MebitScreen(
            eyebrow = "SEND · ${send.vault.name}",
            title = null,
            // Back and รับ wait while a call runs, so no screen is left with a payment half made. A clear that asks the nodes ends with the page.
            onBack = onBack?.let { back -> { if (send.mayLeave) back() } },
            onOpenCatalog = onOpenCatalog,
            tag = "screen_send/m1",
            bottom = {
                Spacer(modifier = Modifier.height(12.dp))
                PrimaryCta(
                    if (send.busy == VaultBusy.Preparing) "กำลังตรวจสอบ…" else "ตรวจสอบ",
                    "cta_m1_review",
                    { scope.launch { if (withContext(Dispatchers.Default) { send.prepare() }) onReview() else answers.show(out, error) } },
                    enabled = !loading && send.busy == null && addressOk == true && draft.amountSats > 0 && issue == null,
                )
                Spacer(modifier = Modifier.height(38.dp))
            },
        ) {
            ReceiveSendSwitch(sendSelected = true, onReceive = { if (send.mayLeave) onReceive() }, onSend = {})
            Spacer(modifier = Modifier.height(20.dp))
            DamagedGuardPanel(send.guard) { VaultGuardControl(send, confirmRepost, scope, out) }
            SendFormFields(draft, entry, quote, spendable != null, spendable ?: 0L, issue, enter, onScan = if (cameraAvailable) ({ scanning = true }) else null)
            Spacer(modifier = Modifier.height(16.dp))
            SignaturesBanner(send.vault.m, send.vault.n)
            when (issue) {
                SendIssue.InvalidAddress -> {
                    Spacer(modifier = Modifier.height(20.dp))
                    IssuePanel("INVALID ADDRESS", invalidAddressLine(canScan = cameraAvailable))
                }
                SendIssue.BalanceUnavailable -> {
                    Spacer(modifier = Modifier.height(20.dp))
                    IssuePanel("BALANCE UNAVAILABLE", BALANCE_UNKNOWN)
                }
                SendIssue.PaymentUnconfirmed -> {
                    UnconfirmedPanel(send.guard, PAYMENT_UNCONFIRMED) { VaultGuardControl(send, confirmRepost, scope, out) }
                }
                is SendIssue.Insufficient -> {
                    Spacer(modifier = Modifier.height(20.dp))
                    IssuePanel("INSUFFICIENT FUNDS", "ยอดไม่พอ — ขาดอีก ${amountText(issue.missingSats, LocalBtcUnit.current)} (รวมค่าธรรมเนียม) ลดจำนวน หรือกดส่งทั้งหมด")
                }
                null -> Unit
            }
            SendError(send, "m1_error", Modifier.bringIntoViewRequester(error))
            val here = Modifier.bringIntoViewRequester(out)
            draft.found?.let { PaymentFoundNote(it, here) } ?: send.repostedTxid?.let { RepostOutNote(it, here) }
        }
    }
}

/** Why the last call on [send] did not go through ([VaultSend.lastError]), with the whole txid of the payment it speaks of when there is one. */
@Composable
private fun SendError(send: VaultSend, tag: String, modifier: Modifier = Modifier) {
    val line = send.lastError ?: return
    Spacer(modifier = Modifier.height(12.dp))
    Column(modifier = modifier) {
        Text(line, color = MbEyebrow, fontSize = 13.sp, fontWeight = FontWeight.Medium, lineHeight = 18.sp, modifier = Modifier.testTag(tag))
        send.lastErrorTxid?.let {
            Spacer(modifier = Modifier.height(6.dp))
            TxidToCopy("txid", it, "${tag}_txid")
        }
    }
}

/** 5.1's banner: a dot per key, filled for the m that must sign, and "ต้องเซ็น m จาก n กุญแจก่อนส่ง". */
@Composable
private fun SignaturesBanner(m: Int, n: Int) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = Modifier.fillMaxWidth().height(48.dp).clip(shape).background(MbIconWash).padding(horizontal = 16.dp).testTag("m1_banner"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(n) { i ->
            val dot = Modifier.size(9.dp).clip(CircleShape)
            Box(if (i < m) dot.background(MbBtcOrange) else dot.border(1.5.dp, MbBtcOrange, CircleShape))
            Spacer(modifier = Modifier.width(4.dp))
        }
        Spacer(modifier = Modifier.width(6.dp))
        Text(signaturesLine(m, n), color = MbEyebrow, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, lineHeight = 18.sp)
    }
}

/** 5.1's banner text. */
internal fun signaturesLine(m: Int, n: Int): String = "ต้องเซ็น $m จาก $n กุญแจก่อนส่ง"

/** The line beside 5.2's signed count until the payment is ready: any m keys before the first signature (5.2), then how many are left (5.5.x). */
internal fun signaturesLeftLine(signed: Int, m: Int, needed: Int): String = if (signed == 0) "ใช้กุญแจดอกไหนก็ได้ $m ดอก" else "เหลืออีก $needed ดอก"

/**
 * The ways out of a several-key wallet's guard that no history settled, as [UnconfirmedClearControl] offers a one-key wallet's: post the
 * guard's own bytes again behind [confirmRepost], and once the guard is old enough, or at once for a damaged file, a clear the user confirms
 * after checking the explorer, which asks the nodes too ([VaultSend.clearGuard]). A damaged file's clear leaves the other wallets damaged. The
 * one-key wallet's copy. An answer that settles the guard takes this with it, so it shows at [out], in the [page]'s own scope.
 */
@Composable
private fun VaultGuardControl(send: VaultSend, confirmRepost: suspend () -> Boolean, page: CoroutineScope, out: BringIntoViewRequester) {
    val pending = send.guard ?: return
    val scope = rememberCoroutineScope()
    val answers = rememberAnswerScroll()
    var offered by remember(pending) { mutableStateOf(send.clearOffered()) }
    // The clock decides only when to offer the clear, and a tick keeps that offer honest while the screen stays open.
    LaunchedEffect(pending) {
        while (!offered) {
            delay(1_000)
            offered = send.clearOffered()
        }
    }
    // Set from the tap on, through the owner's question, so a second tap before that shows asks and posts nothing more.
    val repost = remember(send) { RepostAttempt() }
    if (pending is UnconfirmedSend && pending.hex != null) {
        val copy = retryCopy(pending)
        Spacer(modifier = Modifier.height(12.dp))
        PrimaryCta(
            if (repost.running || send.busy == VaultBusy.Posting) copy.running else copy.label,
            "unconfirmed_repost",
            {
                val retry = scope.launch { repost.run(pending.txid, confirmRepost) { send.repostGuarded() } }
                page.launch {
                    retry.join()
                    answers.show(out, repost.retryAnswer)
                }
            },
            enabled = !repost.running && send.busy == null,
            height = 44.dp,
        )
        RetryNote(repost, pending, copy)
    }
    if (!offered || repost.running || !send.mayLeave) return
    ClearExit(
        pending,
        onAsking = {
            repost.asking = it
            if (!it && send.guard != pending) page.launch { answers.show(out) }
        },
    ) { send.clearGuard() }
}

/**
 * Penpot 5.2 Collect Signatures for the payment [VaultSend.prepare] holds: the navy card of what leaves and the whole address, "เซ็นแล้ว x / m" over m
 * bars, a row per key of the wallet in BSMS order, and ต่อไป ตรวจสอบ, on only at
 * [VaultSend.readyToBroadcast], which opens the review that posts ([onReview]), with "ต้องเซ็นอีก k ดอก" under it. A row this phone signs
 * ([KeySigner.Phone]) has a filled เซ็น that opens Sign on iPhone ([onSignOnPhone]), a signed key shows 5.8's green เซ็นแล้ว ✓ and the
 * time this phone signed it, a Jade's or Safe 7's key ([KeySigner.Device]) an outlined เซ็น that opens its sign screen ([onSignOnDevice]),
 * its signed row reading "เซ็นบน Jade" or "เซ็นบน Trezor" with the time, any other key an outlined เซ็น that does nothing, with its reason
 * under its line, and a key the payment no longer needs ([VaultSend.needsKey]) no เซ็น at all. Once ready the bars turn green beside ครบแล้ว ส่งได้เลย, as 5.8 draws. When
 * the node refused the payment ([postRefused]) it is 5.8.1: ส่งธุรกรรมไม่สำเร็จ over the signed keys, the banner, and ปรับค่าธรรมเนียม ([onAdjustFee]) back to 5.1. A null [send],
 * or one with nothing prepared, shows one line, which says where the payment went when a read of the chain found it out.
 */
@Composable
fun CollectSignaturesScreen(
    send: VaultSend?,
    signers: List<KeySigner>,
    keyring: List<SavedKey>,
    quotes: QuoteCache,
    onSignOnPhone: (KeySigner.Phone) -> Unit,
    onSignOnDevice: (KeySigner.Device) -> Unit,
    onReview: () -> Unit,
    onAdjustFee: () -> Unit,
    onBack: (() -> Unit)?,
    onOpenCatalog: () -> Unit,
) {
    val payment = send?.payment
    if (send == null || payment == null) {
        MebitScreen(eyebrow = "SEND · WALLET", title = "เก็บลายเซ็น", onBack = onBack, onOpenCatalog = onOpenCatalog, tag = "screen_send/m2") {
            send?.draft?.found?.let { PaymentFoundNote(it) } ?: Text(NO_PAYMENT, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("m2_none"))
        }
        return
    }
    val vault = send.vault
    val quote = rememberFiatQuote(quotes)
    val signed = send.signedFingerprints.size
    val needed = send.signaturesNeeded
    val ready = send.readyToBroadcast()
    // 5.8.1: these bytes can never go out, so the way on is a new payment from 5.1, signed again.
    val refused = postRefused(send.state)
    // A read of the chain found the payment out after an unknown outcome, so it needs no signature and no review.
    val sent = send.state is VaultSendState.Sent
    MebitScreen(
        eyebrow = "SEND · ${vault.name}",
        title = if (refused) "ส่งธุรกรรมไม่สำเร็จ" else "เก็บลายเซ็น",
        onBack = onBack?.let { back -> { if (send.busy == null) back() } },
        onOpenCatalog = onOpenCatalog,
        tag = "screen_send/m2",
        bottom = {
            Spacer(modifier = Modifier.height(12.dp))
            if (refused) {
                PrimaryCta("ปรับค่าธรรมเนียม", "cta_m2_adjust_fee", onAdjustFee)
            } else {
                PrimaryCta("ต่อไป ตรวจสอบ", "cta_m2_review", onReview, enabled = ready && send.busy == null)
            }
            Box(modifier = Modifier.fillMaxWidth().height(38.dp), contentAlignment = Alignment.Center) {
                if (needed > 0) Text("ต้องเซ็นอีก $needed ดอก", color = MbSlate, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.testTag("m2_needed"))
            }
        },
    ) {
        Spacer(modifier = Modifier.height(20.dp))
        PaymentCard(payment, quote)
        Spacer(modifier = Modifier.height(22.dp))
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("เซ็นแล้ว $signed / ${vault.m}", color = MbNavyInk, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.testTag("m2_progress"))
            Spacer(modifier = Modifier.weight(1f))
            if (ready) {
                Text("ครบแล้ว ส่งได้เลย", color = MbSuccess, fontSize = 12.5.sp, fontWeight = FontWeight.Medium, modifier = Modifier.testTag("m2_ready"))
            } else if (!refused && !sent) {
                Text(signaturesLeftLine(signed, vault.m, needed), color = MbSlate, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
        }
        Spacer(modifier = Modifier.height(10.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            repeat(vault.m) { i ->
                Box(modifier = Modifier.weight(1f).height(6.dp).clip(CircleShape).background(if (ready || refused || sent) MbSuccess else if (i < signed) MbNavy else MbChip))
            }
        }
        Spacer(modifier = Modifier.height(14.dp))
        KeyRows(send, signers, keyring) { signer ->
            when (signer) {
                is KeySigner.Phone -> onSignOnPhone(signer)
                is KeySigner.Device -> onSignOnDevice(signer)
            }
        }
        // The change and the fee are on each sign page (5.3.x), so 5.2 lists them no more.
        if (refused) {
            Spacer(modifier = Modifier.height(14.dp))
            IssueBanner(REFUSED_TITLE, REFUSED_LINE, "m2_refused", Res.drawable.ic_warning_state)
        }
        // A device's request outlives the sign screen the user left, and holds the send until the device answers.
        val holding = (send.busy as? VaultBusy.Signing)?.keyIndex
        if (holding != null && signers.getOrNull(holding) is KeySigner.Device) {
            Spacer(modifier = Modifier.height(12.dp))
            Text(BUSY, color = MbSlate, fontSize = 13.sp, fontWeight = FontWeight.Medium, lineHeight = 18.sp, modifier = Modifier.testTag("m2_busy"))
        }
        SendError(send, "m2_error")
        send.draft.found?.let { PaymentFoundNote(it) }
    }
}

/** 5.2's navy card: "ส่ง", the amount in the chosen unit with its baht beside it when there is a price, then under a rule "ถึง" and the whole address, its ends in gold. */
@Composable
private fun PaymentCard(payment: VaultPayment, quote: com.mebit.app.data.FiatQuote?) {
    val amount = payment.amountSats.toLong()
    val unit = LocalBtcUnit.current
    Column(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(MbNavy).padding(horizontal = 18.dp, vertical = 16.dp).testTag("m2_summary"),
    ) {
        Text("ส่ง", color = MbWhite.copy(alpha = 0.7f), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, lineHeight = 16.sp)
        Row(verticalAlignment = Alignment.Bottom) {
            Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.Bottom) {
                ShrinkText(amountNumber(amount, unit), color = MbWhite, fontSize = 30.sp, fontWeight = FontWeight.Bold, fontFamily = amountFontFamily(), lineHeight = 38.sp, modifier = Modifier.weight(1f, fill = false).testTag("m2_amount"))
                Spacer(modifier = Modifier.width(6.dp))
                Text(unit.label, color = MbWhite.copy(alpha = 0.8f), fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 5.dp))
            }
            fiatLine(amount, quote)?.let { Text(it, color = SummaryGold, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 6.dp).testTag("m2_fiat")) }
        }
        Spacer(modifier = Modifier.height(10.dp))
        Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(MbWhite.copy(alpha = 0.14f)))
        Spacer(modifier = Modifier.height(9.dp))
        Text("ถึง", color = MbWhite.copy(alpha = 0.7f), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, lineHeight = 16.sp)
        Spacer(modifier = Modifier.height(2.dp))
        AddressText(payment.destination, MbWhite, SummaryGold, ADDRESS_SIZE, ADDRESS_LINE, Modifier.fillMaxWidth().testTag("m2_to"))
    }
}

/**
 * 5.2's white card: a row per key of the wallet, in the order [signers] gives, which is the BSMS order. A signed key's line ends with the time
 * this phone signed it, and a key the payment no longer needs ([VaultSend.needsKey]) reads ไม่ต้องใช้รอบนี้ with no เซ็น, as 5.8 draws.
 */
@Composable
private fun KeyRows(send: VaultSend, signers: List<KeySigner>, keyring: List<SavedKey>, onSign: (KeySigner.Signable) -> Unit) {
    val vault = send.vault
    val texts = vaultKeyRows(vault, keyring)
    val xpubs = xpubsIn(vault.bsms)
    val shape = RoundedCornerShape(20.dp)
    Column(modifier = Modifier.fillMaxWidth().clip(shape).background(MbWhite).border(1.dp, MbBorder, shape).padding(horizontal = 14.dp)) {
        signers.forEachIndexed { i, signer ->
            if (i > 0) Box(modifier = Modifier.fillMaxWidth().padding(start = 52.dp).height(1.dp).background(MbBorder))
            val source = vaultKey(vault, signer.index, xpubs.getOrNull(signer.index), keyring)?.source
            val signed = vault.keyFingerprints.getOrNull(signer.index)?.uppercase() in send.signedFingerprints
            val needed = !signed && send.needsKey(signer.index)
            // Penpot 5.2 puts the 40 dp tile 13 dp under the divider above it and 14 dp over the next one.
            Row(modifier = Modifier.fillMaxWidth().padding(top = 13.dp, bottom = 14.dp).testTag("m2_key_${signer.index}"), verticalAlignment = Alignment.CenterVertically) {
                // Penpot 5.2's tile is 40 dp, so the name starts where the divider does.
                Box(modifier = Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(MbChip), contentAlignment = Alignment.Center) {
                    if (source != null) {
                        KeyLogo(source, 22.dp)
                    } else {
                        Text("${signer.index + 1}", color = if (signer is KeySigner.Phone) MbNavy else MbEyebrow, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                    }
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    val text = texts.getOrNull(signer.index)
                    Text(text?.name.orEmpty(), color = MbNavyInk, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (signed && signer is KeySigner.Device) "เซ็นบน ${deviceWord(signer.kind)}" else if (signed || needed) text?.line.orEmpty() else "ไม่ต้องใช้รอบนี้",
                            color = MbSlate,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false).testTag("m2_key_line_${signer.index}"),
                        )
                        // A Text of its own, so a long line is cut before the time is.
                        val at = vault.keyFingerprints.getOrNull(signer.index)?.let { send.signedAt[it.uppercase()] }
                        if (signed && at != null) Text(" · ${formatThaiTime(at)}", color = MbSlate, fontSize = 11.sp, maxLines = 1, modifier = Modifier.testTag("m2_signed_at_${signer.index}"))
                    }
                    if (needed && signer is KeySigner.Elsewhere) {
                        Text(signer.reason, color = MbBody, fontSize = 11.sp, lineHeight = 15.sp, modifier = Modifier.testTag("m2_key_reason_${signer.index}"))
                    }
                }
                if (signed || needed) {
                    Spacer(modifier = Modifier.width(8.dp))
                    SignButton(signer, signed, signing = send.busy == VaultBusy.Signing(signer.index), idle = send.busy == null, onSign)
                }
            }
        }
    }
}

/** A row's เซ็น: filled navy for a key this phone signs, outlined for a device's key, which opens its sign screen, and outlined and inert for any other, and 5.8's green เซ็นแล้ว ✓ once Rust found the key signed. */
@Composable
private fun SignButton(signer: KeySigner, signed: Boolean, signing: Boolean, idle: Boolean, onSign: (KeySigner.Signable) -> Unit) {
    val shape = RoundedCornerShape(17.dp)
    if (signed) {
        Box(modifier = Modifier.height(34.dp).clip(shape).background(MbGreenWash).padding(horizontal = 17.dp).testTag("m2_signed_${signer.index}"), contentAlignment = Alignment.Center) {
            Text("เซ็นแล้ว ✓", color = MbSuccess, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
        }
        return
    }
    val base = Modifier.size(width = 64.dp, height = 34.dp).clip(shape)
    val phone = signer as? KeySigner.Phone
    val look = when (signer) {
        is KeySigner.Phone -> base.background(MbNavy).clickable(enabled = idle, role = Role.Button) { onSign(signer) }
        is KeySigner.Device -> base.border(1.5.dp, MbNavy, shape).clickable(enabled = idle, role = Role.Button) { onSign(signer) }
        is KeySigner.Elsewhere -> base.border(1.5.dp, MbNavy, shape).alpha(0.4f)
    }
    Box(modifier = look.testTag("cta_m2_sign_${signer.index}"), contentAlignment = Alignment.Center) {
        Text(if (signing) "…" else "เซ็น", color = if (phone != null) MbWhite else MbNavy, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
}

/**
 * The page after 5.2, drawn as Penpot 4.5 draws a one-key payment's review ([ReviewPage]): what leaves and where to, from this wallet, the
 * fee, what leaves it in all, and what it keeps of [balanceSats], the balance of its last read, a dash while unknown. ส่งธุรกรรม finishes and
 * posts the payment ([VaultSend.broadcast]) and is on only at [VaultSend.readyToBroadcast]. The first post asks no owner, because each key
 * approved the payment when it signed, a phone key behind the owner check and a device on its own screen. Once the wallet's guard stands the
 * tap posts bytes that may be out already, so it asks through [confirmRepost] first, as 5.1's retry does, and a check that fails leaves
 * everything as it was. ยกเลิก and Back return to 5.2 with the signatures kept, and wait while a tap asks or posts. A refusal and an unknown
 * outcome read as they did on 5.2. Once the payment is out it calls [onSent] once, and once the node refused it ([postRefused]) [onRefused],
 * so 5.2 shows 5.8.1. A null [send], or one with nothing prepared, shows one line, as 5.2 does.
 */
@Composable
fun VaultReviewScreen(
    send: VaultSend?,
    balanceSats: Long?,
    quotes: QuoteCache,
    confirmRepost: suspend () -> Boolean,
    onSent: () -> Unit,
    onRefused: () -> Unit,
    onBack: (() -> Unit)?,
    onOpenCatalog: () -> Unit,
) {
    val state = send?.state
    LaunchedEffect(state) {
        if (state is VaultSendState.Sent) onSent() else if (postRefused(state)) onRefused()
    }
    val payment = send?.payment
    if (send == null || payment == null) {
        MebitScreen(eyebrow = "SEND · ตรวจสอบ", title = "ตรวจก่อนส่ง", onBack = onBack, onOpenCatalog = onOpenCatalog, tag = "screen_send/m8") {
            send?.draft?.found?.let { PaymentFoundNote(it) } ?: Text(NO_REVIEW, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("m8_none"))
        }
        return
    }
    val quote = rememberFiatQuote(quotes)
    val scope = rememberCoroutineScope()
    val attempt = remember(send) { SignAttempt() }
    val answers = rememberAnswerScroll()
    val error = remember { BringIntoViewRequester() }
    // Back and ยกเลิก wait while the post runs, so no screen is left with a payment half out.
    val leave = onBack?.let { back -> { if (!attempt.running && send.busy == null) back() } }
    val amount = payment.amountSats.toLong()
    val fee = payment.feeSats.toLong()
    ReviewPage(
        tag = "screen_send/m8",
        onBack = leave,
        onOpenCatalog = onOpenCatalog,
        amountSats = amount,
        sendAll = send.draft.shown.sendAll,
        estimate = false,
        destination = payment.destination,
        from = send.vault.name,
        fee = realFeeText(fee, quote),
        leavingSats = leavingSats(amount, fee, payment.toSelf),
        balanceSats = balanceSats,
        quote = quote,
        bottom = {
            BottomActions(
                primaryLabel = if (attempt.running || send.busy == VaultBusy.Posting) "กำลังส่ง…" else "ส่งธุรกรรม",
                primaryTag = "cta_m8_send",
                onPrimary = {
                    if (attempt.begin()) {
                        scope.launch {
                            val out = (send.guard == null || confirmRepost()) && withContext(Dispatchers.Default) { send.broadcast() }
                            attempt.end(paid = out)
                            if (!out) answers.show(error)
                        }
                    }
                },
                linkLabel = "ยกเลิก",
                linkTag = "cta_m8_cancel",
                onLink = leave,
                enabled = send.readyToBroadcast() && !attempt.running && send.busy == null,
                linkColor = MbBody,
            )
        },
    ) {
        SendError(send, "m8_error", Modifier.bringIntoViewRequester(error))
    }
}

/**
 * Penpot 5.9 Sent · wallet, S6's slip ([SentSlip]) for the payment this send put out: when the user sent it, the amount and its baht, from
 * this wallet, to its destination, the fee at the rate picked on 5.1, the txid, แชร์สลิป, and กลับหน้าหลัก ([onHome]). Only a payment that went
 * out has a slip, so anything else shows one line.
 */
@Composable
fun VaultSentScreen(send: VaultSend?, quotes: QuoteCache, node: NodeSetting, onHome: () -> Unit, onBack: (() -> Unit)?, onOpenCatalog: () -> Unit) {
    val sent = send?.state as? VaultSendState.Sent
    if (send == null || sent == null) {
        MebitScreen(eyebrow = "SENT · WALLET", title = "สลิปส่ง Bitcoin", onBack = onBack, onOpenCatalog = onOpenCatalog, tag = "screen_send/m9") {
            Text(NO_SLIP, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("m9_none"))
        }
        return
    }
    SentSlip(
        tag = "screen_send/m9",
        txid = sent.payment.txid,
        sentAtSeconds = sent.atSeconds,
        amountSats = sent.payment.amountSats.toLong(),
        feeSats = sent.payment.feeSats.toLong(),
        rateSatVb = sent.payment.request.rateSatVb,
        destination = sent.payment.destination,
        walletName = send.vault.name,
        node = node,
        network = send.network,
        quotes = quotes,
        onHome = onHome,
        onOpenCatalog = onOpenCatalog,
    )
}

/** Draft copy, no board draws these. */
private const val NO_SEND = "ยังส่งจาก Wallet นี้ไม่ได้ · กลับไปหน้าก่อน"
internal const val NO_PAYMENT = "ยังไม่มีรายการให้เซ็น · กลับไปหน้าก่อน"
private const val NO_REVIEW = "ยังไม่มีรายการให้ส่ง · กลับไปหน้าก่อน"
private const val NO_SLIP = "ยังไม่มีรายการที่ส่งออก · กลับไปหน้าก่อน"
private const val BALANCE_UNKNOWN = "ยังดึงยอดที่ใช้ได้ของ Wallet นี้ไม่ได้ จึงยังส่งไม่ได้ ลองใหม่ภายหลัง"
private const val PAYMENT_UNCONFIRMED = "การส่งครั้งก่อนจาก Wallet นี้ยังยืนยันไม่ได้ เปิดรายละเอียด Wallet เพื่อตรวจรายการก่อนส่งอีกครั้ง"

/**
 * Pure. Whether the node refused the payment's bytes, Penpot 5.8.1's case: nothing left, and they can never go out. Never an unknown
 * outcome, which keeps its guard because that payment may be out, so nothing here may say no money left.
 */
internal fun postRefused(state: VaultSendState?): Boolean = (state as? VaultSendState.Collecting)?.stale == true

/** 5.8.1's banner, true to a refusal: the board's "โหนดไม่ตอบ" and "ลายเซ็นยังอยู่" are an unknown outcome's and a payment that can go again. */
private const val REFUSED_TITLE = "เครือข่ายปฏิเสธธุรกรรม"
private const val REFUSED_LINE = "ค่าธรรมเนียมต่ำเกินไป หรือรายการนี้ส่งไม่ได้แล้ว\nไม่เสียเงิน ปรับค่าธรรมเนียมแล้วเซ็นใหม่"


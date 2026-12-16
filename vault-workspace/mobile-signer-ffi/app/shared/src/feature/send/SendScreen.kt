package com.mebit.app.feature.send

import com.mebit.app.data.amountText
import com.mebit.app.data.LocalBtcUnit
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mebit.app.QrScanSheet
import com.mebit.app.data.AmountEntry
import com.mebit.app.data.AmountUnit
import com.mebit.app.data.BtcUnit
import com.mebit.app.data.FeeTile
import com.mebit.app.data.LiveFeeTiers
import com.mebit.app.data.OnboardingSession
import com.mebit.app.data.DescribedWallet
import com.mebit.app.data.FiatQuote
import com.mebit.app.data.HomeSource
import com.mebit.app.data.PhoneSingleSigChain
import com.mebit.app.data.QuoteCache
import com.mebit.app.data.Replacement
import com.mebit.app.data.SendDraft
import com.mebit.app.data.SendIssue
import com.mebit.app.data.SingleSigWallet
import com.mebit.app.data.acceptsScan
import com.mebit.app.data.bahtText
import com.mebit.app.data.enterDestination
import com.mebit.app.data.groupDigits
import com.mebit.app.data.rememberFiatQuote
import com.mebit.app.data.sendIssue
import com.mebit.app.data.thousands
import com.mebit.app.plainText
import com.mebit.app.rememberCameraAvailable
import com.mebit.app.ui.components.IssueBanner
import com.mebit.app.ui.components.KeyboardDismissBox
import com.mebit.app.ui.components.MebitScreen
import com.mebit.app.ui.components.PrimaryCta
import com.mebit.app.ui.components.keepsKeyboard
import com.mebit.app.ui.theme.MbBody
import com.mebit.app.ui.theme.MbBorder
import com.mebit.app.ui.theme.MbBtcOrange
import com.mebit.app.ui.theme.MbChip
import com.mebit.app.ui.theme.MbEyebrow
import com.mebit.app.ui.theme.MbNavy
import com.mebit.app.ui.theme.MbNavyInk
import com.mebit.app.ui.theme.MbSlate
import com.mebit.app.ui.theme.MbWhite
import com.mebit.app.ui.theme.amountFontFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.isValidAddress
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.platform.LocalDensity

private val Placeholder = Color(0xFFB4BAC4)
private val SelectedFee = Color(0xFFFFF8EF)

/**
 * Penpot 4.4 Send, with 4.4.1 (address filled), 4.4.3 (amount in baht), 4.4.4 (send all), 4.4.5 (send all in baht),
 * 4.4.6 (insufficient funds) and 4.4.7 (invalid address) as states of it. The scan chip opens [QrScanSheet], Penpot 4.4.2
 * with 4.4.8 as its dialog, and hides on a device without a camera. The ฿ unit toggle, the baht lines and the fee
 * prices in baht need a price from [quotes]. Without one the screen is BTC and sats only. A balance that could not be
 * fetched closes review with a panel of its own, which has no board.
 */
@Composable
fun S4SendScreen(
    wallet: SingleSigWallet,
    session: OnboardingSession,
    draft: SendDraft,
    quotes: QuoteCache,
    confirmRepost: suspend () -> Boolean,
    confirmReplacement: suspend (Replacement) -> Boolean,
    onContinue: () -> Unit,
    onReceive: () -> Unit,
    onBack: (() -> Unit)?,
    onOpenCatalog: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val repost = remember { RepostAttempt() }
    // A replacement held for its card is signed and nothing more, so leaving the screen lets it go.
    DisposableEffect(wallet) {
        onDispose { wallet.dropHeldReplacement() }
    }
    SendForm(
        wallet = wallet,
        network = session.network,
        walletName = session.walletName,
        draft = draft,
        quotes = quotes,
        tiers = { withContext(Dispatchers.Default) { wallet.feeTiers(session.network) } },
        repost = repost,
        onContinue = onContinue,
        onReceive = onReceive,
        onBack = onBack,
        onOpenCatalog = onOpenCatalog,
        tag = "screen_send/s4",
        unconfirmed = { quote -> UnconfirmedClearControl(wallet, session, draft, quote, repost, scope, confirmRepost, confirmReplacement) },
        reposted = { RepostedNote(repost, wallet) },
    )
}

@Composable
fun S4SendScreen(
    wallet: PhoneSingleSigChain,
    draft: SendDraft,
    quotes: QuoteCache,
    confirmRepost: suspend () -> Boolean,
    confirmReplacement: suspend (Replacement) -> Boolean,
    onContinue: () -> Unit,
    onReceive: () -> Unit,
    onBack: (() -> Unit)?,
    onOpenCatalog: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val repost = remember { RepostAttempt() }
    DisposableEffect(wallet) {
        onDispose { wallet.dropHeldReplacement() }
    }
    SendForm(
        wallet = wallet,
        network = wallet.network,
        walletName = wallet.wallet.name,
        draft = draft,
        quotes = quotes,
        tiers = { wallet.feeTiers() },
        repost = repost,
        onContinue = onContinue,
        onReceive = onReceive,
        onBack = onBack,
        onOpenCatalog = onOpenCatalog,
        tag = "screen_send/s4",
        keyMissing = !wallet.keyPresent,
        unconfirmed = { quote -> UnconfirmedClearControl(wallet, draft, quote, repost, scope, confirmRepost, confirmReplacement) },
        reposted = { RepostedNote(repost, wallet) },
    )
}

/**
 * Penpot 4.4 Send of a Jade or Safe 7 one-key wallet, "Send 4.3 as the phone wallet's": the same form over [wallet]. A payment that may be
 * out shows the same panel with the phone wallet's retry of its kept bytes behind [confirmRepost] and its clear, and no fee bump or
 * cancel, which would have the device sign a new transaction.
 */
@Composable
fun HardwareSendScreen(
    wallet: DescribedWallet,
    draft: SendDraft,
    quotes: QuoteCache,
    confirmRepost: suspend () -> Boolean,
    onContinue: () -> Unit,
    onReceive: () -> Unit,
    onBack: (() -> Unit)?,
    onOpenCatalog: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val repost = remember { RepostAttempt() }
    SendForm(
        wallet = wallet,
        network = wallet.network,
        walletName = wallet.wallet.name,
        draft = draft,
        quotes = quotes,
        tiers = { wallet.feeTiers() },
        repost = repost,
        onContinue = onContinue,
        onReceive = onReceive,
        onBack = onBack,
        onOpenCatalog = onOpenCatalog,
        tag = "screen_hw/send",
        unconfirmed = { UnconfirmedClearControl(wallet, draft, repost, scope, confirmRepost) },
        reposted = { RepostedNote(repost, wallet) },
    )
}

/**
 * The Send form of a one-key wallet, whichever signs its payments. [tiers] fetches the fee rates once per open, [repost] holds Back and รับ
 * while a repost runs, and [unconfirmed] and [reposted] are what the wallet offers for a payment that may be out.
 */
@Composable
private fun SendForm(
    wallet: HomeSource,
    network: KeyNetwork,
    walletName: String,
    draft: SendDraft,
    quotes: QuoteCache,
    tiers: suspend () -> LiveFeeTiers,
    repost: RepostAttempt,
    onContinue: () -> Unit,
    onReceive: () -> Unit,
    onBack: (() -> Unit)?,
    onOpenCatalog: () -> Unit,
    tag: String,
    keyMissing: Boolean = false,
    unconfirmed: @Composable (FiatQuote?) -> Unit,
    reposted: @Composable () -> Unit,
) {
    val quote = rememberFiatQuote(quotes)
    val entry = remember(draft) { AmountEntry(draft) }
    // Once per open of this screen. Rust answers from memory for five minutes, so a second open costs no network call.
    LaunchedEffect(draft) { entry.applyTiers(tiers(), wallet.spendableSats) }
    val addressOk = if (draft.destination.isEmpty()) null else isValidAddress(draft.destination, network)
    // The spendable balance, not the whole one: a receive still in the mempool cannot pay, and send all pays the spendable figure less the fee.
    val issue = sendIssue(addressOk, draft.amountSats, draft.feeSats, wallet.spendableSats, wallet.balanceKnown, wallet.unconfirmedSend != null)
    val enter = { text: String -> draft.enterDestination(text) { isValidAddress(it, network) } }
    val cameraAvailable = rememberCameraAvailable()
    var scanning by remember { mutableStateOf(false) }
    if (scanning) {
        QrScanSheet(
            accepts = { acceptsScan(it) { address -> isValidAddress(address, network) } },
            onAddress = { scanned ->
                scanning = false
                enter(scanned)
            },
            onClose = { scanning = false },
        )
        return
    }
    KeyboardDismissBox {
        MebitScreen(
            eyebrow = "SEND · $walletName",
            title = null,
            // Back and รับ wait while a repost or a replacement runs, as Review's back does. The back chip stays so the header does not shift.
            onBack = onBack?.let(repost::unlessRunning),
            onOpenCatalog = onOpenCatalog,
            tag = tag,
            bottom = {
                Spacer(modifier = Modifier.height(12.dp))
                PrimaryCta("ตรวจสอบ", "cta_s4_review", onContinue, enabled = !keyMissing && addressOk == true && draft.amountSats > 0 && issue == null)
                // The boards put a link under this button. Keep its room so the button sits where they put it.
                Spacer(modifier = Modifier.height(38.dp))
            },
        ) {
            ReceiveSendSwitch(sendSelected = true, onReceive = repost.unlessRunning(onReceive), onSend = {})
            Spacer(modifier = Modifier.height(20.dp))
            if (keyMissing) {
                IssueBanner(
                    title = "ไม่พบกุญแจนี้ในเครื่อง",
                    message = "กระเป๋านี้ดูยอดและรับเงินได้เท่านั้น · นำเข้า 24 คำเดิมเข้าคลังกุญแจเพื่อส่งเงิน",
                    tag = "missing_key_banner",
                )
                Spacer(modifier = Modifier.height(16.dp))
            }
            SendFormFields(draft, entry, quote, wallet.balanceKnown, wallet.spendableSats, issue, enter, onScan = if (cameraAvailable) ({ scanning = true }) else null)
            when (issue) {
                SendIssue.InvalidAddress -> {
                    Spacer(modifier = Modifier.height(20.dp))
                    IssuePanel("INVALID ADDRESS", invalidAddressLine(canScan = cameraAvailable))
                }
                SendIssue.BalanceUnavailable -> {
                    Spacer(modifier = Modifier.height(20.dp))
                    IssuePanel("BALANCE UNAVAILABLE", "ยังดึงยอดคงเหลือไม่ได้ จึงยังส่งไม่ได้ กลับไปหน้าแรกแล้วลองใหม่")
                }
                SendIssue.PaymentUnconfirmed -> {
                    Spacer(modifier = Modifier.height(20.dp))
                    IssuePanel("PAYMENT UNCONFIRMED", "การส่งครั้งก่อนยังยืนยันไม่ได้ รอสักครู่ แล้วเปิดหน้าแรกเพื่อตรวจยอดก่อนส่งอีกครั้ง")
                    unconfirmed(quote)
                }
                is SendIssue.Insufficient -> {
                    Spacer(modifier = Modifier.height(20.dp))
                    IssuePanel("INSUFFICIENT FUNDS", "ยอดไม่พอ — ขาดอีก ${amountText(issue.missingSats, LocalBtcUnit.current)} (รวมค่าธรรมเนียม) ลดจำนวน หรือกดส่งทั้งหมด")
                }
                null -> Unit
            }
            // Outside the panel, which leaves with the guard the repost settled.
            reposted()
        }
    }
}

/**
 * The middle that Penpot 4.4 and 5.1 draw alike: the address field, the amount card, the network fee's label, its three tiles and the
 * fallback line. [known] says the balance could be read, and [spendableSats] is what a payment can spend, as the caption, ส่งทั้งหมด and a
 * tier pick read it. The tags are S4's on both screens, which their screen tags tell apart.
 */
@Composable
internal fun SendFormFields(
    draft: SendDraft,
    entry: AmountEntry,
    quote: FiatQuote?,
    known: Boolean,
    spendableSats: Long,
    issue: SendIssue?,
    enter: (String) -> Unit,
    onScan: (() -> Unit)?,
) {
    DestinationField(draft, invalid = issue == SendIssue.InvalidAddress, enter, onScan = onScan)
    Spacer(modifier = Modifier.height(14.dp))
    AmountCard(known, spendableSats, entry, quote, short = issue is SendIssue.Insufficient)
    Spacer(modifier = Modifier.height(20.dp))
    Text("ค่าธรรมเนียมเครือข่าย", color = MbNavyInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, lineHeight = 18.sp)
    Spacer(modifier = Modifier.height(10.dp))
    // Every tile takes the tallest one's height, so a font that draws taller lines grows all three alike.
    Row(modifier = Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        (draft.tiers ?: LiveFeeTiers.DEFAULT).tiles(draft.typicalVsize).forEach { tile ->
            FeeCard(tile, selected = tile.tier == draft.tier, quote, modifier = Modifier.weight(1f)) { entry.chooseTier(tile.tier, spendableSats) }
        }
    }
    if (draft.tiers?.live == false) {
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            "ใช้ค่าธรรมเนียมโดยประมาณ เพราะดึงค่าจริงไม่ได้",
            color = MbSlate,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            lineHeight = 15.sp,
            modifier = Modifier.testTag("fee_fallback"),
        )
    }
}

/** The address field with its chips. The board puts the 32 x 30 scan chip left of วาง; a null [onScan] (no camera) leaves it out. */
@Composable
private fun DestinationField(draft: SendDraft, invalid: Boolean, enter: (String) -> Unit, onScan: (() -> Unit)?) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val shape = RoundedCornerShape(18.dp)
    val ink = if (invalid) MbEyebrow else MbNavyInk
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(76.dp)
            .clip(shape)
            .background(MbWhite)
            .border(if (invalid) 1.5.dp else 1.dp, if (invalid) MbBtcOrange else MbBorder, shape)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = if (invalid) "ที่อยู่ไม่ถูกต้อง" else "ส่งไปที่",
                color = if (invalid) MbEyebrow else MbSlate,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                lineHeight = 16.sp,
            )
            Spacer(modifier = Modifier.height(8.dp))
            BasicTextField(
                value = draft.destination,
                onValueChange = enter,
                textStyle = TextStyle(color = ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, lineHeight = 20.sp),
                maxLines = 2,
                decorationBox = { inner ->
                    Box {
                        if (draft.destination.isEmpty()) {
                            Text(if (onScan != null) "กรอกหรือสแกนที่อยู่ปลายทาง" else "กรอกที่อยู่ปลายทาง", color = Placeholder, fontSize = 15.5.sp, lineHeight = 20.sp)
                        }
                        inner()
                    }
                },
                modifier = Modifier.fillMaxWidth().keepsKeyboard().testTag("s4_address"),
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        if (onScan != null) {
            Box(
                modifier = Modifier
                    .size(width = 32.dp, height = 30.dp)
                    .clip(CircleShape)
                    .background(MbChip)
                    .clickable(role = Role.Button, onClick = onScan)
                    .testTag("s4_scan"),
                contentAlignment = Alignment.Center,
            ) {
                Box(modifier = Modifier.size(14.dp).border(1.5.dp, MbNavy, RoundedCornerShape(3.dp)), contentAlignment = Alignment.Center) {
                    Box(modifier = Modifier.size(5.dp).background(MbNavy))
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
        }
        Text(
            text = "วาง",
            color = MbNavy,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier
                .clip(CircleShape)
                .background(MbChip)
                .clickable(role = Role.Button) { scope.launch { clipboard.getClipEntry()?.plainText()?.let(enter) } }
                .padding(horizontal = 16.dp, vertical = 6.dp)
                .testTag("s4_paste"),
        )
    }
}

@Composable
private fun AmountCard(known: Boolean, spendableSats: Long, entry: AmountEntry, quote: FiatQuote?, short: Boolean) {
    val shape = RoundedCornerShape(22.dp)
    val amount = TextStyle(color = MbNavyInk, fontSize = 44.sp, fontWeight = FontWeight.Bold, fontFamily = amountFontFamily(), lineHeight = 56.sp)
    val coin = LocalBtcUnit.current
    val baht = entry.inBaht(quote)
    val grouped = baht || coin == BtcUnit.Sat
    val text = entry.fieldText(quote, coin)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(168.dp)
            .clip(shape)
            .background(MbWhite)
            .border(if (short) 1.5.dp else 1.dp, if (short) MbBtcOrange else MbBorder, shape),
    ) {
        Column(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
            Spacer(modifier = Modifier.height(14.dp))
            Text("จำนวน", color = MbSlate, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, lineHeight = 16.sp)
            Spacer(modifier = Modifier.height(6.dp))
            val measurer = rememberTextMeasurer()
            val label = if (baht) "THB" else coin.label
            val labelStyle = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold, lineHeight = 22.sp)
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            // 44 sp while the figure fits beside its unit; past that it shrinks to fit, down to 14 sp.
            val shown = if (text.isEmpty()) (if (grouped) "0" else "0.0000") else if (grouped) groupDigits(text) else text
            val room = constraints.maxWidth - measurer.measure(label, labelStyle).size.width - with(LocalDensity.current) { 14.dp.roundToPx() }
            val full = measurer.measure(shown, amount).size.width
            val fitted = if (full <= room) amount else amount.copy(fontSize = (44f * room / full).coerceAtLeast(14f).sp)
            Row(verticalAlignment = Alignment.Bottom) {
                BasicTextField(
                    value = text,
                    onValueChange = { if (baht) entry.typeBaht(it, quote) else if (grouped) entry.typeSats(it) else entry.typeBtc(it) },
                    textStyle = fitted,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = if (grouped) KeyboardType.Number else KeyboardType.Decimal),
                    visualTransformation = if (grouped) ThousandsTransformation else VisualTransformation.None,
                    decorationBox = { inner ->
                        Box {
                            if (text.isEmpty()) Text(if (grouped) "0" else "0.0000", style = fitted.copy(color = Placeholder))
                            inner()
                        }
                    },
                    modifier = Modifier.width(IntrinsicSize.Min).widthIn(min = 40.dp).keepsKeyboard().testTag("s4_amount"),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(label, style = labelStyle, color = MbSlate, maxLines = 1, softWrap = false, modifier = Modifier.padding(bottom = 12.dp))
            }
            }
            // The other unit's line has its room even when it shows nothing, so the divider keeps its place.
            Box(modifier = Modifier.fillMaxWidth().height(36.dp)) {
                entry.otherLine(quote, coin)?.let {
                    Text(it, color = MbEyebrow, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, lineHeight = 18.sp, modifier = Modifier.padding(top = 4.dp).testTag("s4_fiat"))
                }
            }
            Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(MbBorder))
            Spacer(modifier = Modifier.height(11.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    text = (if (known) entry.caption(spendableSats, quote, coin) else "ใช้ได้ —") + if (short) " · ไม่พอ" else "",
                    color = if (short) MbEyebrow else MbBody,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    lineHeight = 17.sp,
                    modifier = Modifier.testTag("s4_available"),
                )
                Text(
                    text = "ส่งทั้งหมด",
                    color = MbNavy,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold,
                    lineHeight = 17.sp,
                    modifier = Modifier.clickable(role = Role.Button) { entry.sendAll(spendableSats) }.testTag("s4_send_all"),
                )
            }
        }
        if (quote != null) {
            UnitToggle(baht, coin, onPick = { entry.pickUnit(it, quote) }, modifier = Modifier.align(Alignment.TopEnd).padding(top = 14.dp, end = 16.dp))
        }
    }
}

/** The BTC / ฿ switch in the amount card's corner, "sat / ฿" in sat mode, drawn to the boards' 70 x 30 pill with a white 34 x 24 pill behind the chosen unit. */
@Composable
private fun UnitToggle(baht: Boolean, coin: BtcUnit, onPick: (AmountUnit) -> Unit, modifier: Modifier) {
    Box(modifier = modifier.size(width = 70.dp, height = 30.dp).clip(CircleShape).background(MbChip)) {
        Box(
            modifier = Modifier
                .offset(x = if (baht) 33.dp else 3.dp, y = 3.dp)
                .size(width = 34.dp, height = 24.dp)
                .clip(CircleShape)
                .background(MbWhite),
        )
        UnitSegment(coin.label, active = !baht, start = 5.dp, tag = "s4_unit_btc") { onPick(AmountUnit.Btc) }
        UnitSegment("฿", active = baht, start = 35.dp, tag = "s4_unit_thb") { onPick(AmountUnit.Thb) }
    }
}

@Composable
private fun UnitSegment(label: String, active: Boolean, start: Dp, tag: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .offset(x = start)
            .size(30.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (active) MbNavy else MbSlate, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** Shows the baht field's bare digits with a comma every three places. The field keeps the digits, so typing and backspace work on what was typed. */
private object ThousandsTransformation : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val shown = groupDigits(text.text)
        return TransformedText(
            AnnotatedString(shown),
            object : OffsetMapping {
                override fun originalToTransformed(offset: Int) = caretInGrouped(shown, offset)
                override fun transformedToOriginal(offset: Int) = caretInDigits(shown, offset)
            },
        )
    }
}

/** Where a caret after [digitsBefore] digits sits in [grouped], after a comma that follows them. */
internal fun caretInGrouped(grouped: String, digitsBefore: Int): Int {
    var seen = 0
    var at = 0
    while (at < grouped.length && seen < digitsBefore) {
        if (grouped[at] != ',') seen++
        at++
    }
    return if (at < grouped.length && grouped[at] == ',') at + 1 else at
}

/** How many digits lie before the caret at [offset] in a grouped text. */
internal fun caretInDigits(grouped: String, offset: Int): Int = offset - grouped.take(offset).count { it == ',' }

@Composable
private fun FeeCard(tile: FeeTile, selected: Boolean, quote: FiatQuote?, modifier: Modifier, onClick: () -> Unit) {
    val tier = tile.tier
    val shape = RoundedCornerShape(16.dp)
    Column(
        // Penpot 4.3's tile is 96 high with these gaps. A taller font or larger system text grows it instead of cutting off the sat/vB line.
        modifier = modifier
            .fillMaxHeight()
            .heightIn(min = 96.dp)
            .clip(shape)
            .background(if (selected) SelectedFee else MbWhite)
            .border(if (selected) 2.dp else 1.dp, if (selected) MbBtcOrange else MbBorder, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .testTag("fee_" + tier.name.lowercase()),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(modifier = Modifier.height(12.dp))
        Text(tier.label, color = MbNavyInk, fontSize = 14.sp, fontWeight = FontWeight.Bold, lineHeight = 19.sp)
        Text(tier.eta, color = MbBody, fontSize = 11.5.sp, fontWeight = FontWeight.Medium, lineHeight = 15.sp)
        Spacer(modifier = Modifier.height(8.dp))
        Text(bahtText(tile.feeSats, quote) ?: "${thousands(tile.feeSats)} sat", color = if (selected) MbEyebrow else MbNavyInk, fontSize = 15.sp, fontWeight = FontWeight.Bold, lineHeight = 20.sp)
        Text("${tile.satPerVb} sat/vB", color = MbSlate, fontSize = 10.5.sp, fontWeight = FontWeight.Medium, lineHeight = 14.sp)
        Spacer(modifier = Modifier.height(3.dp))
    }
}

/** Penpot 5.1.4's line under an address that is not a Bitcoin address. A phone without a camera has no scan button, so scanning is not offered. */
internal fun invalidAddressLine(canScan: Boolean) = "ที่อยู่ไม่ถูกต้อง — ตรวจตัวอักษรและเครือข่าย (รองรับ Bitcoin เท่านั้น) แล้ว" + if (canScan) "วางหรือสแกนใหม่" else "วางใหม่"

@Composable
internal fun IssuePanel(label: String, message: String) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MbWhite)
            .border(1.dp, MbBorder, shape)
            .padding(16.dp),
    ) {
        Text(label, color = MbEyebrow, fontSize = 11.sp, fontWeight = FontWeight.Bold, lineHeight = 15.sp)
        Spacer(modifier = Modifier.height(6.dp))
        Text(message, color = MbNavyInk, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.testTag("send_issue"))
    }
}

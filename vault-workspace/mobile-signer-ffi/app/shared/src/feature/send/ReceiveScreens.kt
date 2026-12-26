package com.mebit.app.feature.send

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mebit.app.QrCode
import com.mebit.app.data.CreatedVault
import com.mebit.app.data.HomeSource
import com.mebit.app.data.OnboardingSession
import com.mebit.app.data.PhoneSingleSigChain
import com.mebit.app.data.QuoteCache
import com.mebit.app.data.WalletMode
import com.mebit.app.imageOfCard
import com.mebit.app.rememberCopier
import com.mebit.app.rememberSharer
import com.mebit.app.resources.Res
import com.mebit.app.resources.ic_bitcoin
import com.mebit.app.resources.ic_triangle_alert
import com.mebit.app.resources.ic_warning
import com.mebit.app.resources.mebit_logo_on_navy
import com.mebit.app.resources.mebit_logo_on_light
import com.mebit.app.ui.components.BottomActions
import com.mebit.app.ui.components.CoverableSheet
import com.mebit.app.ui.components.MebitScreen
import com.mebit.app.ui.components.PrimaryCta
import com.mebit.app.ui.components.rememberFullSheetState
import com.mebit.app.ui.theme.MbBody
import com.mebit.app.ui.theme.MbBorder
import com.mebit.app.ui.theme.MbEyebrow
import com.mebit.app.ui.theme.MbChip
import com.mebit.app.ui.theme.MbIconWash
import com.mebit.app.ui.theme.MbNavy
import com.mebit.app.ui.theme.MbNavyInk
import com.mebit.app.ui.theme.MbPage
import com.mebit.app.ui.theme.MbWhite
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.painterResource

private val AddressGoldInk = Color(0xFFC2700F)
private val Grabber = Color(0xFFC9CFD8)
private val SharePictureBadge = Color(0xFFEDF4FA)
private val ShareMuted = Color(0xFF687586)
private val ShareCardFill = Color(0xFFF6F8FA)
private val ShareTileFill = Color(0xFFEAF1F5)
private val SheetHandle = Color(0xFFD7DEE5)
// The theme has no red; these are the no-key banner's tint and ink from the chosen design (A).
private val NoKeyTint = Color(0xFFFCE8E6)
private val NoKeyInk = Color(0xFFA4231B)

@Composable
fun S2ReceiveBackupGateScreen(
    wallet: PhoneSingleSigChain,
    keySession: OnboardingSession,
    quotes: QuoteCache,
    onBackedUp: () -> Unit,
    onGoBackup: () -> Unit,
    onBack: (() -> Unit)?,
    onOpenCatalog: () -> Unit,
) {
    LaunchedEffect(keySession.backupConfirmed) { if (keySession.backupConfirmed) onBackedUp() }
    ReceiveBackupGateLayout(
        onGoBackup = onGoBackup,
        onBack = onBack,
        behind = {
            PhoneSingleSigHome(wallet, quotes, onReceive = {}, onSend = {}, onHistory = {}, onOpenTx = {}, onOpenCatalog = {}, onClose = onBack ?: {}, tag = "s2_home_behind")
        },
    )
}

@Composable
private fun ReceiveBackupGateLayout(
    onGoBackup: () -> Unit,
    onBack: (() -> Unit)?,
    behind: @Composable () -> Unit,
) {
    Box(modifier = Modifier.fillMaxSize().testTag("screen_send/s2")) {
        // The scrim covers the home's X, so only Android Back reaches its onClose, and Back then closes the sheet as ยกเลิก does.
        behind()
        // The scrim swallows every tap, and a tap on it closes the sheet like the cancel link does.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MbNavyInk.copy(alpha = 0.5f))
                .pointerInput(Unit) { detectTapGestures { onBack?.invoke() } },
        )
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(404.dp)
                .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                .background(MbWhite)
                .pointerInput(Unit) { detectTapGestures { } }
                .padding(horizontal = 20.dp),
        ) {
            Box(modifier = Modifier.padding(top = 10.dp).align(Alignment.CenterHorizontally).size(width = 40.dp, height = 5.dp).background(Grabber, CircleShape))
            Spacer(modifier = Modifier.height(21.dp))
            Box(modifier = Modifier.size(56.dp).clip(RoundedCornerShape(18.dp)).background(MbChip), contentAlignment = Alignment.Center) {
                Box(modifier = Modifier.size(width = 22.dp, height = 26.dp).border(2.dp, AddressGoldInk, RoundedCornerShape(4.dp)))
            }
            Spacer(modifier = Modifier.height(16.dp))
            Text("สำรองกุญแจก่อนรับเงิน", color = MbNavyInk, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, lineHeight = 29.sp)
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = "ถ้าเครื่องหายตอนยังไม่ได้สำรอง เงินที่รับเข้ามาจะหายไปด้วย และ mebit กู้ให้ไม่ได้ จด 24 คำลงกระดาษ ใช้เวลาราว 5 นาที",
                color = MbBody,
                fontSize = 14.sp,
                lineHeight = 20.sp,
            )
            Spacer(modifier = Modifier.weight(1f))
            BottomActions("สำรองตอนนี้", "cta_s2_backup", onGoBackup, "ยกเลิก", "cta_s2_cancel", onBack, linkColor = MbBody)
            // The sheet runs to the screen edge: clear the home indicator and the usual 16 dp.
            Spacer(modifier = Modifier.height(50.dp))
        }
    }
}

/**
 * Penpot 4.9 Receive. The address is the first one the chain has not used, so it changes after money arrives at it (C6, see
 * open item 60). It sits on the board's branded card ([ReceiveCard]). Left out: the logo over the QR (it would cover data
 * modules, and each one spends error correction). A wallet whose balance could not be fetched keeps QR and share, because its
 * address is derived from the key offline, and the wallet still sees and spends it. With no address at all, QR, share and copy are
 * off. แชร์ opens Penpot's "4.3 Share Choice" sheet: the address as text, or the same card as a picture (4.9.2), so a friend can scan
 * it and check the address by eye.
 */
@Composable
fun S3ReceiveScreen(
    wallet: HomeSource,
    walletName: String,
    onSend: () -> Unit,
    onBack: (() -> Unit)?,
    onOpenCatalog: () -> Unit,
    tag: String = "screen_send/s3",
    // Set only when the wallet's phone key is gone: the page then warns that money received cannot be spent and offers the import.
    onImportKey: (() -> Unit)? = null,
    keyUnopened: Boolean = false,
) {
    // Receive opens from the wallet picker too, before any page read this wallet.
    LaunchedEffect(wallet) { if (wallet.mode == WalletMode.Demo) wallet.refresh() }
    ReceiveLayout(
        eyebrow = "RECEIVE · $walletName",
        tag = tag,
        address = wallet.receiveAddress,
        addressIsReal = wallet.addressIsReal,
        fromLastSync = wallet.mode == WalletMode.Unavailable && wallet.addressIsReal,
        onSend = onSend,
        onBack = onBack,
        onOpenCatalog = onOpenCatalog,
        onImportKey = onImportKey,
        keyUnopened = keyUnopened,
    )
}

/**
 * Penpot 4.3.1 Receive for one vault: the QR and text of [address], its next unused receive address, null until the scan gave one. The board's
 * fresh-address line is left out, and a vault with a stand-in key gets no QR.
 */
@Composable
fun VaultReceiveScreen(
    vault: CreatedVault?,
    address: String?,
    fromLastSync: Boolean,
    onSend: () -> Unit,
    onBack: (() -> Unit)?,
    onOpenCatalog: () -> Unit,
) {
    if (vault == null) {
        MebitScreen(eyebrow = "RECEIVE · WALLET", title = null, onBack = onBack, onOpenCatalog = onOpenCatalog, tag = "screen_vaults/receive") {
            Text("ยังไม่มี Wallet · สร้างก่อน", color = MaterialTheme.colorScheme.error)
        }
        return
    }
    ReceiveLayout(
        eyebrow = "RECEIVE · ${vault.name}",
        tag = "screen_vaults/receive",
        address = address.orEmpty(),
        addressIsReal = !vault.hasMockKey && address != null,
        fromLastSync = fromLastSync && address != null,
        onSend = onSend,
        onBack = onBack,
        onOpenCatalog = onOpenCatalog,
    )
}

@Composable
private fun ReceiveLayout(
    eyebrow: String,
    tag: String,
    address: String,
    addressIsReal: Boolean,
    // No host answered, so the address is the one the last sync handed out, which someone may have paid since.
    fromLastSync: Boolean = false,
    onSend: () -> Unit,
    onBack: (() -> Unit)?,
    onOpenCatalog: () -> Unit,
    onImportKey: (() -> Unit)? = null,
    keyUnopened: Boolean = false,
) {
    val sharer = rememberSharer()
    val scope = rememberCoroutineScope()
    val pictureLayer = rememberGraphicsLayer()
    val frame = rememberGraphicsLayer()
    var choosing by remember { mutableStateOf(false) }
    val copier = rememberCopier()
    val copyLabel = if (copier.copied == address) "คัดลอกแล้ว" else "คัดลอกที่อยู่"
    val copy = { copier.copy(address) }
    val share = { send: suspend () -> Unit ->
        choosing = false
        scope.launch {
            // shortcut: a share that fails does nothing, because the board has no error for it and a crash on a tap is worse. Add one when it does.
            try {
                send()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
    }
    MebitScreen(
        eyebrow = eyebrow,
        title = null,
        onBack = onBack,
        onOpenCatalog = onOpenCatalog,
        tag = tag,
        bottom = {
            Spacer(modifier = Modifier.height(12.dp))
            if (addressIsReal) {
                Row(modifier = Modifier.fillMaxWidth()) {
                    Box(modifier = Modifier.weight(1f)) {
                        PrimaryCta(label = copyLabel, tag = "cta_s3_copy", onClick = copy, height = 52.dp)
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(52.dp)
                            .clip(CircleShape)
                            .background(MbWhite)
                            .border(1.5.dp, MbNavy, CircleShape)
                            .clickable(role = Role.Button) { choosing = true }
                            .testTag("cta_s3_share"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("แชร์", color = MbNavy, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                // 24 dp, as under the sign pages' buttons, so the page fits an 852 pt iPhone with a 62-character address.
                Spacer(modifier = Modifier.height(24.dp))
            } else {
                PrimaryCta(label = copyLabel, tag = "cta_s3_copy", onClick = copy, enabled = address.isNotEmpty())
                Spacer(modifier = Modifier.height(38.dp))
            }
        },
    ) {
        ReceiveSendSwitch(sendSelected = false, onReceive = {}, onSend = onSend)
        Spacer(modifier = Modifier.height(12.dp))
        if (onImportKey != null || keyUnopened) {
            NoKeyBanner(keyUnopened, onImportKey)
            Spacer(modifier = Modifier.height(12.dp))
        }
        if (addressIsReal) {
            ReceiveCard(address, Modifier.fillMaxWidth())
        } else {
            val card = RoundedCornerShape(24.dp)
            Box(
                modifier = Modifier.fillMaxWidth().shadow(4.dp, card, clip = false).clip(card).background(MbWhite).border(1.dp, MbBorder, card).padding(horizontal = 32.dp, vertical = 28.dp),
                contentAlignment = Alignment.Center,
            ) {
                ReceiveAddress(address)
            }
        }
        if (fromLastSync) {
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                "ออฟไลน์ · ที่อยู่นี้มาจากการซิงก์ครั้งล่าสุด อาจมีคนโอนเข้ามาแล้ว ต่อเน็ตแล้วรีเฟรชก่อนแชร์",
                color = MbEyebrow,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().testTag("offline_address_note"),
            )
        }
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth().height(64.dp).clip(RoundedCornerShape(16.dp)).background(MbIconWash).padding(horizontal = 16.dp).testTag("network_warning"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Image(painterResource(Res.drawable.ic_warning), contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(14.dp))
            Column {
                Text("เลือกเครือข่าย Bitcoin (BTC) เท่านั้น", color = MbNavyInk, fontSize = 13.5.sp, fontWeight = FontWeight.Bold, lineHeight = 18.sp)
                Spacer(modifier = Modifier.height(4.8.dp))
                Text("ถ้าเลือก BEP20 หรือ ERC20 เหรียญจะไม่เข้ากระเป๋านี้", color = MbEyebrow, fontSize = 12.sp, fontWeight = FontWeight.Medium, lineHeight = 15.sp)
            }
        }
        if (addressIsReal) SharePicture(address, pictureLayer)
    }
    if (choosing) {
        ShareChoiceSheet(
            onDismiss = { choosing = false },
            onAddress = { share { sharer.text(address) } },
            onQr = { share { sharer.imageOfCard(pictureLayer, frame, MbPage, "mebit-receive-" + address.takeLast(8)) } },
        )
    }
}

/**
 * Receive for a wallet whose phone key was deleted, or may be one this run could not open ([unopened]): the address still takes money, but
 * nothing on this phone can spend it now. The backup gate cannot speak for a key that did not open, so the line does. No link while the
 * key may open at the next launch, because an import is refused until then.
 */
@Composable
private fun NoKeyBanner(unopened: Boolean, onImportKey: (() -> Unit)?) {
    Row(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(NoKeyTint).padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = if (onImportKey == null) 14.dp else 0.dp).testTag(if (unopened) "receive_unopened_key" else "receive_no_key"),
    ) {
        Image(
            painterResource(Res.drawable.ic_triangle_alert),
            contentDescription = null,
            colorFilter = ColorFilter.tint(NoKeyInk),
            modifier = Modifier.padding(top = 1.dp).size(18.dp),
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column {
            Text(if (unopened) "เปิดกุญแจไม่ได้" else "ไม่มีกุญแจของ Wallet นี้ในเครื่องแล้ว", color = NoKeyInk, fontSize = 13.5.sp, fontWeight = FontWeight.Bold, lineHeight = 18.sp)
            if (unopened) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    if (onImportKey == null) "ปิดแล้วเปิดแอปใหม่ก่อนรับเงิน" else "ถ้าไม่มี 24 คำ อย่ารับเงิน",
                    color = NoKeyInk,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
            }
            if (onImportKey != null) Box(
                modifier = Modifier.heightIn(min = 44.dp).clickable(role = Role.Button, onClick = onImportKey).testTag("cta_receive_import_key"),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text("นำเข้ากุญแจ ›", color = NoKeyInk, fontSize = 13.5.sp, fontWeight = FontWeight.Bold, lineHeight = 18.sp)
            }
        }
    }
}

/** Penpot 4.3 Share Choice: what to send, the address as text or the QR as a picture. Tapping the scrim, dragging down or going back shares nothing. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShareChoiceSheet(onDismiss: () -> Unit, onAddress: () -> Unit, onQr: () -> Unit) {
    CoverableSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberFullSheetState(),
        containerColor = MbWhite,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        scrimColor = MbNavyInk.copy(alpha = 0.33f),
        dragHandle = null,
        modifier = Modifier.testTag("sheet_share_choice"),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
            Box(modifier = Modifier.padding(top = 12.dp).align(Alignment.CenterHorizontally).size(width = 50.dp, height = 4.dp).background(SheetHandle, RoundedCornerShape(2.dp)))
            Spacer(modifier = Modifier.height(8.dp))
            Text("แชร์อะไรดี?", color = MbNavy, fontSize = 18.sp, fontWeight = FontWeight.Bold, lineHeight = 24.3.sp)
            Spacer(modifier = Modifier.height(3.7.dp))
            Text("เลือกสิ่งที่ต้องการส่งต่อ", color = ShareMuted, fontSize = 12.sp, lineHeight = 16.2.sp)
            Spacer(modifier = Modifier.height(9.8.dp))
            ShareOption("Aa", 12.sp, "Address", "แชร์เป็นข้อความ", "cta_s3_share_text", onAddress)
            Spacer(modifier = Modifier.height(10.dp))
            ShareOption("QR", 10.sp, "QR Code", "แชร์เป็นรูปภาพ", "cta_s3_share_qr", onQr)
            // The board's 90 dp below the cards includes the 34 pt home indicator, which the sheet's own insets clear.
            Spacer(modifier = Modifier.height(56.dp))
        }
    }
}

@Composable
private fun ShareOption(tile: String, tileSize: TextUnit, title: String, detail: String, tag: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(64.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(ShareCardFill)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(ShareTileFill).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
            Text(tile, color = MbNavy, fontSize = tileSize, fontWeight = FontWeight.Bold)
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column {
            Text(title, color = MbNavyInk, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, lineHeight = 18.9.sp)
            Spacer(modifier = Modifier.height(6.dp))
            Text(detail, color = ShareMuted, fontSize = 11.5.sp, lineHeight = 15.5.sp)
        }
    }
}

@Composable
private fun ReceiveAddress(address: String) {
    Text(
        text = groupedFull(address),
        color = MbNavyInk,
        fontSize = 17.sp,
        fontWeight = FontWeight.SemiBold,
        lineHeight = 24.sp,
        textAlign = TextAlign.Center,
        modifier = Modifier.testTag("ss_receive_address"),
    )
}

/**
 * Penpot 4.9's receive card: the navy band with the mebit logo, the Bitcoin badge, the QR, the call to scan, the whole address and
 * the network footer, with the board's sizes for its 362 dp width and its gaps tightened so Receive fits an 852 pt iPhone. 4.9.2
 * shares the same card as a picture ([SharePicture]).
 */
@Composable
private fun ReceiveCard(address: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier.clip(RoundedCornerShape(24.dp)).background(MbWhite), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(modifier = Modifier.fillMaxWidth().height(64.dp).background(SlipNavy), contentAlignment = Alignment.Center) {
            Image(painterResource(Res.drawable.mebit_logo_on_navy), contentDescription = null, modifier = Modifier.size(width = 129.dp, height = 34.dp))
        }
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.height(28.dp).background(SharePictureBadge, RoundedCornerShape(14.dp)).padding(start = 8.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Image(painterResource(Res.drawable.ic_bitcoin), contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text("Bitcoin", color = SlipNavy, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
        Spacer(modifier = Modifier.height(12.dp))
        QrCode(
            text = address,
            modifier = Modifier.size(160.dp).semantics { contentDescription = "QR ของที่อยู่รับเงิน" }.testTag("ss_receive_qr"),
            dark = MbNavy,
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = "สแกน QR เพื่อส่ง Bitcoin",
            color = AddressGoldInk,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            lineHeight = 23.sp,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = groupedFull(address, SlipNavy),
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            lineHeight = 22.4.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 28.dp).testTag("ss_receive_address"),
        )
        Spacer(modifier = Modifier.height(14.dp))
        Box(modifier = Modifier.fillMaxWidth().height(2.dp).background(MbNavy))
        Row(modifier = Modifier.fillMaxWidth().height(44.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            Image(painterResource(Res.drawable.mebit_logo_on_light), contentDescription = null, modifier = Modifier.size(width = 69.dp, height = 18.dp))
            Spacer(modifier = Modifier.width(10.dp))
            Text("Bitcoin network only | รับเฉพาะเครือข่าย Bitcoin", color = SlipMuted, fontSize = 11.5.sp, fontWeight = FontWeight.Medium, lineHeight = 15.5.sp)
        }
    }
}

/**
 * Penpot 4.9.2's picture, the card [Sharer.imageOfCard] shares: [ReceiveCard] at the board's 362 dp. It takes no space and is only
 * recorded into [layer], never drawn to the screen.
 */
@Composable
private fun SharePicture(address: String, layer: GraphicsLayer) {
    Box(
        modifier = Modifier
            .layout { measurable, _ ->
                val width = 362.dp.roundToPx()
                val placeable = measurable.measure(Constraints(minWidth = width, maxWidth = width))
                layout(0, 0) { placeable.place(0, 0) }
            }
            .drawWithContent { layer.record { this@drawWithContent.drawContent() } }
            .clearAndSetSemantics {},
    ) {
        ReceiveCard(address, Modifier.fillMaxWidth())
    }
}

/** The whole address in four-letter groups, the second and the last two picked out in gold, as the board has it. */
private fun groupedFull(address: String, ink: Color = MbNavyInk): AnnotatedString = buildAnnotatedString {
    val groups = address.chunked(4)
    groups.forEachIndexed { i, group ->
        if (i > 0) append(' ')
        val gold = i == 1 || i >= groups.size - 2 && groups.size > 4
        withStyle(SpanStyle(color = if (gold) AddressGoldInk else ink)) { append(group) }
    }
}

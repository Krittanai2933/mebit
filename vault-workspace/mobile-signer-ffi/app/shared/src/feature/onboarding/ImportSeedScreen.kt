package com.mebit.app.feature.onboarding

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mebit.app.CaptureGuard
import com.mebit.app.SecretField
import com.mebit.app.WhenKeyboardRests
import com.mebit.app.data.ImportSeedDraft
import com.mebit.app.data.OnboardingSession
import com.mebit.app.data.POPOVER_ROW
import com.mebit.app.data.PassphraseField
import com.mebit.app.data.SaveState
import com.mebit.app.data.SEED_CARD_HEIGHT
import com.mebit.app.data.SEED_CARD_PAD
import com.mebit.app.data.SEED_ROWS
import com.mebit.app.data.SEED_ROW_PITCH
import com.mebit.app.data.SEED_SLOT
import com.mebit.app.data.SeedStatus
import com.mebit.app.data.SuggestionWindow
import com.mebit.app.data.popoverPlacement
import com.mebit.app.data.suggestionWindow
import com.mebit.app.hideWhen
import com.mebit.app.rememberCaptureGuard
import com.mebit.app.resources.Res
import com.mebit.app.resources.ic_check
import com.mebit.app.resources.ic_eye
import com.mebit.app.resources.ic_eye_off
import com.mebit.app.resources.ic_warning
import com.mebit.app.ui.components.CoverableSheet
import com.mebit.app.ui.components.MebitScreen
import com.mebit.app.ui.components.PrimaryCta
import com.mebit.app.ui.components.SheetColumn
import com.mebit.app.ui.components.rememberFullSheetState
import com.mebit.app.ui.theme.MbBody
import com.mebit.app.ui.theme.MbBorder
import com.mebit.app.ui.theme.MbEyebrow
import com.mebit.app.ui.theme.MbGreenWash
import com.mebit.app.ui.theme.MbIconWash
import com.mebit.app.ui.theme.MbNavy
import com.mebit.app.ui.theme.MbNavyInk
import com.mebit.app.ui.theme.MbPage
import com.mebit.app.ui.theme.MbPick
import com.mebit.app.ui.theme.MbSlate
import com.mebit.app.ui.theme.MbWhite
import com.mebit.app.ui.theme.amountFontFamily
import com.mebit.ffi.signer.hotAccountPath
import org.jetbrains.compose.resources.painterResource

// Penpot Organize > 1B.1 to 1B.4.5. The card's geometry is in SeedPopover.kt, next to the popover rules that use it.
private const val LAST_SLOT = 23

private enum class ImportSheet { Passphrase }

/** [draft] belongs to the caller, so the words and the passphrase outlive the detour to Address Type and back. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportSeedScreen(
    session: OnboardingSession,
    draft: ImportSeedDraft,
    onRestored: () -> Unit,
    onBack: (() -> Unit)?,
    onOpenCatalog: () -> Unit,
) {
    val guard = rememberCaptureGuard()
    var engaged by remember { mutableStateOf(false) }
    var taps by remember { mutableIntStateOf(0) }
    var sheet by remember { mutableStateOf<ImportSheet?>(null) }
    var fingerprintCopy by remember { mutableStateOf<FingerprintCopy?>(null) }
    val keyboardUp = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current

    // A half-typed word is not an error while its slot has the keyboard.
    LaunchedEffect(keyboardUp, engaged) { draft.typing = keyboardUp && engaged }
    // After the 24th word the keyboard goes away, so the warning or the button shows.
    LaunchedEffect(draft.committed) {
        if (draft.committed) {
            keyboard?.hide() // on iOS clearing the focus alone leaves the keyboard up
            focusManager.clearFocus(force = true)
        }
    }

    // Back puts the keyboard away and leaves the field its focus. Asking for a focus it still has brings nothing up, so a tap that moves
    // the field asks for the keyboard as well. Not when the keyboard's key changes, on the way to the 24th slot and back: Compose then
    // ends the input session and starts a new one, which brings the keyboard up by itself. A request of ours can part the two. Compose
    // then hides the keyboard for the end and shows it for the start, and Android 11 can finish the hide last.
    fun moveField(move: () -> Unit) {
        val key = slotKey(draft.active)
        move()
        if (!draft.committed && slotKey(draft.active) == key) keyboard?.show()
    }

    fun restore() {
        session.restoreFromWords(draft.words(), draft.passphrase)
        if (session.lastError != null) return
        if (session.saved == SaveState.Staged) {
            fingerprintCopy = if (session.testnetWords) TestnetWordsCopy else ImportFingerprintCopy
        } else {
            onRestored()
        }
    }

    MebitScreen(
        eyebrow = "IMPORT SEED",
        title = "นำเข้า 24 คำ",
        subtitle = "พิมพ์หรือวาง 24 คำตามลำดับ แล้วกู้กุญแจเข้าเครื่องนี้",
        onBack = onBack,
        onOpenCatalog = onOpenCatalog,
        tag = "screen_onboarding/import-seed",
        bottom = {
            // While words are typed the grid needs the room. Once the 24th is committed the button is
            // wanted even if the keyboard has not gone away.
            if (keyboardUp && !draft.committed) {
                // The warning under the grid is behind the keyboard, so it shows here while words are typed.
                SeedStatusRow(draft, pinned = true)
            } else {
                Spacer(modifier = Modifier.height(12.dp))
                PrimaryCta("นำเข้ากุญแจ", "cta_import_seed", ::restore, enabled = draft.canImport)
            }
        },
    ) {
        // Penpot sets the grid 59dp under the subtitle (1B.4 y=236); the scaffold leaves 20.
        Spacer(modifier = Modifier.height(39.dp))
        SeedGrid(
            draft, engaged, taps, Modifier.hideWhen(guard),
            onPassphrase = { sheet = ImportSheet.Passphrase },
            onPick = { moveField { draft.accept(it) } },
        ) {
            moveField { draft.focus(it) }
            engaged = true
            taps += 1
        }
        // Boards 1B.4.1 and 1B.4.2 set the warning 8dp under the card.
        Spacer(modifier = Modifier.height(8.dp))
        if (!keyboardUp || draft.committed) SeedStatusRow(draft)
        session.lastError?.let {
            Spacer(modifier = Modifier.height(8.dp))
            Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("error"))
        }
    }

    when (sheet) {
        ImportSheet.Passphrase -> PassphraseSheet(
            initial = draft.passphrase,
            copy = ImportPassphraseCopy,
            guard = guard,
            onUse = {
                draft.passphrase = it
                sheet = null
            },
            onNone = {
                draft.passphrase = ""
                sheet = null
            },
            onDismiss = { sheet = null },
        )
        null -> Unit
    }

    fingerprintCopy?.let { copy ->
        FingerprintSheet(
            session = session,
            copy = copy,
            onConfirm = {
                fingerprintCopy = null
                session.acceptStagedKey()
                if (session.lastError == null) onRestored()
            },
            onReject = {
                fingerprintCopy = null
                session.clear()
            },
        )
    }
}

@Composable
private fun SeedGrid(
    draft: ImportSeedDraft,
    engaged: Boolean,
    taps: Int,
    modifier: Modifier = Modifier,
    onPassphrase: () -> Unit,
    onPick: (String) -> Unit,
    onSlot: (Int) -> Unit,
) {
    // Once the 24th word is accepted nothing is being edited: no active slot, no list, no field.
    val editing = engaged && !draft.committed
    val window = suggestionWindow(if (editing) draft.dropdown else emptyList())
    val placement = popoverPlacement(draft.active, window.shown.size)
    val slotTop = SEED_CARD_PAD + SEED_ROW_PITCH * (draft.active % SEED_ROWS)
    val focus = remember { FocusRequester() }
    val reveal = remember { BringIntoViewRequester() }
    val density = LocalDensity.current.density

    LaunchedEffect(draft.active, editing, taps) {
        if (editing) runCatching { focus.requestFocus() }
    }
    // Keep the active row and its list above the keyboard.
    val showRow: suspend () -> Unit = {
        if (editing) {
            val top = if (window.shown.isEmpty()) slotTop else minOf(slotTop, placement.top)
            val bottom = maxOf(slotTop + SEED_SLOT, placement.top + POPOVER_ROW * window.shown.size)
            reveal.bringIntoView(Rect(0f, top * density, 1f, bottom * density))
        }
    }
    LaunchedEffect(draft.active, window.shown.size) { showRow() }
    WhenKeyboardRests(showRow)

    // The popover always fits inside the card (popoverPlacement), so its rows are inside the box and can be tapped.
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height((SEED_CARD_HEIGHT + if (draft.passphrase.isNotEmpty()) PASSPHRASE_SET_GROWTH else 0).dp)
            .bringIntoViewRequester(reveal)
            .testTag("seed_grid"),
    ) {
        // The card pads 16dp each side and the three columns are 8dp apart.
        val slotWidth = (maxWidth - 48.dp) / 3
        val columnX = { column: Int -> SEED_CARD_PAD.dp + (slotWidth + 8.dp) * column }
        val card = RoundedCornerShape(20.dp)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .clip(card)
                .background(MbWhite)
                .border(1.dp, MbBorder, card)
                .padding(start = SEED_CARD_PAD.dp, top = SEED_CARD_PAD.dp, end = SEED_CARD_PAD.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                repeat(3) { column ->
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy((SEED_ROW_PITCH - SEED_SLOT).dp)) {
                        repeat(SEED_ROWS) { r ->
                            val i = column * SEED_ROWS + r
                            SeedSlot(
                                number = i + 1,
                                word = draft.slots[i],
                                active = editing && draft.active == i,
                                flagged = draft.flaggedSlot == i,
                                onTap = { onSlot(i) },
                                modifier = Modifier.testTag("seed_slot_$i"),
                            )
                        }
                    }
                }
            }
            // Penpot puts the Passphrase option 15dp under the last row (1B.1 y=549).
            Spacer(modifier = Modifier.height(15.dp))
            PassphraseOption(set = draft.passphrase.isNotEmpty(), onOpen = onPassphrase, onClear = { draft.passphrase = "" })
        }
        if (editing) {
            // One field serves every slot and only moves: the keyboard is never torn down between words.
            SeedInput(
                word = draft.slots[draft.active],
                slot = draft.active,
                taps = taps,
                flagged = draft.flaggedSlot == draft.active,
                focus = focus,
                onEdit = { draft.edit(it) },
                onNext = draft::next,
                onFocused = draft::onFieldFocused,
                modifier = Modifier
                    .offset(x = columnX(draft.active / SEED_ROWS) + WORD_START, y = slotTop.dp)
                    .size(width = slotWidth - WORD_START - 6.dp, height = SEED_SLOT.dp),
            )
        }
        if (window.shown.isNotEmpty()) {
            SeedDropdown(window, onPick, Modifier.offset(x = columnX(placement.column), y = placement.top.dp).width(slotWidth))
        }
    }
}

// Board 1B.4.3 grows the card from 357 to 374 once the passphrase status row (46 tall) replaces the 34 tall option.
private const val PASSPHRASE_SET_GROWTH = 17

/** Board 1B.1's empty Passphrase box, and board 1B.4.3's status row once set: a green check (tap clears), "ตั้งแล้ว", and an edit link. */
@Composable
internal fun PassphraseOption(set: Boolean, onOpen: () -> Unit, onClear: () -> Unit) {
    Row(modifier = Modifier.fillMaxWidth().height(if (set) 46.dp else SEED_SLOT.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            modifier = Modifier
                // The board puts the check 12dp from the card edge, the card content starts at 16dp.
                .offset(x = (-4).dp)
                .height(if (set) 46.dp else SEED_SLOT.dp)
                .toggleable(value = set, role = Role.Checkbox, onValueChange = { if (it) onOpen() else onClear() })
                .testTag("seed_passphrase"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (set) {
                Box(modifier = Modifier.size(26.dp).background(MbGreenWash, CircleShape), contentAlignment = Alignment.Center) {
                    Image(painterResource(Res.drawable.ic_check), contentDescription = null, modifier = Modifier.size(26.dp))
                }
                Spacer(modifier = Modifier.width(12.dp))
                Text("Passphrase · ตั้งแล้ว", color = MbNavyInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            } else {
                // A circle on purpose (user decision), the same shape as the set check, so the row keeps its shape. Board 1B.1 draws a rounded square.
                Box(modifier = Modifier.size(26.dp).background(MbPage, CircleShape))
                Spacer(modifier = Modifier.width(12.dp))
                Text("Passphrase", color = MbNavyInk, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        if (set) {
            Spacer(modifier = Modifier.weight(1f))
            Text(
                "แก้ไข",
                color = MbNavy,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clickable(onClick = onOpen).padding(vertical = 4.dp).testTag("seed_passphrase_edit"),
            )
        }
    }
}

// A slot's word starts after 10dp of padding, a 14dp number and a 6dp gap.
private val WORD_START = 30.dp

// Penpot sets the word at 14.5. It stays at 13.5, set when the app drew Kanit, which is wider, until a phone shows an 8-letter word uncut at 14.5.
private fun wordStyle(ink: Color) = TextStyle(color = ink, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)

@Composable
private fun SeedSlot(
    number: Int,
    word: String,
    active: Boolean,
    flagged: Boolean,
    onTap: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(10.dp)
    val frame = when {
        flagged -> Modifier.border(1.dp, MbEyebrow, shape)
        active -> Modifier.border(1.5.dp, MbNavy, shape)
        else -> Modifier
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(30.dp)
            .clip(shape)
            .background(if (flagged) MbIconWash else if (active) MbWhite else MbPage)
            .then(frame)
            .clickable(onClick = onTap)
            .padding(start = 10.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = number.toString().padStart(2, '0'),
            color = MbSlate,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.width(14.dp),
        )
        Spacer(modifier = Modifier.width(6.dp))
        // The active slot's word is the input on top of it.
        if (!active) Text(text = word, style = wordStyle(if (flagged) MbEyebrow else MbNavyInk), maxLines = 1)
    }
}

/** The keyboard's action key on [slot]. The last slot ends the entry, so its key says Done. */
private fun slotKey(slot: Int) = if (slot == LAST_SLOT) ImeAction.Done else ImeAction.Next

@Composable
private fun SeedInput(
    word: String,
    slot: Int,
    taps: Int,
    flagged: Boolean,
    focus: FocusRequester,
    onEdit: (String) -> Unit,
    onNext: () -> Unit,
    onFocused: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // A slot, or a tap on it, starts with its whole word selected: typing replaces it.
    var value by remember(slot, taps) { mutableStateOf(TextFieldValue(word, TextRange(0, word.length))) }
    // Typing writes the field and the draft in one event, so they only differ here when the draft
    // acted alone (a tapped suggestion on the 24th slot). This is a check, not an effect: an effect
    // would run later with a stale word and overwrite the keystrokes typed in between.
    if (!value.text.equals(word, ignoreCase = true)) value = TextFieldValue(word, TextRange(word.length))
    SecretField(
        value = value,
        onValueChange = {
            // A caret move or a focus change reports the same text: that is not an edit, and it
            // must not end the entry or use up the replace-on-first-key.
            val changed = it.text != value.text
            value = it
            if (changed) onEdit(it.text)
        },
        textStyle = wordStyle(if (flagged) MbEyebrow else MbNavyInk),
        cursorBrush = SolidColor(MbNavy),
        imeAction = slotKey(slot),
        keyboardActions = KeyboardActions(onNext = { onNext() }, onDone = { onNext() }),
        decorationBox = { field ->
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.CenterStart) { field() }
        },
        modifier = modifier
            .focusRequester(focus)
            .onFocusChanged { if (it.isFocused) onFocused() }
            .testTag("seed_input"),
    )
}

@Composable
private fun SeedDropdown(window: SuggestionWindow, onPick: (String) -> Unit, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(10.dp)
    Column(
        modifier = modifier
            .dropShadow(shape, Shadow(radius = 16.dp, color = Color.Black, offset = DpOffset(0.dp, 6.dp), alpha = 0.12f))
            .clip(shape)
            .background(MbWhite)
            .border(1.dp, MbBorder, shape),
    ) {
        window.shown.forEachIndexed { n, word ->
            // The first row is what Next would pick.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(POPOVER_ROW.dp)
                    .background(if (n == 0) MbPick else if (n % 2 == 1) MbPage else MbWhite)
                    .clickable { onPick(word) }
                    .padding(start = 12.dp, end = 10.dp)
                    .testTag("seed_suggestion_$n"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(word, style = wordStyle(MbNavyInk), maxLines = 1, softWrap = false, modifier = Modifier.weight(1f))
                // Matches past the fourth are reached by typing on, so the count is a label and not a row.
                if (n == window.shown.lastIndex && window.more > 0) {
                    Text(
                        "+${window.more}",
                        color = MbSlate,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.testTag("seed_suggestion_more"),
                    )
                }
            }
        }
    }
}

@Composable
private fun SeedStatusRow(draft: ImportSeedDraft, pinned: Boolean = false) {
    val problem = when (draft.status) {
        is SeedStatus.InvalidWord -> "ไม่อยู่ในรายการคำ BIP39 · ตรวจการสะกดแล้วลองใหม่"
        // Penpot 1B.4.6's line. Above the keyboard the 24th word is still being typed, so only the verdict shows there.
        SeedStatus.InvalidChecksum -> if (pinned) "Checksum ไม่ถูกต้อง" else "Checksum ไม่ถูกต้อง · ทุกคำสะกดถูก แต่บางคำหรือลำดับผิด ตรวจทั้ง 24 คำอีกครั้ง"
        else -> null
    }
    val card = RoundedCornerShape(14.dp)
    when {
        problem != null -> Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = if (pinned) 8.dp else 0.dp)
                .clip(card)
                .background(MbIconWash)
                .padding(horizontal = 16.dp, vertical = 13.dp)
                .semantics(mergeDescendants = true) {}
                .testTag("seed_warning"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Image(painterResource(Res.drawable.ic_warning), contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text(problem, color = MbEyebrow, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
        else -> Unit
    }
}

/** What a passphrase sheet says: Import asks for the passphrase of an old wallet, Create sets one for a new wallet (Penpot 1B.4.7 and 1.4.2). */
internal class PassphraseCopy(val body: String, val warning: String, val none: String)

internal val ImportPassphraseCopy = PassphraseCopy(
    body = "ถ้าตอนสร้างกระเป๋าเดิมคุณตั้ง passphrase ไว้ ต้องใส่ให้ตรงทุกตัวอักษร ถ้าไม่ได้ตั้ง กดข้ามได้เลย",
    warning = "ผิดแม้ตัวเดียวจะได้กระเป๋าอีกใบที่ว่างเปล่า · เงินไม่หาย แต่ mebit ตรวจให้ไม่ได้",
    none = "ไม่มี passphrase",
)

/**
 * The passphrase sheet of Import and Create, opened on [initial]. It keeps what is typed and [onUse] reports it: a caller that read
 * each key recomposed its whole screen per key, and fast typing on iOS lost letters.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PassphraseSheet(
    initial: String,
    copy: PassphraseCopy,
    guard: CaptureGuard,
    onUse: (String) -> Unit,
    onNone: () -> Unit,
    onDismiss: () -> Unit,
) {
    val typed = remember { PassphraseField(initial) }
    var reveal by remember { mutableStateOf(false) }
    CoverableSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberFullSheetState(),
        containerColor = MbWhite,
        modifier = Modifier.testTag("sheet_passphrase"),
    ) {
        SheetColumn(Modifier.hideWhen(guard)) {
            Text("Passphrase", color = MbNavyInk, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                copy.body,
                color = MbBody,
                fontSize = 13.sp,
                lineHeight = 19.5.sp,
            )
            Spacer(modifier = Modifier.height(16.dp))
            val field = RoundedCornerShape(16.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .clip(field)
                    .background(MbPage)
                    .border(1.5.dp, MbNavy, field)
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SecretField(
                    value = typed.text,
                    onValueChange = typed::edit,
                    textStyle = TextStyle(color = MbNavyInk, fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                    cursorBrush = SolidColor(MbNavy),
                    visualTransformation = if (reveal) VisualTransformation.None else PasswordVisualTransformation(),
                    imeAction = ImeAction.Done,
                    keyboardActions = KeyboardActions(onDone = { if (typed.text.isNotEmpty()) onUse(typed.text) }),
                    modifier = Modifier.weight(1f).testTag("seed_passphrase_field"),
                )
                Image(
                    painterResource(if (reveal) Res.drawable.ic_eye else Res.drawable.ic_eye_off),
                    contentDescription = if (reveal) "ซ่อน passphrase" else "แสดง passphrase",
                    modifier = Modifier.size(24.dp).clickable { reveal = !reveal }.testTag("seed_passphrase_eye"),
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                "ใส่ได้เฉพาะตัวอักษรอังกฤษ ตัวเลข และสัญลักษณ์",
                color = if (typed.rejected) MbEyebrow else MbBody,
                fontSize = 12.sp,
                fontWeight = FontWeight.Light,
                modifier = Modifier.testTag("seed_passphrase_hint"),
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                copy.warning,
                color = MbEyebrow,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(MbIconWash)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            )
            Spacer(modifier = Modifier.height(16.dp))
            PrimaryCta("ใช้ passphrase นี้", "cta_passphrase_use", { onUse(typed.text) }, enabled = typed.text.isNotEmpty())
            TextButton(
                onClick = onNone,
                contentPadding = PaddingValues(0.dp),
                modifier = Modifier.fillMaxWidth().height(40.dp).testTag("cta_passphrase_none"),
            ) {
                Text(copy.none, color = MbNavy, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

/** What the fingerprint sheet says: Import compares with the old wallet (1B.4.4), Create asks the user to write it down (1.5.4). */
internal class FingerprintCopy(val title: String, val body: String, val ok: String, val reject: String)

internal val ImportFingerprintCopy = FingerprintCopy(
    title = "ตรวจ fingerprint ก่อนไปต่อ",
    body = "เทียบกับกระเป๋าเดิมของคุณ (ถ้ามีค่านี้) ถ้าไม่ตรง แปลว่า passphrase หรือ 24 คำยังไม่ถูก",
    ok = "ตรงกัน · ไปต่อ",
    reject = "ไม่ตรง · แก้ไข",
)

/**
 * The sheet for words that are also this phone's testnet key, shown on mainnet in place of [ImportFingerprintCopy]. Penpot proposal
 * 1B.4.4.1 "Import Seed · same words as testnet · mainnet": the layout of 1B.4.4 with this copy. Awaiting design review.
 */
internal val TestnetWordsCopy = FingerprintCopy(
    title = "คำชุดนี้เคยใช้กับเงินทดสอบในเครื่องนี้",
    body = "คำชุดนี้เคยใช้กับกระเป๋า Testnet ในเครื่องนี้ ใครที่เคยเห็นคำชุดนี้จะเอาเงินจริงในกระเป๋านี้ไปได้ ถ้าจะเก็บเงินจริง ให้สร้างกุญแจใหม่แทน",
    ok = "เข้าใจแล้ว · ใช้คำชุดนี้ต่อ",
    reject = "ไม่ใช้ · กลับไปแก้",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FingerprintSheet(session: OnboardingSession, copy: FingerprintCopy, onConfirm: () -> Unit, onReject: () -> Unit) {
    CoverableSheet(
        onDismissRequest = onReject,
        sheetState = rememberFullSheetState(),
        containerColor = MbWhite,
        modifier = Modifier.testTag("sheet_fingerprint"),
    ) {
        SheetColumn {
            Text(copy.title, color = MbNavyInk, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Spacer(modifier = Modifier.height(14.dp))
            Column(
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(MbPage).padding(vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = session.fingerprint.uppercase(),
                    color = MbNavy,
                    fontSize = 34.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = amountFontFamily(),
                    letterSpacing = 2.sp,
                    modifier = Modifier.testTag("fingerprint"),
                )
                Text(hotAccountPath(session.addressType, session.network), color = MbSlate, fontSize = 12.sp)
            }
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                copy.body,
                color = MbBody,
                fontSize = 13.sp,
                lineHeight = 19.5.sp,
            )
            Spacer(modifier = Modifier.height(16.dp))
            PrimaryCta(copy.ok, "cta_fingerprint_ok", onConfirm)
            TextButton(
                onClick = onReject,
                contentPadding = PaddingValues(0.dp),
                modifier = Modifier.fillMaxWidth().height(40.dp).testTag("cta_fingerprint_reject"),
            ) {
                Text(copy.reject, color = MbNavy, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

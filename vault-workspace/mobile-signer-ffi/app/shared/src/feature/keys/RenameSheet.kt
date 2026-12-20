package com.mebit.app.feature.keys

import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mebit.app.data.NameTarget
import com.mebit.app.data.cutName
import com.mebit.app.resources.Res
import com.mebit.app.resources.ic_pencil
import com.mebit.app.ui.components.CoverableSheet
import com.mebit.app.ui.components.MenuAction
import com.mebit.app.ui.components.PrimaryCta
import com.mebit.app.ui.components.SecondaryCta
import com.mebit.app.ui.components.rememberFullSheetState
import com.mebit.app.ui.theme.MbBody
import com.mebit.app.ui.theme.MbNavy
import com.mebit.app.ui.theme.MbNavyInk
import com.mebit.app.ui.theme.MbPage
import com.mebit.app.ui.theme.MbWhite
import org.jetbrains.compose.resources.painterResource

/** The first item of a key's or a wallet's ⋯ menu, which opens [RenameSheet]. */
internal fun renameAction(id: String, onRename: () -> Unit) = MenuAction("เปลี่ยนชื่อ", "menu_rename_$id", onRename, Res.drawable.ic_pencil)

/** The outlined pill on a created wallet's navy hero that opens [RenameSheet]. */
@Composable
internal fun NamePill(onName: () -> Unit) {
    val pill = RoundedCornerShape(999.dp)
    Row(
        modifier = Modifier
            .heightIn(min = 44.dp)
            .clip(pill)
            .background(MbWhite.copy(alpha = 0.12f))
            .border(1.dp, MbWhite.copy(alpha = 0.28f), pill)
            .clickable(role = Role.Button, onClick = onName)
            .testTag("cta_name_created")
            .padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) { NameLabel(MbWhite) }
}

/** The pencil and "ตั้งชื่อ" in [ink], for a page that says a key or a wallet was created. */
@Composable
internal fun NameLabel(ink: Color) {
    Image(painterResource(Res.drawable.ic_pencil), contentDescription = null, colorFilter = ColorFilter.tint(ink), modifier = Modifier.size(16.dp))
    Spacer(modifier = Modifier.width(8.dp))
    Text("ตั้งชื่อ", color = ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
}

/**
 * The one place a key or a wallet is named, opened from its ⋯ menu and from the page that says it was created. The field starts with
 * [name], and what is typed stays in the sheet, as in the passphrase sheet. [onSave] gives the line that says why a name was not
 * saved, which keeps the sheet open, or null.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RenameSheet(target: NameTarget, name: String, onSave: (String) -> String?, onDismiss: () -> Unit) {
    var typed by remember(target) { mutableStateOf(TextFieldValue(name, TextRange(name.length))) }
    var error by remember(target) { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }
    val isKey = target is NameTarget.Key
    val label = if (isKey) "ชื่อกุญแจ" else "ชื่อ Wallet"
    val save = {
        error = onSave(typed.text)
        if (error == null) onDismiss()
    }
    CoverableSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberFullSheetState(),
        containerColor = MbWhite,
        modifier = Modifier.testTag("sheet_rename"),
    ) {
        LaunchedEffect(Unit) { focus.requestFocus() }
        Column(modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 24.dp).imePadding()) {
            Text(if (isKey) "เปลี่ยนชื่อกุญแจ" else "เปลี่ยนชื่อ Wallet", color = MbNavyInk, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Spacer(modifier = Modifier.height(16.dp))
            Text(label, color = MbBody, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Spacer(modifier = Modifier.height(8.dp))
            val field = RoundedCornerShape(16.dp)
            BasicTextField(
                value = typed,
                onValueChange = { next ->
                    if (next.text != typed.text) error = null
                    // A moved cursor is no edit, so a longer name from a file is cut only once it is changed.
                    typed = if (next.text == typed.text) next else next.copy(text = cutName(next.text))
                },
                singleLine = true,
                textStyle = TextStyle(color = MbNavyInk, fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
                cursorBrush = SolidColor(MbNavy),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (typed.text.isNotBlank()) save() }),
                modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = label }.testTag("rename_field"),
                decorationBox = { inner ->
                    Box(
                        Modifier.fillMaxWidth().height(48.dp).clip(field).background(MbPage).border(1.5.dp, MbNavy, field).padding(horizontal = 16.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) { inner() }
                },
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                if (isKey) "เปลี่ยนแค่ชื่อที่แสดงใน mebit ตัวกุญแจยังเป็นดอกเดิม" else "เปลี่ยนแค่ชื่อที่แสดงใน mebit ที่อยู่และยอดเงินเหมือนเดิม",
                color = MbBody,
                fontSize = 12.sp,
                lineHeight = 17.sp,
            )
            error?.let {
                Spacer(modifier = Modifier.height(8.dp))
                Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.testTag("rename_error"))
            }
            Spacer(modifier = Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.weight(1f)) { SecondaryCta("ยกเลิก", "cta_rename_cancel", onDismiss) }
                Box(Modifier.weight(1f)) { PrimaryCta("บันทึก", "cta_rename_save", save, enabled = typed.text.isNotBlank()) }
            }
        }
    }
}

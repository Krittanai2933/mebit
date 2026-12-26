package com.mebit.app.feature.send

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mebit.app.data.BookSaving
import com.mebit.app.data.KeySourceLabel
import com.mebit.app.data.START_LIST
import com.mebit.app.ui.components.CoverableSheet
import com.mebit.app.ui.components.DeleteItem
import com.mebit.app.ui.components.PrimaryCta
import com.mebit.app.ui.components.SecondaryCta
import com.mebit.app.ui.components.rememberFullSheetState
import com.mebit.app.ui.theme.MbBody
import com.mebit.app.ui.theme.MbIconWash
import com.mebit.app.ui.theme.MbNavyInk
import com.mebit.app.ui.theme.MbWhite
import com.mebit.ffi.signer.WalletKind
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource

/**
 * Pure. A key's item. A phone key goes only once it is saved and its 24 words are [backedUp], since the words are then the only way to
 * bring it back, and the not-backed-up line offers [BACKUP_NOW] to the backup. Any other key stays on its device, so only a book that
 * could not be read holds it back.
 */
internal fun keyDeleteItem(isPhoneKey: Boolean, saved: Boolean, backedUp: Boolean, bookJudged: Boolean): DeleteItem = when {
    isPhoneKey -> when {
        !saved -> DeleteItem.Blocked(KEY_NOT_SAVED_LINE)
        !backedUp -> DeleteItem.Blocked(KEY_NOT_BACKED_UP_LINE, fix = BACKUP_NOW)
        else -> DeleteItem.Offered
    }
    else -> if (bookJudged) DeleteItem.Offered else DeleteItem.Blocked(BOOK_UNREADABLE_LINE)
}

internal fun singleSigDeleteItem(saving: BookSaving): DeleteItem = when (saving) {
    BookSaving.MemoryOnly -> DeleteItem.Blocked(WALLET_NOT_SAVED_LINE)
    BookSaving.Unjudged -> DeleteItem.Blocked(BOOK_UNREADABLE_LINE)
    BookSaving.Ready -> DeleteItem.Offered
}

/** Pure. Penpot 1.8.A3's item. A several-key wallet may be removed only while its book is saved and can be judged, as an unsaved one-key wallet may not be. */
internal fun vaultDeleteItem(saving: BookSaving): DeleteItem = when (saving) {
    BookSaving.MemoryOnly -> DeleteItem.Blocked("ลบไม่ได้ · Wallet นี้ยังไม่ได้บันทึกในเครื่อง")
    BookSaving.Unjudged -> DeleteItem.Blocked(BOOK_UNREADABLE_LINE)
    BookSaving.Ready -> DeleteItem.Offered
}

/**
 * Pure. A Jade or Safe 7 one-key wallet's item, on the same rule as a several-key wallet's, since both live in the book: offered while it
 * is saved and can be judged. Its key stays on the device, so no backup and no count of the phone's wallets holds it back.
 */
internal fun hardwareDeleteItem(saving: BookSaving): DeleteItem = when (saving) {
    BookSaving.MemoryOnly -> DeleteItem.Blocked(WALLET_NOT_SAVED_LINE)
    BookSaving.Unjudged -> DeleteItem.Blocked(BOOK_UNREADABLE_LINE)
    BookSaving.Ready -> DeleteItem.Offered
}

private const val KEY_NOT_SAVED_LINE = "ลบไม่ได้ · กุญแจนี้ยังไม่ได้บันทึกในเครื่อง"

private const val KEY_NOT_BACKED_UP_LINE = "ต้องสำรอง 24 คำก่อนลบ"

internal const val BACKUP_NOW = "สำรองตอนนี้"

private const val WALLET_NOT_SAVED_LINE = "ลบไม่ได้ · กระเป๋านี้ยังไม่ได้บันทึกในเครื่อง"

private const val BOOK_UNREADABLE_LINE = "ลบไม่ได้ในตอนนี้ · อ่านรายการ Wallet ไม่ได้"

internal const val REMOVE_FAILED_LINE = "ลบกระเป๋าไม่สำเร็จ ลองอีกครั้ง"

internal const val DELETE_KEY_FAILED_LINE = "ลบกุญแจไม่สำเร็จ ลองอีกครั้ง"

/** The title of every delete and remove sheet, for a key, a one-key wallet or a several-key wallet. */
internal fun removeSheetTitle(name: String) = "${deleteWords(name)} ออกจากเครื่องนี้ไหม"

internal fun removeReason(name: String) = "${deleteWords(name)} ออกจากเครื่องนี้"

/** "ลบ" and [name], spaced before a Latin letter or a digit ("ลบ Wallet 2") and joined before Thai ("ลบกระเป๋า 2"). */
private fun deleteWords(name: String): String {
    // Below U+0250 are the Latin letters and the ASCII digits. Thai starts at U+0E00.
    val latin = name.firstOrNull()?.let { it.isLetterOrDigit() && it.code < 0x250 } == true
    return if (latin) "ลบ $name" else "ลบ$name"
}

internal fun deleteKeyBody(
    source: KeySourceLabel,
    backedUp: Boolean = true,
    usingWallets: List<String> = emptyList(),
): String {
    val base = when (source) {
        KeySourceLabel.Jade -> "Jade ยังเก็บกุญแจนี้ไว้ · เพิ่มกลับมาได้ทุกเมื่อจากปุ่ม + ในคลังกุญแจ"
        KeySourceLabel.TrezorSafe7 -> "Trezor ยังเก็บกุญแจนี้ไว้ · เพิ่มกลับมาได้ทุกเมื่อจากปุ่ม + ในคลังกุญแจ"
        KeySourceLabel.MebitOther -> "เครื่องนั้นยังเก็บกุญแจนี้ไว้ · เพิ่มกลับมาได้ทุกเมื่อจากปุ่ม + ในคลังกุญแจ"
        KeySourceLabel.ThisDevice -> "กุญแจจะถูกลบออกจากเครื่องนี้ · มีแค่ 24 คำที่นำกลับมาได้"
    }
    val backupWarning = if (source == KeySourceLabel.ThisDevice && !backedUp) {
        "\nกุญแจนี้ยังไม่ได้สำรอง 24 คำ ถ้าลบตอนนี้จะกู้คืนไม่ได้"
    } else {
        ""
    }
    val walletWarning = if (usingWallets.isNotEmpty()) {
        val joined = if (usingWallets.size == 1) usingWallets[0] else usingWallets.dropLast(1).joinToString(", ") + " และ " + usingWallets.last()
        "\n$joined ยังอ้างอิงกุญแจนี้อยู่ · กระเป๋าจะไม่ถูกลบ แต่จะส่งเงินด้วยกุญแจนี้ไม่ได้จนกว่าจะเพิ่มกลับมา"
    } else {
        ""
    }
    return base + backupWarning + walletWarning
}

/** Pure. Penpot 1.8.9's line: the coins stay on the network, and the BSMS file and [m] of the [n] keys, all still on the Keyring, spend them. */
internal fun removeVaultBody(m: Int, n: Int) = "เหรียญยังอยู่บนเครือข่าย · ใช้จ่ายได้ด้วยไฟล์ BSMS กับกุญแจ $m จาก $n · กุญแจทั้ง $n ยังอยู่ในคลังกุญแจ"

/**
 * Penpot 4.1.1.2's sheet, which every delete from a card's menu confirms in: [title], [body], then [buttons]. A swipe down or a tap outside is [onCancel].
 * An [icon] is drawn on a tile above the title, as 7.1.1's warning is.
 * Where the sheet is taller than the page, the text and the buttons scroll as one, so the buttons come after the text.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ConfirmSheet(tag: String, title: String, body: String, onCancel: () -> Unit, icon: DrawableResource? = null, buttons: @Composable ColumnScope.() -> Unit) {
    CoverableSheet(
        onDismissRequest = onCancel,
        sheetState = rememberFullSheetState(),
        containerColor = MbWhite,
        modifier = Modifier.testTag(tag),
    ) {
        val scroll = rememberScrollState()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                // Off while everything fits. A scroll with nowhere to go still takes the drag before the sheet does, and iOS then drops a gentle flick's speed, so the sheet springs back.
                .verticalScroll(scroll, enabled = scroll.maxValue > 0)
                .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
        ) {
            if (icon != null) {
                Box(Modifier.size(56.dp).clip(RoundedCornerShape(16.dp)).background(MbIconWash), contentAlignment = Alignment.Center) {
                    Image(painterResource(icon), contentDescription = null, modifier = Modifier.size(28.dp))
                }
                Spacer(modifier = Modifier.height(16.dp))
            }
            Text(title, color = MbNavyInk, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Spacer(modifier = Modifier.height(12.dp))
            Text(body, color = MbBody, fontSize = 13.sp, lineHeight = 19.5.sp)
            Spacer(modifier = Modifier.height(16.dp))
            buttons()
        }
    }
}

/** The OS prompt's reason for [StartListSheet]'s confirm. */
internal const val START_LIST_REASON = "เริ่มรายการ Wallet ใหม่"

internal const val START_LIST_AUTH_FAILED_LINE = "ยืนยันตัวตนไม่สำเร็จ · ยังไม่ได้$START_LIST"

internal const val START_LIST_FAILED_LINE = "${START_LIST}ไม่สำเร็จ ลองอีกครั้ง"

/** The confirm of the Wallet list's [START_LIST], for a book that will never open ([com.mebit.app.data.VaultsHealth.KeyGone]). No Penpot board has it. The owner check comes after its confirm. */
@Composable
internal fun StartListSheet(onConfirm: () -> Unit, onCancel: () -> Unit) {
    ConfirmSheet(
        tag = "dialog_start_list",
        title = "เริ่มรายการ Wallet ใหม่ไหม",
        body = "Wallet เดิมและกุญแจ Jade กับ Safe 7 ต้องเพิ่มกลับเอง · Wallet หลายกุญแจใช้ไฟล์ที่ส่งออกไว้ · Wallet กุญแจเดียวสร้างใหม่จากกุญแจเดิมได้ · กุญแจในเครื่องไม่ถูกลบ",
        onCancel = onCancel,
    ) {
        PrimaryCta(START_LIST, "cta_start_list_confirm", onConfirm)
        Spacer(modifier = Modifier.height(10.dp))
        SecondaryCta("ยกเลิก", "cta_start_list_cancel", onCancel)
    }
}

internal fun removeSingleSigBody(keyMissing: Boolean): String = if (keyMissing) {
    "กระเป๋าจะถูกลบออกจากเครื่องนี้ · เหรียญยังอยู่บนเครือข่าย และ 24 คำเดิมนำกระเป๋ากลับมาได้"
} else {
    "กระเป๋าจะถูกลบออกจากเครื่องนี้ · เหรียญยังอยู่บนเครือข่าย และกุญแจยังอยู่ในคลังกุญแจ"
}

/** Penpot 1.8.8, the one-key wallet's confirm. */
@Composable
internal fun RemoveWalletSheet(name: String, keyMissing: Boolean = false, onConfirm: () -> Unit, onCancel: () -> Unit) {
    ConfirmSheet(
        tag = "dialog_remove_wallet",
        title = removeSheetTitle(name),
        body = removeSingleSigBody(keyMissing),
        onCancel = onCancel,
    ) {
        PrimaryCta("ลบออกจากเครื่องนี้", "cta_remove_confirm", onConfirm)
        Spacer(modifier = Modifier.height(10.dp))
        SecondaryCta("ยกเลิก", "cta_remove_cancel", onCancel)
    }
}

/**
 * Pure. A Jade or Safe 7 one-key wallet's confirm line, which no board draws: 1.8.8's words that the wallet leaves this phone, then
 * 2.1.9's that the device still keeps the key, since the device and not 24 words on this phone brings the wallet back.
 */
internal fun removeHardwareBody(kind: WalletKind): String =
    "กระเป๋าจะถูกลบออกจากเครื่องนี้ · " + when (kind) {
        WalletKind.JADE -> "Jade ยังเก็บกุญแจนี้ไว้"
        WalletKind.TREZOR_SAFE7 -> "Trezor ยังเก็บกุญแจนี้ไว้"
    }

/** Penpot 1.8.8's confirm for a Jade or Safe 7 one-key wallet, in the phone wallet's sheet. The owner check comes after its confirm. */
@Composable
internal fun RemoveHardwareSheet(name: String, kind: WalletKind, onConfirm: () -> Unit, onCancel: () -> Unit) {
    ConfirmSheet(tag = "dialog_remove_wallet", title = removeSheetTitle(name), body = removeHardwareBody(kind), onCancel = onCancel) {
        PrimaryCta("ลบออกจากเครื่องนี้", "cta_remove_confirm", onConfirm)
        Spacer(modifier = Modifier.height(10.dp))
        SecondaryCta("ยกเลิก", "cta_remove_cancel", onCancel)
    }
}

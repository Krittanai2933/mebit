package com.mebit.app.data

import com.mebit.ffi.signer.WalletFileFormat
import com.mebit.ffi.signer.WalletImport
import com.mebit.ffi.signer.WalletKey
import com.mebit.ffi.signer.WalletShape
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

/** Issue #154. A several-key wallet the book did not save is gone at the next start, so the app must not say it was added, nor list it. */
class WalletOnUnusableBookTest {
    private val keys = (1..3).map {
        SavedKey("key_$it", "Jade $it", "0001000$it", "tpub-$it", "m/48'/1'/0'/2'", KeySourceLabel.Jade, verified = true, isMock = false)
    }
    private val file = run {
        val shared = keys.map { WalletKey(it.fingerprint, it.derivationPath, it.xpub) }
        WalletImport(walletDescriptor(2, keys), WalletShape(2u, shared, "addr-2-" + keys.joinToString("+") { it.xpub }, 0uL), WalletFileFormat.BSMS, null)
    }

    /** Each way to add the wallet, true when it told the user the wallet is there and false when it said the book was not saved. */
    private val import = { app: NamedApp, draft: CreateWalletDraft ->
        when (val saved = draft.import(file, "Family_vault.bsms", app.keyring.keys)) {
            is ImportSaved.Added -> true
            ImportSaved.NotSaved -> false
            is ImportSaved.Duplicate -> fail("$saved")
        }
    }
    private val create = { app: NamedApp, draft: CreateWalletDraft ->
        when (val made = draft.create(app.planOf(keys, draft))) {
            is VaultCreate.Made -> true
            VaultCreate.NotSaved -> false
            is VaultCreate.KeyNotSaved, VaultCreate.Refused -> fail("$made")
        }
    }

    @Test
    fun importOnABookThatCannotBeUsedAddsNothing() = addsNothingOnABookThatCannotBeUsed(import)

    @Test
    fun createOnABookThatCannotBeUsedAddsNothing() = addsNothingOnABookThatCannotBeUsed(create)

    @Test
    fun importWhoseWriteFailsAddsNothingUntilATapThatSaves() = addsNothingUntilATapThatSaves(import)

    @Test
    fun createWhoseWriteFailsAddsNothingUntilATapThatSaves() = addsNothingUntilATapThatSaves(create)

    private fun addsNothingOnABookThatCannotBeUsed(add: (NamedApp, CreateWalletDraft) -> Boolean): Unit = runBlocking {
        val cannotRead = "อ่านรายการ Wallet เดิมในเครื่องไม่ได้"
        val cases = listOf<Triple<String, FakeVaultsStorage.() -> Unit, String>>(
            Triple("damaged", { text = "not a book" }, cannotRead),
            Triple("from a newer app", { text = "MV9\n" }, "แอปเวอร์ชันใหม่กว่า"),
            Triple("not decrypted", { unreadable = true }, cannotRead),
            Triple("never decrypted again", {
                text = "an old list"
                dead = true
            }, "กด “เริ่มรายการใหม่” ในหน้า Wallet ของคุณ ก่อน"),
        )
        for ((case, spoil, reason) in cases) {
            val phone = NamedPhone()
            phone.open().importKey(1)
            phone.book.spoil()
            val stored = phone.book.text
            val app = phone.open()

            assertFalse(add(app, app.wizard()), "$case: the app said the wallet was added")

            assertContains(walletNotSavedText(app.book), reason, message = case)
            assertEquals(emptyList(), app.vaults.created, "$case: an unsaved wallet is listed")
            assertEquals(stored, phone.book.text, "$case: the stored book was overwritten")
        }
    }

    private fun addsNothingUntilATapThatSaves(add: (NamedApp, CreateWalletDraft) -> Boolean): Unit = runBlocking {
        val phone = NamedPhone()
        val app = phone.open()
        app.importKey(1)
        val before = phone.book.text

        phone.book.failWrite = true
        assertFalse(add(app, app.wizard()), "the app said the wallet was added")
        assertContains(walletNotSavedText(app.book), "ลองอีกครั้ง")
        assertEquals(emptyList(), app.vaults.created, "an unsaved wallet is listed")
        assertEquals(before, phone.book.text)

        phone.book.failWrite = false
        assertTrue(add(app, app.wizard()), "the next tap adds it")
        assertEquals(listOf("vault_1"), phone.open().vaults.created.map { it.id }, "and it is there after a restart")
    }
}

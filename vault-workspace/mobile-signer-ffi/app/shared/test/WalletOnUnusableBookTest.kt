package com.mebit.app.data

import com.mebit.ffi.signer.WalletFileFormat
import com.mebit.ffi.signer.WalletImport
import com.mebit.ffi.signer.WalletKey
import com.mebit.ffi.signer.WalletShape
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Issue #154. A several-key wallet the book did not save is gone at the next start, so the app must not say it was added, nor list it. */
class WalletOnUnusableBookTest {
    private val keys = (1..3).map {
        SavedKey("key_$it", "Jade $it", "0001000$it", "tpub-$it", "m/48'/1'/0'/2'", KeySourceLabel.Jade, verified = true, isMock = false)
    }
    private val file = run {
        val shared = keys.map { WalletKey(it.fingerprint, it.derivationPath, it.xpub) }
        WalletImport(walletDescriptor(2, keys), WalletShape(2u, shared, "addr-2-" + keys.joinToString("+") { it.xpub }, 0uL), WalletFileFormat.BSMS, null)
    }

    /** Each way to add the wallet, true when it told the user the wallet is there. */
    private val import = { app: NamedApp, draft: CreateWalletDraft -> draft.import(file, "Family_vault.bsms", app.keyring.keys) is ImportSaved.Added }
    private val create = { app: NamedApp, draft: CreateWalletDraft -> draft.create(app.planOf(keys, draft)) is VaultCreate.Made }

    @Test
    fun importOnABookThatCannotBeUsedAddsNothing() = addsNothingOnABookThatCannotBeUsed(import)

    @Test
    fun createOnABookThatCannotBeUsedAddsNothing() = addsNothingOnABookThatCannotBeUsed(create)

    @Test
    fun importWhoseWriteFailsAddsNothingUntilATapThatSaves() = addsNothingUntilATapThatSaves(import)

    @Test
    fun createWhoseWriteFailsAddsNothingUntilATapThatSaves() = addsNothingUntilATapThatSaves(create)

    private fun addsNothingOnABookThatCannotBeUsed(add: (NamedApp, CreateWalletDraft) -> Boolean): Unit = runBlocking {
        for ((stored, health) in listOf("not a book" to VaultsHealth.Damaged, "MV9\n" to VaultsHealth.Newer)) {
            val phone = NamedPhone()
            phone.open().importKey(1)
            phone.book.text = stored
            val app = phone.open()
            assertEquals(health, app.book.health)

            assertFalse(add(app, app.wizard()), "$health: the app said the wallet was added")

            assertEquals(emptyList(), app.vaults.created, "$health: an unsaved wallet is listed")
            assertEquals(health, app.book.health, "the notice still says why")
            assertEquals(stored, phone.book.text, "$health: the stored book was overwritten")
        }
    }

    private fun addsNothingUntilATapThatSaves(add: (NamedApp, CreateWalletDraft) -> Boolean): Unit = runBlocking {
        val phone = NamedPhone()
        val app = phone.open()
        app.importKey(1)
        val before = phone.book.text

        phone.book.failWrite = true
        assertFalse(add(app, app.wizard()), "the app said the wallet was added")
        assertEquals(emptyList(), app.vaults.created, "an unsaved wallet is listed")
        assertEquals(before, phone.book.text)

        phone.book.failWrite = false
        assertTrue(add(app, app.wizard()), "the next tap adds it")
        assertEquals(listOf("vault_1"), phone.open().vaults.created.map { it.id }, "and it is there after a restart")
    }
}

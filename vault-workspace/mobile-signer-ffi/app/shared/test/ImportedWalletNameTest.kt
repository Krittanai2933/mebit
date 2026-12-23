package com.mebit.app.data

import com.mebit.app.Place
import com.mebit.app.ReadResult
import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.WalletFileFormat
import com.mebit.ffi.signer.WalletImport
import com.mebit.ffi.signer.WalletKey
import com.mebit.ffi.signer.WalletKind
import com.mebit.ffi.signer.WalletShape
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

private const val JADE_FP = "aaaa0001"
private const val SAFE7_FP = "bbbb0002"

/**
 * The name a wallet read from a file gets: the one the import review shows, the one saved, never another wallet's and never over 40
 * units. Also the name a confirmed device key may take. Driven as the import flow and the Keyring drive them.
 */
class ImportedWalletNameTest {
    /** A 2-of-3 file whose keys are its own, so no two files are the same wallet. */
    private fun file(n: Int): WalletImport {
        val keys = (1..3).map { WalletKey(n.toString(16).padStart(4, '0') + "000$it", multisigAccount(KeyNetwork.TEST), "tpub-import-$n-$it") }
        val descriptor = "wsh(sortedmulti(2,${keys.joinToString(",") { "[${it.fingerprint}/48'/1'/0'/2']${it.xpub}" }}))"
        return WalletImport(descriptor, WalletShape(2u, keys, "addr-2-" + keys.joinToString("+") { it.xpub }, 0uL), WalletFileFormat.BSMS, null)
    }

    private var files = 0

    /** Imports [fileName] as the import flow does: the review shows [CreateWalletDraft.importName], then the save. Returns the saved name. */
    private fun NamedApp.import(fileName: String, draft: CreateWalletDraft = wizard()): String {
        val shown = draft.importName(fileName)
        val saved = assertIs<ImportSaved.Added>(draft.import(file(++files), fileName, emptyList())).vault.name
        assertEquals(shown, saved, "the review of \"$fileName\" shows the name that is saved")
        assertDistinct()
        return saved
    }

    private fun NamedApp.assertDistinct() {
        val names = walletNames()
        assertEquals(names.size, names.toSet().size, "no two wallets share a name: $names")
        assertTrue(names.all { it.length <= KEY_NAME_MAX }, "no wallet name is over $KEY_NAME_MAX: $names")
    }

    private suspend fun NamedApp.threeKeys(): List<SavedKey> {
        importKey(1)
        addDeviceKey(WalletKind.JADE, JADE_FP, "Jade")
        addDeviceKey(WalletKind.TREZOR_SAFE7, SAFE7_FP, "Trezor")
        return keyring.keys
    }

    @Test
    fun aFileNamedAsAWalletOfTheBookIsNumberedOnPastIt(): Unit = runBlocking {
        val app = NamedPhone().open()
        assertEquals("Wallet 1", app.addVault(app.threeKeys()).name)
        assertEquals("Wallet 2", app.import("Wallet_1.bsms"), "a second phone's Wallet 1")
        assertEquals("Wallet 3", app.import("Wallet_1.bsms"), "Wallet 1 and Wallet 2 are taken")
        assertEquals("Wallet 4", app.import("Wallet_2.bsms"))
    }

    @Test
    fun aFileNameOver40IsCutToTheNameTheReviewShows(): Unit = runBlocking {
        val app = NamedPhone().open()
        assertEquals("My family savings wallet for the house a", app.import("My_family_savings_wallet_for_the_house_and_car_2026.bsms"))
        val thai = "ก".repeat(39)
        assertEquals(thai, app.import("${thai}ที่ดิน.bsms"), "ท would lose its vowel and tone mark, so it goes")
        assertEquals("ข".repeat(39), app.import("${"ข".repeat(39)}เก.bsms"), "a vowel written before its letter never ends the name")
        assertEquals("a".repeat(39), app.import("${"a".repeat(39)}\uD83C\uDFE0.bsms"), "an emoji is never cut in half")
        assertEquals("b".repeat(40), app.import("${"b".repeat(40)}.bsms"), "40 is allowed")
    }

    @Test
    fun aTaken40UnitNameIsNumberedWithinForty(): Unit = runBlocking {
        val app = NamedPhone().open()
        val x = "x".repeat(40)
        assertEquals(x, app.import("$x.bsms"))
        assertEquals("x".repeat(38) + " 2", app.import("$x.bsms"))
        assertEquals("x".repeat(38) + " 3", app.import("$x.bsms"))

        val nine = "y".repeat(38) + " 9"
        assertEquals(nine, app.import("${"y".repeat(38)}_9.bsms"))
        assertEquals("y".repeat(37) + " 10", app.import("${"y".repeat(38)}_9.bsms"), "the number grows a digit and the name gives one up")

        val thai = "ก".repeat(37) + "ที่"
        assertEquals(thai, app.import("$thai.bsms"))
        assertEquals("ก".repeat(37) + " 2", app.import("$thai.bsms"), "the cut for the number keeps the last letter whole")
    }

    @Test
    fun aTakenNameWithNoNumberGetsTwo(): Unit = runBlocking {
        val app = NamedPhone().open()
        assertEquals("Family vault", app.import("Family_vault.bsms"))
        assertEquals("Family vault 2", app.import("Family_vault.bsms"))
        assertEquals("Family vault 3", app.import("Family_vault.bsms"))

        val big = "Wallet 99999999999"
        assertEquals(big, app.import("Wallet_99999999999.bsms"))
        assertEquals("$big 2", app.import("Wallet_99999999999.bsms"), "a number too big for an Int is part of the name")

        assertEquals("Wallet 2147483647", app.import("Wallet_2147483647.bsms"))
        assertEquals("Wallet 2147483648", app.import("Wallet_2147483647.bsms"), "the highest Int still counts on")
    }

    @Test
    fun aNameOfAPhoneOrDeviceWalletIsTakenToo(): Unit = runBlocking {
        val app = NamedPhone().open()
        assertEquals("กระเป๋าใช้จ่าย", app.addSingleSig(JADE_FP).name)
        assertEquals("กระเป๋า Jade", app.addHardware(WalletKind.JADE, "cccc0003").name)
        val renamed = app.addSingleSig("dddd0004", AddressType.TAPROOT)
        assertEquals(NameSave.Saved, app.names.rename(NameTarget.SingleSig(renamed.id), "Family vault"))

        assertEquals("กระเป๋าใช้จ่าย 2", app.import("กระเป๋าใช้จ่าย.bsms"))
        assertEquals("กระเป๋า Jade 2", app.import("กระเป๋า_Jade.bsms"))
        assertEquals("Family vault 2", app.import("Family_vault.bsms"), "a name the user gave counts as an automatic one does")
    }

    @Test
    fun aFileWithNoNameGetsTheNextWalletNumberAndCreateNamesAsBefore(): Unit = runBlocking {
        val app = NamedPhone().open()
        val keys = app.threeKeys()
        assertEquals("Wallet 3", app.import("Wallet_3.bsms"))
        val blank = listOf("_.bsms", ".bsms", "   .bsms", "\u200B.bsms", "\u3164_\u200D.bsms", "\u2800.bsms")
        val got = blank.map { app.import(it) }
        assertEquals(listOf("Wallet 2", "Wallet 4", "Wallet 5", "Wallet 6", "Wallet 7", "Wallet 8"), got, "Wallet 3 is the file's, so 3 is skipped")

        assertEquals("Wallet 9", app.wizard().nextWalletName())
        assertEquals("Wallet 9", app.addVault(keys).name)
        app.assertDistinct()
    }

    @Test
    fun aNameTakenBetweenTheReviewAndTheSaveIsNeverSavedTwice(): Unit = runBlocking {
        val app = NamedPhone().open()
        val keys = app.threeKeys()

        val review = app.wizard()
        assertEquals("Wallet 1", review.importName("Wallet_1.bsms"))
        assertEquals("Wallet 1", app.addVault(keys).name, "a wallet is made while the review is open")
        val saved = assertIs<ImportSaved.Added>(review.import(file(100), "Wallet_1.bsms", emptyList())).vault.name
        assertEquals("Wallet 2", saved)
        assertEquals("Wallet 3", review.importName("Wallet_1.bsms"), "the review shows the book as it is now")

        val second = app.wizard()
        assertEquals("Family vault", second.importName("Family_vault.bsms"))
        val phoneWallet = app.addSingleSig(JADE_FP)
        assertEquals(NameSave.Saved, app.names.rename(NameTarget.SingleSig(phoneWallet.id), "Family vault"))
        assertEquals("Family vault 2", assertIs<ImportSaved.Added>(second.import(file(101), "Family_vault.bsms", emptyList())).vault.name)
        app.assertDistinct()
    }

    @Test
    fun aDeviceKeyNeverTakesTheNameOfAPhoneKeyThatDidNotOpen(): Unit = runBlocking {
        val phone = NamedPhone()
        phone.open().apply {
            importKey(1)
            assertEquals(NameSave.Saved, names.rename(importKey(2), "กุญแจพ่อ"))
        }
        phone.shelf.places.getValue(Place.parse(2)!!).read = ReadResult.Unreadable
        val app = phone.open()
        assertEquals(setOf(Place.parse(2)!!), app.wallets.unopened.keys)

        assertFalse(app.confirmDeviceKey(WalletKind.JADE, JADE_FP, "กุญแจพ่อ"))
        assertEquals(KEY_NAME_TAKEN_LINE, app.keyring.lastError)
        assertTrue(app.book.current.keys.isEmpty(), "nothing was saved")
        assertFalse(app.confirmDeviceKey(WalletKind.JADE, JADE_FP, " กุญแจพ่อ\u200B "), "the same name with blanks around it")
        assertFalse(app.confirmDeviceKey(WalletKind.JADE, JADE_FP, "มือถือของฉัน"), "the open phone key's name")

        assertTrue(app.keyring.confirmFingerprint(JADE_FP, null), "the same device keeps its own name")
        assertEquals("Jade ของฉัน", app.book.current.keys.single().label)
        assertTrue(app.confirmDeviceKey(WalletKind.TREZOR_SAFE7, SAFE7_FP, "Trezor Safe 7 ของฉัน"), "typing the device's own name is keeping it")
        assertEquals(listOf("Jade ของฉัน", "Trezor Safe 7 ของฉัน"), app.book.current.keys.map { it.label })
    }
}

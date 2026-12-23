package com.mebit.app.data

import com.mebit.app.feature.vault.bsmsFileName
import com.mebit.ffi.signer.KeyNetwork
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class WalletExportTextTest {
    private val vault = CreatedVault("vault_1", "Wallet 2", 2, 3, CustodyPolicy.PersonalCustody, "tb1qa", "BSMS 1.0\nwsh(sortedmulti(2,A,B,C))\nx\ny", emptyList())

    @Test
    fun filesAreNamedFromTheWalletsName() {
        assertEquals("Wallet_2.bsms", bsmsFileName(vault.name))
        assertEquals("Wallet_2-descriptor.txt", descriptorFileName(vault.name))
        assertEquals("ก-descriptor.txt", descriptorFileName("ก"))
    }

    @Test
    fun aWalletsNameComesBackFromItsFile() {
        val names = listOf(
            "ออมทรัพย์", "กระเป๋าใช้จ่าย", "กระเป๋า Jade 2", "เงินเก็บ ๒๕๗๐", "น้ำตกที่บ้านแม่", "Wallet 2", "a.b", "貯金 2570",
            "กี่".repeat(13), // 39 units, as long as a typed name gets
        )
        for (name in names) assertEquals(name, walletNameFromFile(bsmsFileName(name)))
    }

    @Test
    fun aNameThatIsNoFileNameStaysInsideItsFolderAndGivesAnOrdinaryNameBack() {
        val files = listOf(
            "../ออม" to "_._ออม.bsms",
            ".." to "_..bsms",
            ".ออม" to "_ออม.bsms",
            "ออม/บ้าน\\C:*?" to "ออม_บ้าน_C___.bsms",
        )
        for ((name, file) in files) assertEquals(file, bsmsFileName(name))
    }

    @Test
    fun aFileNameWithNothingVisibleInItNamesNoWallet() {
        for (file in listOf("_\uFE0F.bsms", "\uFE0F.bsms", "\u200B.bsms", "_\u2060_.bsms", "\u3164.bsms", "___.bsms", ".bsms")) {
            assertEquals("", walletNameFromFile(file), file)
            assertEquals("Wallet 1", CreateWalletDraft(EVERY_KEY_KEPT).importName(file), file)
        }
        assertEquals("ออม ทรัพย์", walletNameFromFile("\u200Bออม_ทรัพย์\uFEFF.bsms"))
        assertEquals("\u2764\uFE0F", walletNameFromFile("\u2764\uFE0F.bsms"), "a name that can be seen stays as it is")
    }

    @Test
    fun aWalletNamedOnlyWithAnEmojiIsImportedUnderAnAutomaticName() {
        // The heart is two characters, U+2764 and the invisible U+FE0F that colours it.
        for (name in listOf("\uD83C\uDFE0", "\u2764", "\u2764\uFE0F")) {
            assertEquals("Wallet 1", CreateWalletDraft(EVERY_KEY_KEPT).importName(bsmsFileName(name)), "a file that keeps no letter of $name names no wallet")
        }
    }

    @Test
    fun theRecordIsAskedForTheStoredDescriptorOnLineTwo() {
        val asked = mutableListOf<Pair<String, KeyNetwork>>()
        val text = bsmsRecordOf(vault, KeyNetwork.TEST) { d, n -> asked += d to n; "record" }
        assertEquals("record", text)
        assertEquals(listOf("wsh(sortedmulti(2,A,B,C))" to KeyNetwork.TEST), asked)
    }

    @Test
    fun aRefusalIsNullSoNothingIsExported() {
        assertNull(bsmsRecordOf(vault, KeyNetwork.TEST) { _, _ -> error("refused") })
    }
}

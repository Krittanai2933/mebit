package com.mebit.app.feature.send

import com.mebit.ffi.signer.KeyNetwork
import com.mebit.app.VaultsStorage
import com.mebit.app.data.FakeVaultsStorage
import com.mebit.app.data.KeySourceLabel
import com.mebit.app.data.SavedVaults
import com.mebit.app.data.TEST_CHECK
import com.mebit.app.data.VaultOwners
import com.mebit.app.ui.components.DeleteItem
import kotlin.test.Test
import kotlin.test.assertEquals

class DeleteMenuLinesTest {
    private val unreadable = DeleteItem.Blocked("ลบไม่ได้ในตอนนี้ · อ่านรายการ Wallet ไม่ได้")

    @Test
    fun aKeyIsNeverBlockedByReferencingWalletsAndAPhoneKeyGoesOnlyOnceSavedAndBackedUp() {
        val notSaved = DeleteItem.Blocked("ลบไม่ได้ · กุญแจนี้ยังไม่ได้บันทึกในเครื่อง")
        val notBackedUp = DeleteItem.Blocked("ลบไม่ได้ · ต้องสำรอง 24 คำของกุญแจนี้ก่อน", fix = "สำรองตอนนี้")
        for (judged in listOf(true, false)) {
            // A phone key's own state decides; the book's does not, since the key's words are not in it.
            assertEquals(notSaved, keyDeleteItem(isPhoneKey = true, saved = false, backedUp = false, bookJudged = judged), "not saved, book judged $judged")
            assertEquals(notSaved, keyDeleteItem(isPhoneKey = true, saved = false, backedUp = true, bookJudged = judged), "not saved says so first, book judged $judged")
            assertEquals(notBackedUp, keyDeleteItem(isPhoneKey = true, saved = true, backedUp = false, bookJudged = judged), "saved, words not backed up, book judged $judged")
            assertEquals(DeleteItem.Offered, keyDeleteItem(isPhoneKey = true, saved = true, backedUp = true, bookJudged = judged), "saved and backed up, book judged $judged")
        }
        // A Jade, Trezor or other device's key stays on its device: neither saved nor backed up holds it back, only a book not read.
        for (saved in listOf(true, false)) {
            for (backedUp in listOf(true, false)) {
                val case = "device key, saved $saved, backed up $backedUp"
                assertEquals(DeleteItem.Offered, keyDeleteItem(isPhoneKey = false, saved = saved, backedUp = backedUp, bookJudged = true), case)
                assertEquals(unreadable, keyDeleteItem(isPhoneKey = false, saved = saved, backedUp = backedUp, bookJudged = false), case)
            }
        }
    }

    @Test
    fun aSingleSigWalletIsOfferedWheneverTheBookIsSavedAndJudgedIncludingAsTheLastWallet() {
        val notSaved = DeleteItem.Blocked("ลบไม่ได้ · กระเป๋านี้ยังไม่ได้บันทึกในเครื่อง")
        val wallet = { VaultOwners(listOf(TEST_CHECK), everyPlaceOpened = true) }
        fun item(storage: VaultsStorage?, owners: () -> VaultOwners?) = singleSigDeleteItem(SavedVaults(storage, KeyNetwork.TEST, owners).apply { sync() }.saving)
        assertEquals(notSaved, item(null, wallet), "no store")
        assertEquals(notSaved, item(FakeVaultsStorage(), { null }), "memory only")
        assertEquals(unreadable, item(FakeVaultsStorage("not a book"), wallet), "a damaged book")
        assertEquals(unreadable, item(FakeVaultsStorage().apply { unreadable = true }, wallet), "a book not read yet")
        assertEquals(DeleteItem.Offered, item(FakeVaultsStorage(), wallet), "a healthy book")
        assertEquals(DeleteItem.Offered, item(FakeVaultsStorage(), { VaultOwners(emptyList(), everyPlaceOpened = true) }), "device-owned book with 0 phone keys")
    }

    @Test
    fun aOneKeyWalletIsOfferedOnlyWhenAnotherRemainsItIsSavedTheBookIsReadAndNoVaultUsesItsKey() {
        assertEquals(DeleteItem.Offered, walletDeleteItem(listedWallets = 2, saved = true, usingVaults = emptyList()))
        assertEquals(
            DeleteItem.Blocked("Wallet ครอบครัว ยังใช้กุญแจเดียวกันอยู่\nถ้าจะลบ ให้ลบ Wallet ครอบครัว ออกก่อน"),
            walletDeleteItem(listedWallets = 2, saved = true, usingVaults = listOf("Wallet ครอบครัว")),
        )
        assertEquals(
            DeleteItem.Blocked("Wallet 1 และ Wallet 2 ยังใช้กุญแจเดียวกันอยู่\nถ้าจะลบ ให้ลบทั้งสอง Wallet ออกก่อน"),
            walletDeleteItem(listedWallets = 2, saved = true, usingVaults = listOf("Wallet 1", "Wallet 2")),
        )
        assertEquals(
            DeleteItem.Blocked("ลบไม่ได้ · ต้องมีกระเป๋าอย่างน้อย 1 ใบในเครื่อง"),
            walletDeleteItem(listedWallets = 1, saved = false, usingVaults = listOf("Wallet ครอบครัว")),
            "the last wallet says so first, whatever else holds",
        )
        assertEquals(
            DeleteItem.Blocked("ลบไม่ได้ · กระเป๋านี้ยังไม่ได้บันทึกในเครื่อง"),
            walletDeleteItem(listedWallets = 2, saved = false, usingVaults = null),
            "its words are only in memory",
        )
        assertEquals(unreadable, walletDeleteItem(listedWallets = 3, saved = true, usingVaults = null))
    }

    @Test
    fun aSeveralKeyWalletIsOfferedOnlyWhileItsBookIsSavedAndCanBeJudged() {
        val notSaved = DeleteItem.Blocked("ลบไม่ได้ · Wallet นี้ยังไม่ได้บันทึกในเครื่อง")
        val wallet = { VaultOwners(listOf(TEST_CHECK), everyPlaceOpened = true) }
        fun item(storage: VaultsStorage?, owners: () -> VaultOwners?) = vaultDeleteItem(SavedVaults(storage, KeyNetwork.TEST, owners).apply { sync() }.saving)
        assertEquals(notSaved, item(null, wallet), "no store, as on Android 10 and older")
        assertEquals(notSaved, item(FakeVaultsStorage(), { null }), "no saved wallet, as on a phone with no screen lock")
        assertEquals(unreadable, item(FakeVaultsStorage("not a book"), wallet), "a damaged book")
        assertEquals(DeleteItem.Offered, item(FakeVaultsStorage(), wallet), "a healthy book")
    }

    @Test
    fun aHardwareWalletIsOfferedOnTheSameRuleAsASeveralKeyWallet() {
        val notSaved = DeleteItem.Blocked("ลบไม่ได้ · กระเป๋านี้ยังไม่ได้บันทึกในเครื่อง")
        val wallet = { VaultOwners(listOf(TEST_CHECK), everyPlaceOpened = true) }
        fun item(storage: VaultsStorage?, owners: () -> VaultOwners?) = hardwareDeleteItem(SavedVaults(storage, KeyNetwork.TEST, owners).apply { sync() }.saving)
        assertEquals(notSaved, item(FakeVaultsStorage(), { null }), "no saved wallet")
        assertEquals(unreadable, item(FakeVaultsStorage("not a book"), wallet), "a damaged book")
        assertEquals(unreadable, item(FakeVaultsStorage().apply { unreadable = true }, wallet), "a book not read yet")
        assertEquals(DeleteItem.Offered, item(FakeVaultsStorage(), wallet), "a healthy book")
    }

    @Test
    fun theSheetsSpaceLatinAndDigitNamesFromTheVerbAndJoinThaiOnes() {
        assertEquals("ลบกระเป๋า 2 ออกจากเครื่องนี้ไหม", removeSheetTitle("กระเป๋า 2"))
        assertEquals("ลบกระเป๋า 2 ออกจากเครื่องนี้", removeReason("กระเป๋า 2"))
        assertEquals("ลบ Wallet 2 ออกจากเครื่องนี้ไหม", removeSheetTitle("Wallet 2"), "a several-key wallet")
        assertEquals("ลบ Wallet 2 ออกจากเครื่องนี้", removeReason("Wallet 2"))
        assertEquals("ลบ Trezor เครื่องเก่า ออกจากเครื่องนี้ไหม", removeSheetTitle("Trezor เครื่องเก่า"), "a key")
        assertEquals("ลบกุญแจบ้าน ออกจากเครื่องนี้ไหม", removeSheetTitle("กุญแจบ้าน"))
        assertEquals("ลบ 2 กุญแจ ออกจากเครื่องนี้ไหม", removeSheetTitle("2 กุญแจ"))
    }

    @Test
    fun theDeleteKeySheetSaysWhereTheKeyStillLivesAndWarnsWithoutBlocking() {
        assertEquals("Jade ยังเก็บกุญแจนี้ไว้ · เพิ่มกลับมาได้ทุกเมื่อจากปุ่ม + ในคลังกุญแจ", deleteKeyBody(KeySourceLabel.Jade))
        assertEquals("Trezor ยังเก็บกุญแจนี้ไว้ · เพิ่มกลับมาได้ทุกเมื่อจากปุ่ม + ในคลังกุญแจ", deleteKeyBody(KeySourceLabel.TrezorSafe7))
        assertEquals("เครื่องนั้นยังเก็บกุญแจนี้ไว้ · เพิ่มกลับมาได้ทุกเมื่อจากปุ่ม + ในคลังกุญแจ", deleteKeyBody(KeySourceLabel.MebitOther))
        assertEquals("กุญแจจะถูกลบออกจากเครื่องนี้ · มีแค่ 24 คำที่นำกลับมาได้", deleteKeyBody(KeySourceLabel.ThisDevice))

        assertEquals(
            "กุญแจจะถูกลบออกจากเครื่องนี้ · มีแค่ 24 คำที่นำกลับมาได้\nกุญแจนี้ยังไม่ได้สำรอง 24 คำ ถ้าลบตอนนี้จะกู้คืนไม่ได้",
            deleteKeyBody(KeySourceLabel.ThisDevice, backedUp = false),
            "unbacked-up phone key warning",
        )
        assertEquals(
            "Jade ยังเก็บกุญแจนี้ไว้ · เพิ่มกลับมาได้ทุกเมื่อจากปุ่ม + ในคลังกุญแจ",
            deleteKeyBody(KeySourceLabel.Jade, backedUp = false),
            "only phone keys carry the 24-word backup warning",
        )
        assertEquals(
            "กุญแจจะถูกลบออกจากเครื่องนี้ · มีแค่ 24 คำที่นำกลับมาได้\nกระเป๋าใช้จ่าย ยังอ้างอิงกุญแจนี้อยู่ · กระเป๋าจะไม่ถูกลบ แต่จะส่งเงินด้วยกุญแจนี้ไม่ได้จนกว่าจะเพิ่มกลับมา",
            deleteKeyBody(KeySourceLabel.ThisDevice, backedUp = true, usingWallets = listOf("กระเป๋าใช้จ่าย")),
            "one referencing wallet",
        )
        assertEquals(
            "กุญแจจะถูกลบออกจากเครื่องนี้ · มีแค่ 24 คำที่นำกลับมาได้\nกุญแจนี้ยังไม่ได้สำรอง 24 คำ ถ้าลบตอนนี้จะกู้คืนไม่ได้\nกระเป๋าใช้จ่าย, กระเป๋า 2 และ Wallet 1 ยังอ้างอิงกุญแจนี้อยู่ · กระเป๋าจะไม่ถูกลบ แต่จะส่งเงินด้วยกุญแจนี้ไม่ได้จนกว่าจะเพิ่มกลับมา",
            deleteKeyBody(KeySourceLabel.ThisDevice, backedUp = false, usingWallets = listOf("กระเป๋าใช้จ่าย", "กระเป๋า 2", "Wallet 1")),
            "unbacked-up phone key with multiple referencing wallets",
        )
    }

    @Test
    fun theRemoveSingleSigSheetExplainsWhetherTheKeyStaysInTheKeyring() {
        assertEquals(
            "กระเป๋าจะถูกลบออกจากเครื่องนี้ · เหรียญยังอยู่บนเครือข่าย และกุญแจยังอยู่ในคลังกุญแจ",
            removeSingleSigBody(keyMissing = false),
        )
        assertEquals(
            "กระเป๋าจะถูกลบออกจากเครื่องนี้ · เหรียญยังอยู่บนเครือข่าย และ 24 คำเดิมนำกระเป๋ากลับมาได้",
            removeSingleSigBody(keyMissing = true),
        )
    }

    @Test
    fun theSeveralKeySheetSaysTheCoinsStayAndWhatSpendsThem() {
        assertEquals(
            "เหรียญยังอยู่บนเครือข่าย · ใช้จ่ายได้ด้วยไฟล์ BSMS กับกุญแจ 2 จาก 3 · กุญแจทั้ง 3 ยังอยู่ในคลังกุญแจ",
            removeVaultBody(m = 2, n = 3),
        )
    }
}

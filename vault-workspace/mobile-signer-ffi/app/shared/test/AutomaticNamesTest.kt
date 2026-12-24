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
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

private const val JADE_FP = "aaaa0001"
private const val SAFE7_FP = "bbbb0002"

/** The names a key or a wallet gets when the user gives none. The expected ones are those the build before renaming gave (e780260). */
class AutomaticNamesTest {
    private suspend fun NamedApp.threeKeys(): List<SavedKey> {
        importKey(1)
        addDeviceKey(WalletKind.JADE, JADE_FP, "Jade")
        addDeviceKey(WalletKind.TREZOR_SAFE7, SAFE7_FP, "Trezor")
        return keyring.keys
    }

    private fun NamedApp.importedVault(n: Int, fileName: String): String {
        val keys = (1..3).map { WalletKey("${n}000000$it", multisigAccount(KeyNetwork.TEST), "tpub-file-$n-$it") }
        val descriptor = "wsh(sortedmulti(2,${keys.joinToString(",") { "[${it.fingerprint}/48'/1'/0'/2']${it.xpub}" }}))"
        val file = WalletImport(descriptor, WalletShape(2u, keys, "addr-2-" + keys.joinToString("+") { it.xpub }, 0uL), WalletFileFormat.BSMS, null)
        return assertIs<ImportSaved.Added>(wizard().import(file, fileName, emptyList())).vault.name
    }

    @Test
    fun phoneKeysAreNamedByTheirPlace(): Unit = runBlocking {
        val phone = NamedPhone()
        val app = phone.open()
        repeat(10) { app.importKey(it + 1) }
        val expected = listOf("มือถือของฉัน", "มือถือ 2", "มือถือ 3", "มือถือ 4", "มือถือ 5", "มือถือ 6", "มือถือ 7", "มือถือ 8", "มือถือ 9", "มือถือ 10")
        assertEquals(expected, app.keyNames())
        assertEquals(expected, phone.open().keyNames())
        assertTrue(phone.book.text.isEmpty() || phone.book.text.startsWith("MV3\n"), "no name was given, so an older app reads the book")

        val third = app.wallets.at(Place.parse(3)!!)
        assertEquals(KeyRemoval.Removed, app.wallets.removeKey(third, app.book, ownerCheck = { true }))
        assertEquals("มือถือ 3", app.names.of(app.importKey(11)), "a freed place gives its name to the next key")
    }

    @Test
    fun deviceKeysAreNamedByTheirDevice(): Unit = runBlocking {
        val app = NamedPhone().open()
        app.addDeviceKey(WalletKind.JADE, JADE_FP)
        app.addDeviceKey(WalletKind.TREZOR_SAFE7, SAFE7_FP)
        assertEquals(listOf("Jade ของฉัน", "Trezor Safe 7 ของฉัน"), app.keyNames())
    }

    @Test
    fun phoneWalletsAreNumberedAsBefore(): Unit = runBlocking {
        val app = NamedPhone().open()
        val names = AddressType.entries.map { app.addSingleSig(JADE_FP, it).name }
        assertEquals(listOf("กระเป๋าใช้จ่าย", "กระเป๋า 2", "กระเป๋า 3", "กระเป๋า 4"), names)

        assertEquals(SingleSigRemoval.Removed, app.singleSigs.remove("sig_2") { true })
        assertEquals("กระเป๋า 5", app.addSingleSig(SAFE7_FP).name, "one past the highest")
        assertEquals(SingleSigRemoval.Removed, app.singleSigs.remove("sig_5") { true })
        assertEquals("กระเป๋า 5", app.addSingleSig(SAFE7_FP).name)
        assertEquals(SingleSigRemoval.Removed, app.singleSigs.remove("sig_1") { true })
        assertEquals("กระเป๋าใช้จ่าย", app.addSingleSig(SAFE7_FP, AddressType.TAPROOT).name)
    }

    @Test
    fun deviceWalletsAreNumberedAsBefore(): Unit = runBlocking {
        val app = NamedPhone().open()
        val jade = AddressType.entries.map { app.addHardware(WalletKind.JADE, JADE_FP, it).name }
        assertEquals(listOf("กระเป๋า Jade", "กระเป๋า Jade 2", "กระเป๋า Jade 3", "กระเป๋า Jade 4"), jade)
        assertEquals("กระเป๋า Trezor", app.addHardware(WalletKind.TREZOR_SAFE7, SAFE7_FP).name)
        assertEquals("กระเป๋าใช้จ่าย", app.addSingleSig("cccc0003").name)
        assertEquals(HardwareRemoval.Removed, app.hardware.remove("hw_1") { true })
        assertEquals("กระเป๋า Jade 5", app.addHardware(WalletKind.JADE, "dddd0004").name)
    }

    @Test
    fun severalKeyWalletsAreNumberedAsBefore(): Unit = runBlocking {
        val app = NamedPhone().open()
        val keys = app.threeKeys()
        assertEquals("Wallet 1", app.wizard().nextWalletName())
        assertEquals("Wallet 1", app.addVault(keys).name)
        assertEquals("Wallet 2", app.importedVault(2, "_.bsms"), "a file with no name in it")
        assertEquals("Family vault", app.importedVault(3, "Family_vault.bsms"))
        assertEquals(VaultRemoval.Removed, app.vaults.remove("vault_2") { true })
        assertEquals("Wallet 4", app.wizard().nextWalletName(), "a removed wallet's number never comes back")
        assertEquals("Wallet 4", app.wizard().importName(".bsms"))
        assertEquals("Wallet 4", app.importedVault(4, ".bsms"))
    }

    @Test
    fun theHighestNumberAUserCanTypeNeverOverflowsTheNextName(): Unit = runBlocking {
        for (typed in listOf("2147483647", "2147483646", "2147483648", "9223372036854775807", "99999999999999999999")) {
            val app = NamedPhone().open()
            val keys = app.threeKeys()
            val first = app.addSingleSig(JADE_FP, AddressType.LEGACY)
            val jade = app.addHardware(WalletKind.JADE, JADE_FP)
            val trezor = app.addHardware(WalletKind.TREZOR_SAFE7, SAFE7_FP)
            val vault = app.addVault(keys)
            assertEquals(NameSave.Saved, app.names.rename(NameTarget.SingleSig(first.id), "กระเป๋า $typed"))
            assertEquals(NameSave.Saved, app.names.rename(NameTarget.Hardware(jade.id), "กระเป๋า Jade $typed"))
            assertEquals(NameSave.Saved, app.names.rename(NameTarget.Hardware(trezor.id), "กระเป๋า Trezor $typed"))
            assertEquals(NameSave.Saved, app.names.rename(NameTarget.Vault(vault.id), "Wallet $typed"))

            val types = listOf(AddressType.NESTED_SEGWIT, AddressType.TAPROOT)
            val phoneNames = types.map { app.addSingleSig("cccc0003", it).name }
            val jadeNames = types.map { app.addHardware(WalletKind.JADE, "dddd0004", it).name }
            val trezorNames = types.map { app.addHardware(WalletKind.TREZOR_SAFE7, "eeee0005", it).name }
            val vaultNames = (2..3).map { app.importedVault(it, "_") }
            assertTrue(phoneNames.all { it == "กระเป๋าใช้จ่าย" || it.matches(Regex("กระเป๋า [1-9][0-9]*")) }, "$typed: $phoneNames")
            assertTrue(jadeNames.all { it.matches(Regex("กระเป๋า Jade( [1-9][0-9]*)?")) }, "$typed: $jadeNames")
            assertTrue(trezorNames.all { it.matches(Regex("กระเป๋า Trezor( [1-9][0-9]*)?")) }, "$typed: $trezorNames")
            assertEquals(listOf("Wallet 2", "Wallet 3"), vaultNames, typed)
            assertEquals(app.walletNames().size, app.walletNames().toSet().size, "$typed: ${app.walletNames()}")
        }
    }

    @Test
    fun aNewWalletNeverTakesANameTheUserGaveAWalletOfAnotherKind(): Unit = runBlocking {
        val next = listOf("กระเป๋าใช้จ่าย", "กระเป๋า 2", "กระเป๋า 3", "กระเป๋า Jade", "กระเป๋า Jade 2", "กระเป๋า Trezor", "กระเป๋า Trezor 2", "Wallet 2", "Wallet 3")
        for (given in next) for (kind in listOf("phone", "device", "several-key")) {
            val app = NamedPhone().open()
            val keys = app.threeKeys()
            val target = when (kind) {
                "phone" -> NameTarget.SingleSig(app.addSingleSig(JADE_FP, AddressType.LEGACY).id)
                "device" -> NameTarget.Hardware(app.addHardware(WalletKind.JADE, JADE_FP, AddressType.TAPROOT).id)
                else -> NameTarget.Vault(app.addVault(keys).id)
            }
            assertEquals(NameSave.Saved, app.names.rename(target, given), "$given, $kind")
            val types = listOf(AddressType.NATIVE_SEGWIT, AddressType.NESTED_SEGWIT)
            types.forEach { app.addSingleSig("cccc0003", it) }
            types.forEach { app.addHardware(WalletKind.JADE, "dddd0004", it) }
            types.forEach { app.addHardware(WalletKind.TREZOR_SAFE7, "eeee0005", it) }
            for (n in 2..4) {
                val shown = app.wizard().nextWalletName()
                assertEquals(shown, app.importedVault(n, "_"), "Review shows the name the wallet gets")
            }
            val names = app.walletNames()
            assertEquals(names.size, names.toSet().size, "$given on a $kind wallet: $names")
            assertEquals(given, app.names.of(target), "the name the user gave stays")
        }
    }

    @Test
    fun aNewPhoneKeyNeverTakesANameTheUserGaveAnotherKey(): Unit = runBlocking {
        for (given in listOf("มือถือของฉัน", "มือถือ 11")) {
            val phone = NamedPhone()
            val app = phone.open()
            app.addDeviceKey(WalletKind.JADE, JADE_FP, "มือถือของฉัน")
            val safe7 = app.addDeviceKey(WalletKind.TREZOR_SAFE7, SAFE7_FP, if (given == "มือถือของฉัน") "Trezor" else given)
            val key = app.importKey(1)
            val name = app.names.of(key)
            assertEquals(3, app.keyNames().toSet().size, "${app.keyNames()}")
            assertEquals(NameSave.Saved, app.names.rename(safe7, "Trezor ในตู้เซฟ"))
            assertEquals(name, app.names.of(key), "it keeps the name it got when another key gives one up")
            assertEquals(name, phone.open().names.of(key), "the next launch")
        }
    }

    @Test
    fun everyPlaceGetsItsOwnNameBesideNamesThatLookAutomatic(): Unit = runBlocking {
        val phone = NamedPhone()
        val app = phone.open()
        app.addDeviceKey(WalletKind.JADE, JADE_FP, "มือถือของฉัน")
        app.addDeviceKey(WalletKind.TREZOR_SAFE7, SAFE7_FP, "มือถือ 2147483647")
        val first = app.importKey(1)
        assertEquals(NameSave.Saved, app.names.rename(first, "มือถือ 7"))
        (2..10).forEach { app.importKey(it) }
        val names = app.keyNames()
        assertEquals(12, names.size)
        assertEquals(12, names.toSet().size, "$names")
        assertEquals("มือถือ 2", names[1], "a place whose automatic name is free gets it")
        assertEquals(names, phone.open().keyNames())
    }

    @Test
    fun aNewPhoneKeyDoesNotTakeTheNameOfAKeyThatDidNotOpen(): Unit = runBlocking {
        val phone = NamedPhone()
        val app = phone.open()
        val first = app.importKey(1)
        assertEquals(NameSave.Saved, app.names.rename(first, "มือถือ 2"))
        phone.shelf.places.getValue(first.place).read = ReadResult.Unreadable
        val next = phone.open()
        val second = next.importKey(2)
        assertEquals("มือถือ 2", next.wallets.brokenKeys.single().name)
        assertNotEquals("มือถือ 2", next.names.of(second))
    }

    @Test
    fun aPhoneKeyMadeWithCreateGetsAFreeNameBeforeItsPageShowsIt(): Unit = runBlocking {
        val phone = NamedPhone()
        val app = phone.open()
        app.addDeviceKey(WalletKind.JADE, JADE_FP, "มือถือของฉัน")
        val w = app.createKey(wordsOfKey(1))
        val shown = w.session.keyName
        assertNotEquals("มือถือของฉัน", shown)
        w.session.changeNewKeyPassphrase("a passphrase")
        app.book.sync()
        assertEquals(shown, w.session.keyName, "a passphrase keeps it")
        assertEquals(listOf(shown, "มือถือของฉัน"), phone.open().keyNames())
    }
}

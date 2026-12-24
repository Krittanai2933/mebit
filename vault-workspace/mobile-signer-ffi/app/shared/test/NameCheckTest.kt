package com.mebit.app.data

import com.mebit.app.Place
import com.mebit.app.ReadResult
import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.HwAccountKey
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.WalletKind
import kotlinx.coroutines.runBlocking
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

private const val JADE_FP = "aaaa0001"
private const val LONG = "กระเป๋าที่มาจากไฟล์และชื่อยาวกว่าสี่สิบตัวอักษร"

private fun mock(n: Int, label: String) =
    SavedKey("key_${n}_cccc000$n", label, "cccc000$n", "tpub-mock-$n", multisigAccount(KeyNetwork.TEST), KeySourceLabel.Jade, verified = true, isMock = true)

/** What [Names.check] says, beside the [Names.rename] that follows it. */
class NameCheckTest {
    private val phoneKey = NameTarget.PhoneKey(Place.FIRST)

    /**
     * Two phone keys, two Jades that both have the automatic name, two mock keys that share a name, a wallet of each one-key kind, and a
     * wallet whose name came from a file and is longer than a typed one gets.
     */
    private suspend fun phone(): Pair<NamedPhone, NamedApp> {
        val phone = NamedPhone()
        val app = phone.open()
        app.importKey(1)
        app.importKey(2)
        app.addDeviceKey(WalletKind.JADE, JADE_FP)
        app.addDeviceKey(WalletKind.JADE, "aaaa0003")
        app.book.edit { it.copy(keys = it.keys + mock(8, "Jade · จำลอง") + mock(9, "Jade · จำลอง")) }
        val long = app.addSingleSig(JADE_FP)
        app.book.edit { b -> b.copy(singleSigs = b.singleSigs.map { if (it.id == long.id) it.copy(name = LONG) else it }) }
        app.addHardware(WalletKind.JADE, "aaaa0003")
        return phone to app
    }

    private fun NamedApp.targets(): List<NameTarget> = listOf(phoneKey, NameTarget.PhoneKey(Place.parse(2)!!)) +
        book.current.keys.map { NameTarget.SavedKey(it.id) } +
        book.current.singleSigs.map { NameTarget.SingleSig(it.id) } +
        book.current.hardware.map { NameTarget.Hardware(it.id) }

    /** The check's answer, after making sure that it changed neither the book nor the stored text. */
    private fun NamedPhone.check(app: NamedApp, target: NameTarget, typed: String, case: String): NameSave {
        val book = app.book.current
        val stored = this.book.text
        val writes = this.book.writes
        val answer = app.names.check(target, typed)
        assertEquals(book, app.book.current, case)
        assertEquals(stored, this.book.text, case)
        assertEquals(writes, this.book.writes, case)
        return answer
    }

    @Test
    fun theCheckAnswersForEachThingAUserCanName(): Unit = runBlocking {
        val (phone, app) = phone()
        val jade = NameTarget.SavedKey(app.book.current.keys.first().id)
        val mock = NameTarget.SavedKey(mock(8, "").id)
        val wallet = NameTarget.SingleSig(app.book.current.singleSigs.single().id)
        val cases = listOf(
            Triple(jade, "ออมทรัพย์", NameSave.Saved),
            Triple(jade, "มือถือ 2", NameSave.Taken),
            Triple(jade, "\u200B มือถือ 2 ", NameSave.Taken),
            Triple(jade, "Jade ของฉัน", NameSave.Saved), // unchanged, though the other Jade has it too
            Triple(jade, "กระเป๋า Jade", NameSave.Saved), // a wallet's name is free for a key
            Triple(jade, " \u200B\u3164", NameSave.Blank),
            Triple(mock, "มือถือ 2", NameSave.Saved), // the ending makes it another name
            Triple(mock, "Jade", NameSave.Saved),
            Triple(mock, " · จำลอง", NameSave.Blank),
            Triple(phoneKey, "กุญแจแม่", NameSave.Saved),
            Triple(phoneKey, "มือถือของฉัน", NameSave.Saved),
            Triple(phoneKey, "Jade ของฉัน", NameSave.Taken),
            Triple(phoneKey, "", NameSave.Blank),
            Triple(wallet, "กระเป๋า Jade", NameSave.Taken),
            Triple(wallet, "Jade ของฉัน", NameSave.Saved), // a key's name is free for a wallet
            Triple(wallet, LONG, NameSave.Saved),
            Triple(wallet, "\n", NameSave.Blank),
        )
        for ((target, typed, answer) in cases) assertEquals(answer, phone.check(app, target, typed, "$target, $typed"), "$target, $typed")
        val gone = listOf(NameTarget.PhoneKey(Place.parse(3)!!), NameTarget.SavedKey("key_7_00000000"), NameTarget.SingleSig("sig_9"), NameTarget.Hardware("hw_9"), NameTarget.Vault("vault_9"))
        for (target in gone) for (typed in listOf("ออมทรัพย์", "มือถือ 2", "")) {
            assertEquals(NameSave.NotSaved, phone.check(app, target, typed, "$target"), "$target, \"$typed\"")
            assertEquals(NameSave.NotSaved, app.names.rename(target, typed), "$target, \"$typed\"")
        }
    }

    @Test
    fun theCheckSaysWhatTheRenameAfterItDoes(): Unit = runBlocking {
        val forty = "ก".repeat(40)
        val typed = listOf(
            "ออมทรัพย์", " ออมทรัพย์\u200B", "ออมทรัพย์ · จำลอง", "มือถือของฉัน", "มือถือ 2", "Jade ของฉัน", "Jade", "Jade · จำลอง", "กระเป๋า Jade", LONG, LONG + "ๆ",
            forty, forty + "ข", forty + "ขค", "a".repeat(32), "a".repeat(33), "a".repeat(39) + " b", "a".repeat(39), "a".repeat(39) + "\uD83C\uDFE0",
            "", "   ", "\u200B", "\u3164\uFE0F", "\n", " · จำลอง", "\u2764\uFE0F",
        )
        val answers = mutableMapOf<NameSave, Int>()
        for (seed in 1..8) {
            val random = Random(seed)
            val (phone, app) = phone()
            val targets = app.targets() + NameTarget.SavedKey("key_7_00000000")
            repeat(120) { step ->
                val target = targets.random(random)
                val text = typed.random(random)
                val case = "seed $seed, step $step, $target, \"$text\""
                val shown = app.names.of(target)
                val answer = phone.check(app, target, text, case)
                assertEquals(answer, app.names.rename(target, text), case)
                if (answer != NameSave.Saved) assertEquals(shown, app.names.of(target), case)
                answers[answer] = (answers[answer] ?: 0) + 1
            }
        }
        for (answer in NameSave.entries) assertTrue((answers[answer] ?: 0) >= 20, "$answer came too rarely to prove anything: $answers")
    }

    @Test
    fun theCheckCountsTheNameOfAKeyThatDidNotOpen(): Unit = runBlocking {
        val phone = NamedPhone()
        phone.open().apply {
            importKey(1)
            names.rename(importKey(2), "กุญแจพ่อ")
        }
        phone.shelf.places.getValue(Place.parse(2)!!).read = ReadResult.Unreadable
        val app = phone.open()
        assertEquals(NameSave.Taken, phone.check(app, phoneKey, "กุญแจพ่อ", "a broken key"))
        assertEquals(NameSave.Taken, app.names.rename(phoneKey, "กุญแจพ่อ"))
    }

    @Test
    fun textThatComesOutAsTheNameItHasSavesAndWritesNothing(): Unit = runBlocking {
        val (phone, app) = phone()
        val jade = NameTarget.SavedKey(app.book.current.keys.first().id)
        val mock = NameTarget.SavedKey(mock(8, "").id)
        val forty = "ก".repeat(40)
        val cases = listOf(
            Triple(jade, forty, listOf(forty, forty + "ข", " $forty ยาวไป")),
            Triple(jade, "a".repeat(39), listOf("a".repeat(39) + " b", "a".repeat(39) + "\uD83C\uDFE0")),
            Triple(phoneKey, "b".repeat(40), listOf("b".repeat(41))),
            Triple(NameTarget.Hardware(app.book.current.hardware.single().id), "c".repeat(40), listOf("c".repeat(99))),
            Triple(mock, "Jade · จำลอง", listOf("Jade", "Jade · จำลอง", " Jade \u200B", "Jade\u200B · จำลอง")),
            Triple(mock, "d".repeat(32) + " · จำลอง", listOf("d".repeat(32), "d".repeat(50))),
        )
        for ((target, name, typed) in cases) {
            assertEquals(NameSave.Saved, app.names.rename(target, name))
            assertEquals(name, app.names.of(target))
            phone.book.failWrite = true // so a write would also show as NotSaved
            val writes = phone.book.writes
            val stored = phone.book.text
            for (text in typed) {
                assertEquals(NameSave.Saved, app.names.check(target, text), text)
                assertEquals(NameSave.Saved, app.names.rename(target, text), text)
                assertEquals(name, app.names.of(target), text)
            }
            assertEquals(stored, phone.book.text)
            phone.book.failWrite = false
            for (text in typed) app.names.rename(target, text)
            assertEquals(writes, phone.book.writes, "$target, $name")
        }
    }

    /**
     * The order NavGraph's saveHardwareWallet runs when Confirm Key names the saved device [key] on the way to its one-key wallet: the
     * name is checked, the wallet is added, and only then is the key renamed. Null when the name was refused.
     */
    private suspend fun NamedApp.saveDeviceWallet(key: NameTarget.SavedKey, label: String, read: HwAccountKey, beforeTheRename: () -> Unit = {}): HardwareAdd? {
        if (names.check(key, label) != NameSave.Saved) return null
        val added = hardware.add(WalletKind.JADE, AddressType.NATIVE_SEGWIT, read)
        if (added is HardwareAdd.Added) {
            beforeTheRename()
            names.rename(key, label)
        }
        return added
    }

    private class Device(val phone: NamedPhone, val app: NamedApp, val key: NameTarget.SavedKey) {
        val read = app.accountKey(JADE_FP, AddressType.NATIVE_SEGWIT)

        suspend fun shows(keys: List<String>, wallets: List<String>, case: String) {
            for ((run, a) in listOf("this run" to app, "the next launch" to phone.open())) {
                assertEquals(keys, a.keyNames(), "$case, $run")
                assertEquals(wallets, a.walletNames(), "$case, $run")
            }
        }
    }

    private suspend fun device(): Device {
        val phone = NamedPhone()
        val app = phone.open()
        app.importKey(1)
        return Device(phone, app, app.addDeviceKey(WalletKind.JADE, JADE_FP))
    }

    @Test
    fun aDevicesKeyTakesItsNewNameWithItsOneKeyWallet(): Unit = runBlocking {
        val d = device()
        assertIs<HardwareAdd.Added>(d.app.saveDeviceWallet(d.key, " Jade บนโต๊ะ ", d.read))
        d.shows(listOf("มือถือของฉัน", "Jade บนโต๊ะ"), listOf("กระเป๋า Jade"), "added")
    }

    @Test
    fun aRefusedNameAddsNoOneKeyWallet(): Unit = runBlocking {
        for (label in listOf("มือถือของฉัน", "\u200Bมือถือของฉัน", "\u3164")) {
            val d = device()
            val stored = d.phone.book.text
            assertEquals(null, d.app.saveDeviceWallet(d.key, label, d.read))
            assertEquals(stored, d.phone.book.text)
            d.shows(listOf("มือถือของฉัน", "Jade ของฉัน"), emptyList(), label)
        }
    }

    @Test
    fun aOneKeyWalletThatIsNotAddedLeavesTheKeysName(): Unit = runBlocking {
        val keys = listOf("มือถือของฉัน", "Jade ของฉัน")
        device().let { d ->
            d.app.addHardware(WalletKind.JADE, JADE_FP)
            assertEquals("กระเป๋า Jade", assertIs<HardwareAdd.Duplicate>(d.app.saveDeviceWallet(d.key, "Jade บนโต๊ะ", d.read)).name)
            d.shows(keys, listOf("กระเป๋า Jade"), "the device has this wallet")
        }
        device().let { d ->
            d.app.addSingleSig(JADE_FP)
            assertIs<HardwareAdd.Duplicate>(d.app.saveDeviceWallet(d.key, "Jade บนโต๊ะ", d.read))
            d.shows(keys, listOf("กระเป๋าใช้จ่าย"), "a phone wallet has this key")
        }
        device().let { d ->
            val other = HwAccountKey(d.read.xpub, d.read.masterFingerprint, oneKeyPath(AddressType.TAPROOT, KeyNetwork.TEST))
            assertIs<HardwareAdd.Unreadable>(d.app.saveDeviceWallet(d.key, "Jade บนโต๊ะ", other))
            d.shows(keys, emptyList(), "read at another path")
        }
        device().let { d ->
            d.phone.book.failWrite = true
            assertEquals(HardwareAdd.NotSaved, d.app.saveDeviceWallet(d.key, "Jade บนโต๊ะ", d.read))
            d.phone.book.failWrite = false
            d.shows(keys, emptyList(), "the book could not be written")
            assertIs<HardwareAdd.Added>(d.app.saveDeviceWallet(d.key, "Jade บนโต๊ะ", d.read), "the same tap again")
            d.shows(listOf("มือถือของฉัน", "Jade บนโต๊ะ"), listOf("กระเป๋า Jade"), "the same tap again")
        }
    }

    @Test
    fun aRenameThatFailsAfterTheOneKeyWalletIsAddedKeepsTheWalletAndTheOldName(): Unit = runBlocking {
        val d = device()
        assertIs<HardwareAdd.Added>(d.app.saveDeviceWallet(d.key, "Jade บนโต๊ะ", d.read) { d.phone.book.failWrite = true })
        d.phone.book.failWrite = false
        d.shows(listOf("มือถือของฉัน", "Jade ของฉัน"), listOf("กระเป๋า Jade"), "the rename failed")
        assertEquals(NameSave.Saved, d.app.names.rename(d.key, "Jade บนโต๊ะ"), "it can still be renamed")
    }
}

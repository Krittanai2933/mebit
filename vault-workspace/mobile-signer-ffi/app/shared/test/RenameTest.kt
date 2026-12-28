package com.mebit.app.data

import com.mebit.app.Place
import com.mebit.app.ReadResult
import com.mebit.app.feature.vault.vaultKeyRows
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
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

private const val JADE_FP = "aaaa0001"
private const val SAFE7_FP = "bbbb0002"

/** One of each thing a user can name, on one phone: a phone key, a Jade's and a Safe 7's, and a wallet of each kind over them. */
private class Family(val phone: NamedPhone, val app: NamedApp, val targets: List<NameTarget>) {
    val phoneKey = targets[0] as NameTarget.PhoneKey
    val jadeKey = targets[1]
    val safe7Key = targets[2]
    val singleSig = targets[3]
    val jadeWallet = targets[4]
    val vault = targets[5]
}

private suspend fun family(): Family {
    val phone = NamedPhone()
    val app = phone.open()
    val phoneKey = app.importKey(1)
    val jade = app.addDeviceKey(WalletKind.JADE, JADE_FP)
    val safe7 = app.addDeviceKey(WalletKind.TREZOR_SAFE7, SAFE7_FP)
    val singleSig = app.addSingleSig(app.fingerprintAt(phoneKey))
    val jadeWallet = app.addHardware(WalletKind.JADE, JADE_FP)
    val vault = app.addVault()
    return Family(phone, app, listOf(phoneKey, jade, safe7, NameTarget.SingleSig(singleSig.id), NameTarget.Hardware(jadeWallet.id), NameTarget.Vault(vault.id)))
}

/** The book with every name left out: the ids, keys, descriptors, addresses, numbers and settings a rename must leave alone. */
private fun VaultBook.nameless() = copy(
    keys = keys.map { it.copy(label = "") },
    singleSigs = singleSigs.map { it.copy(name = "") },
    hardware = hardware.map { it.copy(name = "") },
    vaults = vaults.map { it.copy(name = "") },
    phoneKeyNames = emptyMap(),
)

class RenameTest {
    @Test
    fun aRenamedPhoneKeyShowsItsNameEverywhereAndAfterALaunch(): Unit = runBlocking {
        val f = family()
        assertEquals(NameSave.Saved, f.app.names.rename(f.phoneKey, "กุญแจแม่"))
        for ((run, app) in listOf("this run" to f.app, "the next launch" to f.phone.open())) {
            assertEquals("กุญแจแม่", app.names.of(f.phoneKey), run)
            assertEquals(listOf("กุญแจแม่", "Jade ของฉัน", "Trezor Safe 7 ของฉัน"), app.keyNames(), "the Keyring, $run")
            assertEquals(listOf("กุญแจแม่", "Jade ของฉัน", "Trezor Safe 7 ของฉัน"), vaultKeyRows(app.vaults.created.single(), app.keyring.keys).map { it.name }, "the several-key wallet's rows, $run")
            val card = assertIs<PhoneKeyLink.Present>(app.singleSigs.keyLink(app.singleSigs.all.single()), run)
            assertEquals("กุญแจแม่", card.key.session.keyName, "the single-sig card and its chooser row, $run")
            assertEquals("กุญแจแม่", app.wizard().device(app.keyring.keys)?.label, "the create wizard's Choose Key, $run")
        }
    }

    @Test
    fun aRenamedDeviceKeyShowsItsNameEverywhereAndAfterALaunch(): Unit = runBlocking {
        val f = family()
        f.app.addHardware(WalletKind.TREZOR_SAFE7, SAFE7_FP)
        assertEquals(NameSave.Saved, f.app.names.rename(f.jadeKey, "Jade บนโต๊ะ"))
        assertEquals(NameSave.Saved, f.app.names.rename(f.safe7Key, "Trezor ในตู้เซฟ"))
        for ((run, app) in listOf("this run" to f.app, "the next launch" to f.phone.open())) {
            assertEquals(listOf("Jade บนโต๊ะ", "Trezor ในตู้เซฟ"), listOf(app.names.of(f.jadeKey), app.names.of(f.safe7Key)), run)
            assertEquals(listOf("มือถือของฉัน", "Jade บนโต๊ะ", "Trezor ในตู้เซฟ"), app.keyNames(), "the Keyring, $run")
            assertEquals(listOf("มือถือของฉัน", "Jade บนโต๊ะ", "Trezor ในตู้เซฟ"), vaultKeyRows(app.vaults.created.single(), app.keyring.keys).map { it.name }, "the several-key wallet's rows, $run")
            assertEquals(listOf("Jade บนโต๊ะ", "Trezor ในตู้เซฟ"), app.hardware.all.map { hardwareKeyName(it, app.keyring.keys) }, "each device wallet's key line, $run")
        }
    }

    @Test
    fun aRenamedWalletOfEachKindShowsItsNameEverywhereAndAfterALaunch(): Unit = runBlocking {
        val f = family()
        // Taken before the rename, as a screen that is open holds them.
        val phoneChain = f.app.singleSigs.chain(f.app.singleSigs.all.single())
        val jadeChain = f.app.hardware.chain(f.app.hardware.all.single())
        assertEquals(listOf("กระเป๋าใช้จ่าย", "กระเป๋า Jade", "Wallet 1"), f.app.walletNames())

        assertEquals(NameSave.Saved, f.app.names.rename(f.singleSig, "ค่าขนม"))
        assertEquals(NameSave.Saved, f.app.names.rename(f.jadeWallet, "ออมทรัพย์"))
        assertEquals(NameSave.Saved, f.app.names.rename(f.vault, "กองกลางบ้าน"))

        assertEquals("ค่าขนม", phoneChain.wallet.name, "what the open Receive, Send and Review of the phone wallet read")
        assertEquals("ออมทรัพย์", jadeChain.wallet.name, "what those of the Jade wallet read")
        assertEquals("กองกลางบ้าน", f.app.vaults.selectedVault()?.name, "what the several-key wallet's pages read")
        for ((run, app) in listOf("this run" to f.app, "the next launch" to f.phone.open())) {
            assertEquals(listOf("ค่าขนม", "ออมทรัพย์", "กองกลางบ้าน"), listOf(f.singleSig, f.jadeWallet, f.vault).map(app.names::of), run)
            assertEquals(listOf("ค่าขนม", "ออมทรัพย์", "กองกลางบ้าน"), app.walletNames(), "the Wallet list and the chooser, $run")
            assertEquals("ค่าขนม", app.singleSigs.chain(app.singleSigs.all.single()).wallet.name, run)
            assertEquals("ออมทรัพย์", app.hardware.chain(app.hardware.all.single()).wallet.name, run)
            assertEquals(listOf("ค่าขนม", "กองกลางบ้าน"), app.book.current.walletsUsing(app.fingerprintAt(f.phoneKey)), "the phone key's delete sheet, $run")
            assertEquals(listOf("ออมทรัพย์", "กองกลางบ้าน"), app.book.current.walletsUsing(JADE_FP), "the Jade key's delete sheet, $run")
        }
    }

    @Test
    fun aWalletAlreadyOnThePhoneIsRefusedUnderItsNewName(): Unit = runBlocking {
        val f = family()
        f.app.names.rename(f.singleSig, "ค่าขนม")
        f.app.names.rename(f.jadeWallet, "ออมทรัพย์")
        f.app.names.rename(f.vault, "กองกลางบ้าน")
        val phoneFp = f.app.fingerprintAt(f.phoneKey)
        assertEquals(SingleSigAdd.Duplicate("ค่าขนม"), f.app.singleSigs.add(AddressType.NATIVE_SEGWIT, f.app.accountKey(phoneFp, AddressType.NATIVE_SEGWIT)))
        assertEquals(HardwareAdd.Duplicate("ออมทรัพย์"), f.app.hardware.add(WalletKind.JADE, AddressType.NATIVE_SEGWIT, f.app.accountKey(JADE_FP, AddressType.NATIVE_SEGWIT)))
        val keys = f.app.keyring.keys
        val file = WalletImport(walletDescriptor(2, keys), WalletShape(2u, keys.map { WalletKey(it.fingerprint, it.derivationPath, it.xpub) }, "addr", 0uL), WalletFileFormat.BSMS, null)
        assertEquals(ImportSaved.Duplicate("กองกลางบ้าน"), f.app.wizard().import(file, "another name.bsms", keys))
    }

    @Test
    fun aRemovedWalletsOpenScreenKeepsTheNameItWasOpenedWith(): Unit = runBlocking {
        val f = family()
        val chain = f.app.singleSigs.chain(f.app.singleSigs.all.single())
        assertEquals(SingleSigRemoval.Removed, f.app.singleSigs.remove(f.app.singleSigs.all.single().id) { true })
        assertEquals("กระเป๋าใช้จ่าย", chain.wallet.name, "a screen still drawn for one frame has a wallet to draw")
        assertNull(f.app.names.of(f.singleSig))
        assertEquals(NameSave.NotSaved, f.app.names.rename(f.singleSig, "ค่าขนม"), "a wallet that is gone takes no name")
    }

    @Test
    fun aRenameChangesNothingButTheName(): Unit = runBlocking {
        val f = family()
        val app = f.app
        app.addSingleSig(app.fingerprintAt(f.phoneKey), AddressType.TAPROOT)
        val (native, taproot) = app.singleSigs.all
        val jade = app.hardware.all.single()
        val vault = app.vaults.created.single()
        app.book.edit { it.copy(appLock = true) }

        // A payment of unknown outcome on the taproot wallet and on the several-key wallet, and payments held for Review on the two others.
        f.phone.guards.text = "${taproot.guardKey} $SIGNED_TXID 1000 $SIGNED_HEX\n"
        f.phone.vaultGuards.text = "${vaultGuardKey(vault)} $SIGNED_TXID 1000 $SIGNED_HEX\n"
        val nativeChain = app.singleSigs.chain(native).apply { refresh() }
        val taprootChain = app.singleSigs.chain(taproot).apply { refresh() }
        val jadeChain = app.hardware.chain(jade).apply { refresh() }
        assertTrue(nativeChain.prepare(10_000L, 5L, "tb1qdest"))
        assertTrue(jadeChain.draft("tb1qdest", 10_000L, 5L))
        val heldSend = assertNotNull(nativeChain.heldSend)
        val heldPayment = assertNotNull(jadeChain.payment)
        val unsettled = assertNotNull(taprootChain.unconfirmedSend)
        val nativeDraft = app.singleSigs.sendDraft(native)
        val jadeDraft = app.hardware.sendDraft(jade)

        val before = app.book.current.nameless()
        val guards = f.phone.guards.text
        val vaultGuards = f.phone.vaultGuards.text
        val guardKeys = app.guardKeys()
        val keyStores = f.phone.keyStoreActivity()
        val fingerprints = app.keyring.keys.map { Triple(it.id, it.fingerprint, it.xpub) }

        for ((i, target) in (f.targets + NameTarget.SingleSig(taproot.id)).withIndex()) {
            assertEquals(NameSave.Saved, app.names.rename(target, "ชื่อใหม่ $i"))
            assertEquals("ชื่อใหม่ $i", app.names.of(target))
        }

        assertEquals(before, app.book.current.nameless(), "ids, descriptors, addresses, BSMS texts, key ids, fingerprints, numbers and App Lock")
        assertEquals(fingerprints, app.keyring.keys.map { Triple(it.id, it.fingerprint, it.xpub) })
        assertEquals(guardKeys, app.guardKeys())
        assertEquals(guards, f.phone.guards.text, "the one-key pay-twice guards")
        assertEquals(vaultGuards, f.phone.vaultGuards.text, "the several-key pay-twice guards")
        assertEquals(keyStores, f.phone.keyStoreActivity(), "no key's record is written and no pairing either")

        val (nativeNow, taprootNow) = app.singleSigs.all
        assertSame(nativeChain, app.singleSigs.chain(nativeNow), "the open wallet stays the open wallet")
        assertSame(jadeChain, app.hardware.chain(app.hardware.all.single()))
        assertSame(nativeDraft, app.singleSigs.sendDraft(nativeNow), "what was typed in Send stays")
        assertSame(jadeDraft, app.hardware.sendDraft(app.hardware.all.single()))
        assertSame(heldSend, nativeChain.heldSend, "the payment on Review stays")
        assertSame(heldPayment, jadeChain.payment)
        assertEquals(unsettled, app.singleSigs.chain(taprootNow).unconfirmedSend)
        assertFalse(app.singleSigs.chain(taprootNow).prepare(10_000L, 5L, "tb1qdest"), "a payment of unknown outcome still stops the next one")
        assertTrue(nativeChain.balanceKnown && jadeChain.balanceKnown, "the balances read before stay")

        val next = f.phone.open()
        assertEquals(before, next.book.current.nameless(), "the next launch")
        assertEquals(VaultsHealth.Ok, next.book.health)
        assertEquals(guardKeys, next.guardKeys())
        assertEquals(true, next.wallets.appLockInForce(next.book))
    }

    @Test
    fun aHeldPaymentStillGoesOutAfterItsWalletIsRenamed(): Unit = runBlocking {
        val f = family()
        val chain = f.app.singleSigs.chain(f.app.singleSigs.all.single()).apply { refresh() }
        assertTrue(chain.prepare(10_000L, 5L, "tb1qdest"))
        assertEquals(NameSave.Saved, f.app.names.rename(f.singleSig, "ค่าขนม"))
        assertEquals(SIGNED_TXID, chain.post(formOf("tb1qdest", 10_000L))?.txid)
        assertEquals(SIGNED_TXID, chain.lastSent?.txid)
    }

    @Test
    fun aBlankNameIsRefusedAndTheNameStays(): Unit = runBlocking {
        val f = family()
        val blank = mapOf(
            "nothing" to "",
            "spaces" to "   ",
            "a no-break space" to "\u00A0",
            "newlines and a tab" to "\n\r\t",
            "control characters" to "\u0000\u0007\u001B",
            "a zero-width space" to "\u200B",
            "a joiner, a byte order mark and spaces" to " \u200D \uFEFF ",
            "a right-to-left override" to "\u202E",
            "a variation selector" to "\uFE0F",
            "a Hangul filler" to "\u3164",
            "fillers, selectors and spaces" to " \u3164 \uFE0F\u200B\u2060 ",
        )
        for (target in f.targets) {
            val shown = f.app.names.of(target)
            val stored = f.phone.book.text
            for ((case, typed) in blank) assertEquals(NameSave.Blank, f.app.names.rename(target, typed), "$case, $target")
            assertEquals(shown, f.app.names.of(target))
            assertEquals(stored, f.phone.book.text, "nothing is written")
        }
    }

    @Test
    fun aNameIsTrimmedAndKeptOnOneLine(): Unit = runBlocking {
        val f = family()
        val typed = listOf(
            "  ออมทรัพย์  " to "ออมทรัพย์",
            "\u200Bออมทรัพย์\u200B \n" to "ออมทรัพย์",
            "ออม\nทรัพย์" to "ออม ทรัพย์",
            "ออม\tทรัพย์\u0000" to "ออม ทรัพย์",
            "บ้าน  2" to "บ้าน  2",
            "\uD83C\uDFE0 บ้าน" to "\uD83C\uDFE0 บ้าน",
        )
        for (target in f.targets) {
            for ((text, name) in typed) {
                assertEquals(NameSave.Saved, f.app.names.rename(target, text), "$target")
                assertEquals(name, f.app.names.of(target), "$target")
            }
            f.app.names.rename(target, "ชื่อของ ${f.targets.indexOf(target)}") // so the next target can take the same names
        }
    }

    @Test
    fun aNameThatCanBeSeenKeepsItsInvisibleParts(): Unit = runBlocking {
        val f = family()
        for (name in listOf("\u2764\uFE0F", "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67", "\u2764", "1\uFE0F\u20E3")) for (target in f.targets.take(1) + f.targets.last()) {
            assertEquals(NameSave.Saved, f.app.names.rename(target, name))
            assertEquals(name, f.app.names.of(target))
            assertEquals(name, f.phone.open().names.of(target))
        }
    }

    @Test
    fun aNameIsCutAtFortyWithoutBreakingItsLastLetter(): Unit = runBlocking {
        val f = family()
        val a = "a"
        val cases = listOf(
            Triple("forty stay", a.repeat(40), a.repeat(40)),
            Triple("the forty-first goes", a.repeat(41), a.repeat(40)),
            Triple("a pasted paragraph", a.repeat(4_000), a.repeat(40)),
            Triple("an emoji that fits", a.repeat(38) + "\uD83D\uDE00", a.repeat(38) + "\uD83D\uDE00"),
            Triple("an emoji at the cut", a.repeat(39) + "\uD83D\uDE00", a.repeat(39)),
            Triple("a vowel above that fits", a.repeat(38) + "กี", a.repeat(38) + "กี"),
            Triple("a vowel above at the cut", a.repeat(39) + "กี", a.repeat(39)),
            Triple("a tone mark over a vowel at the cut", a.repeat(38) + "กี่", a.repeat(38)),
            Triple("a vowel after its letter at the cut", a.repeat(39) + "กา", a.repeat(39)),
            Triple("sara am after a tone mark at the cut", a.repeat(38) + "น้ำ", a.repeat(38)),
            Triple("a vowel written before its letter at the cut", a.repeat(39) + "เก", a.repeat(39)),
            Triple("a word that ends at the cut", a.repeat(39) + " ก", a.repeat(39)),
            Triple("a Latin accent at the cut", a.repeat(39) + "e\u0301", a.repeat(39)),
        )
        for (target in f.targets) {
            for ((case, typed, name) in cases) {
                assertEquals(NameSave.Saved, f.app.names.rename(target, typed), case)
                assertEquals(name, f.app.names.of(target), case)
            }
            f.app.names.rename(target, "ชื่อของ ${f.targets.indexOf(target)}")
        }
    }

    @Test
    fun aHeldDownVowelKeyStillGivesAName(): Unit = runBlocking {
        val f = family()
        assertEquals(NameSave.Saved, f.app.names.rename(f.vault, "ก" + "\u0E35".repeat(60)))
        assertEquals("ก" + "\u0E35".repeat(39), f.app.names.of(f.vault))
    }

    @Test
    fun noTwoKeysShareAName(): Unit = runBlocking {
        val f = family()
        val keys = listOf(f.phoneKey, f.jadeKey, f.safe7Key)
        for (target in keys) for (other in keys - target) {
            val name = assertNotNull(f.app.names.of(target))
            val stored = f.phone.book.text
            assertEquals(NameSave.Taken, f.app.names.rename(target, " ${f.app.names.of(other)} "), "$target takes $other's")
            assertEquals(name, f.app.names.of(target))
            assertEquals(stored, f.phone.book.text)
        }
        assertEquals(NameSave.Saved, f.app.names.rename(f.phoneKey, "กุญแจแม่"))
        assertEquals(NameSave.Taken, f.app.names.rename(f.jadeKey, "กุญแจแม่"), "a name the user gave counts as an automatic one does")
        assertEquals(NameSave.Saved, f.app.names.rename(f.jadeKey, "มือถือของฉัน"), "and the automatic name it left is free")
        assertEquals(NameSave.Taken, f.app.names.rename(f.phoneKey, "มือถือของฉัน"), "until another key has it")
    }

    @Test
    fun noKeyTakesTheNameOfAPhoneKeyThatDidNotOpen(): Unit = runBlocking {
        val f = family()
        val second = f.app.importKey(2)
        val third = f.app.importKey(3)
        assertEquals(NameSave.Saved, f.app.names.rename(third, "กุญแจพ่อ"))
        for (key in listOf(second, third)) f.phone.shelf.places.getValue(key.place).read = ReadResult.Unreadable
        val app = f.phone.open()
        assertEquals(setOf(second.place, third.place), app.wallets.unopened.keys)
        assertEquals(NameSave.Taken, app.names.rename(f.jadeKey, "กุญแจพ่อ"))
        assertEquals(NameSave.Taken, app.names.rename(f.jadeKey, "มือถือ 2"))
        assertEquals(NameSave.NotSaved, app.names.rename(second, "กุญแจยาย"), "a key that did not open has no ⋯ menu to rename it from")
    }

    @Test
    fun noTwoWalletsOfAnyKindShareAName(): Unit = runBlocking {
        val f = family()
        f.app.addSingleSig(f.app.fingerprintAt(f.phoneKey), AddressType.TAPROOT)
        f.app.addHardware(WalletKind.TREZOR_SAFE7, SAFE7_FP)
        val fourth = f.app.importKey(4)
        f.app.addVault(listOf(f.app.keyring.keys.first { it.fingerprint == f.app.fingerprintAt(fourth) }) + f.app.keyring.keys.filter { it.fingerprint in listOf(JADE_FP, SAFE7_FP) })
        val wallets = f.app.singleSigs.all.map { NameTarget.SingleSig(it.id) } + f.app.hardware.all.map { NameTarget.Hardware(it.id) } + f.app.vaults.created.map { NameTarget.Vault(it.id) }
        assertEquals(6, wallets.size, "two of each kind")
        for (target in wallets) for (other in wallets - target) {
            val name = assertNotNull(f.app.names.of(target))
            assertEquals(NameSave.Taken, f.app.names.rename(target, assertNotNull(f.app.names.of(other))), "$target takes $other's")
            assertEquals(name, f.app.names.of(target))
        }
    }

    @Test
    fun aKeyAndAWalletMayShareAName(): Unit = runBlocking {
        val f = family()
        for ((key, wallet) in listOf(f.phoneKey to f.vault, f.jadeKey to f.jadeWallet, f.safe7Key to f.singleSig)) {
            assertEquals(NameSave.Saved, f.app.names.rename(key, "ชื่อร่วม"))
            assertEquals(NameSave.Saved, f.app.names.rename(wallet, "ชื่อร่วม"))
            assertEquals("ชื่อร่วม", f.app.names.of(key))
            assertEquals("ชื่อร่วม", f.app.names.of(wallet))
            f.app.names.rename(key, "$key")
            f.app.names.rename(wallet, "$wallet")
        }
    }

    @Test
    fun theUnchangedNameSavesAndWritesNothing(): Unit = runBlocking {
        val f = family()
        for (target in f.targets) {
            val stored = f.phone.book.text
            assertEquals(NameSave.Saved, f.app.names.rename(target, assertNotNull(f.app.names.of(target))), "$target")
            assertEquals(stored, f.phone.book.text)
        }
        // A file's name may be longer than the sheet lets a user type, and a Save with nothing changed must not cut it.
        val long = "ย".repeat(50)
        f.app.book.edit { b -> b.copy(vaults = b.vaults.map { it.copy(name = long) }) }
        assertEquals(NameSave.Saved, f.app.names.rename(f.vault, long))
        assertEquals(long, f.app.names.of(f.vault))
    }

    @Test
    fun swappingTwoNamesTakesAThird(): Unit = runBlocking {
        val f = family()
        for ((one, two) in listOf(f.phoneKey to f.jadeKey, f.singleSig to f.vault)) {
            val first = assertNotNull(f.app.names.of(one))
            val second = assertNotNull(f.app.names.of(two))
            assertEquals(NameSave.Taken, f.app.names.rename(one, second))
            assertEquals(NameSave.Taken, f.app.names.rename(two, first))
            assertEquals(NameSave.Saved, f.app.names.rename(one, "พักไว้"))
            assertEquals(NameSave.Saved, f.app.names.rename(two, first))
            assertEquals(NameSave.Saved, f.app.names.rename(one, second))
            assertEquals(listOf(second, first), listOf(f.app.names.of(one), f.app.names.of(two)))
        }
    }

    @Test
    fun aMockKeyKeepsItsEnding(): Unit = runBlocking {
        val f = family()
        val mock = SavedKey("key_9_cccc0003", "Jade · จำลอง", "cccc0003", "tpub-mock", multisigAccount(KeyNetwork.TEST), KeySourceLabel.Jade, verified = true, isMock = true)
        f.app.book.edit { it.copy(keys = it.keys + mock) }
        val target = NameTarget.SavedKey(mock.id)
        val cases = listOf(
            "กุญแจทดลอง" to "กุญแจทดลอง · จำลอง",
            "กุญแจทดลอง · จำลอง" to "กุญแจทดลอง · จำลอง",
            "a".repeat(40) to "a".repeat(32) + " · จำลอง",
        )
        for ((typed, name) in cases) {
            assertEquals(NameSave.Saved, f.app.names.rename(target, typed))
            assertEquals(name, f.app.names.of(target))
            assertTrue(name.length <= 40)
        }
        assertEquals(NameSave.Blank, f.app.names.rename(target, " · จำลอง"), "only the ending is no name")
        assertEquals("a".repeat(32) + " · จำลอง", f.app.names.of(target))
        f.app.addDeviceKey(WalletKind.JADE, "dddd0004", "กุญแจทดลอง")
        assertEquals(NameSave.Saved, f.app.names.rename(target, "กุญแจทดลอง"), "its ending tells it from a real key of that name")
    }

    @Test
    fun aMockKeysNameCutAtASpaceHasOneSpaceBeforeItsEnding(): Unit = runBlocking {
        val f = family()
        val mock = SavedKey("key_9_cccc0003", "Jade · จำลอง", "cccc0003", "tpub-mock", multisigAccount(KeyNetwork.TEST), KeySourceLabel.Jade, verified = true, isMock = true)
        f.app.book.edit { it.copy(keys = it.keys + mock) }
        assertEquals(NameSave.Saved, f.app.names.rename(NameTarget.SavedKey(mock.id), "a".repeat(31) + " บนโต๊ะ"))
        assertEquals("a".repeat(31) + " · จำลอง", f.app.names.of(NameTarget.SavedKey(mock.id)), "a name is trimmed where it is cut")
    }

    @Test
    fun aDeviceKeyConfirmedUnderANameNobodyCanSeeGetsItsAutomaticName(): Unit = runBlocking {
        for (label in listOf("\u200B", "\u200B\u2060  ", " \u2060\u200B", "\uFEFF", "\uFE0F", "\u3164", "\n\t", "")) {
            val phone = NamedPhone()
            val app = phone.open()
            assertTrue(app.confirmDeviceKey(WalletKind.JADE, "cccc0003", label))
            assertEquals(listOf("Jade ของฉัน"), phone.open().keyNames(), label.map { it.code.toString(16) }.toString())
        }
    }

    @Test
    fun invisibleCharactersAroundADeviceKeysNameNeitherStayNorHideThatItIsTaken(): Unit = runBlocking {
        val phone = NamedPhone()
        val app = phone.open()
        assertTrue(app.confirmDeviceKey(WalletKind.JADE, "cccc0003", "\u200Bกุญแจพ่อ\u200B"))
        assertEquals(listOf("กุญแจพ่อ"), app.keyNames())
        assertFalse(app.confirmDeviceKey(WalletKind.JADE, "dddd0004", "\u200Bกุญแจพ่อ\u200B"))
        assertEquals("มีกุญแจอื่นใช้ชื่อนี้แล้ว", app.keyring.lastError)
        assertEquals("dddd0004", app.keyring.pending?.fingerprint, "the key waits for another name")
        assertEquals(listOf("กุญแจพ่อ"), phone.open().keyNames())
    }

    @Test
    fun aMockKeyIsConfirmedWithOneEnding(): Unit = runBlocking {
        val cases = listOf(
            "\u200B" to "Jade · จำลอง", "\u3164" to "Jade · จำลอง", " · จำลอง" to "Jade · จำลอง",
            "\u200Bกุญแจพ่อ\u200B" to "กุญแจพ่อ · จำลอง", "กุญแจพ่อ · จำลอง\u200B" to "กุญแจพ่อ · จำลอง", "กุญแจพ่อ \u200B · จำลอง" to "กุญแจพ่อ · จำลอง",
        )
        for ((typed, shown) in cases) {
            val keyring = NamedPhone().open().keyring
            keyring.startHardwareMock(KeySourceLabel.Jade)
            assertTrue(keyring.confirmFingerprint(keyring.pending!!.fingerprint, typed))
            assertEquals(shown, keyring.keys.single().label, typed)
        }
    }

    @Test
    fun aDeviceKeyIsNotConfirmedUnderANameAnotherKeyHas(): Unit = runBlocking {
        val f = family()
        f.app.names.rename(f.phoneKey, "กุญแจแม่")
        for (taken in listOf("กุญแจแม่", " Trezor Safe 7 ของฉัน ")) {
            assertFalse(f.app.confirmDeviceKey(WalletKind.JADE, "cccc0003", taken), taken)
            assertNotNull(f.app.keyring.lastError, "a line says why")
            assertEquals(3, f.app.keyring.keys.size, "nothing is saved")
        }
        assertEquals("cccc0003", f.app.keyring.pending?.fingerprint, "the key waits for another name")
        assertTrue(f.app.keyring.confirmFingerprint("cccc0003", "กุญแจพ่อ"))
        assertEquals("กุญแจพ่อ", f.phone.open().keyNames().last())
    }

    @Test
    fun aNameIsNotSavedWhileTheStoredBookCannotBeUsedAndTheStoredBookIsLeftAlone(): Unit = runBlocking {
        for ((case, text, health) in listOf(
            Triple("damaged", "not a book", VaultsHealth.Damaged),
            Triple("cut short", "MV4\n6 device\n1 0\n", VaultsHealth.Damaged),
            Triple("a newer app's", "MV5\n6 device\n1 0\n", VaultsHealth.Newer),
        )) {
            // What this run holds is shown, though nothing can be saved over the stored book.
            val saved = family().app.book.current
            val phone = NamedPhone()
            phone.open().importKey(1)
            phone.book.text = text
            val app = phone.open()
            app.book.edit { saved }
            assertEquals(health, app.book.health, case)
            val targets = listOf(NameTarget.PhoneKey(Place.FIRST)) + saved.keys.map { NameTarget.SavedKey(it.id) } +
                NameTarget.SingleSig(saved.singleSigs.single().id) + NameTarget.Hardware(saved.hardware.single().id) + NameTarget.Vault(saved.vaults.single().id)
            for (target in targets) {
                val name = assertNotNull(app.names.of(target), "$target, $case")
                assertEquals(NameSave.NotSaved, app.names.rename(target, "ชื่อใหม่"), "$target, $case")
                assertEquals(name, app.names.of(target), "$target, $case")
                assertEquals(text, phone.book.text, "$target, $case")
                assertEquals(vaultsNoticeText(health), nameSaveLine(target, NameSave.NotSaved, app.book.health), "the sheet says what the list says, $case")
            }
        }
    }

    @Test
    fun aNameWhoseWriteFailsIsNotShownAndARetrySavesIt(): Unit = runBlocking {
        val f = family()
        f.app.names.rename(f.phoneKey, "กุญแจแม่")
        val text = f.phone.book.text
        for (target in f.targets) {
            val name = assertNotNull(f.app.names.of(target))
            f.phone.book.failWrite = true
            assertEquals(NameSave.NotSaved, f.app.names.rename(target, "ใหม่ $target"), "$target")
            assertEquals(name, f.app.names.of(target), "$target")
            f.phone.book.failWrite = false
            f.app.book.sync()
            assertEquals(name, f.app.names.of(target), "nothing waits to be saved behind the user's back")
        }
        assertEquals(text, f.phone.book.text)
        for (target in f.targets) assertEquals(NameSave.Saved, f.app.names.rename(target, "ใหม่ ${f.targets.indexOf(target)}"))
        val next = f.phone.open()
        assertEquals(f.targets.indices.map { "ใหม่ $it" }, f.targets.map(next.names::of))
    }

    @Test
    fun aNameIsNotSavedWhileTheBookCannotBeReadThisMoment(): Unit = runBlocking {
        val phone = NamedPhone()
        phone.open().importKey(1)
        val text = phone.book.text
        phone.book.unreadable = true
        val app = phone.open()
        val key = NameTarget.PhoneKey(Place.FIRST)
        assertEquals(NameSave.NotSaved, app.names.rename(key, "กุญแจแม่"))
        assertEquals("มือถือของฉัน", app.names.of(key))
        assertEquals(text, phone.book.text)
        phone.book.unreadable = false
        app.book.sync()
        assertEquals(NameSave.Saved, app.names.rename(key, "กุญแจแม่"))
        assertEquals("กุญแจแม่", phone.open().names.of(key))
    }

    @Test
    fun theSheetClosesOnlyOnASavedNameAndSaysWhyOtherwise(): Unit = runBlocking {
        val f = family()
        for (target in f.targets) {
            assertNull(nameSaveLine(target, NameSave.Saved, VaultsHealth.Ok))
            val lines = listOf(NameSave.Blank, NameSave.Taken, NameSave.NotSaved).map { assertNotNull(nameSaveLine(target, it, VaultsHealth.Ok), "$it") }
            assertEquals(3, lines.toSet().size, "each reason has its own line")
        }
        assertNotEquals(nameSaveLine(f.jadeKey, NameSave.Taken, VaultsHealth.Ok), nameSaveLine(f.vault, NameSave.Taken, VaultsHealth.Ok), "another key or another Wallet")
    }
}

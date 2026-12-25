package com.mebit.app.data

import com.mebit.app.EraseResult
import com.mebit.app.Place
import com.mebit.app.VaultsProbe
import com.mebit.app.VaultsStorage
import com.mebit.app.Why
import com.mebit.app.WriteMode
import androidx.compose.runtime.snapshots.Snapshot
import com.mebit.app.navigation.Boot
import com.mebit.app.navigation.WalletGateState
import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.SoftwareAccountKey
import com.mebit.ffi.signer.WalletShape
import com.mebit.ffi.signer.generateSoftwareMultisigKey
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SavedVaultsTest {
    @Test
    fun aRestartBringsBackTheKeysAndVaults() {
        val storage = FakeVaultsStorage()
        val first = SavedVaults(storage, KeyNetwork.TEST, owners = one { TEST_CHECK }) // the real derivation, so what CreateWalletDraft writes must pass the check at the next start
        first.sync()
        val keyring = KeyringStore(book = first)
        val draft = CreateWalletDraft(EVERY_KEY_KEPT, first)
        val third = generateSoftwareMultisigKey("", KeyNetwork.TEST, 3u)
        enrol(keyring, "abcd0123", tpubA)
        enrol(keyring, "00ff00aa", tpubB)
        enrol(keyring, third.masterFingerprint, third.xpub, third.derivationPath)
        keyring.keys.forEach { draft.toggle(it.id, keyring.keys) }
        val made = assertIs<VaultCreate.Made>(draft.create(assertNotNull(draft.ready(keyring.keys)))).vault
        assertEquals("Wallet 1", made.name)

        val second = SavedVaults(storage, KeyNetwork.TEST, owners = one { TEST_CHECK })
        second.sync()
        assertEquals(VaultsHealth.Ok, second.health)
        assertEquals(first.current, second.current)
        assertEquals(listOf("abcd0123", "00ff00aa", third.masterFingerprint), KeyringStore(book = second).keys.map { it.fingerprint })
        assertEquals(made.address, VaultDraft(second).created.single().address)
    }

    @Test
    fun aDamagedStoreOpensTheWalletAndIsLeftExactlyAsItWas(): Unit = runBlocking {
        val store = FakeSecureStore()
        assertIs<SaveResult.Written>(SavedWallet(store).save(testRecord(), WriteMode.Create))
        val storage = FakeVaultsStorage("not a book")
        val wallets = Wallets(OnePlaceShelf(store), restoreKey = { words, _, _, _ -> SoftwareAccountKey(words, TEST_CHECK, "tpub-own", PATH) }, forgetScans = {})
        val session = wallets.at(Place.FIRST).session
        val vaults = SavedVaults(storage, KeyNetwork.TEST, owners = { wallets.vaultOwners() }, deriveAddress = FAKE_DERIVE)
        val gate = WalletGateState(wallets)
        assertEquals(Boot.Locked, gate.boot)

        gate.unlock("test")
        assertIs<Boot.Open>(gate.boot, "the wallet opens")
        assertEquals(TEST_CHECK, session.fingerprint)

        vaults.sync()
        assertEquals(VaultsHealth.Damaged, vaults.health)
        assertEquals(VaultBook(), vaults.current)
        assertNotNull(vaultsNoticeText(vaults.health), "the line on the two screens")

        vaults.edit(added(JADE))
        assertEquals(listOf(JADE), vaults.current.keys, "this run stays in memory")
        assertEquals(VaultsHealth.Damaged, vaults.health)
        assertEquals("not a book", storage.text)
        assertEquals(0, storage.writes)
        assertEquals(0, storage.deletes)
    }

    @Test
    fun noTryIsOwedOnceTheLastOwnerIsGone() {
        var owner: String? = TEST_CHECK
        val storage = FakeVaultsStorage()
        val vaults = SavedVaults(storage, KeyNetwork.TEST, owners = one { owner }, deriveAddress = FAKE_DERIVE)
        vaults.sync()
        vaults.edit(added(JADE))
        storage.cannotAnswer = Why.TryLater
        vaults.sync()
        assertTrue(vaults.savePending)
        owner = null
        vaults.sync()
        assertFalse(vaults.savePending)
    }

    @Test
    fun theBookNeverReadsWritesOrErasesTheWalletStore() {
        val store = FakeSecureStore()
        val session = session(SavedWallet(store))
        session.generateThisDevice()
        val before = store.activity()

        val storage = FakeVaultsStorage()
        val vaults = SavedVaults(storage, KeyNetwork.TEST, owners = one { session.vaultsOwner() }, deriveAddress = FAKE_DERIVE)
        vaults.sync()
        vaults.edit(added(JADE))
        vaults.edit { it.copy(vaults = it.vaults + VAULT) }
        vaults.sync()
        assertTrue(storage.writes > 0, "the book was saved, or this proves nothing")
        val restart = SavedVaults(storage, KeyNetwork.TEST, owners = one { session.vaultsOwner() }, deriveAddress = FAKE_DERIVE)
        restart.sync()
        assertEquals(vaults.current, restart.current)
        restart.edit { it.copy(keys = emptyList()) }
        storage.delete()

        assertEquals(before, store.activity())
    }

    @Test
    fun everyCutOfAGoodTextIsDamagedNotOpened() {
        // The two wallet numbers cut off whole leave the MV2 text of a build before them, which opens.
        val older = setOf(GOLDEN.removeSuffix("1 0\n1 0\n"), GOLDEN_HW_36C71CF)
        for (golden in listOf(GOLDEN, GOLDEN_HW, GOLDEN_MV1, GOLDEN_MV3, GOLDEN_SIG_MV3)) {
            for (cut in 1 until golden.length) {
                val text = golden.substring(0, cut)
                if (text in older) continue
                val storage = FakeVaultsStorage(text)
                val vaults = opened(storage)
                assertEquals(VaultsHealth.Damaged, vaults.health, "cut at $cut")
                assertEquals(VaultBook(), vaults.current, "cut at $cut")
                vaults.edit(added(JADE))
                assertEquals(text, storage.text, "cut at $cut")
                assertEquals(0, storage.writes, "cut at $cut")
            }
        }
    }

    @Test
    fun aTextThatEncodeNeverWritesIsDamaged() {
        val damaged = listOf(
            "leftover" to GOLDEN + "1 1\n",
            "version zero" to GOLDEN.replaceFirst("MV2", "MV0"),
            "not canonical" to GOLDEN.replaceFirst("8 0a1b", "08 0a1b"),
            "a count that is not canonical" to GOLDEN.replaceFirst("1 1\n", "2 01\n"),
            "a flag that is neither" to GOLDEN.replaceFirst("1 2\n1 0\n", "1 2\n1 7\n"),
            "m above n" to GOLDEN.replaceFirst("1 1\n1 1\n1 0\n13 addr-1", "1 2\n1 1\n1 0\n13 addr-2"),
            "fewer fingerprints than n" to GOLDEN.replaceFirst("1 1\n1 1\n8 abcd0123\n", "1 1\n1 0\n"),
            "key ids neither none nor n" to GOLDEN_HW.replaceFirst("1 1\n14 key_1_abcd0123\n", "1 2\n14 key_1_abcd0123\n14 key_1_abcd0123\n"),
            "a hardware fingerprint that is not 8 lowercase hex" to GOLDEN_HW.replaceFirst("8 $PUBLIC_FINGERPRINT\n", "8 ${PUBLIC_FINGERPRINT.uppercase()}\n"),
            "an MV1 text that carries MV2 fields" to GOLDEN_HW.replaceFirst("MV2", "MV1"),
            "one wallet number of two" to GOLDEN.removeSuffix("1 0\n"),
            "over 1 MiB" to "MV2\n" + "x".repeat(1_048_576),
        )
        for ((case, text) in damaged) {
            val storage = FakeVaultsStorage(text)
            val vaults = opened(storage)
            assertEquals(VaultsHealth.Damaged, vaults.health, case)
            assertEquals(VaultBook(), vaults.current, case)
            assertEquals(text, storage.text, case)
            assertEquals(0, storage.writes, case)
        }
    }

    @Test
    fun aNewerTextIsNeverOpenedOrOverwritten() {
        val newer = listOf(
            "version 5" to GOLDEN_MV3.replaceFirst("MV3", "MV5"),
            "a version too long for an int" to GOLDEN_MV3.replaceFirst("MV3", "MV99999999999"),
            "an unknown source" to GOLDEN.replaceFirst("1 2\n", "1 9\n"),
            "an unknown policy" to GOLDEN.replaceFirst("1 0\n13", "1 9\n13"),
            "an unknown source in MV1" to GOLDEN_MV1.replaceFirst("1 2\n", "1 9\n"),
            "an unknown device" to GOLDEN_HW.replaceFirst("1 2\n1 0\n8 $PUBLIC_FINGERPRINT", "1 9\n1 0\n8 $PUBLIC_FINGERPRINT"),
            "an unknown address type" to GOLDEN_HW.replaceFirst("1 2\n1 0\n8 $PUBLIC_FINGERPRINT", "1 2\n1 9\n8 $PUBLIC_FINGERPRINT"),
            "an unknown single-sig address type" to GOLDEN_SIG_MV3.replaceFirst("1 0\n8 $PUBLIC_FINGERPRINT", "1 9\n8 $PUBLIC_FINGERPRINT"),
        )
        for ((case, text) in newer) {
            val storage = FakeVaultsStorage(text)
            val vaults = opened(storage)
            assertEquals(VaultsHealth.Newer, vaults.health, case)
            assertEquals(VaultBook(), vaults.current, case)
            vaults.edit(added(JADE))
            assertEquals(text, storage.text, case)
            assertEquals(0, storage.writes, case)
        }
    }

    @Test
    fun anAddressThatDoesNotMatchItsKeysIsRefused() {
        val derives = listOf<Pair<String, (List<String>, UByte) -> String>>(
            "another address" to { _, _ -> "someone else's" },
            "a derivation that throws" to { _, _ -> throw IllegalArgumentException("bad key") },
        )
        for ((case, derive) in derives) {
            val storage = FakeVaultsStorage(GOLDEN)
            val vaults = SavedVaults(storage, KeyNetwork.TEST, owners = one { TEST_CHECK }, deriveAddress = derive)
            vaults.sync()
            assertEquals(VaultsHealth.Damaged, vaults.health, case)
            assertEquals(VaultBook(), vaults.current, case)
            assertEquals(GOLDEN, storage.text, case)
        }
    }

    @Test
    fun aForgetDeletesTheBookAfterTheEraseAndAFailedEraseKeepsIt() {
        val storage = FakeVaultsStorage(GOLDEN)
        val store = FakeSecureStore(erase = failedErase(Why.Other))
        var erasesAtDelete = -1
        val session = session(
            SavedWallet(store),
            forgetVaults = {
                erasesAtDelete = store.erases
                storage.delete()
            },
        )
        session.generateThisDevice()

        assertFalse(session.forgetSavedWallet(), "the erase failed")
        assertEquals(0, storage.deletes)
        assertEquals(GOLDEN, storage.text)

        store.erase = EraseResult.Erased
        assertTrue(session.forgetSavedWallet())
        assertEquals(2, erasesAtDelete, "the wallet was erased first")
        assertEquals(1, storage.deletes)
        assertEquals("", storage.text)
    }

    @Test
    fun aBookLeftByAnotherWalletIsDeletedAndNeverShown() {
        val storage = FakeVaultsStorage(GOLDEN)
        val vaults = SavedVaults(storage, KeyNetwork.TEST, owners = one { "11112222" }, deriveAddress = FAKE_DERIVE)
        vaults.sync()
        assertEquals(VaultBook(), vaults.current)
        assertEquals(VaultsHealth.Ok, vaults.health)
        assertEquals(1, storage.deletes)
        assertEquals("", storage.text)
    }

    @Test
    fun aReadThatCouldNotFinishIsRetriedAndNeverOverwrites() {
        val storage = FakeVaultsStorage(GOLDEN).apply { unreadable = true }
        val vaults = opened(storage)
        assertEquals(VaultBook(), vaults.current)
        assertEquals(VaultsHealth.Ok, vaults.health, "not yet read is not damage")

        val added = JADE.copy(id = "key_2_ffff0000", fingerprint = "ffff0000")
        vaults.edit(added(added))
        assertEquals(listOf(added), vaults.current.keys, "the edit shows at once")
        assertEquals(VaultsHealth.SaveFailed, vaults.health)
        assertEquals(0, storage.writes)
        assertEquals(GOLDEN, storage.text)

        storage.unreadable = false
        vaults.sync()
        assertEquals(listOf(JADE, added), vaults.current.keys, "the stored book, with the edit run again over it")
        assertEquals(listOf(VAULT), vaults.current.vaults)
        assertEquals(VaultsHealth.Ok, vaults.health)
        assertEquals(1, storage.writes)
        assertEquals(vaults.current, opened(storage).current)
    }

    @Test
    fun walletCreatedKeepsShowingTheWalletThisRunMadeAfterADeferredEditRenumbersIt() {
        fun numbered(n: Int) = JADE.copy(id = "key_$n", fingerprint = "aaaa000$n", xpub = "xpub-$n")
        fun create(book: SavedVaults, keys: List<SavedKey>): CreatedVault {
            val draft = CreateWalletDraft(EVERY_KEY_KEPT, book, FAKE_DERIVE, describe = { _, _ -> WalletShape(2u, emptyList(), "", 0uL) }) // made-up keys, read as any
            keys.forEach { draft.toggle(it.id, keys) }
            return assertIs<VaultCreate.Made>(draft.create(assertNotNull(draft.ready(keys)))).vault
        }
        val storage = FakeVaultsStorage()
        create(opened(storage), (1..3).map(::numbered))

        storage.unreadable = true // this run's first read could not finish, so its edit is queued
        val vaults = opened(storage)
        val vaultDraft = VaultDraft(vaults)
        val made = create(opened(FakeVaultsStorage()), (4..6).map(::numbered))
        vaults.edit { b ->
            val number = nextNumber(b.lastVaultNumber, b.vaults.map { it.id }, "vault_")
            b.copy(vaults = b.vaults + made.copy(id = "vault_$number"), lastVaultNumber = number)
        }
        vaultDraft.noteCreated(made)
        assertEquals(made.address, vaultDraft.selectedVault()?.address)

        storage.unreadable = false
        vaults.sync() // the replay over the stored book renumbers the new wallet from vault_1 to vault_2
        assertEquals(listOf("vault_1", "vault_2"), vaults.current.vaults.map { it.id })
        val shown = assertNotNull(vaultDraft.selectedVault())
        assertEquals(made.address, shown.address, "Wallet Created still shows this run's wallet")
        assertEquals(made.bsms, shown.bsms, "and exports its BSMS")

        vaultDraft.selectVault("vault_1")
        assertEquals("vault_1", vaultDraft.selectedVault()?.id, "a list tap still selects by id")
    }

    @Test
    fun aFailedWriteIsRetriedByTheNextSync() {
        val storage = FakeVaultsStorage().apply { failWrite = true }
        val vaults = opened(storage)
        vaults.edit(added(JADE))
        assertEquals(listOf(JADE), vaults.current.keys)
        assertEquals(VaultsHealth.SaveFailed, vaults.health)
        assertNotNull(vaultsNoticeText(vaults.health))

        storage.failWrite = false
        vaults.sync()
        assertEquals(VaultsHealth.Ok, vaults.health)
        assertNull(vaultsNoticeText(vaults.health))
        assertEquals(listOf(JADE), opened(storage).current.keys)
    }

    @Test
    fun aSessionThatIsNotSavedWritesNothing() {
        val stale = FakeSecureStore()
        val cases = listOf(
            "memory only" to session(null).apply { generateThisDevice() },
            "hardware only" to session(SavedWallet(FakeSecureStore())),
            "staged import" to session(SavedWallet(FakeSecureStore())).apply { restoreFromWords(PUBLIC_WORDS_12, "a passphrase") },
            "stale" to session(SavedWallet(stale)).apply {
                generateThisDevice()
                stale.erase()
                markBackupConfirmed()
            },
        )
        for ((case, session) in cases) {
            assertFalse(session.saved == SaveState.Saved, case)
            val storage = FakeVaultsStorage(GOLDEN)
            val vaults = SavedVaults(storage, KeyNetwork.TEST, owners = one { session.vaultsOwner() }, deriveAddress = FAKE_DERIVE)
            vaults.sync()
            vaults.edit(added(JADE))
            vaults.sync()
            assertEquals(listOf(JADE), vaults.current.keys, case)
            assertEquals(VaultsHealth.Ok, vaults.health, case)
            assertEquals(GOLDEN, storage.text, case)
            assertEquals(0, storage.writes, case)
            assertEquals(0, storage.deletes, case)
        }
    }

    @Test
    fun aStoreThatDoesNotExistKeepsTheBookInMemoryWithNoError() {
        val vaults = SavedVaults(null, KeyNetwork.TEST, owners = one { TEST_CHECK }, deriveAddress = FAKE_DERIVE)
        vaults.sync()
        vaults.edit(added(JADE))
        vaults.sync()
        assertEquals(listOf(JADE), vaults.current.keys)
        assertEquals(VaultsHealth.Ok, vaults.health)
    }

    @Test
    fun keysAddedBeforeTheWalletExistsAreSavedWhenItIsSaved() {
        val storage = FakeVaultsStorage()
        var owner: String? = null
        val vaults = SavedVaults(storage, KeyNetwork.TEST, owners = one { owner }, deriveAddress = FAKE_DERIVE)
        vaults.edit(added(JADE))
        vaults.sync()
        assertEquals(0, storage.writes)

        owner = TEST_CHECK
        vaults.sync()
        assertEquals(VaultsHealth.Ok, vaults.health)
        assertEquals(listOf(JADE), opened(storage).current.keys)
    }

    @Test
    fun aLaterBackupMakesTheOwnKeyVerified() {
        val storage = FakeVaultsStorage()
        val session = session(SavedWallet(FakeSecureStore()))
        session.generateThisDevice()
        val vaults = SavedVaults(storage, KeyNetwork.TEST, owners = one { session.vaultsOwner() }, deriveAddress = FAKE_DERIVE)
        val keyring = KeyringStore(book = vaults, ownKeys = { listOfNotNull(session.ownKey()) })
        vaults.sync()
        assertFalse(keyring.keys.single().verified)

        session.markBackupConfirmed()
        assertTrue(keyring.keys.single().verified)
        assertEquals(0, storage.writes, "the wallet's own key is never saved in the book")
    }

    @Test
    fun aKeyUsedByASavedVaultCanBeDeletedAfterARestartAndKeepsTheVaultIntact(): Unit = runBlocking {
        val storage = FakeVaultsStorage(GOLDEN)
        val vaults = opened(storage)
        val keyring = KeyringStore(book = vaults)
        assertEquals(KeyRemoval.Removed, keyring.tryDelete(JADE.id) { true }, "deleting a key is decoupled from wallets")
        assertEquals(emptyList(), keyring.keys)
        assertEquals(listOf(VAULT), vaults.current.vaults, "the vault stays intact")
        assertEquals(1, storage.writes)
        assertEquals(listOf(VAULT), opened(storage).current.vaults, "the vault survives restart")
    }

    @Test
    fun anUnverifiedKeyIsNeverSaved() {
        val storage = FakeVaultsStorage()
        val vaults = opened(storage)
        vaults.edit(added(JADE.copy(verified = false)))
        assertEquals(VaultsHealth.SaveFailed, vaults.health)
        assertEquals(0, storage.writes)
    }

    @Test
    fun everyKeySourceAndPolicyHasACode() {
        for (source in KeySourceLabel.entries) {
            val storage = FakeVaultsStorage()
            val vaults = opened(storage)
            vaults.edit(added(JADE.copy(source = source)))
            assertEquals(VaultsHealth.Ok, vaults.health, "$source")
            assertEquals(source, opened(storage).current.keys.single().source)
        }
        for (policy in CustodyPolicy.entries) {
            val storage = FakeVaultsStorage()
            val vaults = opened(storage)
            vaults.edit { it.copy(vaults = it.vaults + VAULT.copy(policy = policy)) }
            assertEquals(VaultsHealth.Ok, vaults.health, "$policy")
            assertEquals(policy, opened(storage).current.vaults.single().policy)
        }
    }

    @Test
    fun theTextLayoutIsPinned() {
        val storage = FakeVaultsStorage()
        val vaults = opened(storage)
        vaults.edit { VaultBook(listOf(JADE), listOf(VAULT)) }
        assertEquals(GOLDEN_MV3, storage.text)
        assertEquals(VaultBook(listOf(JADE), listOf(VAULT)), opened(storage).current)

        vaults.edit { HW_BOOK }
        assertEquals(GOLDEN_HW_MV3, storage.text, "a hardware wallet, a wallet's key ids and its send in progress")
        assertEquals(HW_BOOK, opened(storage).current)

        vaults.edit { SINGLE_SIG_BOOK }
        assertEquals(GOLDEN_SIG_MV3, storage.text, "MV3 single-sig wallets, lastSingleSigNumber, and appLockEnabled")
        assertEquals(SINGLE_SIG_BOOK, opened(storage).current)
    }

    @Test
    fun mv1AndMv2BooksOpenBackwardCompatiblyAndUpgradeToMv3OnNextSave() {
        val storage = FakeVaultsStorage(GOLDEN_MV1)
        val vaults = opened(storage)
        assertEquals(VaultsHealth.Ok, vaults.health)
        assertEquals(VaultBook(listOf(JADE), listOf(VAULT)), vaults.current, "MV1 opens with MV2 and MV3 fields empty")
        assertEquals(GOLDEN_MV1, storage.text, "an open writes nothing")

        vaults.edit { it.copy(hardware = listOf(PUBLIC_JADE_WALLET)) }
        assertTrue(storage.text.startsWith("MV3\n"))
        assertEquals(VaultBook(listOf(JADE), listOf(VAULT), listOf(PUBLIC_JADE_WALLET)), opened(storage).current)

        val v2Storage = FakeVaultsStorage(GOLDEN_HW)
        val v2Vaults = opened(v2Storage)
        assertEquals(VaultsHealth.Ok, v2Vaults.health)
        assertEquals(HW_BOOK, v2Vaults.current, "MV2 opens with empty singleSigs and no App Lock value (appLock = null)")
        assertEquals(GOLDEN_HW, v2Storage.text, "an open writes nothing")
        v2Vaults.edit { it.copy(appLock = true) }
        assertTrue(v2Storage.text.startsWith("MV3\n"))
        assertEquals(true, opened(v2Storage).current.appLock)
    }

    @Test
    fun everyOlderBookKeepsItsNamesAndIsSavedAsTheMv3TextItAlwaysWasWhileNoPhoneKeyIsNamed() {
        val older = listOf(
            Triple("MV1", GOLDEN_MV1, GOLDEN_MV3),
            Triple("MV2", GOLDEN, GOLDEN_MV3),
            Triple("MV2 with a hardware wallet", GOLDEN_HW, GOLDEN_HW_MV3),
            Triple("MV3", GOLDEN_HW_MV3, GOLDEN_HW_MV3),
            Triple("MV3 with a single-sig wallet", GOLDEN_SIG_MV3, GOLDEN_SIG_MV3),
        )
        for ((case, text, mv3) in older) {
            val storage = FakeVaultsStorage(text)
            val vaults = opened(storage)
            assertEquals(VaultsHealth.Ok, vaults.health, case)
            assertEquals(listOf("กุญแจบ้าน"), vaults.current.keys.map { it.label }, case)
            assertEquals(listOf("Vault 1"), vaults.current.vaults.map { it.name }, case)
            assertEquals(emptyMap(), vaults.current.phoneKeyNames, case)
            val shown = vaults.current
            vaults.edit { it.copy() }
            assertEquals(mv3, storage.text, "$case, saved with nothing changed")

            val key = NameTarget.PhoneKey(Place.FIRST)
            vaults.edit { it.withName(key, "ออมทรัพย์", TEST_CHECK) }
            assertTrue(storage.text.startsWith("MV4\n"), case)
            assertEquals(shown.copy(phoneKeyNames = mapOf(Place.FIRST to PhoneKeyName(TEST_CHECK, "ออมทรัพย์"))), opened(storage).current, case)
            vaults.edit { it.withName(key, "มือถือของฉัน", TEST_CHECK) }
            assertEquals(mv3, storage.text, "$case, an older app reads the book again once the automatic name is back")
        }
    }

    @Test
    fun theMv4LayoutIsPinned() {
        val storage = FakeVaultsStorage()
        opened(storage).edit { MV4_BOOK }
        assertEquals(GOLDEN_MV4, storage.text)
        val read = opened(FakeVaultsStorage(GOLDEN_MV4))
        assertEquals(VaultsHealth.Ok, read.health)
        assertEquals(MV4_BOOK, read.current)
    }

    @Test
    fun aMalformedMv4TextIsDamagedAndNeverOverwritten() {
        val first = "1 1\n8 0a1b2c3d\n9 ออมทรัพย์\n"
        val bad = listOf(
            "place 0" to GOLDEN_MV4.replaceFirst(first, "1 0\n8 0a1b2c3d\n9 ออมทรัพย์\n"),
            "place 11" to GOLDEN_MV4.replaceFirst("2 10\n", "2 11\n"),
            "a place that is no number" to GOLDEN_MV4.replaceFirst("2 10\n", "2 1x\n"),
            "a place listed twice" to GOLDEN_MV4.replaceFirst("2 10\n", "1 1\n"),
            "an uppercase fingerprint" to GOLDEN_MV4.replaceFirst("8 9f8e7d6c", "8 9F8E7D6C"),
            "a short fingerprint" to GOLDEN_MV4.replaceFirst("8 9f8e7d6c", "7 9f8e7d6"),
            "no fingerprint" to GOLDEN_MV4.replaceFirst("8 9f8e7d6c", "0 "),
            "a fingerprint that is not hex" to GOLDEN_MV4.replaceFirst("8 9f8e7d6c", "8 9f8e7dzz"),
            "an empty name" to GOLDEN_MV4.replaceFirst("9 ออมทรัพย์", "0 "),
            "a name of spaces" to GOLDEN_MV4.replaceFirst("9 ออมทรัพย์", "3    "),
            "a name shorter than its length" to GOLDEN_MV4.replaceFirst("9 ออมทรัพย์", "10 ออมทรัพย์"),
            "fewer names than counted" to GOLDEN_MV4.removeSuffix("2 10\n8 9f8e7d6c\n4 Work\n"),
            "more names than counted" to GOLDEN_MV4 + first.replaceFirst("1 1", "1 2"),
            "a negative count" to GOLDEN_MV4.replaceFirst("1 2\n$first", "2 -1\n$first"),
            "no list of names" to GOLDEN_SIG_MV3.replaceFirst("MV3", "MV4"),
            "names in an MV3 text" to GOLDEN_MV4.replaceFirst("MV4", "MV3"),
        ) + (1 until GOLDEN_MV4.length).map { "cut at $it" to GOLDEN_MV4.substring(0, it) }
        for ((case, text) in bad) {
            assertFalse(text == GOLDEN_MV4, "$case changes the text")
            val storage = FakeVaultsStorage(text)
            val vaults = opened(storage)
            assertEquals(VaultsHealth.Damaged, vaults.health, case)
            assertEquals(VaultBook(), vaults.current, case)
            assertFalse(vaults.editSaved { it.withName(NameTarget.PhoneKey(Place.FIRST), "ชื่อใหม่", TEST_CHECK) }, case)
            vaults.edit(added(JADE))
            assertEquals(text, storage.text, case)
            assertEquals(0, storage.writes, case)
        }
    }

    @Test
    fun aHandOverKeepsTheNamesOfThePhoneKeys() {
        val storage = FakeVaultsStorage(GOLDEN_MV4)
        val both = SavedVaults(storage, KeyNetwork.TEST, owners = { VaultOwners(listOf(TEST_CHECK, OTHER_CHECK), everyPlaceOpened = true) }, deriveAddress = FAKE_DERIVE).apply { sync() }
        assertTrue(both.handOver(TEST_CHECK, OTHER_CHECK))
        assertEquals(GOLDEN_MV4.replaceFirst("8 0a1b2c3d\n", "8 9f8e7d6c\n"), storage.text, "only the owner changes")
    }

    @Test
    fun anMv2BookSavedBeforeTheWalletNumbersOpensWithEverythingInIt() {
        val storage = FakeVaultsStorage(GOLDEN_HW_36C71CF)
        val vaults = opened(storage)
        assertEquals(VaultsHealth.Ok, vaults.health, "the book 36c71cf wrote")
        assertEquals(HW_BOOK.copy(lastVaultNumber = 0, lastHardwareNumber = 0), vaults.current, "every key and wallet, and no number given yet")
        assertEquals(GOLDEN_HW_36C71CF, storage.text, "an open writes nothing")

        val safe7 = JADE.copy(id = "key_2_11112222", label = "Safe 7", fingerprint = "11112222", xpub = "tpub-b", source = KeySourceLabel.TrezorSafe7)
        vaults.edit(added(safe7))
        assertEquals(listOf(JADE, safe7), opened(storage).current.keys, "a key added since is saved, not kept in memory only")
    }

    @Test
    fun aSingleSigWalletWhoseKeyDoesNotDeriveItsAddressDamagesTheBook() {
        val storage = FakeVaultsStorage()
        opened(storage).edit { it.copy(singleSigs = listOf(PUBLIC_SINGLE_SIG.copy(address = PUBLIC_ACCOUNTS.getValue(AddressType.TAPROOT).receive0))) }
        val written = storage.text
        val reopened = opened(storage)
        assertEquals(VaultsHealth.Damaged, reopened.health, "tampered single-sig address")
        assertEquals(VaultBook(), reopened.current)
        assertEquals(written, storage.text)

        val refusing = SavedVaults(FakeVaultsStorage(GOLDEN_SIG_MV3), KeyNetwork.TEST, owners = one { TEST_CHECK }, deriveAddress = FAKE_DERIVE, describe = { _, _ -> throw IllegalArgumentException("no") })
        refusing.sync()
        assertEquals(VaultsHealth.Damaged, refusing.health, "a single-sig descriptor the core refuses")
    }

    @Test
    fun aDeviceOwnedBookSurvivesHandOverAndColdStartWithZeroPhoneKeys() {
        val storage = FakeVaultsStorage()
        var savedCallbacks = 0
        val first = SavedVaults(
            storage,
            KeyNetwork.TEST,
            owners = { VaultOwners(listOf(TEST_CHECK), everyPlaceOpened = true) },
            deriveAddress = FAKE_DERIVE,
            onSaved = { savedCallbacks++ },
        ).apply { sync() }
        first.edit { SINGLE_SIG_BOOK }
        assertTrue(savedCallbacks >= 1, "onSaved fires on edit")
        assertTrue(first.handOver(TEST_CHECK, DEVICE_BOOK_OWNER))
        assertEquals(DEVICE_BOOK_OWNER, storedOwner(storage))

        val zeroKeys = SavedVaults(
            storage,
            KeyNetwork.TEST,
            owners = { VaultOwners(emptyList(), everyPlaceOpened = true) },
            deriveAddress = FAKE_DERIVE,
        ).apply { sync() }
        assertEquals(VaultsHealth.Ok, zeroKeys.health)
        assertEquals(0, storage.deletes, "device-owned book is never deleted as orphan")
        assertEquals(SINGLE_SIG_BOOK, zeroKeys.current)
        assertEquals(true, zeroKeys.current.appLock)
    }

    @Test
    fun walletsUsingMatchesSingleSigHardwareAndMultisigCaseInsensitively() {
        val book = VaultBook(
            vaults = listOf(VAULT.copy(name = "Vault A", keyFingerprints = listOf(PUBLIC_FINGERPRINT.uppercase()))),
            hardware = listOf(PUBLIC_JADE_WALLET.copy(name = "กระเป๋า Jade")),
            singleSigs = listOf(PUBLIC_SINGLE_SIG.copy(name = "กระเป๋าใช้จ่าย")),
        )
        assertEquals(
            listOf("กระเป๋าใช้จ่าย", "กระเป๋า Jade", "Vault A"),
            book.walletsUsing(PUBLIC_FINGERPRINT.uppercase()),
        )
        assertEquals(emptyList(), book.walletsUsing("deadbeef"))
    }

    @Test
    fun aHardwareWalletWhoseKeyDoesNotDeriveItsAddressDamagesTheBook() {
        val storage = FakeVaultsStorage()
        opened(storage).edit { it.copy(hardware = listOf(PUBLIC_JADE_WALLET.copy(address = PUBLIC_ACCOUNTS.getValue(AddressType.TAPROOT).receive0))) }
        val written = storage.text
        val reopened = opened(storage)
        assertEquals(VaultsHealth.Damaged, reopened.health, "another address")
        assertEquals(VaultBook(), reopened.current)
        assertEquals(written, storage.text)

        val refusing = SavedVaults(FakeVaultsStorage(GOLDEN_HW), KeyNetwork.TEST, owners = one { TEST_CHECK }, deriveAddress = FAKE_DERIVE, describe = { _, _ -> throw IllegalArgumentException("no") })
        refusing.sync()
        assertEquals(VaultsHealth.Damaged, refusing.health, "a descriptor the core refuses")
    }

    @Test
    fun theMemoryClearsWhenTheOwnerGoesAway() {
        val storage = FakeVaultsStorage(GOLDEN)
        var owner: String? = TEST_CHECK
        val vaults = SavedVaults(storage, KeyNetwork.TEST, owners = one { owner }, deriveAddress = FAKE_DERIVE)
        vaults.sync()
        assertEquals(listOf(JADE), vaults.current.keys)

        owner = null
        vaults.sync()
        assertEquals(VaultBook(), vaults.current)
        assertEquals(GOLDEN, storage.text, "only a Forget deletes the stored copy")
        assertEquals(0, storage.deletes)
    }

    @Test
    fun aHandOverRewritesTheBookForTheNextWalletBeforeTheErase() {
        val storage = FakeVaultsStorage(GOLDEN)
        var owners = listOf(TEST_CHECK, OTHER_CHECK)
        val vaults = SavedVaults(storage, KeyNetwork.TEST, owners = { VaultOwners(owners, everyPlaceOpened = true) }, deriveAddress = FAKE_DERIVE).apply { sync() }
        assertEquals(1, vaults.current.vaults.size)

        assertTrue(vaults.handOver(TEST_CHECK, OTHER_CHECK), "the book's owner is leaving")
        assertEquals(1, storage.writes, "the stored copy names the next owner before anything is erased")
        assertEquals(OTHER_CHECK, storedOwner(storage))
        assertEquals(VaultsHealth.Ok, vaults.health)

        owners = listOf(OTHER_CHECK)
        vaults.sync()
        assertEquals(0, storage.deletes, "the book survived its first owner's removal")
        assertEquals(listOf(VAULT), vaults.current.vaults)
        assertEquals(1, storage.writes, "nothing was owed")
        val restart = SavedVaults(storage, KeyNetwork.TEST, owners = { VaultOwners(listOf(OTHER_CHECK), everyPlaceOpened = true) }, deriveAddress = FAKE_DERIVE).apply { sync() }
        assertEquals(listOf(VAULT), restart.current.vaults, "the next launch reads the book under the new owner")
    }

    @Test
    fun aHandOverOfAWalletTheBookDoesNotNameWritesNothing() {
        val storage = FakeVaultsStorage(GOLDEN)
        val vaults = SavedVaults(storage, KeyNetwork.TEST, owners = { VaultOwners(listOf(TEST_CHECK, OTHER_CHECK), everyPlaceOpened = true) }, deriveAddress = FAKE_DERIVE).apply { sync() }
        assertTrue(vaults.handOver(OTHER_CHECK, TEST_CHECK), "the book names the wallet that stays")
        assertEquals(0, storage.writes)
        assertEquals(GOLDEN, storage.text)
    }

    @Test
    fun aHandOverThatCannotWriteRefusesAndChangesNothing() {
        val storage = FakeVaultsStorage(GOLDEN).apply { failWrite = true }
        val vaults = SavedVaults(storage, KeyNetwork.TEST, owners = { VaultOwners(listOf(TEST_CHECK, OTHER_CHECK), everyPlaceOpened = true) }, deriveAddress = FAKE_DERIVE).apply { sync() }
        assertFalse(vaults.handOver(TEST_CHECK, OTHER_CHECK), "the write failed, so the wallet must not be erased")
        assertEquals(GOLDEN, storage.text)
    }

    @Test
    fun aHandOverNeverOverwritesANewerBook() {
        val newer = GOLDEN_MV3.replaceFirst("MV3", "MV5")
        val storage = FakeVaultsStorage(newer)
        val vaults = SavedVaults(storage, KeyNetwork.TEST, owners = { VaultOwners(listOf(TEST_CHECK, OTHER_CHECK), everyPlaceOpened = true) }, deriveAddress = FAKE_DERIVE).apply { sync() }
        assertEquals(VaultsHealth.Newer, vaults.health)
        assertFalse(vaults.handOver(TEST_CHECK, OTHER_CHECK), "a book it cannot judge is not rewritten")
        assertEquals(newer, storage.text)
        assertEquals(0, storage.writes)
    }

    @Test
    fun aBookIsJudgedOnlyWhenItWasReadWhole() {
        val healthy = opened(FakeVaultsStorage(GOLDEN))
        assertTrue(healthy.judged)
        for ((case, storage) in listOf("damaged" to FakeVaultsStorage("not a book"), "newer" to FakeVaultsStorage(GOLDEN_MV3.replaceFirst("MV3", "MV5")))) {
            assertFalse(opened(storage).judged, case)
        }
        val unread = FakeVaultsStorage(GOLDEN).apply { unreadable = true }
        assertFalse(opened(unread).judged, "a book that could not be read this moment")
        assertTrue(SavedVaults.memoryOnly().judged)
    }

    // A first read that finds no book changes no other state, so a menu drawn before it said the book could not be read until something else redrew it.
    @Test
    fun aScreenThatJudgedTheBookBeforeItsFirstReadIsToldOfTheRead() {
        val vaults = SavedVaults(FakeVaultsStorage(), KeyNetwork.TEST, owners = one { TEST_CHECK }, deriveAddress = FAKE_DERIVE)
        val read = mutableSetOf<Any>()
        Snapshot.observe(readObserver = { read += it }) { assertFalse(vaults.judged) }
        val written = mutableSetOf<Any>()
        val observer = Snapshot.registerApplyObserver { changed, _ -> written.addAll(changed) }
        try {
            vaults.sync()
            Snapshot.sendApplyNotifications()
        } finally {
            observer.dispose()
        }
        assertTrue(vaults.judged)
        assertTrue(read.any { it in written }, "the read changed state the screen read")
    }

    @Test
    fun aKeyIsNeverDeletedWhileTheBookCannotBeJudged(): Unit = runBlocking {
        val storage = FakeVaultsStorage()
        var owner: String? = null
        val vaults = SavedVaults(storage, KeyNetwork.TEST, owners = one { owner }, deriveAddress = FAKE_DERIVE).apply { sync() }
        val keyring = KeyringStore(book = vaults)
        enrol(keyring, "ffff0000", tpubA) // no wallet is saved yet, so memory is the whole book
        storage.unreadable = true
        owner = TEST_CHECK
        vaults.sync()
        assertEquals(KeyRemoval.NotErased, keyring.tryDelete(keyring.keys.single().id) { true }, "a delete queued now would run over the stored book")
        assertEquals(1, keyring.keys.size)
    }

    @Test
    fun removingAVaultKeepsEveryKeyAndTheOtherVaultsAndASecondRemoveChangesNothing(): Unit = runBlocking {
        val storage = FakeVaultsStorage(GOLDEN)
        val vaults = opened(storage)
        val other = CreatedVault("vault_2", "Wallet 2", 1, 1, CustodyPolicy.PersonalCustody, "addr-1-tpub-b", "x\nwsh(sortedmulti(1,tpub-b))", listOf("bbbb0002"))
        vaults.edit { it.copy(vaults = it.vaults + other) }
        val draft = VaultDraft(vaults)
        draft.noteCreated(VAULT)

        assertEquals(VaultRemoval.Removed, draft.remove(VAULT.id) { true })
        assertEquals(listOf(other), vaults.current.vaults)
        assertEquals(listOf(JADE), vaults.current.keys, "the removed wallet's keys stay on the Keyring")
        assertNull(draft.selectedVaultId)
        assertEquals(other, draft.selectedVault(), "the vault screens let go of the removed wallet")

        val stored = storage.text
        assertEquals(VaultRemoval.Removed, draft.remove(VAULT.id) { true })
        assertEquals(listOf(other), vaults.current.vaults)
        assertEquals(stored, storage.text, "a second remove changes nothing")
        assertEquals(listOf(other), opened(storage).current.vaults, "and a restart still has only the other wallet")
    }

    @Test
    fun aRemovalWhoseWriteFailsKeepsTheWalletAndARestartAgrees(): Unit = runBlocking {
        val storage = FakeVaultsStorage(GOLDEN).apply { failWrite = true } // a full disk, say
        val vaults = opened(storage)
        val draft = VaultDraft(vaults).apply { noteCreated(VAULT) }

        assertEquals(VaultRemoval.NotSaved, draft.remove(VAULT.id) { true })
        assertEquals(listOf(VAULT), vaults.current.vaults, "the wallet stays on the list")
        assertEquals(VAULT, draft.selectedVault(), "and on the vault screens")
        assertNull(vaultsNoticeText(vaults.health), "nothing waits for a retry")

        storage.failWrite = false
        vaults.sync()
        assertEquals(listOf(VAULT), opened(storage).current.vaults, "a later save and a restart agree")
    }

    @Test
    fun aRemovalOnABookThatCannotBeJudgedKeepsTheWallet(): Unit = runBlocking {
        val cases = listOf(
            "damaged" to FakeVaultsStorage("not a book"),
            "written by a newer app" to FakeVaultsStorage(GOLDEN_MV3.replaceFirst("MV3", "MV5")),
            "not readable this moment" to FakeVaultsStorage(GOLDEN).apply { unreadable = true },
        )
        for ((case, storage) in cases) {
            val vaults = opened(storage)
            vaults.edit { it.copy(vaults = listOf(VAULT)) } // this run's wallet, shown though it is not stored
            val text = storage.text
            assertEquals(VaultRemoval.NotSaved, VaultDraft(vaults).remove(VAULT.id) { true }, case)
            assertEquals(listOf(VAULT), vaults.current.vaults, case)
            assertEquals(text, storage.text, case)
        }
    }

    @Test
    fun aKeyDeleteWhoseWriteFailsKeepsTheKey(): Unit = runBlocking {
        val storage = FakeVaultsStorage()
        val vaults = opened(storage)
        vaults.edit(added(JADE))
        val keyring = KeyringStore(book = vaults)

        storage.failWrite = true
        assertEquals(KeyRemoval.NotErased, keyring.tryDelete(JADE.id) { true })
        assertEquals(listOf(JADE), keyring.keys)
        assertNull(vaultsNoticeText(vaults.health), "nothing waits for a retry")

        storage.failWrite = false
        vaults.sync()
        assertEquals(listOf(JADE), opened(storage).current.keys, "a later save and a restart agree")
    }

    // Check c12's start: a Forget, then only hardware keys and no wallet saved. The store holds nothing, so memory is the whole book. Every delete here was once blocked as unreadable.
    @Test
    fun withNoWalletSavedTheBookIsJudgedSoAKeyAndAWalletCanBeRemoved(): Unit = runBlocking {
        val storage = FakeVaultsStorage()
        val vaults = SavedVaults(storage, KeyNetwork.TEST, owners = one { null }, deriveAddress = FAKE_DERIVE)
        assertTrue(vaults.judged, "before any sync too")
        vaults.sync()
        vaults.edit { VaultBook(listOf(JADE), listOf(VAULT)) }
        val keyring = KeyringStore(book = vaults)

        assertTrue(vaults.judged)
        assertEquals(KeyRemoval.Removed, keyring.tryDelete(JADE.id) { true }, "deleting a key succeeds even while a vault references it")
        assertEquals(listOf(VAULT), vaults.current.vaults, "the vault stays intact")
        assertEquals(VaultRemoval.Removed, VaultDraft(vaults).remove(VAULT.id) { true })
        assertEquals(VaultBook(), vaults.current)
        assertEquals(0, storage.writes, "nothing is stored without a saved wallet")
    }

    // With no wallet saved the stored book is never opened, so it may hold what this run never saw, and a change queued now would run over it once its owner is back.
    @Test
    fun withNoWalletSavedAStoredBookLosesNoKeyAndNoVault(): Unit = runBlocking {
        for (synced in listOf(false, true)) {
            val case = if (synced) "after a sync" else "before any sync"
            val storage = FakeVaultsStorage(GOLDEN)
            var owner: String? = null
            val vaults = SavedVaults(storage, KeyNetwork.TEST, owners = one { owner }, deriveAddress = FAKE_DERIVE)
            if (synced) vaults.sync()
            vaults.edit { it.copy(keys = listOf(JADE)) } // the key added again this run, with no vault in memory
            assertEquals(KeyRemoval.NotErased, KeyringStore(book = vaults).tryDelete(JADE.id) { true }, case)
            assertEquals(VaultRemoval.NotSaved, VaultDraft(vaults).remove(VAULT.id) { true }, "a removal by an id the stored book also holds, $case")
            assertEquals(GOLDEN, storage.text, case)

            owner = TEST_CHECK
            vaults.sync()
            assertEquals(VaultBook(listOf(JADE), listOf(VAULT)), vaults.current, "once the owner is back, $case")
            assertEquals(VaultBook(listOf(JADE), listOf(VAULT)), opened(storage).current, "and after a restart, $case")
        }
    }

    @Test
    fun withNoWalletSavedAStoreThatCannotBeReadRefusesADelete(): Unit = runBlocking {
        val vaults = SavedVaults(FakeVaultsStorage().apply { unreadable = true }, KeyNetwork.TEST, owners = one { null }, deriveAddress = FAKE_DERIVE).apply { sync() }
        val keyring = KeyringStore(book = vaults)
        vaults.edit(added(JADE))
        assertFalse(vaults.judged)
        assertEquals(KeyRemoval.NotErased, keyring.tryDelete(JADE.id) { true })
        assertEquals(listOf(JADE), keyring.keys)
    }

    @Test
    fun aBookSavedForAWalletIsNeverTakenForAnEmptyStoreOnceTheWalletGoes() {
        val storage = FakeVaultsStorage()
        var owner: String? = null
        val vaults = SavedVaults(storage, KeyNetwork.TEST, owners = one { owner }, deriveAddress = FAKE_DERIVE).apply { sync() }
        assertTrue(vaults.judged, "nothing is stored yet")

        owner = TEST_CHECK
        vaults.edit { VaultBook(listOf(JADE), listOf(VAULT)) }
        assertEquals(GOLDEN_MV3, storage.text)
        owner = null
        assertFalse(vaults.judged, "before the next sync")
        vaults.sync()
        assertFalse(vaults.judged, "after it")
    }

    @Test
    fun withNoWalletSavedAScreenThatJudgedTheBookIsToldWhenASyncFindsTheStoreEmptied() {
        val storage = FakeVaultsStorage(GOLDEN)
        val vaults = SavedVaults(storage, KeyNetwork.TEST, owners = one { null }, deriveAddress = FAKE_DERIVE).apply { sync() }
        val read = mutableSetOf<Any>()
        Snapshot.observe(readObserver = { read += it }) { assertFalse(vaults.judged) }
        storage.delete() // a Forget
        val written = mutableSetOf<Any>()
        val observer = Snapshot.registerApplyObserver { changed, _ -> written.addAll(changed) }
        try {
            vaults.sync()
            Snapshot.sendApplyNotifications()
        } finally {
            observer.dispose()
        }
        assertTrue(vaults.judged)
        assertTrue(read.any { it in written }, "the sync changed state the screen read")
    }

    @Test
    fun aBookWhoseOwnerIsNotHeldIsKeptAndReownedWhileAPlaceHasNotOpened() {
        val storage = FakeVaultsStorage(GOLDEN) // owned by TEST_CHECK, which is not among the opened wallets
        val vaults = SavedVaults(storage, KeyNetwork.TEST, owners = { VaultOwners(listOf(OTHER_CHECK), everyPlaceOpened = false) }, deriveAddress = FAKE_DERIVE).apply { sync() }
        assertEquals(0, storage.deletes, "the owner may be the wallet that did not open")
        assertEquals(listOf(VAULT), vaults.current.vaults)
        assertEquals(OTHER_CHECK, storedOwner(storage), "re-owned at its next save")
        assertEquals(1, storage.writes)

        val next = SavedVaults(storage, KeyNetwork.TEST, owners = { VaultOwners(listOf(OTHER_CHECK), everyPlaceOpened = true) }, deriveAddress = FAKE_DERIVE).apply { sync() }
        assertEquals(0, storage.deletes, "the book now names a wallet the phone holds")
        assertEquals(listOf(VAULT), next.current.vaults)
    }

    @Test
    fun aBookWhoseOwnerIsNotHeldIsDeletedOnceEveryPlaceOpened() {
        val storage = FakeVaultsStorage(GOLDEN)
        SavedVaults(storage, KeyNetwork.TEST, owners = { VaultOwners(listOf(OTHER_CHECK), everyPlaceOpened = true) }, deriveAddress = FAKE_DERIVE).sync()
        assertEquals(1, storage.deletes)
        assertEquals("", storage.text)
    }

    @Test
    fun aBookReadForOneHeldOwnerStaysReadWhenAnotherIsAdded() {
        val storage = FakeVaultsStorage(GOLDEN)
        var owners = listOf(TEST_CHECK)
        val vaults = SavedVaults(storage, KeyNetwork.TEST, owners = { VaultOwners(owners, everyPlaceOpened = true) }, deriveAddress = FAKE_DERIVE).apply { sync() }
        owners = listOf(TEST_CHECK, OTHER_CHECK)
        vaults.sync()
        vaults.edit(added(JADE.copy(id = "key_2_ffff0000", fingerprint = "ffff0000")))
        assertEquals(TEST_CHECK, storedOwner(storage), "the book keeps its owner while that wallet stays")
    }

    private fun enrol(keyring: KeyringStore, fingerprint: String, xpub: String, path: String = PATH) {
        assertTrue(keyring.startMebitOtherFromPaste("$fingerprint\n$xpub\n$path"))
        assertTrue(keyring.confirmFingerprint(fingerprint))
    }

    private fun opened(storage: VaultsStorage) = SavedVaults(storage, KeyNetwork.TEST, owners = one { TEST_CHECK }, deriveAddress = FAKE_DERIVE).apply { sync() }

    private fun session(wallet: SavedWallet?, forgetVaults: () -> Unit = {}) = OnboardingSession(
        wallet,
        newKey = { _, _, _ -> SoftwareAccountKey(PUBLIC_WORDS_24, TEST_CHECK, "tpub-own", PATH) },
        restoreKey = { words, _, _, _ -> SoftwareAccountKey(words, TEST_CHECK, "tpub-own", PATH) },
        forgetScans = {},
        forgetVaults = forgetVaults,
    )

    private fun added(key: SavedKey): (VaultBook) -> VaultBook = { it.copy(keys = it.keys + key) }

    private fun FakeSecureStore.activity() = listOf(writes.size, served.size, erases, markerWrites.size)
}

/** A [VaultsStorage] in memory. [text] is what is saved. [unreadable] and [failWrite] make each read or write fail, and it counts writes and deletes. */
internal class FakeVaultsStorage(var text: String = "") : VaultsStorage {
    var unreadable = false
    var failWrite = false
    var failDelete = false

    /** The saved copy's OS key is gone for good, as after the screen lock was removed: the copy stays, never reads, and the next write replaces it. */
    var dead = false

    /** Why the store cannot answer now, or null when it can. It then reads nothing and takes no write. */
    var cannotAnswer: Why? = null
    var writes = 0
        private set
    var deletes = 0
        private set

    override fun probe(): VaultsProbe = when {
        cannotAnswer != null -> VaultsProbe.Unavailable(cannotAnswer!!)
        dead && text.isNotEmpty() -> VaultsProbe.KeyGone
        else -> super.probe()
    }

    override fun read(): String? = if (unreadable || cannotAnswer != null || (dead && text.isNotEmpty())) null else text

    override fun write(text: String): Boolean {
        if (failWrite || cannotAnswer != null) return false
        writes++
        dead = false
        this.text = text
        return true
    }

    override fun delete(): Boolean {
        if (failDelete) return false
        deletes++
        dead = false
        text = ""
        return true
    }
}

private const val PATH = "m/48'/1'/0'/2'"

/** Another wallet's check value, distinct from [TEST_CHECK]. */
private const val OTHER_CHECK = "9f8e7d6c"

/** Owners for a phone with one wallet that every place opened for, so a test of one wallet's rules reads as it did. */
private fun one(fingerprint: () -> String?): () -> VaultOwners? = { fingerprint()?.let { VaultOwners(listOf(it), everyPlaceOpened = true) } }

/** The owner field of the stored text, read by hand from the layout. */
internal fun storedOwner(storage: FakeVaultsStorage): String = storage.text.lines()[1].substringAfter(' ')

private val FAKE_DERIVE: (List<String>, UByte) -> String = { xpubs, m -> "addr-$m-" + xpubs.joinToString("+") }

private val JADE = SavedKey("key_1_abcd0123", "กุญแจบ้าน", "abcd0123", "tpub-a", PATH, KeySourceLabel.Jade, verified = true)

private val VAULT = CreatedVault("vault_1", "Vault 1", 1, 1, CustodyPolicy.PersonalCustody, "addr-1-tpub-a", "x\nwsh(sortedmulti(1,tpub-a))", listOf("abcd0123"), hasMockKey = true)

/** The MV1 text of a book holding [JADE] and [VAULT] for [TEST_CHECK], as a build before the hardware wallets wrote it, written out by hand from the layout. */
private val GOLDEN_MV1 =
    "MV1\n" +
        "8 0a1b2c3d\n" +
        "1 1\n" +
        "14 key_1_abcd0123\n9 กุญแจบ้าน\n8 abcd0123\n6 tpub-a\n14 m/48'/1'/0'/2'\n1 2\n1 0\n" +
        "1 1\n" +
        "7 vault_1\n7 Vault 1\n1 1\n1 1\n1 0\n13 addr-1-tpub-a\n28 x\nwsh(sortedmulti(1,tpub-a))\n1 1\n1 1\n8 abcd0123\n"

/** The same book as this build writes it: MV2, the vault's empty key ids and send in progress, no hardware wallet, and no number given. */
private val GOLDEN =
    "MV2\n" +
        "8 0a1b2c3d\n" +
        "1 1\n" +
        "14 key_1_abcd0123\n9 กุญแจบ้าน\n8 abcd0123\n6 tpub-a\n14 m/48'/1'/0'/2'\n1 2\n1 0\n" +
        "1 1\n" +
        "7 vault_1\n7 Vault 1\n1 1\n1 1\n1 0\n13 addr-1-tpub-a\n28 x\nwsh(sortedmulti(1,tpub-a))\n1 1\n1 1\n8 abcd0123\n1 0\n0 \n" +
        "1 0\n" +
        "1 0\n1 0\n"

/** [GOLDEN]'s book with the vault's key id, a send in progress, [PUBLIC_JADE_WALLET], and higher numbers given to wallets removed since. */
private val HW_BOOK = VaultBook(
    listOf(JADE),
    listOf(VAULT.copy(keyIds = listOf(JADE.id), pending = "cHNidP8B")),
    listOf(PUBLIC_JADE_WALLET),
    lastVaultNumber = 4,
    lastHardwareNumber = 2,
)

private val GOLDEN_HW =
    "MV2\n" +
        "8 0a1b2c3d\n" +
        "1 1\n" +
        "14 key_1_abcd0123\n9 กุญแจบ้าน\n8 abcd0123\n6 tpub-a\n14 m/48'/1'/0'/2'\n1 2\n1 0\n" +
        "1 1\n" +
        "7 vault_1\n7 Vault 1\n1 1\n1 1\n1 0\n13 addr-1-tpub-a\n28 x\nwsh(sortedmulti(1,tpub-a))\n1 1\n1 1\n8 abcd0123\n1 1\n14 key_1_abcd0123\n8 cHNidP8B\n" +
        "1 1\n" +
        "4 hw_1\n4 Jade\n1 2\n1 0\n8 $PUBLIC_FINGERPRINT\n111 ${PUBLIC_JADE_WALLET.xpub}\n42 ${PUBLIC_JADE_WALLET.address}\n0 \n" +
        "1 4\n1 2\n"

/** [GOLDEN_HW] as 36c71cf pinned it: MV2 as every build from 9d1c581 to 36c71cf wrote it, without the two wallet numbers at the end. */
private val GOLDEN_HW_36C71CF =
    "MV2\n" +
        "8 0a1b2c3d\n" +
        "1 1\n" +
        "14 key_1_abcd0123\n9 กุญแจบ้าน\n8 abcd0123\n6 tpub-a\n14 m/48'/1'/0'/2'\n1 2\n1 0\n" +
        "1 1\n" +
        "7 vault_1\n7 Vault 1\n1 1\n1 1\n1 0\n13 addr-1-tpub-a\n28 x\nwsh(sortedmulti(1,tpub-a))\n1 1\n1 1\n8 abcd0123\n1 1\n14 key_1_abcd0123\n8 cHNidP8B\n" +
        "1 1\n" +
        "4 hw_1\n4 Jade\n1 2\n1 0\n8 $PUBLIC_FINGERPRINT\n111 ${PUBLIC_JADE_WALLET.xpub}\n42 ${PUBLIC_JADE_WALLET.address}\n0 \n"

/** [GOLDEN] as MV3 writes it: adds empty singleSigs, lastSingleSigNumber = 0, appLockEnabled = 0. */
private val GOLDEN_MV3 = GOLDEN.replaceFirst("MV2\n", "MV3\n") + "1 0\n1 0\n1 0\n"

/** [GOLDEN_HW] as MV3 writes it. */
private val GOLDEN_HW_MV3 = GOLDEN_HW.replaceFirst("MV2\n", "MV3\n") + "1 0\n1 0\n1 0\n"

private val PUBLIC_SINGLE_SIG = SingleSigRecord(
    id = "sig_1",
    name = "กระเป๋าใช้จ่าย",
    addressType = AddressType.NATIVE_SEGWIT,
    fingerprint = PUBLIC_FINGERPRINT,
    xpub = PUBLIC_ACCOUNTS.getValue(AddressType.NATIVE_SEGWIT).xpub,
    address = PUBLIC_ACCOUNTS.getValue(AddressType.NATIVE_SEGWIT).receive0,
    pending = "",
    network = KeyNetwork.TEST,
)

private val SINGLE_SIG_BOOK = VaultBook(
    keys = listOf(JADE),
    vaults = listOf(VAULT),
    singleSigs = listOf(PUBLIC_SINGLE_SIG),
    lastSingleSigNumber = 3,
    appLock = true,
)

/** [SINGLE_SIG_BOOK] with two of the phone's keys named. */
private val MV4_BOOK = SINGLE_SIG_BOOK.copy(
    phoneKeyNames = mapOf(Place.parse(10)!! to PhoneKeyName(OTHER_CHECK, "Work"), Place.FIRST to PhoneKeyName(TEST_CHECK, "ออมทรัพย์")),
)

/** [MV4_BOOK] written out by hand from the layout: MV3's fields, then the count of names and each one's place, fingerprint and name, in place order. */
private val GOLDEN_MV4 =
    "MV4\n" +
        "8 0a1b2c3d\n" +
        "1 1\n" +
        "14 key_1_abcd0123\n9 กุญแจบ้าน\n8 abcd0123\n6 tpub-a\n14 m/48'/1'/0'/2'\n1 2\n1 0\n" +
        "1 1\n" +
        "7 vault_1\n7 Vault 1\n1 1\n1 1\n1 0\n13 addr-1-tpub-a\n28 x\nwsh(sortedmulti(1,tpub-a))\n1 1\n1 1\n8 abcd0123\n1 0\n0 \n" +
        "1 0\n" +
        "1 0\n1 0\n" +
        "1 1\n" +
        "5 sig_1\n14 กระเป๋าใช้จ่าย\n1 0\n8 73c5da0a\n" +
        "111 tpubDC8msFGeGuwnKG9Upg7DM2b4DaRqg3CUZa5g8v2SRQ6K4NSkxUgd7HsL2XVWbVm39yBA4LAxysQAm397zwQSQoQgewGiYZqrA9DsP4zbQ1M\n" +
        "42 tb1q6rz28mcfaxtmd6v789l9rrlrusdprr9pqcpvkl\n0 \n" +
        "1 3\n1 1\n" +
        "1 2\n" +
        "1 1\n8 0a1b2c3d\n9 ออมทรัพย์\n" +
        "2 10\n8 9f8e7d6c\n4 Work\n"

private val GOLDEN_SIG_MV3 =
    "MV3\n" +
        "8 0a1b2c3d\n" +
        "1 1\n" +
        "14 key_1_abcd0123\n9 กุญแจบ้าน\n8 abcd0123\n6 tpub-a\n14 m/48'/1'/0'/2'\n1 2\n1 0\n" +
        "1 1\n" +
        "7 vault_1\n7 Vault 1\n1 1\n1 1\n1 0\n13 addr-1-tpub-a\n28 x\nwsh(sortedmulti(1,tpub-a))\n1 1\n1 1\n8 abcd0123\n1 0\n0 \n" +
        "1 0\n" +
        "1 0\n1 0\n" +
        "1 1\n" +
        "5 sig_1\n14 กระเป๋าใช้จ่าย\n1 0\n8 $PUBLIC_FINGERPRINT\n111 ${PUBLIC_SINGLE_SIG.xpub}\n42 ${PUBLIC_SINGLE_SIG.address}\n0 \n" +
        "1 3\n1 1\n"

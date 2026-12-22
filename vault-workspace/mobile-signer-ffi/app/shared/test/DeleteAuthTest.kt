package com.mebit.app.data

import com.mebit.app.BiometricResult
import com.mebit.app.Biometrics
import com.mebit.app.Marker
import com.mebit.app.Place
import com.mebit.app.StoreProbe
import com.mebit.app.Why
import com.mebit.app.WriteResult
import com.mebit.app.feature.send.removeReason
import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.HwAccountKey
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.SoftwareAccountKey
import com.mebit.ffi.signer.WalletKind
import com.mebit.ffi.signer.WalletShape
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DeleteAuthTest {
    private class FakeBiometrics(
        private val result: BiometricResult,
        private val isAvailable: Boolean = true,
    ) : Biometrics {
        data class Call(val reason: String, val allowPasscode: Boolean)

        val calls = mutableListOf<Call>()

        override fun available(): Boolean = isAvailable

        override suspend fun authenticate(reason: String, allowPasscode: Boolean): BiometricResult {
            calls += Call(reason, allowPasscode)
            return result
        }
    }

    private inner class Rig(
        val storage: FakeVaultsStorage = FakeVaultsStorage(),
        val shelf: FakeShelf = FakeShelf(),
        val pairings: FakePairings = FakePairings(),
        ownersOverride: (() -> VaultOwners?)? = null,
    ) {
        val wallets = Wallets(
            shelf = shelf,
            payments = PendingPayments(FakePlainFile()),
            forgetScans = {},
            newKey = { passphrase, _, _ -> keyForWords(PUBLIC_WORDS_12, passphrase) },
            restoreKey = { words, passphrase, _, _ -> keyForWords(words, passphrase) },
            bookGuardKeys = { book.guardKeys() },
            bookHardware = { book.current.hardware },
            probeBook = storage::probe,
        )

        val book: SavedVaults = SavedVaults(
            storage = storage,
            network = KeyNetwork.TEST,
            owners = ownersOverride ?: { wallets.vaultOwners() },
            deriveAddress = { xpubs, m -> "addr-$m-${xpubs.joinToString("+")}" },
            describe = { descriptor, _ -> WalletShape(1u, emptyList(), firstAddressFor(descriptor), 0uL) },
        )

        val keyring = KeyringStore(book = book, ownKeys = { wallets.ownKeys() }, pairings = pairings)

        val hardware = HardwareWallets(
            book = book,
            pairings = pairings,
            payments = wallets.payments,
            guardKeys = wallets::guardKeys,
            describe = { descriptor, _ -> WalletShape(1u, emptyList(), firstAddressFor(descriptor), 0uL) },
        )

        val singleSigs = SingleSigWallets(
            book = book,
            phoneKeys = { wallets.listed },
            notKept = wallets::notKept,
            unopened = { wallets.unopened },
            payments = wallets.payments,
            guardKeys = wallets::guardKeys,
            describe = { descriptor, _ -> WalletShape(1u, emptyList(), firstAddressFor(descriptor), 0uL) },
        )

        val vaultDraft = VaultDraft(book)

        fun addPhoneKey(words: List<String> = PUBLIC_WORDS_12): OpenWallet {
            val w = assertNotNull(wallets.beginAdd())
            w.session.restoreFromWords(words)
            assertEquals(SaveState.Saved, w.session.saved)
            return w
        }
    }

    private fun refusalOutcomes(): List<Pair<String, FakeBiometrics>> = listOf(
        "unavailable device lock" to FakeBiometrics(BiometricResult.Success, isAvailable = false),
        "cancelled" to FakeBiometrics(BiometricResult.Cancelled),
        "failed" to FakeBiometrics(BiometricResult.Failed),
        "locked out" to FakeBiometrics(BiometricResult.LockedOut),
        "unavailable result" to FakeBiometrics(BiometricResult.Unavailable("no biometry")),
    )

    // --- confirmOwnerForDelete ---

    @Test
    fun confirmOwnerForDeleteFailsClosedWhenUnavailableWithoutPromptingAndMapsEveryBiometricResult(): Unit = runBlocking {
        val unavailable = FakeBiometrics(BiometricResult.Success, isAvailable = false)
        assertEquals(DeleteAuthOutcome.Failed, confirmOwnerForDelete(unavailable, "Wallet 1"))
        assertEquals(0, unavailable.calls.size, "must fail closed without calling authenticate when unavailable")

        val passThai = FakeBiometrics(BiometricResult.Success)
        assertEquals(DeleteAuthOutcome.Passed, confirmOwnerForDelete(passThai, "กระเป๋าใช้จ่าย"))
        assertEquals(
            listOf(FakeBiometrics.Call(removeReason("กระเป๋าใช้จ่าย"), allowPasscode = true)),
            passThai.calls,
        )

        val cancelled = FakeBiometrics(BiometricResult.Cancelled)
        assertEquals(DeleteAuthOutcome.Cancelled, confirmOwnerForDelete(cancelled, "Wallet 1"))
        assertEquals(
            listOf(FakeBiometrics.Call(removeReason("Wallet 1"), allowPasscode = true)),
            cancelled.calls,
        )

        for (failure in listOf(BiometricResult.Failed, BiometricResult.LockedOut, BiometricResult.Unavailable("locked"))) {
            val bio = FakeBiometrics(failure)
            assertEquals(DeleteAuthOutcome.Failed, confirmOwnerForDelete(bio, "Jade"), "$failure")
            assertEquals(
                listOf(FakeBiometrics.Call(removeReason("Jade"), allowPasscode = true)),
                bio.calls,
                "$failure",
            )
        }
    }

    // --- 1. External / hardware key: KeyringStore.tryDelete ---

    @Test
    fun keyringTryDeleteRefusesAllAuthFailuresWithoutMutatingBookOrPairingAndDeletesOnlyTargetOnPass(): Unit = runBlocking {
        val jadeFp = "11223344"
        val safe7Fp = "55667788"
        val jadeKey = SavedKey("key_1_$jadeFp", "Jade 1", jadeFp, "tpub-j", TESTNET_MULTISIG_ACCOUNT, KeySourceLabel.Jade, verified = true)
        val safe7Key = SavedKey("key_2_$safe7Fp", "Safe 7", safe7Fp, "tpub-s7", TESTNET_MULTISIG_ACCOUNT, KeySourceLabel.TrezorSafe7, verified = true)
        val rig = Rig()
        rig.addPhoneKey(PUBLIC_WORDS_12)
        rig.book.sync()
        val vault = vault(id = "vault_1", fp = safe7Fp)
        val hw = hardwareWallet(id = "hw_1", fp = jadeFp, addressType = AddressType.NATIVE_SEGWIT)
        val sig = singleSigRecord(id = "sig_1", fp = PUBLIC_FINGERPRINT, addressType = AddressType.NATIVE_SEGWIT)
        rig.pairings.write(safe7Fp, byteArrayOf(1, 2, 3))
        rig.pairings.write(jadeFp, byteArrayOf(4, 5, 6))
        rig.book.edit { it.copy(keys = listOf(jadeKey, safe7Key), vaults = listOf(vault), hardware = listOf(hw), singleSigs = listOf(sig)) }

        val beforeText = rig.storage.text
        val beforeWrites = rig.storage.writes
        val beforeOwner = storedOwner(rig.storage)

        for ((label, bio) in refusalOutcomes()) {
            assertEquals(
                KeyRemoval.Refused,
                rig.keyring.tryDelete(safe7Key.id) { confirmOwnerForDelete(bio, safe7Key.label) == DeleteAuthOutcome.Passed },
                label,
            )
            assertEquals(listOf(PUBLIC_FINGERPRINT, jadeFp, safe7Fp), rig.keyring.keys.map { it.fingerprint }, label)
            assertEquals(beforeText, rig.storage.text, label)
            assertEquals(beforeWrites, rig.storage.writes, label)
            assertEquals(beforeOwner, storedOwner(rig.storage), label)
            assertNotNull(rig.pairings.of(safe7Fp), label)
        }

        val pass = FakeBiometrics(BiometricResult.Success)
        assertEquals(
            KeyRemoval.Removed,
            rig.keyring.tryDelete(safe7Key.id) { confirmOwnerForDelete(pass, safe7Key.label) == DeleteAuthOutcome.Passed },
        )
        assertEquals(1, pass.calls.size)
        assertNull(rig.pairings.of(safe7Fp), "last key of safe7Fp drops Safe 7 pairing")
        assertEquals(listOf(PUBLIC_FINGERPRINT, jadeFp), rig.keyring.keys.map { it.fingerprint })
        assertEquals(listOf(vault), rig.book.current.vaults, "referencing vault stays intact")
        assertEquals(listOf(hw), rig.hardware.all, "hardware wallet stays intact")
        assertEquals(listOf(sig), rig.singleSigs.all, "single-sig wallet stays intact")

        // Deleting jadeKey keeps jadeFp pairing because hw still uses jadeFp, and preserves wallets.
        assertEquals(
            KeyRemoval.Removed,
            rig.keyring.tryDelete(jadeKey.id) { confirmOwnerForDelete(FakeBiometrics(BiometricResult.Success), jadeKey.label) == DeleteAuthOutcome.Passed },
        )
        assertNotNull(rig.pairings.of(jadeFp), "hardware wallet with jadeFp preserves pairing")
        assertEquals(listOf(PUBLIC_FINGERPRINT), rig.keyring.keys.map { it.fingerprint })
    }

    @Test
    fun keyringTryDeletePreCheckFailuresNeverInvokeOwnerCheck(): Unit = runBlocking {
        var calls = 0
        val countCheck: suspend () -> Boolean = { calls++; true }

        val rig = Rig()
        val phone = rig.addPhoneKey(PUBLIC_WORDS_12)
        rig.book.sync()
        val extKey = SavedKey("key_1_11223344", "Jade", "11223344", "tpub-j", TESTNET_MULTISIG_ACCOUNT, KeySourceLabel.Jade, verified = true)
        rig.book.edit { it.copy(keys = listOf(extKey)) }

        assertEquals(KeyRemoval.NotErased, rig.keyring.tryDelete("missing_id", countCheck))
        assertEquals(0, calls, "missing key must not prompt")

        val phoneKeyId = assertNotNull(phone.session.ownKey()).id
        assertEquals(KeyRemoval.NotErased, rig.keyring.tryDelete(phoneKeyId, countCheck))
        assertEquals(0, calls, "phone key passed to KeyringStore.tryDelete must not prompt")

        for ((label, storage) in unjudgedStorages()) {
            val unjudgedRig = Rig(storage = storage, ownersOverride = { VaultOwners(listOf(PUBLIC_FINGERPRINT), everyPlaceOpened = true) })
            unjudgedRig.book.sync()
            unjudgedRig.book.edit { it.copy(keys = listOf(extKey)) }
            assertEquals(KeyRemoval.NotErased, unjudgedRig.keyring.tryDelete(extKey.id, countCheck), label)
            assertEquals(0, calls, "$label must not prompt")
        }

        var unsyncedOwner: String? = null
        val unsyncedRig = Rig(
            storage = FakeVaultsStorage(encodedBook(keys = listOf(extKey))),
            ownersOverride = { unsyncedOwner?.let { VaultOwners(listOf(it), everyPlaceOpened = true) } },
        )
        unsyncedRig.book.edit { it.copy(keys = listOf(extKey)) }
        unsyncedOwner = PUBLIC_FINGERPRINT
        assertFalse(unsyncedRig.book.judged)
        assertEquals(KeyRemoval.NotErased, unsyncedRig.keyring.tryDelete(extKey.id, countCheck))
        assertEquals(0, calls, "unsynced book (opened == null) must not prompt")

        val noOwnerWithSavedBook = Rig(
            storage = FakeVaultsStorage(encodedBook(keys = listOf(extKey))),
            ownersOverride = { null },
        )
        noOwnerWithSavedBook.book.sync()
        noOwnerWithSavedBook.book.edit { it.copy(keys = listOf(extKey)) }
        assertEquals(KeyRemoval.NotErased, noOwnerWithSavedBook.keyring.tryDelete(extKey.id, countCheck))
        assertEquals(0, calls, "no saved owner over non-empty stored book must not prompt")

        // Pair with valid case where ownerCheck IS invoked.
        assertEquals(KeyRemoval.Removed, rig.keyring.tryDelete(extKey.id, countCheck))
        assertEquals(1, calls)
    }

    // --- 2. Phone key: Wallets.removeKey + SavedVaults.canHandOver ---

    @Test
    fun walletsRemoveKeyRefusesAllAuthFailuresWithoutErasingShelfOrHandingOverAndDeletesOnlyTargetOnPass(): Unit = runBlocking {
        val rig = Rig()
        val p1 = rig.addPhoneKey(PUBLIC_WORDS_12)
        val p2 = rig.addPhoneKey(PUBLIC_WORDS_24)
        rig.book.sync()
        val p1Fp = p1.session.fingerprint
        val p2Fp = p2.session.fingerprint
        val extKey = SavedKey("key_1_11223344", "Jade", "11223344", "tpub-j", TESTNET_MULTISIG_ACCOUNT, KeySourceLabel.Jade, verified = true)
        val sig = singleSigRecord(id = "sig_1", fp = p1Fp, addressType = AddressType.NATIVE_SEGWIT)
        val hw = hardwareWallet(id = "hw_1", fp = "11223344", addressType = AddressType.NATIVE_SEGWIT)
        val v = vault(id = "vault_1", fp = p1Fp)
        rig.book.edit { it.copy(keys = listOf(extKey), singleSigs = listOf(sig), hardware = listOf(hw), vaults = listOf(v), appLock = true) }

        val beforeText = rig.storage.text
        val beforeWrites = rig.storage.writes
        assertEquals(p1Fp, storedOwner(rig.storage))

        for ((label, bio) in refusalOutcomes()) {
            assertEquals(
                KeyRemoval.Refused,
                rig.wallets.removeKey(p1, rig.book, ownerCheck = { confirmOwnerForDelete(bio, p1.session.keyName) == DeleteAuthOutcome.Passed }),
                label,
            )
            assertEquals(listOf(Place.FIRST, Place.all[1]), rig.wallets.listed.map { it.place }, label)
            assertEquals(0, rig.shelf.places.getValue(Place.FIRST).erases, label)
            assertEquals(StoreProbe.Present, rig.shelf.places.getValue(Place.FIRST).probe(), label)
            assertEquals(beforeText, rig.storage.text, label)
            assertEquals(beforeWrites, rig.storage.writes, label)
            assertEquals(p1Fp, storedOwner(rig.storage), label)
        }

        // Passing auth deletes only p1, hands book over to p2, preserves wallets & p2.
        var nextAfterFirst: OpenWallet? = null
        assertEquals(
            KeyRemoval.Removed,
            rig.wallets.removeKey(
                p1,
                rig.book,
                ownerCheck = { confirmOwnerForDelete(FakeBiometrics(BiometricResult.Success), p1.session.keyName) == DeleteAuthOutcome.Passed },
            ) { nextAfterFirst = it },
        )
        assertEquals(Place.all[1], nextAfterFirst?.place)
        assertEquals(1, rig.shelf.places.getValue(Place.FIRST).erases)
        assertEquals(0, rig.shelf.places.getValue(Place.all[1]).erases)
        assertEquals(p2Fp, storedOwner(rig.storage))
        assertTrue(rig.wallets.appLockInForce(rig.book), "App Lock the book holds stays in force after the first key goes")
        assertEquals(listOf(p2), rig.wallets.listed)
        assertEquals(listOf(sig), rig.singleSigs.all)
        assertEquals(listOf(hw), rig.hardware.all)
        assertEquals(listOf(v), rig.book.current.vaults)
        assertEquals(listOf(extKey), rig.book.current.keys)

        // Passing auth on last phone key hands book over to DEVICE_BOOK_OWNER and preserves wallets.
        assertEquals(
            KeyRemoval.Removed,
            rig.wallets.removeKey(
                p2,
                rig.book,
                ownerCheck = { confirmOwnerForDelete(FakeBiometrics(BiometricResult.Success), p2.session.keyName) == DeleteAuthOutcome.Passed },
            ),
        )
        // App Lock was turned on in the book before the first deletion, so it is still in force with no phone key left.
        assertTrue(rig.wallets.appLockInForce(rig.book), "App Lock the book holds outlives the last key")
        assertEquals(1, rig.shelf.places.getValue(Place.all[1]).erases)
        assertEquals(DEVICE_BOOK_OWNER, storedOwner(rig.storage))
        assertEquals(emptyList(), rig.wallets.listed)
        assertEquals(Marker.Kept, rig.shelf.marker)
        assertEquals(listOf(sig), rig.singleSigs.all)
        assertEquals(listOf(hw), rig.hardware.all)
        assertEquals(listOf(v), rig.book.current.vaults)
        assertEquals(listOf(extKey), rig.book.current.keys)
    }

    @Test
    fun walletsRemoveKeyPreChecksAndCanHandOverEdgeCasesNeverInvokeOwnerCheckWhenBlocked(): Unit = runBlocking {
        var calls = 0
        val countCheck: suspend () -> Boolean = { calls++; true }

        // Unsaved & staged phone keys never prompt.
        val unsavedRig = Rig()
        unsavedRig.addPhoneKey(PUBLIC_WORDS_12)
        unsavedRig.book.sync()
        val notSavedWallet = assertNotNull(unsavedRig.wallets.beginAdd())
        unsavedRig.shelf.places.getValue(notSavedWallet.place).write = WriteResult.Unavailable(Why.Other)
        notSavedWallet.session.generateThisDevice()
        assertEquals(SaveState.NotSaved, notSavedWallet.session.saved)
        assertEquals(KeyRemoval.NotErased, unsavedRig.wallets.removeKey(notSavedWallet, unsavedRig.book, countCheck))
        assertEquals(0, calls, "unsaved phone key must not prompt")

        val stagedRig = Rig()
        stagedRig.addPhoneKey(PUBLIC_WORDS_12)
        stagedRig.book.sync()
        val staged = assertNotNull(stagedRig.wallets.beginAdd())
        staged.session.restoreFromWords(PUBLIC_WORDS_24, passphrase = "pw", accepted = false)
        assertEquals(SaveState.Staged, staged.session.saved)
        assertEquals(KeyRemoval.NotErased, stagedRig.wallets.removeKey(staged, stagedRig.book, countCheck))
        assertEquals(0, calls, "staged phone key must not prompt")

        // Unreadable, Damaged, and Newer books fail canHandOver without prompting.
        for ((label, storage) in unjudgedStorages()) {
            val badRig = Rig(storage = storage)
            val phone = badRig.addPhoneKey(PUBLIC_WORDS_12)
            assertEquals(KeyRemoval.NotErased, badRig.wallets.removeKey(phone, badRig.book, countCheck), label)
            assertEquals(0, calls, "$label must not prompt")
            assertEquals(0, badRig.shelf.places.getValue(phone.place).erases, label)
        }

        // owed == true when opened != leaving: sync fails to save owed edit -> canHandOver(leaving) is false -> never prompts.
        val owedRig = Rig()
        val p1 = owedRig.addPhoneKey(PUBLIC_WORDS_12)
        val p2 = owedRig.addPhoneKey(PUBLIC_WORDS_24)
        owedRig.book.sync()
        owedRig.book.edit { it.copy(keys = emptyList()) } // sets opened = p1.fingerprint
        assertEquals(p1.session.fingerprint, storedOwner(owedRig.storage))
        owedRig.storage.failWrite = true
        owedRig.book.edit { it.copy(appLock = true) } // owed = true, opened = p1
        assertFalse(owedRig.book.canHandOver(p2.session.fingerprint))
        assertEquals(KeyRemoval.NotErased, owedRig.wallets.removeKey(p2, owedRig.book, countCheck))
        assertEquals(0, calls, "owed edit under another owner must refuse before ownerCheck")
        assertEquals(0, owedRig.shelf.places.getValue(p2.place).erases)

        // owed == true when opened == leaving: canHandOver is true (handOver attempts write); if write still fails, returns NotErased without erasing shelf.
        assertTrue(owedRig.book.canHandOver(p1.session.fingerprint))
        assertEquals(KeyRemoval.NotErased, owedRig.wallets.removeKey(p1, owedRig.book, countCheck))
        assertEquals(1, calls)
        assertEquals(0, owedRig.shelf.places.getValue(p1.place).erases)

        // storage == null (memory-only SavedVaults): canHandOver is true, removeKey invokes ownerCheck and succeeds.
        val memRig = Rig()
        val memPhone = memRig.addPhoneKey(PUBLIC_WORDS_12)
        val memoryOnlyBook = SavedVaults.memoryOnly()
        assertTrue(memoryOnlyBook.canHandOver(memPhone.session.fingerprint))
        assertEquals(KeyRemoval.Removed, memRig.wallets.removeKey(memPhone, memoryOnlyBook, countCheck))
        assertEquals(2, calls)
        assertEquals(1, memRig.shelf.places.getValue(memPhone.place).erases)
    }

    @Test
    fun canHandOverHandlesOpenedNullDamagedNewerStorageNullAndMeNull(): Unit = runBlocking {
        // opened == null (never synced or unreadable with me() != null) -> false
        val unsynced = SavedVaults(FakeVaultsStorage(), KeyNetwork.TEST, owners = { VaultOwners(listOf(PUBLIC_FINGERPRINT), everyPlaceOpened = true) })
        assertFalse(unsynced.canHandOver(PUBLIC_FINGERPRINT), "opened == null must refuse handover")

        val unreadable = SavedVaults(
            FakeVaultsStorage().apply { unreadable = true },
            KeyNetwork.TEST,
            owners = { VaultOwners(listOf(PUBLIC_FINGERPRINT), everyPlaceOpened = true) },
        ).apply { sync() }
        assertFalse(unreadable.canHandOver(PUBLIC_FINGERPRINT))

        // Damaged / Newer even after sync (where opened becomes non-null) -> false
        val damaged = SavedVaults(FakeVaultsStorage("not a book"), KeyNetwork.TEST, owners = { VaultOwners(listOf(PUBLIC_FINGERPRINT), everyPlaceOpened = true) }).apply { sync() }
        assertEquals(VaultsHealth.Damaged, damaged.health)
        assertFalse(damaged.canHandOver(PUBLIC_FINGERPRINT))

        val newer = SavedVaults(FakeVaultsStorage(encodedBook().replaceFirst("MV3", "MV5")), KeyNetwork.TEST, owners = { VaultOwners(listOf(PUBLIC_FINGERPRINT), everyPlaceOpened = true) }).apply { sync() }
        assertEquals(VaultsHealth.Newer, newer.health)
        assertFalse(newer.canHandOver(PUBLIC_FINGERPRINT))

        // storage == null -> true
        assertTrue(SavedVaults.memoryOnly().canHandOver(PUBLIC_FINGERPRINT))

        // me() == null with storage != null: empty store -> true; non-empty or unreadable -> false
        val emptyNullOwner = SavedVaults(FakeVaultsStorage(""), KeyNetwork.TEST, owners = { null }).apply { sync() }
        assertTrue(emptyNullOwner.canHandOver(PUBLIC_FINGERPRINT))

        val nonEmptyNullOwner = SavedVaults(FakeVaultsStorage(encodedBook()), KeyNetwork.TEST, owners = { null }).apply { sync() }
        assertFalse(nonEmptyNullOwner.canHandOver(PUBLIC_FINGERPRINT))

        val unreadableNullOwner = SavedVaults(FakeVaultsStorage().also { it.unreadable = true }, KeyNetwork.TEST, owners = { null }).apply { sync() }
        assertFalse(unreadableNullOwner.canHandOver(PUBLIC_FINGERPRINT))
    }

    // --- 3. Phone single-sig wallet: SingleSigWallets.remove ---

    @Test
    fun singleSigRemoveRefusesAllAuthFailuresWithoutMutatingBookAndDeletesOnlyTargetOnPass(): Unit = runBlocking {
        val rig = Rig()
        val phone = rig.addPhoneKey(PUBLIC_WORDS_12)
        rig.book.sync()
        val s1 = assertIs<SingleSigAdd.Added>(rig.singleSigs.add(AddressType.NATIVE_SEGWIT, accountKey(AddressType.NATIVE_SEGWIT))).wallet
        val s2 = assertIs<SingleSigAdd.Added>(rig.singleSigs.add(AddressType.TAPROOT, accountKey(AddressType.TAPROOT))).wallet
        val extKey = SavedKey("key_1_11223344", "Jade", "11223344", "tpub-j", TESTNET_MULTISIG_ACCOUNT, KeySourceLabel.Jade, verified = true)
        val hw = hardwareWallet(id = "hw_1", fp = "11223344", addressType = AddressType.NATIVE_SEGWIT)
        val v = vault(id = "vault_1", fp = PUBLIC_FINGERPRINT)
        rig.book.edit { it.copy(keys = listOf(extKey), hardware = listOf(hw), vaults = listOf(v)) }

        val beforeText = rig.storage.text
        val beforeWrites = rig.storage.writes
        val beforeOwner = storedOwner(rig.storage)

        for ((label, bio) in refusalOutcomes()) {
            assertEquals(
                SingleSigRemoval.Refused,
                rig.singleSigs.remove(s1.id) { confirmOwnerForDelete(bio, s1.name) == DeleteAuthOutcome.Passed },
                label,
            )
            assertEquals(listOf(s1, s2), rig.singleSigs.all, label)
            assertEquals(beforeText, rig.storage.text, label)
            assertEquals(beforeWrites, rig.storage.writes, label)
            assertEquals(beforeOwner, storedOwner(rig.storage), label)
        }

        val pass = FakeBiometrics(BiometricResult.Success)
        assertEquals(
            SingleSigRemoval.Removed,
            rig.singleSigs.remove(s1.id) { confirmOwnerForDelete(pass, s1.name) == DeleteAuthOutcome.Passed },
        )
        assertEquals(1, pass.calls.size)
        assertEquals(listOf(s2), rig.singleSigs.all)
        assertEquals(listOf(phone), rig.wallets.listed, "phone key stays intact")
        assertEquals(0, rig.shelf.places.getValue(Place.FIRST).erases)
        assertEquals(listOf(PUBLIC_FINGERPRINT, "11223344"), rig.keyring.keys.map { it.fingerprint })
        assertEquals(listOf(hw), rig.hardware.all)
        assertEquals(listOf(v), rig.book.current.vaults)
    }

    @Test
    fun singleSigRemovePreCheckFailuresNeverInvokeOwnerCheck(): Unit = runBlocking {
        var calls = 0
        val countCheck: suspend () -> Boolean = { calls++; true }
        val sig = singleSigRecord(id = "sig_1", fp = PUBLIC_FINGERPRINT, addressType = AddressType.NATIVE_SEGWIT)

        val readyRig = Rig()
        readyRig.addPhoneKey(PUBLIC_WORDS_12)
        readyRig.book.sync()
        assertEquals(SingleSigRemoval.Removed, readyRig.singleSigs.remove("missing_sig", countCheck))
        assertEquals(0, calls, "missing single-sig id must not prompt")

        // MemoryOnly (storage == null)
        val memBook = SavedVaults.memoryOnly().apply { edit { it.copy(singleSigs = listOf(sig)) } }
        val memSingleSigs = SingleSigWallets(memBook, phoneKeys = { emptyList() }, notKept = EVERY_KEY_KEPT, unopened = { emptyMap() })
        assertEquals(SingleSigRemoval.NotSaved, memSingleSigs.remove(sig.id, countCheck))
        assertEquals(0, calls, "MemoryOnly book must not prompt")

        // MemoryOnly (me() == null)
        val noOwnerRig = Rig(storage = FakeVaultsStorage(), ownersOverride = { null })
        noOwnerRig.book.sync()
        noOwnerRig.book.edit { it.copy(singleSigs = listOf(sig)) }
        assertEquals(SingleSigRemoval.NotSaved, noOwnerRig.singleSigs.remove(sig.id, countCheck))
        assertEquals(0, calls, "null owners must not prompt")

        // Unjudged (unreadable, Damaged, Newer, unsynced) with item in memory
        for ((label, storage) in unjudgedStorages()) {
            val badRig = Rig(storage = storage, ownersOverride = { VaultOwners(listOf(PUBLIC_FINGERPRINT), everyPlaceOpened = true) })
            badRig.book.sync()
            badRig.book.edit { it.copy(singleSigs = listOf(sig)) }
            assertEquals(SingleSigRemoval.NotSaved, badRig.singleSigs.remove(sig.id, countCheck), label)
            assertEquals(0, calls, "$label must not prompt")
        }

        var unsyncedOwner: String? = null
        val unsyncedRig = Rig(
            storage = FakeVaultsStorage(encodedBook(singleSigs = listOf(sig))),
            ownersOverride = { unsyncedOwner?.let { VaultOwners(listOf(it), everyPlaceOpened = true) } },
        )
        unsyncedRig.book.edit { it.copy(singleSigs = listOf(sig)) }
        unsyncedOwner = PUBLIC_FINGERPRINT
        assertEquals(BookSaving.Unjudged, unsyncedRig.book.saving)
        assertEquals(SingleSigRemoval.NotSaved, unsyncedRig.singleSigs.remove(sig.id, countCheck))
        assertEquals(0, calls, "unsynced book must not prompt")

        // Pair with ready case where ownerCheck IS invoked and write failure keeps wallet.
        readyRig.book.edit { it.copy(singleSigs = listOf(sig)) }
        readyRig.storage.failWrite = true
        assertEquals(SingleSigRemoval.NotSaved, readyRig.singleSigs.remove(sig.id, countCheck))
        assertEquals(1, calls)
        assertEquals(listOf(sig), readyRig.singleSigs.all)
    }

    @Test
    fun singleSigRemoveOnUnjudgedBookWhenWalletIsOnlyOnDiskReturnsNotSavedWithoutPrompting(): Unit = runBlocking {
        var calls = 0
        val countCheck: suspend () -> Boolean = { calls++; true }
        val storedSig = singleSigRecord(id = "sig_1", fp = PUBLIC_FINGERPRINT, addressType = AddressType.NATIVE_SEGWIT)

        // Unjudged / unready books never loaded into memory: singleSigs.all is empty, so remove(storedSig.id) MUST NOT falsely return Removed.
        val cases = unjudgedStorages(singleSigs = listOf(storedSig)) +
            ("unsynced book" to FakeVaultsStorage(encodedBook(singleSigs = listOf(storedSig)))) +
            ("null owner with stored book" to FakeVaultsStorage(encodedBook(singleSigs = listOf(storedSig))))

        for ((label, storage) in cases) {
            calls = 0
            val owners: () -> VaultOwners? = if (label.startsWith("null owner")) {
                { null }
            } else {
                { VaultOwners(listOf(PUBLIC_FINGERPRINT), everyPlaceOpened = true) }
            }
            val rig = Rig(storage = storage, ownersOverride = owners)
            if (label != "unsynced book") rig.book.sync()
            val beforeText = storage.text
            val beforeWrites = storage.writes
            assertFalse(rig.book.judged, "$label must be unjudged")
            assertTrue(rig.book.saving != BookSaving.Ready, "$label must not be Ready")
            assertEquals(emptyList(), rig.singleSigs.all, "$label must not load wallet into memory")

            assertEquals(SingleSigRemoval.NotSaved, rig.singleSigs.remove(storedSig.id, countCheck), label)
            assertEquals(0, calls, "$label must not invoke ownerCheck")
            assertEquals(beforeText, storage.text, "$label must leave disk unchanged")
            assertEquals(beforeWrites, storage.writes, "$label must not write disk")

            if (label == "unreadable book" || label == "unsynced book") {
                storage.unreadable = false
                rig.book.sync()
                assertEquals(listOf(storedSig), rig.singleSigs.all, "$label loads wallet once synced")
                assertEquals(SingleSigRemoval.Removed, rig.singleSigs.remove(storedSig.id, countCheck), "$label removes once ready")
                assertEquals(1, calls, "$label prompts once ready")
                assertEquals(emptyList(), rig.singleSigs.all, "$label clears wallet after removal")
            }
        }
    }

    // --- 4. Hardware single-sig wallet: HardwareWallets.remove ---

    @Test
    fun hardwareRemoveRefusesAllAuthFailuresWithoutMutatingBookOrPairingAndDeletesOnlyTargetOnPass(): Unit = runBlocking {
        val jadeFp = "11223344"
        val safe7Fp = "55667788"
        val rig = Rig()
        val phone = rig.addPhoneKey(PUBLIC_WORDS_12)
        rig.book.sync()
        val hw1 = hardwareWallet(id = "hw_1", fp = jadeFp, addressType = AddressType.NATIVE_SEGWIT, kind = WalletKind.JADE)
        val hw2 = hardwareWallet(id = "hw_2", fp = safe7Fp, addressType = AddressType.TAPROOT, kind = WalletKind.TREZOR_SAFE7)
        val jadeKey = SavedKey("key_1_$jadeFp", "Jade", jadeFp, "tpub-j", TESTNET_MULTISIG_ACCOUNT, KeySourceLabel.Jade, verified = true)
        val sig = singleSigRecord(id = "sig_1", fp = PUBLIC_FINGERPRINT, addressType = AddressType.NATIVE_SEGWIT)
        val v = vault(id = "vault_1", fp = safe7Fp)
        rig.pairings.write(jadeFp, byteArrayOf(1, 2))
        rig.pairings.write(safe7Fp, byteArrayOf(3, 4))
        rig.book.edit { it.copy(keys = listOf(jadeKey), hardware = listOf(hw1, hw2), singleSigs = listOf(sig), vaults = listOf(v)) }

        val beforeText = rig.storage.text
        val beforeWrites = rig.storage.writes
        val beforeOwner = storedOwner(rig.storage)

        for ((label, bio) in refusalOutcomes()) {
            assertEquals(
                HardwareRemoval.Refused,
                rig.hardware.remove(hw2.id) { confirmOwnerForDelete(bio, hw2.name) == DeleteAuthOutcome.Passed },
                label,
            )
            assertEquals(listOf(hw1, hw2), rig.hardware.all, label)
            assertEquals(beforeText, rig.storage.text, label)
            assertEquals(beforeWrites, rig.storage.writes, label)
            assertEquals(beforeOwner, storedOwner(rig.storage), label)
            assertNotNull(rig.pairings.of(safe7Fp), label)
        }

        val pass = FakeBiometrics(BiometricResult.Success)
        assertEquals(
            HardwareRemoval.Removed,
            rig.hardware.remove(hw2.id) { confirmOwnerForDelete(pass, hw2.name) == DeleteAuthOutcome.Passed },
        )
        assertEquals(1, pass.calls.size)
        assertNull(rig.pairings.of(safe7Fp), "no saved key or hardware wallet remains for safe7Fp")
        assertEquals(listOf(hw1), rig.hardware.all)
        assertEquals(listOf(PUBLIC_FINGERPRINT, jadeFp), rig.keyring.keys.map { it.fingerprint })
        assertEquals(listOf(phone), rig.wallets.listed)
        assertEquals(listOf(sig), rig.singleSigs.all)
        assertEquals(listOf(v), rig.book.current.vaults)

        // Removing hw1 preserves jadeFp pairing because jadeKey is still in KeyringStore.
        assertEquals(
            HardwareRemoval.Removed,
            rig.hardware.remove(hw1.id) { confirmOwnerForDelete(FakeBiometrics(BiometricResult.Success), hw1.name) == DeleteAuthOutcome.Passed },
        )
        assertNotNull(rig.pairings.of(jadeFp), "saved key in keyring preserves Safe 7 pairing")
        assertEquals(emptyList(), rig.hardware.all)
    }

    @Test
    fun hardwareRemovePreCheckFailuresNeverInvokeOwnerCheck(): Unit = runBlocking {
        var calls = 0
        val countCheck: suspend () -> Boolean = { calls++; true }
        val hw = hardwareWallet(id = "hw_1", fp = "11223344", addressType = AddressType.NATIVE_SEGWIT)

        val readyRig = Rig()
        readyRig.addPhoneKey(PUBLIC_WORDS_12)
        readyRig.book.sync()
        assertEquals(HardwareRemoval.Removed, readyRig.hardware.remove("missing_hw", countCheck))
        assertEquals(0, calls, "missing hardware id must not prompt")

        val memBook = SavedVaults.memoryOnly().apply { edit { it.copy(hardware = listOf(hw)) } }
        assertEquals(HardwareRemoval.NotSaved, HardwareWallets(memBook).remove(hw.id, countCheck))
        assertEquals(0, calls, "MemoryOnly book must not prompt")

        val noOwnerRig = Rig(storage = FakeVaultsStorage(), ownersOverride = { null })
        noOwnerRig.book.sync()
        noOwnerRig.book.edit { it.copy(hardware = listOf(hw)) }
        assertEquals(HardwareRemoval.NotSaved, noOwnerRig.hardware.remove(hw.id, countCheck))
        assertEquals(0, calls, "null owners must not prompt")

        for ((label, storage) in unjudgedStorages()) {
            val badRig = Rig(storage = storage, ownersOverride = { VaultOwners(listOf(PUBLIC_FINGERPRINT), everyPlaceOpened = true) })
            badRig.book.sync()
            badRig.book.edit { it.copy(hardware = listOf(hw)) }
            assertEquals(HardwareRemoval.NotSaved, badRig.hardware.remove(hw.id, countCheck), label)
            assertEquals(0, calls, "$label must not prompt")
        }

        var unsyncedOwner: String? = null
        val unsyncedRig = Rig(
            storage = FakeVaultsStorage(encodedBook(hardware = listOf(hw))),
            ownersOverride = { unsyncedOwner?.let { VaultOwners(listOf(it), everyPlaceOpened = true) } },
        )
        unsyncedRig.book.edit { it.copy(hardware = listOf(hw)) }
        unsyncedOwner = PUBLIC_FINGERPRINT
        assertEquals(BookSaving.Unjudged, unsyncedRig.book.saving)
        assertEquals(HardwareRemoval.NotSaved, unsyncedRig.hardware.remove(hw.id, countCheck))
        assertEquals(0, calls, "unsynced book must not prompt")

        // Pair with ready case where ownerCheck IS invoked.
        readyRig.book.edit { it.copy(hardware = listOf(hw)) }
        assertEquals(HardwareRemoval.Removed, readyRig.hardware.remove(hw.id, countCheck))
        assertEquals(1, calls)
    }

    @Test
    fun hardwareRemoveOnUnjudgedBookWhenWalletIsOnlyOnDiskReturnsNotSavedWithoutPrompting(): Unit = runBlocking {
        var calls = 0
        val countCheck: suspend () -> Boolean = { calls++; true }
        val storedHw = hardwareWallet(id = "hw_1", fp = "11223344", addressType = AddressType.NATIVE_SEGWIT)

        // Unjudged / unready books never loaded into memory: hardware.all is empty, so remove(storedHw.id) MUST NOT falsely return Removed.
        val cases = unjudgedStorages(hardware = listOf(storedHw)) +
            ("unsynced book" to FakeVaultsStorage(encodedBook(hardware = listOf(storedHw)))) +
            ("null owner with stored book" to FakeVaultsStorage(encodedBook(hardware = listOf(storedHw))))

        for ((label, storage) in cases) {
            calls = 0
            val owners: () -> VaultOwners? = if (label.startsWith("null owner")) {
                { null }
            } else {
                { VaultOwners(listOf(PUBLIC_FINGERPRINT), everyPlaceOpened = true) }
            }
            val rig = Rig(storage = storage, ownersOverride = owners)
            rig.pairings.write(storedHw.fingerprint, byteArrayOf(1, 2, 3))
            if (label != "unsynced book") rig.book.sync()
            val beforeText = storage.text
            val beforeWrites = storage.writes
            assertFalse(rig.book.judged, "$label must be unjudged")
            assertTrue(rig.book.saving != BookSaving.Ready, "$label must not be Ready")
            assertEquals(emptyList(), rig.hardware.all, "$label must not load wallet into memory")

            assertEquals(HardwareRemoval.NotSaved, rig.hardware.remove(storedHw.id, countCheck), label)
            assertEquals(0, calls, "$label must not invoke ownerCheck")
            assertEquals(beforeText, storage.text, "$label must leave disk unchanged")
            assertEquals(beforeWrites, storage.writes, "$label must not write disk")
            assertNotNull(rig.pairings.of(storedHw.fingerprint), "$label must keep pairing")

            if (label == "unreadable book" || label == "unsynced book") {
                storage.unreadable = false
                rig.book.sync()
                assertEquals(listOf(storedHw), rig.hardware.all, "$label loads wallet once synced")
                assertEquals(HardwareRemoval.Removed, rig.hardware.remove(storedHw.id, countCheck), "$label removes once ready")
                assertEquals(1, calls, "$label prompts once ready")
                assertEquals(emptyList(), rig.hardware.all, "$label clears wallet after removal")
                assertNull(rig.pairings.of(storedHw.fingerprint), "$label drops unused pairing after removal")
            }
        }
    }

    // --- 5. Multisig vault: VaultDraft.remove ---

    @Test
    fun vaultDraftRemoveRefusesAllAuthFailuresWithoutMutatingBookAndDeletesOnlyTargetOnPass(): Unit = runBlocking {
        val jadeFp = "11223344"
        val rig = Rig()
        val phone = rig.addPhoneKey(PUBLIC_WORDS_12)
        rig.book.sync()
        val jadeKey = SavedKey("key_1_$jadeFp", "Jade", jadeFp, "tpub-j", TESTNET_MULTISIG_ACCOUNT, KeySourceLabel.Jade, verified = true)
        val v1 = vault(id = "vault_1", name = "Vault 1", fp = jadeFp)
        val v2 = vault(id = "vault_2", name = "Vault 2", fp = PUBLIC_FINGERPRINT)
        val sig = singleSigRecord(id = "sig_1", fp = PUBLIC_FINGERPRINT, addressType = AddressType.NATIVE_SEGWIT)
        val hw = hardwareWallet(id = "hw_1", fp = jadeFp, addressType = AddressType.NATIVE_SEGWIT)
        rig.book.edit { it.copy(keys = listOf(jadeKey), vaults = listOf(v1, v2), singleSigs = listOf(sig), hardware = listOf(hw)) }
        rig.vaultDraft.noteCreated(v1)

        val beforeText = rig.storage.text
        val beforeWrites = rig.storage.writes
        val beforeOwner = storedOwner(rig.storage)

        for ((label, bio) in refusalOutcomes()) {
            assertEquals(
                VaultRemoval.Refused,
                rig.vaultDraft.remove(v1.id) { confirmOwnerForDelete(bio, v1.name) == DeleteAuthOutcome.Passed },
                label,
            )
            assertEquals(listOf(v1, v2), rig.vaultDraft.created, label)
            assertEquals(v1.id, rig.vaultDraft.selectedVaultId, label)
            assertEquals(beforeText, rig.storage.text, label)
            assertEquals(beforeWrites, rig.storage.writes, label)
            assertEquals(beforeOwner, storedOwner(rig.storage), label)
        }

        val pass = FakeBiometrics(BiometricResult.Success)
        assertEquals(
            VaultRemoval.Removed,
            rig.vaultDraft.remove(v1.id) { confirmOwnerForDelete(pass, v1.name) == DeleteAuthOutcome.Passed },
        )
        assertEquals(1, pass.calls.size)
        assertEquals(listOf(v2), rig.vaultDraft.created)
        assertNull(rig.vaultDraft.selectedVaultId)
        assertEquals(listOf(PUBLIC_FINGERPRINT, jadeFp), rig.keyring.keys.map { it.fingerprint }, "all keys stay intact")
        assertEquals(listOf(phone), rig.wallets.listed)
        assertEquals(listOf(sig), rig.singleSigs.all)
        assertEquals(listOf(hw), rig.hardware.all)
    }

    @Test
    fun vaultDraftRemovePreCheckFailuresNeverInvokeOwnerCheck(): Unit = runBlocking {
        var calls = 0
        val countCheck: suspend () -> Boolean = { calls++; true }
        val v = vault(id = "vault_1", fp = PUBLIC_FINGERPRINT)

        val readyRig = Rig()
        readyRig.addPhoneKey(PUBLIC_WORDS_12)
        readyRig.book.sync()
        assertEquals(VaultRemoval.Removed, readyRig.vaultDraft.remove("missing_vault", countCheck))
        assertEquals(0, calls, "missing vault on judged book must not prompt")

        for ((label, storage) in unjudgedStorages()) {
            val badRig = Rig(storage = storage, ownersOverride = { VaultOwners(listOf(PUBLIC_FINGERPRINT), everyPlaceOpened = true) })
            badRig.book.sync()
            badRig.book.edit { it.copy(vaults = listOf(v)) }
            assertEquals(VaultRemoval.NotSaved, badRig.vaultDraft.remove(v.id, countCheck), label)
            assertEquals(0, calls, "$label must not prompt")
        }

        // Pair with ready case where ownerCheck IS invoked.
        readyRig.book.edit { it.copy(vaults = listOf(v)) }
        assertEquals(VaultRemoval.Removed, readyRig.vaultDraft.remove(v.id, countCheck))
        assertEquals(1, calls)
    }

    @Test
    fun vaultDraftRemoveOnUnjudgedBookWhenVaultIsOnlyOnDiskReturnsNotSavedWithoutPrompting(): Unit = runBlocking {
        var calls = 0
        val countCheck: suspend () -> Boolean = { calls++; true }
        val storedVault = vault(id = "vault_1", fp = PUBLIC_FINGERPRINT)

        // Unjudged books that were never opened into memory (Damaged, Newer, unreadable, unsynced, or null owners with non-empty book):
        // book.current.vaults is empty, so remove(storedVault.id) MUST NOT falsely return VaultRemoval.Removed!
        val cases = unjudgedStorages() +
            ("unsynced book" to FakeVaultsStorage(encodedBook(vaults = listOf(storedVault)))) +
            ("null owner with stored book" to FakeVaultsStorage(encodedBook(vaults = listOf(storedVault))))

        for ((label, storage) in cases) {
            val owners: () -> VaultOwners? = if (label.startsWith("null owner")) {
                { null }
            } else {
                { VaultOwners(listOf(PUBLIC_FINGERPRINT), everyPlaceOpened = true) }
            }
            val book = SavedVaults(
                storage = storage,
                network = KeyNetwork.TEST,
                owners = owners,
                deriveAddress = { xpubs, m -> "addr-$m-${xpubs.joinToString("+")}" },
            )
            if (label != "unsynced book") book.sync()
            assertFalse(book.judged, "$label must be unjudged")
            assertEquals(VaultRemoval.NotSaved, VaultDraft(book).remove(storedVault.id, countCheck), label)
            assertEquals(0, calls, "$label must not invoke ownerCheck")
        }
    }

    // --- Fixtures ---

    private fun keyForWords(words: List<String>, passphrase: String = ""): SoftwareAccountKey {
        val base = words.joinToString(" ").hashCode().toUInt()
        val fp = if (words == PUBLIC_WORDS_12 && passphrase.isEmpty()) {
            PUBLIC_FINGERPRINT
        } else {
            (base xor passphrase.hashCode().toUInt()).toString(16).padStart(8, '0')
        }
        return SoftwareAccountKey(words, fp, "tpub-own-$fp", TESTNET_MULTISIG_ACCOUNT)
    }

    private fun accountKey(type: AddressType, fingerprint: String = PUBLIC_FINGERPRINT): HwAccountKey =
        HwAccountKey(PUBLIC_ACCOUNTS.getValue(type).xpub, fingerprint, oneKeyPath(type, KeyNetwork.TEST))

    private fun singleSigRecord(id: String, fp: String, addressType: AddressType): SingleSigRecord {
        val acc = PUBLIC_ACCOUNTS.getValue(addressType)
        return SingleSigRecord(id, "กระเป๋าใช้จ่าย", addressType, fp, acc.xpub, acc.receive0, network = KeyNetwork.TEST)
    }

    private fun hardwareWallet(
        id: String,
        fp: String,
        addressType: AddressType,
        kind: WalletKind = WalletKind.JADE,
    ): HardwareWallet {
        val acc = PUBLIC_ACCOUNTS.getValue(addressType)
        val addr = firstAddressFor(oneKeyDescriptor(addressType, KeyNetwork.TEST, fp, acc.xpub))
        return HardwareWallet(id, "กระเป๋า $id", kind, addressType, fp, acc.xpub, addr, network = KeyNetwork.TEST)
    }

    private fun vault(id: String, name: String = "Wallet 1", fp: String): CreatedVault = CreatedVault(
        id = id,
        name = name,
        m = 1,
        n = 1,
        policy = CustodyPolicy.PersonalCustody,
        address = "addr-1-tpub-$fp",
        bsms = "BSMS 1.0\nwsh(sortedmulti(1,[$fp/48'/1'/0'/2']tpub-$fp))\n/0/*,/1/*",
        keyFingerprints = listOf(fp),
        hasMockKey = true,
    )

    private fun firstAddressFor(descriptor: String): String {
        val fp = descriptor.substringAfter('[').substringBefore('/')
        val type = when {
            descriptor.startsWith("pkh(") -> AddressType.LEGACY
            descriptor.startsWith("sh(wpkh(") -> AddressType.NESTED_SEGWIT
            descriptor.startsWith("wpkh(") -> AddressType.NATIVE_SEGWIT
            else -> AddressType.TAPROOT
        }
        return PUBLIC_ACCOUNTS.getValue(type).receive0 + if (fp == PUBLIC_FINGERPRINT) "" else "-$fp"
    }

    private fun encodedBook(
        keys: List<SavedKey> = emptyList(),
        vaults: List<CreatedVault> = emptyList(),
        hardware: List<HardwareWallet> = emptyList(),
        singleSigs: List<SingleSigRecord> = emptyList(),
    ): String {
        val storage = FakeVaultsStorage()
        val book = SavedVaults(
            storage = storage,
            network = KeyNetwork.TEST,
            owners = { VaultOwners(listOf(PUBLIC_FINGERPRINT), everyPlaceOpened = true) },
            deriveAddress = { xpubs, m -> "addr-$m-${xpubs.joinToString("+")}" },
            describe = { descriptor, _ -> WalletShape(1u, emptyList(), firstAddressFor(descriptor), 0uL) },
        ).apply { sync() }
        book.edit { it.copy(keys = keys, vaults = vaults, hardware = hardware, singleSigs = singleSigs) }
        return storage.text
    }

    private fun unjudgedStorages(
        hardware: List<HardwareWallet> = emptyList(),
        singleSigs: List<SingleSigRecord> = emptyList(),
    ): List<Pair<String, FakeVaultsStorage>> = listOf(
        "damaged book" to FakeVaultsStorage("not a book"),
        "newer book" to FakeVaultsStorage(encodedBook(hardware = hardware, singleSigs = singleSigs).replaceFirst("MV3", "MV5")),
        "unreadable book" to FakeVaultsStorage(encodedBook(hardware = hardware, singleSigs = singleSigs)).apply { unreadable = true },
    )
}

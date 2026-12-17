package com.mebit.app.data

import com.mebit.app.Marker
import com.mebit.app.Place
import com.mebit.app.data.SingleSigWallet.WalletMode
import com.mebit.app.navigation.Boot
import com.mebit.app.navigation.MovieRoute
import com.mebit.app.navigation.WalletGateState
import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.HotScan
import com.mebit.ffi.signer.HotSendResult
import com.mebit.ffi.signer.HotTx
import com.mebit.ffi.signer.HotTxDetail
import com.mebit.ffi.signer.HotWalletSnapshot
import com.mebit.ffi.signer.HwAccountKey
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.MobileSignerException
import com.mebit.ffi.signer.PreparedSend
import com.mebit.ffi.signer.QuotedSend
import com.mebit.ffi.signer.SoftwareAccountKey
import com.mebit.ffi.signer.WalletKind
import com.mebit.ffi.signer.hotAccountXpub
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

class SingleSigWalletsTest {
    private val bip48Xpub = "tpubDFH9dgzveyD8zTbPUFuLrGmCydNvxehyNdUXKJAQN8x4aZ4j6UZqGfnqFrD4NqyaTVGKbvEW54tsvPTK2UoSbCC1PJY8iCNiwTL3RWZEheQ"
    private val jadeFp = "11223344"
    private val jadeKey = SavedKey("key_1_$jadeFp", "Jade ของฉัน", jadeFp, "tpub-jade", TESTNET_MULTISIG_ACCOUNT, KeySourceLabel.Jade, verified = true)

    private fun accountKey(type: AddressType, fingerprint: String = PUBLIC_FINGERPRINT): HwAccountKey =
        HwAccountKey(PUBLIC_ACCOUNTS.getValue(type).xpub, fingerprint, oneKeyPath(type, KeyNetwork.TEST))

    private fun phoneRig(
        storage: FakeVaultsStorage = FakeVaultsStorage(),
        shelf: FakeShelf = FakeShelf(),
        pairings: FakePairings = FakePairings(),
        guards: FakePlainFile = FakePlainFile(),
        bookOwnerCheck: suspend (String) -> UnlockResult? = { null },
        core: DescribedCore = fakeCore(),
    ): DecoupledRig {
        lateinit var book: SavedVaults
        val wallets = Wallets(
            shelf = shelf,
            payments = PendingPayments(guards),
            forgetBook = {
                storage.delete()
                pairings.deleteAll()
            },
            forgetScans = {},
            newKey = { _, _, _ -> SoftwareAccountKey(PUBLIC_WORDS_12, PUBLIC_FINGERPRINT, bip48Xpub, TESTNET_MULTISIG_ACCOUNT) },
            restoreKey = { w, _, _, _ -> SoftwareAccountKey(w, PUBLIC_FINGERPRINT, bip48Xpub, TESTNET_MULTISIG_ACCOUNT) },
            bookGuardKeys = { book.guardKeys() },
            bookHardware = { book.current.hardware },
            probeBook = storage::probe,
            bookOwnerCheck = bookOwnerCheck,
        )
        book = SavedVaults(
            storage,
            KeyNetwork.TEST,
            owners = { wallets.vaultOwners() },
            deriveAddress = { xpubs, m -> "addr-$m-" + xpubs.joinToString("+") },
            onSaved = { shelf.store(Place.FIRST).writeMarker(Marker.Kept) },
        )
        val keyring = KeyringStore(book = book, ownKeys = { wallets.ownKeys() }, pairings = pairings)
        val hardware = HardwareWallets(book, pairings, wallets.payments, wallets::guardKeys, core = core)
        var quoteCalls = 0
        var prepareCalls = 0
        var bumpCalls = 0
        val singleSigs = SingleSigWallets(
            book = book,
            phoneKeys = { wallets.listed },
            payments = wallets.payments,
            guardKeys = wallets::guardKeys,
            core = core,
            quoteSend = { _, _, _, _, _, amount, rate ->
                quoteCalls++
                QuotedSend(rate * 141uL, amount ?: 50_000uL, 0uL, 141uL)
            },
            prepareAtRate = { _, _, _, _, _, amount, rate ->
                prepareCalls++
                PreparedSend(SIGNED_TXID, SIGNED_HEX, rate * 141uL, amount)
            },
            prepareAll = { _, _, _, _, _, rate ->
                prepareCalls++
                PreparedSend(SIGNED_TXID, SIGNED_HEX, rate * 141uL, 50_000uL)
            },
            bumpAtRate = { _, _, _, _, _, rate ->
                bumpCalls++
                PreparedSend(SIGNED_TXID, SIGNED_HEX, rate * 141uL, 50_000uL)
            },
            cancelAtRate = { _, _, _, _, _, rate ->
                bumpCalls++
                PreparedSend(SIGNED_TXID, SIGNED_HEX, rate * 141uL, 50_000uL)
            },
        )
        return DecoupledRig(
            storage = storage,
            shelf = shelf,
            pairings = pairings,
            guards = guards,
            wallets = wallets,
            book = book,
            keyring = keyring,
            hardware = hardware,
            singleSigs = singleSigs,
            counts = { Triple(quoteCalls, prepareCalls, bumpCalls) },
        )
    }

    private fun fakeCore(
        balanceSats: ULong = 80_000uL,
        spendableSats: ULong = 75_000uL,
        receiveAddress: String = "tb1qfreshreceive",
        txs: List<HotTx> = listOf(HotTx("a".repeat(64), 80_000, 2u, 1_790_000_000uL)),
        postOutcome: () -> HotSendResult = { HotSendResult(SIGNED_TXID) },
        onPost: () -> Unit = {},
    ) = DescribedCore(
        snapshot = { _, n -> HotWalletSnapshot(receiveAddress, balanceSats, spendableSats, n, HotScan.COMPLETE) },
        history = { _, _ -> txs },
        detail = { _, _, txid ->
            txs.firstOrNull { it.txid == txid }?.let { HotTxDetail(it, 80_000uL, emptyList(), emptyList(), 141uL, 222uL, 141uL, false) }
        },
        lastReceive = { _, _ -> "tb1qoffline" },
        postHex = { _, _, _ ->
            onPost()
            postOutcome()
        },
    )

    @Test
    fun addingAPhoneKeyByGenerateOrImportCreatesZeroWalletsAndSetsTypeConfirmed() {
        val gen = phoneRig()
        gen.book.sync()
        val w1 = assertNotNull(gen.wallets.beginAdd())
        w1.session.generateThisDevice()
        assertEquals(SaveState.Saved, w1.session.saved)
        assertTrue(w1.session.addressTypeConfirmed)
        assertEquals(1, gen.wallets.listed.size)
        assertEquals(listOf(PUBLIC_FINGERPRINT), gen.keyring.keys.map { it.fingerprint })
        assertEquals(emptyList(), gen.singleSigs.all, "generating a phone key creates 0 wallets")
        assertEquals(emptyList(), gen.book.current.singleSigs)

        val imp = phoneRig()
        imp.book.sync()
        val w2 = assertNotNull(imp.wallets.beginAdd())
        w2.session.restoreFromWords(PUBLIC_WORDS_12)
        assertEquals(SaveState.Saved, w2.session.saved)
        assertTrue(w2.session.addressTypeConfirmed)
        assertEquals(1, imp.wallets.listed.size)
        assertEquals(emptyList(), imp.singleSigs.all, "importing a phone key creates 0 wallets")
    }

    @Test
    fun creatingSingleSigWalletsAllowsMultipleAddressTypesFromOneKeyWithDistinctGuardsAndRefusesDuplicates(): Unit = runBlocking {
        val rig = phoneRig()
        rig.book.sync()
        val w = assertNotNull(rig.wallets.beginAdd())
        w.session.restoreFromWords(PUBLIC_WORDS_12)

        // Native FFI hotAccountXpub feeds SingleSigWallets.add just like NavGraph.createPhoneSingleSig does.
        val nativeKey = hotAccountXpub(w.session.words, w.session.passphrase, KeyNetwork.TEST, AddressType.NATIVE_SEGWIT)
        val taprootKey = hotAccountXpub(w.session.words, w.session.passphrase, KeyNetwork.TEST, AddressType.TAPROOT)

        val segwit = assertIs<SingleSigAdd.Added>(rig.singleSigs.add(AddressType.NATIVE_SEGWIT, nativeKey)).wallet
        assertEquals("sig_1", segwit.id)
        assertEquals("กระเป๋าใช้จ่าย", segwit.name)
        assertEquals(PUBLIC_ACCOUNTS.getValue(AddressType.NATIVE_SEGWIT).receive0, segwit.address)

        val taproot = assertIs<SingleSigAdd.Added>(rig.singleSigs.add(AddressType.TAPROOT, taprootKey)).wallet
        assertEquals("sig_2", taproot.id)
        assertEquals("กระเป๋า 2", taproot.name)
        assertEquals(PUBLIC_ACCOUNTS.getValue(AddressType.TAPROOT).receive0, taproot.address)
        assertNotEquals(segwit.guardKey, taproot.guardKey, "two address types from one phone key have distinct guard keys")

        // Duplicate against an existing phone single-sig wallet (case-insensitive fingerprint).
        val upperDup = nativeKey.copy(masterFingerprint = nativeKey.masterFingerprint.uppercase())
        assertEquals(
            SingleSigAdd.Duplicate("กระเป๋าใช้จ่าย"),
            rig.singleSigs.add(AddressType.NATIVE_SEGWIT, upperDup),
        )

        // Duplicate against an existing hardware wallet of the same fingerprint & address type.
        val legacyKey = accountKey(AddressType.LEGACY)
        val hwLegacy = assertIs<HardwareAdd.Added>(rig.hardware.add(WalletKind.JADE, AddressType.LEGACY, legacyKey)).wallet
        assertEquals(
            SingleSigAdd.Duplicate(hwLegacy.name),
            rig.singleSigs.add(AddressType.LEGACY, legacyKey.copy(masterFingerprint = PUBLIC_FINGERPRINT.uppercase())),
        )

        // HardwareWallets.add also refuses a duplicate against an existing phone SingleSigRecord.
        assertEquals(
            HardwareAdd.Duplicate("กระเป๋า 2"),
            rig.hardware.add(WalletKind.JADE, AddressType.TAPROOT, taprootKey),
        )

        // Wrong derivation path is refused as Unreadable.
        assertIs<SingleSigAdd.Unreadable>(
            rig.singleSigs.add(AddressType.NESTED_SEGWIT, nativeKey),
            "BIP84 key cannot be added under BIP49",
        )
        assertEquals(listOf("sig_1", "sig_2"), rig.singleSigs.all.map { it.id })
    }

    @Test
    fun singleSigAddReturnsNotSavedOnUnjudgedBookAndChecksHardwareDuplicatesInsideEditSaved(): Unit = runBlocking {
        // 1. Unreadable book returns NotSaved even if stale memory holds a duplicate hardware wallet or a valid non-duplicate key.
        val unreadStorage = FakeVaultsStorage().apply { unreadable = true }
        val unreadBook = SavedVaults(unreadStorage, KeyNetwork.TEST, owners = { VaultOwners(listOf(PUBLIC_FINGERPRINT), everyPlaceOpened = true) })
        unreadBook.edit { it.copy(hardware = listOf(PUBLIC_JADE_WALLET)) }
        val unreadSingleSigs = SingleSigWallets(unreadBook, phoneKeys = { emptyList() })
        assertEquals(
            SingleSigAdd.NotSaved,
            unreadSingleSigs.add(AddressType.NATIVE_SEGWIT, accountKey(AddressType.NATIVE_SEGWIT)),
            "unreadable book returns NotSaved instead of stale in-memory Duplicate",
        )
        assertEquals(
            SingleSigAdd.NotSaved,
            unreadSingleSigs.add(AddressType.TAPROOT, accountKey(AddressType.TAPROOT)),
            "unreadable book returns NotSaved for a valid key",
        )
        assertEquals(emptyList(), unreadBook.current.singleSigs)

        // 2. Damaged and Newer books also return NotSaved even when stale memory holds a duplicate.
        for ((label, badText) in listOf("damaged" to "not a book", "newer" to "MV99\n")) {
            val badBook = SavedVaults(FakeVaultsStorage(badText), KeyNetwork.TEST, owners = { VaultOwners(listOf(PUBLIC_FINGERPRINT), everyPlaceOpened = true) }).apply {
                sync()
                edit { it.copy(hardware = listOf(PUBLIC_JADE_WALLET)) }
            }
            val badSingleSigs = SingleSigWallets(badBook, phoneKeys = { emptyList() })
            assertEquals(SingleSigAdd.NotSaved, badSingleSigs.add(AddressType.NATIVE_SEGWIT, accountKey(AddressType.NATIVE_SEGWIT)), "$label: stale duplicate")
            assertEquals(SingleSigAdd.NotSaved, badSingleSigs.add(AddressType.TAPROOT, accountKey(AddressType.TAPROOT)), "$label: valid key")
            assertEquals(emptyList(), badBook.current.singleSigs, label)
        }

        // 3. Save failure returns NotSaved without mutating book.
        val failStorage = FakeVaultsStorage()
        val failBook = SavedVaults(failStorage, KeyNetwork.TEST, owners = { VaultOwners(listOf(PUBLIC_FINGERPRINT), everyPlaceOpened = true) }).apply { sync() }
        failStorage.failWrite = true
        assertEquals(
            SingleSigAdd.NotSaved,
            SingleSigWallets(failBook, phoneKeys = { emptyList() }).add(AddressType.TAPROOT, accountKey(AddressType.TAPROOT)),
        )
        assertEquals(emptyList(), failBook.current.singleSigs)

        // 4. Duplicate against book.current.hardware is caught atomically inside book.editSaved even before sync() populates memory.
        val sharedStorage = FakeVaultsStorage()
        val writerBook = SavedVaults(sharedStorage, KeyNetwork.TEST, owners = { VaultOwners(listOf(PUBLIC_FINGERPRINT), everyPlaceOpened = true) }).apply { sync() }
        val hw = assertIs<HardwareAdd.Added>(HardwareWallets(writerBook).add(WalletKind.JADE, AddressType.NATIVE_SEGWIT, accountKey(AddressType.NATIVE_SEGWIT))).wallet

        val unsyncedBook = SavedVaults(sharedStorage, KeyNetwork.TEST, owners = { VaultOwners(listOf(PUBLIC_FINGERPRINT), everyPlaceOpened = true) })
        assertEquals(emptyList(), unsyncedBook.current.hardware, "memory has not synced yet")
        val unsyncedSingleSigs = SingleSigWallets(unsyncedBook, phoneKeys = { emptyList() })
        assertEquals(
            SingleSigAdd.Duplicate(hw.name),
            unsyncedSingleSigs.add(AddressType.NATIVE_SEGWIT, accountKey(AddressType.NATIVE_SEGWIT, PUBLIC_FINGERPRINT.uppercase())),
            "editSaved reads storage and catches hardware duplicate case-insensitively",
        )
        assertEquals(emptyList(), unsyncedBook.current.singleSigs)
        assertIs<SingleSigAdd.Added>(
            unsyncedSingleSigs.add(AddressType.TAPROOT, accountKey(AddressType.TAPROOT)),
            "another address type of the same fingerprint is allowed",
        )
    }

    @Test
    fun deletingTheLastSingleSigWalletDeletesOnlyTheWalletAndKeepsThePhoneKeyIntact(): Unit = runBlocking {
        val rig = phoneRig()
        rig.book.sync()
        val phone = assertNotNull(rig.wallets.beginAdd())
        phone.session.restoreFromWords(PUBLIC_WORDS_12)
        val key = accountKey(AddressType.NATIVE_SEGWIT)
        val created = assertIs<SingleSigAdd.Added>(rig.singleSigs.add(AddressType.NATIVE_SEGWIT, key)).wallet

        assertEquals(SingleSigRemoval.Refused, rig.singleSigs.remove(created.id) { false })
        assertEquals(listOf(created), rig.singleSigs.all, "refused owner check keeps the wallet")

        assertEquals(SingleSigRemoval.Removed, rig.singleSigs.remove(created.id) { true })
        assertEquals(emptyList(), rig.singleSigs.all, "even the last single-sig wallet can be removed")
        assertEquals(listOf(phone), rig.wallets.listed, "phone key remains in Wallets.listed")
        assertEquals(0, rig.shelf.places.getValue(Place.FIRST).erases, "phone key was not erased from SecureShelf")
        assertEquals(listOf(PUBLIC_FINGERPRINT), rig.keyring.keys.map { it.fingerprint }, "phone key stays in Keyring")

        // The surviving phone key can immediately create a new single-sig wallet with a non-reused id.
        val recreated = assertIs<SingleSigAdd.Added>(rig.singleSigs.add(AddressType.NATIVE_SEGWIT, key)).wallet
        assertEquals("sig_2", recreated.id, "removed sig_1 id is never reused")
        assertEquals("กระเป๋าใช้จ่าย", recreated.name)

        // And the surviving phone key can still sign for a multisig vault.
        val vault = CreatedVault(
            "vault_1", "Wallet 1", 1, 2, CustodyPolicy.PersonalCustody, "addr-1",
            "BSMS 1.0\nwsh(sortedmulti(1,[$PUBLIC_FINGERPRINT/48'/1'/0'/2']$bip48Xpub,[$jadeFp/48'/1'/0'/2']tpub-jade))\n/0/*,/1/*",
            listOf(PUBLIC_FINGERPRINT, jadeFp),
        )
        val signers = keySigners(vault, rig.wallets.listed.map { it.session }, rig.keyring.keys)
        assertIs<KeySigner.Phone>(signers[0], "surviving phone key still signs multisig vault")
    }

    @Test
    fun deletingPhoneKeyMakesSingleSigWatchOnlyMarksVaultKeyMissingAndReimportingRestoresSigning(): Unit = runBlocking {
        var broadcasts = 0
        val rig = phoneRig(core = fakeCore(onPost = { broadcasts++ }))
        rig.book.sync()
        val phone = assertNotNull(rig.wallets.beginAdd())
        phone.session.restoreFromWords(PUBLIC_WORDS_12)

        val wallet = assertIs<SingleSigAdd.Added>(rig.singleSigs.add(AddressType.NATIVE_SEGWIT, accountKey(AddressType.NATIVE_SEGWIT))).wallet
        val vault = CreatedVault(
            "vault_1", "Wallet 1", 2, 2, CustodyPolicy.PersonalCustody, "addr-2",
            "BSMS 1.0\nwsh(sortedmulti(2,[$PUBLIC_FINGERPRINT/48'/1'/0'/2']$bip48Xpub,[$jadeFp/48'/1'/0'/2']tpub-jade))\n/0/*,/1/*",
            listOf(PUBLIC_FINGERPRINT, jadeFp),
        )
        rig.book.edit { it.copy(keys = listOf(jadeKey), vaults = listOf(vault), appLockEnabled = true) }

        val chain = rig.singleSigs.chain(wallet)
        assertIs<PhoneKeyLink.Present>(rig.singleSigs.keyLink(wallet))
        assertTrue(chain.keyPresent)

        // Refresh while key is present, prepare a send (held in memory) before deleting the key.
        chain.refresh()
        assertEquals(WalletMode.Live, chain.mode)
        assertTrue(chain.balanceKnown)
        assertTrue(chain.prepare(10_000L, 5L, "tb1qdest"))
        assertNotNull(chain.heldSend)

        // Delete the LAST phone key even though both single-sig and multisig wallets reference it.
        assertEquals(KeyRemoval.Removed, rig.wallets.removeKey(phone, rig.book, ownerCheck = { true }, appLockEnabled = true))
        assertEquals(emptyList(), rig.wallets.listed)
        assertTrue(rig.wallets.all.isNotEmpty())
        assertEquals(listOf(wallet), rig.singleSigs.all, "single-sig wallet survives phone key deletion")
        assertEquals(listOf(vault), rig.book.current.vaults, "multisig vault survives phone key deletion")

        // Dynamically transitions to PhoneKeyLink.Missing (watch-only).
        assertSame(PhoneKeyLink.Missing, rig.singleSigs.keyLink(wallet))
        assertFalse(chain.keyPresent)
        assertNull(chain.keySession)

        // Watch-only refresh, receiveAddress, and tx detail still work via DescribedCore on wallet.descriptor.
        chain.refresh()
        assertEquals(WalletMode.Live, chain.mode)
        assertEquals(80_000L, chain.balanceSats)
        assertEquals(75_000L, chain.spendableSats)
        assertEquals("tb1qfreshreceive", chain.receiveAddress)
        assertEquals(1, chain.history.size)
        assertIs<TxDetailLoad.Loaded>(chain.detail("a".repeat(64)))

        // post() refuses even a previously prepared heldSend, drops it, and never broadcasts!
        assertFalse(chain.post(), "post must refuse once phone key is deleted")
        assertEquals(MISSING_KEY_SEND_LINE, chain.lastError)
        assertNull(chain.heldSend, "heldSend dropped when key is missing")
        assertEquals(0, broadcasts)

        // quote() and prepare() refuse cleanly with MISSING_KEY_SEND_LINE and never invoke hotQuote/hotPrepare.
        val beforeCounts = rig.counts()
        val quoted = chain.quote(SendRequest("tb1qdest", 10_000L, 5L, sendAll = false))
        assertEquals(QuoteLoad.Failed(MISSING_KEY_SEND_LINE), quoted)
        assertFalse(chain.prepare(10_000L, 5L, "tb1qdest"))
        assertEquals(MISSING_KEY_SEND_LINE, chain.lastError)
        assertEquals(beforeCounts, rig.counts(), "watch-only quote/prepare never reach signing functions")

        // Multisig vault marks the deleted phone key Elsewhere(KEY_NOT_HERE) while keeping Jade signable.
        val missingSigners = keySigners(vault, rig.wallets.listed.map { it.session }, rig.keyring.keys)
        val phoneElsewhere = assertIs<KeySigner.Elsewhere>(missingSigners[0])
        assertEquals(KEY_NOT_HERE, phoneElsewhere.reason)
        assertIs<KeySigner.Device>(missingSigners[1])

        // Re-importing the SAME 24 words automatically restores PhoneKeyLink.Present and signing!
        val reimported = assertNotNull(rig.wallets.beginAdd(appLockEnabled = true))
        reimported.session.restoreFromWords(PUBLIC_WORDS_12)
        assertIs<PhoneKeyLink.Present>(rig.singleSigs.keyLink(wallet))
        assertTrue(chain.keyPresent)
        assertIs<QuoteLoad.Quoted>(chain.quote(SendRequest("tb1qdest", 10_000L, 5L, sendAll = false)))
        assertTrue(chain.prepare(10_000L, 5L, "tb1qdest"))
        assertTrue(chain.post())
        assertEquals(1, broadcasts)

        // And multisig keySigners dynamically restores KeySigner.Phone!
        val restoredSigners = keySigners(vault, rig.wallets.listed.map { it.session }, rig.keyring.keys)
        assertIs<KeySigner.Phone>(restoredSigners[0])
    }

    @Test
    fun deletingExternalOrHardwareKeyUsedByVaultOrHardwareWalletKeepsWalletsAndPreservesSafe7Pairing(): Unit = runBlocking {
        val rig = phoneRig()
        rig.book.sync()
        val safe7Key = SavedKey("key_1_$PUBLIC_FINGERPRINT", "Safe 7", PUBLIC_FINGERPRINT, "tpub-s7", TESTNET_MULTISIG_ACCOUNT, KeySourceLabel.TrezorSafe7, verified = true)
        val vault = CreatedVault(
            "vault_1", "Wallet 1", 1, 1, CustodyPolicy.PersonalCustody, "addr-1",
            "BSMS 1.0\nwsh(sortedmulti(1,[$PUBLIC_FINGERPRINT/48'/1'/0'/2']tpub-s7))\n/0/*,/1/*",
            listOf(PUBLIC_FINGERPRINT),
        )
        rig.pairings.write(PUBLIC_FINGERPRINT, byteArrayOf(7, 8, 9))
        rig.book.edit { it.copy(keys = listOf(safe7Key), vaults = listOf(vault), hardware = listOf(PUBLIC_JADE_WALLET)) }

        assertEquals(KeyRemoval.Removed, rig.keyring.tryDelete(safe7Key.id) { true }, "deleting hardware key succeeds even when vault and hardware wallet reference its fingerprint")
        assertEquals(emptyList(), rig.keyring.keys)
        assertEquals(listOf(vault), rig.book.current.vaults, "multisig vault remains intact")
        assertEquals(listOf(PUBLIC_JADE_WALLET), rig.hardware.all, "hardware wallet remains intact")
        assertNotNull(rig.pairings.of(PUBLIC_FINGERPRINT), "Safe 7 pairing preserved while HardwareWallet still uses that fingerprint")

        val signers = keySigners(vault, rig.wallets.listed.map { it.session }, rig.keyring.keys)
        assertEquals(KEY_NOT_HERE, assertIs<KeySigner.Elsewhere>(signers.single()).reason)
    }

    @Test
    fun replacementSigningRefusesWhenPhoneKeyIsDeletedAfterUnknownBroadcast(): Unit = runBlocking {
        val rig = phoneRig(
            core = fakeCore(postOutcome = { throw MobileSignerException.BroadcastUnknown("timeout") }),
        )
        rig.book.sync()
        val phone = assertNotNull(rig.wallets.beginAdd())
        phone.session.restoreFromWords(PUBLIC_WORDS_12)
        val wallet = assertIs<SingleSigAdd.Added>(rig.singleSigs.add(AddressType.NATIVE_SEGWIT, accountKey(AddressType.NATIVE_SEGWIT))).wallet
        val chain = rig.singleSigs.chain(wallet)
        chain.refresh()
        assertTrue(chain.prepare(10_000L, 5L, "tb1qdest"))
        assertFalse(chain.post(), "unknown outcome keeps guard")
        assertNotNull(chain.unconfirmedSend)

        assertEquals(KeyRemoval.Removed, rig.wallets.removeKey(phone, rig.book, ownerCheck = { true }))
        assertFalse(chain.prepareFeeBump(10L), "fee bump refuses without phone key")
        assertEquals(MISSING_KEY_SEND_LINE, chain.lastError)
        assertFalse(chain.prepareCancel(10L), "cancel refuses without phone key")
        assertEquals(MISSING_KEY_SEND_LINE, chain.lastError)
    }

    @Test
    fun endToEndColdRestartAfterDeletingLastPhoneKeyLoadsWatchOnlySingleSigAndVaultIntact(): Unit = runBlocking {
        val storage = FakeVaultsStorage()
        val shelf = FakeShelf()
        val first = phoneRig(storage = storage, shelf = shelf)
        first.book.sync()
        val phone = assertNotNull(first.wallets.beginAdd())
        phone.session.restoreFromWords(PUBLIC_WORDS_12)
        val sig = assertIs<SingleSigAdd.Added>(first.singleSigs.add(AddressType.NATIVE_SEGWIT, accountKey(AddressType.NATIVE_SEGWIT))).wallet
        val vault = CreatedVault("vault_1", "Wallet 1", 1, 1, CustodyPolicy.PersonalCustody, "addr-1-tpub-jade", "x\nwsh(sortedmulti(1,tpub-jade))", listOf(jadeFp))
        first.book.edit { it.copy(keys = listOf(jadeKey), vaults = listOf(vault), appLockEnabled = true) }

        assertEquals(KeyRemoval.Removed, first.wallets.removeKey(phone, first.book, ownerCheck = { true }, appLockEnabled = true))
        assertEquals(Marker.Kept, shelf.marker)

        // Cold restart with 0 phone keys and surviving VaultBook.
        var ownerChecks = 0
        val second = phoneRig(storage = storage, shelf = shelf, bookOwnerCheck = { ownerChecks++; null })
        val gate = WalletGateState(second.wallets)
        assertEquals(Boot.Locked, gate.boot)
        assertEquals(0, storage.deletes)

        gate.unlock("test")
        val open = assertIs<Boot.Open>(gate.boot)
        assertEquals(MovieRoute.VaultList, open.route)
        assertEquals(1, ownerChecks)

        second.book.sync()
        assertEquals(VaultsHealth.Ok, second.book.health)
        assertEquals(listOf(sig), second.singleSigs.all)
        assertEquals(listOf(vault), second.book.current.vaults)
        assertTrue(second.book.current.appLockEnabled)
        assertSame(PhoneKeyLink.Missing, second.singleSigs.keyLink(sig))
        second.singleSigs.chain(sig).refresh()
        assertEquals(80_000L, second.singleSigs.chain(sig).balanceSats)
    }
}

private class DecoupledRig(
    val storage: FakeVaultsStorage,
    val shelf: FakeShelf,
    val pairings: FakePairings,
    val guards: FakePlainFile,
    val wallets: Wallets,
    val book: SavedVaults,
    val keyring: KeyringStore,
    val hardware: HardwareWallets,
    val singleSigs: SingleSigWallets,
    val counts: () -> Triple<Int, Int, Int>,
)

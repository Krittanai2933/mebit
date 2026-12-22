package com.mebit.app.data

import com.mebit.app.Place
import com.mebit.app.SecureShelf
import com.mebit.app.feature.send.WalletChoice
import com.mebit.app.feature.send.walletChoices
import com.mebit.app.navigation.Boot
import com.mebit.app.navigation.WalletGateState
import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.HotScan
import com.mebit.ffi.signer.HotSendResult
import com.mebit.ffi.signer.HotWalletSnapshot
import com.mebit.ffi.signer.HwAccountKey
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.PreparedSend
import com.mebit.ffi.signer.SoftwareAccountKey
import com.mebit.ffi.signer.SpendOutput
import com.mebit.ffi.signer.SpendReview
import com.mebit.ffi.signer.WalletKind
import com.mebit.ffi.signer.WalletShape
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** [Wallets.notKept] of a phone that holds every key of its own, for a wizard test with no phone in it. */
internal val EVERY_KEY_KEPT: (List<SavedKey>) -> OpenWallet? = { null }

/** Twelve test words for phone key [n]. Never a real wallet, and no test prints them. */
internal fun wordsOfKey(n: Int): List<String> = List(11) { "abandon" } + "word$n"

/** The fingerprint the fake derivation gives [words], another one for each passphrase. */
internal fun fingerprintOfKey(words: List<String>, passphrase: String = ""): String =
    (words.joinToString(" ") + "/" + passphrase).hashCode().toUInt().toString(16).padStart(8, '0')

private fun fakeKey(words: List<String>, passphrase: String) =
    fingerprintOfKey(words, passphrase).let { SoftwareAccountKey(words, it, "tpub-$it", TESTNET_MULTISIG_ACCOUNT) }

/** Address 0 of a descriptor: another address for every other descriptor, so a rename that touched one shows. */
private fun fakeDescribe(descriptor: String, network: KeyNetwork) = WalletShape(1u, emptyList(), "addr0-${network.name}-" + descriptor.hashCode().toUInt(), 141uL)

private fun fakeReview(psbt: String) = SpendReview(psbt, "d".repeat(64), listOf(SpendOutput("tb1qdest", 10_000uL)), 39_500uL, 500uL, emptyList(), 1u)

/**
 * A phone whose secret store, saved book, guard files and pairings outlive the process. [open] starts the app on them, past the owner
 * check when it asks for one, wired as WalletGate and NavGraph wire it. The derivation and the core are fakes, so any made-up key works.
 */
internal class NamedPhone(over: (FakeShelf) -> SecureShelf = { it }) {
    val shelf = FakeShelf()

    /** The store the app sees: [shelf], or a phone's own rules over it. */
    val store: SecureShelf = over(shelf)
    val book = FakeVaultsStorage()
    val guards = FakePlainFile()
    val vaultGuards = FakePlainFile()
    val pairings = FakePairings()

    /** Every write and erase a key's secret store and the Safe 7 pairings have seen. */
    fun keyStoreActivity(): List<Any> =
        Place.all.map { shelf.places.getValue(it) }.map { Triple(it.writes.size, it.erases, it.markerWrites.size) } + pairings.given.size + pairings.kept.keys.toList()

    suspend fun open(): NamedApp {
        val app = NamedApp(this)
        val gate = WalletGateState(app.wallets)
        if (gate.boot == Boot.Locked) gate.unlock("test")
        assertTrue(gate.boot == Boot.Onboarding || gate.boot is Boot.Open, "the app opens")
        app.book.sync()
        return app
    }
}

/** One run of the app on [phone]. */
internal class NamedApp(private val phone: NamedPhone) {
    /** The words the next Create makes. */
    var nextWords = wordsOfKey(90)

    private val core = DescribedCore(
        snapshot = { _, n -> HotWalletSnapshot("tb1qnext", 80_000uL, 75_000uL, n, HotScan.COMPLETE) },
        history = { _, _ -> emptyList() },
        draft = { _, _, _, _, _ -> fakeReview("unsigned") },
        finish = { _, _, _, _ -> PreparedSend(SIGNED_TXID, SIGNED_HEX, 500uL, 10_000uL) },
        postHex = { _, _, _ -> HotSendResult(SIGNED_TXID) },
        lastReceive = { _, _ -> "tb1qoffline" },
    )

    val wallets: Wallets = Wallets(
        phone.store,
        payments = PendingPayments(phone.guards),
        vaultPayments = PendingPayments(phone.vaultGuards),
        forgetBook = { phone.book.delete() },
        forgetScans = {},
        newKey = { p, _, _ -> fakeKey(nextWords, p) },
        restoreKey = { w, p, _, _ -> fakeKey(w, p) },
        bookGuardKeys = { book.guardKeys() },
        bookHardware = { book.current.hardware },
        bookKeyName = { book.current.phoneKeyNames[it] },
        bookAnswersAppLock = { book.answersAppLock() },
        probeBook = phone.book::probe,
    )
    val book: SavedVaults = SavedVaults(phone.book, KeyNetwork.TEST, owners = { wallets.vaultOwners() }, deriveAddress = ::fakeMultisigAddress, describe = ::fakeDescribe)
    val keyring = KeyringStore(book = book, ownKeys = { wallets.ownKeys() }, keyNames = { names.keyNames }, pairings = phone.pairings, openLink = { device })
    val singleSigs = SingleSigWallets(
        book,
        phoneKeys = { wallets.listed },
        notKept = wallets::notKept,
        unopened = { wallets.unopened },
        payments = wallets.payments,
        guardKeys = wallets::guardKeys,
        describe = ::fakeDescribe,
        core = core,
        nowSeconds = { 1_000L },
        prepareAtRate = { _, _, _, _, _, amount, rate -> PreparedSend(SIGNED_TXID, SIGNED_HEX, rate * 141uL, amount) },
    )
    val hardware = HardwareWallets(book, phone.pairings, wallets.payments, wallets::guardKeys, describe = ::fakeDescribe, core = core, nowSeconds = { 1_000L })
    val vaults = VaultDraft(book)
    val names = Names(book, wallets)

    private var device = FakeDeviceLink()

    private fun fakeMultisigAddress(xpubs: List<String>, m: UByte) = "addr-$m-" + xpubs.joinToString("+")

    /** Adds the 24 words of phone key [n] as Import does, to the end of its setup. */
    fun importKey(n: Int, passphrase: String = ""): NameTarget.PhoneKey {
        val w = assertNotNull(wallets.beginAdd(), "a free place")
        w.session.restoreFromWords(wordsOfKey(n), passphrase, accepted = true)
        return settled(w)
    }

    /** Makes a new phone key from [words] as Create does, still in its first setup. */
    fun createKey(words: List<String> = nextWords): OpenWallet {
        nextWords = words
        val w = assertNotNull(wallets.beginAdd(), "a free place")
        w.session.generateThisDevice()
        book.sync()
        names.settlePhoneKey(w.place)
        return w
    }

    private fun settled(w: OpenWallet): NameTarget.PhoneKey {
        book.sync()
        names.settlePhoneKey(w.place)
        names.settlePhoneKey(w.place, isNew = false)
        w.session.endFirstSetup()
        return NameTarget.PhoneKey(w.place)
    }

    /** Pairs the [kind] device holding [fingerprint] and confirms its key under [label], or under its automatic name. */
    suspend fun addDeviceKey(kind: WalletKind, fingerprint: String, label: String? = null): NameTarget.SavedKey {
        assertTrue(confirmDeviceKey(kind, fingerprint, label), "the key was confirmed")
        return NameTarget.SavedKey(book.current.keys.last().id)
    }

    suspend fun confirmDeviceKey(kind: WalletKind, fingerprint: String, label: String?): Boolean {
        device = FakeDeviceLink(fingerprint = fingerprint)
        keyring.enrollHardware(if (kind == WalletKind.JADE) JADE_FOUND else SAFE7)
        return keyring.confirmFingerprint(fingerprint, label)
    }

    suspend fun addSingleSig(fingerprint: String, type: AddressType = AddressType.NATIVE_SEGWIT): SingleSigRecord =
        assertIs<SingleSigAdd.Added>(singleSigs.add(type, accountKey(fingerprint, type))).wallet

    suspend fun addHardware(kind: WalletKind, fingerprint: String, type: AddressType = AddressType.NATIVE_SEGWIT): HardwareWallet =
        assertIs<HardwareAdd.Added>(hardware.add(kind, type, accountKey(fingerprint, type))).wallet

    fun accountKey(fingerprint: String, type: AddressType) = HwAccountKey("tpub-$fingerprint-${type.name}", fingerprint, oneKeyPath(type, KeyNetwork.TEST))

    /** The create wizard over [book], as NavGraph makes one for each run of it. */
    fun wizard() = CreateWalletDraft(wallets::notKept, book, ::fakeMultisigAddress, ::fakeDescribe)

    /** The 2-of-3 of [keys] on Review, picked in [draft]. */
    fun planOf(keys: List<SavedKey>, draft: CreateWalletDraft): ReadyPlan {
        keys.forEach { draft.toggle(it.id, keys) }
        return assertNotNull(draft.ready(keys), "three confirmed keys")
    }

    /** A 2-of-3 of [keys], made by the create wizard. */
    fun addVault(keys: List<SavedKey> = keyring.keys.filter { it.verified }.take(3)): CreatedVault {
        val draft = wizard()
        return assertIs<VaultCreate.Made>(draft.create(planOf(keys, draft))).vault.also { vaults.noteCreated(it) }
    }

    fun fingerprintAt(key: NameTarget.PhoneKey): String = wallets.at(key.place).session.fingerprint

    /** The names of the lists of wallets, the Wallet list's and the รับ/ส่ง chooser's, in their order. */
    fun walletNames(): List<String> = walletChoices(singleSigs.all, hardware.all, vaults.created).map {
        when (it) {
            is WalletChoice.SingleSig -> it.wallet.name
            is WalletChoice.Hardware -> it.wallet.name
            is WalletChoice.Vault -> it.vault.name
        }
    }

    /** The names on the Keyring, in its order. */
    fun keyNames(): List<String> = keyring.keys.map { it.label }
}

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
import com.mebit.ffi.signer.HotTx
import com.mebit.ffi.signer.HotTxDetail
import com.mebit.ffi.signer.HotWalletSnapshot
import com.mebit.ffi.signer.HwAccountKey
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.PreparedSend
import com.mebit.ffi.signer.SoftwareAccountKey
import com.mebit.ffi.signer.SpendOutput
import com.mebit.ffi.signer.SpendReview
import com.mebit.ffi.signer.TxSeen
import com.mebit.ffi.signer.WalletKey
import com.mebit.ffi.signer.WalletKind
import com.mebit.ffi.signer.WalletShape
import kotlin.coroutines.EmptyCoroutineContext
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
    fingerprintOfKey(words, passphrase).let { SoftwareAccountKey(words, it, "tpub-$it", multisigAccount(KeyNetwork.TEST)) }

/** Address 0 of a descriptor: another address for every other descriptor, so a rename that touched one shows. */
private fun fakeDescribe(descriptor: String, network: KeyNetwork) = WalletShape(1u, emptyList(), "addr0-${network.name}-" + descriptor.hashCode().toUInt(), 141uL)

private fun fakeReview(psbt: String, txid: String = "d".repeat(64), signed: List<String> = emptyList()) =
    SpendReview(psbt, txid, listOf(SpendOutput("tb1qdest", 10_000uL)), 39_500uL, 500uL, signed, 1u)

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

    /** The payment the next signature makes, whichever wallet signs it. */
    var next = SIGNED_TXID to SIGNED_HEX

    /** What the chain lists for every one-key wallet. */
    var history: List<HotTx> = emptyList()

    /** What the chain lists for the one-key wallet of [descriptor], for a test that gives each wallet its own list. */
    var historyOf: (descriptor: String) -> List<HotTx> = { history }

    /** What the explorer answers for one txid, whichever wallet's screen asks. Null for one it does not know. */
    var lookUp: (network: KeyNetwork, txid: String) -> HotTx? = { _, _ -> null }

    /** Whether the snapshot of every one-key wallet fails, as with no connection. */
    var offline = false

    /** What the node answers a post. */
    var post: (txid: String) -> HotSendResult = { HotSendResult(it) }

    /** What the nodes say of a txid when they are asked about it. */
    var node: (network: KeyNetwork, txid: String) -> TxSeen = KNOWS_NOTHING

    /** Every txid that reached the node, in order. */
    val posts = mutableListOf<String>()

    private fun signed(fee: ULong = 500uL) = PreparedSend(next.first, next.second, fee, 10_000uL)

    private val core = DescribedCore(
        snapshot = { _, n ->
            check(!offline) { "no connection" }
            HotWalletSnapshot("tb1qnext", 80_000uL, 75_000uL, n, HotScan.COMPLETE)
        },
        history = { d, _ -> historyOf(d) },
        detail = { _, n, txid -> lookUp(n, txid)?.let { HotTxDetail(it, null, emptyList(), emptyList(), 500uL, 222uL, 141uL, true) } },
        draft = { _, _, _, _, _ -> fakeReview("unsigned") },
        finish = { _, _, _, _ -> signed() },
        postHex = { _, _, txid ->
            posts += txid
            post(txid)
        },
        lastReceive = { _, _ -> "tb1qoffline" },
        feeTiers = { error("no network") },
        balance = { _, _ -> error("no network") },
        findTx = { n, txid -> node(n, txid) },
    )

    val wallets: Wallets = Wallets(
        phone.store,
        payments = PendingPayments(phone.guards),
        vaultPayments = PendingPayments(phone.vaultGuards),
        forgetBook = { phone.book.delete() },
        forgetScans = {},
        newKey = { p, _, _ -> fakeKey(nextWords, p) },
        restoreKey = { w, p, _, _ -> fakeKey(w, p) },
        bookHardware = { book.current.hardware },
        bookKeyName = { book.current.phoneKeyNames[it] },
        bookAnswersAppLock = { book.answersAppLock() },
        probeBook = phone.book::probe,
        vaultCore = core,
    )
    val book: SavedVaults = SavedVaults(phone.book, KeyNetwork.TEST, owners = { wallets.vaultOwners() }, deriveAddress = ::fakeMultisigAddress, describe = ::fakeDescribe)
    val keyring = KeyringStore(book = book, ownKeys = { wallets.ownKeys() }, keyNames = { names.keyNames }, pairings = phone.pairings, openLink = { device })
    val singleSigs = SingleSigWallets(
        book,
        phoneKeys = { wallets.listed },
        notKept = wallets::notKept,
        unopened = { wallets.unopened },
        payments = wallets.payments,
        describe = ::fakeDescribe,
        core = core,
        nowSeconds = { 1_000L },
        prepareAtRate = { _, _, _, _, _, _, rate -> signed(rate * 141uL) },
        bumpAtRate = { _, _, _, _, _, rate -> signed(rate * 141uL) },
        cancelAtRate = { _, _, _, _, _, rate -> signed(rate * 141uL) },
    )
    val hardware = HardwareWallets(book, phone.pairings, wallets.payments, openLink = { device }, describe = ::fakeDescribe, core = core, nowSeconds = { 1_000L }, keyGuards = wallets.keyGuards)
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

    /** One 5.1 to 5.6 of [vault], as NavGraph makes one each time it opens. Rust reads the wallet the book holds, and each row signs as itself. */
    fun vaultSend(vault: CreatedVault): VaultSend = VaultSend(
        vault,
        wallets.vaultPayments,
        KeyNetwork.TEST,
        nowSeconds = { 1_000L },
        worker = EmptyCoroutineContext,
        core = DescribedCore(
            describe = { _, _ -> WalletShape(vault.m.toUByte(), vault.keyFingerprints.map { WalletKey(it.lowercase(), "m/48'/1'/0'/2'", "tpub") }, vault.address, 201uL) },
            snapshot = { _, n -> HotWalletSnapshot("tb1qnext", 80_000uL, 75_000uL, n, HotScan.COMPLETE) },
            feeTiers = { error("no network") },
            draft = { _, _, _, _, _ -> fakeReview("", next.first) },
            signWithWords = { _, _, psbt, txid, words, _ -> "$psbt ${words.single()}".trim().let { fakeReview(it, txid, it.split(" ")) } },
            finish = { _, _, _, _ -> signed() },
            postHex = { _, _, txid ->
                posts += txid
                post(txid)
            },
            findTx = { n, txid -> node(n, txid) },
        ),
    )

    /** Pays from [wallet] as Send, Review and the device do. True when the node took it. */
    suspend fun pay(wallet: HardwareWallet): Boolean {
        val chain = hardware.chain(wallet).apply { refresh() }
        return signOnDevice(wallet) && chain.post(formOf("tb1qdest", 10_000L)) != null
    }

    /** Send, Review and the device's signature of [wallet], up to the post. */
    suspend fun signOnDevice(wallet: HardwareWallet): Boolean {
        device = FakeDeviceLink(wallet.fingerprint, sign = { _, psbt, txid -> fakeReview("$psbt signed", txid, listOf(wallet.fingerprint)) })
        val chain = hardware.chain(wallet)
        return chain.draft("tb1qdest", 10_000L, 5L) && chain.sign(if (wallet.kind == WalletKind.JADE) JADE_FOUND else SAFE7, NO_CODES, NO_STEPS)
    }

    suspend fun pay(wallet: SingleSigRecord): Boolean {
        val chain = singleSigs.chain(wallet).apply { refresh() }
        return chain.prepare(10_000L, 5L, "tb1qdest") && chain.post(formOf("tb1qdest", 10_000L)) != null
    }

    suspend fun pay(vault: CreatedVault): Boolean {
        val send = vaultSend(vault)
        send.draft.destination = "tb1qdest"
        send.draft.setAmountInSats(10_000)
        return send.prepare() && (0 until vault.m).all { i -> send.sign(KeySigner.Phone(i, listOf(vault.keyFingerprints[i].lowercase()), "")) { true } } && send.broadcast()
    }

    /** The guard keys of the book's one-key wallets. */
    fun guardKeys(): List<String> = singleSigs.all.map { it.guardKey } + hardware.all.map { it.guardKey }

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

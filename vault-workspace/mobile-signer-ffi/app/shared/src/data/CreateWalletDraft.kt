package com.mebit.app.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.WalletImport
import com.mebit.ffi.signer.WalletShape
import com.mebit.ffi.signer.computeVaultAddressMultisig
import com.mebit.ffi.signer.walletDescribe

/** Penpot 3.1's two cards. */
enum class Signing { SingleSig, Multisig }

/**
 * Penpot 3.1's preset chips, the only thresholds the app builds. The third chip (Collaborative, "เร็วๆนี้") is drawn disabled and is no value here, so M above N,
 * M below 1 and an N the core refuses cannot be chosen.
 */
enum class Preset(val m: Int, val n: Int, val sub: String) {
    TwoOfThree(2, 3, "ใช้บ่อยที่สุด"),
    ThreeOfFive(3, 5, "กระจายมากขึ้น"),
    ;

    /** "2-of-3": the chip's title and the start of Review's Policy row. */
    val label: String get() = "$m-of-$n"
}

/**
 * A plan that is ready to create: exactly the preset's n confirmed keys, in keyring order, so the same keys always give the same file.
 * Only [of] makes one, so a plan that exists has passed that check.
 */
class ReadyPlan private constructor(val preset: Preset, val keys: List<SavedKey>) {
    /** Built once, so Review's descriptor box and the BSMS file carry the same line. */
    val descriptor: String = walletDescriptor(preset.m, keys)

    fun bsms(address: String): String = walletBsms(descriptor, keys, address)

    /** The saved wallet with this plan's M, N and keys. wsh(sortedmulti) sorts the keys, so the tap order and the keyring order never matter. */
    fun duplicateOf(wallets: List<CreatedVault>): CreatedVault? {
        val mine = keys.map { it.fingerprint.lowercase() }.sorted()
        return wallets.firstOrNull { it.m == preset.m && it.n == preset.n && it.keyFingerprints.map { f -> f.lowercase() }.sorted() == mine }
    }

    companion object {
        /** Null unless [keys] are exactly n confirmed keys of n phrases, because whoever holds a phrase signs for every key it gives. */
        fun of(preset: Preset, keys: List<SavedKey>): ReadyPlan? {
            val phrases = keys.map { it.fingerprint.lowercase() }.toSet()
            return if (keys.size == preset.n && keys.all { it.verified } && phrases.size == keys.size) ReadyPlan(preset, keys) else null
        }
    }
}

/** How [CreateWalletDraft.create] ended. */
sealed interface VaultCreate {
    data class Made(val vault: CreatedVault) : VaultCreate

    /** The phone holds [key] in memory only, so the saved wallet would outlive it. Nothing is written. */
    data class KeyNotSaved(val key: OpenWallet) : VaultCreate

    /** The core refused the keys, a duplicate key for one, or could not read the descriptor back. Nothing is written. */
    data object Refused : VaultCreate

    /** The book could not be saved ([SavedVaults.editSaved]), so the wallet is not in it. [walletNotSavedText] says why. */
    data object NotSaved : VaultCreate
}

/** How [CreateWalletDraft.import] ended. */
sealed interface ImportSaved {
    data class Added(val vault: CreatedVault) : ImportSaved
    data class Duplicate(val name: String) : ImportSaved

    /** As [VaultCreate.NotSaved]. */
    data object NotSaved : ImportSaved
}

/** A confirmed key that a pick rules out: [blocked] comes from the phrase of [picked], since both have one master fingerprint. */
data class SamePhrase(val picked: SavedKey, val blocked: SavedKey) {
    /** The line under [blocked]'s greyed row on Choose Keys. */
    val line: String get() = "${picked.label} กับ ${blocked.label} ใช้ชุดคำเดียวกัน เลือกได้ดอกเดียว"
}

/**
 * The create-wallet wizard's choices, Penpot 3.1 to 3.4. NavGraph holds one exactly while Policy is on the Back stack
 * ([com.mebit.app.navigation.inCreateFlow]), so nothing resets it and nothing can forget a field.
 *
 * Invariants: [picks] never holds more than [preset].n ids, and only [livePicks] says which of them still count. [create] saves at most one vault per draft.
 * [preset] and [picks] are kept while [signing] is single-sig, so a switch back loses nothing.
 */
class CreateWalletDraft(
    /** [Wallets.notKept]. No default, because a caller that left it out would make wallets that outlive their key. */
    private val notKept: (List<SavedKey>) -> OpenWallet?,
    private val book: SavedVaults = SavedVaults.memoryOnly(),
    // Injected so logic tests need no core.
    private val derive: (List<String>, UByte) -> String = { xpubs, m -> computeVaultAddressMultisig(xpubs, m) },
    private val describe: (String, KeyNetwork) -> WalletShape = { d, n -> walletDescribe(d, n) },
) {
    /** The network of the book this wallet is saved in, which its keys, descriptor and address are read on. */
    val network: KeyNetwork get() = book.network

    /** Penpot 3.1 opens with multisig selected. */
    var signing: Signing by mutableStateOf(Signing.Multisig)

    var preset: Preset by mutableStateOf(Preset.TwoOfThree)
        private set

    /** Penpot 3.2.1 to 3.2.3's one pick for a one-key wallet: the id of a key in [oneKeyChoices], or null to auto-select the first available. */
    var deviceKey: String? by mutableStateOf(null)

    /** Penpot 3.3.2's pick, the address type of a one-key wallet, Native SegWit until one is tapped. */
    var addressType: AddressType by mutableStateOf(AddressType.NATIVE_SEGWIT)

    /** The key [deviceKey] picks while [keys] still offer it ([oneKeyChoices]), else the first available choice, or null when none exist. */
    fun device(keys: List<SavedKey>): SavedKey? {
        val choices = oneKeyChoices(keys)
        return deviceKey?.let { id -> choices.find { it.id == id } } ?: choices.firstOrNull()
    }

    /**
     * The Jade or Safe 7 key [deviceKey] picks, while [keys] still offer it. Null for a phone key or with none picked. Unlike [device] it
     * falls back to no other key, so a hardware step never reads a device the user did not pick.
     */
    fun hardwareDevice(keys: List<SavedKey>): SavedKey? =
        oneKeyChoices(keys).find { it.id == deviceKey && it.source != KeySourceLabel.ThisDevice }

    private val picked = mutableStateListOf<String>()

    /** Picked key ids in tap order, a copy. Read in composition, so a toggle redraws the rows and the counter. */
    val picks: List<String> get() = picked.toList()

    /** The vault [create] saved, so a second call writes nothing. */
    private var made: CreatedVault? = null

    fun choose(next: Preset) {
        preset = next
        while (picked.size > next.n) picked.removeAt(picked.lastIndex)
    }

    /** The picks that are a confirmed key in [keys] now, in tap order. A key hidden or removed since its tick is not one. */
    fun livePicks(keys: List<SavedKey>): List<String> = picked.filter { id -> keys.any { it.verified && it.id == id } }

    /** Ticks or unticks [keyId], after dropping the picks that are no longer a confirmed key in [keys]. A tick past n, or of a key a pick [blocked], is ignored. */
    fun toggle(keyId: String, keys: List<SavedKey>) {
        picked.retainAll(livePicks(keys))
        if (keyId in picked) picked.remove(keyId) else if (picked.size < preset.n && keyId !in blocked(keys)) picked.add(keyId)
    }

    /** The confirmed keys in [keys] that a live pick rules out, by key id, each with the pick of its phrase: Choose Keys greys them out with [SamePhrase.line]. */
    fun blocked(keys: List<SavedKey>): Map<String, SamePhrase> {
        val live = livePicks(keys)
        val picks = keys.filter { it.verified && it.id in live }.distinctBy { it.id }
        return keys.filter { it.verified && it.id !in live }.mapNotNull { key ->
            picks.firstOrNull { it.fingerprint.equals(key.fingerprint, ignoreCase = true) }?.let { key.id to SamePhrase(it, key) }
        }.toMap()
    }

    /** The plan the live picks make against [keys], or null while they are short. A saved book may repeat an id, so ids are counted once. */
    fun ready(keys: List<SavedKey>): ReadyPlan? {
        val live = livePicks(keys)
        return ReadyPlan.of(preset, keys.filter { it.verified && it.id in live }.distinctBy { it.id })
    }

    /** The receive address at index 0 that [create] saves and 3.5 shows, derived by the same call, or null when the core refuses the keys. */
    fun firstAddress(ready: ReadyPlan): String? = runCatching { derive(ready.keys.map { it.xpub }, ready.preset.m.toUByte()) }.getOrNull()

    /** The name [create] gives the next wallet, so Review can show it before it exists. */
    fun nextWalletName(): String = book.current.run { vaultName(nextVaultNumber) }

    /**
     * Saves this draft's wallet once and returns it. A second call, such as a double tap on "สร้าง Wallet", returns the same vault and
     * writes nothing. Nothing is saved for a phone key the phone does not hold, nor when the core refuses the keys or wallet_describe
     * refuses the descriptor, so no wallet the app could not read back is ever made. Named "Wallet <n>" with id "vault_<n>", n one past the highest
     * number this book ever gave ([nextNumber]), so a removed wallet's id and name never come back, and a saved "Vault 1" is followed by "Wallet 2".
     * A name another wallet was given is skipped ([vaultName]).
     */
    fun create(ready: ReadyPlan): VaultCreate {
        made?.let { return VaultCreate.Made(it) }
        notKept(ready.keys)?.let { return VaultCreate.KeyNotSaved(it) }
        val address = try {
            describe(ready.descriptor, network)
            derive(ready.keys.map { it.xpub }, ready.preset.m.toUByte())
        } catch (e: Exception) {
            return VaultCreate.Refused
        }
        // Built here, not inside the edit, because an edit can run again later over a newer book.
        val vault = CreatedVault(
            id = "",
            name = "",
            m = ready.preset.m,
            n = ready.preset.n,
            policy = CustodyPolicy.PersonalCustody,
            address = address,
            bsms = ready.bsms(address),
            keyFingerprints = ready.keys.map { it.fingerprint },
            hasMockKey = ready.keys.any { it.isMock },
            keyIds = ready.keys.map { it.id },
        )
        made = add(vault) { vaultName(it) }
        return made?.let { VaultCreate.Made(it) } ?: VaultCreate.NotSaved
    }

    /**
     * The one way a wallet enters the book: id "vault_<n>", n one past the highest number the book ever gave, named by [name] from n.
     * The name is decided inside the edit, against the wallet names of the book it is saved into. Null, with nothing added, when the book
     * was not saved, because a wallet listed but not saved is gone at the next start.
     */
    private fun add(vault: CreatedVault, name: VaultBook.(Int) -> String): CreatedVault? {
        val saved = book.editSaved { b ->
            val number = b.nextVaultNumber
            b.copy(vaults = b.vaults + vault.copy(id = "vault_$number", name = b.name(number)), lastVaultNumber = number)
        }
        return if (saved) book.current.vaults.last() else null
    }

    private val VaultBook.nextVaultNumber: Int get() = nextNumber(lastVaultNumber, vaults.map { it.id }, "vault_")

    /** The name [import] of [fileName] saves now ([importedName]), so the import review shows it before it exists. */
    fun importName(fileName: String): String = book.current.run { importedName(fileName, nextVaultNumber) }

    /**
     * Saves a wallet read from a file, through the same [add] as [create]. A wallet of the same threshold and the same keys already in the
     * book, in any order because wsh(sortedmulti) sorts them, saves nothing. [keys] are the keyring: each key of the file takes the id of
     * the keyring key with its fingerprint and xpub, or "".
     */
    fun import(wallet: WalletImport, fileName: String, keys: List<SavedKey>): ImportSaved {
        val m = wallet.shape.needed.toInt()
        val xpubs = wallet.shape.keys.map { it.xpub }.sorted()
        book.current.vaults.firstOrNull { it.m == m && xpubsIn(it.bsms).sorted() == xpubs }?.let { return ImportSaved.Duplicate(it.name) }
        val matches = keyringMatches(wallet, keys)
        val vault = CreatedVault(
            id = "",
            name = "",
            m = m,
            n = wallet.shape.keys.size,
            policy = CustodyPolicy.PersonalCustody,
            address = wallet.shape.firstAddress,
            bsms = importedBsms(wallet),
            keyFingerprints = wallet.shape.keys.map { it.fingerprint },
            hasMockKey = matches.any { it?.isMock == true },
            keyIds = matches.map { it?.id.orEmpty() },
        )
        return add(vault) { importedName(fileName, it) }?.let { ImportSaved.Added(it) } ?: ImportSaved.NotSaved
    }
}

/**
 * Pure. The keys Choose Key offers for a single-sig wallet: every phone key (backed up or not) and every confirmed Jade or Safe 7 key,
 * no mock key of any source, in keyring order, distinct by id. Creating a wallet always picks an existing key from the Keyring and never
 * generates one implicitly.
 */
internal fun oneKeyChoices(keys: List<SavedKey>): List<SavedKey> =
    keys.filter {
        !it.isMock && (it.source == KeySourceLabel.ThisDevice ||
            (it.verified && (it.source == KeySourceLabel.Jade || it.source == KeySourceLabel.TrezorSafe7)))
    }.distinctBy { it.id }

/** Pure. `wsh(sortedmulti(m,[fp/path]xpub,...))`, a bare xpub for a key whose fingerprint or path is not valid. */
internal fun walletDescriptor(m: Int, keys: List<SavedKey>): String = "wsh(sortedmulti($m,${keys.joinToString(",") { descriptorKey(it) }}))"

/**
 * Pure. The BSMS 1.0 text: the header, [descriptor] on line 2 (the line [SavedVaults] reads at every start), one "fingerprint path"
 * line per key, the path restriction line, and the two "#" lines.
 */
internal fun walletBsms(descriptor: String, keys: List<SavedKey>, address: String): String {
    val pathLines = keys.joinToString("\n") { "${it.fingerprint} ${it.derivationPath}" }
    return listOf(
        "BSMS 1.0",
        descriptor,
        pathLines,
        "/0/*,/1/*",
        "# mebit personal_custody · receive[0]=$address",
        "# export=file · not QR",
    ).joinToString("\n")
}

/** Key origin when the fingerprint and path are known. Otherwise the bare xpub. */
private fun descriptorKey(key: SavedKey): String {
    val fingerprint = key.fingerprint.trim().lowercase()
    val path = key.derivationPath.trim().removePrefix("m/")
    val fingerprintOk = Regex("^[0-9a-f]{8}$").matches(fingerprint)
    val pathOk = Regex("^\\d+'?(/\\d+'?)+$").matches(path)
    return if (fingerprintOk && pathOk) "[$fingerprint/$path]${key.xpub}" else key.xpub
}

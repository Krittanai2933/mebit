package com.mebit.app.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mebit.ffi.signer.KeyNetwork

enum class CustodyPolicy {
    PersonalCustody,
}

/** How [VaultDraft.remove] ended. Only [Removed] changed anything. */
enum class VaultRemoval {
    Removed,

    /** The owner check did not pass. */
    Refused,

    /** The book cannot be judged or written now: the vault stays listed. */
    NotSaved,
}

data class CreatedVault(
    val id: String,
    val name: String,
    val m: Int,
    val n: Int,
    val policy: CustodyPolicy,
    val address: String,
    val bsms: String,
    val keyFingerprints: List<String>,
    val hasMockKey: Boolean = false,
    /** The saved key ids picked at creation, in [keyFingerprints] order, so a signer row names the device the user picked. Empty for a wallet saved before MV2. */
    val keyIds: List<String> = emptyList(),
    /** The send in progress, a base64 PSBT, "" for none. Only the several-key send writes it. */
    val pending: String = "",
)

/** The vaults in the book and the one the vault screens show (detail, Receive, Send, T20, Wallet Created). The wizard that makes one is [CreateWalletDraft]. */
class VaultDraft(private val book: SavedVaults = SavedVaults.memoryOnly()) {
    /** The network of the book, which the wallets it lists are on. */
    val network: KeyNetwork get() = book.network

    val created: List<CreatedVault> get() = book.current.vaults
    var selectedVaultId: String? by mutableStateOf(null)

    /** The address [CreateWalletDraft.create] returned. A deferred book edit can replay and renumber the new vault, so an id alone may name an older one. */
    private var createdAddress: String? by mutableStateOf(null)

    fun selectVault(id: String) {
        selectedVaultId = id
        createdAddress = null
    }

    fun noteCreated(made: CreatedVault) {
        selectedVaultId = made.id
        createdAddress = made.address
    }

    /**
     * Removes the vault [id] from the book once [ownerCheck] passes and keeps every key, so its BSMS file and keys can restore it.
     * [VaultRemoval.NotSaved], with the vault still listed, when the book cannot be judged or written. Removing an id the book no longer
     * holds changes nothing and returns [VaultRemoval.Removed] without prompting.
     */
    suspend fun remove(id: String, ownerCheck: suspend () -> Boolean): VaultRemoval {
        if (!book.judged) return VaultRemoval.NotSaved
        val gone = created.find { it.id == id } ?: return VaultRemoval.Removed
        if (!ownerCheck()) return VaultRemoval.Refused
        if (!book.editSaved { b -> b.copy(vaults = b.vaults.filterNot { it.id == id }) }) return VaultRemoval.NotSaved
        if (selectedVaultId == id) selectedVaultId = null
        if (createdAddress == gone.address) createdAddress = null
        return VaultRemoval.Removed
    }

    fun selectedVault(): CreatedVault? =
        createdAddress?.let { address -> created.lastOrNull { it.address == address } }
            ?: created.find { it.id == selectedVaultId }
            ?: created.lastOrNull()
}

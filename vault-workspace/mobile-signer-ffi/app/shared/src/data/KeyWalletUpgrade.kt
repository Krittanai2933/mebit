package com.mebit.app.data

import com.mebit.app.PlainFile
import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.HwAccountKey
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.WalletShape
import com.mebit.ffi.signer.hotAccountXpub
import com.mebit.ffi.signer.walletDescribe
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * Brings over what a build before [SingleSigRecord] kept in each phone key's record: the one-key wallet that the key then was, in the
 * record's address type, and App Lock. Each key gets its wallet at most once, so one that the user deletes never comes back, and a key
 * that this build adds never gets one. [file] remembers that: the master fingerprints already decided, one a line, then [DONE] alone once
 * no key is left to decide. With no [file] no wallet is made, because every launch would make it again.
 */
internal class KeyWalletUpgrade(
    private val wallets: Wallets,
    private val book: SavedVaults,
    private val file: PlainFile?,
    private val accountKey: (words: List<String>, passphrase: String, network: KeyNetwork, type: AddressType) -> HwAccountKey = { w, p, n, t -> hotAccountXpub(w, p, n, t) },
    private val describe: (String, KeyNetwork) -> WalletShape = { d, n -> walletDescribe(d, n) },
) {
    private val lock = SynchronizedObject()

    /** What [file] holds or should, kept here too, so a failed write of it cannot bring a deleted wallet back in this run. */
    private var decided = emptySet<String>()
    private var done = false

    /** After each [SavedVaults.sync]. Does nothing before the unlock, and what cannot be saved now waits for the next call. Derives keys, so call it off the main thread. */
    fun run(): Unit = synchronized(lock) {
        if (wallets.vaultOwners() == null) return@synchronized
        if (!book.current.appLockEnabled && wallets.listed.any { it.session.appLockEnabled }) book.keepAppLock()
        if (!done) decide()
    }

    private fun decide() {
        val f = file ?: return
        val text = f.read() ?: return
        val lines = text.lines().filter { it.isNotBlank() }
        if (DONE in lines) {
            done = true
            return
        }
        decided = decided + lines
        val saved = wallets.listed.filter { it.session.saved == SaveState.Saved }
        val (old, others) = saved.partition { it in wallets.readFinished }
        // A key this run added, or whose setup had not finished, was never a wallet.
        decided = decided + others.map { it.fingerprint }
        val owed = old.filter { it.fingerprint !in decided }
        val made = owed.mapNotNull { walletOf(it.session) }
        if (made.isNotEmpty() && book.editSaved { b -> made.fold(b) { next, wallet -> next.withSingleSig(wallet).first } }) {
            decided = decided + made.map { it.fingerprint }
        }
        // A key that did not open yet gets its wallet on the run that opens it.
        val finished = !wallets.unreadMayOpen && wallets.readFinished.all { it.fingerprint.isEmpty() || it.fingerprint in decided }
        val next = if (finished) DONE else decided.joinToString("\n")
        done = (next == text || f.write(next)) && finished
    }

    /** Empty once the key is deleted. */
    private val OpenWallet.fingerprint: String get() = session.fingerprint.lowercase()

    /** The wallet [session]'s key was, under the name it had, or null when the core cannot make it now. */
    private fun walletOf(session: OnboardingSession): SingleSigRecord? = try {
        val key = accountKey(session.words, session.passphrase, book.network, session.addressType)
        unnamedSingleSig(session.addressType, key, book.network, describe).copy(name = session.walletName)
    } catch (_: Exception) {
        null
    }

    private companion object {
        const val DONE = "done"
    }
}

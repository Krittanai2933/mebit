package com.mebit.app.data

import com.mebit.app.data.SingleSigWallet.DamagedGuard
import com.mebit.app.data.SingleSigWallet.UnconfirmedSend
import com.mebit.app.data.SingleSigWallet.Unsettled

/**
 * The guards kept for a whole key, under its master fingerprint, by a build before [SingleSigRecord]. The guard file alone
 * ([PendingPayments]) knows those it holds, and [Wallets.keyGuards] also those still in a key's record.
 */
internal interface KeyGuards {
    fun of(fingerprint: String): Unsettled?

    /** Drops [guard] while it is still kept. False when it may still be on the phone. */
    fun settle(fingerprint: String, guard: Unsettled): Boolean
}

/**
 * The pay-twice guard of a one-key wallet, whichever signs its payments: its own line in the guard file, under [guardKey], and the older
 * guard of its key [fingerprint]. The older one does not say which of the key's wallets paid, so it stops all of them, a Jade's or a
 * Safe 7's of the same words included.
 */
internal class OneKeyGuard(
    private val payments: PendingPayments,
    private val keys: KeyGuards,
    private val guardKey: String,
    private val fingerprint: String,
) {
    fun held(): Unsettled? = payments.of(guardKey) ?: ofKey()

    fun ofKey(): Unsettled? = keys.of(fingerprint)

    fun claim(send: UnconfirmedSend): Claim = when (val earlier = ofKey()) {
        null -> payments.claim(guardKey, send)
        is UnconfirmedSend -> Claim.Taken(earlier)
        DamagedGuard -> Claim.Damaged
    }

    /** The guard file's key for the line that holds [guard]: the fingerprint for an older one, else this wallet's own. */
    fun lineOf(guard: UnconfirmedSend): String =
        if ((payments.of(fingerprint) as? UnconfirmedSend)?.txid == guard.txid) fingerprint else guardKey

    /** Drops [guard] from this wallet's line and from the key's, whichever holds it. A settle of a line that does not hold it changes nothing. */
    fun settle(guard: Unsettled): Boolean = payments.settle(guardKey, guard) && when (guard) {
        is UnconfirmedSend -> keys.settle(fingerprint, guard)
        // The damage is the file's, not a key's. A session that a key delete empties now would write a line with no name, which damages the file again.
        DamagedGuard -> payments.settle(fingerprint, guard)
    }
}

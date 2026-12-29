package com.mebit.app.data

import com.mebit.ffi.signer.HotTx
import com.mebit.ffi.signer.HotTxDetail

/**
 * The guards kept for a whole key, under its master fingerprint, by a build before [SingleSigRecord]. The guard file alone
 * ([PendingPayments]) knows those it holds, and [Wallets.keyGuards] also those still in a key's record.
 */
internal interface KeyGuards {
    fun of(fingerprint: String): Unsettled?

    /** Drops [guard] while it is still kept, and with [notKnown], the user's clear, remembers it ([PendingPayments.unseen]). False when it may still be on the phone. */
    fun settle(fingerprint: String, guard: Unsettled, notKnown: NotKnown? = null): Boolean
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

    /**
     * What a wallet that shows [shown] must show now: [shown] while the phone still keeps it, on this wallet's line or the key's, else what
     * it keeps instead. Damage does not say that a payment is gone, so the wallet goes on showing the txid its user must look up.
     */
    fun heldAfter(shown: Unsettled?): Unsettled? {
        val kept = listOfNotNull(payments.of(guardKey), ofKey())
        val still = shown != null && kept.any { it == DamagedGuard || it == shown || it is UnconfirmedSend && it.txid == (shown as? UnconfirmedSend)?.txid }
        return if (still) shown else kept.firstOrNull()
    }

    /** The cleared payments that the nodes are asked about before this wallet's next one goes ([earlierStops]): its own and those of the key's line. None while a guard refuses that payment anyway. */
    fun unseen(nowSeconds: Long): List<Unseen> = if (held() != null) emptyList() else payments.unseen(guardKey, nowSeconds, older = fingerprint)

    /** The cleared payments that the nodes are asked about before the bytes of [guard] go again, or its fee bump goes ([repostStops]): of those of this wallet and of the key's line, the ones that may be out beside it. */
    fun unseenBeside(guard: UnconfirmedSend): List<Unseen> = payments.unseenBeside(guard, guardKey, older = fingerprint)

    fun claim(send: UnconfirmedSend, post: PostedSend, asked: List<Unseen>, known: (earlier: UnconfirmedSend, txid: String) -> Unit): Claim = when (val earlier = ofKey()) {
        null -> payments.claim(guardKey, send, post, asked, older = fingerprint, known)
        is UnconfirmedSend -> Claim.Taken(earlier)
        DamagedGuard -> Claim.Damaged
    }

    /**
     * The transaction that shows [guard] settled, or null: this wallet's [history] lists it, or for the key's older guard [lookUp] finds a payment
     * of its chain by txid. The older one may be of any wallet of the key, one that no list on the phone names included, so no one wallet's
     * history can speak for it. A payment found that way needs a block that is proven ([HotTx.blockProven]), because an explorer still answers a
     * txid whose block went stale. A failed [lookUp] settles nothing.
     */
    fun foundIn(guard: UnconfirmedSend, history: List<HotTx>, lookUp: (txid: String) -> HotTxDetail?): String? {
        guard.foundIn(history)?.let { return it }
        if ((ofKey() as? UnconfirmedSend)?.txid != guard.txid) return null
        val found = (guard.replaces + guard.txid).filter { it.isNotEmpty() }.mapNotNull { txid ->
            try {
                lookUp(txid)?.tx
            } catch (e: Exception) {
                null
            }
        }
        return guard.foundIn(found.filter { it.blockProven })
    }

    /** Whether only a proven block settles [guard]: once its chain holds a cancel, and always for the key's older guard, as in [foundIn]. */
    fun needsBlock(guard: Unsettled): Boolean = guard is UnconfirmedSend && (guard.holdsCancel || guard.txid == (ofKey() as? UnconfirmedSend)?.txid)

    /** The guard file's key for the line that holds [guard]: the fingerprint for an older one, else this wallet's own. */
    fun lineOf(guard: UnconfirmedSend): String =
        if ((payments.of(fingerprint) as? UnconfirmedSend)?.txid == guard.txid) fingerprint else guardKey

    /**
     * Drops [guard] from the line that holds it, this wallet's or the key's, and in the same step hands [forget] the other guard the phone still
     * keeps for this wallet, and whether the form lost the payment. [txid] is the transaction that is out, which its form loses in that step,
     * and [notKnown] and [form] are the user's clear's ([PendingPayments.letGo]). False, with nothing dropped, when the phone could not. No form
     * of this run asked for a payment of the key's line, and that line stops every claim until it is gone, so only this wallet's own needs the
     * one hold of the lock.
     */
    fun letGo(guard: Unsettled, txid: String? = null, notKnown: NotKnown? = null, form: SendDraft? = null, forget: (kept: Unsettled?, formLost: Boolean) -> Unit): Boolean {
        val dropped = when (guard) {
            is UnconfirmedSend -> (ofKey() as? UnconfirmedSend)?.txid != guard.txid || run {
                if (txid != null) payments.found(guard, txid)
                keys.settle(fingerprint, guard, notKnown)
            }
            // The damage is the file's, not a key's. A session that a key delete empties now would write a line with no name, which damages the file again.
            DamagedGuard -> payments.settle(guardKey, guard) && payments.settle(fingerprint, guard)
        }
        if (!dropped) return false
        val older = ofKey().takeUnless { it == guard }
        return payments.letGo(guardKey, guard, txid, notKnown, form) { formLost -> forget(payments.of(guardKey) ?: older, formLost) }
    }
}

package com.mebit.app.data

import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.TxSeen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.CoroutineContext

/** What the nodes in use say of a chain of payments, of which at most one can be out ([askNodes]). */
internal sealed interface ChainSeen {
    /** [txid] is out, which settles the chain. */
    class Out(val txid: String) : ChainSeen

    /** A node knows [txid], but only a block settles this chain, and none holds a transaction of it yet. */
    class Waits(val txid: String) : ChainSeen

    /** No node knows any of them, and of each at least one node said so. */
    data object NotKnown : ChainSeen

    /** No node knows any of them, and of at least one no node could say, so the payment may be out. */
    data object NoAnswer : ChainSeen
}

/**
 * Asks the nodes about every transaction of the chain of [send], the newest first, because any of them may be the one that is out. One that
 * a block holds is the answer at once. Else one that a node knows is, whatever the others got, and with [needsBlock] the chain waits for its
 * block. Blocks up to 20 seconds for each. [goOn] runs before each one and throws when nobody waits for the answer any more.
 */
internal fun DescribedCore.askNodes(network: KeyNetwork, send: UnconfirmedSend, needsBlock: Boolean, goOn: () -> Unit = {}): ChainSeen {
    var known: String? = null
    var silent = false
    for (txid in send.chain.asReversed()) {
        goOn()
        val seen = try {
            findTx(network, txid)
        } catch (e: Exception) {
            null
        }
        when (seen) {
            TxSeen.IN_BLOCK -> return ChainSeen.Out(txid)
            TxSeen.UNCONFIRMED -> known = known ?: txid
            TxSeen.NOT_KNOWN -> Unit
            null -> silent = true
        }
    }
    return when {
        known != null -> if (needsBlock) ChainSeen.Waits(known) else ChainSeen.Out(known)
        silent -> ChainSeen.NoAnswer
        else -> ChainSeen.NotKnown
    }
}

/** How the user's clear of a guard ended ([GuardExits.clearUnconfirmedSend], [VaultSend.clearGuard]). Only [Cleared] and [Out] dropped it. */
sealed interface ClearAnswer {
    /** The guard is gone, so a new payment can start. No node knew the payment, or the guard named none to ask about. */
    data object Cleared : ClearAnswer

    /** The payment is out, as [txid], so its guard is gone and the form lost it. */
    data class Out(val txid: String) : ClearAnswer

    /** A node knows [txid], and only a block settles this guard, so it stays. */
    data class Waits(val txid: String) : ClearAnswer

    /** The nodes could not be asked, or a post of the payment began meanwhile, so nobody knows whether it is out and the guard stays. */
    data object NotAsked : ClearAnswer

    /** The phone could not drop the guard, which stays. */
    data object NotSaved : ClearAnswer
}

/**
 * The user's clear of [guard], the same for every wallet: the nodes are asked about its chain first, and then [letGo] drops the guard, with the
 * transaction that is out or on [NotKnown], and every other end leaves it, the file and the form as they were. A damaged record, and an older
 * guard with no txid, name nothing to ask about, so they go on the user's word.
 * The question blocks a thread of [worker], but a caller that is cancelled leaves it at once. [letGo] runs in the caller and only after
 * the answer, so a clear that the user left drops nothing.
 */
internal suspend fun DescribedCore.clearAsked(
    guard: Unsettled,
    needsBlock: Boolean,
    network: KeyNetwork,
    payments: PendingPayments,
    nowSeconds: () -> Long,
    worker: CoroutineContext,
    letGo: (txid: String?, notKnown: NotKnown?) -> Boolean,
): ClearAnswer {
    if (guard !is UnconfirmedSend || guard.txid.isEmpty()) return if (letGo(null, null)) ClearAnswer.Cleared else ClearAnswer.NotSaved
    val posts = payments.postsOf(guard) ?: return ClearAnswer.NotAsked
    val question = CoroutineScope(worker).async { askNodes(network, guard, needsBlock) { ensureActive() } }
    val seen = try {
        question.await()
    } finally {
        question.cancel()
    }
    return when (seen) {
        is ChainSeen.Out -> if (letGo(seen.txid, null)) ClearAnswer.Out(seen.txid) else ClearAnswer.NotSaved
        is ChainSeen.Waits -> ClearAnswer.Waits(seen.txid)
        ChainSeen.NoAnswer -> ClearAnswer.NotAsked
        ChainSeen.NotKnown -> when {
            letGo(null, NotKnown(nowSeconds(), posts)) -> ClearAnswer.Cleared
            payments.postsOf(guard) != posts -> ClearAnswer.NotAsked
            else -> ClearAnswer.NotSaved
        }
    }
}

/**
 * What stops a new payment because of [unseen], the payments of its wallet that the user cleared, or null when it may go. The nodes are asked
 * again about each, right before the post, because one that no node knew at the clear may have reached a node since. Once one is out, [known]
 * hears of it and the new payment is [Posted.Gone]. While one waits for a block, or no node could say, it is [Posted.Stopped], and the next
 * try asks again. With nothing cleared there is no request. Blocks, and [goOn] is [askNodes]'.
 */
internal fun DescribedCore.earlierStops(
    network: KeyNetwork,
    unseen: List<Unseen>,
    goOn: () -> Unit = {},
    known: (earlier: UnconfirmedSend, txid: String) -> Unit,
): Posted? {
    val lines = unseen.map { (send, needsBlock) ->
        when (val seen = askNodes(network, send, needsBlock, goOn)) {
            is ChainSeen.Out -> {
                known(send, seen.txid)
                return Posted.Gone
            }
            is ChainSeen.Waits -> EARLIER_WAITS
            ChainSeen.NoAnswer -> EARLIER_NOT_ASKED
            ChainSeen.NotKnown -> null
        }
    }
    val line = lines.firstOrNull { it == EARLIER_WAITS } ?: lines.firstNotNullOfOrNull { it } ?: return null
    return Posted.Stopped(line)
}

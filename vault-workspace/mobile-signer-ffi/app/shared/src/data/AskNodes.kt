package com.mebit.app.data

import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.TxSeen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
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
 * Asks the nodes about every transaction of the chain of [send], because any of them may be the one that is out. The newest that a block holds
 * is the answer. Else the newest that a node knows is, whatever the others got, and with [needsBlock] the chain waits for its block. Blocks up
 * to 20 seconds, however long the chain is.
 */
internal fun DescribedCore.askNodes(network: KeyNetwork, send: UnconfirmedSend, needsBlock: Boolean): ChainSeen =
    askEach(network, listOf(Unseen(send, needsBlock))).single().second

/** [askNodes] for each of [unseen], in its order, with the transactions of all of them asked side by side, so all take 20 seconds at most. */
private fun DescribedCore.askEach(network: KeyNetwork, unseen: List<Unseen>): List<Pair<UnconfirmedSend, ChainSeen>> {
    val seen = seenOf(network, unseen.flatMap { it.send.chain }.distinct())
    return unseen.map { (send, needsBlock) ->
        val newest = send.chain.asReversed()
        val known = newest.find { seen[it] == TxSeen.UNCONFIRMED }
        val inBlock = newest.find { seen[it] == TxSeen.IN_BLOCK }
        send to when {
            inBlock != null -> ChainSeen.Out(inBlock)
            known != null -> if (needsBlock) ChainSeen.Waits(known) else ChainSeen.Out(known)
            newest.any { seen[it] != TxSeen.NOT_KNOWN } -> ChainSeen.NoAnswer
            else -> ChainSeen.NotKnown
        }
    }
}

/**
 * [askEach] of payments the user cleared, right before one that could go out beside them. One that this run found out ([PendingPayments.outTxid])
 * stays out whatever the nodes say now, so then nobody is asked, and one that a read finds while they are asked counts too.
 */
private fun DescribedCore.askCleared(network: KeyNetwork, payments: PendingPayments, unseen: List<Unseen>): List<Pair<UnconfirmedSend, ChainSeen>> {
    fun found() = unseen.mapNotNull { (send) -> payments.outTxid(send)?.let { send to ChainSeen.Out(it) } }
    return found().ifEmpty {
        val seen = askEach(network, unseen)
        found() + seen
    }
}

/** What the nodes say of each of [txids], without those that no node could say anything of. One alone is asked on the thread of the caller. */
private fun DescribedCore.seenOf(network: KeyNetwork, txids: List<String>): Map<String, TxSeen> {
    fun seen(txid: String): Pair<String, TxSeen>? = try {
        txid to findTx(network, txid)
    } catch (e: Exception) {
        null
    }
    val answers = if (txids.size > 1) runBlocking { txids.map { async(Dispatchers.IO) { seen(it) } }.awaitAll() } else txids.map(::seen)
    return answers.filterNotNull().toMap()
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
    val question = CoroutineScope(worker).async { askNodes(network, guard, needsBlock) }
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
 * again about each, right before the post, because one that no node knew at the clear may have reached a node since. Once one is out, now or
 * earlier in this run ([askCleared]), [known] hears of it and the new payment is [Posted.Gone]. While one waits for a block, or no node could
 * say, it is [Posted.Stopped], and the next try asks again. With nothing cleared there is no request. Blocks up to 20 seconds, however many
 * there are.
 */
internal fun DescribedCore.earlierStops(
    network: KeyNetwork,
    payments: PendingPayments,
    unseen: List<Unseen>,
    known: (earlier: UnconfirmedSend, txid: String) -> Unit,
): Posted? {
    val seen = askCleared(network, payments, unseen)
    for ((send, said) in seen) if (said is ChainSeen.Out) {
        known(send, said.txid)
        return Posted.Gone
    }
    return when {
        seen.any { it.second is ChainSeen.Waits } -> Posted.Stopped(EARLIER_WAITS)
        seen.any { it.second == ChainSeen.NoAnswer } -> Posted.Stopped(EARLIER_NOT_ASKED)
        else -> null
    }
}

/**
 * What stops the bytes of a guard from going again, or its fee bump from going, because of [unseen], the payments that the user cleared beside
 * it ([PendingPayments.unseenBeside]), or null when they may go. Asked right before the post as in [earlierStops]. One that is out here stays out
 * whatever the nodes say later, and goes on stopping them, because the payment of the guard may be the same one typed again. Nothing leaves the
 * phone's memory or the form, and the guard stays, so the user settles its payment as before: by the clear, a cancel or a read that finds it.
 */
internal fun DescribedCore.repostStops(network: KeyNetwork, payments: PendingPayments, unseen: List<Unseen>): Repost.Stopped? {
    val seen = askCleared(network, payments, unseen)
    for ((send, said) in seen) if (said is ChainSeen.Out) {
        payments.found(send, said.txid)
        return clearedIsOut(said.txid)
    }
    val waits = seen.firstNotNullOfOrNull { (_, said) -> said as? ChainSeen.Waits }
    return when {
        waits != null -> Repost.Stopped(CLEARED_WAITS, waits.txid)
        seen.any { it.second == ChainSeen.NoAnswer } -> Repost.Stopped(CLEARED_NOT_ASKED)
        else -> null
    }
}

/** The end of a repost or a fee bump beside the cleared payment that is out as [txid]. */
internal fun clearedIsOut(txid: String): Repost.Stopped = Repost.Stopped(CLEARED_IS_OUT, txid)

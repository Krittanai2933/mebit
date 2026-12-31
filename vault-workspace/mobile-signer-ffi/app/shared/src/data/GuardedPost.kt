package com.mebit.app.data

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import com.mebit.ffi.signer.HotSendResult
import com.mebit.ffi.signer.HotTx
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.MobileSignerException
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlin.reflect.KProperty

/** A payment that may be out, which stops every new one: [UnconfirmedSend] when the phone's guard names it, [DamagedGuard] when the guard file is damaged. */
sealed interface Unsettled

/**
 * A signed payment that may be out, because its post began and has not been answered with a refusal or an explorer that lists it.
 * [txid] is the one hot_prepare_send_at_rate computed. [sinceSeconds] is the phone clock when the post began. [hex] is the signed
 * transaction the guard file keeps beside it, whose txid is [txid], so [GuardExits.repost] can post the same payment again. Null for a guard
 * written without it, by a build before it or by the move from an older record.
 * A replacement ([PhoneSingleSigChain.postReplacement]) spends every coin of the payment it replaces, so one chain of them can pay at most once.
 * [replaces] names the earlier payments of its chain, oldest first, because any of them may be the one that is out, and
 * [holdsCancel] is true once the chain holds a cancel. Both only beside [hex].
 * [beforeCancel] is how many transactions of that chain come before its first cancel. The chain begins with a payment, and only another cancel
 * follows a cancel, so that number tells which of them are cancels. It is a range, because a build before it kept [holdsCancel] alone: then only
 * the last one is known to be a cancel and only the first not to be. It says nothing without a cancel.
 */
data class UnconfirmedSend(
    val txid: String,
    val sinceSeconds: Long,
    val hex: String? = null,
    val replaces: List<String> = emptyList(),
    val holdsCancel: Boolean = false,
    val beforeCancel: IntRange = 1..replaces.size,
) : Unsettled {
    /**
     * The transaction of this chain that [history] shows is out, which settles it, or null. It is the txid or one this replaced, and once the
     * chain holds a cancel only one with a block behind it, because until a block holds one transaction of the chain the payment it cancels
     * may still confirm.
     */
    fun foundIn(history: List<HotTx>): String? =
        history.filter { (it.txid == txid || it.txid in replaces) && (!holdsCancel || it.confirmations > 0u) }.maxByOrNull { it.confirmations }?.txid
}

/** The guard file is on the phone but cannot be read or decoded, so a payment may be out whose txid and time are lost. No explorer can settle it, only the user. */
data object DamagedGuard : Unsettled

/** How one [postWithGuard] ended. The wallet sets its own state from it, and [postedLine] is what its screens say. */
sealed interface Posted {
    /** Whether the post began, because only then can a read that found the payment mean this post of it. */
    val began: Boolean get() = this == Out || this == Unknown || this is Refused

    /** The node took it, and its guard was dropped. */
    data object Out : Posted

    /** The answer was lost, or something failed once the post began, so the payment may be out and its guard stays. */
    data object Unknown : Posted

    /** The node refused it, or the core refused before posting anything, so nothing is out and its guard was dropped. [message] is the core's. */
    data class Refused(val message: String?) : Posted

    /** The wallet already has a guard on the phone, [earlier], which stays, because that payment may be out. Nothing was posted. */
    data class Taken(val earlier: UnconfirmedSend) : Posted

    /** The guard file is damaged, so this wallet may have a payment out. Nothing was posted. */
    data object Damaged : Posted

    /** The guard could not be written, so the phone may not hold it. Nothing was posted. */
    data object NotSaved : Posted

    /** The form no longer holds the payment, because a read of the chain found it out. Nothing was posted. */
    data object Gone : Posted

    /** An earlier payment that the user cleared may be out, and [line] says what is missing before a new one may go. Nothing was posted. */
    data class Stopped(val line: String) : Posted
}

/**
 * The pay-twice protocol of every wallet that broadcasts: [claim] writes the guard [send] on the phone first, so an app killed during the
 * post still refuses the payment after a restart, then [hex] is posted, then [clear] drops the guard once the payment is out or was
 * refused. An unknown outcome keeps it. [postHex] answers null, with nothing posted, when that guard left again before the post ([PendingPayments.posting]).
 */
internal fun postWithGuard(
    send: UnconfirmedSend,
    hex: String,
    network: KeyNetwork,
    postHex: (KeyNetwork, String, String) -> HotSendResult?,
    claim: (UnconfirmedSend) -> Claim,
    clear: (UnconfirmedSend) -> Unit,
): Posted {
    when (val claimed = claim(send)) {
        Claim.Written -> Unit
        is Claim.Taken -> return Posted.Taken(claimed.earlier)
        Claim.Damaged -> return Posted.Damaged
        Claim.NotSaved -> return Posted.NotSaved
        Claim.Gone -> return Posted.Gone
        Claim.Unasked -> return Posted.Stopped(EARLIER_NOT_ASKED)
    }
    try {
        if (postHex(network, hex, send.txid) == null) {
            clear(send)
            return Posted.NotSaved
        }
    } catch (e: MobileSignerException.BroadcastUnknown) {
        return Posted.Unknown
    } catch (e: MobileSignerException.InvalidPsbtJson) {
        // The node refused the transaction, or hot_broadcast refused before it posted anything: nothing is out and the guard goes.
        clear(send)
        return Posted.Refused(e.message)
    } catch (e: Exception) {
        // Any other failure could have come after the post, so the guard stays and the payment reads as unknown.
        return Posted.Unknown
    }
    clear(send)
    return Posted.Out
}

/** Held by the one step that runs. A thread takes it last, after a several-key send's own lock and after the guard file's. */
private val stepLock = SynchronizedObject()

/**
 * Runs [change] as one step for every screen, and again from the start when something else wrote the same state meanwhile, so the user's
 * typing is never lost under it. Only state may change in it, because it can run more than once. It takes no lock that its thread does not
 * hold already, and throws only before its first write.
 * No two steps of the process overlap, and a state that a step writes is written in no other way, which [SteppedState] sees to. Two writers of
 * one state at once make a step fail, and Compose drops a failed step in two moves. A thread that ends its own step between them can throw
 * away the last good value, and then every read and write of that state throws until the app closes.
 */
internal fun <T> inOneStep(change: () -> T): T = synchronized(stepLock) { appliedStep(change) }

private fun <T> appliedStep(change: () -> T): T {
    while (true) {
        val step = Snapshot.takeMutableSnapshot()
        try {
            val answer = step.enter(change)
            if (step.apply().succeeded) return answer
        } finally {
            step.dispose()
        }
    }
}

/** A state of a wallet or a send, which threads of reads, posts and screens write: every write of it is a step of its own, or part of the one around it ([inOneStep]). */
internal class SteppedState<T>(initial: T) {
    private val state = mutableStateOf(initial)

    operator fun getValue(owner: Any?, property: KProperty<*>): T = state.value

    operator fun setValue(owner: Any?, property: KProperty<*>, value: T) = inOneStep { state.value = value }
}

/** The line a screen shows for [posted], null once it is out, and for [Posted.Gone], where the form says where the payment went ([SendDraft.found]). */
internal fun postedLine(posted: Posted): String? = when (posted) {
    Posted.Out, Posted.Gone -> null
    Posted.Unknown -> SEND_UNKNOWN
    is Posted.Refused -> sendErrorThai(posted.message)
    is Posted.Taken, Posted.Damaged -> EARLIER_UNSETTLED
    Posted.NotSaved -> GUARD_NOT_SAVED
    is Posted.Stopped -> posted.line
}

/** Posts [hex], whose txid is [txid], again, the bytes a guard keeps, and says how it ended. */
internal fun postAgain(postHex: (KeyNetwork, String, String) -> HotSendResult, network: KeyNetwork, hex: String, txid: String): Repost = try {
    postHex(network, hex, txid)
    Repost.Out
} catch (e: MobileSignerException.BroadcastUnknown) {
    Repost.Unknown
} catch (e: MobileSignerException.InvalidPsbtJson) {
    // "esplora post:" is the node's own answer. Every other refusal came before anything was posted.
    if (e.message.orEmpty().removePrefix("invalid PSBT json: ").startsWith("esplora post:")) Repost.Refused else Repost.Failed
} catch (e: Exception) {
    Repost.Failed
}

/**
 * A wallet's payment that may be out, and the two ways out of a guard that nothing settles, which the screens offer every wallet that
 * broadcasts ([com.mebit.app.feature.send.UnconfirmedClearControl]).
 */
interface GuardExits {
    val unconfirmedSend: Unsettled?

    /** Whether the clear may be offered now: once the payment is old enough by the phone clock ([clearOffered]), at once for a damaged guard. */
    fun unconfirmedClearOffered(): Boolean

    /**
     * Posts the signed bytes of [guard], the payment the user was asked about, or else of [unconfirmedSend] again: the same transaction, so it
     * can never pay twice. The payments that the user cleared before are asked about first, as before a new one, because those bytes beside one of
     * them can ([Repost.Stopped]). Only [Repost.Out] and [Repost.Found] drop the guard.
     */
    suspend fun repost(guard: UnconfirmedSend? = null): Repost

    /** What a read found out of the chain of the guard [txid] with no form to tell, or null. A state ([PendingPayments.untold]), so a screen that asked draws again when a read finds it. */
    fun foundUntold(txid: String): FoundTx?

    /**
     * The user checked that [guard] is not out: asks the nodes too, and drops it here and on the phone only when they do not know its payment
     * ([clearAsked]). Once they know it, [form], the one on the screen, loses the payment. Cancelled while they are asked, it drops nothing.
     */
    suspend fun clearUnconfirmedSend(guard: Unsettled, form: SendDraft): ClearAnswer
}

/** Whether a screen may offer the control that clears [guard] when the clock reads [nowSeconds]: by [offersUnconfirmedClear] for a payment, at once for a damaged guard. */
internal fun clearOffered(guard: Unsettled?, nowSeconds: Long): Boolean = when (guard) {
    null -> false
    DamagedGuard -> true
    is UnconfirmedSend -> offersUnconfirmedClear(guard.sinceSeconds, nowSeconds)
}

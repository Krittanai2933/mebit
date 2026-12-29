package com.mebit.app.data

import com.mebit.app.PlainFile
import com.mebit.app.sha256
import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.PreparedSend
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/** How a [PendingPayments.claim] ended. */
sealed interface Claim {
    /** The phone holds the new guard now, so the payment may be posted. */
    data object Written : Claim

    /** The wallet already has a guard on the phone, [earlier], which stays. That payment may be out, so this one must not go. */
    class Taken(val earlier: UnconfirmedSend) : Claim

    /** The file is on the phone but cannot be read or decoded, or was once and this wallet's user has not cleared that ([DamagedGuard]), so this wallet may have a payment out and this one must not go. Nothing is written. */
    data object Damaged : Claim

    /** There is no file to keep the guard in, or the write failed, so the phone may not hold the guard and the payment must not go. */
    data object NotSaved : Claim

    /** The form that asked for the payment holds it no more, because a read found that payment out, so this one would pay it again, or because a payment that the user cleared is out and they must read that first. Nothing is written. */
    data object Gone : Claim

    /** The phone remembers a payment that the user cleared ([PendingPayments.unseen]) and that the nodes were not asked about again, so it may be out and this one must not go. Nothing is written. */
    data object Unasked : Claim
}

/** How a [PendingPayments.swap] ended. */
sealed interface Swap {
    /** The phone holds the replacement as the wallet's guard now, in place of the payment it replaces, so it may be posted. */
    data object Written : Swap

    /** The wallet's line no longer names the payment the replacement replaces, so nothing is written. [now] is what the file holds instead, which is another payment's guard, null when the guard is gone, or [DamagedGuard]. */
    class Changed(val now: Unsettled?) : Swap

    /** The replacement could go out beside a payment that the user cleared and that this run found out, as [txid], so nothing is written. */
    class Stopped(val txid: String) : Swap

    /** There is no file, the write failed, or the replacement is not the next line of that payment's chain, so it must not go. */
    data object NotSaved : Swap
}

/**
 * That no node knows any transaction of a guard's chain, on which the user's clear may drop that guard. [posts] is what
 * [PendingPayments.postsOf] gave before the nodes were asked, so an answer older than a post of the chain drops nothing, and [atSeconds] the
 * phone clock at the answer.
 */
class NotKnown(val atSeconds: Long, val posts: Int)

/** A payment that the user cleared and the phone remembers, and whether only a block settles it ([askNodes]). */
data class Unseen(val send: UnconfirmedSend, val needsBlock: Boolean)

/**
 * What a send leaves for a read that finds its payment later: [posted], by txid each transaction this run posted for the wallet that may be out
 * with nobody told, the [form] that asked for it, and [onFound], which takes the one found off the rest of that send, told whether [form] lost
 * it. [onFound] changes only state ([inOneStep]). [guards] are the guards that [posted] went out under, oldest first, one for each chain, which
 * the claim and the swap keep here because the file forgets one that the user cleared or the node's refusal dropped.
 */
data class PostedSend(
    val posted: Map<String, PostedPayment>,
    val form: SendDraft,
    val onFound: (PostedPayment, formLost: Boolean) -> Unit,
    val guards: List<UnconfirmedSend> = emptyList(),
) {
    constructor(payment: PostedPayment, form: SendDraft, onFound: (PostedPayment, formLost: Boolean) -> Unit) : this(mapOf(payment.txid to payment), form, onFound)
}

/** That a read, or a node that was asked, found [txid] of a guard's chain, whether it is a cancel ([UnconfirmedSend.cancelledBy]), and whether the form that asked for it lost it then. */
data class FoundTx(val txid: String, val cancelled: Boolean, val formLost: Boolean = false)

/**
 * The pay-twice guards on this phone: for each wallet, the payment that may be out. A key is 8 hex: a one-key wallet's guardKey, or the
 * master fingerprint that a build before [SingleSigRecord] used, which stops every one-key wallet of that key ([OneKeyGuard]). They live in [file], a
 * plain file in app storage that no backup copies, not in the secure store, so a phone that cannot keep a secret still keeps its
 * guard. The file holds no key, address or amount in the clear, only txids, times, and the signed transaction of a guard written
 * since that kept it, which the chain makes public once a payment is out and which leaves with its line.
 * Every call holds one lock for the whole process, so two live instances of one wallet never both find no guard and both post.
 * With no [file] there is nowhere to keep a guard, so every claim is [Claim.NotSaved].
 * A guard leaves because its payment is out or because it is not, and the file says neither. Why one left is kept in memory only: that a read
 * of the chain, or a node that was asked, [found] it. [letGo] keeps that, drops the guard and takes the payment off the form that asked for it
 * in one hold of the lock, and a [claim] asks that form in one too, so no payment leaves the phone once it was found and taken off its form.
 * A user's clear lets the wallet pay again once no node knows the first payment, which may be on its way still. So every read goes on looking
 * for it ([awaited]) until the app closes, and one that lists it takes it off the form that holds it again and says where it went.
 * The file remembers the cleared payment too, because a phone often closes the app while its user looks at an explorer, and no new payment is
 * posted before the nodes were asked about it again ([unseen]), nor the bytes of a guard that stands since ([unseenBeside]). It stops the next
 * payment for 14 days, or until the user was told that it is out ([answered]), and the bytes of such a guard for as long as that one stands,
 * because they can go again on any later day. Once both ended it leaves the file, at the latest with the next payment or clear there.
 *
 * The file holds one line per wallet, "fingerprint txid seconds" or "fingerprint txid seconds hex", and a newline, the txid empty or
 * 64 lowercase hex, and the hex a transaction whose txid is the line's ([txidOf]). A replacement's line ([swap]) adds the txids it
 * replaces, "fingerprint txid seconds hex replaced,replaced", each 64 lowercase hex, distinct and not the line's own, and "cancel"
 * after them once its chain holds a cancel. A payment that the user cleared is a line of its own, "fingerprint unseen seconds txid,txid", the
 * whole chain, oldest first, each txid 64 lowercase hex and named once, and "cancel" after it once that chain holds one. The seconds are the
 * phone clock at the clear, and a wallet may have several such lines. After either "cancel" stands how many transactions come before the first
 * cancel ([UnconfirmedSend.beforeCancel]), "cancel 2", or "cancel 1-2" once a chain goes on that an older build wrote. The word alone is what
 * that build wrote of every such chain, and says all there is to say of a payment and its one cancel. A file that cannot be read, or holds
 * anything else, is damaged. It may hide any wallet's guard, so it is [DamagedGuard] for every wallet, refuses every claim, and only a user's clear ([settle]) or a
 * forget of a key that names an older payment ([keptForErase]) replaces it. One user's clear speaks for one wallet, and the lost guard may be of a wallet deleted since, which no list on the phone names. So
 * the new file starts with "* damaged", which is [DamagedGuard] for every wallet but those with a "fingerprint cleared" line, a wallet
 * made or imported later included. It stays for good, because nothing can say which guards were lost. "fingerprint damaged" is what an
 * earlier build wrote for each wallet it knew of. A build before "* damaged" reads the file as damaged, which refuses every claim, and so does
 * a build before "unseen" with a file that remembers a cleared payment, and a build before the number after "cancel" with a file that has one.
 * Only a wallet's own settle deletes its guard, never a forget of the wallet, so the same words imported again still refuse until
 * that payment settles.
 */
class PendingPayments internal constructor(private val file: PlainFile?) : KeyGuards {
    /** By wallet, what this run posted that nobody was told is out. Read and written only under [guardLock], as [foundTxs]. */
    private val posts = mutableMapOf<String, PostedSend>()

    /** By a guard's txid, the transaction of its chain that a read, or a node that was asked, found out. A claim and the end of a post ask this, never [untold]. */
    private val foundTxs = mutableMapOf<String, FoundTx>()

    /** The txids of the cleared payments that the file goes on remembering though the user was told that they are out ([answered]). Under [guardLock] too. */
    private val toldUnseen = mutableSetOf<String>()

    /** What screens read of [foundTxs], which Compose cannot watch: by a guard's txid, the transaction a read found that no form lost. */
    var untold: Map<String, FoundTx> by SteppedState(emptyMap())
        private set

    /** By a one-key wallet's guardKey, its Send form ([sendDraft]). */
    private val forms = mutableMapOf<String, SendDraft>()

    /**
     * The Send form of the one-key wallet of [guardKey], priced at [type]'s typical size. A phone wallet and a Jade or Safe 7 wallet of the same
     * key and type share it as they share the guard, because the user can remove one and add the other while a payment may be out, and a read
     * that finds it must take it off the form that asks for it now.
     */
    fun sendDraft(guardKey: String, type: AddressType): SendDraft = synchronized(guardLock) { forms.getOrPut(guardKey) { SendDraft(type) } }

    /** The guard of the wallet [fingerprint]: null when it has none or there is no [file], and [DamagedGuard] while the file is damaged, or was and this wallet is not cleared. */
    override fun of(fingerprint: String): Unsettled? = synchronized(guardLock) {
        val f = file ?: return@synchronized null
        val guards = f.guards() ?: return@synchronized DamagedGuard
        guards.of(fingerprint)
    }

    /**
     * The payments the user of [fingerprint] cleared, whose guard left the phone though they may still be on their way: every one the file
     * remembers and that stops a new payment at [nowSeconds] ([stopsNext]). Only a block settles one whose chain holds a cancel. [older] is the
     * master fingerprint of a one-key wallet, whose cleared payments may be any wallet's of that key, as its older guard is ([OneKeyGuard]), so
     * they stop this one too and always need a block.
     */
    fun unseen(fingerprint: String, nowSeconds: Long, older: String? = null): List<Unseen> =
        synchronized(guardLock) { remembered(fingerprint, older).filter { stopsNext(it.send, nowSeconds) } }

    /**
     * The cleared payments of [fingerprint] and [older] that may be out beside the payment of [guard], which the nodes are asked about before its
     * bytes go again and before its fee bump goes ([repostStops]): every one the file remembers, however long ago the clear was and told or not.
     * One whose chain shares a transaction with that of [guard] is not among them, because only one of the two can be out. A guard whose chain
     * holds a cancel has none: its bytes pay this wallet alone, and held back they would leave the payment they cancel free to go out beside the
     * cleared one.
     */
    fun unseenBeside(guard: UnconfirmedSend, fingerprint: String, older: String? = null): List<Unseen> =
        if (guard.holdsCancel) emptyList() else synchronized(guardLock) { remembered(fingerprint, older).filterNot { it.send.sharesWith(guard) } }

    /** What the file remembers on the lines of [fingerprint] and [older]. Under [guardLock], as the next three. */
    private fun remembered(fingerprint: String, older: String?): List<Unseen> {
        val sends = file?.guards()?.unseen ?: return emptyList()
        return sends[fingerprint].orEmpty().map { Unseen(it, needsBlock = it.holdsCancel) } + sends[older].orEmpty().map { Unseen(it, needsBlock = true) }
    }

    /**
     * Whether the cleared payment [send] stops a new one at [nowSeconds]: for 14 days from the clear, as long as a node keeps a payment that no
     * block took, and once this run found it out on any later day too. Never again after the user was told that it is out.
     */
    private fun stopsNext(send: UnconfirmedSend, nowSeconds: Long): Boolean =
        send.txid !in toldUnseen && (send.txid in foundTxs || nowSeconds - send.sinceSeconds <= UNSEEN_SECONDS)

    /** These guards without the cleared payments that stop nothing any more at [nowSeconds], no new payment and no guard that stands. A clock that went back keeps them. */
    private fun Guards.counting(nowSeconds: Long): Guards = keepingUnseen { line, send -> stopsNext(send, nowSeconds) || guardBeside(line, send) }

    /** Writes [guards] with [send] as the line of [fingerprint], less the cleared payments that count no more. False when the file cannot hold it or the write failed. */
    private fun PlainFile.add(guards: Guards, fingerprint: String, send: UnconfirmedSend): Boolean =
        FINGERPRINT.matches(fingerprint) && send.writable() && write(encode(guards.counting(send.sinceSeconds).copy(lines = guards.lines + (fingerprint to send))))

    /**
     * Writes [send] as the guard of [fingerprint], unless that wallet already has one, the file is damaged or cannot take it, the form of [post]
     * holds the payment no more, or the file remembers a payment of that wallet or of [older] ([unseen]) that is not in [asked], those the nodes
     * were asked about just now. A remembered one that this run found out by now stops [send] whatever the nodes said: [known] hears of it, as in
     * [earlierStops], and the answer is [Claim.Gone]. [post] is what [letGo] tells once a read found it.
     */
    fun claim(
        fingerprint: String,
        send: UnconfirmedSend,
        post: PostedSend? = null,
        asked: List<Unseen> = emptyList(),
        older: String? = null,
        known: (earlier: UnconfirmedSend, txid: String) -> Unit = { _, _ -> },
    ): Claim = synchronized(guardLock) {
        val f = file ?: return@synchronized Claim.NotSaved
        val guards = f.guards() ?: return@synchronized Claim.Damaged
        guards.of(fingerprint)?.let { return@synchronized if (it is UnconfirmedSend) Claim.Taken(it) else Claim.Damaged }
        // A read may have found one of these while the form held another payment. The form that asks for it again loses it now.
        posts[fingerprint]?.guards.orEmpty().filter(::isFound).forEach { letGo(fingerprint, it) }
        if (post != null && post.posted.values.any { !post.form.holds(it.request) }) return@synchronized Claim.Gone
        val cleared = unseen(fingerprint, send.sinceSeconds, older)
        firstOut(cleared)?.let { (earlier, txid) ->
            known(earlier, txid)
            return@synchronized Claim.Gone
        }
        if (cleared.any { it !in asked }) return@synchronized Claim.Unasked
        // Read again, because a form that lost its payment above took it out of the file's memory too.
        if (f.guards()?.let { f.add(it, fingerprint, send) } != true) return@synchronized Claim.NotSaved
        foundTxs -= send.txid
        toldUnseen -= send.txid
        show(send.txid)
        // An earlier payment whose guard the user cleared may still be found, and it may be this one signed again.
        val earlier = posts[fingerprint]
        if (post != null) posts[fingerprint] = post.copy(
            posted = earlier?.posted.orEmpty() + post.posted,
            guards = earlier?.guards.orEmpty().filterNot { it.txid == send.txid } + send,
        )
        Claim.Written
    }

    /**
     * Whether the file holds [send] for [fingerprint] now, written by this call or by an earlier move that the record's save did not
     * follow, on its own or in the chain of a fee bump or cancel since. A damaged file, one that cannot take it, or another payment of that wallet in the file all leave it in the record alone.
     * A file that was damaged takes it for a wallet not cleared too, unlike a [claim]: it is an older payment, not a new one, and once it
     * settles the wallet is [DamagedGuard] again unless its user cleared that meanwhile.
     */
    fun moved(fingerprint: String, send: UnconfirmedSend): Boolean = synchronized(guardLock) {
        val f = file ?: return@synchronized false
        val guards = f.guards() ?: return@synchronized false
        when (val held = guards.lines[fingerprint]) {
            null -> f.add(guards, fingerprint, send)
            is UnconfirmedSend -> held.covers(send)
            DamagedGuard -> false
        }
    }

    /**
     * [moved] for a record the user is about to erase, which must not wait for a damage that no screen left can clear. A damaged file
     * gives way to one that still stops every wallet and also names [send], as [settle] replaces one but with no wallet cleared. A
     * "fingerprint damaged" line already stops every wallet of the key until its user clears it, so it counts as kept.
     * False only when the file cannot take the guard, or holds another payment of that key.
     */
    fun keptForErase(fingerprint: String, send: UnconfirmedSend): Boolean = synchronized(guardLock) {
        val f = file ?: return@synchronized false
        val guards = f.guards() ?: Guards(cleared = emptySet())
        when (val held = guards.lines[fingerprint]) {
            null -> f.add(guards, fingerprint, send)
            is UnconfirmedSend -> held.covers(send)
            DamagedGuard -> true
        }
    }

    /**
     * Writes [next] as the guard of [fingerprint] in place of [earlier], while the wallet's line still names [earlier]'s txid, and
     * otherwise writes nothing and says what the file holds. [next] must keep its signed transaction, name the whole chain it
     * replaces, [earlier]'s and [earlier] itself, and keep a cancel mark the chain holds, because any payment of the chain may be the
     * one that is out, and only a block settles a cancel. [posted] makes [next]'s payment from [earlier]'s, for a chain this run began. Once a
     * read found [earlier] and took its line, there is nothing left to replace, and [next] [ended] as [earlier] did. Nothing is written either once
     * one of [beside], the cleared payments that the nodes were asked about just now, is out.
     */
    fun swap(
        fingerprint: String,
        earlier: UnconfirmedSend,
        next: UnconfirmedSend,
        beside: List<Unseen> = emptyList(),
        posted: (PostedPayment) -> PostedPayment = { it.copy(txid = next.txid) },
    ): Swap = synchronized(guardLock) {
        val f = file ?: return@synchronized Swap.NotSaved
        val guards = f.guards() ?: return@synchronized Swap.Changed(DamagedGuard)
        val now = guards.of(fingerprint)
        if (now !is UnconfirmedSend || now.txid != earlier.txid) {
            if ((now as? UnconfirmedSend)?.covers(earlier) != true) foundTxs[earlier.txid]?.let {
                foundTxs[next.txid] = it
                show(next.txid)
            }
            return@synchronized Swap.Changed(now)
        }
        firstOut(beside)?.let { (_, txid) -> return@synchronized Swap.Stopped(txid) }
        val follows = next.hex != null && next.replaces == earlier.replaces + earlier.txid && (next.holdsCancel || !earlier.holdsCancel)
        if (!follows || !f.add(guards, fingerprint, next)) return@synchronized Swap.NotSaved
        posts[fingerprint]?.let { post ->
            post.posted[earlier.txid]?.let { payment ->
                posts[fingerprint] = post.copy(posted = post.posted + (next.txid to posted(payment)), guards = post.guards.map { if (it.txid == earlier.txid) next else it })
            }
        }
        Swap.Written
    }

    /**
     * Runs [post] on the signed transaction the file keeps with [guard], while the file still holds that guard for [fingerprint] with
     * its transaction, and returns what [post] returned. Null, with nothing run, when the file holds no such line. The read and the
     * mark that this transaction is being posted share one hold of the lock, and no [settle] drops the guard until [post] returns,
     * so no clear can let another payment start while these bytes may still land. In that hold too, [stopped] gives the answer instead of [post]
     * once one of [beside], the cleared payments that the nodes were asked about just now, is out.
     */
    fun <T> repost(fingerprint: String, guard: UnconfirmedSend, beside: List<Unseen> = emptyList(), stopped: (txid: String) -> T? = { null }, post: (hex: String) -> T): T? {
        val hex = synchronized(guardLock) {
            val held = lineOf(fingerprint, guard.txid)?.hex ?: return null
            firstOut(beside)?.let { (_, txid) -> return stopped(txid) }
            held.also { reposting += guard.txid }
        }
        try {
            return posting(fingerprint, guard.txid) { post(hex) }
        } finally {
            synchronized(guardLock) { reposting -= guard.txid }
        }
    }

    /**
     * Runs [post], which sends the transaction [txid], while the file still names it as the guard of [fingerprint], and returns what it returned.
     * Null, with nothing run, once the guard left. The look and the count of the post ([postsOf]) share one hold of the lock, as the look at the
     * count and the drop do in [settle]. So a post that begins while the nodes are asked keeps its guard, and one whose guard the user's clear
     * dropped first never begins.
     */
    fun <T> posting(fingerprint: String, txid: String, post: () -> T): T? {
        val begins = synchronized(guardLock) {
            (lineOf(fingerprint, txid) != null).also {
                if (it) {
                    inFlight += txid
                    begun[txid] = (begun[txid] ?: 0) + 1
                }
            }
        }
        if (!begins) return null
        try {
            return post()
        } finally {
            synchronized(guardLock) { inFlight -= txid }
        }
    }

    /** How often this process began to post a transaction of the chain of [guard], or null while it posts one, because the nodes cannot say yet what becomes of that post. For [NotKnown]. */
    fun postsOf(guard: UnconfirmedSend): Int? = synchronized(guardLock) {
        if (guard.chain.any { it in inFlight }) null else guard.chain.sumOf { begun[it] ?: 0 }
    }

    /** The guard on the line of [fingerprint] while it names [txid]. Under [guardLock]. */
    private fun lineOf(fingerprint: String, txid: String): UnconfirmedSend? = (file?.guards()?.of(fingerprint) as? UnconfirmedSend)?.takeIf { it.txid == txid }

    /**
     * Drops [guard] while the file still holds it: a payment's line while it still names that txid, so a late settle never drops a
     * newer payment's guard, and [DamagedGuard] while the wallet is not cleared of it, so a late clear never drops a file that reads again.
     * A payment the wallet's line names stays, and the damage does not come back once that payment settles. A
     * damaged file gives way to one that stays damaged for every other wallet, because one user's clear speaks for one wallet.
     * False, dropping nothing, while a [repost] of that payment runs in this process. False too when the write or the delete that
     * drops it failed, so the guard may still be on the phone and the screen says the clear could not finish.
     * With [notKnown], the user's clear, the write that drops a payment's line remembers its chain ([unseen]), unless a read found it. It drops
     * nothing, and is false, when a post of the chain began since the nodes were asked, or they were not asked about all of it.
     */
    override fun settle(fingerprint: String, guard: Unsettled, notKnown: NotKnown?): Boolean = synchronized(guardLock) {
        val f = file ?: return@synchronized true
        val guards = f.guards()
        when (guard) {
            DamagedGuard -> when {
                guards == null -> f.keep(Guards(cleared = setOf(fingerprint)))
                guards.lines[fingerprint] == DamagedGuard -> f.keep(guards.copy(lines = guards.lines - fingerprint, cleared = guards.cleared?.plus(fingerprint)))
                guards.cleared != null && fingerprint !in guards.cleared -> f.keep(guards.copy(cleared = guards.cleared + fingerprint))
                else -> true
            }
            is UnconfirmedSend -> {
                if (guard.txid in reposting) return@synchronized false
                val held = lineOf(fingerprint, guard.txid)
                if (guards == null || held == null) return@synchronized true
                // [answered] kept what the user was told of for as long as a guard stands beside it.
                val rest = guards.copy(lines = guards.lines - fingerprint)
                val left = rest.keepingUnseen { line, send -> send.txid !in toldUnseen || rest.guardBeside(line, send, own = fingerprint) }
                if (notKnown == null || guard.txid in foundTxs) return@synchronized f.keep(left)
                if (notKnown.posts != postsOf(guard) || !guard.chain.containsAll(held.chain)) return@synchronized false
                f.keep(left.counting(notKnown.atSeconds).remembering(fingerprint, guard, notKnown.atSeconds))
            }
        }
    }

    /**
     * [settle]'s memory of [guard] alone, for one that a key's record holds and the file may not ([OnboardingSession.clearUnconfirmedSend]), so it is
     * written before the record drops it. A damaged file gives way to one that still stops every wallet, as in [keptForErase]. False, with nothing
     * written, when [settle] would refuse that clear.
     */
    fun remember(fingerprint: String, guard: UnconfirmedSend, notKnown: NotKnown): Boolean = synchronized(guardLock) {
        val f = file ?: return@synchronized false
        if (guard.txid in foundTxs) return@synchronized true
        if (notKnown.posts != postsOf(guard)) return@synchronized false
        f.keep((f.guards() ?: Guards(cleared = emptySet())).counting(notKnown.atSeconds).remembering(fingerprint, guard, notKnown.atSeconds))
    }

    /**
     * What a read of [fingerprint] looks for in the history it is about to load: every payment this run posted for it that nobody was told is out,
     * its guard cleared or not, and last [guard], the one the wallet shows, which may be of an earlier run. Asked before the history loads, and
     * [postedSince] after it.
     */
    fun awaited(fingerprint: String, guard: Unsettled? = of(fingerprint)): List<UnconfirmedSend> = synchronized(guardLock) {
        val shown = listOfNotNull(guard as? UnconfirmedSend)
        posts[fingerprint]?.guards.orEmpty().filterNot { send -> shown.any { it.txid == send.txid } } + shown
    }

    /**
     * What this run posted for [fingerprint] since a read took [awaited], which the history loaded meanwhile may list already. A replacement is left
     * to the next read, because that history can be older than it and list the payment it replaced.
     */
    fun postedSince(fingerprint: String, awaited: List<UnconfirmedSend>): List<UnconfirmedSend> = synchronized(guardLock) {
        posts[fingerprint]?.guards.orEmpty().filter { it.replaces.isEmpty() && it !in awaited }
    }

    /** Keeps that a read of the chain found [txid], which settles [guard]. A second read that finds the same one changes nothing. */
    fun found(guard: UnconfirmedSend, txid: String): Unit = synchronized(guardLock) {
        keepFound(guard, txid)
        show(guard.txid)
    }

    private fun keepFound(guard: UnconfirmedSend, txid: String, cancelled: Boolean = guard.cancelledBy(txid)) {
        if (foundTxs[guard.txid]?.txid != txid) foundTxs[guard.txid] = FoundTx(txid, cancelled)
    }

    /** Takes what [foundTxs] says of the guard [txid] to [untold], which is nothing once a form [lost] the payment. Under [guardLock], after the record changed. */
    private fun show(txid: String, lost: Boolean = false) {
        val found = foundTxs[txid]?.takeUnless { lost || it.formLost }
        untold = if (found == null) untold - txid else untold + (txid to found)
    }

    /** Whether a read [found] the payment of [guard] since it was claimed, so whatever its post was answered it is out, or its cancel is. */
    fun isFound(guard: UnconfirmedSend): Boolean = synchronized(guardLock) { guard.txid in foundTxs }

    /** The transaction of the chain of [guard] that a read, or a node that was asked, [found], or null. */
    fun outTxid(guard: UnconfirmedSend): String? = synchronized(guardLock) { foundTxs[guard.txid]?.txid }

    /** The first of [cleared] that this run found out, with [outTxid], or null. A read can find one after the nodes were asked, so whatever lets a payment go asks this in the hold of [guardLock] that lets it go. */
    private fun firstOut(cleared: List<Unseen>): Pair<UnconfirmedSend, String>? = cleared.firstNotNullOfOrNull { (send) -> outTxid(send)?.let { send to it } }

    /** What a read [found] of the chain of the guard [txid] when no form lost it then, so whoever posts that guard again says where it went. */
    fun foundUntold(txid: String): FoundTx? = synchronized(guardLock) { foundTxs[txid]?.takeUnless { it.formLost } }

    /** How a post for [guard] that was answered [outcome] ended: out once a read [found] it, whatever the answer was, and [Repost.Found] when its form lost it then. */
    fun ended(guard: UnconfirmedSend, outcome: Repost): Repost = synchronized(guardLock) {
        val found = foundTxs[guard.txid]
        if (found == null) outcome else if (found.formLost) Repost.Found else Repost.Out
    }

    /** Runs [change] in one hold of the lock that every [claim] and every [letGo] takes, so what [change] read is still so when it wrote. */
    internal fun <T> step(change: () -> T): T = synchronized(guardLock) { inOneStep(change) }

    /**
     * Forgets the chain of [send] that [fingerprint] posted, because its send shows that it is out: an answer to it, to a repost of it or to its fee
     * bump said so, or its form lost it to a read. A read that judged the guard before that can end much later, when the form may hold a new
     * payment to the same recipient. A refusal and the user's clear forget nothing, because nobody was told that it is out and a read may still
     * find it. Every chain that shares a transaction with it goes too, because no two of their transactions can both be out, and so do those the
     * file remembers ([unseen]), whichever line they are on. The file keeps one while the guard of another payment stands that would go out
     * beside it ([Guards.guardBeside]), because that one posted again pays twice, told or not ([unseenBeside]), and [settle] drops it with that
     * guard. No new payment stops for one kept so ([stopsNext]).
     */
    fun answered(fingerprint: String, send: UnconfirmedSend): Unit = synchronized(guardLock) {
        val guards = file?.guards()
        val left = guards?.keepingUnseen { line, cleared -> !cleared.sharesWith(send) || guards.guardBeside(line, cleared, own = fingerprint) }
        if (left != null && left != guards) file.keep(left)
        // It may be a transaction that only the chain of [send] names.
        val out = foundTxs[send.txid] ?: FoundTx(send.txid, send.cancelledBy(send.txid))
        for (kept in left?.unseen.orEmpty().values.flatten()) if (kept.sharesWith(send)) {
            keepFound(kept, out.txid, out.cancelled)
            toldUnseen += kept.txid
        }
        val post = posts[fingerprint] ?: return@synchronized
        val gone = post.guards.filter { it.sharesWith(send) }
        posts[fingerprint] = post.copy(posted = post.posted - gone.flatMap { it.chain }.toSet(), guards = post.guards - gone.toSet())
    }

    /** From now on a read that finds a payment this run posted for [fingerprint] with no answer tells [form] and [onFound], those of the send on screen, in place of the send that posted it. */
    fun follow(fingerprint: String, form: SendDraft, onFound: (PostedPayment, formLost: Boolean) -> Unit): Unit = synchronized(guardLock) {
        posts[fingerprint]?.let { posts[fingerprint] = it.copy(form = form, onFound = onFound) }
    }

    /**
     * Drops [guard] from the file as [settle] does, and in the same step runs [forget], in which a wallet drops from its own state what it shows
     * because of it. When a read [found] the payment, with [txid] now or earlier, its form loses it in that step too, which [forget] is told, so
     * no screen ever shows the guard gone with the paid payment still in the form, and no [claim] comes between. False, with nothing run, while
     * the file keeps the guard. Tells nothing while the file names a replacement of that payment, because the guard has not left then. A form that
     * lost the payment is told once, because a second read that ends later may meet a new payment in it. One that holds another payment, or names
     * another found one, is told nothing, so the next reads go on looking, and a [claim] tells it when it asks for that payment again.
     * [notKnown] and [form] are the user's clear's: what the nodes said, which [settle] asks for, and the form on the screen. What a payment of
     * an earlier run paid, this one cannot know, so once it is out [form] loses whatever it holds ([SendDraft.takeEarlier]).
     */
    fun letGo(
        fingerprint: String,
        guard: Unsettled,
        txid: String? = null,
        notKnown: NotKnown? = null,
        form: SendDraft? = null,
        forget: (formLost: Boolean) -> Unit = {},
    ): Boolean = synchronized(guardLock) {
        val send = guard as? UnconfirmedSend
        // Screens hear of it below, in the step that drops the guard or empties the form.
        if (send != null && txid != null) keepFound(send, txid)
        if (!settle(fingerprint, guard, notKnown)) {
            if (send != null) show(send.txid)
            return@synchronized false
        }
        val waits = send != null && (file?.guards()?.of(fingerprint) as? UnconfirmedSend)?.covers(send) == true
        val post = posts[fingerprint]
        val found = send?.takeUnless { waits }?.let { foundTxs[it.txid] }
        val payment = found?.let { post?.posted?.get(it.txid) }
        if (send == null || post == null || payment == null) {
            val told = form != null && send != null && found != null && !found.formLost
            inOneStep {
                if (told) form.takeEarlier(found.txid, found.cancelled)
                forget(told)
                if (send != null) show(send.txid, lost = told)
            }
            if (told) {
                foundTxs[send.txid] = found.copy(formLost = true)
                answered(fingerprint, send)
            }
            return@synchronized true
        }
        val formLost = inOneStep {
            post.form.takeFound(payment).also {
                forget(it)
                post.onFound(payment, it)
                show(send.txid, lost = it)
            }
        }
        foundTxs[send.txid] = found.copy(formLost = formLost)
        if (formLost) answered(fingerprint, send)
        true
    }

    /**
     * A node knows [txid] of the chain of [send], which the user cleared, so [next], the payment that [form] asks for and that is signed for the
     * wallet [fingerprint], must not go. In one step [form] loses it, as the payment this run posted when it is that one, else as another that the
     * user must read of first ([SendDraft.takeEarlier]), and [forget] lets the signed payment go. The chain was told so and is forgotten, so the
     * next payment goes. Tells nothing when a read took [next] off [form] meanwhile.
     */
    fun tell(fingerprint: String, send: UnconfirmedSend, txid: String, next: PostedPayment, form: SendDraft, forget: () -> Unit): Unit = synchronized(guardLock) {
        if (!form.holds(next.request)) return@synchronized
        val payment = posts[fingerprint]?.posted?.get(txid)
        val found = FoundTx(txid, send.cancelledBy(txid), formLost = true)
        foundTxs[send.txid] = found
        inOneStep {
            if (payment == null || !form.takeFound(payment)) form.takeEarlier(txid, found.cancelled, next)
            forget()
            show(send.txid)
        }
        answered(fingerprint, send)
    }
}

/** One lock for every [PendingPayments] in the process, because they all share the one file. */
private val guardLock = SynchronizedObject()

/** The txids whose [PendingPayments.repost] runs now, once per run. Read and written only under [guardLock], as [inFlight] and [begun]. */
private val reposting = mutableListOf<String>()

/** The txids that this process posts now, a first post or a repost, once per post ([PendingPayments.posting]). */
private val inFlight = mutableListOf<String>()

/** By txid, how often this process began to post it. */
private val begun = mutableMapOf<String, Int>()

/** How long a payment the user cleared stops a new one: as long as Bitcoin Core keeps an unconfirmed transaction, 336 hours. */
private const val UNSEEN_SECONDS = 14 * 24 * 3600L

private val FINGERPRINT = Regex("[0-9a-f]{8}")
private val TXID = Regex("(?:[0-9a-f]{64})?")
private val REPLACED = Regex("[0-9a-f]{64}")
private const val CANCEL_MARK = "cancel"
private const val DAMAGED_MARK = "damaged"
private const val CLEARED_MARK = "cleared"
private const val UNSEEN_MARK = "unseen"
private const val EVERY_WALLET = "*"

/**
 * What a guard file that reads holds: each wallet's own line, and in a file that replaced a damaged one the wallets whose user [cleared]
 * the damage. [cleared] is null in a file that was never damaged. [unseen] is, by wallet and never empty for one, the payments its user cleared
 * ([PendingPayments.unseen]), without their bytes.
 */
private data class Guards(val lines: Map<String, Unsettled> = emptyMap(), val cleared: Set<String>? = null, val unseen: Map<String, List<UnconfirmedSend>> = emptyMap()) {
    fun of(fingerprint: String): Unsettled? = lines[fingerprint] ?: DamagedGuard.takeIf { cleared != null && fingerprint !in cleared }

    fun keepingUnseen(keep: (line: String, send: UnconfirmedSend) -> Boolean): Guards =
        copy(unseen = unseen.mapValues { (line, sends) -> sends.filter { keep(line, it) } }.filterValues { it.isNotEmpty() })

    /**
     * Whether the guard of another payment stands whose bytes would go out beside [send], a cleared payment on [line], if they went again. On
     * [own], the line of one wallet, only that wallet's guard would. Any other line may be a whole key's ([OneKeyGuard]), and the file does not
     * say which guards are of the wallets of that key, so there every guard counts.
     */
    fun guardBeside(line: String, send: UnconfirmedSend, own: String? = null): Boolean =
        (if (line == own) listOf(lines[line]) else lines.values).any { it is UnconfirmedSend && !it.sharesWith(send) }

    /**
     * These guards with the chain of [send], cleared at [nowSeconds], remembered for [fingerprint], in place of those whose every transaction it
     * names. It counts from the clear, because each repost before that began the 14 days of a node again.
     */
    fun remembering(fingerprint: String, send: UnconfirmedSend, nowSeconds: Long): Guards {
        val others = unseen[fingerprint].orEmpty().filterNot { send.chain.containsAll(it.chain) }
        return copy(unseen = unseen + (fingerprint to others + send.copy(hex = null, sinceSeconds = maxOf(send.sinceSeconds, nowSeconds))))
    }
}

/** The guards the file holds, or null when it is damaged: there but unreadable, or holding text [encode] never writes. */
private fun PlainFile.guards(): Guards? = read()?.let(::decode)

/** Writes [guards] as the whole file, or deletes it when it would say nothing. */
private fun PlainFile.keep(guards: Guards): Boolean = if (guards == Guards()) delete() else write(encode(guards))

/**
 * Whether [encode] writes this guard so that [decode] reads it back the same. That needs the txid's shape, bytes that are its own
 * transaction, and the payments it replaces and the cancel mark only beside those bytes, each replaced txid once and none the guard's own.
 */
private fun UnconfirmedSend.writable(): Boolean =
    TXID.matches(txid) && (hex == null || txidOf(hex) == txid) &&
        (replaces.isEmpty() || hex != null && replaces.all(REPLACED::matches) && replaces.toSet().size == replaces.size && txid !in replaces) &&
        cancelsFit()

/** Whether [UnconfirmedSend.beforeCancel] fits the chain of this guard: at least one payment comes before the first cancel, and the last transaction is one. */
private fun UnconfirmedSend.cancelsFit(): Boolean = !holdsCancel || beforeCancel.first in 1..beforeCancel.last && beforeCancel.last <= replaces.size

/** Every transaction of this guard's chain, oldest first, of which at most one can be out. */
internal val UnconfirmedSend.chain: List<String> get() = replaces + txid

/** Whether one transaction is in both chains, so that no two of all their transactions can both be out. */
private fun UnconfirmedSend.sharesWith(send: UnconfirmedSend): Boolean = chain.any { it in send.chain }

/**
 * Whether [txid] of this guard's chain is known to be a cancel. One that an older build did not tell from a payment ([UnconfirmedSend.beforeCancel])
 * is not, because no text says yet that nobody knows (open item 119).
 */
private fun UnconfirmedSend.cancelledBy(txid: String): Boolean = holdsCancel && chain.indexOf(txid) >= beforeCancel.last

/** The guard of [prepared], which replaces the payment of this one as a [kind] of it and is posted at [nowSeconds]. */
internal fun UnconfirmedSend.replacedBy(prepared: PreparedSend, kind: Replacement, nowSeconds: Long): UnconfirmedSend {
    val next = UnconfirmedSend(prepared.txid, nowSeconds, prepared.hex, chain, holdsCancel || kind == Replacement.Cancel)
    return when {
        holdsCancel -> next.copy(beforeCancel = beforeCancel)
        next.holdsCancel -> next.copy(beforeCancel = chain.size..chain.size)
        else -> next
    }
}

/** Whether this guard stops what [send]'s would: it is the same payment, or a later one of its chain. */
private fun UnconfirmedSend.covers(send: UnconfirmedSend): Boolean = txid == send.txid || send.txid in replaces

private fun encode(guards: Guards): String {
    val damage = guards.cleared?.let { cleared -> listOf(listOf(EVERY_WALLET, DAMAGED_MARK)) + cleared.map { listOf(it, CLEARED_MARK) } }.orEmpty()
    val lines = guards.lines.map { (fingerprint, guard) ->
        listOf(fingerprint) + when (guard) {
            DamagedGuard -> listOf(DAMAGED_MARK)
            is UnconfirmedSend -> listOfNotNull(guard.txid, "${guard.sinceSeconds}", guard.hex, guard.replaces.joinToString(",").ifEmpty { null }) + guard.cancelFields()
        }
    }
    val unseen = guards.unseen.flatMap { (fingerprint, sends) ->
        sends.map { listOf(fingerprint, UNSEEN_MARK, "${it.sinceSeconds}", it.chain.joinToString(",")) + it.cancelFields() }
    }
    return (damage + lines + unseen).joinToString("") { it.joinToString(" ") + "\n" }
}

/** What ends the line of a chain that holds a cancel: the mark, and how many transactions come before the first cancel unless that is what the mark alone says. */
private fun UnconfirmedSend.cancelFields(): List<String> = when {
    !holdsCancel -> emptyList()
    beforeCancel == 1..replaces.size -> listOf(CANCEL_MARK)
    else -> listOf(CANCEL_MARK, beforeCancel.run { if (first == last) "$first" else "$first-$last" })
}

/** This guard with the cancels that [fields], the end of its line, say, or null when [cancelFields] never writes them. */
private fun UnconfirmedSend.withCancels(fields: List<String>): UnconfirmedSend? {
    if (fields.isEmpty()) return this
    val marked = copy(holdsCancel = true)
    val counts = fields.getOrNull(1)?.split('-')?.map { it.toIntOrNull() ?: return null }
    val send = if (counts == null) marked else marked.copy(beforeCancel = counts.first()..counts.last())
    return send.takeIf { it.cancelsFit() && it.cancelFields() == fields }
}

/** The guards [text] holds, or null when it is anything [encode] never writes. */
private fun decode(text: String): Guards? {
    if (text.isNotEmpty() && !text.endsWith('\n')) return null
    val lines = text.split('\n').dropLast(1)
    val wasDamaged = lines.firstOrNull() == "$EVERY_WALLET $DAMAGED_MARK"
    val cleared = LinkedHashSet<String>()
    val guards = LinkedHashMap<String, Unsettled>()
    val unseen = LinkedHashMap<String, List<UnconfirmedSend>>()
    for (line in if (wasDamaged) lines.drop(1) else lines) {
        val fields = line.split(' ')
        if (!FINGERPRINT.matches(fields[0])) return null
        if (fields.size == 2 && fields[1] == CLEARED_MARK) {
            if (!wasDamaged || !cleared.add(fields[0])) return null
            continue
        }
        if (fields.size > 1 && fields[1] == UNSEEN_MARK) {
            val send = unseenIn(fields) ?: return null
            val others = unseen[fields[0]].orEmpty()
            if (others.any { it.chain == send.chain }) return null
            unseen[fields[0]] = others + send
            continue
        }
        if (fields[0] in guards) return null
        if (fields.size == 2 && fields[1] == DAMAGED_MARK) {
            guards[fields[0]] = DamagedGuard
            continue
        }
        val since = fields.getOrNull(2)?.toLongOrNull()
        if (since == null) return null
        val send = UnconfirmedSend(fields[1], since, fields.getOrNull(3), fields.getOrNull(4)?.split(',').orEmpty()).withCancels(fields.drop(5)) ?: return null
        // Bytes that are not the line's own transaction could be another payment, so the file is damaged rather than trusted.
        if (!send.writable()) return null
        guards[fields[0]] = send
    }
    return Guards(guards, cleared.takeIf { wasDamaged }, unseen)
}

/** The cleared payment that the [fields] of its line name, or null when [encode] never writes them. A chain that holds a cancel holds the payment it cancels too. */
private fun unseenIn(fields: List<String>): UnconfirmedSend? {
    val since = fields.getOrNull(2)?.toLongOrNull()
    if (fields.size < 4 || since == null) return null
    val chain = fields[3].split(',')
    if (!chain.all(REPLACED::matches) || chain.toSet().size != chain.size) return null
    return UnconfirmedSend(chain.last(), since, replaces = chain.dropLast(1)).withCancels(fields.drop(4))
}

/**
 * The txid of the transaction [hex] encodes, which is the double SHA-256 of it without the segwit marker, flag and witnesses, in
 * the reversed byte order explorers print. Null when [hex] is not lowercase hex of exactly one transaction.
 */
internal fun txidOf(hex: String): String? {
    if (hex.isEmpty() || hex.length % 2 != 0 || hex.any { it !in '0'..'9' && it !in 'a'..'f' }) return null
    val tx = ByteArray(hex.length / 2) { hex.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
    var at = 4
    fun byte(): Int = tx[at++].toInt() and 0xff
    // A count or a length, which can never be more than the bytes left, so a huge one ends the parse instead of the loop.
    fun count(): Int {
        val first = byte()
        val width = when (first) {
            0xfd -> 2
            0xfe -> 4
            0xff -> 8
            else -> return first
        }
        val value = (0 until width).fold(0L) { n, i -> n or (byte().toLong() shl (8 * i)) }
        require(value in 0..(tx.size - at).toLong())
        return value.toInt()
    }
    fun skip(n: Int) {
        require(n in 0..(tx.size - at))
        at += n
    }
    return try {
        val segwit = tx[4] == 0.toByte() && tx[5] == 1.toByte()
        if (segwit) at = 6
        val body = at
        val inputs = count()
        repeat(inputs) {
            skip(36)
            skip(count())
            skip(4)
        }
        repeat(count()) {
            skip(8)
            skip(count())
        }
        val bodyEnd = at
        if (segwit) repeat(inputs) { repeat(count()) { skip(count()) } }
        skip(4)
        if (at != tx.size) return null
        val stripped = tx.copyOfRange(0, 4) + tx.copyOfRange(body, bodyEnd) + tx.copyOfRange(at - 4, at)
        sha256(sha256(stripped)).reversedArray().joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    } catch (e: Exception) {
        null
    }
}

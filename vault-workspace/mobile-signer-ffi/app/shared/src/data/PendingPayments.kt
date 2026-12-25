package com.mebit.app.data

import com.mebit.app.PlainFile
import com.mebit.app.sha256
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
}

/** How a [PendingPayments.swap] ended. */
sealed interface Swap {
    /** The phone holds the replacement as the wallet's guard now, in place of the payment it replaces, so it may be posted. */
    data object Written : Swap

    /** The wallet's line no longer names the payment the replacement replaces, so nothing is written. [now] is what the file holds instead, which is another payment's guard, null when the guard is gone, or [DamagedGuard]. */
    class Changed(val now: Unsettled?) : Swap

    /** There is no file, the write failed, or the replacement is not the next line of that payment's chain, so it must not go. */
    data object NotSaved : Swap
}

/**
 * What the send that posted a payment leaves for a read that finds it later: [chain], by txid each transaction this run posted that may be the
 * one that is out, and [onFound], which takes the one found off that send's form and changes only state ([inOneStep]).
 */
class PostedSend private constructor(internal val chain: Map<String, PostedPayment>, internal val onFound: (PostedPayment) -> Unit) {
    constructor(payment: PostedPayment, onFound: (PostedPayment) -> Unit) : this(mapOf(payment.txid to payment), onFound)

    /** This, with [next] as another transaction of the chain. */
    internal fun and(next: PostedPayment) = PostedSend(chain + (next.txid to next), onFound)
}

/**
 * The pay-twice guards on this phone: for each wallet, the payment that may be out. A key is 8 hex: a one-key wallet's guardKey, or the
 * master fingerprint that a build before [SingleSigRecord] used, which stops every one-key wallet of that key ([OneKeyGuard]). They live in [file], a
 * plain file in app storage that no backup copies, not in the secure store, so a phone that cannot keep a secret still keeps its
 * guard. The file holds no key, address or amount in the clear, only txids, times, and the signed transaction of a guard written
 * since that kept it, which the chain makes public once a payment is out and which leaves with its line.
 * Every call holds one lock for the whole process, so two live instances of one wallet never both find no guard and both post.
 * With no [file] there is nowhere to keep a guard, so every claim is [Claim.NotSaved].
 * A guard leaves because its payment is out or because it is not, and the file says neither. Why one left is kept in memory only: that a read
 * of the chain [found] it, which [letGo] tells the send that posted it in this run.
 *
 * The file holds one line per wallet, "fingerprint txid seconds" or "fingerprint txid seconds hex", and a newline, the txid empty or
 * 64 lowercase hex, and the hex a transaction whose txid is the line's ([txidOf]). A replacement's line ([swap]) adds the txids it
 * replaces, "fingerprint txid seconds hex replaced,replaced", each 64 lowercase hex, distinct and not the line's own, and "cancel"
 * after them once its chain holds a cancel. A file that cannot be read, or holds anything else, is damaged. It may hide any
 * wallet's guard, so it is [DamagedGuard] for every wallet, refuses every claim, and only a user's clear ([settle]) or a
 * forget of a key that names an older payment ([keptForErase]) replaces it. One user's clear speaks for one wallet, and the lost guard may be of a wallet deleted since, which no list on the phone names. So
 * the new file starts with "* damaged", which is [DamagedGuard] for every wallet but those with a "fingerprint cleared" line, a wallet
 * made or imported later included. It stays for good, because nothing can say which guards were lost. "fingerprint damaged" is what an
 * earlier build wrote for each wallet it knew of. A build before "* damaged" reads the file as damaged, which refuses every claim.
 * Only a wallet's own settle deletes its guard, never a forget of the wallet, so the same words imported again still refuse until
 * that payment settles.
 */
class PendingPayments internal constructor(private val file: PlainFile?) : KeyGuards {
    /** By wallet, the last payment this run posted. Read and written only under [guardLock], as [foundTxids]. */
    private val posts = mutableMapOf<String, PostedSend>()

    /** By a guard's txid, the transaction of its chain that a read found out. */
    private val foundTxids = mutableMapOf<String, String>()

    /** The guard of the wallet [fingerprint]: null when it has none or there is no [file], and [DamagedGuard] while the file is damaged, or was and this wallet is not cleared. */
    override fun of(fingerprint: String): Unsettled? = synchronized(guardLock) {
        val f = file ?: return@synchronized null
        val guards = f.guards() ?: return@synchronized DamagedGuard
        guards.of(fingerprint)
    }

    /** Writes [send] as the guard of [fingerprint], unless that wallet already has one, or the file is damaged or cannot take it. [post] is what [letGo] tells once a read [found] it. */
    fun claim(fingerprint: String, send: UnconfirmedSend, post: PostedSend? = null): Claim = synchronized(guardLock) {
        val f = file ?: return@synchronized Claim.NotSaved
        val guards = f.guards() ?: return@synchronized Claim.Damaged
        guards.of(fingerprint)?.let { return@synchronized if (it is UnconfirmedSend) Claim.Taken(it) else Claim.Damaged }
        if (!f.add(guards, fingerprint, send)) return@synchronized Claim.NotSaved
        foundTxids -= send.txid
        if (post == null) posts -= fingerprint else posts[fingerprint] = post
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
     * one that is out, and only a block settles a cancel. [posted] makes [next]'s payment from [earlier]'s, for a chain this run began.
     */
    fun swap(fingerprint: String, earlier: UnconfirmedSend, next: UnconfirmedSend, posted: (PostedPayment) -> PostedPayment = { it.copy(txid = next.txid) }): Swap = synchronized(guardLock) {
        val f = file ?: return@synchronized Swap.NotSaved
        val guards = f.guards() ?: return@synchronized Swap.Changed(DamagedGuard)
        val now = guards.of(fingerprint)
        if (now !is UnconfirmedSend || now.txid != earlier.txid) return@synchronized Swap.Changed(now)
        val follows = next.hex != null && next.replaces == earlier.replaces + earlier.txid && (next.holdsCancel || !earlier.holdsCancel)
        if (!follows || !next.writable() || !f.write(encode(guards.copy(lines = guards.lines + (fingerprint to next))))) return@synchronized Swap.NotSaved
        posts[fingerprint]?.let { post -> post.chain[earlier.txid]?.let { posts[fingerprint] = post.and(posted(it)) } }
        Swap.Written
    }

    /**
     * Runs [post] on the signed transaction the file keeps with [guard], while the file still holds that guard for [fingerprint] with
     * its transaction, and returns what [post] returned. Null, with nothing run, when the file holds no such line. The read and the
     * mark that this transaction is being posted share one hold of the lock, and no [settle] drops the guard until [post] returns,
     * so no clear can let another payment start while these bytes may still land.
     */
    fun <T> repost(fingerprint: String, guard: UnconfirmedSend, post: (hex: String) -> T): T? {
        val hex = synchronized(guardLock) {
            (file?.guards()?.of(fingerprint) as? UnconfirmedSend)?.takeIf { it.txid == guard.txid }?.hex?.also { reposting += guard.txid }
        } ?: return null
        try {
            return post(hex)
        } finally {
            synchronized(guardLock) { reposting -= guard.txid }
        }
    }

    /**
     * Drops [guard] while the file still holds it: a payment's line while it still names that txid, so a late settle never drops a
     * newer payment's guard, and [DamagedGuard] while the wallet is not cleared of it, so a late clear never drops a file that reads again.
     * A payment the wallet's line names stays, and the damage does not come back once that payment settles. A
     * damaged file gives way to one that stays damaged for every other wallet, because one user's clear speaks for one wallet.
     * False, dropping nothing, while a [repost] of that payment runs in this process. False too when the write or the delete that
     * drops it failed, so the guard may still be on the phone and the screen says the clear could not finish.
     */
    override fun settle(fingerprint: String, guard: Unsettled): Boolean = synchronized(guardLock) {
        val f = file ?: return@synchronized true
        val guards = f.guards()
        when (guard) {
            DamagedGuard -> when {
                guards == null -> f.keep(Guards(cleared = setOf(fingerprint)))
                guards.lines[fingerprint] == DamagedGuard -> f.keep(Guards(guards.lines - fingerprint, guards.cleared?.plus(fingerprint)))
                guards.cleared != null && fingerprint !in guards.cleared -> f.keep(guards.copy(cleared = guards.cleared + fingerprint))
                else -> true
            }
            is UnconfirmedSend -> {
                if (guard.txid in reposting) return@synchronized false
                if (guards == null || (guards.of(fingerprint) as? UnconfirmedSend)?.txid != guard.txid) return@synchronized true
                f.keep(guards.copy(lines = guards.lines - fingerprint))
            }
        }
    }

    /** Keeps that a read of the chain found [txid], which settles [guard]. Before the [settle] of it, so whoever finds the guard gone after that can ask [isFound] why. */
    fun found(guard: UnconfirmedSend, txid: String): Unit = synchronized(guardLock) { foundTxids[guard.txid] = txid }

    /** Whether a read [found] the payment of [guard] since it was claimed, so whatever its post was answered it is out, or its cancel is. */
    fun isFound(guard: UnconfirmedSend): Boolean = synchronized(guardLock) { guard.txid in foundTxids }

    /**
     * Forgets the post of [send], because an answer to it, to a repost of it or to its fee bump says it is out and its send shows so, unless
     * [fingerprint] posted another since. A read that judged the guard before that can end much later, when the form may hold a new payment to
     * the same recipient. A refusal and the user's clear keep the post, because nobody was told that it is out and a read may still find it.
     */
    fun answered(fingerprint: String, send: UnconfirmedSend): Unit = synchronized(guardLock) {
        if (posts[fingerprint]?.chain?.containsKey(send.txid) == true) posts -= fingerprint
    }

    /**
     * Runs [forget], in which a wallet drops [guard] from its own state after [settle], and in the same step tells the send that posted it when
     * a read [found] it ([PostedSend.onFound]). So no screen ever shows the guard gone with the paid payment still in the form. Tells nothing
     * while the file still names that payment or a replacement of it, because the guard has not left then. Tells it once: a second read that
     * ends later may meet a new payment in the form.
     */
    fun letGo(fingerprint: String, guard: Unsettled, forget: () -> Unit = {}) {
        val (post, payment) = synchronized(guardLock) {
            val waits = guard is UnconfirmedSend && (file?.guards()?.of(fingerprint) as? UnconfirmedSend)?.covers(guard) == true
            val post = posts[fingerprint]
            post to (guard as? UnconfirmedSend)?.takeUnless { waits }?.let { foundTxids[it.txid] }?.let { post?.chain?.get(it) }
        }
        inOneStep {
            forget()
            if (payment != null) post?.onFound?.invoke(payment)
        }
        // After the step, so a second caller in the same moment never drops the guard ahead of the form.
        if (payment != null) synchronized(guardLock) { if (posts[fingerprint] === post) posts -= fingerprint }
    }
}

/** One lock for every [PendingPayments] in the process, because they all share the one file. */
private val guardLock = SynchronizedObject()

/** The txids whose [PendingPayments.repost] runs now, once per run. Read and written only under [guardLock]. */
private val reposting = mutableListOf<String>()

private val FINGERPRINT = Regex("[0-9a-f]{8}")
private val TXID = Regex("(?:[0-9a-f]{64})?")
private val REPLACED = Regex("[0-9a-f]{64}")
private const val CANCEL_MARK = "cancel"
private const val DAMAGED_MARK = "damaged"
private const val CLEARED_MARK = "cleared"
private const val EVERY_WALLET = "*"

/**
 * What a guard file that reads holds: each wallet's own line, and in a file that replaced a damaged one the wallets whose user [cleared]
 * the damage. [cleared] is null in a file that was never damaged.
 */
private data class Guards(val lines: Map<String, Unsettled> = emptyMap(), val cleared: Set<String>? = null) {
    fun of(fingerprint: String): Unsettled? = lines[fingerprint] ?: DamagedGuard.takeIf { cleared != null && fingerprint !in cleared }
}

/** The guards the file holds, or null when it is damaged: there but unreadable, or holding text [encode] never writes. */
private fun PlainFile.guards(): Guards? = read()?.let(::decode)

/** Writes [guards] as the whole file, or deletes it when it would say nothing. */
private fun PlainFile.keep(guards: Guards): Boolean = if (guards == Guards()) delete() else write(encode(guards))

/** Writes [guards] with [send] as the line of [fingerprint]. False when the file cannot hold it or the write failed. */
private fun PlainFile.add(guards: Guards, fingerprint: String, send: UnconfirmedSend): Boolean =
    FINGERPRINT.matches(fingerprint) && send.writable() && write(encode(guards.copy(lines = guards.lines + (fingerprint to send))))

/**
 * Whether [encode] writes this guard so that [decode] reads it back the same. That needs the txid's shape, bytes that are its own
 * transaction, and the payments it replaces and the cancel mark only beside those bytes, each replaced txid once and none the guard's own.
 */
private fun UnconfirmedSend.writable(): Boolean =
    TXID.matches(txid) && (hex == null || txidOf(hex) == txid) &&
        (replaces.isEmpty() || hex != null && replaces.all(REPLACED::matches) && replaces.toSet().size == replaces.size && txid !in replaces) &&
        (!holdsCancel || replaces.isNotEmpty())

/** Whether this guard stops what [send]'s would: it is the same payment, or a later one of its chain. */
private fun UnconfirmedSend.covers(send: UnconfirmedSend): Boolean = txid == send.txid || send.txid in replaces

private fun encode(guards: Guards): String {
    val damage = guards.cleared?.let { cleared -> listOf(listOf(EVERY_WALLET, DAMAGED_MARK)) + cleared.map { listOf(it, CLEARED_MARK) } }.orEmpty()
    val lines = guards.lines.map { (fingerprint, guard) ->
        listOf(fingerprint) + when (guard) {
            DamagedGuard -> listOf(DAMAGED_MARK)
            is UnconfirmedSend -> listOfNotNull(guard.txid, "${guard.sinceSeconds}", guard.hex, guard.replaces.joinToString(",").ifEmpty { null }, CANCEL_MARK.takeIf { guard.holdsCancel })
        }
    }
    return (damage + lines).joinToString("") { it.joinToString(" ") + "\n" }
}

/** The guards [text] holds, or null when it is anything [encode] never writes. */
private fun decode(text: String): Guards? {
    if (text.isNotEmpty() && !text.endsWith('\n')) return null
    val lines = text.split('\n').dropLast(1)
    val wasDamaged = lines.firstOrNull() == "$EVERY_WALLET $DAMAGED_MARK"
    val cleared = LinkedHashSet<String>()
    val guards = LinkedHashMap<String, Unsettled>()
    for (line in if (wasDamaged) lines.drop(1) else lines) {
        val fields = line.split(' ')
        if (!FINGERPRINT.matches(fields[0])) return null
        if (fields.size == 2 && fields[1] == CLEARED_MARK) {
            if (!wasDamaged || !cleared.add(fields[0])) return null
            continue
        }
        if (fields[0] in guards) return null
        if (fields.size == 2 && fields[1] == DAMAGED_MARK) {
            guards[fields[0]] = DamagedGuard
            continue
        }
        val since = fields.getOrNull(2)?.toLongOrNull()
        if (fields.size !in 3..6 || since == null) return null
        if (fields.size == 6 && fields[5] != CANCEL_MARK) return null
        val send = UnconfirmedSend(fields[1], since, fields.getOrNull(3), fields.getOrNull(4)?.split(',').orEmpty(), holdsCancel = fields.size == 6)
        // Bytes that are not the line's own transaction could be another payment, so the file is damaged rather than trusted.
        if (!send.writable()) return null
        guards[fields[0]] = send
    }
    return Guards(guards, cleared.takeIf { wasDamaged })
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

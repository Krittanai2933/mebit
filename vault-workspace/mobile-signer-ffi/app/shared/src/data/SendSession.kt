package com.mebit.app.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.FeeTiers
import com.mebit.ffi.signer.HotScan
import com.mebit.ffi.signer.HotTxDetail
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.PreparedSend
import com.mebit.ffi.signer.QuotedSend
import com.mebit.ffi.signer.hotTypicalVsize

/** What the wallet is. A real key is only ever [Live] or [Unavailable] once its first read ends. */
enum class WalletMode {
    /** Nothing read yet. Screens show it as loading. */
    Demo,

    /** A real key whose snapshot loaded. The balance and the address came from the chain. */
    Live,

    /** A real key whose snapshot failed. The balance is unknown and the address is derived from the key offline. */
    Unavailable,
}

/** A payment the core signed that nothing has posted: what [PhoneSingleSigChain.prepare] holds until [PhoneSingleSigChain.post] sends it or [PhoneSingleSigChain.dropHeldSend] lets it go. [network] is the one it was signed for, so it cannot go anywhere else, and [request] what it was signed for, so it cannot go for a form that asks for something else. */
data class HeldSend(val prepared: PreparedSend, val network: KeyNetwork, val request: SendRequest)

/** A [kind] replacement of the guard [replaces] that the core signed and nothing has posted. [PhoneSingleSigChain.prepareReplacement] holds it until [PhoneSingleSigChain.postReplacement] sends it or [PhoneSingleSigChain.dropHeldReplacement] lets it go. [network] is the one it was signed for, and [rateSatVb] the rate it was asked for. */
data class HeldReplacement(val prepared: PreparedSend, val network: KeyNetwork, val replaces: UnconfirmedSend, val kind: Replacement, val rateSatVb: Long)

/** What replaces a payment of unknown outcome. Each spends every coin of the payment it replaces, so at most one of them can confirm. */
enum class Replacement {
    /** The same destination and amount at a higher fee. */
    FeeBump,

    /** Every coin back to this wallet, at a higher fee. Only a block settles it, because until then the payment it cancels may confirm. */
    Cancel,
}

/** How a [PhoneSingleSigChain.repost] or a [PhoneSingleSigChain.postReplacement] ended. Only [Out] and [Found] drop the guard, and [Out] not one whose chain holds a cancel that no block holds yet. */
sealed interface Repost {
    /** The payment is out: the node took the bytes or answered that it already has them, or a read found it and no form lost it then. So whoever posted it empties the form. */
    data object Out : Repost

    /** A read of the chain found the payment, or another of its chain, meanwhile, and took it off the form that asked for it, whatever this post was answered. [SendDraft.found] names it, and what the form holds now was typed since. */
    data object Found : Repost

    /** The answer was lost again and the explorer does not list the txid. */
    data object Unknown : Repost

    /** The node refused the bytes. The payment may have confirmed already, or another transaction may have spent its coins. */
    data object Refused : Repost

    /** Nothing was posted, because a payment that the user cleared is out, or may be, and beside it this one could pay twice ([repostStops]). [line] says which, and [txid] is that payment once a node knows it. */
    data class Stopped(val line: String, val txid: String? = null) : Repost

    /** Anything else, nothing posted included. */
    data object Failed : Repost
}

/** How old a guard must be, by the phone clock, before the screen offers the control that clears it. */
const val UNCONFIRMED_CLEAR_OFFER_SECONDS = 120L

/**
 * Whether to offer the clear control for a guard set at [sinceSeconds] when the clock reads [nowSeconds]. The clock decides only
 * the offer, never a clear: a clock moved forward shows the control early, and one moved back would hide it for as long as it was
 * moved, so a negative age shows it too.
 */
fun offersUnconfirmedClear(sinceSeconds: Long, nowSeconds: Long): Boolean = (nowSeconds - sinceSeconds).let { it >= UNCONFIRMED_CLEAR_OFFER_SECONDS || it < 0 }

/**
 * The Thai line for an error a hot_* or wallet_* call threw, matched on the Rust message's prefix or shape, so no English reaches a screen.
 * Each row names the Rust text it answers. `esplora post:` is the node's refusal with its reason, not a network failure.
 */
fun sendErrorThai(message: String?): String {
    // The bindings print every Rust refusal as "invalid PSBT json: {text}", so the rows below match the text after it.
    val m = message.orEmpty().removePrefix("invalid PSBT json: ")
    // The floor depends on the output's script, so the line takes it from the Rust text and keeps no copy of the floors.
    val floor = Regex("""network's (\d+) sat dust floor""").find(m)?.groupValues?.get(1)
    return when {
        m.startsWith("amount ") && floor != null -> "เครือข่ายไม่รับยอดส่งที่ต่ำกว่า $floor sat สำหรับที่อยู่ปลายทางนี้"
        m.startsWith("insufficient funds") -> "ยอดที่ยืนยันแล้วไม่พอ รอให้เงินที่เพิ่งได้รับยืนยันก่อน"
        // hot_prepare_send_at_rate, hot_prepare_send_all and, after "replace: ", hot_prepare_fee_bump: the coins need more than the network's 100,000 vB in one transaction.
        m.removePrefix("replace: ").startsWith("too many coins") -> "ต้องรวมเหรียญเกินขนาดที่เครือข่ายรับในธุรกรรมเดียว (100,000 vB) ส่งจำนวนที่น้อยลง"
        // hot_prepare_send_all: the balance less the real fee would be below the destination's floor.
        m.startsWith("the whole balance ") && floor != null -> "ยอดทั้งหมดหลังหักค่าธรรมเนียมต่ำกว่า $floor sat ซึ่งเครือข่ายไม่รับสำหรับที่อยู่ปลายทางนี้"
        m.startsWith("fee ") && " is below " in m -> "ค่าธรรมเนียมต่ำเกินไปสำหรับธุรกรรมนี้ เลือกระดับที่สูงขึ้น"
        // The rate asked, or the fee on the signed bytes, above the 10,000 sat/vB the node takes.
        m.startsWith("fee ") && " is above " in m -> "เครือข่ายไม่รับค่าธรรมเนียมเกิน 10,000 sat/vB เลือกระดับที่ต่ำลง"
        // hot_prepare_fee_bump and hot_prepare_cancel. A spent coin most likely means the earlier payment is out.
        m.startsWith("replace: coins spent:") -> "เหรียญของรายการเดิมถูกใช้ไปแล้ว รายการเดิมอาจออกไปแล้ว ตรวจประวัติในหน้าแรกก่อน"
        m.startsWith("replace: not this wallet's payment:") -> "รายการเดิมไม่ใช่รายการที่กระเป๋านี้แทนที่ได้"
        m.startsWith("replace: rate ") || m.startsWith("replace: fee ") -> "รายการใหม่ต้องใช้ค่าธรรมเนียมเกิน 10,000 sat/vB ซึ่งเครือข่ายไม่รับ"
        m.startsWith("replace: what is left") && floor != null -> "ยอดที่เหลือหลังหักค่าธรรมเนียมใหม่ต่ำกว่า $floor sat ซึ่งเครือข่ายไม่รับ"
        // wallet_draft, wallet_sign_with_words and wallet_finish, for every wallet the book describes: the PSBT is not a payment of
        // this wallet, or not the one the user was shown, so nothing was signed or finished.
        m.startsWith("not this wallet's payment:") || m.startsWith("changed since shown:") -> PAYMENT_CHANGED
        // wallet_sign_with_words: the words make no key of this wallet.
        m.startsWith("not a key of this wallet:") -> "กุญแจนี้ไม่ใช่กุญแจของ Wallet นี้"
        // wallet_finish: fewer keys signed every input than the wallet needs.
        m.startsWith("signatures:") && " keys needed " in m -> "ลายเซ็นยังไม่ครบ"
        // wallet_sign_with_words: the key did not end up signing every input. wallet_finish: the signatures do not finalize.
        m.startsWith("signatures:") -> NOT_SIGNED
        m.startsWith("esplora scan:") -> ABNORMAL_HISTORY
        m.startsWith("esplora utxo:") || m.startsWith("esplora balance:") -> "ข้อมูลจาก explorer ไม่ตรงกัน ลองใหม่ภายหลัง"
        m == "amount plus fee does not fit u64" -> "จำนวนผิดปกติ"
        m.startsWith("broadcast:") || m.startsWith("esplora post:") -> "ส่งไม่สำเร็จ"
        // A host refused a read or a probe with HTTP 429, its request limit, or every host is still under one (chain.rs limited_text).
        m.startsWith("esplora get") && "429" in m -> "explorer จำกัดจำนวนการเรียกชั่วคราว รอสักครู่แล้วลองใหม่"
        m.startsWith("esplora get") -> "ติดต่อ explorer ไม่ได้ ลองใหม่ภายหลัง"
        else -> SEND_FALLBACK
    }
}

private const val SEND_FALLBACK = "ส่งไม่สำเร็จ ลองใหม่ภายหลัง"

/** The line for a host that lied about the wallet's history, on a payment it refused and on Home for a snapshot whose scan is [HotScan.UNVERIFIED]. */
private const val ABNORMAL_HISTORY = "ประวัติของกระเป๋านี้ผิดปกติ ตรวจกับ explorer ก่อนส่ง"

/**
 * Whether screens may show and spend the wallet's figures. Never a live wallet's until its scan reached the end of the wallet,
 * so a sum of part of the wallet never reads as its balance and makes the user think money is missing.
 */
fun figuresKnown(mode: WalletMode, scan: HotScan): Boolean =
    mode == WalletMode.Live && scan == HotScan.COMPLETE

/** Home's red line for a snapshot whose scan a host lied in, or null. */
fun scanErrorThai(scan: HotScan): String? = ABNORMAL_HISTORY.takeIf { scan == HotScan.UNVERIFIED }

/** [PhoneSingleSigChain.quote], [PhoneSingleSigChain.prepare] and [PhoneSingleSigChain.post], the same of a [DescribedWallet], and a several-key wallet's [VaultSend] while an earlier payment may be out. */
internal const val EARLIER_UNSETTLED = "การส่งครั้งก่อนยังยืนยันไม่ได้ จึงยังส่งใหม่ไม่ได้"

/** Nobody knows whether an earlier payment is out, because no node could say: at the user's clear ([ClearAnswer.NotAsked]) and before a new post, for one that was cleared. Draft copy awaiting design review (open item 119). */
internal const val EARLIER_NOT_ASKED = "ยังถามโหนดไม่ได้ว่ารายการเดิมออกไปแล้วหรือยัง จึงยังส่งใหม่ไม่ได้ ลองอีกครั้ง หรือเปลี่ยนโหนดในหน้าตั้งค่า"

/** The way out of a wait for a block, because a node that never sees that block would hold the wallet up for ever. */
private const val TRY_ANOTHER_NODE = "ถ้ารอนานแล้วยังไม่ยืนยัน ลองเปลี่ยนโหนดในหน้าตั้งค่า"

/** A node knows an earlier payment that only a block settles: at the user's clear ([ClearAnswer.Waits]) and before a new post. Draft copy awaiting design review (open item 119). */
internal const val EARLIER_WAITS = "โหนดเห็นรายการเดิมแล้ว รอยืนยันในบล็อก ระหว่างนี้ยังส่งรายการใหม่ไม่ได้ $TRY_ANOTHER_NODE"

/** The link that opens the clear of a payment that may be out. The screens draw it by this name, and [CLEARED_IS_OUT] tells the user to press it. */
internal const val CLEAR_LINK = "ตรวจแล้วว่ายังไม่ออก ส่งใหม่ได้"

/** The ways a payment that the user cleared stops the bytes of a later guard, or its fee bump ([repostStops]). Draft copy awaiting design review (open item 119). */
internal const val CLEARED_IS_OUT = "รายการที่ล้างสถานะไปก่อนหน้านี้ส่งออกไปแล้ว จึงไม่ส่งรายการนี้ซ้ำ ถ้าเป็นคนละรายการ กด \"$CLEAR_LINK\" แล้วส่งใหม่"
internal const val CLEARED_WAITS = "โหนดเห็นรายการที่ล้างสถานะไปก่อนหน้านี้แล้ว รอยืนยันในบล็อก ระหว่างนี้ยังส่งรายการนี้อีกครั้งไม่ได้ $TRY_ANOTHER_NODE"
internal const val CLEARED_NOT_ASKED = "ยังถามโหนดไม่ได้ว่ารายการที่ล้างสถานะไปก่อนหน้านี้ออกไปแล้วหรือยัง จึงยังส่งรายการนี้อีกครั้งไม่ได้ ลองใหม่ หรือเปลี่ยนโหนดในหน้าตั้งค่า"

/** [PhoneSingleSigChain.quote], [PhoneSingleSigChain.prepare] and [PhoneSingleSigChain.prepareReplacement], and a [DescribedWallet]'s draft, for a real key whose balance is not known. */
internal const val BALANCE_UNKNOWN = "ยังดึงยอดคงเหลือไม่ได้ จึงยังส่งไม่ได้"

/** A post whose outcome is unknown, [Posted.Unknown]: the guard stays. Plain Thai, because Home prints lastError raw until its next bind clears it, and the Rust text is English. */
internal const val SEND_UNKNOWN = "ยังไม่ทราบว่าการส่งออกไปแล้วหรือยัง อย่าส่งซ้ำ"

/** [PhoneSingleSigChain.post] when the guard file could not take the payment's guard ([Claim.NotSaved]), so nothing was posted. Review shows it too. */
internal const val GUARD_NOT_SAVED = "บันทึกสถานะการส่งไม่ได้ จึงยังไม่ส่ง ลองใหม่ภายหลัง"

/** [sendErrorThai] for a PSBT that is not the payment the user was shown, and [VaultSend.broadcast] for a finish of another txid. Nothing was signed or posted. */
internal const val PAYMENT_CHANGED = "ธุรกรรมไม่ตรงกับที่ตรวจไว้ จึงไม่เซ็น"

/** [VaultSend.sign] when Rust's answer is not the payment held or lacks the row's key, and [sendErrorThai] for a key that did not sign every input. */
internal const val NOT_SIGNED = "เซ็นไม่สำเร็จ ลองใหม่อีกครั้ง"

/** [sendErrorThai] for a failed read of the wallet: its generic fallback would say a send failed when only a fetch did. */
fun readErrorThai(message: String?): String =
    sendErrorThai(message).takeUnless { it == SEND_FALLBACK } ?: "ดึงข้อมูลกระเป๋าไม่สำเร็จ ลองใหม่ภายหลัง"

/** Review asks above this rate. The core refuses only above the network's 10,000 sat/vB. */
const val HIGH_FEE_RATE = 2_000L

/**
 * One reason the Review screen asks before posting the payment the core signed. Declared in title order, the most money at stake
 * first, because the first reason that holds titles the card. Draft copy awaiting design review (open items 77, 85 and 86).
 */
enum class FeeReason(val title: String) {
    /** The tier's rate is above [HIGH_FEE_RATE]. The network takes up to 10,000 sat/vB. */
    HighRate("อัตราค่าธรรมเนียมสูงกว่า 2,000 sat/vB"),

    /** A fixed amount whose fee is more than the amount. The fee is paid on top, so the destination still gets all of it. */
    AboveAmount("ค่าธรรมเนียมสูงกว่าจำนวนที่ส่ง"),

    /** The signed payment's fee, amount or folded change is not what Review's [SendQuote] showed, because the wallet's coins changed between the two. */
    Changed("ค่าธรรมเนียมเปลี่ยนจากที่แสดง"),

    /** Change the network refuses as an output (below its dust floor), or too little to pay for its own, went into the fee ([PreparedSend.dustChangeSats]). */
    ChangeToFee("เงินทอนรวมเข้าค่าธรรมเนียม"),
}

/**
 * The one card Review shows for [reasons], never empty: titled by the first, with one line per reason and one closing line, so any
 * combination reads true. [rateSatVb] is the rate asked, [dustChangeSats] the change that went into the fee, and [sendAll] names the
 * amount as what leaves for real. The rows and tags of the card are the same for every reason.
 */
data class FeeQuestion(val reasons: List<FeeReason>, val rateSatVb: Long, val dustChangeSats: Long, val sendAll: Boolean) {
    val title: String get() = reasons.first().title
    val message: String get() = (reasons.map { line(it) } + "ตรวจค่าธรรมเนียมก่อนส่ง").joinToString(" ")
    val amountLabel: String get() = if (sendAll) "ส่งจริง" else "ส่ง"

    private fun line(reason: FeeReason): String = when (reason) {
        FeeReason.HighRate -> "อัตรา ${thousands(rateSatVb)} sat/vB สูงกว่าปกติมาก ค่าธรรมเนียมจึงสูง"
        FeeReason.AboveAmount -> "ผู้รับได้ครบตามจำนวน แต่ค่าธรรมเนียมเครือข่ายมากกว่าเงินที่ส่ง"
        FeeReason.Changed -> "เหรียญในกระเป๋าเปลี่ยนระหว่างที่เปิดหน้านี้ ค่าธรรมเนียมจริงจึงต่างจากที่แสดง" + if (sendAll) " จำนวนที่ส่งจึงเปลี่ยนด้วย" else ""
        FeeReason.ChangeToFee -> "เศษ ${thousands(dustChangeSats)} sat ทอนกลับเข้ากระเป๋าไม่ได้ จึงรวมเข้าในค่าธรรมเนียม"
    }
}

/**
 * Why the Review screen asks before posting [held], the payment the core signed for [shown]'s request, or null when it posts at once.
 * It posts at once only when [held] pays exactly what [shown] showed and no other reason holds, because the user decided the fee they
 * saw is the fee that goes: any difference, higher or lower, asks. A rate above [HIGH_FEE_RATE], a fixed amount whose fee is above it,
 * and change that went into the fee ask with their own reasons, as before the quote existed.
 */
fun feeQuestion(held: PreparedSend, shown: SendQuote): FeeQuestion? {
    val request = shown.request
    val reasons = listOfNotNull(
        FeeReason.HighRate.takeIf { request.rateSatVb > HIGH_FEE_RATE },
        FeeReason.AboveAmount.takeIf { !request.sendAll && held.feeSats > held.amountSats },
        FeeReason.Changed.takeIf { !shown.matches(held) },
        FeeReason.ChangeToFee.takeIf { held.dustChangeSats > 0uL },
    )
    return if (reasons.isEmpty()) null else FeeQuestion(reasons, request.rateSatVb, held.dustChangeSats.toLong(), request.sendAll)
}

/** What the card of a signed fee bump or cancel says about its fee beyond the fee row, or null: a rate above [HIGH_FEE_RATE] and the change it put into the fee. */
fun replacementQuestion(held: HeldReplacement): FeeQuestion? {
    val dustSats = held.prepared.dustChangeSats.toLong()
    // shortcut: the line follows the rate asked (the fast tier), so a rate that BIP-125 rule 6 raised past 2,000 shows no line. Upgrade if PreparedSend ever carries the rate paid.
    val reasons = listOfNotNull(FeeReason.HighRate.takeIf { held.rateSatVb > HIGH_FEE_RATE }, FeeReason.ChangeToFee.takeIf { dustSats > 0 })
    return if (reasons.isEmpty()) null else FeeQuestion(reasons, held.rateSatVb, dustSats, sendAll = false)
}

/**
 * The line the card of a signed fee bump shows under its amount when the new fee came out of that amount ([PreparedSend.amountCutSats]),
 * or null. Draft copy awaiting design review (open item 86).
 */
fun amountCutLine(held: HeldReplacement): String? =
    held.prepared.amountCutSats.toLong().takeIf { it > 0 }?.let { "ผู้รับจะได้น้อยกว่ารายการเดิม ${thousands(it)} sat เพราะค่าธรรมเนียมใหม่หักจากจำนวนที่ส่ง" }

/** The three tiers of board 4.4. [satPerVb] is the board's fixed rate, which [LiveFeeTiers.DEFAULT] uses until the live rates arrive or when they cannot be fetched. */
enum class FeeTier(val label: String, val eta: String, val satPerVb: Long) {
    Slow("ช้า", "~1 ชม.", 4),
    Normal("ปกติ", "~30 นาที", 8),
    Fast("เร็ว", "~10 นาที", 15)
}

/** The sat/vB of each tier. [live] is true when they came from the node's view of the mempool and false for the fixed board rates. */
data class LiveFeeTiers(val slow: Long, val normal: Long, val fast: Long, val live: Boolean) {
    fun rate(tier: FeeTier): Long = when (tier) {
        FeeTier.Slow -> slow
        FeeTier.Normal -> normal
        FeeTier.Fast -> fast
    }

    /** The fee the screens show for [tier] on a payment of [vsize] vB, in sats: the rate times the size. */
    fun estimate(tier: FeeTier, vsize: Long): Long = rate(tier) * vsize

    /** The three tiles of the Send screen, in board order, for a payment of [vsize] vB. */
    fun tiles(vsize: Long): List<FeeTile> = FeeTier.entries.map { FeeTile(it, rate(it), estimate(it, vsize)) }

    companion object {
        val DEFAULT = LiveFeeTiers(FeeTier.Slow.satPerVb, FeeTier.Normal.satPerVb, FeeTier.Fast.satPerVb, live = false)

        /** The Rust answer as the screens use it. Rust already caps a rate at 9,900, 1% under the network's 10,000, and never answers 0. */
        fun of(tiers: FeeTiers) = LiveFeeTiers(tiers.slowSatVb.toLong(), tiers.normalSatVb.toLong(), tiers.fastSatVb.toLong(), tiers.live)
    }
}

/** One fee tile: the tier's board copy, its rate and the estimate in sats. */
data class FeeTile(val tier: FeeTier, val satPerVb: Long, val feeSats: Long)

/**
 * One payment as Review quotes and signs it, as the draft asked when Review opened. With [sendAll], [amountSats] is the Send screen's
 * estimate, which the core replaces with the balance less the real fee.
 */
data class SendRequest(val destination: String, val amountSats: Long, val rateSatVb: Long, val sendAll: Boolean) {
    /** Whether [other] asks for the same payment. The rate does not count, and neither does the amount of a send all, because both follow the fee tiers and the balance with nothing typed. */
    internal fun samePayment(other: SendRequest): Boolean = destination == other.destination && sameAmount(other)

    internal fun sameAmount(other: SendRequest): Boolean = sendAll == other.sendAll && (sendAll || amountSats == other.amountSats)
}

/**
 * A payment this run posted: what the form asked ([request]) and what was signed. A fee bump of it has its own [txid], [amountSats] and
 * [feeSats]. A cancel of it is [cancelled], with its own [txid] and the figures of the payment it takes back.
 * One marked [earlier] is a payment whose form or figures this run does not know, or another than the form asked for. Its [txid] is out, and
 * the rest is of the payment that the form lost because of it ([SendDraft.takeEarlier]), which did not go.
 * [rateSatVb] is the rate it was signed at, null for a fee bump, because the core can raise the rate asked and does not say to what.
 * [sinceSeconds] is when the user sent it: the phone clock as its post began, which its guard keeps ([UnconfirmedSend.sinceSeconds]), so a
 * post of the same bytes again does not change it. 0 before its post began.
 */
data class PostedPayment(
    val txid: String,
    val request: SendRequest,
    val amountSats: Long,
    val feeSats: Long,
    val cancelled: Boolean = false,
    val earlier: Boolean = false,
    val rateSatVb: Long? = request.rateSatVb,
    val sinceSeconds: Long = 0L,
)

/** What Review shows for [request]: the fee, amount and folded change the core would sign for it on the chain as [quoted] read it, and whether it pays the wallet itself. */
data class SendQuote(val request: SendRequest, val quoted: QuotedSend, val toSelf: Boolean = false) {
    val feeSats: Long get() = quoted.feeSats.toLong()
    val amountSats: Long get() = quoted.amountSats.toLong()
    val totalSats: Long get() = feeSats + amountSats
    val leavingSats: Long get() = leavingSats(amountSats, feeSats, toSelf)

    /** Whether [held] pays exactly what this quote showed. */
    fun matches(held: PreparedSend): Boolean =
        held.feeSats == quoted.feeSats && held.amountSats == quoted.amountSats && held.dustChangeSats == quoted.dustChangeSats
}

/** Review's quote. [PhoneSingleSigChain.quote] answers only [Done], and [Loading] is the screen's own, as with [TxDetailLoad]. */
sealed interface QuoteLoad {
    data object Loading : QuoteLoad

    sealed interface Done : QuoteLoad

    data class Quoted(val quote: SendQuote) : Done

    /** [line] is Thai: [sendErrorThai] of the core's refusal, or the line [PhoneSingleSigChain.prepare] gives the same precondition. */
    data class Failed(val line: String) : Done
}

/** What the detail screen knows beyond its row. [PhoneSingleSigChain.detail] answers only [Done], and [Loading] is the screen's own. */
sealed interface TxDetailLoad {
    data object Loading : TxDetailLoad

    sealed interface Done : TxDetailLoad

    data class Loaded(val detail: HotTxDetail) : Done

    /** The explorer does not know the txid now, because it was replaced, dropped, or not yet seen by this host. */
    data object NotFound : Done

    /** [rustText] is the core's message. The screen words it with [readErrorThai], and a debug build shows it raw. */
    data class Failed(val rustText: String) : Done
}

/** "0.0050" to 500_000 sats. Null for anything that is not a positive amount of at most 21 million BTC with at most 8 decimals. */
fun parseBtc(text: String): Long? {
    val t = text.trim()
    if (!Regex("""\d*(\.\d{0,8})?""").matches(t)) return null
    val whole = t.substringBefore('.').ifEmpty { "0" }.toLongOrNull()?.takeIf { it <= 21_000_000 } ?: return null
    val fraction = t.substringAfter('.', "").padEnd(8, '0').toLong()
    return (whole * 100_000_000 + fraction).takeIf { it > 0 }
}

/**
 * 500_000 sats to "0.00500000". Cut to [decimals] places, never rounded, so an amount is never shown larger than it is. An amount
 * under 1 BTC whose cut would read as zero keeps its digits up to the first one that is not, so 9_999 at 4 places is "0.00009", never "0.0000".
 */
fun formatBtc(sats: Long, decimals: Int = 8): String {
    val whole = sats / 100_000_000
    val digits = (sats % 100_000_000).toString().padStart(8, '0')
    val shown = if (whole == 0L && sats != 0L && digits.take(decimals).all { it == '0' }) digits.indexOfFirst { it != '0' } + 1 else decimals
    return if (shown == 0) "$whole" else "$whole.${digits.take(shown)}"
}

sealed interface SendIssue {
    data object InvalidAddress : SendIssue

    /** The balance could not be fetched, so no payment can be checked against it. */
    data object BalanceUnavailable : SendIssue

    /** An earlier payment may be out ([PhoneSingleSigChain.unconfirmedSend]), so a new one could pay twice. */
    data object PaymentUnconfirmed : SendIssue
    data class Insufficient(val missingSats: Long) : SendIssue
}

/** What keeps a payment from review, if anything. [addressOk] is null while the address field is empty. [balanceKnown] is false when the balance could not be fetched. [unconfirmedSend] is true while an earlier payment may be out. */
fun sendIssue(addressOk: Boolean?, amountSats: Long, feeSats: Long, balanceSats: Long, balanceKnown: Boolean = true, unconfirmedSend: Boolean = false): SendIssue? = when {
    addressOk == false -> SendIssue.InvalidAddress
    !balanceKnown -> SendIssue.BalanceUnavailable
    unconfirmedSend -> SendIssue.PaymentUnconfirmed
    amountSats > 0 && amountSats + feeSats > balanceSats -> SendIssue.Insufficient(amountSats + feeSats - balanceSats)
    else -> null
}

/**
 * One payment, priced at [typicalVsize], the size every estimate prices it at, from the core that signs it: a one-key wallet's
 * [hotTypicalVsize], Native SegWit's 141 vB, or a several-key wallet's [com.mebit.ffi.signer.WalletShape.typicalVsize].
 */
class SendDraft(val typicalVsize: Long) {
    /** One payment from a one-key wallet of [addressType]. */
    constructor(addressType: AddressType = AddressType.NATIVE_SEGWIT) : this(hotTypicalVsize(addressType).toLong())

    /** All that the form holds, in one state. A change reads and writes the whole of it, so none is half done for another thread or lost under its write ([inOneStep]). */
    private data class Form(
        val destination: String = "",
        val amountText: String = "",
        val amountSats: Long = 0L,
        val sendAllMarked: Boolean = false,
        val tier: FeeTier = FeeTier.Normal,
        val tiers: LiveFeeTiers? = null,
        val found: PostedPayment? = null,
    ) {
        private val rates: LiveFeeTiers get() = tiers ?: LiveFeeTiers.DEFAULT
        val isBlank: Boolean get() = destination.isEmpty() && amountText.isEmpty()
        val request: SendRequest get() = SendRequest(destination, amountSats, rates.rate(tier), sendAllMarked && amountSats > 0)

        fun feeSats(vsize: Long): Long = rates.estimate(tier, vsize)

        fun amount(sats: Long) = copy(amountSats = sats, amountText = if (sats == 0L) "" else formatBtc(sats).trimEnd('0').trimEnd('.'), sendAllMarked = false)

        fun sendAllOf(balanceSats: Long, vsize: Long) = amount((balanceSats - feeSats(vsize)).coerceAtLeast(0)).copy(sendAllMarked = true)

        /** After a fee change: the amount of a send all worked out again from [balanceSats], when it is given. */
        fun refitted(balanceSats: Long?, vsize: Long) = if (sendAllMarked && balanceSats != null) sendAllOf(balanceSats, vsize) else this
    }

    private var form by mutableStateOf(Form())

    private fun change(next: Form.() -> Form) = inOneStep { form = form.next() }

    val amountSats: Long get() = form.amountSats

    /** The Send screen's estimate for [tier], its rate times [typicalVsize], which its tiles show and its balance check uses. Review shows a [SendQuote] instead. */
    val feeSats: Long get() = form.feeSats(typicalVsize)
    val tier: FeeTier get() = form.tier

    /** The rates the tiles show: null until the Send screen's fetch answers, and then what it answered. [reset] keeps them, so a payment after another opens with the last known rates while the fetch runs again. */
    val tiers: LiveFeeTiers? get() = form.tiers

    /** The rate of [tier] in sat/vB, which the broadcast pays. */
    val rateSatVb: Long get() = request.rateSatVb

    /** True while the amount is what [setSendAll] or [sendAllOf] set, zero included, so a fee change can work it out again. Any other amount ends it. */
    val sendAllMarked: Boolean get() = form.sendAllMarked

    /** True while the amount is send all and above zero. The payment then spends every coin and the core sets the amount from the real fee, so [amountSats] is an estimate. */
    val isSendAll: Boolean get() = request.sendAll

    /** What Review quotes and signs for this draft now. */
    val request: SendRequest get() = form.request
    var destination: String
        get() = form.destination
        set(value) = change { copy(destination = value) }
    val amountText: String get() = form.amountText

    /** The payment this form lost to [takeFound] or [takeEarlier], while nothing is typed since, so no screen speaks of it over a new one. */
    val found: PostedPayment? get() = form.run { found.takeIf { isBlank } }

    /** What a screen past the form shows: the [found] payment, which the form no longer holds, else [request]. */
    val shown: SendRequest get() = found?.request ?: request

    /** Whether the form still asks for the payment [request] asked for. What was quoted, signed or confirmed for a payment that left the form may not go out, so each step past the form asks this. Read in a step, because Compose can answer a read beside another thread's write with an older value. */
    internal fun holds(request: SendRequest): Boolean = inOneStep { this.request.samePayment(request) }

    /**
     * Empties the form and names [payment] in [found], because a read of the chain found it after its post got no answer, and a second review
     * of it would pay twice. False, changing nothing, once the user typed an address or an amount that is not that payment's, and while the empty
     * form names another one, which would leave the screen unread.
     */
    internal fun takeFound(payment: PostedPayment): Boolean = inOneStep {
        val now = form.request
        val ofPayment = found == null && (now.destination.isEmpty() || now.destination == payment.request.destination) && (form.amountText.isEmpty() || now.sameAmount(payment.request))
        if (ofPayment) form = Form(tiers = form.tiers, found = payment)
        ofPayment
    }

    /**
     * Empties the form because the earlier payment [txid], or the cancel of one, is out, and nobody can say that the form asks for another one. So
     * the user reads that before anything goes. [found] keeps what the page showed, [shown] or else what the form holds, marked [PostedPayment.earlier].
     */
    internal fun takeEarlier(txid: String, cancelled: Boolean, shown: PostedPayment? = null) = change {
        val lost = shown ?: PostedPayment(txid, request, amountSats, feeSats(typicalVsize))
        Form(tiers = tiers, found = lost.copy(txid = txid, cancelled = cancelled, earlier = true))
    }

    /** A new payment: nothing typed, normal fee. */
    fun reset() = change { Form(tiers = tiers) }

    /** Takes what the user typed in the amount field, in BTC. An empty or unreadable text means no amount yet. */
    fun setAmountBtc(text: String) = change { copy(amountText = text, amountSats = parseBtc(text) ?: 0L, sendAllMarked = false) }

    /** Sets the amount to exactly [sats] and writes the BTC text from it, so 500_000 gives "0.005". Zero leaves the text empty. */
    fun setAmountInSats(sats: Long) = change { amount(sats) }

    /** [setAmountInSats] with the amount marked as send all. */
    fun setSendAll(sats: Long) = change { amount(sats).copy(sendAllMarked = true) }

    /** Sets the amount to [balanceSats] less the fee estimate, marked as send all. */
    fun sendAllOf(balanceSats: Long) = change { sendAllOf(balanceSats, typicalVsize) }

    /** Picks the fee tier. While the amount is send all and [balanceSats] is given, it is worked out again for the new fee. */
    fun chooseTier(next: FeeTier, balanceSats: Long? = null) = change { copy(tier = next).refitted(balanceSats, typicalVsize) }

    /** Takes the fetched rates, with the amount of a send all worked out again as [chooseTier] does. */
    fun takeTiers(next: LiveFeeTiers, balanceSats: Long? = null) = change { copy(tiers = next).refitted(balanceSats, typicalVsize) }
}

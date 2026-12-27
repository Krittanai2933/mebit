package com.mebit.app.feature.send

import com.mebit.app.data.DamagedGuard
import com.mebit.app.data.Replacement
import com.mebit.app.data.UnconfirmedSend
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The words of a guard's controls, pinned here for both platforms, because only iOS can compose the screens (NavHostIosTest). Every line is a draft awaiting design review. */
class UnconfirmedClearCopyTest {
    // Any transaction of a chain may be the one that is out, so the clear's confirm shows the whole txid of each one, oldest first, and asks for
    // every one to be checked. A single payment keeps its warning, and both share the link, the button and the failure line.
    @Test
    fun theClearsConfirmNamesEveryTransactionOfAChain() {
        val single = clearConfirm(UnconfirmedSend(txid('a'), SENT_AT, HEX))
        assertEquals(listOf(txid('a')), single.txids)
        assertEquals("กดต่อเมื่อตรวจใน explorer แล้วว่าไม่มีธุรกรรมนี้ ถ้าส่งไปแล้วจะจ่ายซ้ำ", single.warning)
        val chain = clearConfirm(UnconfirmedSend(txid('c'), SENT_AT, HEX, listOf(txid('a'), txid('b')), holdsCancel = true))
        assertEquals(listOf(txid('a'), txid('b'), txid('c')), chain.txids)
        assertEquals("กดต่อเมื่อตรวจใน explorer แล้วว่าไม่มีธุรกรรมใดในนี้ ถ้ามีรายการใดส่งไปแล้วจะจ่ายซ้ำ", chain.warning)
        assertEquals(listOf("unconfirmed_clear_txid"), listOf(single.tag, chain.tag).distinct())
        // A record of a build that kept no txid has none to show, and nothing to copy.
        val unnamed = clearConfirm(UnconfirmedSend("", SENT_AT, null))
        assertEquals(emptyList(), unnamed.txids)
        assertEquals(single.warning, unnamed.warning)
        for (payment in listOf(single, chain, unnamed)) {
            assertNull(payment.named, "a payment is shown by its txids, with no sentence in their place")
            assertEquals("ตรวจแล้วว่ายังไม่ออก ส่งใหม่ได้", payment.link)
            assertEquals("ยืนยันส่งใหม่", payment.confirm)
            assertEquals("ล้างสถานะการส่งครั้งก่อนไม่สำเร็จ ลองใหม่ภายหลัง", payment.failed)
        }
    }

    // A damaged guard file stops a wallet that never paid too, so its clear shares no word with a payment's.
    @Test
    fun theClearOfADamagedRecordNamesNoEarlierPayment() {
        val damaged = clearConfirm(DamagedGuard)
        assertEquals("unconfirmed_clear_damaged", damaged.tag)
        assertEquals("ไม่มีรายการค้าง ส่งต่อได้", damaged.link)
        assertEquals("ยืนยันว่า Wallet นี้ไม่มีรายการค้าง", damaged.named)
        assertEquals(emptyList(), damaged.txids)
        assertEquals("ถ้าเคยส่งจาก Wallet นี้ ให้ตรวจใน explorer ก่อน ถ้ามีรายการที่ส่งไปแล้วจะจ่ายซ้ำ", damaged.warning)
        assertEquals("ยืนยันและส่งต่อ", damaged.confirm)
        assertEquals("บันทึกไม่สำเร็จ ลองใหม่ภายหลัง", damaged.failed)
    }

    // On a chain that holds a cancel the guard's bytes are the cancel, so the retry and the lines after it name the cancel, and none reads
    // as sending the original payment again. A chain without a cancel keeps the retry's words.
    @Test
    fun theRetryOfAChainThatHoldsACancelSaysItPostsTheCancel() {
        val cancel = retryCopy(UnconfirmedSend(txid('b'), SENT_AT, HEX, listOf(txid('a')), holdsCancel = true))
        val lines = listOf(cancel.label, cancel.running, cancel.unknown, cancel.refused, cancel.failed, Replacement.Cancel.copy.unknown)
        assertTrue(lines.none { "รายการเดิมอีกครั้ง" in it }, "no line offers the original payment again: $lines")
        assertEquals("ส่งรายการยกเลิกอีกครั้ง", cancel.label)
        assertEquals("กำลังส่งรายการยกเลิก…", cancel.running)
        assertEquals("ยังไม่ทราบผลของรายการยกเลิก ส่งรายการยกเลิกอีกครั้งภายหลังได้", cancel.unknown)
        assertEquals("เครือข่ายไม่รับรายการยกเลิก รายการเดิมอาจยืนยันไปแล้ว ตรวจประวัติในหน้าแรกหรือใน explorer", cancel.refused)
        assertEquals("ส่งรายการยกเลิกไม่สำเร็จ ลองใหม่ภายหลัง", cancel.failed)
        assertEquals("ยังไม่ทราบผลของรายการยกเลิก ส่งรายการยกเลิกอีกครั้งภายหลังได้", Replacement.Cancel.copy.unknown)
        for (pending in listOf(UnconfirmedSend(txid('a'), SENT_AT, HEX), UnconfirmedSend(txid('b'), SENT_AT, HEX, listOf(txid('a'))))) {
            val retry = retryCopy(pending)
            assertEquals("ส่งรายการเดิมอีกครั้ง", retry.label)
            assertEquals("กำลังส่งรายการเดิม…", retry.running)
            assertEquals("ยังไม่ทราบผลเหมือนเดิม ส่งรายการเดิมอีกครั้งภายหลังได้", retry.unknown)
            assertEquals("เครือข่ายไม่รับรายการเดิม อาจยืนยันไปแล้วหรือเหรียญถูกใช้ไปแล้ว ตรวจประวัติในหน้าแรกหรือใน explorer ก่อนล้างสถานะ", retry.refused)
            assertEquals("ส่งรายการเดิมไม่สำเร็จ ลองใหม่ภายหลัง", retry.failed)
        }
    }
}

private const val SENT_AT = 1_792_740_720L

/** Stands in for the signed bytes, which these words never read. */
private const val HEX = "00"

private fun txid(digit: Char): String = digit.toString().repeat(64)

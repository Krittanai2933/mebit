package com.mebit.app.feature.send

import com.mebit.app.data.EARLIER_NOT_ASKED
import com.mebit.app.data.EARLIER_WAITS
import com.mebit.app.data.GUARD_NOT_SAVED
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ReviewIssueTest {
    @Test
    fun noRefusalAndNoFailureShowsNoBanner() {
        assertNull(reviewIssue(refused = false, failed = false))
    }

    @Test
    fun aFailedAttemptAloneIsAFailedBroadcast() {
        val issue = reviewIssue(refused = false, failed = true)
        assertEquals(ReviewIssue.BroadcastFailed, issue)
        // The verify recipes find the banner message by these ids.
        assertEquals("error", issue?.tag)
    }

    @Test
    fun aRefusalAloneIsASignRefusal() {
        val issue = reviewIssue(refused = true, failed = false)
        assertEquals(ReviewIssue.SignRefused, issue)
        assertEquals("sign_refused", issue?.tag)
    }

    @Test
    fun aRefusalBeatsAFailedBroadcastBecauseNothingWasSigned() {
        assertEquals(ReviewIssue.SignRefused, reviewIssue(refused = true, failed = true))
    }

    @Test
    fun aPaymentThatMayBeOutBeatsEveryOtherIssueBecauseSendingAgainCouldPayTwice() {
        for (refused in listOf(false, true)) {
            for (failed in listOf(false, true)) {
                assertEquals(ReviewIssue.BroadcastUnknown, reviewIssue(refused, failed, unconfirmedSend = true), "refused=$refused failed=$failed")
            }
        }
        assertEquals("send_unknown", ReviewIssue.BroadcastUnknown.tag)
    }

    // N1c, decision 3. A guard the phone could not keep posted nothing, so Review says why and that a later try is safe, in the line the
    // wallet already had, instead of the generic failure that asks the user to check the balance before sending again.
    @Test
    fun aGuardThePhoneCouldNotKeepNamesItsOwnReason() {
        val issue = reviewIssue(refused = false, failed = true, failure = GUARD_NOT_SAVED)
        assertEquals(ReviewIssue.GuardNotSaved, issue)
        assertEquals("บันทึกสถานะการส่งไม่ได้ จึงยังไม่ส่ง ลองใหม่ภายหลัง", issue?.message)
        assertEquals("guard_not_saved", issue?.tag)
        assertEquals(ReviewIssue.BroadcastFailed, reviewIssue(refused = false, failed = true, failure = "ส่งไม่สำเร็จ"), "any other failure")
        assertEquals(ReviewIssue.BroadcastFailed, reviewIssue(refused = false, failed = true, failure = null), "a failure with no line")
        assertNull(reviewIssue(refused = false, failed = false, failure = GUARD_NOT_SAVED), "a line from an attempt this screen did not make")
        assertEquals(ReviewIssue.SignRefused, reviewIssue(refused = true, failed = true, failure = GUARD_NOT_SAVED))
        assertEquals(ReviewIssue.BroadcastUnknown, reviewIssue(refused = false, failed = true, unconfirmedSend = true, failure = GUARD_NOT_SAVED))
    }

    // A payment that the user cleared may still be out. Nothing went this time, so the banner says so and what is missing, and never that it failed.
    @Test
    fun anEarlierPaymentThatMayBeOutNamesWhatIsMissing() {
        for (line in listOf(EARLIER_NOT_ASKED, EARLIER_WAITS)) {
            assertEquals(ReviewIssue("ยังไม่ได้ส่ง", line, "earlier_payment"), reviewIssue(refused = false, failed = true, failure = line))
            assertNull(reviewIssue(refused = false, failed = false, failure = line), "a line from an attempt this screen did not make")
            assertNull(reviewIssue(refused = false, failed = true, failure = line, reposted = true), "the page says where the payment went")
            assertEquals(ReviewIssue.BroadcastUnknown, reviewIssue(refused = false, failed = true, unconfirmedSend = true, failure = line))
        }
        assertEquals("ยังถามโหนดไม่ได้ว่ารายการเดิมออกไปแล้วหรือยัง จึงยังส่งใหม่ไม่ได้ ลองอีกครั้ง หรือเปลี่ยนโหนดในหน้าตั้งค่า", EARLIER_NOT_ASKED)
        assertEquals("โหนดเห็นรายการเดิมแล้ว รอยืนยันในบล็อก ระหว่างนี้ยังส่งรายการใหม่ไม่ได้ ถ้ารอนานแล้วยังไม่ยืนยัน ลองเปลี่ยนโหนดในหน้าตั้งค่า", EARLIER_WAITS)
    }

    // A block only the network would make says so. Before, every refused sign showed the failed-post banner, which named no reason
    // and asked the user to check the balance before sending again, though nothing was signed or posted.
    @Test
    fun aSignTheCoreRefusedNamesItsReasonAndAFailedPostStaysAFailedBroadcast() {
        val line = "ยอดที่ยืนยันแล้วไม่พอ รอให้เงินที่เพิ่งได้รับยืนยันก่อน"
        val issue = reviewIssue(refused = false, failed = false, failure = line, notSigned = true)
        assertEquals("ยังไม่ได้ส่ง", issue?.title)
        assertEquals(line, issue?.message)
        assertEquals("not_signed", issue?.tag)
        assertEquals(ReviewIssue.BroadcastFailed, reviewIssue(refused = false, failed = true, failure = "ส่งไม่สำเร็จ"), "a failed post")
        assertNull(reviewIssue(refused = false, failed = false, failure = null, notSigned = true), "a sign let go because the user left")
        assertEquals(ReviewIssue.SignRefused, reviewIssue(refused = true, failed = false, failure = line, notSigned = true))
        assertEquals(ReviewIssue.BroadcastUnknown, reviewIssue(refused = false, failed = false, unconfirmedSend = true, failure = line, notSigned = true))
    }

    // A quote that failed leaves Review with no fee to show and nothing to sign, so it says why and offers to quote again, below every
    // issue of a sign or a post.
    @Test
    fun aQuoteThatFailedSaysWhyOffersARetryAndYieldsToEveryOtherIssue() {
        val line = "ติดต่อ explorer ไม่ได้ ลองใหม่ภายหลัง"
        val issue = reviewIssue(refused = false, failed = false, notQuoted = line)
        assertEquals("ยังคำนวณค่าธรรมเนียมไม่ได้", issue?.title)
        assertEquals(line, issue?.message)
        assertEquals("not_quoted", issue?.tag)
        assertEquals(true, issue?.retry, "the retry under the banner")
        assertEquals(ReviewIssue.BroadcastUnknown, reviewIssue(refused = false, failed = false, unconfirmedSend = true, notQuoted = line))
        assertEquals(ReviewIssue.SignRefused, reviewIssue(refused = true, failed = false, notQuoted = line))
        assertEquals(ReviewIssue.BroadcastFailed, reviewIssue(refused = false, failed = true, notQuoted = line))
        assertEquals(false, ReviewIssue.BroadcastFailed.retry, "only a failed quote offers the retry")
    }

    @Test
    fun anUnknownOutcomeIsNeverHeadlinedAsAFailureBecauseThePaymentMayBeOut() {
        assertEquals("ส่งไม่สำเร็จ", ReviewIssue.BroadcastFailed.title)
        assertEquals("ยังไม่ทราบผลการส่ง", ReviewIssue.BroadcastUnknown.title)
    }

    /** #156. Beside "ส่งรายการเดิมออกไปแล้ว" no line may say that the payment failed. A cancel that is out keeps its guard, so that one still warns. */
    @Test
    fun aPaymentThatARepostSettledHasNoFailure() {
        for (refused in listOf(false, true)) {
            assertNull(reviewIssue(refused, failed = true, failure = "ส่งไม่สำเร็จ", notSigned = true, notQuoted = "ส่งไม่สำเร็จ", reposted = true), "refused=$refused")
            assertEquals(ReviewIssue.BroadcastUnknown, reviewIssue(refused, failed = true, unconfirmedSend = true, notQuoted = "ส่งไม่สำเร็จ", reposted = true), "refused=$refused")
        }
    }
}

package com.mebit.app.feature.send

import com.mebit.app.Place
import com.mebit.app.Why
import com.mebit.app.data.AddRefusal
import com.mebit.app.data.Cause
import com.mebit.app.data.UnlockResult
import com.mebit.app.data.addRefusalLine
import com.mebit.app.data.unopenedNotice
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SeveralWalletsLinesTest {
    @Test
    fun eachRefusalHasItsOwnLine() {
        assertEquals("เครื่องนี้เก็บกุญแจได้สูงสุด 10 ดอก", addRefusalLine(AddRefusal.Full))
        assertEquals("เครื่องนี้ยังบันทึกกุญแจไม่ได้ ตั้งรหัสล็อกหน้าจอก่อน จึงจะเพิ่มกุญแจได้", addRefusalLine(AddRefusal.NotSavedHere))
        assertEquals("ตั้งค่ากุญแจที่ยังไม่เสร็จก่อน จึงจะเพิ่มกุญแจใหม่ได้", addRefusalLine(AddRefusal.SetupUnfinished))
        assertEquals("เปิดกุญแจบางดอกไม่ได้ในตอนนี้ ปิดแล้วเปิดแอปใหม่ก่อนเพิ่มกุญแจ", addRefusalLine(AddRefusal.Unopened))
    }

    @Test
    fun theUnopenedNoticeNamesEachPlaceOrIsAbsent() {
        assertNull(unopenedNotice(emptyMap()))
        val broken = UnlockResult.Broken(Cause.Corrupt)
        val later = UnlockResult.Unavailable(Why.TryLater)
        assertEquals(
            "เปิด มือถือ 2, มือถือ 4 ไม่ได้แล้ว · ดูที่คลังกุญแจ",
            unopenedNotice(linkedMapOf(Place.parse(2)!! to broken, Place.parse(4)!! to broken)),
            "places that never open point to the Keyring",
        )
        assertEquals(
            "เปิด มือถือ 2, มือถือ 4 ไม่ได้ในตอนนี้ กุญแจอื่นใช้ได้ตามปกติ",
            unopenedNotice(linkedMapOf(Place.parse(2)!! to later, Place.parse(4)!! to later)),
            "places that may open later keep the old line",
        )
        assertEquals(
            "เปิด มือถือ 2 ไม่ได้ในตอนนี้ กุญแจอื่นใช้ได้ตามปกติ\nเปิด มือถือ 3 ไม่ได้แล้ว · ดูที่คลังกุญแจ",
            unopenedNotice(linkedMapOf(Place.parse(2)!! to later, Place.parse(3)!! to broken)),
            "both, each on its own line",
        )
    }
}

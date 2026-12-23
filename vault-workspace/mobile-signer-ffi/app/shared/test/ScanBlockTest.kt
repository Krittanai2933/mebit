package com.mebit.app.data

import kotlin.test.Test
import kotlin.test.assertEquals

class ScanBlockTest {
    /** The words the user approved on 23 Dec 2026, which the add-key page and both sign pages show. */
    @Test
    fun eachBlockSaysTheApprovedWords() {
        assertEquals(
            mapOf(
                ScanBlock.BluetoothDenied to ("ไม่ได้รับอนุญาตให้ใช้ Bluetooth" to "เปิดสิทธิ์ Bluetooth ให้ mebit ในตั้งค่าของเครื่อง แล้วกดค้นหาอีกครั้ง"),
                ScanBlock.LocationDenied to (
                    "ยังไม่ได้อนุญาตตำแหน่ง" to
                        "Android รุ่นนี้ใช้สิทธิ์ตำแหน่งเพื่อค้นหาอุปกรณ์ผ่าน Bluetooth mebit ไม่อ่านตำแหน่งของคุณ เปิดสิทธิ์ในตั้งค่า แล้วค้นหาอีกครั้ง"
                    ),
                ScanBlock.LocationOff to ("ตำแหน่งปิดอยู่" to "Android รุ่นนี้ค้นหาอุปกรณ์ไม่ได้ถ้าปิดตำแหน่ง เปิดตำแหน่งในตั้งค่า แล้วค้นหาอีกครั้ง"),
            ),
            ScanBlock.entries.associateWith { it.title to it.message },
        )
    }
}

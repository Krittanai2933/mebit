package com.mebit.app.data

/**
 * What the phone must allow before a search for a Jade or Safe 7 can see anything, with the words every screen shows for it. Android 11 and
 * older put the search behind Location, its permission and its switch, and then find nothing without saying why. mebit reads no location.
 */
enum class ScanBlock(val title: String, val message: String) {
    BluetoothDenied("ไม่ได้รับอนุญาตให้ใช้ Bluetooth", "เปิดสิทธิ์ Bluetooth ให้ mebit ในตั้งค่าของเครื่อง แล้วกดค้นหาอีกครั้ง"),
    LocationDenied(
        "ยังไม่ได้อนุญาตตำแหน่ง",
        "Android รุ่นนี้ใช้สิทธิ์ตำแหน่งเพื่อค้นหาอุปกรณ์ผ่าน Bluetooth mebit ไม่อ่านตำแหน่งของคุณ เปิดสิทธิ์ในตั้งค่า แล้วค้นหาอีกครั้ง",
    ),
    LocationOff("ตำแหน่งปิดอยู่", "Android รุ่นนี้ค้นหาอุปกรณ์ไม่ได้ถ้าปิดตำแหน่ง เปิดตำแหน่งในตั้งค่า แล้วค้นหาอีกครั้ง"),
}

/** A search that did not start, because of [block]. */
internal class ScanBlocked(val block: ScanBlock) : Exception("the phone blocks the search: $block")

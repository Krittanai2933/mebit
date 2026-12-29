package com.mebit.app.feature.onboarding

/**
 * The words of the lock screens and the sign button. [biometric] is the name of the check the platform's own prompt performs
 * (iOS: Face ID), or null where the system prompt chooses the method (Android), so no method is named there.
 */
internal class LockWords(private val biometric: String?) {
    private val named = biometric != null

    val failedTitle = if (named) "$biometric ไม่ผ่าน" else "ยืนยันตัวตนไม่ผ่าน"
    val failedEyebrow = "SECURITY · $failedTitle"
    val enableTitle = if (named) "ล็อกแอปด้วย $biometric" else "ล็อกแอปด้วยการยืนยันตัวตน"
    val enableCta = if (named) "เปิดใช้ $biometric" else "เปิดใช้การล็อกแอป"
    val unlockCta = if (named) "ปลดล็อกด้วย $biometric" else "ยืนยันตัวตนเพื่อปลดล็อก"
    val unlockSubtitle = if (named) "สแกนใบหน้าเพื่อเปิดแอปต่อ" else "ยืนยันตัวตนเพื่อเปิดแอปต่อ"
    val signCta = if (named) "เซ็นด้วย $biometric" else "ยืนยันตัวตนเพื่อเซ็น"

    /** Sign on iPhone's last step (5.3.1), and the end of its line under the title: "ก่อน" + this. */
    val signStep = if (named) "ยืนยันด้วย $biometric" else "ยืนยันตัวตน"

    /** 5.3.1.1's line under the title once the owner check failed. */
    val signFailedSubtitle = (if (named) "สแกนใบหน้าไม่ตรง" else "ยืนยันตัวตนไม่ผ่าน") + " ลองอีกครั้ง หรือยกเลิกการเซ็น"
    val tileLabel = biometric ?: "ยืนยันตัวตน"

    /** The tile shows the Face ID glyph only where the check is Face ID, and a neutral shield elsewhere. */
    val faceGlyph = named

    /** The phone's own code. iOS asks for its 6 digit passcode. Android's prompt takes whatever screen lock the phone has (PIN, pattern or password). */
    val codeCta = if (named) "ใช้รหัส 6 หลัก" else "ใช้รหัสล็อกหน้าจอ"
    val codeLink = codeCta + "แทน"

    fun failedSubtitle(misses: Int) =
        (if (named) "สแกนใบหน้าไม่ตรง $misses ครั้ง" else "ยืนยันตัวตนไม่ผ่าน $misses ครั้ง") + " ลองอีกครั้ง หรือ" + codeLink

    val bannerEyebrow = if (named) "$biometric · FAILED".uppercase() else "SECURITY · FAILED"

    fun triesLeft(attemptsLeft: Int) = "ยังไม่ปลดล็อกแอป คุณลองได้อีก $attemptsLeft ครั้ง ก่อนต้อง" + codeCta

    /**
     * The Enable step's line names no cause: Face ID may not be set up, the prompt may not open, or the saved copy may not be readable
     * yet, also after the owner passed. It names this phone's key, because a payment only a Jade or a Safe 7 signs asks no owner here.
     */
    fun unavailable(enable: Boolean) = when {
        enable -> "ยังตรวจสอบไม่สำเร็จในตอนนี้ · ลองอีกครั้ง หรือใช้ปุ่มด้านล่างเพื่อไปต่อได้ แอปจะขอยืนยันตัวตนก่อนส่งเงินด้วยกุญแจในเครื่องนี้ทุกครั้ง"
        named -> "ปลดล็อกไม่ได้ ตรวจการตั้งค่า $biometric และรหัสผ่านเครื่อง"
        else -> "ปลดล็อกไม่ได้ ตรวจการตั้งค่าการยืนยันตัวตนและรหัสผ่านเครื่อง"
    }
}

package com.mebit.app

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ShareNameTest {
    @Test
    fun aPlainNameStaysAsItIs() {
        assertEquals("slip-4f2a", safeShareName("slip-4f2a"))
        assertEquals("Slip_2569.10.23", safeShareName("Slip_2569.10.23"))
    }

    @Test
    fun spacesAndPunctuationBecomeUnderscores() {
        assertEquals("my_slip__23_10___", safeShareName("my slip (23/10)!\\"))
    }

    @Test
    fun lettersMarksAndDigitsOfEveryScriptStay() {
        assertEquals("สลิป-4f2a", safeShareName("สลิป-4f2a"))
        for (name in listOf("น้ำตก", "กุญแจที่บ้าน", "๒๕๗๐", "貯金", "Ahorros_año", "e\u0301t\u00E9", "ادخار", "हिंदी")) assertEquals(name, safeShareName(name))
    }

    @Test
    fun emojiAndInvisibleCharactersBecomeUnderscores() {
        val cases = listOf(
            "an emoji is one character" to ("บ้าน\uD83C\uDFE0" to "บ้าน_"),
            "two emoji" to ("\uD83C\uDFE0\uD83D\uDE00x" to "__x"),
            "a right-to-left override, which shows a file's ending reversed" to ("a\u202Egpj" to "a_gpj"),
            "a right-to-left mark" to ("a\u200Fb" to "a_b"),
            "a zero-width space" to ("a\u200Bb" to "a_b"),
            "a byte order mark" to ("\uFEFFa" to "_a"),
            "a newline and a null" to ("a\n\u0000b" to "a__b"),
            "half an emoji" to ("a\uD83Cb" to "a_b"),
            "the other half" to ("a\uDFE0b" to "a_b"),
        )
        for ((case, names) in cases) assertEquals(names.second, safeShareName(names.first), case)
    }

    @Test
    fun aPathCannotClimbOutOfTheShareFolder() {
        assertEquals("_._.._etc_passwd", safeShareName("../../etc/passwd"))
    }

    @Test
    fun aLeadingDotNeverMakesAHiddenFileOrAPathPiece() {
        assertEquals("_hidden", safeShareName(".hidden"))
        assertEquals("_", safeShareName("."))
        assertEquals("_.", safeShareName(".."))
    }

    @Test
    fun onlyAnEmptyNameFallsBackToMebitShare() {
        assertEquals("mebit-share", safeShareName(""))
        assertEquals("___", safeShareName("/ /"))
    }

    @Test
    fun aLongNameKeepsItsFirstSixtyCharacters() {
        assertEquals("slip-" + "x".repeat(55), safeShareName("slip-" + "x".repeat(195)))
        assertEquals("ก".repeat(60), safeShareName("ก".repeat(195)))
        assertEquals("ก".repeat(59), safeShareName("ก".repeat(59) + "กี่"), "a letter is not cut from its vowel")
        assertEquals("ก".repeat(59), safeShareName("ก".repeat(59) + "\uD83C\uDFE0"), "nor an emoji in half")
    }

    @Test
    fun anyNameGivesOneVisiblePathPieceOfSafeCharacters() {
        val alphabet = "aZ09._-/\\ :*?\"<>|\u0000\n\u202E\u200Bสลิปน้ำ家\uD83D" + "\uDE00"
        val random = Random(42)
        repeat(1_000) {
            val name = CharArray(random.nextInt(0, 80)) { alphabet[random.nextInt(alphabet.length)] }.concatToString()
            val safe = safeShareName(name)
            assertTrue(safe.matches(Regex("[A-Za-z0-9._\\-สลิปน้ำ家]{1,60}")), "\"$name\" gave \"$safe\"")
            assertTrue("$safe-descriptor.txt".encodeToByteArray(throwOnInvalidSequence = true).size <= 255, "a file system takes at most 255 bytes")
            assertFalse(safe.startsWith('.'), "\"$name\" gave \"$safe\"")
        }
    }
}

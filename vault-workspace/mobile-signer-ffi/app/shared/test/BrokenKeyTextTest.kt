package com.mebit.app.feature.keys

import com.mebit.app.data.Cause
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What the Keyring's card for a key that can never open tells the user, for every reason a key cannot open. */
class BrokenKeyTextTest {
    @Test
    fun eachCauseHasItsOwnNonEmptyLineOnTheCard() {
        val lines = Cause.entries.associateWith { brokenKeyLine(it) }
        assertTrue(lines.values.all { it.isNotBlank() }, "$lines")
        assertEquals(Cause.entries.size, lines.values.toSet().size, "no two causes share a line: $lines")
    }

    @Test
    fun theConfirmTellsTheUserOnlyThisKeyGoesAndHowToGetItBack() {
        for (cause in Cause.entries) {
            val body = brokenKeyBody(cause)
            assertTrue("24 คำ" in body, "$cause: the words bring the key back")
            assertTrue("กระเป๋าและกุญแจอื่นจะไม่ถูกลบ" in body, "$cause: nothing else is deleted")
        }
    }

    @Test
    fun onlyAKeyFromANewerAppSuggestsUpdatingFirst() {
        for (cause in Cause.entries) {
            assertEquals(cause == Cause.NewerVersion, "อัปเดต mebit" in brokenKeyBody(cause), "$cause")
        }
        assertFalse("อัปเดต" in brokenKeyBody(Cause.Corrupt))
    }
}

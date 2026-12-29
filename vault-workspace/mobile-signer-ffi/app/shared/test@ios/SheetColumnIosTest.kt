package com.mebit.app.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextRange
import com.mebit.app.CaptureClaim
import com.mebit.app.CaptureGuard
import com.mebit.app.feature.onboarding.ImportPassphraseCopy
import com.mebit.app.feature.onboarding.PassphraseSheet
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * Fingers on the passphrase sheet of a phone of 360 by 640 whose keyboard is up, so its buttons are a scroll away. NavHostIosTest flicks every
 * long sheet with one finger. Here a stroke turns round, a second finger lands, the keyboard closes and the system cancels.
 */
class SheetColumnIosTest {
    /**
     * The sheet, opened on [TYPED] as when the passphrase was set before, because a text changed in it holds the sheet open under every pull.
     * [heard] is what the page heard from it.
     */
    private class Sheet(test: CoroutineContext, val heard: SnapshotStateList<String> = mutableStateListOf()) :
        PhoneInHand(test, SHEET, FIELD, content = { if (heard.isEmpty()) Passphrase(heard) }) {
        suspend fun raise() {
            while (!open) frame()
            rest()
            act(FIELD, SemanticsActions.RequestFocus) { it() }
            act(FIELD, SemanticsActions.SetSelection) { it(TYPED.length, TYPED.length, true) }
            assertEquals(TextRange(TYPED.length), cursor, "the cursor is after the text")
            assertTrue(furthest >= 50f, "the buttons are a scroll away, not $furthest")
        }

        /** The sheet is open with its text, and stood still since [forgetTops]. */
        suspend fun stood(what: String) {
            rest()
            assertTrue(open, "$what closed the sheet, which said $heard")
            assertEquals(TYPED, text, what)
            assertEquals(1, tops.size, "$what moved the sheet: $tops")
        }

        /** Pulls the sheet down once by [by] from [at], after the stretch that iOS shows at the top of a scroll: it would take the pull for itself. */
        suspend fun pull(what: String, by: Float = 200f, at: Offset = middle) {
            frames(1.seconds)
            flick(at, by, ms = 160)
            rest()
            assertFalse(open, "$what did not close the sheet, whose text is at ${if (open) scrolled else 0f}")
            assertEquals(listOf("closed"), heard.toList(), what)
        }

        private companion object {
            @Composable
            fun Passphrase(heard: SnapshotStateList<String>) = PassphraseSheet(
                TYPED,
                ImportPassphraseCopy,
                CaptureGuard(CaptureClaim.HidesWhileRecording, hidden = false, screenshotTaken = false),
                onUse = { heard += "use $it" },
                onNone = { heard += "none" },
                onDismiss = { heard += "closed" },
            )
        }
    }

    private fun onSheet(test: suspend Sheet.() -> Unit): Unit = runBlocking {
        Sheet(currentCoroutineContext()).run {
            try {
                raise()
                test()
            } finally {
                close()
            }
        }
    }

    @Test
    fun aStrokeThatScrollsDownAndTurnsRoundPastTheTopKeepsTheSheet() = onSheet {
        forgetTops()
        land(middle)
        move(-80f, ms = 100)
        assertTrue(scrolled > 0f, "the stroke scrolled")
        move(200f, ms = 130)
        assertEquals(0f, scrolled, "it came back to the top")
        lift()
        stood("the stroke")
        pull("a pull from the top after it")
    }

    @Test
    fun aKeyboardThatClosesUnderAStrokeLeavesTheSheetOpenAndAGentleFlickThenClosesIt() = onSheet {
        toButtons()
        still()
        land(middle)
        move(40f, ms = 100)
        assertTrue(scrolled > 0f, "still scrolled down")
        closeKeyboard()
        assertEquals(0f, furthest, "the text fits")
        forgetTops()
        move(150f, ms = 100)
        lift()
        stood("the rest of the stroke")
        pull("a flick by 30", by = 30f)
    }

    @Test
    fun aSecondFingerPullsNoSheetWhileTheFirstRestsAfterItsStroke() = onSheet {
        toButtons()
        still()
        forgetTops()
        val at = middle
        land(at)
        move(100f, ms = 100)
        land(at + Offset(60f, 0f), finger = 2)
        move(150f, ms = 100, finger = 2)
        lift(finger = 2)
        frame()
        lift(finger = 1)
        stood("the second finger")
        // The first finger's stroke ends a little short of the top.
        read(-1_000f)
        pull("a pull from the top after it")
    }

    @Test
    fun aTapThatSlipsWorksOnTheEyeAndOnEachButtonWhileTheSheetIsScrolledDown() = runBlocking {
        for (atOnce in listOf(false, true)) for ((tag, answer) in mapOf(EYE to null, "cta_passphrase_use" to "use $TYPED", "cta_passphrase_none" to "none")) onSheet {
            fun took() = if (answer == null) revealed else !open
            toButtons()
            if (!atOnce) still()
            tap(center(tag))
            rest()
            // A tap while the text still scrolls only stops it, in every scroll, and the next one is taken.
            if (atOnce && !took()) {
                tap(center(tag))
                rest()
            }
            val case = "$tag, ${if (atOnce) "as the fling ends" else "at rest"}"
            assertTrue(took(), case)
            assertEquals(listOfNotNull(answer), heard.toList(), case)
        }
    }

    @Test
    fun theFieldTakesATapALongPressAndACursorDragWhileTheSheetIsScrolledDown() = onSheet {
        toButtons()
        still()
        forgetTops()
        val far = scrolled
        val field = node(FIELD).boundsInWindow
        val start = field.centerLeft + Offset(1f, 0f)
        tap(start, slip = Offset(0f, 2f))
        still()
        assertEquals(TextRange(0), cursor, "a tap at the start")
        tap(start + Offset(60f, 0f), slip = Offset(0f, 2f))
        still()
        assertEquals(TextRange(TYPED.length), cursor, "a tap after the text")
        land(start)
        hold()
        assertEquals(TextRange(0), cursor, "a long press at the start")
        move(0f, ms = 300, right = 60f)
        assertEquals(TextRange(TYPED.length), cursor, "the cursor follows the finger")
        lift()
        stood("a finger in the field")
        assertEquals(far, scrolled, "the text did not scroll")
    }

    @Test
    fun aPullOnTheHandleClosesTheSheetThoughItsTextIsScrolledDown() = onSheet {
        toButtons()
        still()
        pull("the handle", at = handle)
    }

    @Test
    fun aFastStrokeClosesNoSheetWhoseHandleAnotherFingerJustLetGo() = onSheet {
        toButtons()
        still()
        land(handle, finger = 2)
        move(60f, ms = 1_000, finger = 2)
        land(middle)
        move(200f, ms = 100)
        lift(finger = 2)
        frame()
        lift(finger = 1)
        rest()
        assertTrue(open, "the stroke closed the sheet, which said $heard")
        assertEquals(TYPED, text)
        pull("a pull from the top after it")
    }

    @Test
    fun aScreenReaderThatScrollsBackPastTheTopMovesNoSheetAndAPullStillClosesIt() = onSheet {
        read(1_000f)
        assertEquals(furthest, scrolled, "at the buttons")
        forgetTops()
        read(-1_000f)
        assertEquals(0f, scrolled, "at the top")
        stood("the scroll back")
        pull("a pull from the top after it")
    }

    @Test
    fun aStrokeThatTheSystemCancelsLeavesTheSheetOpenAndAPullStillClosesIt() = onSheet {
        toButtons()
        still()
        forgetTops()
        land(middle)
        move(200f, ms = 130)
        cancel()
        stood("the cancelled stroke")
        pull("a pull from the top after it")
    }
}

private const val SHEET = "sheet_passphrase"
private const val FIELD = "seed_passphrase_field"
private const val EYE = "seed_passphrase_eye"
private const val TYPED = "abcd"

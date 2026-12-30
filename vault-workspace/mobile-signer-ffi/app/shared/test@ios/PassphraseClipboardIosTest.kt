package com.mebit.app.feature.onboarding

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.uikit.LocalNativeTextInputContext
import androidx.compose.ui.unit.IntSize
import com.mebit.app.KeptFromClipboard
import com.mebit.app.data.FakeSecureStore
import com.mebit.app.data.OnboardingSession
import com.mebit.app.data.SavedWallet
import com.mebit.app.data.ffiImportSeedDraft
import com.mebit.app.ui.components.PhoneInHand
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/**
 * UIKit gets no copy and no cut of the passphrase, hidden or shown, on Import's real page. [PhoneInHand] stands in for UIKit and keeps what Compose
 * hands it: the menu, and what goes with each selection. The second way is a class that Compose keeps for itself, so the word field, which may
 * be copied, is looked at too: its test fails when an upgrade of Compose no longer goes these ways. No test here uses a copy or a paste it is
 * handed, because iOS asks the user before a program may read the clipboard, and a test program would wait for the answer for ever.
 */
@OptIn(InternalComposeUiApi::class)
class PassphraseClipboardIosTest {
    private class Page(test: CoroutineContext, private val field: String) : PhoneInHand(
        test, SHEET, field, IntSize(393, 852), step = 16.milliseconds,
        content = importPage(),
    ) {
        suspend fun openField(letters: String) {
            if (field == WORD) choose("seed_slot_0") else choose("seed_passphrase")
            until(field)
            rest()
            act(field, SemanticsActions.OnClick) { it() }
            keys(letters)
            rest()
            assertEquals(letters, text)
        }

        suspend fun selected(range: TextRange) {
            select(range.start, range.end)
            rest()
            assertEquals(range, cursor)
        }

        val start get() = node(field).boundsInWindow.centerLeft + Offset(12f, 0f)

        /** Two taps on a word select it and open the menu. */
        suspend fun doubleTap() {
            val before = menus.size
            repeat(2) { tap(start, slip = Offset(0f, 1f)) }
            rest()
            assertFalse(cursor.collapsed, "a double tap selects")
            assertTrue(menus.size > before, "a double tap opens the menu")
        }

        /** A long press puts the cursor under the finger, and one more where the cursor is opens the menu. */
        suspend fun longPress() {
            val before = menus.size
            repeat(2) {
                land(start)
                hold()
                lift()
                rest()
            }
            assertTrue(cursor.collapsed, "a long press selects nothing")
            assertTrue(menus.size > before, "a long press opens the menu")
        }

        private companion object {
            fun importPage(): @Composable () -> Unit {
                val session = OnboardingSession(SavedWallet(FakeSecureStore()))
                val draft = ffiImportSeedDraft()
                return { ImportSeedScreen(session, draft, onRestored = {}, onBack = null, onOpenCatalog = {}) }
            }
        }
    }

    private fun onField(field: String, letters: String, test: suspend Page.() -> Unit): Unit = runBlocking {
        Page(currentCoroutineContext(), field).run {
            try {
                openField(letters)
                test()
            } finally {
                close()
            }
        }
    }

    /** The passphrase as dots, then in letters. */
    private fun hiddenAndShown(test: suspend Page.(how: String) -> Unit) {
        for (shown in listOf(false, true)) onField(PASSPHRASE, SECRET) {
            if (shown) choose(EYE)
            assertEquals(shown, revealed)
            test(if (shown) "shown" else "hidden")
        }
    }

    @Test
    fun uiKitIsHandedNoCopyAndNoCutOfThePassphraseInEitherWay() = hiddenAndShown { how ->
        for (range in listOf(TextRange(0, SECRET.length), TextRange(0, 3), TextRange(2, 5))) selected(range)
        doubleTap()
        for ((way, all) in listOf("with a selection" to offered, "with the menu" to menus)) {
            assertTrue(all.isNotEmpty(), "$how: Compose hands UIKit nothing $way")
            for (what in all) {
                assertNull(what.copy, "$how: a copy $way")
                assertNull(what.cut, "$how: a cut $way")
                assertEquals(emptyList(), what.others, "$how: another item $way")
            }
        }
        assertEquals(SECRET, text, how)
    }

    /** What the test above would miss if Compose went another way: of the word field, UIKit is handed both in both ways. */
    @Test
    fun uiKitIsHandedACopyAndACutOfAWordInBothWays() = onField(WORD, "able") {
        doubleTap()
        for ((way, last) in listOf("with a selection" to offered.last(), "with the menu" to menus.last())) {
            assertNotNull(last.copy, "a copy $way")
            assertNotNull(last.cut, "a cut $way")
        }
    }

    /** Everything else that a field hands UIKit goes through as it is, also what this phone does not offer, as a paste with nothing to paste. */
    @Test
    fun whateverIsNoCopyAndNoCutReachesUiKit(): Unit = runBlocking {
        val copy = {}
        val cut = {}
        val paste = { check(true) }
        val selectAll = { check(true) }
        val autofill = { check(true) }
        var shown = false
        val phone = PhoneInHand(currentCoroutineContext(), SHEET, PASSPHRASE) {
            KeptFromClipboard { modifier ->
                val toolbar = LocalTextToolbar.current
                val context = LocalNativeTextInputContext.current
                LaunchedEffect(Unit) {
                    toolbar.showMenu(Rect.Zero, copy, paste, cut, selectAll)
                    toolbar.showMenu(Rect.Zero, copy, paste, cut, selectAll, autofill)
                    context.updateNativeTextInputEditMenuState(copy, paste, cut, selectAll, emptyList())
                    shown = true
                }
                Box(modifier)
            }
        }
        while (!shown) phone.frame()
        for ((what, fill) in phone.menus.zip(listOf(null, autofill)) + phone.offered.map { it to null }) {
            assertNull(what.copy)
            assertNull(what.cut)
            assertSame(paste, what.paste)
            assertSame(selectAll, what.selectAll)
            assertSame(fill, what.autofill)
        }
        assertEquals(2 to 1, phone.menus.size to phone.offered.size)
        phone.close()
    }

    @Test
    fun noShortcutCutsThePassphraseAndTheOtherKeysReachItsField() = hiddenAndShown { how ->
        selected(TextRange(0, SECRET.length))
        for (key in listOf(Key.C, Key.X, Key.Insert, Key.NumPadInsert, Key.Copy, Key.Cut)) for ((held, ctrl, cmd) in listOf(Triple("Ctrl", true, false), Triple("Cmd", false, true), Triple("nothing", false, false))) {
            // A letter with nothing held types itself, and on the phone the keyboard does that.
            if (held == "nothing" && (key == Key.C || key == Key.X)) continue
            key(key, ctrl = ctrl, cmd = cmd)
            rest()
            assertEquals(SECRET, text, "$how, $key with $held")
        }
        key(Key.DirectionLeft)
        rest()
        assertEquals(TextRange(0), cursor, "$how: the arrow ends the selection at its start")
        key(Key.DirectionRight)
        rest()
        key(Key.DirectionRight, shift = true)
        rest()
        assertEquals(TextRange(1, 2), cursor, "$how: the arrows move the cursor and select")
        key(Key.Backspace)
        rest()
        assertEquals(SECRET.removeRange(1, 2), text, "$how: Backspace deletes what is selected")
    }

    @Test
    fun aScreenReadersCopyAndCutDoNothing() {
        hiddenAndShown { how ->
            selected(TextRange(0, SECRET.length))
            for (key in listOf(SemanticsActions.CopyText, SemanticsActions.CutText)) {
                assertFalse(node(PASSPHRASE).config.getOrNull(key)?.action?.invoke() ?: false, "$how: ${key.name} says it was done")
                rest()
                assertEquals(SECRET, text, "$how: ${key.name}")
            }
        }
        // Compose offers neither for a field that was drawn as dots at first, even once it shows. It does for one that shows from the start.
        runBlocking {
            var value by mutableStateOf(TextFieldValue(SECRET, TextRange(0, SECRET.length)))
            val phone = PhoneInHand(currentCoroutineContext(), SHEET, PASSPHRASE) {
                KeptFromClipboard { kept -> BasicTextField(value, { value = it }, kept.testTag(PASSPHRASE)) }
            }
            phone.rest()
            for (key in listOf(SemanticsActions.CopyText, SemanticsActions.CutText)) {
                assertFalse(assertNotNull(phone.node(PASSPHRASE).config.getOrNull(key)?.action, key.name).invoke(), "${key.name} says it was done")
                phone.rest()
                assertEquals(SECRET, phone.text, key.name)
            }
            phone.close()
        }
    }

    @Test
    fun pasteSelectAllTheCursorAndTheEyeStillWork() = hiddenAndShown { how ->
        val asked = opened.toList()
        still()
        tap(start - Offset(11f, 0f), slip = Offset(0f, 2f))
        rest()
        assertEquals(TextRange(0), cursor, "$how: a tap at the start")
        keys("x")
        rest()
        val typed = "x$SECRET"
        assertEquals(typed, text, "$how: a letter goes where the cursor is")

        longPress()
        assertNotNull(menus.last().selectAll, "$how: select all").invoke()
        rest()
        assertEquals(TextRange(0, typed.length), cursor, "$how: select all in the menu")
        selected(TextRange(2, 4))
        assertNotNull(offered.last().selectAll, "$how: Cmd+A").invoke()
        rest()
        assertEquals(TextRange(0, typed.length), cursor, "$how: select all with a hardware keyboard")
        assertNotNull(node(PASSPHRASE).config.getOrNull(SemanticsActions.PasteText)?.action, "$how: a screen reader's paste")

        val before = revealed
        repeat(2) {
            choose(EYE)
            assertEquals(typed, text, "$how: the eye")
        }
        assertEquals(before, revealed, "$how: the eye goes there and back")
        assertEquals(asked, opened.toList(), "$how: the keyboard stays up")
    }

    private companion object {
        const val SHEET = "sheet_passphrase"
        const val PASSPHRASE = "seed_passphrase_field"
        const val EYE = "seed_passphrase_eye"
        const val WORD = "seed_input"
        const val SECRET = "Zorv 7"
    }
}

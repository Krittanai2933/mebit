package com.mebit.app.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.unit.IntSize
import com.mebit.app.CaptureClaim
import com.mebit.app.CaptureGuard
import com.mebit.app.data.FakeSecureStore
import com.mebit.app.data.NameTarget
import com.mebit.app.data.OnboardingSession
import com.mebit.app.data.SavedWallet
import com.mebit.app.data.ffiImportSeedDraft
import com.mebit.app.feature.keys.RenameSheet
import com.mebit.app.feature.onboarding.BackupWordsScreen
import com.mebit.app.feature.onboarding.ImportPassphraseCopy
import com.mebit.app.feature.onboarding.ImportSeedScreen
import com.mebit.app.feature.onboarding.PassphraseSheet
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/**
 * The passphrase sheet on its two real pages. A text that differs from the one it opened on is nowhere but in the sheet, and a wallet made or
 * imported without it is another wallet, so only the sheet's own buttons, the keyboard's Done and a cover close it then.
 */
class HeldSheetIosTest {
    /** What a page keeps: the passphrase that the wallet will be made with. */
    private class Kept(val where: String, val passphrase: () -> String, val page: @Composable () -> Unit)

    private fun import(set: String): Kept {
        val draft = ffiImportSeedDraft().apply { passphrase = set }
        val session = OnboardingSession(SavedWallet(FakeSecureStore()))
        return Kept("Import", { draft.passphrase }) { ImportSeedScreen(session, draft, onRestored = {}, onBack = null, onOpenCatalog = {}) }
    }

    private fun create(set: String): Kept {
        val session = OnboardingSession(SavedWallet(FakeSecureStore())).apply { generateThisDevice() }
        if (set.isNotEmpty()) session.changeNewKeyPassphrase(set)
        assertEquals(set, session.passphrase, "the new key's passphrase")
        return Kept("Create", { session.passphrase }) { BackupWordsScreen(session, onVerifiedReady = {}, onSkip = {}, onBack = null, onOpenCatalog = {}) }
    }

    /** The App Lock or the no-screen-lock block, which covers the page while it is [on]. */
    private class Cover {
        var on by mutableStateOf(false)
    }

    /** One phone with a page of [kept] and its sheet. */
    private class OnPage(test: CoroutineContext, val kept: Kept, size: IntSize, fontScale: Float, val cover: Cover = Cover()) :
        PhoneInHand(test, SHEET, FIELD, size, fontScale, FRAME, { CompositionLocalProvider(LocalCovered provides cover.on) { kept.page() } }) {
        /** Opens the sheet as the user does, and puts the keyboard up with a tap on its field. */
        suspend fun openSheet() {
            keyboard = 0
            choose(if (kept.passphrase().isEmpty()) "seed_passphrase" else "seed_passphrase_edit")
            until(FIELD)
            rest()
            act(FIELD, SemanticsActions.OnClick) { it() }
            act(FIELD, SemanticsActions.SetSelection) { it(text.length, text.length, true) }
            keyboard = 300
            rest()
            assertEquals(kept.passphrase(), text, "${kept.where}: the sheet opens on the passphrase that is set")
        }

        /** Types [letters] with the keyboard on the screen. */
        suspend fun type(letters: String) {
            keys(letters)
            rest()
        }

        suspend fun press(tag: String) {
            tap(center(tag))
            rest()
        }

        /** [way] of closing a sheet moves nothing on it, not for one frame, and takes no letter. */
        suspend fun staysUnder(way: Way) {
            val case = "${kept.where}, ${size.height} high, ${way.name}"
            val before = places
            val said = text
            forgetTops()
            way.run { go() }
            rest()
            assertTrue(open, "$case closed the sheet")
            assertEquals(1, tops.size, "$case moved the sheet: $tops")
            assertEquals(before, places, "$case left the sheet out of its place")
            assertEquals(said, text, case)
        }

        suspend fun closesUnder(way: Way, case: String) {
            val set = kept.passphrase()
            way.run { go() }
            rest()
            assertFalse(open, "${kept.where}, ${way.name}, $case: the sheet did not close")
            assertEquals(set, kept.passphrase(), "${kept.where}, ${way.name}, $case: the passphrase that was set")
        }

        /** The sheet is open in its place [before] with [says], and the app hears its button. */
        suspend fun usable(before: Map<String, Any>, says: String, case: String) {
            assertTrue(open, "${kept.where}, $case: the sheet is gone with what was typed")
            assertEquals(before, places, "${kept.where}, $case: the sheet is not whole or not in its place")
            assertEquals(says, text, "${kept.where}, $case")
            toButtons()
            press("cta_passphrase_use")
            assertFalse(open, "${kept.where}, $case: the button closes the sheet")
            assertEquals(says, kept.passphrase(), "${kept.where}, $case: the page has the text")
        }
    }

    private fun onEachPage(set: String = "", size: IntSize = TALL, fontScale: Float = 1f, test: suspend OnPage.() -> Unit): Unit = runBlocking {
        for (kept in listOf(import(set), create(set))) OnPage(currentCoroutineContext(), kept, size, fontScale).closing {
            openSheet()
            test()
        }
    }

    /** Closes the phone also after a failure. One that stays open goes on in the next test, and letters go missing there. */
    private suspend fun <T : PhoneInHand> T.closing(test: suspend T.() -> Unit) = try {
        test()
    } finally {
        close()
    }

    /** Pulls the sheet with a finger that goes down by [by] and stays on it. The sheet comes half as far here, as it is laid out once for each move. */
    private suspend fun PhoneInHand.pullHalf(at: Offset, by: Float) {
        val from = top
        land(at)
        move(by, ms = 1_500, steps = 90)
        assertEquals(by > 200f, top - from > (size.height - from) / 2, "a pull by $by came to $top, from $from")
        assertTrue(top > from, "a pull by $by moved the sheet")
    }

    /** A way to close a sheet that its user may not mean. */
    private class Way(val name: String, val go: suspend PhoneInHand.() -> Unit)

    private val pulls = listOf(
        Way("a slow pull on the text") { flick(middle, by = 850f, ms = 1_500) },
        Way("a long pull on the text") { flick(middle, by = 420f, ms = 500, steps = 30) },
        Way("a quick pull on the text") { flick(middle, by = 150f, ms = 60) },
        Way("a slow pull on the handle") { flick(handle, by = 850f, ms = 1_500) },
        Way("a long pull on the handle") { flick(handle, by = 600f, ms = 500, steps = 30) },
        Way("a quick pull on the handle") { flick(handle, by = 150f, ms = 60) },
    )
    private val tapOnHandle = Way("a tap on the handle") { tap(handle) }
    private val tapOutside = Way("a tap outside") { tap(Offset(size.width / 2f, 20f)) }
    private val back = Way("Back") { back() }
    private val escape = Way("Escape") { key(Key.Escape) }
    private val edgeSwipe = Way("the edge swipe") { edgeSwipe() }

    /** Every way that closes a sheet whose text is unchanged. */
    private val ways = pulls + tapOnHandle + tapOutside + back + escape + edgeSwipe

    @Test
    fun aChangedTextKeepsTheSheetWholeAndInItsPlaceUnderEveryWayOfClosingIt() {
        for (set in listOf("", SET)) onEachPage(set) {
            type(TYPED)
            for (way in ways) staysUnder(way)
            staysUnder(Way("an edge swipe that turns round") { edgeSwipe(finished = false) })
            // Again after all of them, so that nothing was kept back for later.
            for (way in ways.reversed()) staysUnder(way)
            assertEquals(set, kept.passphrase(), "${kept.where}: nothing reached the page yet")
            assertEquals(1, opened.size, "${kept.where}: the keyboard was never taken down")
        }
        // Its buttons are a scroll away here, and it has no page beside it to tap.
        onEachPage(size = SMALL) {
            type(TYPED)
            assertTrue(furthest >= 50f, "${kept.where}: the buttons are a scroll away, not $furthest")
            for (way in ways - tapOutside) staysUnder(way)
        }
    }

    @Test
    fun aHeldSheetOffersAScreenReaderNoWayToCloseItButItsButtons() = onEachPage {
        fun offers() = listOf(SemanticsActions.Dismiss, SemanticsActions.Collapse, SemanticsActions.Expand).filter { offers(it) }.map { it.name }
        assertEquals(listOf(SemanticsActions.Dismiss.name), offers(), "${kept.where}: before")
        type(TYPED)
        assertEquals(emptyList(), offers(), "${kept.where}: held")
    }

    @Test
    fun anUnchangedTextLeavesEveryWayOfClosingTheSheetAsItWas() {
        for (set in listOf("", SET)) onEachPage(set) {
            for (way in ways) {
                closesUnder(way, "nothing typed")
                openSheet()
            }
        }
    }

    @Test
    fun aTextPutBackAsItWasAndARefusedCharacterLetTheSheetCloseAgain() {
        for (set in listOf("", SET)) onEachPage(set) {
            for (way in listOf(pulls.last(), tapOnHandle, tapOutside, back, escape, edgeSwipe)) {
                type("x")
                staysUnder(way)
                backspace()
                rest()
                assertEquals(set, text)
                closesUnder(way, "put back")
                openSheet()
                type("ก")
                assertEquals(set, text, "the character is refused")
                closesUnder(way, "a refused character")
                openSheet()
            }
        }
    }

    @Test
    fun aPassphraseThatWasEmptiedKeepsTheSheetAndItsLastButtonThenRemovesIt() = onEachPage(SET) {
        repeat(SET.length) { backspace() }
        rest()
        assertEquals("", text)
        for (way in ways) staysUnder(way)
        assertEquals(SET, kept.passphrase(), "${kept.where}: still the one that was set")
        done()
        rest()
        assertTrue(open, "${kept.where}: Done has nothing to use")
        press("cta_passphrase_use")
        assertTrue(open, "${kept.where}: the button is off")
        press("cta_passphrase_none")
        assertFalse(open, "${kept.where}: the button closes the sheet")
        assertEquals("", kept.passphrase(), kept.where)
    }

    @Test
    fun bothButtonsAndDoneCloseAHeldSheetAndAnswerThePage() {
        for (set in listOf("", SET)) onEachPage(set) {
            for ((answer, answering) in listOf<Pair<String?, suspend OnPage.() -> Unit>>(
                null to { press("cta_passphrase_use") },
                null to { done() },
                "" to { press("cta_passphrase_none") },
            )) {
                type(TYPED)
                val typed = text
                answering()
                rest()
                assertFalse(open, "${kept.where}: answered")
                assertEquals(answer ?: typed, kept.passphrase(), kept.where)
                openSheet()
            }
        }
    }

    @Test
    fun aFirstLetterWhileTheSheetIsHalfPulledBringsItBackWholeAndUsable() = onEachPage {
        for ((part, by) in listOf("before half" to 90f, "past half" to 850f)) for (lifted in listOf(false, true)) for (from in listOf("its text", "its handle")) {
            val case = "pulled $part by $from, ${if (lifted) "just let go" else "still under the finger"}"
            val before = places
            pullHalf(if (from == "its text") middle else handle, by)
            if (lifted) {
                lift()
                frame()
            }
            assertTrue(open, "$case: the sheet is still there")
            keys("a")
            rest()
            if (!lifted) lift()
            rest()
            usable(before, "a", case)
            choose("seed_passphrase") // the check of the row clears the passphrase
            openSheet()
        }
    }

    /**
     * A letter that comes after any number of frames of the sheet's way out: each of them after Back, every fourth after the other ways. In the
     * very last one, when the sheet has long been below the screen, it goes with the sheet and the page stays as it was, just as for a letter one
     * frame later, which has no field to go to.
     */
    @Test
    fun aFirstLetterWhileTheSheetClosesBringsItBackWholeAndUsableAtEveryFrame() = onEachPage {
        for (way in listOf(pulls.last(), tapOnHandle, tapOutside, back, escape)) {
            var frames = 0
            while (true) {
                val case = "${way.name}, a letter $frames frames after it"
                val before = places
                way.run { go() }
                repeat(frames) { if (open) frame() }
                if (!open) break
                val below = top >= size.height
                keys("a")
                rest()
                if (!open && below) {
                    assertEquals("", kept.passphrase(), "$case: the page as it was")
                    openSheet()
                    way.run { go() }
                    repeat(frames + 1) { if (open) frame() }
                    assertFalse(open, "$case: lost before the last frame")
                    break
                }
                usable(before, "a", case)
                choose("seed_passphrase")
                openSheet()
                frames += if (way === back) 1 else 4
                assertTrue(frames < 60, "${way.name} never closes the sheet")
            }
            assertTrue(frames > 5, "${way.name} takes a while to close the sheet, not $frames frames")
            assertEquals("", kept.passphrase(), "${way.name} closed it with nothing set")
            openSheet()
        }
    }

    /** Material shrinks a sheet under this swipe, and one that is held before the swipe or the close after it ends would never get its size back. */
    @Test
    fun aFirstLetterDuringTheEdgeSwipeOrRightAfterItBringsTheSheetBackWhole() = onEachPage {
        for ((case, swipe) in listOf<Pair<String, suspend OnPage.() -> Unit>>(
            "after the swipe" to { edgeSwipe(); keys("a") },
            "during the swipe" to { edgeSwipe { keys("a") } },
            "during a swipe that turns round" to { edgeSwipe(finished = false) { keys("a") } },
        )) {
            val before = places
            swipe()
            rest()
            usable(before, "a", "a letter $case")
            choose("seed_passphrase")
            openSheet()
        }
    }

    /** The hold can end before the sheet is back in its place. It then goes on to one end or the other, and never stops between them. */
    @Test
    fun aLetterTakenBackAtOnceWhileTheSheetIsHalfPulledLeavesItWholeOrClosed() = onEachPage {
        for (by in listOf(90f, 850f)) for (lifted in listOf(false, true)) for (frames in listOf(0, 1, 3, 6, 10)) {
            val case = "${kept.where}, pulled by $by, ${if (lifted) "let go" else "held"}, taken back after $frames frames"
            val before = places
            pullHalf(handle, by)
            if (lifted) lift()
            keys("a")
            repeat(frames) { frame() }
            backspace()
            rest()
            if (!lifted) lift()
            rest()
            if (open) {
                assertEquals(before, places, "$case: the sheet stopped half way")
                closesUnder(back, case)
            }
            openSheet()
        }
    }

    /** While the sheet comes back it is on its way by itself, and whatever the user does then moves it too. */
    @Test
    fun aWayOfClosingWhileTheSheetComesBackLeavesAHeldSheetWholeAndClosesOneThatIsNot() = onEachPage {
        for ((by, away) in listOf(90f to 1, 850f to 6)) for (way in listOf(pulls.last(), tapOnHandle, tapOutside, back, escape, edgeSwipe)) for (frames in listOf(0, 2, 5)) {
            val case = "${kept.where}, pulled by $by, ${way.name} $frames frames later"
            val before = places
            suspend fun returning(letters: String) {
                pullHalf(handle, by)
                lift()
                keys(letters)
                repeat(away) { frame() }
                assertTrue(before != places, "$case: the sheet is on its way back")
            }
            returning("a")
            repeat(frames) { frame() }
            way.run { go() }
            rest()
            assertTrue(open, "$case closed a held sheet")
            assertEquals(before, places, "$case: a held sheet is not whole or not in its place")
            assertEquals("a", text, case)
            backspace()
            rest()

            returning("a")
            backspace()
            repeat(frames) { frame() }
            way.run { go() }
            rest()
            // The sheet slides away from under a finger on it, and it is still held until the next frame after the letter went.
            if (open && (frames == 0 || way === pulls.last() || way === tapOnHandle)) {
                assertEquals(before, places, "$case: the sheet stopped half way")
                closesUnder(back, case)
            }
            assertFalse(open, "$case left a sheet open that is not held")
            assertEquals("", kept.passphrase(), case)
            openSheet()
        }
    }

    /** The page may hear it again in the very last frame, when the sheet is below the screen and the page has not taken it away yet. */
    @Test
    fun aSecondBackWhileTheSheetClosesAsksThePageOnceToClose(): Unit = runBlocking {
        var frames = 0
        var twice = 0
        while (true) {
            val heard = mutableStateListOf<String>()
            var closed = false
            PhoneInHand(currentCoroutineContext(), SHEET, FIELD, TALL, step = FRAME) {
                if (heard.isEmpty()) PassphraseSheet(SET, ImportPassphraseCopy, NOT_CAPTURED, { heard += "use" }, { heard += "none" }, { heard += "closed" })
            }.closing {
                until(FIELD)
                rest()
                back()
                repeat(frames) { if (open) frame() }
                closed = !open
                val below = !closed && top >= size.height
                if (!closed) back()
                rest()
                if (below && heard.size == 2) twice++ else assertEquals(1, heard.size, "a second Back after $frames frames")
                assertEquals(setOf("closed"), heard.toSet())
            }
            if (closed) break
            frames++
            assertTrue(frames < 60, "Back never closes the sheet")
        }
        assertTrue(frames > 5, "the sheet takes a while to close, not $frames frames")
        assertTrue(twice <= 1, "only in the last frame, not in $twice")
    }

    /** It takes the swipe itself, so it keeps its size and its place until the finger lifts, and closes only then. */
    @Test
    fun anEdgeSwipeNeverShrinksThePassphraseSheetAndClosesItOnlyWhenItIsFinished() = onEachPage {
        val before = places
        forgetTops()
        repeat(2) { edgeSwipe(finished = false) { assertEquals(before, places, "${kept.where}: under the finger") } }
        rest()
        assertEquals(before, places, "${kept.where}: after a swipe that turned round")
        assertEquals(1, tops.size, "${kept.where}: the sheet moved: $tops")
        edgeSwipe { assertEquals(before, places, "${kept.where}: under the finger") }
        rest()
        assertFalse(open, "${kept.where}: a finished swipe closes it")
        openSheet()
        type("a")
        edgeSwipe { assertEquals(before, places, "${kept.where}: held, under the finger") }
        rest()
        assertEquals(before, places, "${kept.where}: held")
    }

    @Test
    fun theKeyboardComesAndGoesUnderAHeldSheetWhichStillClosesOnlyWithItsButtons() = onEachPage {
        val up = places
        type(TYPED)
        repeat(2) {
            closeKeyboard()
            val down = places
            assertTrue(down.getValue("cta_passphrase_none").bottom > size.height - 60f, "${kept.where}: the sheet came down with the keyboard")
            for (way in ways) staysUnder(way)
            assertEquals(down, places)
            keyboard = 300
            rest()
            assertEquals(up, places, "${kept.where}: the sheet is back over the keyboard")
            for (way in ways) staysUnder(way)
        }
        press("cta_passphrase_use")
        assertEquals(TYPED, kept.passphrase())
    }

    @Test
    fun aHeldSheetOnASmallScreenWithTheLargestTextScrollsToItsLastButton() = onEachPage(size = IntSize(320, 497), fontScale = 2f) {
        keyboard = 260
        rest()
        type(TYPED)
        assertFalse(whole("cta_passphrase_none"), "${kept.where}: taller than its room")
        forgetTops()
        toButtons()
        rest()
        assertTrue(whole("cta_passphrase_none"), "${kept.where}: the last button")
        // Back up to the field, with a finger that goes on past the top.
        repeat(8) {
            flick(middle, by = 180f, ms = 80)
            rest()
        }
        assertEquals(0f, scrolled, "${kept.where}: at the top")
        assertEquals(1, tops.size, "${kept.where}: the sheet moved: $tops")
        assertEquals(TYPED, text)
        toButtons()
        press("cta_passphrase_none")
        assertFalse(open, "${kept.where}: the last button works")
    }

    // The App Lock and the no-screen-lock block. What was typed goes with the sheet, and the page says that no passphrase, or the old one, is set.
    @Test
    fun aCoverClosesAHeldSheetAndThePageAfterItIsAsBeforeTheSheet() {
        for (set in listOf("", SET)) onEachPage(set) {
            for (case in listOf("held", "held and just pulled", "held, the keyboard down", "a letter before the frame of the cover")) {
                type(TYPED)
                if ("pulled" in case) pulls.last().run { go() }
                if ("keyboard" in case) closeKeyboard()
                if ("letter" in case) keys("z")
                cover.on = true
                rest()
                assertFalse(open, "${kept.where}, $case: nothing shows above the cover")
                cover.on = false
                rest()
                assertFalse(open, "${kept.where}, $case: the sheet does not come back")
                assertEquals(set, kept.passphrase(), "${kept.where}, $case")
                openSheet()
            }
        }
    }

    @Test
    fun quickLettersAreAllTakenAndTheSheetAndTheKeyboardStayAtTheFirstOne() {
        for (atOnce in listOf(true, false)) onEachPage {
            val asked = opened.toList()
            assertEquals(1, asked.size, "${kept.where}: the field asked for the keyboard once")
            forgetTops()
            // Typed, taken back, and typed again, so the sheet is held, let go and held.
            repeat(3) { round ->
                for (letter in QUICK) {
                    if (round == 1) backspace() else keys(letter.toString())
                    if (!atOnce) frame()
                }
            }
            rest()
            assertEquals(QUICK, text, "${kept.where}, all at once: $atOnce")
            assertEquals(1, tops.size, "${kept.where}: the sheet moved: $tops")
            assertEquals(asked, opened.toList(), "${kept.where}: a new request takes the keyboard down and up again")
            press("cta_passphrase_use")
            assertEquals(QUICK, kept.passphrase(), kept.where)
        }
    }

    /** The rename sheet, whose name can be typed again, so it is never held. */
    private fun onRenameSheet(test: suspend PhoneInHand.(heard: () -> String?) -> Unit): Unit = runBlocking {
        var heard by mutableStateOf<String?>(null)
        PhoneInHand(currentCoroutineContext(), "sheet_rename", "rename_field", TALL, step = FRAME) {
            if (heard == null) RenameSheet(NameTarget.SingleSig("sig_1"), "Wallet 1", onSave = { heard = "save $it"; null }, onDismiss = { heard = "closed" })
        }.closing {
            until("rename_field")
            rest()
            keys(" x")
            rest()
            assertEquals("Wallet 1 x", text)
            test { heard }
        }
    }

    @Test
    fun aSheetThatIsNeverHeldClosesInEveryWayWithItsTextChanged() {
        for (way in ways) onRenameSheet { heard ->
            way.run { go() }
            rest()
            assertFalse(open, "${way.name} did not close the rename sheet")
            assertEquals("closed", heard(), way.name)
        }
    }

    /** Only a sheet that can be held takes Back itself. */
    @Test
    fun aSheetThatIsNeverHeldKeepsMaterialsOwnShrinkUnderAnEdgeSwipe() = onRenameSheet { heard ->
        val before = places
        edgeSwipe(finished = false) { assertTrue(before != places, "the sheet shrinks under the finger") }
        rest()
        assertEquals(before, places, "a swipe that turned round gives it its size back")
        edgeSwipe()
        rest()
        assertFalse(open, "a finished swipe closes it")
        assertEquals("closed", heard())
    }

    private companion object {
        const val SHEET = "sheet_passphrase"
        const val FIELD = "seed_passphrase_field"
        const val TYPED = "abcd"
        const val SET = "old one"
        const val QUICK = "qwerty"

        val NOT_CAPTURED = CaptureGuard(CaptureClaim.HidesWhileRecording, hidden = false, screenshotTaken = false)

        /** One frame of a 60 Hz screen. */
        val FRAME = 16.milliseconds

        /** An iPhone 15, where the page shows beside the sheet, and a phone where the sheet fills the screen. */
        val TALL = IntSize(393, 852)
        val SMALL = IntSize(360, 640)
    }
}

package com.mebit.app.feature.onboarding

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.autofill.ContentDataType
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.PlatformTextInputSession
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.input.BackspaceCommand
import androidx.compose.ui.text.input.CommitTextCommand
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Density
import com.mebit.app.data.FakeSecureStore
import com.mebit.app.data.ImportSeedDraft
import com.mebit.app.data.OnboardingSession
import com.mebit.app.data.SavedWallet
import com.mebit.app.data.ffiImportSeedDraft
import com.mebit.app.feature.keys.PairingCodeBlock
import com.mebit.app.navigation.SourceResources
import com.mebit.app.ui.theme.MebitTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.ExperimentalResourceApi
import org.jetbrains.compose.resources.LocalResourceReader
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * The fields that take recovery words and the passphrase, on their real pages, and what they ask of the iPhone's keyboard, and the Safe 7's
 * code field, which is only kept from autofill. The Android side is in SecretFieldAndroidTest and SecretFieldRuleTest, because the host JVM
 * draws no page.
 */
@OptIn(ExperimentalComposeUiApi::class)
class SecretFieldIosTest {
    /** Stands in for the iPhone's keyboard: it keeps every request to open it, and types through the last one as UIKit's text input does. */
    private class Keyboard : PlatformTextInputInterceptor {
        val opened = mutableListOf<PlatformTextInputMethodRequest>()

        override suspend fun interceptStartInputMethod(request: PlatformTextInputMethodRequest, nextHandler: PlatformTextInputSession): Nothing {
            opened += request
            nextHandler.startInputMethod(request)
        }

        /** One key for each letter, all of them before the next frame, which is faster than a finger. */
        fun keys(text: String) = text.forEach { opened.last().onEditCommand(listOf(CommitTextCommand(it.toString(), 1))) }

        fun paste(text: String) = opened.last().onEditCommand(listOf(CommitTextCommand(text, 1)))

        fun backspace() = opened.last().onEditCommand(listOf(BackspaceCommand()))

        fun action(key: ImeAction) = assertNotNull(opened.last().onImeAction, "the keyboard's action key does something").invoke(key)
    }

    /** Takes the place of the switch a page puts the keyboard up and away with, and keeps what the page and its fields ask of it. */
    private class Switch : SoftwareKeyboardController {
        val asked = mutableListOf<String>()

        override fun show() {
            asked += UP
        }

        override fun hide() {
            asked += AWAY
        }
    }

    /** A page whose effects run on [test]'s own thread between two frames, as they do in the app: the word field takes the focus in one. */
    @OptIn(ExperimentalResourceApi::class)
    private class Page(test: CoroutineContext, val keyboard: Keyboard = Keyboard(), content: @Composable () -> Unit) {
        val switch = Switch()
        private val scene = ImageComposeScene(393, 1_400, Density(1f), coroutineContext = test.minusKey(Job)) {
            CompositionLocalProvider(LocalResourceReader provides SourceResources, LocalSoftwareKeyboardController provides switch) {
                MebitTheme { InterceptPlatformTextInput(keyboard, content) }
            }
        }
        private val frames = TimeSource.Monotonic.markNow()

        private fun nodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }

        fun tags(): List<String> = nodes().mapNotNull { it.config.getOrNull(SemanticsProperties.TestTag) }

        fun node(tag: String): SemanticsNode = nodes().first { it.config.getOrNull(SemanticsProperties.TestTag) == tag }

        /** What [tag]'s field shows, dots and all. */
        fun shown(tag: String): String = assertNotNull(node(tag).config.getOrNull(SemanticsProperties.EditableText), "$tag is a field").text

        suspend fun settle() = repeat(20) {
            scene.render(frames.elapsedNow().inWholeNanoseconds)
            delay(16.milliseconds)
        }

        private suspend fun see(tag: String) {
            val began = TimeSource.Monotonic.markNow()
            while (tag !in tags()) {
                assertTrue(began.elapsedNow() < 10.seconds, "$tag never showed, only ${tags()}")
                settle()
            }
        }

        suspend fun tap(tag: String) {
            see(tag)
            assertNotNull(node(tag).config.getOrNull(SemanticsActions.OnClick)?.action, "$tag takes a tap").invoke()
            settle()
        }

        /** Puts a finger on [tag], [x] of the way across it, and says what that asked of the keyboard. What lies on top takes the finger. */
        suspend fun press(tag: String, x: Float = 0.5f): List<String> {
            see(tag)
            switch.asked.clear()
            val place = node(tag).boundsInRoot
            val at = Offset(place.left + place.width * x, place.center.y)
            for (type in listOf(PointerEventType.Press, PointerEventType.Release)) {
                scene.sendPointerEvent(type, at, timeMillis = frames.elapsedNow().inWholeMilliseconds, type = PointerType.Touch)
                settle()
            }
            return switch.asked.toList()
        }

        fun close() = scene.close()
    }

    private suspend fun importPage(draft: ImportSeedDraft = ffiImportSeedDraft()): Page =
        Page(currentCoroutineContext()) { ImportSeedScreen(OnboardingSession(SavedWallet(FakeSecureStore())), draft, onRestored = {}, onBack = null, onOpenCatalog = {}) }

    private suspend fun createPage(): Page {
        val session = OnboardingSession(SavedWallet(FakeSecureStore())).apply { generateThisDevice() }
        return Page(currentCoroutineContext()) { BackupWordsScreen(session, onVerifiedReady = {}, onSkip = {}, onBack = null, onOpenCatalog = {}) }
    }

    /** Opens each secret field of the app as the user does, and hands over its page, its tag and its key. */
    private suspend fun eachField(check: suspend (where: String, page: Page, tag: String, key: ImeAction) -> Unit) {
        importPage().run {
            tap("seed_slot_0")
            check("word 1", this, "seed_input", ImeAction.Next)
            tap("seed_slot_23")
            check("word 24", this, "seed_input", ImeAction.Done)
            close()
        }
        for ((where, page) in listOf("Import's sheet" to importPage(), "Create's sheet" to createPage())) page.run {
            tap("seed_passphrase")
            tap(PASSPHRASE)
            check(where, this, PASSPHRASE, ImeAction.Done)
            tap("seed_passphrase_eye")
            check("$where with the eye open", this, PASSPHRASE, ImeAction.Done)
            close()
        }
    }

    /**
     * Compose turns a password type into iOS's secure entry and its passwords bar, and platform options can ask for both by name, so the
     * plain ASCII type and no platform options are what keeps them off.
     */
    @Test
    fun everySecretFieldAsksForEnglishKeysWithNoHelpAndNoPasswordsBar(): Unit = runBlocking {
        eachField { where, page, _, key ->
            val asked = assertNotNull(page.keyboard.opened.lastOrNull(), "$where opened the keyboard").imeOptions
            assertEquals(KeyboardType.Ascii, asked.keyboardType, where)
            assertFalse(asked.autoCorrect, "$where: autocorrect")
            assertEquals(KeyboardCapitalization.None, asked.capitalization, where)
            assertEquals(key, asked.imeAction, where)
            assertTrue(asked.singleLine, "$where: one line")
            assertNull(asked.platformImeOptions, "$where: platform options")
        }
    }

    /** The code is common to both platforms. Android's autofill is what reads it: Compose tells it of any field that does not say None. */
    @Test
    fun everySecretFieldIsKeptFromAutofill(): Unit = runBlocking {
        eachField { where, page, tag, _ ->
            val says = page.node(tag).config
            assertEquals(ContentDataType.None, says.getOrNull(SemanticsProperties.ContentDataType), where)
            assertNull(says.getOrNull(SemanticsProperties.ContentType), "$where: a password, a name or any other kind")
        }
    }

    @Test
    fun theWordFieldKeepsOneKeyboardWhileItMovesFromSlotToSlot(): Unit = runBlocking {
        val draft = ffiImportSeedDraft()
        val page = importPage(draft)
        page.tap("seed_slot_0")
        val first = page.keyboard.opened.single()
        for (slot in 0..21) {
            page.keyboard.keys("aba")
            page.settle()
            assertTrue("seed_suggestion_0" in page.tags(), "slot ${slot + 1} lists its words")
            if (slot % 2 == 0) page.keyboard.action(ImeAction.Next) else page.tap("seed_suggestion_0")
            page.settle()
            assertEquals("abandon" to slot + 1, draft.slots[slot] to draft.active)
        }
        page.tap("seed_slot_4")
        assertEquals(listOf(first), page.keyboard.opened.toList(), "a new request takes the keyboard down and up again")
        page.close()
    }

    /**
     * Android's Back puts the keyboard away and leaves the field its focus, and asking for a focus it has brings nothing up. So a tap has to
     * ask for the keyboard too, whether the keyboard is up or not, as long as the keyboard's key stays the same.
     */
    @Test
    fun aTapThatKeepsTheKeyAsksForTheKeyboard(): Unit = runBlocking {
        val draft = ffiImportSeedDraft()
        val page = importPage(draft)
        page.press("seed_slot_0")
        assertTrue("seed_input" in page.tags(), "the field is on the page and has its focus from here on")
        for (slot in listOf(3, 15, 22, 0, 23)) {
            val moved = page.press("seed_slot_$slot")
            if (slot != 23) assertEquals(listOf(UP), moved, "slot ${slot + 1}, from another one")
            assertEquals(slot, draft.active)
            assertEquals(listOf(UP), page.press("seed_slot_$slot", x = 0.08f), "slot ${slot + 1} again, on its number")
            assertEquals(listOf(UP), page.press("seed_slot_$slot"), "slot ${slot + 1} again, on its word")
            assertEquals(slot, draft.active)
        }
        page.close()
    }

    /**
     * The last slot's key says Done and every other one's Next. Compose ends one input session and starts another when the key changes, and the
     * start brings the keyboard up. A request of the page's own on top of that can leave Android's keyboard down.
     */
    @Test
    fun aTapToOrFromTheLastSlotOnlyStartsANewSession(): Unit = runBlocking {
        val draft = ffiImportSeedDraft()
        val page = importPage(draft)
        page.press("seed_slot_0")
        for (slot in listOf(23, 0, 23, 1, 23, 15, 23, 22)) {
            val from = draft.active
            val sessions = page.keyboard.opened.size
            assertEquals(emptyList(), page.press("seed_slot_$slot"), "slot ${from + 1} to slot ${slot + 1}")
            assertEquals(slot, draft.active)
            val key = if (slot == 23) ImeAction.Done else ImeAction.Next
            assertEquals(listOf(key), page.keyboard.opened.drop(sessions).map { it.imeOptions.imeAction }, "slot ${from + 1} to slot ${slot + 1}")
        }
        page.close()
    }

    @Test
    fun aPickedWordAsksForTheKeyboardUnlessTheLastSlotIsNext(): Unit = runBlocking {
        val draft = ffiImportSeedDraft()
        val page = importPage(draft)
        page.press("seed_slot_0")
        for (slot in 0..22) {
            page.keyboard.keys("aba")
            page.settle()
            val asks = if (slot < 22) listOf(UP) else emptyList()
            assertEquals(asks, page.press("seed_suggestion_0"), "the word picked for slot ${slot + 1}")
            assertEquals("abandon" to slot + 1, draft.slots[slot] to draft.active)
        }
        val keys = page.keyboard.opened.map { it.imeOptions.imeAction }
        assertEquals(listOf(ImeAction.Next, ImeAction.Done), keys, "one session up to slot 23, and the last slot's own")
        page.close()
    }

    /** The warning or the button has to show, so nothing may bring the keyboard back once the entry is over. */
    @Test
    fun theWordPickedForTheLastSlotOnlyPutsTheKeyboardAway(): Unit = runBlocking {
        val draft = ffiImportSeedDraft()
        val page = importPage(draft)
        page.press("seed_slot_0")
        page.keyboard.paste(WORDS.dropLast(1).joinToString(" ", postfix = " "))
        page.settle()
        assertEquals(23, draft.active)
        val offered = draft.dropdown.first()
        assertEquals(listOf(AWAY), page.press("seed_suggestion_0"))
        assertEquals(WORDS.dropLast(1) + offered, draft.words())
        assertTrue(draft.committed && draft.canImport)
        assertFalse("seed_input" in page.tags(), "the entry is over")

        // The last slot is still the one the page was on, so the key changes here too.
        val sessions = page.keyboard.opened.size
        assertEquals(emptyList(), page.press("seed_slot_5"))
        assertTrue("seed_input" in page.tags())
        assertEquals(listOf(ImeAction.Next), page.keyboard.opened.drop(sessions).map { it.imeOptions.imeAction }, "a tap starts it again")
        page.close()
    }

    /** A new request to open the keyboard takes it down and up again, and a letter typed meanwhile is lost. */
    @Test
    fun fingersFromSlotToSlotKeepTheKeyboardAndEveryLetter(): Unit = runBlocking {
        val draft = ffiImportSeedDraft()
        val page = importPage(draft)
        page.press("seed_slot_0")
        val first = page.keyboard.opened.single()
        val order = WORDS.indices.sortedBy { it * 7 % 23 } - 23
        val asked = mutableListOf<String>()
        for (slot in order) {
            asked += page.press("seed_slot_$slot")
            page.keyboard.keys(WORDS[slot])
            page.settle()
            assertEquals(WORDS[slot], page.shown("seed_input"), "slot ${slot + 1}")
        }
        assertEquals(WORDS.dropLast(1) + "", draft.words())
        assertEquals(setOf(UP), asked.toSet(), "nothing puts it away on the way")
        assertEquals(listOf(first), page.keyboard.opened.toList(), "the keyboard of the first slot serves them all")
        page.close()
    }

    @Test
    fun wordsTypedKeyByKeyFillEverySlotAndTheLastPutsTheKeyboardAway(): Unit = runBlocking {
        val draft = ffiImportSeedDraft()
        val page = importPage(draft)
        page.tap("seed_slot_0")
        for (word in WORDS) {
            page.keyboard.keys(word)
            page.settle()
            assertEquals(word, page.shown("seed_input"))
            page.keyboard.action(page.keyboard.opened.last().imeOptions.imeAction)
            page.settle()
        }
        assertEquals(WORDS, draft.words())
        assertTrue(draft.committed && draft.canImport)
        assertFalse("seed_input" in page.tags(), "the entry is over")
        assertEquals(listOf(UP, AWAY), page.switch.asked.toList(), "up for the tap on the first slot, away after the last word")
        page.close()
    }

    @Test
    fun wordsPastedIntoTheFirstSlotFillThemAll(): Unit = runBlocking {
        val draft = ffiImportSeedDraft()
        val page = importPage(draft)
        page.tap("seed_slot_0")
        page.keyboard.paste(WORDS.joinToString(" "))
        page.settle()
        assertEquals(WORDS, draft.words())
        assertTrue(draft.canImport)
        assertEquals(listOf(UP, AWAY), page.switch.asked.toList(), "up for the tap, away after the last word")
        page.close()
    }

    @Test
    fun thePassphraseTakesEveryKeyInOrderHidesItAndRefusesAThaiLetter(): Unit = runBlocking {
        val draft = ffiImportSeedDraft()
        val page = importPage(draft)
        page.tap("seed_passphrase")
        page.tap(PASSPHRASE)
        val made = "Zorv 7 #mix~\"q\\ "
        page.keyboard.keys(made)
        page.settle()
        assertEquals("\u2022".repeat(made.length), page.shown(PASSPHRASE), "dots only")
        val asked = page.keyboard.opened.toList()

        page.tap("seed_passphrase_eye")
        assertEquals(made, page.shown(PASSPHRASE))
        page.keyboard.keys("ก!")
        page.settle()
        assertEquals("$made!", page.shown(PASSPHRASE), "the Thai letter is dropped and the key after it is not")
        page.keyboard.backspace()
        page.settle()
        page.tap("seed_passphrase_eye")
        assertEquals("\u2022".repeat(made.length), page.shown(PASSPHRASE))
        assertEquals(asked, page.keyboard.opened.toList(), "the eye leaves the keyboard up")

        page.keyboard.action(ImeAction.Done)
        page.settle()
        assertEquals(made, draft.passphrase)
        assertFalse(PASSPHRASE in page.tags(), "Done uses it and closes the sheet")
        page.close()
    }

    @Test
    fun theSafe7CodeFieldIsKeptFromAutofillAndKeepsItsDigitKeys(): Unit = runBlocking {
        var code by mutableStateOf("")
        val page = Page(currentCoroutineContext()) { Column { PairingCodeBlock(forgot = false, code = code) { code = it } } }
        page.tap(PAIRING_CODE)
        assertEquals(ContentDataType.None, page.node(PAIRING_CODE).config.getOrNull(SemanticsProperties.ContentDataType))
        assertEquals(KeyboardType.NumberPassword, page.keyboard.opened.single().imeOptions.keyboardType)
        page.keyboard.keys("12a34567")
        page.settle()
        assertEquals("123456", code, "six digits and nothing else")
        page.close()
    }

    private companion object {
        const val PASSPHRASE = "seed_passphrase_field"
        const val PAIRING_CODE = "hw_pairing_code"
        const val UP = "up"
        const val AWAY = "away"

        /** The last test vector of BIP-39, whose words differ from each other, so that one in a wrong slot shows. */
        val WORDS = (
            "hamster diagram private dutch cause delay private meat slide toddler razor book " +
                "happy fancy gospel tennis maple dilemma loan word shrug inflict delay length"
        ).split(" ")
    }
}

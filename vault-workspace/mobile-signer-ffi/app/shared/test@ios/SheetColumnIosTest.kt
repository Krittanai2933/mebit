package com.mebit.app.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.platform.FrameRecomposer
import androidx.compose.ui.platform.LocalPlatformWindowInsets
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.PlatformInsets
import androidx.compose.ui.platform.PlatformWindowInsets
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeScenePointer
import androidx.compose.ui.semantics.AccessibilityAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import com.mebit.app.CaptureClaim
import com.mebit.app.CaptureGuard
import com.mebit.app.feature.onboarding.ImportPassphraseCopy
import com.mebit.app.feature.onboarding.PassphraseSheet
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
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * Fingers on the passphrase sheet of a phone of 360 by 640 whose keyboard is up, so its buttons are a scroll away. NavHostIosTest flicks every
 * long sheet with one finger. Here a stroke turns round, a second finger lands, the keyboard closes and the system cancels.
 */
class SheetColumnIosTest {
    /** The sheet, open with [TYPED] in its field. [heard] is what the page heard from it. */
    @OptIn(InternalComposeUiApi::class, ExperimentalResourceApi::class)
    private class Sheet(test: CoroutineContext) {
        val heard = mutableStateListOf<String>()
        private var keyboard by mutableStateOf(300)

        private val owners = mutableListOf<SemanticsOwner>()
        private val recomposer = FrameRecomposer(test.minusKey(Job))
        private val phone = object : PlatformContext by PlatformContext.Empty(), PlatformContext.SemanticsOwnerListener {
            override val semanticsOwnerListener get() = this
            override val windowInfo = object : WindowInfo {
                override val isWindowFocused = true
                override val containerSize = SIZE
            }
            override fun onSemanticsOwnerAppended(semanticsOwner: SemanticsOwner) { owners += semanticsOwner }
            override fun onSemanticsOwnerRemoved(semanticsOwner: SemanticsOwner) { owners -= semanticsOwner }
            override fun onSemanticsChange(semanticsOwner: SemanticsOwner) = Unit
            override fun onLayoutChange(semanticsOwner: SemanticsOwner, semanticsNodeId: Int) = Unit
        }

        // An ImageComposeScene, which NavHostIosTest runs its pages in, hides its scene, and only the scene can cancel a touch.
        private val scene = CanvasLayersComposeScene(recomposer, Density(1f), size = SIZE, platformContext = phone).apply {
            setContent {
                val insets = object : PlatformWindowInsets { override val ime = PlatformInsets(getBottom = { keyboard }) }
                CompositionLocalProvider(LocalResourceReader provides SourceResources, LocalPlatformWindowInsets provides insets) {
                    MebitTheme { if (heard.isEmpty()) Passphrase() }
                }
            }
        }

        @Composable
        private fun Passphrase() = PassphraseSheet(
            "",
            ImportPassphraseCopy,
            CaptureGuard(CaptureClaim.HidesWhileRecording, hidden = false, screenshotTaken = false),
            onUse = { heard += "use $it" },
            onNone = { heard += "none" },
            onDismiss = { heard += "closed" },
        )

        private val began = TimeSource.Monotonic.markNow()
        private val fingers = mutableMapOf<Int, Offset>()
        private var clock = 0L

        /** Each place where the sheet's text began since [forgetTops]. The sheet's own node is the whole window, which never moves. */
        private val tops = mutableSetOf<Float>()

        private fun nodes(): List<SemanticsNode> = owners.toList().flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
        private fun nodeOrNull(tag: String) = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag }
        fun node(tag: String): SemanticsNode = assertNotNull(nodeOrNull(tag), "$tag shows")
        fun center(tag: String): Offset = node(tag).boundsInWindow.run { assertTrue(height > 0, "$tag is in view"); center }

        val open get() = nodeOrNull(SHEET) != null
        val text get() = node(FIELD).config[SemanticsProperties.InputText].text
        val cursor get() = node(FIELD).config[SemanticsProperties.TextSelectionRange]
        val revealed get() = node("seed_passphrase_eye").config[SemanticsProperties.ContentDescription].single() == "ซ่อน passphrase"
        private val column get() = generateSequence(listOf(node(SHEET))) { row -> row.flatMap { it.children }.ifEmpty { null } }.flatten()
            .first { SemanticsProperties.VerticalScrollAxisRange in it.config }
        val scrolled get() = column.config[SemanticsProperties.VerticalScrollAxisRange].value()
        val furthest get() = column.config[SemanticsProperties.VerticalScrollAxisRange].maxValue()

        suspend fun frame() {
            recomposer.performFrame(began.elapsedNow().inWholeNanoseconds)
            scene.measureAndLayout()
            if (open) tops += column.positionInRoot.y
            delay(8.milliseconds)
        }

        /** Draws frames until nothing moved for ten of them. */
        suspend fun rest() {
            val start = TimeSource.Monotonic.markNow()
            var last = emptyList<Float>()
            var still = 0
            while (still < 10) {
                assertTrue(start.elapsedNow() < 10.seconds, "the screen never came to rest")
                frame()
                val now = nodes().map { it.positionInRoot.y }
                still = if (now == last) still + 1 else 0
                last = now
            }
        }

        private suspend fun frames(time: Duration) {
            val start = TimeSource.Monotonic.markNow()
            while (start.elapsedNow() < time) frame()
        }

        /** Until a scroll has ended. It goes on for a moment after its last move that shows, when a finger that lands takes hold of the text at once. */
        suspend fun still() {
            rest()
            frames(500.milliseconds)
        }

        /** The finger stays down long enough for a long press. */
        suspend fun hold() = frames(800.milliseconds)

        suspend fun raise() {
            while (!open) frame()
            rest()
            act(FIELD, SemanticsActions.RequestFocus) { it() }
            act(FIELD, SemanticsActions.SetText) { it(AnnotatedString(TYPED)) }
            assertTrue(furthest >= 50f, "the buttons are a scroll away, not $furthest")
        }

        private suspend fun <T : Function<Boolean>> act(tag: String, key: SemanticsPropertyKey<AccessibilityAction<T>>, call: (T) -> Unit) {
            call(assertNotNull(node(tag).config[key].action))
            rest()
        }

        suspend fun closeKeyboard() {
            keyboard = 0
            rest()
        }

        /** Scrolls by [way] as a screen reader does, with no finger and no lift. */
        suspend fun read(way: Float) {
            assertNotNull(column.config[SemanticsActions.ScrollBy].action).invoke(0f, way)
            rest()
        }

        private fun send(type: PointerEventType, lifted: Int? = null) = scene.sendPointerEvent(
            type,
            fingers.map { (id, at) -> ComposeScenePointer(PointerId(id.toLong()), at, pressed = id != lifted, type = PointerType.Touch) },
            timeMillis = clock,
        )

        /** Lands [finger] at [at], after every event before it. */
        suspend fun land(at: Offset, finger: Int = 1) {
            clock = maxOf(clock + 1, began.elapsedNow().inWholeMilliseconds)
            fingers[finger] = at
            send(PointerEventType.Press)
            frame()
        }

        /** Moves [finger] down by [down] in [ms] of the events' own time, however long a frame takes here, because the speed at the lift decides a flick. */
        suspend fun move(down: Float, ms: Int, finger: Int = 1, right: Float = 0f) {
            val from = fingers.getValue(finger)
            val start = clock
            for (step in 1..10) {
                fingers[finger] = from + Offset(right, down) * (step / 10f)
                clock = start + ms * step / 10
                send(PointerEventType.Move)
                frame()
            }
        }

        fun lift(finger: Int = 1) {
            send(PointerEventType.Release, lifted = finger)
            fingers -= finger
        }

        /** What the system does when it takes the touch for itself. */
        fun cancel() {
            scene.cancelPointerInput()
            fingers.clear()
        }

        /** A tap that slips by [slip] while the finger is down. */
        suspend fun tap(at: Offset, slip: Offset = Offset(3f, 4f)) {
            land(at)
            move(slip.y, ms = 60, right = slip.x)
            lift()
        }

        /** Scrolls to the buttons with a finger, and stops as soon as they are there. */
        suspend fun toButtons() {
            var flicks = 0
            while (scrolled < furthest) {
                assertTrue(flicks++ < 5, "never at the buttons, at $scrolled of $furthest")
                land(column.boundsInWindow.center)
                move(-120f, ms = 100)
                lift()
                val lifted = TimeSource.Monotonic.markNow()
                while (scrolled < furthest && lifted.elapsedNow() < 1.seconds) frame()
            }
        }

        val middle get() = column.boundsInWindow.center
        val handle get() = node(SHEET).boundsInWindow.topCenter + Offset(0f, 24f)

        fun forgetTops() = tops.clear()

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
            land(at)
            move(by, ms = 160)
            lift()
            rest()
            assertFalse(open, "$what did not close the sheet, whose text is at ${if (open) scrolled else 0f}")
            assertEquals(listOf("closed"), heard.toList(), what)
        }

        fun close() {
            scene.close()
            recomposer.close()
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

private val SIZE = IntSize(360, 640)
private const val SHEET = "sheet_passphrase"
private const val FIELD = "seed_passphrase_field"
private const val EYE = "seed_passphrase_eye"
private const val TYPED = "abcd"

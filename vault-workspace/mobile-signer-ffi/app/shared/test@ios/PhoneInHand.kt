package com.mebit.app.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.platform.DefaultArchitectureComponentsOwner
import androidx.compose.ui.platform.FrameRecomposer
import androidx.compose.ui.platform.LocalPlatformWindowInsets
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.PlatformInsets
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.PlatformWindowInsets
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.platform.UIKitNativeTextInputContext
import androidx.compose.ui.platform.UIKitNativeTextInputContextMenuCustomAction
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
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.BackspaceCommand
import androidx.compose.ui.text.input.CommitTextCommand
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.SetSelectionCommand
import androidx.compose.ui.uikit.LocalNativeTextInputContext
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEvent
import com.mebit.app.navigation.SourceResources
import com.mebit.app.ui.theme.MebitTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.ExperimentalResourceApi
import org.jetbrains.compose.resources.LocalResourceReader
import kotlin.coroutines.CoroutineContext
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * A phone of [size] that shows [content], with fingers on it, its keyboard, a hardware keyboard and the swipe from its edge. [sheet] and
 * [field] are the tags of the sheet a test is about and of the sheet's text field. Frames come as fast as this host draws them, or [step] apart
 * by their own clock, which makes an animation the same in every run.
 */
@OptIn(InternalComposeUiApi::class, ExperimentalComposeUiApi::class, ExperimentalResourceApi::class)
internal open class PhoneInHand(
    test: CoroutineContext,
    private val sheet: String,
    private val field: String,
    val size: IntSize = IntSize(360, 640),
    fontScale: Float = 1f,
    private val step: Duration? = null,
    content: @Composable () -> Unit,
) {
    /** How high the keyboard on the screen stands. */
    var keyboard by mutableStateOf(300)

    /** Each request to open the keyboard, oldest first. A second one takes the keyboard down and up again. */
    val opened = mutableListOf<PlatformTextInputMethodRequest>()

    /** The one of [opened] that the keyboard types into now. It ends when its field loses the focus or leaves the screen. */
    private var typing: PlatformTextInputMethodRequest? = null
    private val typed get() = assertNotNull(typing, "the keyboard has a field to type into")

    /** What Compose handed UIKit for a field's selection, and what it handed the menu it shows, oldest first. */
    val offered = mutableListOf<Offered>()
    val menus = mutableListOf<Offered>()

    class Offered(val copy: (() -> Unit)?, val paste: (() -> Unit)?, val cut: (() -> Unit)?, val selectAll: (() -> Unit)?, val autofill: (() -> Unit)?, val others: List<String>)

    private val owners = mutableListOf<SemanticsOwner>()
    private val recomposer = FrameRecomposer(test.minusKey(Job))
    private val swipe = DirectNavigationEventInput()
    private val phone = object : PlatformContext by PlatformContext.Empty(), PlatformContext.SemanticsOwnerListener {
        override val semanticsOwnerListener get() = this
        override val windowInfo = object : WindowInfo {
            override val isWindowFocused = true
            override val containerSize = size
        }
        override val architectureComponentsOwner = DefaultArchitectureComponentsOwner(enforceMainThread = false).apply { navigationEventDispatcher.addInput(swipe) }
        override val textToolbar = object : TextToolbar {
            override var status = TextToolbarStatus.Hidden
            override fun hide() { status = TextToolbarStatus.Hidden }
            override fun showMenu(
                rect: Rect,
                onCopyRequested: (() -> Unit)?,
                onPasteRequested: (() -> Unit)?,
                onCutRequested: (() -> Unit)?,
                onSelectAllRequested: (() -> Unit)?,
            ) = showMenu(rect, onCopyRequested, onPasteRequested, onCutRequested, onSelectAllRequested, onAutofillRequested = null)
            override fun showMenu(
                rect: Rect,
                onCopyRequested: (() -> Unit)?,
                onPasteRequested: (() -> Unit)?,
                onCutRequested: (() -> Unit)?,
                onSelectAllRequested: (() -> Unit)?,
                onAutofillRequested: (() -> Unit)?,
            ) {
                status = TextToolbarStatus.Shown
                menus += Offered(onCopyRequested, onPasteRequested, onCutRequested, onSelectAllRequested, onAutofillRequested, emptyList())
            }
        }
        override suspend fun startInputMethod(request: PlatformTextInputMethodRequest): Nothing {
            opened += request
            typing = request
            try {
                awaitCancellation()
            } finally {
                if (typing === request) typing = null
            }
        }
        override fun onSemanticsOwnerAppended(semanticsOwner: SemanticsOwner) { owners += semanticsOwner }
        override fun onSemanticsOwnerRemoved(semanticsOwner: SemanticsOwner) { owners -= semanticsOwner }
        override fun onSemanticsChange(semanticsOwner: SemanticsOwner) = Unit
        override fun onLayoutChange(semanticsOwner: SemanticsOwner, semanticsNodeId: Int) = Unit
    }
    private val uiKit = object : UIKitNativeTextInputContext {
        override fun usingNativeTextInput() = false
        override fun updateNativeTextInputTintColor(color: Color?) = Unit
        override fun updateNativeTextInputEditMenuState(
            copy: (() -> Unit)?,
            paste: (() -> Unit)?,
            cut: (() -> Unit)?,
            selectAll: (() -> Unit)?,
            customActions: List<UIKitNativeTextInputContextMenuCustomAction>?,
        ) {
            offered += Offered(copy, paste, cut, selectAll, autofill = null, customActions.orEmpty().map { it.title })
        }
    }

    // An ImageComposeScene, which NavHostIosTest runs its pages in, hides its scene, and only the scene can cancel a touch.
    private val scene = CanvasLayersComposeScene(recomposer, Density(1f, fontScale), size = size, platformContext = phone).apply {
        setContent {
            val insets = object : PlatformWindowInsets { override val ime = PlatformInsets(getBottom = { keyboard }) }
            CompositionLocalProvider(
                LocalResourceReader provides SourceResources,
                LocalPlatformWindowInsets provides insets,
                LocalNativeTextInputContext provides uiKit,
            ) { MebitTheme { content() } }
        }
    }

    private val began = TimeSource.Monotonic.markNow()
    private var stepped = Duration.ZERO
    private val fingers = mutableMapOf<Int, Offset>()
    private var clock = 0L

    /** Each place where the sheet's text began since [forgetTops]. The sheet's own node is the whole window, which never moves. */
    val tops = mutableSetOf<Float>()

    private fun now(): Duration = if (step == null) began.elapsedNow() else stepped

    private fun nodes(): List<SemanticsNode> = owners.toList().flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
    fun nodeOrNull(tag: String) = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag }
    fun node(tag: String): SemanticsNode = assertNotNull(nodeOrNull(tag), "$tag shows")
    fun center(tag: String): Offset = node(tag).boundsInWindow.run { assertTrue(height > 0, "$tag is in view"); center }

    /** Whether all of [tag]'s element is on the screen, clear of the keyboard. */
    fun whole(tag: String): Boolean = node(tag).run { size.height > 0 && boundsInWindow.let { it.height >= size.height - 1 && it.top >= 0 && it.bottom <= this@PhoneInHand.size.height - keyboard } }

    val open get() = nodeOrNull(sheet) != null
    val text get() = node(field).config[SemanticsProperties.InputText].text
    val cursor get() = node(field).config[SemanticsProperties.TextSelectionRange]
    val revealed get() = node("seed_passphrase_eye").config[SemanticsProperties.ContentDescription].single() == "ซ่อน passphrase"
    private fun inSheet() = generateSequence(listOf(node(sheet))) { row -> row.flatMap { it.children }.ifEmpty { null } }.flatten()
    private val column get() = inSheet().first { SemanticsProperties.VerticalScrollAxisRange in it.config }
    val scrolled get() = column.config[SemanticsProperties.VerticalScrollAxisRange].value()
    val furthest get() = column.config[SemanticsProperties.VerticalScrollAxisRange].maxValue()

    /** Where the sheet and each tagged thing on it is on the screen now, but not the field: its box is a point higher with a letter in it. */
    val places get() = inSheet().filter { it === column || SemanticsProperties.TestTag in it.config }
        .associate { (it.config.getOrNull(SemanticsProperties.TestTag) ?: "its text") to it.boundsInWindow } - field

    /** Whether anything on the sheet offers a screen reader the action [key]. */
    fun offers(key: SemanticsPropertyKey<*>): Boolean = inSheet().any { key in it.config }

    suspend fun frame() {
        step?.let { stepped += it }
        recomposer.performFrame(now().inWholeNanoseconds)
        scene.measureAndLayout()
        if (open) tops += top
        delay(if (step == null) 8.milliseconds else 1.milliseconds)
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

    protected suspend fun frames(time: Duration) {
        val start = now()
        while (now() - start < time) frame()
    }

    /** Until a scroll has ended. It goes on for a moment after its last move that shows, when a finger that lands takes hold of the text at once. */
    suspend fun still() {
        rest()
        frames(500.milliseconds)
    }

    /** The finger stays down long enough for a long press. */
    suspend fun hold() {
        val start = TimeSource.Monotonic.markNow()
        while (start.elapsedNow() < 800.milliseconds) frame()
    }

    /** Draws frames until [tag] shows. */
    suspend fun until(tag: String) {
        val start = TimeSource.Monotonic.markNow()
        while (nodeOrNull(tag) == null) {
            assertTrue(start.elapsedNow() < 10.seconds, "$tag never showed")
            frame()
        }
    }

    suspend fun <T : Function<Boolean>> act(tag: String, key: SemanticsPropertyKey<AccessibilityAction<T>>, call: (T) -> Unit) {
        call(assertNotNull(node(tag).config[key].action))
        rest()
    }

    /** Taps [tag] as a screen reader does, wherever it is on the page. */
    suspend fun choose(tag: String) {
        until(tag)
        act(tag, SemanticsActions.OnClick) { it() }
    }

    suspend fun closeKeyboard() {
        keyboard = 0
        rest()
    }

    /** One key of the keyboard on the screen for each letter, all of them before the next frame, which is faster than a finger. */
    fun keys(text: String) = text.forEach { typed.onEditCommand(listOf(CommitTextCommand(it.toString(), 1))) }

    fun backspace() = typed.onEditCommand(listOf(BackspaceCommand()))

    /** Selects from [from] to [to], as UIKit does for a finger on its handles. */
    fun select(from: Int, to: Int) = typed.onEditCommand(listOf(SetSelectionCommand(from, to)))

    /** The keyboard's Done. */
    fun done() = assertNotNull(typed.onImeAction, "Done does something").invoke(ImeAction.Done)

    /** A key of a hardware keyboard, down and up. As on the phone, an Escape that nothing took is a Back. */
    fun key(key: Key, ctrl: Boolean = false, cmd: Boolean = false, shift: Boolean = false) {
        fun event(type: KeyEventType) = KeyEvent(key, type, isCtrlPressed = ctrl, isMetaPressed = cmd, isShiftPressed = shift)
        if (!scene.sendKeyEvent(event(KeyEventType.KeyDown)) && key == Key.Escape) back()
        scene.sendKeyEvent(event(KeyEventType.KeyUp))
    }

    fun back() = swipe.backCompleted()

    /** A finger's swipe from the left edge to [far] of the screen's width, which goes back when it is [finished] and not when it turns round. [halfWay] comes in the middle of it. */
    suspend fun edgeSwipe(far: Float = 0.6f, finished: Boolean = true, halfWay: () -> Unit = {}) {
        fun at(progress: Float) = NavigationEvent(swipeEdge = NavigationEvent.EDGE_LEFT, progress = progress, touchX = size.width * progress, touchY = size.height / 2f)
        swipe.backStarted(at(0f))
        frame()
        for (n in 1..8) {
            if (n == 5) halfWay()
            swipe.backProgressed(at(far * n / 8))
            frame()
        }
        if (finished) swipe.backCompleted() else swipe.backCancelled()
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
        clock = maxOf(clock + 1, now().inWholeMilliseconds)
        fingers[finger] = at
        send(PointerEventType.Press)
        frame()
    }

    /**
     * Moves [finger] down by [down] in [ms] of the events' own time, however long a frame takes here, because the speed at the lift decides a flick.
     * It has no speed left when its [steps] are more than 40 ms apart.
     */
    suspend fun move(down: Float, ms: Int, finger: Int = 1, right: Float = 0f, steps: Int = 10) {
        val from = fingers.getValue(finger)
        val start = clock
        for (n in 1..steps) {
            fingers[finger] = from + Offset(right, down) * (n / steps.toFloat())
            clock = start + ms * n / steps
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

    /** A finger that lands at [at], moves down by [by] in [ms] and lifts. */
    suspend fun flick(at: Offset, by: Float, ms: Int, steps: Int = 10) {
        land(at)
        move(by, ms, steps = steps)
        lift()
    }

    /** Scrolls to the buttons with a finger, and stops as soon as they are there. */
    suspend fun toButtons() {
        var flicks = 0
        while (scrolled < furthest) {
            assertTrue(flicks++ < 5, "never at the buttons, at $scrolled of $furthest")
            flick(column.boundsInWindow.center, by = -120f, ms = 100)
            val lifted = now()
            while (scrolled < furthest && now() - lifted < 1.seconds) frame()
        }
    }

    /** Where the sheet's text begins, also when that is below the screen. */
    val top get() = column.positionInRoot.y
    val middle get() = column.boundsInWindow.center

    /** The middle of the 48 points above the sheet's text, where its handle is. */
    val handle get() = column.boundsInWindow.topCenter - Offset(0f, 24f)

    fun forgetTops() = tops.clear()

    fun close() {
        scene.close()
        recomposer.close()
    }
}

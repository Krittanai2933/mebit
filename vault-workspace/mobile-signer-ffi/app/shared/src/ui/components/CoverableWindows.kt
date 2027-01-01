package com.mebit.app.ui.components

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChangedIgnoreConsumed
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import kotlinx.coroutines.launch

/**
 * Whether a block covers the app: the no-screen-lock block (WalletGate) or the App Lock (MebitNavHost). A popup, sheet or dialog is a
 * window of its own and would draw above either block, so every one opens through the wrappers below. CoverableWindowsRuleTest fails
 * on any other call. The system's own sheets close through CloseNativeSheetsWhileCovered, and SystemBack is off for all it covers.
 */
val LocalCovered = compositionLocalOf { false }

@Composable
private fun UnlessCovered(close: () -> Unit, window: @Composable () -> Unit) {
    if (LocalCovered.current) LaunchedEffect(Unit) { close() } else window()
}

@Composable
fun CoverablePopup(
    popupPositionProvider: PopupPositionProvider,
    onDismissRequest: () -> Unit,
    properties: PopupProperties = PopupProperties(),
    content: @Composable () -> Unit,
) = UnlessCovered(onDismissRequest) { Popup(popupPositionProvider, onDismissRequest, properties, content) }

/**
 * [held]: only the sheet's own buttons close it, and a cover. It stays in its place under a pull, and a tap outside, a tap on its handle and
 * Back do nothing. For a sheet that would lose what the user typed. Its [sheetState] must refuse to hide too, as the default one does.
 * Null for a sheet that is never held. One that can be, held or not, does not shrink under a back swipe: it closes when the finger lifts.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CoverableSheet(
    onDismissRequest: () -> Unit,
    held: Boolean? = null,
    sheetState: SheetState = rememberFullSheetState(held == true),
    modifier: Modifier = Modifier,
    shape: Shape = BottomSheetDefaults.ExpandedShape,
    containerColor: Color = BottomSheetDefaults.ContainerColor,
    scrimColor: Color = BottomSheetDefaults.ScrimColor,
    dragHandle: @Composable (() -> Unit)? = { BottomSheetDefaults.DragHandle() },
    content: @Composable ColumnScope.() -> Unit,
) = UnlessCovered(onDismissRequest) {
    val holds by rememberUpdatedState(held == true)
    val scope = rememberCoroutineScope()
    // A close that began before the hold still reports its end here.
    val closed = { if (!holds) onDismissRequest() }
    ModalBottomSheet(
        onDismissRequest = closed,
        modifier = modifier,
        sheetState = sheetState,
        // Refusing to hide is not enough, because the sheet would follow the finger off the screen first.
        sheetGesturesEnabled = held != true,
        shape = shape,
        containerColor = containerColor,
        scrimColor = scrimColor,
        dragHandle = dragHandle,
        // Material shrinks a sheet under a back swipe and gives it its size back only when the swipe turns round. A hold that begins during
        // the swipe, or while the sheet closes after it, would keep the sheet small. So a sheet that can be held takes Back itself.
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = held == null, shouldDismissOnClickOutside = held != true),
    ) {
        if (held != null) {
            NavigationBackHandler(rememberNavigationEventState(NavigationEventInfo.None)) {
                scope.launch {
                    sheetState.hide()
                    if (!sheetState.isVisible) closed()
                }
            }
        }
        content()
    }
    // The hold can begin while the sheet is half pulled or on its way out, and can end before the sheet is back. The way back runs to its end
    // all the same, because nothing else would move a sheet that stopped half way.
    LaunchedEffect(held) { if (held == true) scope.launch { sheetState.show() } }
}

/**
 * A sheet's text and buttons. Where they are taller than the room the sheet has, they scroll as one, so the last button can always be
 * reached. The sheet itself keeps clear of the keyboard, outside this scroll, so no content here pads for it.
 */
@Composable
fun SheetColumn(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val scroll = rememberScrollState()
    val stroke = remember(scroll) { SheetStroke(scroll) }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .pointerInput(stroke) { stroke.follow(this) }
            .nestedScroll(stroke)
            // Off while everything fits. A scroll with nowhere to go still takes the drag before the sheet does, and iOS then drops a gentle flick's speed, so the sheet springs back.
            .verticalScroll(scroll, enabled = scroll.maxValue > 0)
            .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
        content = content,
    )
}

/**
 * Keeps a stroke that scrolls a sheet's text from pulling the sheet too. It often goes on past the top of the text, and the sheet would close with
 * what was typed in it. A stroke scrolls once it finds the text scrolled down, as it lands or later. One that stays at the top pulls the sheet.
 */
private class SheetStroke(private val scroll: ScrollState) : NestedScrollConnection {
    private var scrolls = false

    suspend fun follow(input: PointerInputScope) = input.awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        // Cleared here and not at the lift, because the last move and the speed come through after the lift.
        scrolls = scroll.value > 0
        var dragging = false
        do {
            val changes = awaitPointerEvent().changes
            // A press alone is no drag, though a button or a field uses it up.
            dragging = dragging || changes.any { it.isConsumed && it.positionChangedIgnoreConsumed() }
            // The sheet picks up a drag that the scroll leaves unused, as when a second finger moves and the first rests, or when the keyboard closes and the text fits.
            if (scrolls && dragging) changes.forEach { it.consume() }
        } while (changes.any { it.pressed })
    }

    // For a finger that lands at the top, scrolls down and comes back, and for a screen reader, which scrolls with no finger.
    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (scroll.value > 0) scrolls = true
        return Offset.Zero
    }

    // Not for a fling: the sheet takes none of it, and it ends only when it sees that nobody used the rest.
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
        if (scrolls && source == NestedScrollSource.UserInput && available.y > 0f) Offset(0f, available.y) else Offset.Zero

    // Speed alone closes only a sheet that is off its place, as when another finger pulls its handle.
    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity =
        if (scrolls && available.y > 0f) Velocity(0f, available.y) else Velocity.Zero
}

/** [hideWhileCovered]: kept and shown again once the cover lifts, for a dialog only its own buttons may close. Otherwise closed. */
@Composable
fun CoverableDialog(
    onDismissRequest: () -> Unit,
    properties: DialogProperties = DialogProperties(),
    hideWhileCovered: Boolean = false,
    content: @Composable () -> Unit,
) = UnlessCovered(if (hideWhileCovered) ({}) else onDismissRequest) { Dialog(onDismissRequest, properties, content) }

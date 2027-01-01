package com.mebit.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.UIKitNativeTextInputContext
import androidx.compose.ui.platform.UIKitNativeTextInputContextMenuCustomAction
import androidx.compose.ui.uikit.LocalNativeTextInputContext

// Compose hands UIKit the copy and cut of a field in two ways: with the menu it shows, and with each selection for the shortcuts of a hardware
// keyboard. UIKit falls back on the second for the menu too, so both must go. The second has no public way.
@OptIn(InternalComposeUiApi::class)
@Composable
internal actual fun MenuWithoutCopy(field: @Composable () -> Unit) {
    val toolbar = LocalTextToolbar.current
    val context = LocalNativeTextInputContext.current
    CompositionLocalProvider(
        LocalTextToolbar provides remember(toolbar) { ToolbarWithoutCopy(toolbar) },
        LocalNativeTextInputContext provides remember(context) { ContextWithoutCopy(context) },
        content = field,
    )
}

private class ToolbarWithoutCopy(private val toolbar: TextToolbar) : TextToolbar by toolbar {
    override fun showMenu(
        rect: Rect,
        onCopyRequested: (() -> Unit)?,
        onPasteRequested: (() -> Unit)?,
        onCutRequested: (() -> Unit)?,
        onSelectAllRequested: (() -> Unit)?,
    ) = toolbar.showMenu(rect, onPasteRequested = onPasteRequested, onSelectAllRequested = onSelectAllRequested)

    override fun showMenu(
        rect: Rect,
        onCopyRequested: (() -> Unit)?,
        onPasteRequested: (() -> Unit)?,
        onCutRequested: (() -> Unit)?,
        onSelectAllRequested: (() -> Unit)?,
        onAutofillRequested: (() -> Unit)?,
    ) = toolbar.showMenu(
        rect,
        onPasteRequested = onPasteRequested,
        onSelectAllRequested = onSelectAllRequested,
        onAutofillRequested = onAutofillRequested,
    )
}

@OptIn(InternalComposeUiApi::class)
private class ContextWithoutCopy(private val context: UIKitNativeTextInputContext) : UIKitNativeTextInputContext by context {
    override fun updateNativeTextInputEditMenuState(
        copy: (() -> Unit)?,
        paste: (() -> Unit)?,
        cut: (() -> Unit)?,
        selectAll: (() -> Unit)?,
        customActions: List<UIKitNativeTextInputContextMenuCustomAction>?,
    ) = context.updateNativeTextInputEditMenuState(copy = null, paste = paste, cut = null, selectAll = selectAll, customActions = customActions)
}

package com.mebit.app

import androidx.compose.foundation.text.contextmenu.data.TextContextMenuKeys
import androidx.compose.foundation.text.contextmenu.modifier.filterTextContextMenuComponents
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.copyText
import androidx.compose.ui.semantics.cutText
import androidx.compose.ui.semantics.semantics

/**
 * Draws a text field whose text cannot be copied or cut, though it can be selected and pasted into. Compose refuses both only for text
 * drawn as dots, so a secret that the user chose to see needs this. [field] gives the modifier it gets to its text field.
 */
@Composable
internal fun KeptFromClipboard(field: @Composable (Modifier) -> Unit) = MenuWithoutCopy { field(keptFromClipboard) }

/** Draws [field] with no copy and no cut in the platform's own menu, where [keptFromClipboard] does not reach it. */
@Composable
internal expect fun MenuWithoutCopy(field: @Composable () -> Unit)

private val keptFromClipboard: Modifier = Modifier
    .filterTextContextMenuComponents { it.key in keptMenuKeys }
    .onPreviewKeyEvent { it.copiesOrCuts() }
    .semantics {
        // The field offers these two to a screen reader while text is selected, and nothing can take them back. False says that nothing was done.
        if (this is SemanticsConfiguration) {
            if (SemanticsActions.CopyText in this) copyText { false }
            if (SemanticsActions.CutText in this) cutText { false }
        }
    }

/** What stays in Android's menu. A list of what goes would miss the items of other apps, such as a translator, which are given the text. */
private val keptMenuKeys = setOf(TextContextMenuKeys.PasteKey, TextContextMenuKeys.SelectAllKey, TextContextMenuKeys.AutofillKey)

/** The keys that Compose copies and cuts on. A keyboard app's own copy and cut buttons send the first two. */
private fun KeyEvent.copiesOrCuts(): Boolean = when (key) {
    Key.Copy, Key.Cut -> true
    Key.C, Key.X, Key.Insert, Key.NumPadInsert -> isCtrlPressed && !isAltPressed
    else -> false
}

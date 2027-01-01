package com.mebit.app.ui.components

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState

/** A modal sheet's state that opens straight to full height and never stops half open. While [held] it refuses to hide. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun rememberFullSheetState(held: Boolean = false): SheetState {
    val holds by rememberUpdatedState(held)
    // One lambda for as long as the sheet lives, because a new one makes a new state, which starts hidden.
    val confirm = remember { { value: SheetValue -> value != SheetValue.Hidden || !holds } }
    return rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        confirmValueChange = confirm,
    )
}

package com.mebit.app

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.flow.collectLatest

@Composable
internal actual fun WhenKeyboardRests(reveal: suspend () -> Unit) {
    val ime = WindowInsets.ime
    val density = LocalDensity.current
    val latest by rememberUpdatedState(reveal)
    LaunchedEffect(ime, density) {
        snapshotFlow { ime.getBottom(density) }.collectLatest { height ->
            if (height > 0) {
                // While the keyboard moves, a new height comes with every frame and ends this wait.
                repeat(2) { withFrameNanos {} }
                latest()
            }
        }
    }
}

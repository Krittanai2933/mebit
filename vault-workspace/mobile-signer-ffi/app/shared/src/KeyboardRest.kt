package com.mebit.app

import androidx.compose.runtime.Composable

/**
 * Runs [reveal] each time the keyboard comes to rest at a new height, once the page is laid out above it. A scroll asked for while the
 * keyboard was still down finds everything in view and does nothing, and Compose itself keeps only the focused field in view as the page
 * shrinks. Android only: on iOS it does nothing, and the page scrolls as it always did.
 */
@Composable
internal expect fun WhenKeyboardRests(reveal: suspend () -> Unit)

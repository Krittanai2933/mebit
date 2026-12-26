package com.mebit.app

import androidx.compose.runtime.Composable
import androidx.compose.ui.text.input.KeyboardType

// Not a password type: Compose would turn on iOS's secure entry and its passwords bar.
@Composable
internal actual fun SecretKeyboard(field: @Composable (KeyboardType) -> Unit) = field(KeyboardType.Ascii)

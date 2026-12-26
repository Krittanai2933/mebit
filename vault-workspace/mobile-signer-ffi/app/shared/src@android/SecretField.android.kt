package com.mebit.app

import android.view.inputmethod.EditorInfo
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.text.input.KeyboardType

// The visible password type also for a field drawn as dots: the eye then does not restart the keyboard, and Compose does not tag the
// field as a password for autofill, as it does for KeyboardType.Password.
@Composable
internal actual fun SecretKeyboard(field: @Composable (KeyboardType) -> Unit) {
    InterceptPlatformTextInput(secretInterceptor) { field(KeyboardType.PasswordVisible) }
}

// One object for every field: a new interceptor on a recomposition would restart the keyboard.
private val secretInterceptor = PlatformTextInputInterceptor { request, nextHandler ->
    nextHandler.startInputMethod { info ->
        request.createInputConnection(info).also { info.imeOptions = secretImeOptions(info.imeOptions) }
    }
}

/**
 * [imeOptions] with the two flags Compose does not set for a password type: the English layout, because a keyboard left on Thai would
 * open in Thai, and the request to learn nothing.
 */
internal fun secretImeOptions(imeOptions: Int): Int =
    imeOptions or EditorInfo.IME_FLAG_FORCE_ASCII or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING

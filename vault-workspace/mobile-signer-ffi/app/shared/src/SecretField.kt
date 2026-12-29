package com.mebit.app

import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentDataType
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.semantics.contentDataType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation

/**
 * The text field for recovery words and the passphrase: the keyboard must not suggest or learn what is typed, and the phone must not
 * offer to save it. A caller picks only the [imeAction], so no field can ask for half of that.
 */
@Composable
fun SecretField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    textStyle: TextStyle,
    cursorBrush: Brush,
    imeAction: ImeAction,
    keyboardActions: KeyboardActions,
    decorationBox: @Composable (@Composable () -> Unit) -> Unit,
    modifier: Modifier = Modifier,
) {
    SecretKeyboard { type ->
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = textStyle,
            cursorBrush = cursorBrush,
            keyboardOptions = secretOptions(type, imeAction),
            keyboardActions = keyboardActions,
            decorationBox = decorationBox,
            modifier = modifier.keptFromAutofill(),
        )
    }
}

/** The [SecretField] of plain text, which [visualTransformation] can draw as dots. */
@Composable
fun SecretField(
    value: String,
    onValueChange: (String) -> Unit,
    textStyle: TextStyle,
    cursorBrush: Brush,
    visualTransformation: VisualTransformation,
    imeAction: ImeAction,
    keyboardActions: KeyboardActions,
    modifier: Modifier = Modifier,
) {
    SecretKeyboard { type ->
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = textStyle,
            cursorBrush = cursorBrush,
            visualTransformation = visualTransformation,
            keyboardOptions = secretOptions(type, imeAction),
            keyboardActions = keyboardActions,
            modifier = modifier.keptFromAutofill(),
        )
    }
}

/** Draws [field] with the keyboard type this platform needs for a secret, and tells the keyboard what the type does not say. */
@Composable
internal expect fun SecretKeyboard(field: @Composable (KeyboardType) -> Unit)

private fun secretOptions(type: KeyboardType, imeAction: ImeAction) = KeyboardOptions(
    capitalization = KeyboardCapitalization.None,
    autoCorrectEnabled = false,
    keyboardType = type,
    imeAction = imeAction,
)

/**
 * Keeps a text field from Android's autofill. Compose reports every text field to it, and one drawn as dots or with a password keyboard
 * type as a password, which it then offers to save.
 */
internal fun Modifier.keptFromAutofill(): Modifier = semantics { contentDataType = ContentDataType.None }

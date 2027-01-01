package com.mebit.app

import androidx.compose.runtime.Composable

// Android's menu is Compose's own, which the field's modifier filters.
@Composable
internal actual fun MenuWithoutCopy(field: @Composable () -> Unit) = field()

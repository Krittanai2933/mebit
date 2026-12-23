package com.mebit.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.mebit.app.data.ScanBlock

@Composable
internal actual fun rememberBluetoothAccess(): suspend () -> ScanBlock? = remember { { null } }

@Composable
internal actual fun rememberScanSettingsOpener(): (ScanBlock) -> Unit {
    val open = rememberAppSettingsOpener()
    return remember(open) { { _ -> open() } }
}

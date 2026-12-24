package com.mebit.app

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.mebit.app.data.ScanBlock
import com.mebit.app.ui.components.SecondaryCta

/**
 * Run before every search for a device. It asks the user for what the phone still needs and waits for the answer, then says what still
 * blocks the search, or null. iOS asks by itself when the search starts, so there it is always null.
 */
@Composable
internal expect fun rememberBluetoothAccess(): suspend () -> ScanBlock?

/** Opens the system page where the user lifts a [ScanBlock]: the phone's Location page while Location is off, else this app's own page. */
@Composable
internal expect fun rememberScanSettingsOpener(): (ScanBlock) -> Unit

/** The way to lift [block], under the words of it. */
@Composable
internal fun ScanSettingsButton(block: ScanBlock) {
    val open = rememberScanSettingsOpener()
    Spacer(Modifier.height(12.dp))
    SecondaryCta("ไปที่การตั้งค่า", "cta_scan_settings", { open(block) })
}

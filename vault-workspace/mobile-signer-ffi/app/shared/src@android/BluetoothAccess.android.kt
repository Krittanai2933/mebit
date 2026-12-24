package com.mebit.app

import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.mebit.app.ble.locationOffBlocksScans
import com.mebit.app.ble.missingBlePermissions
import com.mebit.app.data.ScanBlock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext

@Composable
internal actual fun rememberBluetoothAccess(): suspend () -> ScanBlock? {
    val context = LocalContext.current
    val answers = remember { Channel<Unit>(Channel.CONFLATED) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answers.trySend(Unit) }
    return remember(context, ask) {
        val access: suspend () -> ScanBlock? = {
            withContext(Dispatchers.Main.immediate) {
                val missing = missingBlePermissions(context)
                if (missing.isNotEmpty()) {
                    // The answer to a search the user left must not pass for the answer to this one.
                    answers.tryReceive()
                    ask.launch(missing.toTypedArray())
                    answers.receive()
                }
                when {
                    missingBlePermissions(context).isNotEmpty() -> if (Build.VERSION.SDK_INT >= 31) ScanBlock.BluetoothDenied else ScanBlock.LocationDenied
                    locationOffBlocksScans(context) -> ScanBlock.LocationOff
                    else -> null
                }
            }
        }
        access
    }
}

@Composable
internal actual fun rememberScanSettingsOpener(): (ScanBlock) -> Unit {
    val context = LocalContext.current
    val openApp = rememberAppSettingsOpener()
    return remember(context, openApp) {
        val open: (ScanBlock) -> Unit = { block ->
            if (block == ScanBlock.LocationOff) {
                // A device without that settings page leaves the button doing nothing, not crashing.
                runCatching { context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
            } else {
                openApp()
            }
        }
        open
    }
}

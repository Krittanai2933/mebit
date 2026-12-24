package com.mebit.app

import androidx.compose.runtime.Composable
import com.mebit.ffi.signer.KeyNetwork

/**
 * The folder the core keeps each wallet's scan file and its list of just spent coins in, and the app its pay-twice guard file
 * ([com.mebit.app.data.PendingPayments]), or null when the platform gives none. App storage that no backup copies and outside the secure
 * store, because no file there holds a key or word. A scan names no payment. The spent coins and the guards name txids, each only for a
 * while (docs/10-wallet-storage-d1.md).
 */
@Composable
internal expect fun rememberScanStateDir(network: KeyNetwork): String?

/** The scan folder's name under the app's no-backup (Android) or Application Support/mebit (iOS) folder. */
internal fun scanFolder(network: KeyNetwork): String = network.folder("scan")

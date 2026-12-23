package com.mebit.app

import androidx.compose.runtime.Composable
import com.mebit.ffi.signer.KeyNetwork

/**
 * The folder the core keeps each wallet's scan file and its list of just spent coins in, and the app its pay-twice guard file ([com.mebit.app.data.PendingPayments]),
 * or null when the platform gives none. App storage that no backup copies and outside the secure store, because no file there holds
 * a key, address or amount: the chain gives the scans back, the spent coins are txids and times, and a guard is a txid, a time and the
 * signed payment while its outcome is unknown.
 */
@Composable
internal expect fun rememberScanStateDir(network: KeyNetwork): String?

/** The scan folder's name under the app's no-backup (Android) or Application Support/mebit (iOS) folder. */
internal fun scanFolder(network: KeyNetwork): String = network.folder("scan")

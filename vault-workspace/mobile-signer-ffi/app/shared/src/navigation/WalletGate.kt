package com.mebit.app.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.mebit.app.BiometricResult
import com.mebit.app.Marker
import com.mebit.app.Place
import com.mebit.app.SystemBack
import com.mebit.app.Why
import com.mebit.app.data.NetworkSettings
import com.mebit.app.data.networkRefusal
import com.mebit.app.data.openableNetwork
import com.mebit.app.data.NodeSettings
import com.mebit.app.data.UnitSettings
import com.mebit.app.data.PendingPayments
import com.mebit.app.data.SavedVaults
import com.mebit.app.data.UnlockResult
import com.mebit.app.data.Wallets
import com.mebit.app.feature.onboarding.NoScreenLockScreen
import com.mebit.app.feature.onboarding.UnlockScreen
import com.mebit.app.plainFile
import com.mebit.app.rememberBiometrics
import com.mebit.app.rememberLeaveApp
import com.mebit.app.rememberPairings
import com.mebit.app.rememberScreenLockSettingsOpener
import com.mebit.app.rememberScanStateDir
import com.mebit.app.rememberSecureShelf
import com.mebit.app.rememberVaultsStorage
import com.mebit.app.ui.components.LocalCovered
import com.mebit.app.ui.components.coversScreen
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.hotUseStateDir
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.seconds

/** What the gate does about the phone's own screen lock. */
enum class LockGate {
    /** No lock yet this run: only the block shows, and nothing opens a store. */
    Wait,

    /** The phone has its lock: the app runs. */
    Open,

    /** The lock this run had is gone: the block covers the app, whose wallets stay in memory until the lock is back. */
    Covered,
}

/** Pure. [present] is whether the phone has its own lock now, and [seenThisRun] whether it had one at any read since this process began. */
fun lockGate(present: Boolean, seenThisRun: Boolean): LockGate = when {
    present -> LockGate.Open
    seenThisRun -> LockGate.Covered
    else -> LockGate.Wait
}

/**
 * What App() shows: the no-screen-lock block, Welcome, the unlock or recovery screen, or the nav host at the route the saved wallet
 * opens at. A phone with no screen lock gets only the block, hardware wallets included, because every gate of the app is the phone's
 * own lock (open item 79). The lock is read again whenever the app comes back, as from Settings.
 */
@Composable
fun WalletGate() {
    val phone = rememberBiometrics()
    var present by remember(phone) { mutableStateOf(phone.available()) }
    var seen by remember(phone) { mutableStateOf(present) }
    fun read() {
        present = phone.available()
        seen = seen || present
    }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { read() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { read() }

    val lock = lockGate(present, seen)
    if (lock == LockGate.Wait) {
        NoScreenLockScreen(rememberScreenLockSettingsOpener())
    } else {
        // Open and Covered compose the app in the same place, so a lock that comes and goes keeps every wallet and screen.
        CompositionLocalProvider(LocalCovered provides (lock == LockGate.Covered)) { OpenGate(lock) }
        if (lock == LockGate.Covered) {
            // Composed after the app, so this SystemBack wins over its screens' and Back sends the app to the background.
            SystemBack(rememberLeaveApp())
            Box(modifier = Modifier.fillMaxSize().coversScreen()) { NoScreenLockScreen(rememberScreenLockSettingsOpener()) }
        }
    }
}

/** The waits before each flush of [NetworkGate]: at once, then for a key that may take seconds to make in a TEE or StrongBox. */
private val SAVE_RETRY_WAITS = listOf(0, 1, 2, 4, 8, 16).map { it.seconds }

@Composable
private fun OpenGate(lock: LockGate) {
    // The app folder is testnet's scan folder on purpose: the network choice lives in it, so it cannot depend on that choice. btc-unit stays in it too.
    val appDir = rememberScanStateDir(KeyNetwork.TEST)
    val settings = remember(appDir) { NetworkSettings(appDir?.let { plainFile("$it/network") }).also { it.restore() } }
    val network = openableNetwork(settings.current)
    val unitSettings = remember(appDir) { UnitSettings(appDir?.let { plainFile("$it/btc-unit") }).also { it.restore() } }
    // A switch in Settings changes `network`. Everything below belongs to one network, so it is made again for the other: new stores,
    // new wallets and book, a new gate that starts again, a new nav host at its start. The old wallets drop their words (see below).
    key(network) { NetworkGate(network, lock, appDir, unitSettings, chooseNetwork = settings::choose) }
}

/** The gate of one [network]. [chooseNetwork] is Settings' switch: it writes the choice, and [OpenGate] then makes this again for the other network. */
@Composable
private fun NetworkGate(network: KeyNetwork, lock: LockGate, appDir: String?, unitSettings: UnitSettings, chooseNetwork: (KeyNetwork) -> Unit) {
    // Before any screen asks the core about a wallet, so its first sync after a restart reads the scan file.
    val scanDir = rememberScanStateDir(network)
    remember(scanDir) { scanDir?.let(::hotUseStateDir) }
    // Also before any chain read: the node the user chose in Settings is in force from the first request.
    val nodeSettings = remember(scanDir) { NodeSettings(scanDir?.let { plainFile("$it/node-choice") }, network).also { it.restore() } }
    val storage = rememberVaultsStorage(network)
    val shelf = rememberSecureShelf(network)
    val pairings = rememberPairings(network)
    val biometrics = rememberBiometrics()
    // The pay-twice guard files, one-key and several-key, and the last-used wallet sit beside the scan files. Built together, because
    // each asks the other: the book is saved for the wallets' keys, and the wallets read key names and App Lock from the book.
    val (wallets, vaults) = remember(shelf, scanDir, storage, pairings, biometrics) {
        lateinit var book: SavedVaults
        val wallets = Wallets(
            shelf,
            payments = PendingPayments(scanDir?.let { plainFile("$it/pending-payment") }),
            lastUsed = scanDir?.let { plainFile("$it/last-wallet") },
            forgetBook = {
                storage.delete()
                pairings.deleteAll()
            },
            vaultPayments = PendingPayments(scanDir?.let { plainFile("$it/pending-vault-payment") }),
            bookHardware = { book.current.hardware },
            bookKeyName = { book.current.phoneKeyNames[it] },
            bookAnswersAppLock = { book.answersAppLock() },
            testnetKeys = appDir?.let { plainFile("$it/testnet-keys") },
            probeBook = storage::probe,
            bookOwnerCheck = { reason ->
                if (storage.ownerReady()) {
                    null
                } else {
                    when (biometrics.authenticate(reason, allowPasscode = true)) {
                        BiometricResult.Success -> null
                        BiometricResult.Failed -> UnlockResult.Denied
                        BiometricResult.Cancelled -> UnlockResult.Cancelled
                        BiometricResult.LockedOut -> UnlockResult.LockedOut
                        is BiometricResult.Unavailable -> UnlockResult.Unavailable(if (biometrics.available()) Why.TryLater else Why.NoScreenLock)
                    }
                }
            },
        )
        book = SavedVaults(
            storage,
            network,
            owners = { wallets.vaultOwners() },
            onSaved = { shelf.store(Place.FIRST).writeMarker(Marker.Kept) },
            afterSync = { wallets.moveAppLockInto(book) },
        )
        wallets to book
    }
    val gate = remember(wallets) { WalletGateState(wallets) }
    // The words of the network left behind must not stay in this process's memory. A save of theirs that still runs finds them gone under the session's lock.
    DisposableEffect(wallets) { onDispose { wallets.all.forEach { it.session.clear() } } }

    // A failed save is tried again when the app comes back, for example once the user has set a passcode, and when the lock comes
    // back after Covered marked every saved wallet ([Wallets.lockRead]). The book is saved again with them ([SavedVaults.sync]). Keyed on the lock this composition read, never on one read
    // in the ON_START callback, which may run before the gate's own read. While a save is still owed, as while a new Keystore key is
    // being made, it tries again a few times with growing waits. Not while Locked or Broken: a session with nothing in it has
    // nothing to flush there, and if the iOS store ever falls back to the Keychain's own sheet, a read holds the store's lock while
    // that sheet is up, so a flush would block the main thread until it closes.
    var returns by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { returns++ }
    LaunchedEffect(returns, lock, wallets.savesPending) {
        if (lock == LockGate.Covered) {
            wallets.lockRead(lockPresent = false)
            return@LaunchedEffect
        }
        for (wait in SAVE_RETRY_WAITS) {
            delay(wait)
            if (gate.boot !is Boot.Open && gate.boot != Boot.Onboarding) return@LaunchedEffect
            val keysOwed = wallets.lockRead(lockPresent = true)
            val bookOwed = withContext(Dispatchers.Default) {
                vaults.sync()
                vaults.savePending
            }
            if (!keysOwed && !bookOwed) return@LaunchedEffect
        }
    }

    // Testnet's key list is written first, so the file is current when mainnet reads it. A no-op off testnet.
    // Returns the refusal when the network cannot change now, so the 7.1.1 sheet's confirm re-checks what the tap checked.
    val switchTo = { to: KeyNetwork ->
        val refusal = networkRefusal(wallets.switchHold(), vaults.health)
        if (refusal == null) {
            wallets.noteTestnetKeys()
            chooseNetwork(to)
        }
        refusal
    }

    when (val boot = gate.boot) {
        Boot.Onboarding -> MebitNavHost(wallets, Stop(MovieRoute.start, Place.FIRST), gate.notice, vaults, pairings, nodeSettings, unitSettings, chooseNetwork = switchTo)
        is Boot.Open -> MebitNavHost(wallets, Stop(boot.route, boot.place), vaults = vaults, pairings = pairings, nodeSettings = nodeSettings, unitSettings = unitSettings, chooseNetwork = switchTo)
        Boot.Locked, is Boot.Broken -> UnlockScreen(gate)
    }
}

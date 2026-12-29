package com.mebit.app.navigation

import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.clearAndSetSemantics

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.mebit.app.Biometrics
import com.mebit.app.CloseNativeSheetsWhileCovered
import com.mebit.app.Pairings
import com.mebit.app.Place
import com.mebit.app.SystemBack
import com.mebit.app.rememberLeaveApp
import com.mebit.app.data.AppLockState
import com.mebit.app.data.BrokenKey
import com.mebit.app.data.CreateWalletDraft
import com.mebit.app.data.DELETE_AUTH_FAILED_LINE
import com.mebit.app.data.DeleteAuthOutcome
import com.mebit.app.data.DeviceLink
import com.mebit.app.data.confirmOwnerFor
import com.mebit.app.data.confirmOwnerForDelete
import com.mebit.app.data.FakeDevice
import com.mebit.app.data.bleLink
import com.mebit.app.data.KeySigner
import com.mebit.app.data.fakeDeviceAllowed
import com.mebit.app.data.fakeScript
import com.mebit.app.data.HardwareAdd
import com.mebit.app.data.HardwareLink
import com.mebit.app.data.HardwareRemoval
import com.mebit.app.data.HardwareWallet
import com.mebit.app.data.HardwareWallets
import com.mebit.app.data.hardwareKeyName
import com.mebit.app.data.NameTarget
import com.mebit.app.data.Names
import com.mebit.app.data.nameSaveLine
import com.mebit.app.data.KeyRemoval
import com.mebit.app.data.KeyringStore
import com.mebit.app.data.PhoneKeyLink
import com.mebit.app.data.PostedPayment
import com.mebit.app.data.QuoteCache
import com.mebit.app.data.SavedKey
import com.mebit.app.data.SingleSigAdd
import com.mebit.app.data.SingleSigRemoval
import com.mebit.app.data.SingleSigWallets
import com.mebit.app.data.hardwareKind
import com.mebit.app.data.oneKeyChoices
import com.mebit.app.data.walletsUsing
import com.mebit.app.FilePick
import com.mebit.app.data.CreatedVault
import com.mebit.app.data.ImportPending
import com.mebit.app.data.ImportProblem
import com.mebit.app.data.ImportSaved
import com.mebit.app.data.UNREADABLE_FILE
import com.mebit.app.data.alreadyInAppLine
import com.mebit.app.data.importReview
import com.mebit.app.data.networkRefusal
import com.mebit.app.data.problemOf
import com.mebit.app.data.Replacement
import com.mebit.app.data.SaveState
import com.mebit.app.data.ScanBlocked
import com.mebit.app.data.START_LIST_FIRST_LINE
import com.mebit.app.data.SavedVaults
import com.mebit.app.data.StartNotice
import com.mebit.app.data.VaultCreate
import com.mebit.app.data.VaultDraft
import com.mebit.app.data.VaultRemoval
import com.mebit.app.data.VaultSend
import com.mebit.app.data.VaultsHealth
import com.mebit.app.data.keySigners
import com.mebit.app.data.Wallets
import com.mebit.app.data.addRefusalLine
import com.mebit.app.data.ownKey
import com.mebit.app.data.keyLine
import com.mebit.app.data.unopenedNotice
import com.mebit.app.data.walletNotSavedText
import com.mebit.app.data.ffiImportSeedDraft
import com.mebit.app.data.liveQuoteCache
import com.mebit.app.feature.keys.AddKeyScreen
import com.mebit.app.feature.keys.DeviceRead
import com.mebit.app.feature.keys.HardwareWalletScreen
import com.mebit.app.feature.keys.KeyringScreen
import com.mebit.app.feature.settings.NodeScreen
import com.mebit.app.feature.settings.SettingsScreen
import com.mebit.app.data.LocalBtcUnit
import com.mebit.app.data.NodeSettings
import com.mebit.app.data.UnitSettings
import com.mebit.app.feature.keys.PairMebitOtherScreen
import com.mebit.app.feature.keys.RenameSheet
import com.mebit.app.feature.keys.T13UnsupportedModelScreen
import com.mebit.app.feature.keys.T14VerifyMismatchScreen
import com.mebit.app.feature.keys.T15KeyringEmptyScreen
import com.mebit.app.feature.keys.T15UnverifiedFirstScreen
import com.mebit.app.feature.keys.VerifyKeyScreen
import com.mebit.app.feature.onboarding.AppLockScreen
import com.mebit.app.feature.onboarding.AddressTypeScreen
import com.mebit.app.feature.onboarding.BackupWordsScreen
import com.mebit.app.feature.onboarding.ImportSeedScreen
import com.mebit.app.feature.onboarding.KeyCreatedScreen
import com.mebit.app.feature.onboarding.KeySourceScreen
import com.mebit.app.feature.onboarding.LockMode
import com.mebit.app.feature.onboarding.VerifyWordsScreen
import com.mebit.app.feature.onboarding.WelcomeScreen
import com.mebit.app.feature.onboarding.keyNotKeptText
import com.mebit.app.feature.onboarding.saveNoticeText
import com.mebit.app.feature.vault.CREATE_FAILED_LINE
import com.mebit.app.feature.vault.ChooseKeyScreen
import com.mebit.app.feature.vault.ChooseKeysScreen
import com.mebit.app.feature.vault.HardwareCard
import com.mebit.app.feature.vault.HardwareAddressTypeScreen
import com.mebit.app.feature.vault.HardwareCreatedScreen
import com.mebit.app.feature.vault.PolicyScreen
import com.mebit.app.feature.vault.SingleSigAddressTypeScreen
import com.mebit.app.feature.vault.SingleSigCreatedScreen
import com.mebit.app.feature.vault.duplicateLine
import com.mebit.app.feature.vault.SpendingCard
import com.mebit.app.feature.vault.cardBalanceText
import com.mebit.app.feature.vault.vaultKeyBadge
import com.mebit.app.feature.vault.ReviewScreen
import com.mebit.app.feature.vault.ScriptTypeScreen
import com.mebit.app.feature.vault.T16InvalidMnScreen
import com.mebit.app.feature.vault.T16PolicyDecayingScreen
import com.mebit.app.feature.vault.T17CountMismatchScreen
import com.mebit.app.feature.vault.T18BackendErrorScreen
import com.mebit.app.feature.vault.T20VaultActionsScreen
import com.mebit.app.feature.vault.VaultCreatedScreen
import com.mebit.app.feature.vault.VaultDetailScreen
import com.mebit.app.feature.vault.VaultListScreen
import com.mebit.app.feature.vault.WalletExportScreen
import com.mebit.app.feature.vault.WalletImportScreen
import com.mebit.app.feature.send.keyDeleteItem
import com.mebit.app.feature.send.S1HomeSingleSigScreen
import com.mebit.app.feature.send.S2ReceiveBackupGateScreen
import com.mebit.app.feature.send.S3ReceiveScreen
import com.mebit.app.feature.send.S4SendScreen
import com.mebit.app.feature.send.S5ReviewSignScreen
import com.mebit.app.feature.send.S6SentScreen
import com.mebit.app.feature.send.S7HistoryScreen
import com.mebit.app.feature.send.S8TxDetailScreen
import com.mebit.app.feature.send.ChoiceCard
import com.mebit.app.feature.send.ChooseWalletScreen
import com.mebit.app.feature.send.HardwareHomeScreen
import com.mebit.app.feature.send.HardwareReviewScreen
import com.mebit.app.feature.send.HardwareSendScreen
import com.mebit.app.feature.send.HardwareSignScreen
import com.mebit.app.feature.send.SentSlip
import com.mebit.app.feature.send.hardwareDeleteItem
import com.mebit.app.feature.send.DEMO_TX
import com.mebit.app.feature.send.VaultReceiveScreen
import com.mebit.app.feature.send.DELETE_KEY_FAILED_LINE
import com.mebit.app.feature.send.REMOVE_FAILED_LINE
import com.mebit.app.feature.send.START_LIST_AUTH_FAILED_LINE
import com.mebit.app.feature.send.START_LIST_FAILED_LINE
import com.mebit.app.feature.send.START_LIST_REASON
import com.mebit.app.feature.send.WalletChoice
import com.mebit.app.feature.send.singleSigDeleteItem
import com.mebit.app.feature.send.walletChoices
import com.mebit.app.feature.send.CollectSignaturesScreen
import com.mebit.app.feature.send.DeviceSample
import com.mebit.app.feature.send.SignOnDeviceScreen
import com.mebit.app.feature.send.VaultReviewScreen
import com.mebit.app.feature.send.VaultSendScreen
import com.mebit.app.feature.send.VaultSentScreen
import com.mebit.app.rememberBiometrics
import com.mebit.app.rememberBluetoothAccess
import com.mebit.app.rememberFakeDeviceScript
import com.mebit.app.rememberFakeDeviceSwitch
import com.mebit.app.rememberIsDebugBuild
import com.mebit.app.ui.components.CoverableSheet
import com.mebit.app.ui.components.LocalCovered
import com.mebit.app.ui.components.LocalDebugLinkLift
import com.mebit.app.ui.components.MebitBottomBar
import com.mebit.app.ui.components.MebitScreen
import com.mebit.app.ui.components.bottomBarHeight
import com.mebit.app.ui.components.coversScreen
import com.mebit.app.ui.components.rememberFullSheetState
import com.mebit.app.ui.theme.MbPage
import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.HotTx
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.WalletFileRead
import com.mebit.ffi.signer.hotAccountXpub
import com.mebit.ffi.signer.walletFileRead
import com.mebit.ffi.signer.FoundWallet
import com.mebit.ffi.signer.HwAccountKey
import com.mebit.ffi.signer.WalletKind
import com.mebit.ffi.signer.scanWallets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.mebit.app.feature.send.shownHistory
import com.mebit.app.feature.send.PhoneSample
import com.mebit.app.feature.send.SignOnPhoneScreen

private val ImplementedRoutes = MovieRoute.entries.toSet()

/**
 * One screen on the Back stack and the active phone-key slot. A key switch is a push of a Stop with another place, and Back undoes it.
 * [hardware] is the id of the Jade or Safe 7 wallet a hardware screen shows ([MovieRoute.hardware]), null on every other screen.
 * [singleSig] is the id of the phone single-sig wallet a single-sig screen shows ([MovieRoute.singleSig]), null on every other screen.
 * [sent] is the payment a one-key wallet's slip was opened for ([stackAfterSent]), null on every other screen and on a slip the debug catalog opens.
 */
data class Stop(val route: MovieRoute, val place: Place, val hardware: String? = null, val singleSig: String? = null, val sent: PostedPayment? = null)

/**
 * [WalletGate] passes the wallets, the Stop a saved wallet opens at, Welcome's [startNotice], the book and the Safe 7 [pairings].
 * [biometrics] is the phone's owner check. A test replaces it and every parameter after it, and the app passes none of them.
 * [hardwareWallets] null has the host make its own, because they need the device links it picks.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MebitNavHost(
    wallets: Wallets,
    start: Stop,
    startNotice: StartNotice? = null,
    vaults: SavedVaults,
    pairings: Pairings? = null,
    nodeSettings: NodeSettings,
    unitSettings: UnitSettings = remember { UnitSettings(null) },
    chooseNetwork: (KeyNetwork) -> String? = { null },
    biometrics: Biometrics = rememberBiometrics(),
    appLock: AppLockState = remember { AppLockState() },
    quotes: QuoteCache = remember { liveQuoteCache() },
    singleSigs: SingleSigWallets = remember(vaults, wallets) {
        SingleSigWallets(vaults, phoneKeys = { wallets.listed }, notKept = wallets::notKept, payments = wallets.payments, unopened = { wallets.unopened })
    },
    hardwareWallets: HardwareWallets? = null,
    newVaultSend: (CreatedVault, HardwareLink) -> VaultSend = { vault, link -> VaultSend(vault, wallets.vaultPayments, vaults.network, link = link) },
) {
    val backStack = remember { mutableStateListOf(start) }
    val current = backStack.last()
    // The wallet in use is the wallet of the top Stop. No other state says which one it is, so nothing can disagree with the screen.
    val session = wallets.at(current.place).session
    var catalogOpen by remember { mutableStateOf(false) }
    // A simulator has no Bluetooth: a debug build launched with the switch reaches a fake Jade and Safe 7 in its place.
    val fakeSwitch = rememberFakeDeviceSwitch()
    val scriptText = rememberFakeDeviceScript()
    val fake = remember(fakeSwitch, scriptText) { if (fakeDeviceAllowed() && fakeSwitch) FakeDevice(fakeScript(scriptText)) else null }
    val bluetoothAccess = rememberBluetoothAccess()
    // Every search for a device goes through here, adding a key and signing alike, so none starts before the phone allows it.
    val scan: suspend (WalletKind) -> List<FoundWallet> = fake?.let { it::scan } ?: { kind ->
        bluetoothAccess()?.let { throw ScanBlocked(it) }
        scanWallets(kind)
    }
    val openLink: (FoundWallet) -> DeviceLink = fake?.let { it::open } ?: ::bleLink
    val names = remember(vaults, wallets) { Names(vaults, wallets) }
    val keyring = remember(vaults, wallets, pairings, fake) {
        KeyringStore(scan = scan, book = vaults, ownKeys = { wallets.ownKeys() }, keyNames = { names.keyNames }, pairings = pairings, openLink = openLink)
    }
    val hardware = hardwareWallets ?: remember(vaults, wallets, pairings, fake) { HardwareWallets(vaults, pairings, wallets.payments, openLink = openLink, scan = scan, keyGuards = wallets.keyGuards) }
    val vaultDraft = remember(vaults) { VaultDraft(vaults) }
    // One draft per wizard run: it lives while Policy is on the Back stack.
    val createDraft = remember(vaults, inCreateFlow(backStack)) { CreateWalletDraft(wallets::notKept, vaults) }
    // The key or wallet the rename sheet is open for.
    var naming by remember { mutableStateOf<NameTarget?>(null) }
    // One send from one several-key wallet, made new by every way into 5.1, so a payment and its signatures never outlive the visit.
    var vaultSend by remember { mutableStateOf<VaultSend?>(null) }
    // The device row 5.2 opened 5.3.2 or 5.3.3 for, and the debug catalog's sample state of those screens, which shows none of a send.
    var deviceSigner by remember { mutableStateOf<KeySigner.Device?>(null) }
    var phoneSigner by remember { mutableStateOf<KeySigner.Phone?>(null) }
    var phoneSample by remember { mutableStateOf<PhoneSample?>(null) }
    var deviceSample by remember { mutableStateOf<DeviceSample?>(null) }
    // Import Seed's words and passphrase. They outlive the detour to Address Type and back, and a fresh draft replaces them once
    // the import goes on to the lock step or the user leaves Import Seed by its back chip. Memory only: never rememberSaveable,
    // which Android writes to disk.
    var importDraft by remember { mutableStateOf(ffiImportSeedDraft()) }
    val scope = rememberCoroutineScope()
    var addLine by remember { mutableStateOf<String?>(null) }
    var removeLine by remember { mutableStateOf<String?>(null) }
    var keyDeleteError by remember { mutableStateOf<String?>(null) }
    var deleteBusy by remember { mutableStateOf(false) }
    var askingForWords by remember { mutableStateOf(false) }
    // The file Import is reviewing, and the refusal the Wallet list shows for a file it cannot take. Memory only.
    var importing by remember { mutableStateOf<ImportPending?>(null) }
    var importProblem by remember { mutableStateOf<ImportProblem?>(null) }
    var importLine by remember { mutableStateOf<String?>(null) }
    // Starts as Keyring so the debug catalog can open Verify Key without passing Key Source.
    var keyFlow by remember { mutableStateOf(KeyFlow.Keyring) }
    var verifyRetryRoute by remember { mutableStateOf(MovieRoute.HardwareWallet) }
    var unsupportedModel by remember { mutableStateOf<String?>(null) }
    // The row a tap opened, whole, so the detail draws at once. The catalog opens the demo row until a tap.
    var openedTx by remember { mutableStateOf(DEMO_TX) }

    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { appLock.onBackground() }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { appLock.onForeground(wallets.appLockInForce(vaults)) }

    LaunchedEffect(current) {
        addLine = null
        removeLine = null
        keyDeleteError = null
        importProblem = null
        importLine = null
    }
    // Keyed on words too, so a wallet added in this run is noted once its key exists.
    LaunchedEffect(current.place, session.words.isNotEmpty()) { if (session.words.isNotEmpty()) wallets.noteUsed(current.place) }
    // Testnet's list of its keys, for the mainnet import warning. Keyed on the list it writes, so a wallet added or removed, or an earlier key that changed, is noted.
    LaunchedEffect(wallets.testnetKeyList()) { wallets.noteTestnetKeys() }
    // This host exists only once the wallets are open or there are none, so the book is read after the owner check. Keyed on the owners so keys added before a Create in this run are saved when it lands.
    LaunchedEffect(vaults, wallets.vaultOwners()) { withContext(Dispatchers.Default) { vaults.sync() } }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { scope.launch(Dispatchers.Default) { vaults.sync() } }

    // The one applier of a computed Back stack. The rules live in BackStack.kt.
    fun land(next: List<Stop>) {
        if (next == backStack) return
        backStack.clear()
        backStack.addAll(next)
    }

    fun navigate(route: MovieRoute, place: Place = backStack.last().place) {
        keyFlow = keyFlowAfter(route, keyFlow)
        land(stackAfterOpen(backStack, stopFor(backStack.last(), route, place)))
    }

    // Another try fails the same way while the saved list's key is gone, so the line then says what comes first.
    fun orStartListFirst(line: String): String = if (vaults.health == VaultsHealth.KeyGone) START_LIST_FIRST_LINE else line

    // Confirm Key's tap in a one-key wallet's setup: the wallet of the key the device read, saved under the type picked, then 3.5.2 alone.
    suspend fun saveHardwareWallet(label: String): String? {
        val read = keyring.pending ?: return CREATE_FAILED_LINE
        val device = createDraft.hardwareDevice(keyring.keys) ?: return CREATE_FAILED_LINE
        val key = HwAccountKey(read.xpub, read.fingerprint, read.derivationPath)
        val target = NameTarget.SavedKey(device.id)
        nameSaveLine(target, names.check(target, label), vaults.health)?.let { return it }
        return when (val added = hardware.add(hardwareKind(device.source), createDraft.addressType, key)) {
            is HardwareAdd.Added -> {
                // Only now, so a failed add renames nothing. If this fails the key keeps its old name, and the wallet is still made.
                names.rename(target, label)
                keyring.discardPending()
                land(stackAfterHardwareCreate(backStack, added.wallet.id))
                null
            }
            is HardwareAdd.Duplicate -> duplicateLine(added.name)
            is HardwareAdd.Unreadable, HardwareAdd.NotSaved -> orStartListFirst(CREATE_FAILED_LINE)
        }
    }

    fun returnToKeySource(sourceRoute: MovieRoute) {
        val stops = backStack.toList()
        // keyRetryBackStack keeps a prefix of the routes and may add one on top, so each kept route keeps its Stop's place.
        land(keyRetryBackStack(stops.map { it.route }, sourceRoute).mapIndexed { i, route -> Stop(route, stops.getOrElse(i) { stops.last() }.place) })
    }

    fun goBack() {
        if (backStack.size > 1) backStack.removeAt(backStack.lastIndex)
    }

    fun finishAdd(otherwise: MovieRoute) {
        val next = stackAfterAdd(backStack, otherwise)
        keyFlow = keyFlowAfter(next.last().route, keyFlow)
        land(next)
    }

    fun afterKeySetup() {
        names.settlePhoneKey(current.place, isNew = false)
        if (backStack.first().route == MovieRoute.Welcome) navigate(MovieRoute.AppLock) else finishAdd(endSetup(session))
    }

    fun afterBackup() {
        val firstSetup = session.inFirstSetup
        val next = stackAfterBackup(backStack, firstSetup)
        if (firstSetup && next.last().route != MovieRoute.AppLock) session.endFirstSetup()
        keyFlow = keyFlowAfter(next.last().route, keyFlow)
        land(next)
    }

    fun openSingleSig(id: String, route: MovieRoute) = land(stackAfterOpen(backStack, Stop(route, backStack.last().place, singleSig = id)))

    fun openHardware(id: String, route: MovieRoute) = land(stackAfterOpen(backStack, Stop(route, backStack.last().place, hardware = id)))

    fun openReceive(choice: WalletChoice) = when (choice) {
        is WalletChoice.SingleSig -> when (val link = singleSigs.keyLink(choice.wallet)) {
            is PhoneKeyLink.Present -> if (link.key.session.backupConfirmed) {
                openSingleSig(choice.wallet.id, MovieRoute.S3Receive)
            } else {
                land(stackAfterOpen(backStack, Stop(MovieRoute.S2ReceiveBackupGate, link.key.place, singleSig = choice.wallet.id)))
            }
            PhoneKeyLink.Missing, is PhoneKeyLink.Unopened -> openSingleSig(choice.wallet.id, MovieRoute.S3Receive)
        }
        // A device wallet has no words on this phone, so no backup gate.
        is WalletChoice.Hardware -> openHardware(choice.wallet.id, MovieRoute.HardwareReceive)
        is WalletChoice.Vault -> {
            vaultDraft.selectVault(choice.vault.id)
            navigate(MovieRoute.VaultReceive)
        }
    }

    // A wallet the core cannot read makes no send, and 5.1 says so.
    fun startVaultSend(vault: CreatedVault?) {
        vaultSend = vault?.let { runCatching { newVaultSend(it, hardware.link) }.getOrNull() }
        navigate(MovieRoute.M1SendVault)
    }

    fun openSend(choice: WalletChoice) = when (choice) {
        is WalletChoice.SingleSig -> {
            singleSigs.sendDraft(choice.wallet).reset()
            singleSigs.chain(choice.wallet).dropHeldSend()
            singleSigs.chain(choice.wallet).dropHeldReplacement()
            openSingleSig(choice.wallet.id, MovieRoute.S4Send)
        }
        is WalletChoice.Hardware -> {
            // The chosen wallet's own form, new, and no payment of an earlier visit left drafted or signed.
            hardware.sendDraft(choice.wallet).reset()
            hardware.chain(choice.wallet).dropPayment()
            openHardware(choice.wallet.id, MovieRoute.HardwareSend)
        }
        is WalletChoice.Vault -> {
            vaultDraft.selectVault(choice.vault.id)
            startVaultSend(choice.vault)
        }
    }

    fun addKey(import: Boolean) {
        addLine = wallets.addRefusal()?.let(::addRefusalLine)
        val w = wallets.beginAdd() ?: return
        if (import) {
            importDraft = ffiImportSeedDraft()
            navigate(MovieRoute.ImportSeed, w.place)
        } else {
            w.session.generateThisDevice()
            names.settlePhoneKey(w.place)
            if (w.session.lastError == null && w.session.words.isNotEmpty()) navigate(MovieRoute.KeyCreated, w.place) else addLine = w.session.lastError
        }
    }

    /** Whether importing the 24 words again can bring [link]'s key back now. Not while a key may still open later, because an add is refused then. */
    fun canImportFor(link: PhoneKeyLink): Boolean = link is PhoneKeyLink.Missing || (link is PhoneKeyLink.Unopened && !link.mayOpenLater)

    // Receive's import link for a wallet whose key is gone. A refused add opens Add Key, whose import tap shows why, since Receive has no line for it.
    fun importPhoneKey() = if (wallets.addRefusal() == null) addKey(import = true) else navigate(MovieRoute.AddKey)

    fun takenSingleSigName(fingerprint: String, type: AddressType): String? =
        singleSigs.all.firstOrNull { it.fingerprint.equals(fingerprint, ignoreCase = true) && it.addressType == type }?.name
            ?: hardware.all.firstOrNull { it.fingerprint.equals(fingerprint, ignoreCase = true) && it.addressType == type }?.name

    suspend fun createPhoneSingleSig(key: SavedKey): String? {
        val phone = wallets.listed.firstOrNull { it.session.fingerprint.equals(key.fingerprint, ignoreCase = true) }
            ?: return CREATE_FAILED_LINE
        val accountKey = try {
            withContext(Dispatchers.Default) {
                hotAccountXpub(phone.session.words, phone.session.passphrase, vaults.network, createDraft.addressType)
            }
        } catch (_: Exception) {
            return CREATE_FAILED_LINE
        }
        return when (val added = singleSigs.add(createDraft.addressType, accountKey)) {
            is SingleSigAdd.Added -> {
                land(stackAfterSingleSigCreate(backStack, added.wallet.id))
                null
            }
            is SingleSigAdd.Duplicate -> duplicateLine(added.name)
            SingleSigAdd.KeyNotSaved -> keyNotKeptText(phone.session)
            is SingleSigAdd.Unreadable, SingleSigAdd.NotSaved -> orStartListFirst(CREATE_FAILED_LINE)
        }
    }

    fun runDelete(
        clearError: () -> Unit,
        setError: (String) -> Unit,
        block: suspend (ownerCheck: suspend (String) -> Boolean) -> Unit,
    ) {
        if (deleteBusy) return
        deleteBusy = true
        scope.launch {
            try {
                clearError()
                var authFailed = false
                block { targetName ->
                    when (confirmOwnerForDelete(biometrics, targetName)) {
                        DeleteAuthOutcome.Passed -> true
                        DeleteAuthOutcome.Cancelled -> false
                        DeleteAuthOutcome.Failed -> {
                            authFailed = true
                            false
                        }
                    }
                }
                if (authFailed) setError(DELETE_AUTH_FAILED_LINE)
            } finally {
                deleteBusy = false
            }
        }
    }

    fun removeSingleSig(id: String) {
        val w = singleSigs.find(id) ?: return
        runDelete(
            clearError = { removeLine = null },
            setError = { removeLine = it },
        ) { check ->
            when (singleSigs.remove(w.id) { check(w.name) }) {
                SingleSigRemoval.Removed, SingleSigRemoval.Refused -> Unit
                SingleSigRemoval.NotSaved -> removeLine = REMOVE_FAILED_LINE
            }
        }
    }

    fun removeHardware(w: HardwareWallet) {
        runDelete(
            clearError = { removeLine = null },
            setError = { removeLine = it },
        ) { check ->
            when (hardware.remove(w.id) { check(w.name) }) {
                HardwareRemoval.Removed, HardwareRemoval.Refused -> Unit
                HardwareRemoval.NotSaved -> removeLine = REMOVE_FAILED_LINE
            }
        }
    }

    fun removeVault(vault: CreatedVault) {
        runDelete(
            clearError = { removeLine = null },
            setError = { removeLine = it },
        ) { check ->
            when (vaultDraft.remove(vault.id) { check(vault.name) }) {
                VaultRemoval.Removed, VaultRemoval.Refused -> Unit
                VaultRemoval.NotSaved -> removeLine = REMOVE_FAILED_LINE
            }
        }
    }

    fun deleteKey(key: SavedKey) {
        runDelete(
            clearError = { keyDeleteError = null },
            setError = { keyDeleteError = it },
        ) { check ->
            val phone = wallets.listed.firstOrNull { it.session.ownKey()?.id == key.id }
            val result = if (phone != null) {
                wallets.removeKey(
                    w = phone,
                    book = vaults,
                    ownerCheck = { check(key.label) },
                    onGone = { next ->
                        for (i in backStack.indices) {
                            if (backStack[i].place == phone.place) backStack[i] = backStack[i].copy(place = next.place)
                        }
                    },
                )
            } else {
                keyring.tryDelete(key.id) { check(key.label) }
            }
            when (result) {
                KeyRemoval.Removed, KeyRemoval.Refused -> Unit
                KeyRemoval.NotErased -> keyDeleteError = orStartListFirst(DELETE_KEY_FAILED_LINE)
            }
        }
    }

    fun removeBrokenKey(key: BrokenKey) {
        runDelete(
            clearError = { keyDeleteError = null },
            setError = { keyDeleteError = it },
        ) { check ->
            when (wallets.removeBrokenKey(key.place, vaults) { check(key.name) }) {
                KeyRemoval.Removed, KeyRemoval.Refused -> Unit
                KeyRemoval.NotErased -> keyDeleteError = orStartListFirst(DELETE_KEY_FAILED_LINE)
            }
        }
    }

    fun startNewList() {
        if (deleteBusy) return
        deleteBusy = true
        scope.launch {
            try {
                removeLine = null
                removeLine = when (confirmOwnerFor(biometrics, START_LIST_REASON)) {
                    DeleteAuthOutcome.Passed -> if (withContext(Dispatchers.Default) { vaults.startOver() }) null else START_LIST_FAILED_LINE
                    DeleteAuthOutcome.Cancelled -> null
                    DeleteAuthOutcome.Failed -> START_LIST_AUTH_FAILED_LINE
                }
            } finally {
                deleteBusy = false
            }
        }
    }

    // The one way to the words after first setup, which shows them unasked right after the key is made. A second tap while the
    // system sheet is coming up asks nothing more.
    fun openWords(place: Place) {
        if (askingForWords) return
        askingForWords = true
        scope.launch {
            try {
                if (appLock.confirmWords(biometrics)) navigate(MovieRoute.BackupWords, place)
            } finally {
                askingForWords = false
            }
        }
    }

    val openTx: (HotTx) -> Unit = { tx ->
        openedTx = tx
        navigate(MovieRoute.S8TxDetail)
    }

    val openHardwareTx: (HotTx) -> Unit = { tx ->
        openedTx = tx
        navigate(MovieRoute.HardwareTxDetail)
    }

    val openVaultTx: (HotTx) -> Unit = { tx ->
        openedTx = tx
        navigate(MovieRoute.VaultTxDetail)
    }

    fun backTo(route: MovieRoute) {
        val at = backStack.indexOfLast { it.route == route }
        if (at >= 0) while (backStack.lastIndex > at) backStack.removeAt(backStack.lastIndex)
    }

    // The wallet a hardware screen shows. Only the debug catalog opens one with none named, and it then shows the first.
    val shownHardware = if (current.hardware == null) hardware.all.firstOrNull() else hardware.find(current.hardware)

    val shownSingleSig = if (current.singleSig == null) singleSigs.all.firstOrNull() else singleSigs.find(current.singleSig)

    // Posting a guarded payment's bytes again asks the owner as signing does, so a stranger cannot push out a payment the owner gave up on.
    val confirmRepost: suspend () -> Boolean = { appLock.confirm(biometrics, "ยืนยันการส่งรายการเดิมอีกครั้ง") }

    // A fee bump or a cancel signs a new transaction, so it asks the owner as signing does, with its own reason.
    val confirmReplacement: suspend (Replacement) -> Boolean = { kind ->
        val reason = when (kind) {
            Replacement.FeeBump -> "ยืนยันการเพิ่มค่าธรรมเนียมแล้วส่งใหม่"
            Replacement.Cancel -> "ยืนยันการยกเลิกรายการ"
        }
        appLock.confirm(biometrics, reason)
    }

    val onBack: (() -> Unit)? = if (backStack.size > 1) ({ goBack() }) else null
    // The link is the only caller, and it is gone in a release build. This keeps the sheet shut even if another caller appears.
    val debugBuild = rememberIsDebugBuild()
    val openCatalog = { if (debugBuild) catalogOpen = true }

    val bar = current.route.bar.takeIf { barShown(backStack.first().route) }
    // A sheet that covers a tab screen, the wallet list's QR scanner, hides the bar and gives the screen its room.
    var barHidden by remember { mutableStateOf(false) }
    CompositionLocalProvider(
        LocalDebugLinkLift provides if (bar != null && !barHidden) 22.dp else 0.dp,
        LocalBtcUnit provides unitSettings.current,
        LocalCovered provides (LocalCovered.current || appLock.locked),
    ) {
        CloseNativeSheetsWhileCovered()
        // While a block covers them, the screens leave the accessibility tree, so a screen reader cannot read a balance or an address behind it.
        val hidden = if (LocalCovered.current) Modifier.clearAndSetSemantics {} else Modifier
        Box(Modifier.fillMaxSize().background(MbPage).then(hidden)) {
            val inset = if (bar != null && !barHidden) bottomBarHeight() else 0.dp
            Box(Modifier.fillMaxSize().padding(bottom = inset).consumeWindowInsets(PaddingValues(bottom = inset))) {
                // Keyed on the wallet, so a wallet's screens never inherit another wallet's remembered state, such as its retries, its open key details and its pull.
                key(current.place, current.hardware, current.singleSig) { when (current.route) {
                    MovieRoute.Welcome -> WelcomeScreen(
                        onCreate = { navigate(MovieRoute.KeySource) },
                        onImport = { navigate(MovieRoute.ImportSeed) },
                        onBack = onBack,
                        onOpenCatalog = openCatalog,
                        notice = startNotice,
                        network = vaults.network,
                        onNetwork = { navigate(MovieRoute.Settings) },
                    )
                    MovieRoute.KeySource -> KeySourceScreen(
                        session = session,
                        onPhone = {
                            names.settlePhoneKey(current.place)
                            navigate(MovieRoute.KeyCreated)
                        },
                        onHardware = { navigate(MovieRoute.HardwareWallet) },
                        onBack = onBack,
                        onOpenCatalog = openCatalog,
                    )
                    MovieRoute.ImportSeed -> ImportSeedScreen(
                        session = session,
                        draft = importDraft,
                        onRestored = {
                            importDraft = ffiImportSeedDraft()
                            names.settlePhoneKey(current.place)
                            afterKeySetup()
                        },
                        onBack = onBack?.let { back ->
                            {
                                importDraft = ffiImportSeedDraft()
                                back()
                            }
                        },
                        onOpenCatalog = openCatalog,
                    )
                    MovieRoute.KeyCreated -> KeyCreatedScreen(
                        session = session,
                        onName = { naming = NameTarget.PhoneKey(current.place) },
                        onBackup = { navigate(MovieRoute.BackupWords) },
                        onSkip = { afterKeySetup() },
                        onOpenCatalog = openCatalog,
                    )
                    MovieRoute.BackupWords -> BackupWordsScreen(
                        session = session,
                        onVerifiedReady = { navigate(MovieRoute.VerifyWords) },
                        onSkip = { afterBackup() },
                        onBack = onBack,
                        onOpenCatalog = openCatalog,
                    )
                    MovieRoute.VerifyWords -> VerifyWordsScreen(
                        session = session,
                        onVerified = { afterBackup() },
                        onBack = onBack,
                        onOpenCatalog = openCatalog,
                        onEditPassphrase = { if (backStack.any { it.route == MovieRoute.BackupWords }) backTo(MovieRoute.BackupWords) else navigate(MovieRoute.BackupWords) },
                    )
                    MovieRoute.AddressType -> AddressTypeScreen(
                        session = session,
                        onContinue = {
                            importDraft = ffiImportSeedDraft()
                            afterKeySetup()
                        },
                        // A cold start restores Address Type alone, so Backup Words is pushed when the stack does not hold it.
                        onEditPassphrase = { if (backStack.any { it.route == MovieRoute.BackupWords }) backTo(MovieRoute.BackupWords) else navigate(MovieRoute.BackupWords) },
                        onRejectImport = { backTo(MovieRoute.ImportSeed) },
                        onBack = onBack,
                        onOpenCatalog = openCatalog,
                    )
                    MovieRoute.AppLock -> AppLockScreen(
                        session = session,
                        biometrics = biometrics,
                        mode = LockMode.Enable,
                        // On, whether or not the phone could check its owner now. In the book it also marks first setup as past App Lock
                        // (Wallets.appLockAnswered).
                        onDone = {
                            vaults.edit { it.copy(appLock = true) }
                            finishAdd(endSetup(session))
                        },
                        onOpenCatalog = openCatalog,
                    )
                    MovieRoute.AddKey -> AddKeyScreen(
                        line = addLine,
                        onThisDevice = { addKey(import = false) },
                        onMebitOther = { navigate(MovieRoute.PairMebitOther) },
                        onHardware = { navigate(MovieRoute.HardwareWallet) },
                        onImport = { addKey(import = true) },
                        onBack = onBack,
                        onOpenCatalog = openCatalog,
                    )
                    MovieRoute.PairMebitOther -> PairMebitOtherScreen(
                        store = keyring,
                        onPaired = { navigate(MovieRoute.VerifyKey) },
                        onBack = onBack,
                        onOpenCatalog = openCatalog,
                    )
                    MovieRoute.HardwareWallet -> HardwareWalletScreen(
                        store = keyring,
                        onEnrolled = { navigate(MovieRoute.VerifyKey) },
                        onUnsupported = { model ->
                            unsupportedModel = model
                            navigate(MovieRoute.T13UnsupportedModel)
                        },
                        onBack = onBack,
                        onOpenCatalog = openCatalog,
                    )
                    MovieRoute.VerifyKey -> VerifyKeyScreen(
                        store = keyring,
                        onMatched = { finishAdd(MovieRoute.Keyring) },
                        onMismatch = { source ->
                            verifyRetryRoute = routeBeforeVerify(source, keyFlow)
                            navigate(MovieRoute.T14VerifyMismatch)
                        },
                        onReconnect = { source -> returnToKeySource(routeBeforeVerify(source, keyFlow)) },
                        onBack = onBack,
                        onOpenCatalog = openCatalog,
                    )
                    MovieRoute.Keyring -> KeyringScreen(
                        store = keyring,
                        deleteItem = { key ->
                            val phone = wallets.listed.firstOrNull { it.session.ownKey()?.id == key.id }
                            keyDeleteItem(
                                isPhoneKey = phone != null,
                                saved = phone?.session?.saved == SaveState.Saved,
                                backedUp = key.verified,
                                bookJudged = vaults.judged,
                            )
                        },
                        usingWallets = { key -> if (vaults.judged) vaults.current.walletsUsing(key.fingerprint) else emptyList() },
                        // Only while the backup is unconfirmed: once it is, no screen shows the words again.
                        backup = { key -> if (key.verified) null else wallets.listed.firstOrNull { it.session.ownKey()?.id == key.id }?.let { w -> { openWords(w.place) } } },
                        onDeleteKey = { deleteKey(it) },
                        onRenameKey = { key ->
                            val phone = wallets.listed.firstOrNull { it.session.ownKey()?.id == key.id }
                            naming = if (phone != null) NameTarget.PhoneKey(phone.place) else NameTarget.SavedKey(key.id)
                        },
                        broken = wallets.brokenKeys,
                        onRemoveBroken = { removeBrokenKey(it) },
                        // One line per distinct notice, so two keys whose last write failed do not say it twice.
                        notSaved = wallets.listed.map { it.session }.distinctBy { saveNoticeText(it.saved, it.notSavedBecause, it.lastSaveFailed) },
                        deleteError = keyDeleteError,
                        onClearDeleteError = { keyDeleteError = null },
                        onAddKey = { navigate(MovieRoute.AddKey) },
                        onBack = onBack,
                        onOpenCatalog = openCatalog,
                        onSettings = { navigate(MovieRoute.Settings) },
                    )
                    MovieRoute.Settings -> SettingsScreen(
                        node = nodeSettings,
                        unit = unitSettings,
                        refusal = networkRefusal(wallets.switchHold(), vaults.health),
                        onChooseNetwork = chooseNetwork,
                        onOpenNode = { navigate(MovieRoute.SettingsNode) },
                        onBack = onBack,
                        onOpenCatalog = openCatalog,
                    )
                    MovieRoute.SettingsNode -> NodeScreen(
                        node = nodeSettings,
                        onBack = onBack,
                        onOpenCatalog = openCatalog,
                    )
                    MovieRoute.Policy -> PolicyScreen(
                        draft = createDraft,
                        line = addLine,
                        onMultisig = { navigate(MovieRoute.ChooseKeys) },
                        onSingleSig = { navigate(MovieRoute.ChooseKey) },
                        onBack = onBack,
                        onOpenCatalog = openCatalog,
                    )
                    MovieRoute.ChooseKey -> ChooseKeyScreen(
                        draft = createDraft,
                        keys = oneKeyChoices(keyring.keys),
                        line = addLine,
                        onPhoneKey = { picked ->
                            createDraft.deviceKey = picked.id
                            createDraft.addressType = AddressType.NATIVE_SEGWIT
                            navigate(MovieRoute.SingleSigAddressType)
                        },
                        onDevice = { picked ->
                            createDraft.deviceKey = picked.id
                            createDraft.addressType = AddressType.NATIVE_SEGWIT
                            navigate(MovieRoute.HardwareAddressType)
                        },
                        onAddKey = { navigate(MovieRoute.AddKey) },
                        onBack = onBack,
                        onOpenCatalog = openCatalog,
                    )
                    MovieRoute.SingleSigAddressType -> {
                        val picked = createDraft.device(keyring.keys)
                        SingleSigAddressTypeScreen(
                            draft = createDraft,
                            key = picked,
                            takenBy = { type -> picked?.let { takenSingleSigName(it.fingerprint, type) } },
                            onCreate = { picked?.let { createPhoneSingleSig(it) } ?: CREATE_FAILED_LINE },
                            onBack = onBack,
                            onOpenCatalog = openCatalog,
                        )
                    }
                    MovieRoute.SingleSigCreated -> SingleSigCreatedScreen(
                        wallet = singleSigs.find(current.singleSig),
                        onName = { naming = current.singleSig?.let(NameTarget::SingleSig) },
                        onOpenWallets = { navigate(MovieRoute.VaultList) },
                        onOpenCatalog = openCatalog,
                    )
                    // No device key only from the debug catalog, which opens this step and the next with none picked.
                    MovieRoute.HardwareAddressType -> createDraft.hardwareDevice(keyring.keys)?.let { device ->
                        HardwareAddressTypeScreen(
                            draft = createDraft,
                            device = device,
                            onContinue = { navigate(MovieRoute.HardwareReadKey) },
                            onBack = onBack,
                            onOpenCatalog = openCatalog,
                        )
                    } ?: NoWallet(current.route, onBack, openCatalog)
                    MovieRoute.HardwareReadKey -> {
                        val device = createDraft.hardwareDevice(keyring.keys)
                        if (device == null) {
                            NoWallet(current.route, onBack, openCatalog)
                        } else {
                            HardwareWalletScreen(
                                store = keyring,
                                read = DeviceRead.OneKey(device, createDraft.addressType, vaults.network),
                                onEnrolled = { navigate(MovieRoute.HardwareConfirmKey) },
                                onUnsupported = { model ->
                                    unsupportedModel = model
                                    navigate(MovieRoute.T13UnsupportedModel)
                                },
                                onBack = onBack,
                                onOpenCatalog = openCatalog,
                            )
                        }
                    }
                    MovieRoute.HardwareConfirmKey -> VerifyKeyScreen(
                        store = keyring,
                        onMatched = {}, // the save lands Wallet Created itself, with the new wallet's id
                        onMismatch = {},
                        onReconnect = { goBack() },
                        onBack = onBack?.let { back ->
                            {
                                keyring.discardPending()
                                back()
                            }
                        },
                        onOpenCatalog = openCatalog,
                        save = { label -> saveHardwareWallet(label) },
                        tag = "screen_vault/hw-confirm-key",
                    )
                    MovieRoute.HardwareCreated -> HardwareCreatedScreen(
                        wallet = hardware.find(current.hardware),
                        onName = { naming = current.hardware?.let(NameTarget::Hardware) },
                        onOpenWallets = { navigate(MovieRoute.VaultList) },
                        onOpenCatalog = openCatalog,
                    )
                    MovieRoute.ChooseKeys -> ChooseKeysScreen(
                        draft = createDraft,
                        keys = keyring.keys,
                        wallets = vaults.current.vaults,
                        onAddKey = { navigate(MovieRoute.AddKey) },
                        onContinue = { navigate(MovieRoute.ScriptType) },
                        onBack = onBack,
                        onOpenCatalog = openCatalog,
                    )
                    MovieRoute.ScriptType -> ScriptTypeScreen(
                        network = session.network,
                        onContinue = { navigate(MovieRoute.Review) },
                        onBack = onBack,
                        onOpenCatalog = openCatalog,
                    )
                    MovieRoute.Review -> ReviewScreen(
                        draft = createDraft,
                        keys = keyring.keys,
                        onCreate = { plan ->
                            when (val made = createDraft.create(plan)) {
                                is VaultCreate.Made -> {
                                    vaultDraft.noteCreated(made.vault)
                                    land(stackAfterCreate(backStack))
                                    null
                                }
                                is VaultCreate.KeyNotSaved -> keyNotKeptText(made.key.session)
                                VaultCreate.NotSaved -> walletNotSavedText(vaults)
                                VaultCreate.Refused -> {
                                    navigate(MovieRoute.T18BackendError)
                                    null
                                }
                            }
                        },
                        onBack = onBack,
                        onOpenCatalog = openCatalog,
                    )
                    MovieRoute.VaultCreated -> VaultCreatedScreen(
                        vault = vaultDraft.selectedVault(),
                        network = vaults.network,
                        onName = { naming = vaultDraft.selectedVault()?.let { NameTarget.Vault(it.id) } },
                        onOpenWallets = { navigate(MovieRoute.VaultList) },
                        onOpenCatalog = openCatalog,
                    )
                    MovieRoute.VaultList -> {
                        LaunchedEffect(vaultDraft.created, singleSigs.all, hardware.all) {
                            singleSigs.refreshBalances()
                            hardware.refreshBalances()
                            wallets.refreshVaultBalances(vaultDraft.created)
                        }
                        val wholeKeyring = wallets.wholeKeyring(vaults)
                        VaultListScreen(
                            draft = vaultDraft,
                            vaults = vaults,
                            spending = singleSigs.all.map { w ->
                                val chain = singleSigs.chain(w)
                                val link = singleSigs.keyLink(w)
                                val keyDetail = link.keyLine()
                                val badge = when (link) {
                                    is PhoneKeyLink.Present -> if (link.key.session.backupConfirmed) null else "ยังไม่ได้สำรอง"
                                    PhoneKeyLink.Missing -> "ไม่มีกุญแจ"
                                    is PhoneKeyLink.Unopened -> null // the notice over the list names the keys that did not open
                                }
                                SpendingCard(
                                    id = w.id,
                                    name = w.name,
                                    keyDetail = keyDetail,
                                    sats = chain.balanceSats,
                                    known = chain.balanceKnown,
                                    badge = badge,
                                    keyMissing = link !is PhoneKeyLink.Present,
                                    delete = singleSigDeleteItem(vaults.saving),
                                )
                            },
                            vaultSats = wallets::vaultSats,
                            vaultBadge = { vaultKeyBadge(it, wholeKeyring) },
                            inUse = session,
                            unopenedNotice = unopenedNotice(wallets.unopened, wallets::unopenedName),
                            removeLine = removeLine,
                            onOpenSpending = { id -> openSingleSig(id, MovieRoute.S1HomeSingleSig) },
                            onRemoveSpending = { id -> removeSingleSig(id) },
                            onOpenDetail = { navigate(MovieRoute.VaultDetail) },
                            onRemoveVault = { removeVault(it) },
                            onCreate = { navigate(MovieRoute.Policy) },
                            onExport = { navigate(MovieRoute.WalletExport) },
                            importProblem = importProblem,
                            onProblemClear = { importProblem = null },
                            onImportPicked = { pick ->
                                when (pick) {
                                    FilePick.Cancelled -> Unit
                                    is FilePick.Refused -> importProblem = UNREADABLE_FILE
                                    is FilePick.Picked -> scope.launch {
                                        val read = withContext(Dispatchers.Default) { runCatching { walletFileRead(pick.text, vaults.network) }.getOrNull() }
                                        if (read is WalletFileRead.Read) {
                                            importLine = null
                                            importing = ImportPending(pick.name, read.wallet)
                                            navigate(MovieRoute.WalletImport)
                                        } else {
                                            importProblem = read?.let { problemOf(it, vaults.network) } ?: UNREADABLE_FILE
                                        }
                                    }
                                }
                            },
                            onFullScreen = { barHidden = it },
                            onImportScanned = { wallet ->
                                importLine = null
                                importing = ImportPending("", wallet)
                                navigate(MovieRoute.WalletImport)
                            },
                            onOpenCatalog = openCatalog,
                            onSettings = { navigate(MovieRoute.Settings) },
                            hardware = hardware.all.map { w ->
                                val chain = hardware.chain(w)
                                HardwareCard(w, hardwareKeyName(w, keyring.keys), chain.balanceSats, chain.balanceKnown, hardwareDeleteItem(vaults.saving))
                            },
                            onOpenHardware = { w -> openHardware(w.id, MovieRoute.HardwareHome) },
                            onRemoveHardware = { removeHardware(it) },
                            onRename = { naming = it },
                            onStartList = { startNewList() },
                        )
                    }
                    MovieRoute.VaultDetail -> VaultDetailScreen(
                        vault = vaultDraft.selectedVault(),
                        wallets = wallets,
                        keyring = keyring,
                        wholeKeyring = wallets.wholeKeyring(vaults),
                        quotes = quotes,
                        onReceive = { navigate(MovieRoute.VaultReceive) },
                        onSend = { startVaultSend(vaultDraft.selectedVault()) },
                        onExport = { navigate(MovieRoute.WalletExport) },
                        onHistory = { navigate(MovieRoute.VaultHistory) },
                        onOpenTx = openVaultTx,
                        // The Wallet list is a tab, so it opens as the only entry, and a detail a vault send lands on closes to the list.
                        onClose = { navigate(MovieRoute.VaultList) },
                        onOpenCatalog = openCatalog,
                    )
                    MovieRoute.VaultHistory -> vaultDraft.selectedVault()?.let { vault ->
                        S7HistoryScreen(
                            history = wallets.vaultTxs(vault),
                            onOpenTx = openVaultTx,
                            onBack = onBack,
                            onOpenCatalog = openCatalog,
                            tag = "screen_vaults/history",
                        )
                    } ?: NoWallet(current.route, onBack, openCatalog)
                    MovieRoute.VaultTxDetail -> vaultDraft.selectedVault()?.let { vault ->
                        S8TxDetailScreen(
                            tx = openedTx,
                            // IO, not Default, because a back cannot stop this blocking call and a few of them on a dead network would hold Default's one thread per core.
                            detail = { txid -> withContext(Dispatchers.IO) { wallets.vaultTxDetail(vault, txid) } },
                            walletName = vault.name,
                            network = vaults.network,
                            quotes = quotes,
                            onBack = onBack,
                            onOpenCatalog = openCatalog,
                            tag = "screen_vaults/tx",
                        )
                    } ?: NoWallet(current.route, onBack, openCatalog)
                    MovieRoute.WalletExport -> WalletExportScreen(
                        vault = vaultDraft.selectedVault(),
                        network = vaults.network,
                        onBack = onBack,
                        onOpenCatalog = openCatalog,
                    )
                    MovieRoute.WalletImport -> importing?.let { pending ->
                        WalletImportScreen(
                            fileName = pending.fileName,
                            review = importReview(pending.wallet, createDraft.importName(pending.fileName), keyring.keys, vaults.network),
                            address = pending.wallet.shape.firstAddress,
                            line = importLine,
                            onImport = {
                                when (val saved = createDraft.import(pending.wallet, pending.fileName, keyring.keys)) {
                                    is ImportSaved.Added -> {
                                        vaultDraft.noteCreated(saved.vault)
                                        importing = null
                                        land(stackAfterCreate(backStack))
                                    }
                                    is ImportSaved.Duplicate -> importLine = alreadyInAppLine(saved.name)
                                    ImportSaved.NotSaved -> importLine = walletNotSavedText(vaults)
                                }
                            },
                            onBack = onBack,
                            onOpenCatalog = openCatalog,
                        )
                    } ?: NoWallet(current.route, onBack, openCatalog)
                    MovieRoute.T13UnsupportedModel -> T13UnsupportedModelScreen(
                        model = unsupportedModel,
                        onBack = onBack,
                        onOpenCatalog = openCatalog,
                    )
                    MovieRoute.T14VerifyMismatch -> T14VerifyMismatchScreen(
                        onBack = { returnToKeySource(verifyRetryRoute) },
                        onOpenCatalog = openCatalog,
                    )
                    MovieRoute.T15KeyringEmpty -> T15KeyringEmptyScreen(
                        onAddKey = { navigate(MovieRoute.AddKey) },
                        onBack = onBack,
                        onOpenCatalog = openCatalog,
                    )
                    MovieRoute.T15UnverifiedFirst -> T15UnverifiedFirstScreen(
                        onVerify = { navigate(MovieRoute.VerifyKey) },
                        onBack = onBack,
                        onOpenCatalog = openCatalog,
                    )
                    MovieRoute.T16PolicyDecaying -> T16PolicyDecayingScreen(
                        onBack = onBack,
                        onOpenCatalog = openCatalog,
                    )
                    MovieRoute.T16InvalidMn -> T16InvalidMnScreen(
                        onBack = onBack,
                        onOpenCatalog = openCatalog,
                    )
                    MovieRoute.T17CountMismatch -> T17CountMismatchScreen(
                        onBack = onBack,
                        onOpenCatalog = openCatalog,
                    )
                    MovieRoute.T18BackendError -> T18BackendErrorScreen(
                        onRetry = { navigate(MovieRoute.Review) },
                        onBack = onBack,
                        onOpenCatalog = openCatalog,
                    )
                    MovieRoute.T20VaultActions -> T20VaultActionsScreen(
                        draft = vaultDraft,
                        onBack = onBack,
                        onOpenCatalog = openCatalog,
                    )
                    MovieRoute.S1HomeSingleSig -> shownSingleSig?.let { w ->
                        S1HomeSingleSigScreen(
                            wallet = singleSigs.chain(w),
                            quotes = quotes,
                            onReceive = { openReceive(WalletChoice.SingleSig(w)) },
                            onSend = { openSend(WalletChoice.SingleSig(w)) },
                            onHistory = { navigate(MovieRoute.S7History) },
                            onOpenTx = openTx,
                            onOpenCatalog = openCatalog,
                            onClose = { navigate(MovieRoute.VaultList) },
                        )
                    } ?: NoWallet(current.route, onBack, openCatalog)
                    MovieRoute.S7History -> shownSingleSig?.let { w ->
                        S7HistoryScreen(
                            history = singleSigs.chain(w).shownHistory(),
                            onOpenTx = openTx,
                            onBack = onBack,
                            onOpenCatalog = openCatalog,
                        )
                    } ?: NoWallet(current.route, onBack, openCatalog)
                    MovieRoute.S8TxDetail -> shownSingleSig?.let { w ->
                        S8TxDetailScreen(
                            tx = openedTx,
                            detail = { txid -> singleSigs.chain(w).detail(txid) },
                            walletName = w.name,
                            network = w.network,
                            quotes = quotes,
                            onBack = onBack,
                            onOpenCatalog = openCatalog,
                        )
                    } ?: NoWallet(current.route, onBack, openCatalog)
                    MovieRoute.S2ReceiveBackupGate -> shownSingleSig?.let { w ->
                        when (val link = singleSigs.keyLink(w)) {
                            is PhoneKeyLink.Present -> S2ReceiveBackupGateScreen(
                                wallet = singleSigs.chain(w),
                                keySession = link.key.session,
                                quotes = quotes,
                                // Backed up, the gate gives its place to Receive, so Back from Receive never lands on a gate that forwards again.
                                onBackedUp = { backStack[backStack.lastIndex] = backStack.last().copy(route = MovieRoute.S3Receive) },
                                onGoBackup = { openWords(link.key.place) },
                                onBack = onBack,
                                onOpenCatalog = openCatalog,
                            )
                            PhoneKeyLink.Missing, is PhoneKeyLink.Unopened -> S3ReceiveScreen(
                                wallet = singleSigs.chain(w),
                                walletName = w.name,
                                onSend = { openSend(WalletChoice.SingleSig(w)) },
                                onBack = onBack,
                                onOpenCatalog = openCatalog,
                                onImportKey = if (canImportFor(link)) ::importPhoneKey else null,
                                keyUnopened = link is PhoneKeyLink.Unopened,
                            )
                        }
                    } ?: NoWallet(current.route, onBack, openCatalog)
                    MovieRoute.S3Receive -> shownSingleSig?.let { w ->
                        val link = singleSigs.keyLink(w)
                        S3ReceiveScreen(
                            wallet = singleSigs.chain(w),
                            walletName = w.name,
                            onSend = { openSend(WalletChoice.SingleSig(w)) },
                            onBack = onBack,
                            onOpenCatalog = openCatalog,
                            onImportKey = if (canImportFor(link)) ::importPhoneKey else null,
                            keyUnopened = link is PhoneKeyLink.Unopened,
                        )
                    } ?: NoWallet(current.route, onBack, openCatalog)
                    MovieRoute.S4Send -> shownSingleSig?.let { w ->
                        S4SendScreen(
                            wallet = singleSigs.chain(w),
                            draft = singleSigs.sendDraft(w),
                            quotes = quotes,
                            confirmRepost = confirmRepost,
                            confirmReplacement = confirmReplacement,
                            onContinue = { navigate(MovieRoute.S5ReviewSign) },
                            onReceive = { openReceive(WalletChoice.SingleSig(w)) },
                            onBack = onBack,
                            onOpenCatalog = openCatalog,
                        )
                    } ?: NoWallet(current.route, onBack, openCatalog)
                    MovieRoute.S5ReviewSign -> shownSingleSig?.let { w ->
                        S5ReviewSignScreen(
                            wallet = singleSigs.chain(w),
                            draft = singleSigs.sendDraft(w),
                            quotes = quotes,
                            confirm = { appLock.confirm(biometrics, "ยืนยันการเซ็นส่งเงิน") },
                            confirmRepost = confirmRepost,
                            confirmReplacement = confirmReplacement,
                            onSigned = { land(stackAfterSent(backStack, MovieRoute.S6SentSlip, it)) },
                            onBack = onBack,
                            onOpenCatalog = openCatalog,
                        )
                    } ?: NoWallet(current.route, onBack, openCatalog)
                    // A slip shows the payment it was opened for. Only the debug catalog opens one with none, which shows the wallet's last.
                    MovieRoute.S6Sent -> shownSingleSig?.let { w ->
                        S6SentScreen(
                            sent = current.sent ?: singleSigs.chain(w).lastSent,
                            quotes = quotes,
                            walletName = w.name,
                            variant = "default",
                            node = nodeSettings.current,
                            network = w.network,
                            onHome = { land(stackAfterSlipHome(backStack, MovieRoute.S1HomeSingleSig)) },
                            onBack = onBack,
                            onOpenCatalog = openCatalog,
                        )
                    } ?: NoWallet(current.route, onBack, openCatalog)
                    MovieRoute.S6SentSlip -> shownSingleSig?.let { w ->
                        S6SentScreen(
                            sent = current.sent ?: singleSigs.chain(w).lastSent,
                            quotes = quotes,
                            walletName = w.name,
                            variant = "slip",
                            node = nodeSettings.current,
                            network = w.network,
                            onHome = { land(stackAfterSlipHome(backStack, MovieRoute.S1HomeSingleSig)) },
                            onBack = onBack,
                            onOpenCatalog = openCatalog,
                        )
                    } ?: NoWallet(current.route, onBack, openCatalog)
                    MovieRoute.S6SentBlock -> shownSingleSig?.let { w ->
                        S6SentScreen(
                            sent = current.sent ?: singleSigs.chain(w).lastSent,
                            quotes = quotes,
                            walletName = w.name,
                            variant = "block",
                            node = nodeSettings.current,
                            network = w.network,
                            onHome = { land(stackAfterSlipHome(backStack, MovieRoute.S1HomeSingleSig)) },
                            onBack = onBack,
                            onOpenCatalog = openCatalog,
                        )
                    } ?: NoWallet(current.route, onBack, openCatalog)
                    MovieRoute.S6SentPoster -> shownSingleSig?.let { w ->
                        S6SentScreen(
                            sent = current.sent ?: singleSigs.chain(w).lastSent,
                            quotes = quotes,
                            walletName = w.name,
                            variant = "poster",
                            node = nodeSettings.current,
                            network = w.network,
                            onHome = { land(stackAfterSlipHome(backStack, MovieRoute.S1HomeSingleSig)) },
                            onBack = onBack,
                            onOpenCatalog = openCatalog,
                        )
                    } ?: NoWallet(current.route, onBack, openCatalog)
                    MovieRoute.M1SendVault -> VaultSendScreen(
                        send = vaultSend,
                        quotes = quotes,
                        confirmRepost = confirmRepost,
                        onReview = { navigate(MovieRoute.M2CollectSignatures) },
                        onReceive = { vaultSend?.vault?.let { openReceive(WalletChoice.Vault(it)) } },
                        onBack = onBack,
                        onOpenCatalog = openCatalog,
                    )
                    MovieRoute.M2CollectSignatures -> CollectSignaturesScreen(
                        send = vaultSend,
                        signers = vaultSend?.let { keySigners(it.vault, wallets.listed.map { w -> w.session }, keyring.keys) }.orEmpty(),
                        keyring = keyring.keys,
                        quotes = quotes,
                        onSignOnPhone = { phone ->
                            phoneSample = null
                            phoneSigner = phone
                            navigate(MovieRoute.M3SignOnPhone)
                        },
                        onSignOnDevice = { device ->
                            deviceSample = null
                            deviceSigner = device
                            navigate(MovieRoute.M3SignOnDevice)
                        },
                        onReview = { navigate(MovieRoute.M8ReviewVault) },
                        // 5.8.1: a refused payment can never go out, so 5.1 makes another at a new fee.
                        onAdjustFee = { land(stackAfterAdjustFee(backStack)) },
                        onBack = onBack,
                        onOpenCatalog = openCatalog,
                    )
                    MovieRoute.M3SignOnDevice -> SignOnDeviceScreen(
                        send = vaultSend,
                        signer = deviceSigner,
                        keyring = keyring.keys,
                        nearest = { kind -> hardware.nearest(kind) },
                        pairingKept = hardware.link::keeps,
                        sample = deviceSample,
                        onContinue = { goBack() },
                        onBack = onBack,
                        onOpenCatalog = openCatalog,
                    )
                    MovieRoute.M3SignOnPhone -> SignOnPhoneScreen(
                        send = vaultSend,
                        signer = phoneSigner,
                        keyring = keyring.keys,
                        confirmSign = { appLock.confirm(biometrics, "ยืนยันการเซ็นส่งเงิน") },
                        sample = phoneSample,
                        onContinue = { goBack() },
                        onBack = onBack,
                        onOpenCatalog = openCatalog,
                    )
                    MovieRoute.M8ReviewVault -> VaultReviewScreen(
                        send = vaultSend,
                        // The balance the list or the detail last read, so the review asks the chain nothing.
                        balanceSats = vaultSend?.vault?.let(wallets::vaultSats),
                        quotes = quotes,
                        confirmRepost = confirmRepost,
                        onSent = {
                            vaultSend?.vault?.let { sent ->
                                wallets.forgetVaultRead(sent)
                                vaultDraft.selectVault(sent.id)
                                land(stackAfterVaultSend(backStack))
                            }
                        },
                        // The node refused the payment: 5.2, under the review, shows 5.8.1.
                        onRefused = { goBack() },
                        onBack = onBack,
                        onOpenCatalog = openCatalog,
                    )
                    MovieRoute.M9SentVault -> VaultSentScreen(
                        send = vaultSend,
                        quotes = quotes,
                        node = nodeSettings.current,
                        // stackAfterVaultSend puts the slip on the wallet's detail, so home is one step Back.
                        onHome = { goBack() },
                        onBack = onBack,
                        onOpenCatalog = openCatalog,
                    )
                    MovieRoute.ChooseWalletReceive -> {
                        LaunchedEffect(vaultDraft.created, singleSigs.all, hardware.all) {
                            singleSigs.refreshBalances()
                            hardware.refreshBalances()
                            wallets.refreshVaultBalances(vaultDraft.created)
                        }
                        // The same name, line and figure as the wallet's card on Home's Wallet list.
                        ChooseWalletScreen(
                            choices = walletChoices(singleSigs.all, vaults.current.hardware, vaultDraft.created),
                            card = { choice ->
                                when (choice) {
                                    is WalletChoice.SingleSig -> {
                                        val chain = singleSigs.chain(choice.wallet)
                                        val keyDetail = singleSigs.keyLink(choice.wallet).keyLine()
                                        ChoiceCard(choice.wallet.name, "กุญแจเดียว · $keyDetail", cardBalanceText(chain.balanceSats, chain.balanceKnown, unitSettings.current))
                                    }
                                    is WalletChoice.Hardware -> {
                                        val chain = hardware.chain(choice.wallet)
                                        ChoiceCard(choice.wallet.name, "กุญแจเดียว · ${hardwareKeyName(choice.wallet, keyring.keys)}", cardBalanceText(chain.balanceSats, chain.balanceKnown, unitSettings.current))
                                    }
                                    is WalletChoice.Vault -> {
                                        val sats = wallets.vaultSats(choice.vault)
                                        ChoiceCard(choice.vault.name, "ต้องเซ็น ${choice.vault.m} จาก ${choice.vault.n} กุญแจ", cardBalanceText(sats ?: 0L, known = sats != null, unit = unitSettings.current))
                                    }
                                }
                            },
                            onChoose = { openReceive(it) },
                            onBack = onBack,
                            onOpenCatalog = openCatalog,
                            line = START_LIST_FIRST_LINE.takeIf { vaults.health == VaultsHealth.KeyGone },
                        )
                    }
                    MovieRoute.HardwareHome -> shownHardware?.let { w ->
                        HardwareHomeScreen(
                            wallet = hardware.chain(w),
                            keyName = hardwareKeyName(w, keyring.keys),
                            quotes = quotes,
                            onReceive = { openReceive(WalletChoice.Hardware(w)) },
                            onSend = { openSend(WalletChoice.Hardware(w)) },
                            onHistory = { navigate(MovieRoute.HardwareHistory) },
                            onOpenTx = openHardwareTx,
                            onOpenCatalog = openCatalog,
                            onClose = { navigate(MovieRoute.VaultList) },
                        )
                    } ?: NoWallet(current.route, onBack, openCatalog)
                    MovieRoute.HardwareReceive -> shownHardware?.let { w ->
                        S3ReceiveScreen(
                            wallet = hardware.chain(w),
                            walletName = w.name,
                            onSend = { openSend(WalletChoice.Hardware(w)) },
                            onBack = onBack,
                            onOpenCatalog = openCatalog,
                            tag = "screen_hw/receive",
                        )
                    } ?: NoWallet(current.route, onBack, openCatalog)
                    MovieRoute.HardwareSend -> shownHardware?.let { w ->
                        HardwareSendScreen(
                            wallet = hardware.chain(w),
                            draft = hardware.sendDraft(w),
                            quotes = quotes,
                            confirmRepost = confirmRepost,
                            onContinue = { navigate(MovieRoute.HardwareReview) },
                            onReceive = { openReceive(WalletChoice.Hardware(w)) },
                            onBack = onBack,
                            onOpenCatalog = openCatalog,
                        )
                    } ?: NoWallet(current.route, onBack, openCatalog)
                    MovieRoute.HardwareReview -> shownHardware?.let { w ->
                        HardwareReviewScreen(
                            wallet = hardware.chain(w),
                            draft = hardware.sendDraft(w),
                            quotes = quotes,
                            onSign = { navigate(MovieRoute.HardwareSign) },
                            onBack = onBack,
                            onOpenCatalog = openCatalog,
                        )
                    } ?: NoWallet(current.route, onBack, openCatalog)
                    MovieRoute.HardwareSign -> shownHardware?.let { w ->
                        HardwareSignScreen(
                            wallet = hardware.chain(w),
                            keyName = hardwareKeyName(w, keyring.keys),
                            nearest = { hardware.nearest(w.kind) },
                            pairingKept = remember(w) { hardware.link.keeps(w.fingerprint) },
                            draft = hardware.sendDraft(w),
                            confirmRepost = confirmRepost,
                            onSent = { land(stackAfterSent(backStack, MovieRoute.HardwareSent, it)) },
                            onBack = onBack?.let { { land(stackBehindSign(backStack, drafted = hardware.sendDraft(w).destination.isNotEmpty())) } },
                            onOpenCatalog = openCatalog,
                        )
                    } ?: NoWallet(current.route, onBack, openCatalog)
                    MovieRoute.HardwareSent -> shownHardware?.let { w ->
                        SentSlip(
                            tag = "screen_hw/sent",
                            sent = current.sent ?: hardware.chain(w).lastSent,
                            walletName = w.name,
                            node = nodeSettings.current,
                            network = w.network,
                            quotes = quotes,
                            onHome = { land(stackAfterSlipHome(backStack, MovieRoute.HardwareHome)) },
                            onOpenCatalog = openCatalog,
                        )
                    } ?: NoWallet(current.route, onBack, openCatalog)
                    MovieRoute.HardwareHistory -> shownHardware?.let { w ->
                        S7HistoryScreen(
                            history = hardware.chain(w).shownHistory(),
                            onOpenTx = openHardwareTx,
                            onBack = onBack,
                            onOpenCatalog = openCatalog,
                            tag = "screen_hw/history",
                        )
                    } ?: NoWallet(current.route, onBack, openCatalog)
                    MovieRoute.HardwareTxDetail -> shownHardware?.let { w ->
                        S8TxDetailScreen(
                            tx = openedTx,
                            detail = { txid -> hardware.chain(w).detail(txid) },
                            walletName = w.name,
                            network = w.network,
                            quotes = quotes,
                            onBack = onBack,
                            onOpenCatalog = openCatalog,
                            tag = "screen_hw/tx",
                        )
                    } ?: NoWallet(current.route, onBack, openCatalog)
                    MovieRoute.VaultReceive -> {
                        val vault = vaultDraft.selectedVault()
                        // The address the last read handed out at once, then the one a read now gives, so the screen never waits on the network to show one.
                        val address by produceState<String?>(null, vault) {
                            if (vault == null) return@produceState
                            value = withContext(Dispatchers.Default) { wallets.vaultReceiveAddress(vault) }
                            value = wallets.readVaultReceiveAddress(vault)
                        }
                        VaultReceiveScreen(
                            vault = vault,
                            address = address,
                            fromLastSync = vault != null && wallets.vaultReadFailed(vault),
                            onSend = { startVaultSend(vaultDraft.selectedVault()) },
                            onBack = onBack,
                            onOpenCatalog = openCatalog,
                        )
                    }
                } }
            }
            if (bar != null && !barHidden) {
                MebitBottomBar(
                    selected = bar,
                    onWallets = { navigate(MovieRoute.VaultList) },
                    onKeys = { navigate(MovieRoute.Keyring) },
                    onReceiveSend = { navigate(MovieRoute.ChooseWalletReceive) },
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        }

        naming?.let { target ->
            names.of(target)?.let { name ->
                RenameSheet(target, name, onSave = { nameSaveLine(target, names.rename(target, it), vaults.health) }, onDismiss = { naming = null })
            }
        }

        if (catalogOpen) {
            CoverableSheet(
                onDismissRequest = { catalogOpen = false },
                sheetState = rememberFullSheetState(),
                modifier = Modifier.testTag("route_catalog"),
            ) {
                Text(
                    text = "MOVIE PAGE ROUTES",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                )
                LazyColumn(modifier = Modifier.padding(bottom = 32.dp)) {
                    items(MovieRoute.entries, key = { it.path }) { route ->
                        Text(
                            text = route.eyebrow + " · " + route.titleTh +
                                if (route in ImplementedRoutes) " ✓" else "",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    catalogOpen = false
                                    deviceSample = null
                                    phoneSample = null
                                    navigate(route)
                                }
                                .padding(horizontal = 24.dp, vertical = 12.dp)
                                .testTag("catalog_" + route.path),
                        )
                    }
                    // The states of 5.3.1, 5.4.1 and 5.3.1.1 with the boards' sample data, so each can be set beside its board with no payment.
                    items(PhoneSample.entries, key = { "sample_" + it.tag }) { sample ->
                        Text(
                            text = "SIGN SAMPLE · " + sample.label,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    catalogOpen = false
                                    phoneSample = sample
                                    navigate(MovieRoute.M3SignOnPhone)
                                }
                                .padding(horizontal = 24.dp, vertical = 12.dp)
                                .testTag("catalog_sign_" + sample.tag),
                        )
                    }
                    // The states of 5.3.2 to 5.7.3 with the boards' sample data, so each can be set beside its board with no device.
                    items(DeviceSample.entries, key = { "sample_" + it.tag }) { sample ->
                        Text(
                            text = "SIGN SAMPLE · " + sample.label,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    catalogOpen = false
                                    deviceSample = sample
                                    navigate(MovieRoute.M3SignOnDevice)
                                }
                                .padding(horizontal = 24.dp, vertical = 12.dp)
                                .testTag("catalog_sign_" + sample.tag),
                        )
                    }
                }
            }
        }
    }

    if (appLock.locked) {
        // The lock covers the screens, so their own SystemBack is off and Back sends the app to the background: the lock stays and no
        // screen under it pops.
        SystemBack(rememberLeaveApp())
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MbPage)
                .coversScreen(),
        ) {
            AppLockScreen(
                session = session,
                biometrics = biometrics,
                mode = LockMode.Unlock,
                onDone = { appLock.unlock() },
                onOpenCatalog = {},
            )
        }
    }
}

/** A screen with nothing to show, for want of its wallet or of the device key its step reads: only the debug catalog opens one so. */
@Composable
private fun NoWallet(route: MovieRoute, onBack: (() -> Unit)?, onOpenCatalog: () -> Unit) =
    MebitScreen(eyebrow = route.eyebrow, title = route.titleTh, onBack = onBack, onOpenCatalog = onOpenCatalog, tag = "screen_" + route.path) {}

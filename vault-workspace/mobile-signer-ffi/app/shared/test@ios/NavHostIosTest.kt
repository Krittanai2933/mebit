package com.mebit.app.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.platform.LocalPlatformWindowInsets
import androidx.compose.ui.platform.PlatformInsets
import androidx.compose.ui.platform.PlatformWindowInsets
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.NativeClipboard
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mebit.app.BiometricResult
import com.mebit.app.Biometrics
import com.mebit.app.Marker
import com.mebit.app.CaptureClaim
import com.mebit.app.CaptureGuard
import com.mebit.app.NoticeButton
import com.mebit.app.NoticeDialog
import com.mebit.app.Place
import com.mebit.app.ReadResult
import com.mebit.app.StoreProbe
import com.mebit.app.WriteResult
import com.mebit.app.plainText
import com.mebit.app.toNSData
import com.mebit.app.useNoNode
import com.mebit.app.Why
import com.mebit.app.data.ALL_SATS
import com.mebit.app.data.AppLockState
import com.mebit.app.data.ASKS_NO_NODE
import com.mebit.app.formatThaiDateTime
import com.mebit.app.data.BUMP_TX
import com.mebit.app.data.BtcUnit
import com.mebit.app.data.LiveFeeTiers
import com.mebit.app.data.PAID_SATS
import com.mebit.app.data.POST_REFUSED
import com.mebit.app.data.PostedPayment
import com.mebit.app.data.SendRequest
import com.mebit.app.data.SignedTx
import com.mebit.app.data.amountText
import com.mebit.app.data.thousands
import com.mebit.app.data.twoOfOneKey
import com.mebit.app.feature.send.groupedLines
import com.mebit.app.data.ANY_VERSION
import com.mebit.app.data.CANCEL_TX
import com.mebit.app.data.ClearAnswer
import com.mebit.app.data.CreatedVault
import com.mebit.app.data.CustodyPolicy
import com.mebit.app.data.DamagedGuard
import com.mebit.app.data.DescribedCore
import com.mebit.app.data.DescribedWallet
import com.mebit.app.data.DevicePayment
import com.mebit.app.data.FIRST_TX
import com.mebit.app.data.FeeTier
import com.mebit.app.data.FakeDeviceLink
import com.mebit.app.data.FakePlainFile
import com.mebit.app.data.FakeSecureStore
import com.mebit.app.data.FakeShelf
import com.mebit.app.data.FakeVaultsStorage
import com.mebit.app.data.HardwareLink
import com.mebit.app.data.HardwareWallets
import com.mebit.app.data.JADE_FOUND
import com.mebit.app.data.KeySigner
import com.mebit.app.data.KeySourceLabel
import com.mebit.app.data.KNOWS_NOTHING
import com.mebit.app.data.KeyringStore
import com.mebit.app.data.NameTarget
import com.mebit.app.data.NodeSettings
import com.mebit.app.data.OTHER_SIGNED_HEX
import com.mebit.app.data.OTHER_SIGNED_TXID
import com.mebit.app.data.OnboardingSession
import com.mebit.app.data.PendingPayments
import com.mebit.app.data.PUBLIC_ACCOUNTS
import com.mebit.app.data.PUBLIC_FINGERPRINT
import com.mebit.app.data.PUBLIC_JADE_WALLET
import com.mebit.app.data.PUBLIC_WORDS_12
import com.mebit.app.data.PUBLIC_WORDS_24
import com.mebit.app.data.QuoteCache
import com.mebit.app.data.ReadIs
import com.mebit.app.data.Replacement
import com.mebit.app.data.Repost
import com.mebit.app.data.SIGNED_HEX
import com.mebit.app.data.SIGNED_TXID
import com.mebit.app.data.SaveState
import com.mebit.app.data.SavedKey
import com.mebit.app.data.SavedVaults
import com.mebit.app.data.SavedWallet
import com.mebit.app.data.ScanBlock
import com.mebit.app.data.ScanBlocked
import com.mebit.app.data.SendDraft
import com.mebit.app.data.SelfPaymentRig
import com.mebit.app.data.SingleSigRecord
import com.mebit.app.data.ownKey
import com.mebit.app.data.SingleSigWallets
import com.mebit.app.data.SlowCore
import com.mebit.app.data.SteppedState
import com.mebit.app.data.HomeSource
import com.mebit.app.data.ImportProblem
import com.mebit.app.data.POST_OUT
import com.mebit.app.data.POST_UNKNOWN
import com.mebit.app.data.PayingDeviceWallet
import com.mebit.app.data.PayingPhoneWallet
import com.mebit.app.data.PayingVault
import com.mebit.app.data.PayingWallet
import com.mebit.app.data.PhoneSingleSigChain
import com.mebit.app.data.PhoneKeyLink
import com.mebit.app.data.SECOND_TX
import com.mebit.app.data.WalletMode
import com.mebit.app.data.awaitSoon
import com.mebit.app.data.phoneWallet
import com.mebit.app.data.postReplacementNow
import com.mebit.app.data.prepareReplacementNow
import com.mebit.app.data.TEST_CHECK
import com.mebit.app.data.UNCONFIRMED_CLEAR_OFFER_SECONDS
import com.mebit.app.data.UnconfirmedSend
import com.mebit.app.data.VaultBusy
import com.mebit.app.data.TxDetailLoad
import com.mebit.app.data.VaultDraft
import com.mebit.app.data.VaultSend
import com.mebit.app.data.VaultsHealth
import com.mebit.app.data.Wallets
import com.mebit.app.data.everyPayer
import com.mebit.app.data.oneKeyPayers
import com.mebit.app.data.guardKey
import com.mebit.app.data.guardOf
import com.mebit.app.data.keySigners
import com.mebit.app.data.listing
import com.mebit.app.data.nextRun
import com.mebit.app.data.problemOf
import com.mebit.app.data.unseenLine
import com.mebit.app.data.v1Bytes
import com.mebit.app.data.vaultGuardKey
import com.mebit.app.feature.keys.HardwareWalletScreen
import com.mebit.app.feature.keys.RenameSheet
import com.mebit.app.feature.keys.VerifyKeyScreen
import com.mebit.app.feature.onboarding.AddressTypeScreen
import com.mebit.app.feature.onboarding.FingerprintSheet
import com.mebit.app.feature.onboarding.ImportPassphraseCopy
import com.mebit.app.feature.onboarding.PassphraseSheet
import com.mebit.app.feature.onboarding.TestnetWordsCopy
import com.mebit.app.feature.onboarding.UnlockScreen
import com.mebit.app.feature.send.CollectSignaturesScreen
import com.mebit.app.feature.send.HardwareReviewScreen
import com.mebit.app.feature.send.HardwareSendScreen
import com.mebit.app.feature.send.HardwareSignScreen
import com.mebit.app.feature.send.S3ReceiveScreen
import com.mebit.app.feature.send.S4SendScreen
import com.mebit.app.feature.send.S5ReviewSignScreen
import com.mebit.app.feature.send.S6SentScreen
import com.mebit.app.feature.send.S8TxDetailScreen
import com.mebit.app.feature.send.SentSlip
import com.mebit.app.feature.send.SignOnDeviceScreen
import com.mebit.app.feature.send.SignOnPhoneScreen
import com.mebit.app.feature.send.VaultReviewScreen
import com.mebit.app.feature.send.VaultSendScreen
import com.mebit.app.feature.send.VaultSentScreen
import com.mebit.app.feature.send.groupedAddress
import com.mebit.app.feature.vault.VaultListScreen
import com.mebit.app.ui.components.LocalCovered
import com.mebit.app.ui.components.coversScreen
import com.mebit.app.ui.theme.MebitTheme
import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.BleException
import com.mebit.ffi.signer.FoundWallet
import com.mebit.ffi.signer.HotScan
import com.mebit.ffi.signer.HotSendResult
import com.mebit.ffi.signer.HotTx
import com.mebit.ffi.signer.HotWalletSnapshot
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.MobileSignerException
import com.mebit.ffi.signer.NodeChoice
import com.mebit.ffi.signer.PreparedSend
import com.mebit.ffi.signer.QuotedSend
import com.mebit.ffi.signer.SpendOutput
import com.mebit.ffi.signer.SpendReview
import com.mebit.ffi.signer.TxSeen
import com.mebit.ffi.signer.WalletFileRead
import com.mebit.ffi.signer.WalletKey
import com.mebit.ffi.signer.WalletKind
import com.mebit.ffi.signer.WalletShape
import com.mebit.ffi.signer.chainUseNode
import com.mebit.ffi.signer.generateSoftwareMultisigKey
import com.mebit.ffi.signer.hotAccountXpub
import com.mebit.ffi.signer.hotQuoteSend
import com.mebit.ffi.signer.hotReceiveAddress
import com.mebit.ffi.signer.hotUseStateDir
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.update
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.value
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.jetbrains.compose.resources.ExperimentalResourceApi
import org.jetbrains.compose.resources.LocalResourceReader
import org.jetbrains.compose.resources.ResourceReader
import platform.Foundation.NSBundle
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSThread
import platform.Foundation.NSUUID
import platform.darwin.inet_addr
import platform.posix.AF_INET
import platform.posix.SOCK_STREAM
import platform.posix.bind
import platform.posix.getsockname
import platform.posix.listen
import platform.posix.setenv
import platform.posix.sockaddr_in
import platform.posix.socket
import platform.posix.socklen_tVar
import platform.posix.unsetenv
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource
import kotlin.time.TimeSource

/**
 * The whole navigation host, composed off screen over fake stores and driven through its semantics tree, as a screen reader would. Only iOS
 * can: the host JVM that runs the Android tests has no Compose renderer.
 */
class NavHostIosTest {
    /**
     * A phone after its unlock, with real key derivation, no network and nothing saved but what a test adds. [shelf] and [storage] are
     * what it keeps between processes, so a Phone made over another's is that phone's next launch. [guards] is its pay-twice guard file.
     */
    private class Phone(val shelf: FakeShelf = FakeShelf(), val storage: FakeVaultsStorage = FakeVaultsStorage(), val guards: FakePlainFile = FakePlainFile()) {
        val wallets: Wallets = Wallets(
            shelf,
            payments = PendingPayments(guards),
            forgetScans = {},
            bookKeyName = { book.current.phoneKeyNames[it] },
            bookAnswersAppLock = { book.answersAppLock() },
            probeBook = storage::probe,
        )
        val book: SavedVaults = SavedVaults(storage, KeyNetwork.TEST, owners = { wallets.vaultOwners() }, afterSync = { wallets.moveAppLockInto(book) })

        /** The app killed and opened again over what this phone kept: the gate's route once the owner's unlock passed, and the new process. */
        suspend fun relaunch(): Pair<MovieRoute, Phone> {
            val next = Phone(shelf, storage, guards)
            val gate = WalletGateState(next.wallets)
            gate.unlock("test")
            val boot = gate.boot
            assertTrue(boot is Boot.Open, "the relaunch opened, not $boot")
            return boot.route to next
        }
    }

    /**
     * The phone's owner check, Face ID or the passcode, standing in for the system sheet. It answers [answer], or waits for [hold] when a
     * test sets one, as the sheet stays up until the user acts.
     */
    private class OwnerCheck(var answer: BiometricResult = BiometricResult.Success) : Biometrics {
        var hold: CompletableDeferred<BiometricResult>? = null

        /** Each sheet shown, by its reason line. */
        val asked = mutableListOf<String>()

        override fun available() = true

        override suspend fun authenticate(reason: String, allowPasscode: Boolean): BiometricResult {
            asked += reason
            return hold?.await() ?: answer
        }
    }

    private suspend fun Screen(phone: Phone, start: Stop, owner: Biometrics = OwnerCheck(), height: Int = 1_400): Screen = Screen(height) {
        MebitNavHost(phone.wallets, start, vaults = phone.book, nodeSettings = NodeSettings(null, KeyNetwork.TEST, use = {}), biometrics = owner)
    }

    private suspend fun Screen(height: Int = 1_400, width: Int = 393, fontScale: Float = 1f, content: @Composable () -> Unit): Screen =
        Screen(currentCoroutineContext(), height, width, fontScale, content)

    /**
     * A page that runs on the thread of [test], the context of the test's runBlocking, as a phone runs it on its main thread. By default
     * [ImageComposeScene] runs Compose on any thread that writes a state. A wallet's read that ended while the page closed then waited for the
     * page, the page waited for the read's step ([com.mebit.app.data.inOneStep]), and the suite stood still for ever.
     */
    @OptIn(ExperimentalResourceApi::class)
    private class Screen(test: CoroutineContext, private val height: Int, width: Int, fontScale: Float, content: @Composable () -> Unit) {
        private val clipboard = FakeClipboard()

        /** Each text that a copy button put on the clipboard, oldest first. */
        val copied: List<String?> get() = clipboard.taken

        private val scene = ImageComposeScene(width, height, Density(1f, fontScale), coroutineContext = test.minusKey(Job)) {
            CompositionLocalProvider(LocalResourceReader provides SourceResources, LocalClipboard provides clipboard, content = content)
        }

        private val frames = TimeSource.Monotonic.markNow()

        private fun nodes(): List<SemanticsNode> = scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }

        fun tags(): List<String> = nodes().mapNotNull { it.config.getOrNull(SemanticsProperties.TestTag) }

        private fun node(tag: String): SemanticsNode = nodes().first { it.config.getOrNull(SemanticsProperties.TestTag) == tag }

        /** Draws frames until [tag] shows, for at most ten seconds. */
        suspend fun until(tag: String) {
            val began = TimeSource.Monotonic.markNow()
            while (tag !in tags()) {
                assertTrue(began.elapsedNow() < 10.seconds, "$tag never showed, only ${tags()}")
                frame()
            }
        }

        /** Draws frames until one of [wanted] shows, for at most twenty seconds. */
        suspend fun untilAny(wanted: Set<String>, where: String) {
            val began = TimeSource.Monotonic.markNow()
            while (tags().none { it in wanted }) {
                assertTrue(began.elapsedNow() < 20.seconds, "$where: none of $wanted showed, only ${tags()}")
                frame()
            }
        }

        suspend fun settle() = repeat(20) { frame() }

        suspend fun frame() {
            scene.render(frames.elapsedNow().inWholeNanoseconds)
            delay(16.milliseconds)
        }

        /** Verify Words answered right: in each question's row, the chip of the word at the position its card names. */
        suspend fun verify(words: List<String>) {
            until("cta_verify")
            settle()
            val all = nodes()
            fun text(n: SemanticsNode) = n.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }.orEmpty()
            val chips = all.filter { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("chip_") == true }
            val cards = all.filter { text(it).startsWith("คำที่ ") }
            assertEquals(3, cards.size, "Verify Words asks three words")
            for (card in cards) {
                val word = words[text(card).removePrefix("คำที่ ").trim().toInt() - 1]
                val below = chips.filter { it.boundsInRoot.top > card.boundsInRoot.top }
                val row = below.filter { it.boundsInRoot.top <= below.minOf { c -> c.boundsInRoot.top } + 1f }
                val chip = row.first { it.config.getOrNull(SemanticsProperties.TestTag) == "chip_$word" }
                assertNotNull(chip.config.getOrNull(SemanticsActions.OnClick)?.action, "chip_$word takes a tap").invoke()
                frame()
            }
            tap("cta_verify")
        }

        fun takesATap(tag: String): Boolean = tag in tags() && SemanticsProperties.Disabled !in node(tag).config

        /** Every button and link that is on, by its tag. */
        fun buttons(): List<String> = nodes().filter { SemanticsActions.OnClick in it.config && SemanticsProperties.Disabled !in it.config }.mapNotNull { it.config.getOrNull(SemanticsProperties.TestTag) }

        fun close() = scene.close()

        /** Whether all of [tag]'s element is in view, not scrolled out of the window. */
        fun inView(tag: String): Boolean = node(tag).run { boundsInRoot.height >= size.height - 1 && size.height > 0 }

        /** Whether all of the element that says [text] is in view. */
        fun textInView(text: String): Boolean =
            nodes().first { n -> n.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text } == text }.run { boundsInRoot.height >= size.height - 1 && size.height > 0 }

        /** Whether all of [text] is on the screen. */
        fun drawnWhole(text: String): Boolean = notCut(text) && onScreen(said(text))

        /** Whether the last line of [text] is on the screen, though its first may be scrolled out. */
        fun endsOnScreen(text: String): Boolean = notCut(text) && said(text).run { positionInWindow.y + size.height } in 0f..height.toFloat()

        /** A text that takes all the height it was given may have lost its last lines. */
        private fun notCut(text: String): Boolean = laidOut(said(text)).notCut()

        private fun TextLayoutResult.notCut(): Boolean = size.height < layoutInput.constraints.maxHeight

        private fun laidOut(node: SemanticsNode): TextLayoutResult {
            val layout = mutableListOf<TextLayoutResult>()
            assertNotNull(node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action, "${node.config} is a text").invoke(layout)
            return layout.single()
        }

        /**
         * What is wrong with how the page draws the line [tag] of a transaction, whose row ends at [end]. Nothing is when its words, its copy button
         * and the whole txid are all uncut, the button is one line at the right end of the row, and the txid under it breaks only between its groups.
         */
        fun wrongIn(tag: String, end: Float): List<String> {
            val (words, button, txid) = partsOf(tag).map { node(it) }
            // [TextLayoutResult.hasVisualOverflow] would not do, because it calls every text cut that is shorter than its row.
            fun uncut(node: SemanticsNode) = laidOut(node).run { notCut() && (0 until lineCount).all { getLineRight(it) <= size.width + 1 } } &&
                node.boundsInRoot.let { it.width >= node.size.width - 1 && it.height >= node.size.height - 1 && it.left >= 0 && it.right <= end + 1 }
            val groups = laidOut(txid).run { (0 until lineCount).flatMap { layoutInput.text.text.substring(getLineStart(it), getLineEnd(it)).trim().split(" ") } }
            return listOf(
                "the words are cut" to !uncut(words),
                "the button is cut" to !uncut(button),
                "the button is in ${laidOut(button).lineCount} lines" to (laidOut(button).lineCount != 1),
                "the button ends at ${button.boundsInRoot.right}, not $end" to (button.boundsInRoot.right < end - 1),
                "the button is over the words" to (words.boundsInRoot.right > button.boundsInRoot.left),
                "the txid is cut" to !uncut(txid),
                "the txid is not under the row" to (txid.boundsInRoot.top < maxOf(words.boundsInRoot.bottom, button.boundsInRoot.bottom)),
                "the txid breaks inside a group: $groups" to groups.any { it.length != 8 },
            ).filter { it.second }.map { it.first }
        }

        private fun said(text: String): SemanticsNode = nodes().first { n -> n.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text } == text }

        /** Whether [tag]'s button is on the screen in its full height. */
        fun wholeButton(tag: String): Boolean = whole(tag, 54)

        /** Whether [tag]'s element is [tall] and all of it is on the screen, clear of a [keyboard]. */
        fun whole(tag: String, tall: Int, keyboard: Int = 0): Boolean = node(tag).run { size.height == tall && onScreen(this, keyboard) }

        /** Whether all of [tag]'s element is on the screen, clear of a [keyboard]. */
        fun clear(tag: String, keyboard: Int): Boolean = node(tag).run { size.height > 0 && onScreen(this, keyboard) }

        private fun onScreen(node: SemanticsNode, keyboard: Int = 0): Boolean =
            node.boundsInWindow.let { it.height >= node.size.height - 1 && it.top >= 0 && it.bottom <= height - keyboard }

        /** The part of [sheet] that scrolls. */
        private fun scrolls(sheet: String): SemanticsNode {
            fun inside(n: SemanticsNode): SemanticsNode? = if (SemanticsProperties.VerticalScrollAxisRange in n.config) n else n.children.firstNotNullOfOrNull(::inside)
            return assertNotNull(inside(node(sheet)), "$sheet has a part that scrolls")
        }

        private fun way(sheet: String) = scrolls(sheet).config[SemanticsProperties.VerticalScrollAxisRange]

        /** How far down [sheet] is scrolled. */
        fun scrolledIn(sheet: String): Float = way(sheet).value()

        /** Flicks [sheet] up with a finger until it is at its end. */
        suspend fun flickToEnd(sheet: String) {
            var flicks = 0
            while (way(sheet).run { value() < maxValue() }) {
                assertTrue(flicks++ < 20, "$sheet never came to its end")
                scrolls(sheet).boundsInWindow.run { finger(center, by = -height) }
            }
        }

        /** Leaves [sheet] scrolled [down] from its top, or at its end where that is nearer, as a screen reader scrolls it: with no finger and no lift. */
        suspend fun scrollDown(sheet: String, down: Float) {
            val way = way(sheet).run { minOf(down, maxValue()) - value() }
            assertNotNull(scrolls(sheet).config[SemanticsActions.ScrollBy].action).invoke(0f, way)
            rest()
        }

        /** A finger that lands in the middle of [sheet]'s scroll, moves down by [by] in [ms] milliseconds and lifts. */
        suspend fun flickBack(sheet: String, by: Float, ms: Int) = finger(scrolls(sheet).boundsInWindow.center, by, ms)

        /** The colours in the part of [sheet] that scrolls, as it is drawn now. */
        fun colours(sheet: String): Set<Color> {
            val drawn = scene.render(frames.elapsedNow().inWholeNanoseconds).toComposeImageBitmap().toPixelMap()
            val seen = scrolls(sheet).boundsInWindow
            return (seen.top.toInt() + 1 until seen.bottom.toInt() - 1).flatMap { y -> (seen.left.toInt() until seen.right.toInt()).map { x -> drawn[x, y] } }.toSet()
        }

        /** A finger that lands on [text], flicks down by [by], or up when that is negative, and lifts. */
        suspend fun swipe(text: String, by: Float) = finger(said(text).boundsInWindow.center, by)

        /** A finger's tap on [tag], which needs a button that has a size and is in view, as [tap] does not. */
        suspend fun press(tag: String) = finger(node(tag).boundsInWindow.center, 0f)

        /** Copies with the button [tag], as a finger does, and comes back while the button says so, which it does for a moment only. */
        suspend fun copy(tag: String) {
            val at = node(tag).boundsInWindow.center
            for (type in listOf(PointerEventType.Press, PointerEventType.Release)) {
                scene.sendPointerEvent(type, at, timeMillis = frames.elapsedNow().inWholeMilliseconds, type = PointerType.Touch)
                frame()
            }
            untilSays(tag, "คัดลอกแล้ว")
        }

        /** Draws frames until [tag]'s element says [text], for at most ten seconds. It may be gone meanwhile, as an error line is while its call runs again. */
        suspend fun untilSays(tag: String, text: String) {
            fun said() = if (tag in tags()) text(tag) else null
            val began = TimeSource.Monotonic.markNow()
            while (said() != text) {
                assertTrue(began.elapsedNow() < 10.seconds, "$tag never said $text, only ${said()}")
                frame()
            }
        }

        /** The events are [ms] / 10 apart by their own times, however long a frame takes here, because the speed at the lift decides a flick. */
        private suspend fun finger(from: Offset, by: Float, ms: Int = 160) {
            val began = frames.elapsedNow().inWholeMilliseconds
            fun send(type: PointerEventType, step: Int) =
                scene.sendPointerEvent(type, from.copy(y = from.y + by * step / 10), timeMillis = began + ms * step / 10, type = PointerType.Touch)
            send(PointerEventType.Press, 0)
            frame()
            for (step in 1..10) {
                send(PointerEventType.Move, step)
                frame()
            }
            send(PointerEventType.Release, 10)
            rest()
        }

        fun top(tag: String): Float = node(tag).boundsInRoot.top

        /** Draws frames until nothing on the screen moved for ten of them, so an animated scroll is over. */
        suspend fun rest() {
            val began = TimeSource.Monotonic.markNow()
            var last = emptyList<Float>()
            var still = 0
            while (still < 10) {
                assertTrue(began.elapsedNow() < 10.seconds, "the screen never came to rest")
                frame()
                val now = nodes().map { it.positionInRoot.y }
                still = if (now == last) still + 1 else 0
                last = now
            }
        }

        /** The texts of the page and its buttons that are wholly in view, in reading order. */
        fun textsInView(): List<String> = nodes().filter { it.size.height > 0 && it.boundsInRoot.height >= it.size.height - 1 }
            .mapNotNull { n -> n.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text } }

        /** Where [tag]'s element starts and ends across the page. */
        fun across(tag: String): Pair<Float, Float> = node(tag).boundsInRoot.run { left to right }

        /** How far down the page is scrolled. */
        fun scrolled(): Float = nodes().first { SemanticsProperties.VerticalScrollAxisRange in it.config }.config[SemanticsProperties.VerticalScrollAxisRange].value()

        /** How far down the page can be scrolled. */
        fun scrollsTo(): Float = nodes().first { SemanticsProperties.VerticalScrollAxisRange in it.config }.config[SemanticsProperties.VerticalScrollAxisRange].maxValue()

        /** Scrolls the page to its end, or back to its top. It asks for just the way that is left, because a longer scroll goes on when the page grows. */
        suspend fun scroll(toEnd: Boolean) {
            val page = nodes().first { SemanticsProperties.VerticalScrollAxisRange in it.config }.config
            val way = page[SemanticsProperties.VerticalScrollAxisRange].run { (if (toEnd) maxValue() else 0f) - value() }
            assertNotNull(page[SemanticsActions.ScrollBy].action).invoke(0f, way)
            rest()
        }

        /** Scrolls the page until all of [tag] is in view and no further, as a user who looks for it does. */
        suspend fun lookFor(tag: String) {
            if (inView(tag)) return
            val page = nodes().first { SemanticsProperties.VerticalScrollAxisRange in it.config }
            val at = node(tag).run { positionInRoot.y..positionInRoot.y + size.height }
            val seen = page.boundsInRoot
            assertNotNull(page.config[SemanticsActions.ScrollBy].action).invoke(0f, if (at.start < seen.top) at.start - seen.top else at.endInclusive - seen.bottom)
            rest()
        }

        fun text(tag: String): String = node(tag).config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }.orEmpty()

        /** What the user typed in [tag]'s field, or what the app put there. */
        fun typed(tag: String): String = assertNotNull(node(tag).config.getOrNull(SemanticsProperties.EditableText), "$tag is a field").text

        /** What [tag]'s field holds, without the dots that a masked one shows. */
        fun held(tag: String): String = assertNotNull(node(tag).config.getOrNull(SemanticsProperties.InputText), "$tag is a field").text

        /** What a screen reader reads for [tag]'s element: its own texts and its merged children's. */
        fun spoken(tag: String): List<String> =
            scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }
                .first { it.config.getOrNull(SemanticsProperties.TestTag) == tag }
                .config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }

        /** [spoken] for a button that may have a name of its own, which a screen reader reads in place of its texts. */
        fun readOut(tag: String): String = (node(tag).config.getOrNull(SemanticsProperties.ContentDescription) ?: spoken(tag)).joinToString(" ")

        /** Every text on the screen. */
        fun texts(): List<String> = nodes().mapNotNull { n -> n.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text } }

        /** Invokes [tag]'s tap twice before the next frame, as two quick taps land. */
        suspend fun doubleTap(tag: String) {
            until(tag)
            val tap = assertNotNull(node(tag).config.getOrNull(SemanticsActions.OnClick)?.action, "$tag takes a tap")
            tap()
            tap()
            frame()
        }

        /** The tap that [tag] takes as the page is drawn now, for a test that lets something else end between it and the next frame. */
        fun tapOf(tag: String): () -> Boolean = assertNotNull(node(tag).config.getOrNull(SemanticsActions.OnClick)?.action, "$tag takes a tap")

        /** Invokes the tap of each of [tags] in order before the next frame, as fingers on two buttons land. */
        suspend fun tapTogether(tags: List<String>) {
            for (tap in tags.map { assertNotNull(node(it).config.getOrNull(SemanticsActions.OnClick)?.action, "$it takes a tap") }) tap()
            frame()
        }

        /** Welcome's import of the public 24 words, up to App Lock. */
        suspend fun import() {
            tap("cta_import")
            tap("seed_slot_0")
            type("seed_input", PUBLIC_WORDS_24.joinToString(" ") + " ")
            settle()
            tap("cta_import_seed")
            until("screen_onboarding/app-lock")
        }

        suspend fun tap(tag: String) {
            until(tag)
            assertNotNull(node(tag).config.getOrNull(SemanticsActions.OnClick)?.action, "$tag takes a tap").invoke()
            frame()
        }

        /** Puts the cursor in [tag]'s field, as a tap on it does. */
        suspend fun focus(tag: String) {
            until(tag)
            assertNotNull(node(tag).config.getOrNull(SemanticsActions.RequestFocus)?.action, "$tag takes the focus").invoke()
            rest()
        }

        suspend fun type(tag: String, text: String) {
            until(tag)
            assertNotNull(node(tag).config.getOrNull(SemanticsActions.SetText)?.action, "$tag takes text").invoke(AnnotatedString(text))
            frame()
        }
    }

    private suspend fun phoneWithAKeyAndNoWallet(): Phone = Phone().also { phone ->
        phone.wallets.at(Place.FIRST).session.restoreFromWords(PUBLIC_WORDS_12)
        assertEquals(SaveState.Saved, phone.wallets.at(Place.FIRST).session.saved)
        phone.wallets.at(Place.FIRST).session.endFirstSetup()
        phone.book.sync()
        assertEquals(emptyList(), phone.book.current.singleSigs)
    }

    /** What [route] shows on [phone] once it settled, but for the tag that names the screen. */
    private suspend fun shows(phone: Phone, route: MovieRoute): List<String> =
        Screen(phone, Stop(route, Place.FIRST)).run {
            settle()
            tags().also { assertTrue(it.any { tag -> tag.startsWith("screen_") }, "$route shows a screen, only $it") }
                .filterNot { it.startsWith("screen_") }
                .also { close() }
        }

    /** A wallet's read writes its figures on a thread of its own. The page takes them on the test's thread, never on that one ([Screen]). */
    @Test
    fun aReadOnAnotherThreadNeverRunsThePageThere(): Unit = runBlocking {
        var sats: Int by SteppedState(0)
        val taken = mutableListOf<Pair<Int, Boolean>>()
        val screen = Screen {
            LaunchedEffect(Unit) { snapshotFlow { sats }.collect { taken += it to NSThread.isMainThread } }
        }
        screen.settle()
        withContext(Dispatchers.Default) { sats = 1 }
        screen.settle()
        screen.close()
        assertEquals(listOf(0 to true, 1 to true), taken, "each figure the page took, and whether on the test's thread")
    }

    // Review 6435912401: a kill between Key Created and App Lock must not skip App Lock for good.
    @Test
    fun aFirstCreateKilledOnKeyCreatedOpensAppLockWhoseAnswerLandsOnTheKeyringAndThenTheWalletList(): Unit = runBlocking {
        val phone = Phone()
        Screen(phone, Stop(MovieRoute.Welcome, Place.FIRST)).run {
            tap("cta_create")
            tap("cta_phone")
            until("screen_onboarding/key-created")
            close() // killed
        }
        val (route, second) = phone.relaunch()
        assertEquals(MovieRoute.AppLock, route, "the launch after the kill")
        Screen(second, Stop(route, Place.FIRST)).run {
            tap("cta_enable_lock")
            until("screen_keys/keyring")
            close()
        }
        assertEquals(true, second.book.current.appLock, "the book holds the answer")
        val (after, third) = phone.relaunch()
        assertEquals(MovieRoute.VaultList, after, "the launch after App Lock was answered")
        assertTrue(third.wallets.listed.single().session.appLockEnabled, "the key's record holds App Lock on")
    }

    // The name sheet on Key Created saves the book, which is no answer to App Lock.
    @Test
    fun aFirstKeyNamedOnKeyCreatedAndKilledOpensAppLockUntilItIsAnsweredAndKeepsItsName(): Unit = runBlocking {
        val phone = Phone()
        Screen(phone, Stop(MovieRoute.Welcome, Place.FIRST)).run {
            tap("cta_create")
            tap("cta_phone")
            tap("cta_name_created")
            type("rename_field", "กุญแจแม่")
            tap("cta_rename_save")
            settle()
            assertFalse("rename_error" in tags(), "the name was saved: ${tags()}")
            assertTrue("screen_onboarding/key-created" in tags(), "naming stays on Key Created")
            close() // killed
        }
        assertTrue(phone.storage.text.isNotEmpty(), "the name saved the book")
        repeat(2) { assertEquals(MovieRoute.AppLock, phone.relaunch().first, "launch ${it + 2}, not answered yet") }
        val (route, next) = phone.relaunch()
        Screen(next, Stop(route, Place.FIRST)).run {
            tap("cta_enable_lock")
            until("screen_keys/keyring")
            close()
        }
        repeat(2) {
            val (after, later) = phone.relaunch()
            assertEquals(MovieRoute.VaultList, after, "launch ${it + 1} after the answer")
            later.book.sync() // as the navigation host reads it
            assertEquals(true, later.book.current.appLock, "the book holds the answer")
            assertTrue(later.wallets.appLockInForce(later.book), "App Lock is on as answered")
            assertEquals("กุญแจแม่", later.wallets.ownKeys().single().label, "launch ${it + 1} after the answer")
        }
    }

    @Test
    fun aFirstImportKilledOnAppLockWhoseCopyThenCannotBeReadGoesOnWithAppLockOnAndOpensTheWalletList(): Unit = runBlocking {
        val phone = Phone()
        Screen(phone, Stop(MovieRoute.Welcome, Place.FIRST)).run {
            import()
            close() // killed on App Lock
        }
        val (route, second) = phone.relaunch()
        assertEquals(MovieRoute.AppLock, route)
        // The read-back cannot answer, so only the link goes on, with no owner verified and App Lock on.
        phone.shelf.places.getValue(Place.FIRST).read = ReadResult.Unavailable(Why.TryLater)
        Screen(second, Stop(route, Place.FIRST)).run {
            tap("cta_enable_lock")
            until("lock_unavailable")
            assertEquals(STEP_NOT_CHECKED, text("lock_unavailable"))
            assertTrue("screen_onboarding/app-lock" in tags(), "the first button waits on the step")
            assertFalse(second.wallets.appLockInForce(second.book), "nothing covers the step")
            tap("cta_skip_lock")
            until("screen_keys/keyring")
            close()
        }
        phone.shelf.places.getValue(Place.FIRST).read = null
        assertEquals(true, second.book.current.appLock)
        assertTrue(second.wallets.appLockInForce(second.book), "in force at once")
        assertFalse(second.wallets.listed.single().session.appLockEnabled, "nobody verified, so the key's record holds no flag")
        repeat(2) {
            val (after, third) = phone.relaunch()
            assertEquals(MovieRoute.VaultList, after, "launch ${it + 1} after the step")
            third.book.sync()
            assertTrue(third.wallets.appLockInForce(third.book), "launch ${it + 1} after the step")
        }
    }

    /** The phone's lock is fine and the copy is what failed, so the first button goes on by itself, and the key stays in memory only. */
    @Test
    fun aFirstKeyWhoseCopyIsGivenUpAtTheStepGoesOnWithAppLockOnNowAndAtTheNextLaunch(): Unit = runBlocking {
        val phone = Phone(FakeShelf(Marker.Absent))
        assertEquals(Boot.Onboarding, WalletGateState(phone.wallets).boot) // the cold start that lets a book be saved with no saved key
        Screen(phone, Stop(MovieRoute.Welcome, Place.FIRST)).run {
            import()
            phone.shelf.places.getValue(Place.FIRST).read = ReadResult.Unreadable
            tap("cta_enable_lock")
            until("screen_keys/keyring")
            settle()
            close()
        }
        val session = phone.wallets.at(Place.FIRST).session
        assertEquals(SaveState.NotSaved, session.saved, "the copy was given up, or this proves nothing")
        assertEquals(1, phone.shelf.places.getValue(Place.FIRST).writes.size, "and no new copy that nobody read back was made")
        assertFalse(session.appLockEnabled)
        assertEquals(true, phone.book.current.appLock)
        assertTrue(phone.wallets.appLockInForce(phone.book), "in force at once")
        val (route, next) = phone.relaunch()
        assertEquals(MovieRoute.VaultList, route)
        next.book.sync()
        assertEquals(emptyList(), next.wallets.listed, "no key opens")
        assertEquals(true, next.book.current.appLock, "the book outlived the copy")
        assertTrue(next.wallets.appLockInForce(next.book))
    }

    @Test
    fun aStepPassedWithNoOwnerVerifiedThatTheBookCouldNotSaveIsInForceAtOnceAndOpensAppLockAgain(): Unit = runBlocking {
        val phone = Phone()
        Screen(phone, Stop(MovieRoute.Welcome, Place.FIRST)).run {
            import()
            phone.shelf.places.getValue(Place.FIRST).read = ReadResult.Unavailable(Why.TryLater)
            phone.storage.failWrite = true
            tap("cta_skip_lock")
            until("screen_keys/keyring")
            close()
        }
        assertTrue(phone.wallets.appLockInForce(phone.book), "in force in the running app, though the book could not be saved")
        phone.shelf.places.getValue(Place.FIRST).read = null
        phone.storage.failWrite = false
        assertEquals(MovieRoute.AppLock, phone.relaunch().first, "the answer was lost, so App Lock asks again")
    }

    /** A phone that an earlier build left with App Lock off in its book, with a one-key wallet of its own key and one of a Jade that holds the same phrase. */
    private suspend fun phoneLeftWithAppLockOff(): Pair<MovieRoute, Phone> {
        val phone = phoneWithAKeyAndNoWallet()
        phone.book.edit {
            it.copy(
                singleSigs = listOf(walletOf("sig_1", phone.wallets.at(Place.FIRST).session)), lastSingleSigNumber = 1,
                hardware = listOf(PUBLIC_JADE_WALLET), lastHardwareNumber = 1, appLock = false,
            )
        }
        assertFalse(phone.wallets.at(Place.FIRST).session.appLockEnabled, "the key's record holds no flag")
        assertTrue(phone.storage.text.endsWith("1 2\n"), "the stored book says off")
        return phone.relaunch()
    }

    /** How the owner's sheet can end without a match. */
    private val noMatch = listOf(BiometricResult.Cancelled, BiometricResult.Failed, BiometricResult.LockedOut, BiometricResult.Unavailable("NoScreenLock"))

    /**
     * The screens of the running app over a stored off, with a payment that may be out. The node refuses every connection, so
     * a post that was let through ends in a line of its own, and one that was not leaves none. With no balance the Send form offers no way
     * out, so the debug catalog opens the page that does, over the wallet that its Home read.
     */
    @OptIn(ExperimentalForeignApi::class)
    @Test
    fun aRepostAndACancelAskTheOwnerEachTimeOnAPhoneLeftWithAppLockOff(): Unit = runBlocking {
        val repostLines = setOf("unconfirmed_repost_unknown", "unconfirmed_repost_refused", "unconfirmed_repost_failed")
        val repostReason = "ยืนยันการส่งรายการเดิมอีกครั้ง"
        val cancelReason = "ยืนยันการยกเลิกรายการ"
        chainUseNode(NodeChoice.Own("https://127.0.0.1:9/api"), KeyNetwork.TEST)
        setenv("MEBIT_TEST_MODE", "1", 1) // shows the catalog's link
        try {
            for (answer in noMatch + BiometricResult.Success) {
                val (route, phone) = phoneLeftWithAppLockOff()
                assertEquals(MovieRoute.VaultList, route, "never the App Lock step again")
                phone.book.sync()
                val oneKey = phone.book.current.singleSigs.single()
                assertEquals(oneKey.guardKey, PUBLIC_JADE_WALLET.guardKey, "both are the public phrase's account, so they share one guard")
                val guard = "${oneKey.guardKey} $SIGNED_TXID 1000 $SIGNED_HEX\n"
                phone.guards.text = guard
                val owner = OwnerCheck(answer)
                val passed = answer == BiometricResult.Success
                suspend fun Screen.tapped(tag: String, reason: String, lines: Set<String>, where: String) {
                    until(tag)
                    settle()
                    owner.asked.clear()
                    tap(tag)
                    if (passed) untilAny(lines, where) else settle()
                    assertEquals(listOf(reason), owner.asked, "$where, $answer: asked once")
                    if (!passed) assertEquals(emptyList(), tags().filter { it in lines }, "$where, $answer: nothing was tried")
                }
                suspend fun Screen.openPage(route: MovieRoute) {
                    settle()
                    tap("open_catalog")
                    tap("catalog_${route.path}")
                }
                Screen(phone, Stop(MovieRoute.S1HomeSingleSig, Place.FIRST, singleSig = oneKey.id), owner, height = 6_000).run {
                    openPage(MovieRoute.S5ReviewSign)
                    tapped("unconfirmed_repost", repostReason, repostLines, "the phone key's wallet, repost")
                    tapped("unconfirmed_cancel", cancelReason, setOf("replacement_not_signed", "replacement_card", "replacement_stopped"), "the phone key's wallet, cancel")
                    close()
                }
                Screen(phone, Stop(MovieRoute.HardwareHome, Place.FIRST, hardware = PUBLIC_JADE_WALLET.id), owner, height = 6_000).run {
                    openPage(MovieRoute.HardwareSign)
                    tapped("unconfirmed_repost", repostReason, repostLines, "the Jade's wallet, repost")
                    close()
                }
                if (!passed) assertEquals(guard, phone.guards.text, "$answer: the kept payments are as they were")
            }
        } finally {
            unsetenv("MEBIT_TEST_MODE")
            useNoNode()
        }
    }

    /** The phone key's page of a several-key wallet asks by itself, behind the app's own owner check. No answer but a match adds a signature. */
    @Test
    fun aPhoneKeysSignatureOnASeveralKeyWalletAsksOnceEachTimeAndIsMadeOnlyOnAMatch(): Unit = runBlocking {
        val wallet = PayingVault()
        wallet.send.draft.destination = PAYEE
        wallet.send.draft.setAmountInSats(10_000L)
        assertTrue(wallet.review(), "the payment is prepared: ${wallet.line}")
        val owner = OwnerCheck(noMatch.first())
        val lock = AppLockState()
        Screen { SignOnPhoneScreen(wallet.send, wallet.words(0), emptyList(), { lock.confirm(owner, SIGN_REASON) }, sample = null, {}, {}, {}) }.run {
            noMatch.forEachIndexed { i, answer ->
                owner.answer = answer
                if (i > 0) tap("cta_m3_retry")
                until("cta_m3_retry")
                assertEquals(List(i + 1) { SIGN_REASON }, owner.asked, "$answer: one sheet for each try")
                assertEquals(emptySet(), wallet.send.signedFingerprints, "$answer adds no signature")
            }
            owner.answer = BiometricResult.Success
            tap("cta_m3_retry")
            until("cta_m3_continue")
            assertEquals(noMatch.size + 1, owner.asked.size)
            assertEquals(1, wallet.send.signedFingerprints.size, "a match signs once")
            close()
        }
    }

    /** Review as it is, behind the app's own owner check. The button names it, one sheet shows for each tap, and only a match posts. */
    @Test
    fun reviewAsksOncePerTapPostsNothingWithoutAMatchAndOnceWithOne(): Unit = runBlocking {
        val phone = phoneWithAKeyAndNoWallet()
        val oneKey = walletOf("sig_1", phone.wallets.at(Place.FIRST).session)
        phone.book.edit { it.copy(singleSigs = listOf(oneKey), lastSingleSigNumber = 1, appLock = false) }
        val posted = mutableListOf<String>()
        val chain = SingleSigWallets(
            phone.book, phoneKeys = { phone.wallets.listed }, notKept = phone.wallets::notKept, payments = phone.wallets.payments, unopened = { phone.wallets.unopened },
            core = DescribedCore(
                snapshot = { _, n -> HotWalletSnapshot(RAW_KEY_ADDRESS, 80_000uL, 80_000uL, n, HotScan.COMPLETE) },
                history = { _, _ -> emptyList() },
                postHex = { _, _, txid -> posted += txid; HotSendResult(txid) },
                findTx = ASKS_NO_NODE,
            ),
            quoteSend = { _, _, _, _, _, sats, rate -> QuotedSend(rate * 141uL, assertNotNull(sats), 0uL, 141uL) },
            prepareAtRate = { _, _, _, _, _, sats, rate -> PreparedSend(SIGNED_TXID, SIGNED_HEX, rate * 141uL, sats) },
        ).chain(oneKey).apply { refresh() }
        val draft = SendDraft().apply {
            destination = PAYEE
            setAmountInSats(10_000L)
        }
        val owner = OwnerCheck()
        val lock = AppLockState()
        val confirm: suspend () -> Boolean = { lock.confirm(owner, SIGN_REASON) }
        var opened = 0
        Screen { S5ReviewSignScreen(chain, draft, QuoteCache({ null }, { 0L }), confirm, confirm, { confirm() }, { opened++ }, null, {}) }.run {
            settle()
            assertEquals(listOf("เซ็นด้วย Face ID"), spoken("cta_s5_sign"))
            assertFalse("เซ็นและส่ง" in texts())
            for (answer in noMatch) {
                owner.asked.clear()
                owner.answer = answer
                tap("cta_s5_sign")
                settle()
                assertEquals(listOf(SIGN_REASON), owner.asked, "$answer")
                assertEquals(emptyList(), posted, "$answer posts nothing")
                assertEquals(null, chain.unconfirmedSend, "$answer leaves no payment that may be out")
                assertTrue(takesATap("cta_s5_sign"), "$answer: the user can try again")
            }
            owner.asked.clear()
            owner.answer = BiometricResult.Success
            doubleTap("cta_s5_sign")
            settle()
            assertEquals(listOf(SIGN_REASON), owner.asked, "one sheet for two quick taps")
            assertEquals(listOf(SIGNED_TXID), posted, "a match posts once")
            assertEquals(1, opened, "and opens the slip")
            close()
        }
    }

    /**
     * What a tap on [visit]'s page sets off, in its order: each sheet of the app's own owner check, which [owner] answers, each question to the
     * nodes and each post. The owner is asked to sign, to post the same bytes again and to sign a replacement, each with its own word here.
     */
    private class SetOff(private val visit: SendVisit, val owner: OwnerCheck = OwnerCheck()) {
        private val all = atomic(emptyList<String>())
        private val lock = AppLockState()
        private val wallet = visit.wallet

        init {
            visit.confirm = { asks("owner to sign") }
            visit.confirmRepost = { asks("owner") }
            visit.confirmReplacement = { asks("owner to replace") }
            says()
        }

        private suspend fun asks(what: String): Boolean {
            all.update { it + what }
            return lock.confirm(owner, what)
        }

        /** From now on a node knows [seen] of a payment, and answers a post with [post]. */
        fun says(seen: (String) -> TxSeen = { TxSeen.NOT_KNOWN }, post: (String) -> HotSendResult = POST_OUT) {
            wallet.knows = { txid ->
                all.update { it + "node $txid" }
                seen(txid)
            }
            wallet.answer = { txid ->
                all.update { it + "post $txid" }
                post(txid)
            }
        }

        /** The next sheets stay up until the test answers them here, as the phone's own does. */
        fun sheet() = CompletableDeferred<BiometricResult>().also { owner.hold = it }

        /** What was set off since the last call. */
        fun taken(): List<String> = all.getAndSet(emptyList())
    }

    /** All that a tap which asked the owner in vain must leave: the guard, on the phone too, the form, the payment with its signatures, and the page with its line. */
    private fun Screen.leaves(wallet: PayingVault): List<Any?> =
        listOf(wallet.guard, wallet.file.text, wallet.typed(), wallet.send.payment, wallet.send.signedFingerprints, wallet.send.signedAt, texts(), buttons())

    /** Draws frames until [wallet] posted once more than [before], and then what the page makes of the answer. */
    private suspend fun Screen.untilPosted(wallet: PayingWallet, before: List<String>) {
        val began = TimeSource.Monotonic.markNow()
        while (wallet.posted.size == before.size) {
            assertTrue(began.elapsedNow() < 10.seconds, "$wallet: nothing was posted, ${texts()}")
            frame()
        }
        settle()
    }

    /** A several-key wallet's Review whose first post, of [SECOND_TX], got no answer. The wallet remembers [FIRST_TX], which its user cleared, so the nodes have a question too. */
    private suspend fun reviewWithNoAnswer(check: suspend Screen.(SendVisit, PayingVault, SetOff) -> Unit) {
        val wallet = PayingVault().paysUnknown(payee = PAYEE) as PayingVault
        afterAClear(wallet) { visit ->
            val setOff = SetOff(visit)
            setOff.says(post = POST_UNKNOWN)
            tap(goesToThePost(wallet, visit))
            until("m8_error")
            settle()
            assertEquals(listOf("node ${FIRST_TX.txid}", "post ${SECOND_TX.txid}"), setOff.taken(), "the first post asks no owner")
            assertEquals(SECOND_TX.txid, assertIs<UnconfirmedSend>(wallet.guard).txid)
            check(visit, wallet, setOff)
        }
    }

    @Test
    fun aSeveralKeyReviewAsksTheOwnerThenTheNodesThenPostsTheSameBytesAndNothingWithoutAMatch(): Unit = runBlocking {
        val again = listOf("owner", "node ${FIRST_TX.txid}", "post ${SECOND_TX.txid}")
        for ((name, answer) in postAnswers) reviewWithNoAnswer { visit, wallet, setOff ->
            repeat(2) { round ->
                val before = leaves(wallet)
                for (end in noMatch) {
                    setOff.owner.answer = end
                    tap("cta_m8_send")
                    settle()
                    assertEquals(listOf("owner"), setOff.taken(), "$name, round $round, $end")
                    assertEquals(before, leaves(wallet), "$name, round $round, $end")
                }
                setOff.owner.answer = BiometricResult.Success
                setOff.says(post = answer)
                if (answer === POST_OUT && round == 0) setOff.says(post = POST_UNKNOWN)
                val posted = wallet.posted
                tap("cta_m8_send")
                untilPosted(wallet, posted)
                assertEquals(again, setOff.taken(), "$name, round $round, a match")
            }
            if (answer === POST_OUT) {
                assertEquals(SendPage.Slip to 1, visit.at to visit.opened)
                assertEquals(null, wallet.guard)
            } else {
                assertEquals(SendPage.Review to 0, visit.at to visit.opened, name)
                assertTrue(takesATap("cta_m8_send"), "$name: the user can try again")
                assertEquals(SECOND_TX.txid, assertIs<UnconfirmedSend>(wallet.guard, name).txid)
            }
        }
    }

    // Each key approved the payment when it signed. A tap that posted nothing leaves the next one the first.
    @Test
    fun aFirstPostAsksTheOwnerOnlyForThePhoneKeysOwnSignature(): Unit = runBlocking {
        for (wallet in everyPayer()) {
            val visit = SendVisit(wallet, SendPage.Send)
            wallet.fills(PAYEE)
            Screen { SendPages(visit) }.run {
                settle()
                val setOff = SetOff(visit)
                val posted = wallet.posted
                tap(goesToThePost(wallet, visit, FIRST_TX))
                untilPosted(wallet, posted)
                val signs = if (wallet is PayingPhoneWallet) listOf("owner to sign") else emptyList()
                assertEquals(signs + "post ${FIRST_TX.txid}", setOff.taken(), "$wallet")
                assertEquals(SendPage.Slip, visit.at, "$wallet")
                close()
            }
        }
        for (wallet in everyPayer().onEach { it.paysUnknown(payee = PAYEE) }) afterAClear(wallet) { visit ->
            val post = goesToThePost(wallet, visit)
            val setOff = SetOff(visit)
            val signs = if (wallet is PayingPhoneWallet) listOf("owner to sign") else emptyList()
            setOff.says(seen = { error("no connection") })
            repeat(2) {
                tap(post)
                settle()
                assertEquals(signs + "node ${FIRST_TX.txid}", setOff.taken(), "$wallet, tap $it with no answer")
            }
            setOff.says()
            val posted = wallet.posted
            tap(post)
            untilPosted(wallet, posted)
            assertEquals(signs + "node ${FIRST_TX.txid}" + "post ${SECOND_TX.txid}", setOff.taken(), "$wallet")
            assertEquals(SendPage.Slip, visit.at, "$wallet")
        }
    }

    // The high fee is asked about after the signature, so its confirm asks no owner.
    @Test
    fun theConfirmOfAHighFeeAsksNoOwnerAfterTheOneWhoSigned(): Unit = runBlocking {
        val wallet = PayingPhoneWallet()
        wallet.fills(PAYEE)
        wallet.form.takeTiers(LiveFeeTiers(4, 8, 2_500, live = true))
        wallet.form.chooseTier(FeeTier.Fast)
        val visit = SendVisit(wallet, SendPage.Review)
        val setOff = SetOff(visit)
        Screen { SendPages(visit) }.run {
            untilQuoted()
            tap("cta_s5_sign")
            until("high_fee")
            settle()
            assertEquals(listOf("owner to sign"), setOff.taken())
            doubleTap("high_fee_confirm")
            untilPosted(wallet, emptyList())
            assertEquals(listOf("post ${FIRST_TX.txid}"), setOff.taken())
            assertEquals(SendPage.Slip, visit.at)
            close()
        }
    }

    /** Each page that can post a payment's bytes again, after a post of [FIRST_TX] that got no answer, with the button that does it. */
    private suspend fun postsAgain(within: @Composable (page: @Composable () -> Unit) -> Unit = { it() }, check: suspend Screen.(SendVisit, String, SetOff) -> Unit) {
        for (page in pagesWithARepost + { SendVisit(PayingVault(), SendPage.Review) }) {
            val visit = page()
            val wallet = visit.wallet
            wallet.fills(PAYEE)
            // A Jade's Sign is the page that posts, so there the first post is a tap too.
            if (visit.at == SendPage.Sign) assertTrue(wallet.signs(), "$wallet") else wallet.paysUnknown(payee = PAYEE)
            Screen { within { SendPages(visit) } }.run {
                if (visit.at == SendPage.Sign) {
                    wallet.answer = POST_UNKNOWN
                    tap("cta_hw_send")
                }
                val again = if (wallet is PayingVault && visit.at == SendPage.Review) "cta_m8_send" else "unconfirmed_repost"
                until(again)
                settle()
                check(visit, again, SetOff(visit))
                close()
            }
        }
    }

    /** The bytes went out again once: a page of a several-key wallet's Review opens the slip, and any other says so. */
    private fun Screen.wentOutAgain(visit: SendVisit, where: String) {
        if (visit.wallet is PayingVault && visit.at != SendPage.Send) assertEquals(SendPage.Slip to 1, visit.at to visit.opened, where)
        else assertTrue("unconfirmed_repost_out" in tags(), "$where: ${texts()}")
        assertEquals(null, visit.wallet.guard, where)
    }

    @Test
    fun everyPostAgainAsksTheOwnerOnceAlsoOnTwoQuickTapsAndPostsOnceAndOnlyOnAMatch(): Unit = runBlocking {
        for (taps in 1..2) postsAgain { visit, again, setOff ->
            val where = "${visit.wallet}, ${visit.at}, $taps taps"
            suspend fun taps() = if (taps == 2) doubleTap(again) else tap(again)
            for (end in if (taps == 2) noMatch.take(1) else noMatch) {
                val sheet = setOff.sheet()
                taps()
                settle()
                assertEquals(listOf("owner"), setOff.taken(), "$where, $end")
                sheet.complete(end)
                settle()
                assertEquals(emptyList(), setOff.taken(), "$where, $end")
                assertTrue(takesATap(again), "$where, $end: the user can try again")
                assertEquals(FIRST_TX.txid, assertIs<UnconfirmedSend>(visit.wallet.guard, "$where, $end").txid)
            }
            val sheet = setOff.sheet()
            taps()
            settle()
            assertEquals(listOf("owner"), setOff.taken(), "$where, the sheet is up")
            assertFalse(takesATap(again), "$where, the sheet is up: ${buttons()}")
            val posted = visit.wallet.posted
            sheet.complete(BiometricResult.Success)
            untilPosted(visit.wallet, posted)
            assertEquals(listOf("post ${FIRST_TX.txid}"), setOff.taken(), "$where, a match")
            wentOutAgain(visit, where)
        }
    }

    // The page may close under the sheet, for a payment that a read found or for the user's own Back, and the match can come after that.
    @Test
    fun aPageThatClosesWhileItsOwnerIsAskedPostsNothingAndAsksAgainWhenItIsBack(): Unit = runBlocking {
        postsAgain { visit, again, setOff ->
            val where = "${visit.wallet}, ${visit.at}"
            val sheet = setOff.sheet()
            tap(again)
            settle()
            visit.covered = true
            settle()
            sheet.complete(BiometricResult.Success)
            settle()
            assertEquals(listOf("owner"), setOff.taken(), "$where: the match came to nobody")
            setOff.owner.hold = null
            visit.covered = false
            until(again)
            settle()
            val posted = visit.wallet.posted
            tap(again)
            untilPosted(visit.wallet, posted)
            assertEquals(listOf("owner", "post ${FIRST_TX.txid}"), setOff.taken(), where)
            wentOutAgain(visit, where)
        }
    }

    // The lock lies over the page, which stays open under it. The phone may take its own sheet away as the app leaves the screen, or the owner may still answer it.
    @Test
    fun appLockThatCoversThePageWhileItsOwnerIsAskedAsksNothingMoreAndPostsAtMostOnce(): Unit = runBlocking {
        for (passes in listOf(false, true)) {
            val clock = TestTimeSource()
            val lock = AppLockState(clock)
            postsAgain(within = { page ->
                Box(Modifier.fillMaxSize()) {
                    CompositionLocalProvider(LocalCovered provides lock.locked) { page() }
                    if (lock.locked) Box(Modifier.fillMaxSize().coversScreen().testTag("app_lock"))
                }
            }) { visit, again, setOff ->
                val where = "${visit.wallet}, ${visit.at}, the owner passes: $passes"
                val sheet = setOff.sheet()
                tap(again)
                settle()
                lock.onBackground()
                clock += 61.seconds
                lock.onForeground(enabled = true)
                settle()
                assertTrue("app_lock" in tags(), where)
                val posted = visit.wallet.posted
                sheet.complete(if (passes) BiometricResult.Success else BiometricResult.Cancelled)
                if (passes) untilPosted(visit.wallet, posted) else settle()
                val posts = if (passes) listOf("post ${FIRST_TX.txid}") else emptyList()
                assertEquals(listOf("owner") + posts, setOff.taken(), "$where, under the lock")
                lock.unlock()
                settle()
                assertEquals(emptyList(), setOff.taken(), "$where, after the lock")
                if (!passes) {
                    setOff.owner.hold = null
                    tap(again)
                    untilPosted(visit.wallet, posted)
                    assertEquals(listOf("owner", "post ${FIRST_TX.txid}"), setOff.taken(), "$where, the next tap")
                }
                wentOutAgain(visit, where)
            }
        }
    }

    @Test
    fun aSeveralKeyReviewWhosePaymentAReadFindsWhileItsOwnerIsAskedPostsNothingAndOpensItsSlipOnce(): Unit = runBlocking {
        for (lingers in listOf(false, true)) for (passes in listOf(true, false)) reviewWithNoAnswer { visit, wallet, setOff ->
            val where = "the page stays: $lingers, the owner passes: $passes"
            visit.lingers = lingers
            val sheet = setOff.sheet()
            val posted = wallet.posted
            tap("cta_m8_send")
            aReadEnds(wallet, listing(SECOND_TX)) {
                if ("cta_m8_send" in tags()) assertFalse(takesATap("cta_m8_send"), "$where: ${buttons()}")
            }
            assertEquals(1, visit.opened, "$where, the sheet is up")
            sheet.complete(if (passes) BiometricResult.Success else BiometricResult.Cancelled)
            settle()
            assertEquals(listOf("owner"), setOff.taken(), where)
            assertEquals(posted, wallet.posted, where)
            assertEquals(1, visit.opened, where)
            assertEquals(null, wallet.guard, where)
            if (lingers) {
                assertFalse("m8_error" in tags(), "$where: ${texts()}")
                assertFalse(takesATap("cta_m8_send"), where)
            } else {
                assertEquals(SendPage.Slip, visit.at, where)
                assertEquals(PAYEE, text("slip_to").filterNot { it.isWhitespace() }, where)
            }
        }
    }

    @Test
    fun aSeveralKeySendWhosePaymentAReadFindsWhileItsOwnerIsAskedPostsNothingAndSaysOnlyThatItIsOut(): Unit = runBlocking {
        for (passes in listOf(true, false)) {
            val wallet = PayingVault().paysUnknown(payee = PAYEE) as PayingVault
            val visit = SendVisit(wallet, SendPage.Send)
            val setOff = SetOff(visit)
            val sheet = setOff.sheet()
            Screen { SendPages(visit) }.run {
                tap("unconfirmed_repost")
                aReadEnds(wallet)
                sheet.complete(if (passes) BiometricResult.Success else BiometricResult.Cancelled)
                settle()
                assertEquals(listOf("owner"), setOff.taken(), "the owner passes: $passes")
                saysOnlyThatItIsOut("the owner passes: $passes")
                assertEquals(listOf("", ""), form(), "the owner passes: $passes")
                close()
            }
        }
    }

    @Test
    fun aSeveralKeyReviewWaitsWithBackAndCancelWhileItsOwnerIsAskedAndWhileItPosts(): Unit = runBlocking {
        for (leave in listOf("cta_m8_cancel", "back")) for (passes in listOf(false, true)) reviewWithNoAnswer { visit, wallet, setOff ->
            val where = "$leave, the owner passes: $passes"
            val sheet = setOff.sheet()
            tap("cta_m8_send")
            settle()
            tap(leave)
            settle()
            assertEquals(SendPage.Review, visit.at, "$where, the sheet is up")
            assertTrue("กำลังส่ง…" in texts(), "$where: ${texts()}")
            if (passes) {
                val slow = SlowPost(wallet, POST_UNKNOWN)
                sheet.complete(BiometricResult.Success)
                slow.hasIt()
                settle()
                tap(leave)
                settle()
                assertEquals(SendPage.Review, visit.at, "$where, the post runs")
                slow.answers()
            } else sheet.complete(BiometricResult.Cancelled)
            settle()
            until("m8_error")
            assertEquals(SendPage.Review, visit.at, "$where: the taps before the answer are gone")
            tap(leave)
            settle()
            assertEquals(SendPage.Collect, visit.at, where)
            assertTrue("เซ็นแล้ว 2 / 2" in texts(), "$where: ${texts()}")
        }
    }

    @Test
    fun theClearOfASeveralKeySendIsHiddenFromTheTapOnTheRetryUntilItsAnswer(): Unit = runBlocking {
        for (opened in listOf(false, true)) for (passes in listOf(false, true)) {
            val where = "its confirm is open: $opened, the owner passes: $passes"
            val wallet = PayingVault().paysUnknown(payee = PAYEE) as PayingVault
            wallet.clock += UNCONFIRMED_CLEAR_OFFER_SECONDS
            val visit = SendVisit(wallet, SendPage.Send)
            val setOff = SetOff(visit)
            val sheet = setOff.sheet()
            Screen { SendPages(visit) }.run {
                until("unconfirmed_clear")
                if (opened) tap("unconfirmed_clear")
                val clears = { tags().filter { it.startsWith("unconfirmed_clear") } }
                assertTrue(clears().isNotEmpty(), where)
                tap("unconfirmed_repost")
                settle()
                assertEquals(emptyList(), clears(), "$where, the sheet is up")
                assertEquals(emptyList(), waysOn(), "$where, the sheet is up")
                if (passes) {
                    val slow = SlowPost(wallet, POST_UNKNOWN)
                    sheet.complete(BiometricResult.Success)
                    slow.hasIt()
                    settle()
                    assertEquals(emptyList(), clears(), "$where, the retry runs")
                    slow.answers()
                    until("unconfirmed_repost_unknown")
                } else sheet.complete(BiometricResult.Cancelled)
                settle()
                assertEquals(listOf("unconfirmed_repost", "unconfirmed_clear"), waysOn(), "$where, after it")
                assertEquals(List(if (passes) 2 else 1) { FIRST_TX.txid }, wallet.posted, where)
                close()
            }
        }
    }

    @Test
    fun aFeeBumpAndACancelAskTheOwnerOnceAtTheirSignatureAndTheirRetryOnceMore(): Unit = runBlocking {
        for ((link, tx) in listOf("unconfirmed_bump" to BUMP_TX, "unconfirmed_cancel" to CANCEL_TX)) for (page in listOf(SendPage.Send, SendPage.Review)) {
            val where = "$link on $page"
            val wallet = PayingPhoneWallet().paysUnknown(payee = PAYEE) as PayingPhoneWallet
            val visit = SendVisit(wallet, page)
            Screen { SendPages(visit) }.run {
                refusesTheBytes(wallet)
                val setOff = SetOff(visit)
                for (end in noMatch + BiometricResult.Success) {
                    val sheet = setOff.sheet()
                    doubleTap(link)
                    settle()
                    assertEquals(listOf("owner to replace"), setOff.taken(), "$where, $end")
                    assertEquals(null, wallet.chain.heldReplacement, "$where, $end: nothing is signed before the answer")
                    sheet.complete(end)
                    if (end == BiometricResult.Success) until("replacement_confirm") else settle()
                    assertEquals(end == BiometricResult.Success, "replacement_card" in tags(), "$where, $end")
                }
                setOff.owner.hold = null
                setOff.says(post = POST_UNKNOWN)
                doubleTap("replacement_confirm")
                until("replacement_unknown")
                settle()
                assertEquals(listOf("post ${tx.txid}"), setOff.taken(), "$where: the owner approved it at the signature")
                assertFalse("replacement_confirm" in tags(), "$where: nothing there posts it a second time")
                val posted = wallet.posted
                tap("unconfirmed_repost")
                untilPosted(wallet, posted)
                assertEquals(listOf("owner", "post ${tx.txid}"), setOff.taken(), "$where: its bytes again")
                close()
            }
        }
    }

    @Test
    fun aKeyNotBackedUpOffersItsBackupInPlaceOfDeleteAndDeleteOnceVerified(): Unit = runBlocking {
        val phone = Phone()
        val session = phone.wallets.at(Place.FIRST).session
        session.generateThisDevice()
        session.endFirstSetup()
        phone.book.sync()
        val id = assertNotNull(session.ownKey()).id
        val owner = OwnerCheck(BiometricResult.Success)
        val screen = Screen(phone, Stop(MovieRoute.Keyring, Place.FIRST), owner)
        screen.tap("cta_more_$id")
        screen.settle()
        val menu = screen.tags()
        assertTrue("menu_blocked_$id" in menu && "menu_fix_$id" in menu, "the delete is blocked with its fix: $menu")
        assertFalse("menu_delete_$id" in menu, "no delete before the backup")
        assertFalse("menu_backup_$id" in menu, "the backup is offered once, by the fix")
        assertTrue("ต้องสำรอง 24 คำก่อนลบ" in screen.spoken("menu_blocked_$id"), "the blocked delete's line: ${screen.spoken("menu_blocked_$id")}")
        assertEquals(listOf("สำรองตอนนี้"), screen.spoken("menu_fix_$id"), "the fix row")
        screen.tap("menu_fix_$id")
        screen.until("screen_onboarding/backup-words")
        assertEquals(listOf(WORDS_REASON), owner.asked, "the owner was asked once before the words showed")
        assertEquals(session.words.first(), screen.text("word_0"), "the backup shows this key's words")
        screen.tap("cta_to_verify")
        screen.verify(session.words)
        screen.until("screen_keys/keyring")
        assertTrue(session.backupConfirmed)
        screen.tap("cta_more_$id")
        screen.settle()
        assertTrue("menu_delete_$id" in screen.tags(), "verified, the delete is offered: ${screen.tags()}")
        assertFalse("menu_fix_$id" in screen.tags())
        screen.close()
    }

    /** A phone key made after first setup and not backed up, its Keyring open with the key's ⋯ menu showing [row]. */
    private suspend fun keyringMenu(phone: Phone, owner: OwnerCheck, row: (String) -> String): Pair<Screen, String> {
        val session = phone.wallets.at(Place.FIRST).session
        if (session.fingerprint.isBlank()) session.generateThisDevice()
        session.endFirstSetup()
        phone.book.sync()
        assertFalse(session.backupConfirmed)
        val id = assertNotNull(session.ownKey()).id
        val screen = Screen(phone, Stop(MovieRoute.Keyring, Place.FIRST), owner)
        screen.tap("cta_more_$id")
        screen.until(row(id))
        return screen to id
    }

    /** After a refused owner check: still on the Keyring and no words anywhere. */
    private suspend fun Screen.staysOnTheKeyringWithNoWords(case: String) {
        settle()
        assertTrue("screen_keys/keyring" in tags(), "$case: ${tags()}")
        assertFalse("screen_onboarding/backup-words" in tags(), "$case shows no words")
        assertFalse(tags().any { it.startsWith("word_") }, "$case shows no words: ${tags()}")
    }

    @Test
    fun theFixRowOpensTheKeysWordsOnlyAfterTheOwnerMatches(): Unit = runBlocking {
        for (refused in listOf(BiometricResult.Cancelled, BiometricResult.Failed)) {
            val owner = OwnerCheck(refused)
            val (screen, id) = keyringMenu(Phone(), owner) { "menu_fix_$it" }
            screen.tap("menu_fix_$id")
            screen.staysOnTheKeyringWithNoWords("the fix row, $refused")
            assertEquals(listOf(WORDS_REASON), owner.asked, "the owner was asked, $refused")
            screen.close()
        }
        val phone = Phone()
        val owner = OwnerCheck(BiometricResult.Success)
        val (screen, id) = keyringMenu(phone, owner) { "menu_fix_$it" }
        screen.tap("menu_fix_$id")
        screen.until("screen_onboarding/backup-words")
        assertEquals(phone.wallets.at(Place.FIRST).session.words.first(), screen.text("word_0"), "the key's own words")
        assertEquals(listOf(WORDS_REASON), owner.asked)
        screen.close()
    }

    // A key the phone could not save is blocked for that, not for its backup, so its menu offers the backup as a row of its own.
    @Test
    fun theBackupRowOfAKeyBlockedForAnotherReasonOpensTheWordsOnlyAfterTheOwnerMatches(): Unit = runBlocking {
        fun unsavedPhone(): Phone = Phone().also { phone ->
            phone.shelf.places.getValue(Place.FIRST).write = WriteResult.Unavailable(Why.Other)
            val session = phone.wallets.at(Place.FIRST).session
            session.generateThisDevice()
            assertTrue(session.saved != SaveState.Saved, "the key is not saved: ${session.saved}")
        }
        for (refused in listOf(BiometricResult.Cancelled, BiometricResult.Failed)) {
            val owner = OwnerCheck(refused)
            val (screen, id) = keyringMenu(unsavedPhone(), owner) { "menu_backup_$it" }
            assertFalse("menu_fix_$id" in screen.tags(), "blocked for not being saved, with no fix: ${screen.tags()}")
            screen.tap("menu_backup_$id")
            screen.staysOnTheKeyringWithNoWords("the backup row, $refused")
            assertEquals(listOf(WORDS_REASON), owner.asked, "the owner was asked, $refused")
            screen.close()
        }
        val phone = unsavedPhone()
        val owner = OwnerCheck(BiometricResult.Success)
        val (screen, id) = keyringMenu(phone, owner) { "menu_backup_$it" }
        screen.tap("menu_backup_$id")
        screen.until("screen_onboarding/backup-words")
        assertEquals(phone.wallets.at(Place.FIRST).session.words.first(), screen.text("word_0"), "the key's own words")
        assertEquals(listOf(WORDS_REASON), owner.asked)
        screen.close()
    }

    /** A one-key wallet whose phone key is not backed up, opened at Receive's backup gate. */
    private suspend fun receiveGate(owner: OwnerCheck): Pair<Phone, Screen> {
        val phone = Phone()
        val session = phone.wallets.at(Place.FIRST).session
        session.generateThisDevice()
        session.endFirstSetup()
        phone.book.sync()
        val words = session.words
        val wallet = SingleSigRecord(
            "sig_1", "กระเป๋าใช้จ่าย", AddressType.NATIVE_SEGWIT, session.fingerprint,
            hotAccountXpub(words, "", KeyNetwork.TEST, AddressType.NATIVE_SEGWIT).xpub,
            hotReceiveAddress(words, "", KeyNetwork.TEST, AddressType.NATIVE_SEGWIT, 0u),
            network = KeyNetwork.TEST,
        )
        phone.book.edit { it.copy(singleSigs = listOf(wallet), lastSingleSigNumber = 1) }
        val screen = Screen(phone, Stop(MovieRoute.S2ReceiveBackupGate, Place.FIRST, singleSig = wallet.id), owner)
        screen.until("cta_s2_backup")
        return phone to screen
    }

    @Test
    fun receivesBackupGateOpensTheWordsOnlyAfterTheOwnerMatches(): Unit = runBlocking {
        for (refused in listOf(BiometricResult.Cancelled, BiometricResult.Failed)) {
            val owner = OwnerCheck(refused)
            val (_, screen) = receiveGate(owner)
            screen.tap("cta_s2_backup")
            screen.settle()
            assertTrue("cta_s2_backup" in screen.tags(), "$refused stays on the gate: ${screen.tags()}")
            assertFalse("screen_onboarding/backup-words" in screen.tags(), "$refused shows no words")
            assertEquals(listOf(WORDS_REASON), owner.asked, "the owner was asked, $refused")
            screen.close()
        }
        val owner = OwnerCheck(BiometricResult.Success)
        val (phone, screen) = receiveGate(owner)
        screen.tap("cta_s2_backup")
        screen.until("screen_onboarding/backup-words")
        assertEquals(phone.wallets.at(Place.FIRST).session.words.first(), screen.text("word_0"), "the key's own words")
        assertEquals(listOf(WORDS_REASON), owner.asked)
        screen.close()
    }

    @Test
    fun twoQuickTapsOnTheBackupShowOneOwnerSheet(): Unit = runBlocking {
        val owner = OwnerCheck().apply { hold = CompletableDeferred() }
        val (phone, screen) = receiveGate(owner)
        screen.doubleTap("cta_s2_backup")
        screen.settle()
        // The sheet is still up, and a tap on the button behind it asks nothing more either.
        screen.tap("cta_s2_backup")
        screen.settle()
        assertEquals(listOf(WORDS_REASON), owner.asked, "one sheet for the taps")
        assertNotNull(owner.hold).complete(BiometricResult.Success)
        screen.until("screen_onboarding/backup-words")
        assertEquals(phone.wallets.at(Place.FIRST).session.words.first(), screen.text("word_0"))
        screen.close()
    }

    @Test
    fun keyCreatedShowsTheWordsInFirstSetupWithoutAsking(): Unit = runBlocking {
        val owner = OwnerCheck(BiometricResult.Cancelled)
        val phone = Phone()
        Screen(phone, Stop(MovieRoute.Welcome, Place.FIRST), owner).run {
            tap("cta_create")
            tap("cta_phone")
            until("screen_onboarding/key-created")
            tap("cta_backup")
            until("screen_onboarding/backup-words")
            assertEquals(phone.wallets.at(Place.FIRST).session.words.first(), text("word_0"))
            close()
        }
        assertEquals(emptyList(), owner.asked, "the words of a key just made show unasked")
    }

    /** Backup Words of a key just made, on a screen [height] tall. */
    private suspend fun backupWords(phone: Phone, height: Int): Screen =
        Screen(phone, Stop(MovieRoute.Welcome, Place.FIRST), height = height).apply {
            tap("cta_create")
            tap("cta_phone")
            tap("cta_backup")
            until("screen_onboarding/backup-words")
        }

    private suspend fun Screen.usePassphrase(text: String) {
        if ("seed_passphrase_edit" in tags()) tap("seed_passphrase_edit") else tap("seed_passphrase")
        type("seed_passphrase_field", text)
        tap("cta_passphrase_use")
        settle()
    }

    /** GitHub issue #128, on a screen where the page's end is below the fold. */
    @Test
    fun backupWordsSaysOverItsButtonsThatAPassphraseWasNotSavedUntilATryThatWorks(): Unit = runBlocking {
        val phone = Phone()
        val screen = backupWords(phone, height = 640)
        val session = phone.wallets.at(Place.FIRST).session
        val store = phone.shelf.places.getValue(Place.FIRST)
        val plain = session.fingerprint
        assertFalse("error" in screen.tags(), "nothing went wrong yet")

        store.write = WriteResult.Unavailable(Why.Other)
        screen.usePassphrase("pw")
        for (tag in listOf("error", "cta_to_verify", "cta_skip_backup")) assertTrue(screen.inView(tag), "$tag is in view")
        assertTrue(screen.top("error") < screen.top("cta_to_verify"), "the line is over the buttons")
        assertEquals("ยังไม่ได้เปลี่ยน passphrase · บันทึกลงเครื่องไม่สำเร็จ ลองตั้งอีกครั้ง", screen.text("error"))
        assertFalse("seed_passphrase_edit" in screen.tags(), "the row says that no passphrase is set")
        assertEquals(plain, session.fingerprint)

        store.write = null
        screen.usePassphrase("pw")
        screen.until("seed_passphrase_edit")
        assertFalse("error" in screen.tags(), "the try that worked clears the line")
        val changed = session.fingerprint
        assertTrue(changed != plain, "the passphrase makes another key")

        store.write = WriteResult.Unavailable(Why.Other)
        screen.tap("seed_passphrase") // the check of the row clears the passphrase
        screen.settle()
        assertTrue(screen.inView("error"), "a clear that was not saved says so too")
        assertTrue("seed_passphrase_edit" in screen.tags(), "and the passphrase is still set")
        assertEquals(changed, session.fingerprint)
        screen.close()
        val (_, later) = phone.relaunch()
        assertEquals(listOf(changed), later.wallets.listed.map { it.session.fingerprint }, "the key a restart opens")
    }

    /** Another instance of the app changed the key on the phone, so no try of this run can work, and the line must not ask for one. */
    @Test
    fun backupWordsSaysToReopenTheAppWhenAnotherInstanceChangedTheKey(): Unit = runBlocking {
        val phone = Phone()
        val screen = backupWords(phone, height = 640)
        val session = phone.wallets.at(Place.FIRST).session
        val plain = session.fingerprint
        phone.relaunch().second.wallets.at(Place.FIRST).session.markBackupConfirmed()
        repeat(2) {
            screen.usePassphrase("pw")
            for (tag in listOf("error", "cta_to_verify", "cta_skip_backup")) assertTrue(screen.inView(tag), "$tag is in view, try ${it + 1}")
            assertEquals("ยังไม่ได้เปลี่ยน passphrase · กุญแจในเครื่องถูกแก้จากที่อื่นแล้ว ปิดแอปแล้วเปิดใหม่", screen.text("error"), "try ${it + 1}")
            assertFalse("seed_passphrase_edit" in screen.tags(), "the row says that no passphrase is set, try ${it + 1}")
            assertEquals(plain, session.fingerprint)
        }
        screen.close()
    }

    /** From the Keyring, [id]'s words, by whichever row its ⋯ menu offers. */
    private suspend fun Screen.wordsFromKeyring(id: String) {
        until("screen_keys/keyring")
        settle()
        tap("cta_more_$id")
        settle()
        tap(tags().first { it == "menu_fix_$id" || it == "menu_backup_$id" })
        until("screen_onboarding/backup-words")
        settle()
    }

    /** GitHub issue #128: the setup is over and the passphrase can no longer be changed, so a line about it would only worry the user. */
    @Test
    fun backupWordsOpenedAfterSetupSaysNothingOfAPassphraseThatWasNotSavedInIt(): Unit = runBlocking {
        val phone = Phone()
        var screen = backupWords(phone, height = 1_400)
        for (place in listOf(Place.FIRST, Place.all[1])) {
            val session = phone.wallets.at(place).session
            val store = phone.shelf.places.getValue(place)
            store.write = WriteResult.Unavailable(Why.Other)
            screen.usePassphrase("pw")
            assertTrue("error" in screen.tags(), "$place: the change was refused, or this proves nothing")
            store.write = null
            screen.tap("cta_skip_backup")
            if (place == Place.FIRST) screen.tap("cta_skip_lock") // a first key ends its setup on App Lock, a later one here
            screen.wordsFromKeyring(assertNotNull(session.ownKey()).id)
            assertEquals(session.words.first(), screen.text("word_0"), "$place: this key's words")
            assertFalse("error" in screen.tags(), "$place: ${screen.tags()}")
            screen.close()
            if (place != Place.FIRST) break

            screen = Screen(phone, Stop(MovieRoute.Keyring, Place.FIRST))
            screen.tap("cta_keyring_add")
            screen.tap("cta_add_this_device")
            screen.tap("cta_backup")
            screen.until("screen_onboarding/backup-words")
        }
    }

    /** What keeps a passphrase change off the phone, for the test below. */
    private enum class Refusal { Once, Still, AnotherInstance }

    /** GitHub issue #128: a setup that an older build left on Address Type. The line of Backup Words is about the passphrase, not about this step. */
    @Test
    fun aCreatedKeyLeavesAddressTypeAfterAPassphraseChangeThatWasNotSaved(): Unit = runBlocking {
        for (refusal in Refusal.entries) {
            val phone = Phone()
            phone.wallets.at(Place.FIRST).session.run {
                generateThisDevice()
                changeNewKeyPassphrase("one")
                markBackupConfirmed()
                chooseAddressType(AddressType.TAPROOT)
            }
            val (route, next) = phone.relaunch()
            assertEquals(MovieRoute.AddressType, route, "$refusal: the setup goes on where it stopped")
            val session = next.wallets.at(Place.FIRST).session
            val key = session.fingerprint
            val store = phone.shelf.places.getValue(Place.FIRST)
            val screen = Screen(next, Stop(route, Place.FIRST))
            screen.tap("cta_address_type")
            screen.tap("cta_fingerprint_reject")
            screen.until("screen_onboarding/backup-words")
            if (refusal == Refusal.AnotherInstance) {
                phone.relaunch().second.wallets.at(Place.FIRST).session.chooseAddressType(AddressType.NESTED_SEGWIT)
            } else {
                store.write = WriteResult.Unavailable(Why.Other)
            }
            screen.usePassphrase("two")
            assertTrue("error" in screen.tags(), "$refusal: the change was refused, or this proves nothing")
            if (refusal == Refusal.Once) store.write = null

            screen.tap("back")
            screen.tap("cta_address_type")
            screen.tap("cta_fingerprint_ok")
            screen.settle()
            assertTrue("screen_keys/keyring" in screen.tags(), "$refusal: ต่อไป goes on: ${screen.tags()}")
            assertEquals(key to "one", session.run { fingerprint to passphrase }, "$refusal: the key whose fingerprint was confirmed")
            screen.close()
            if (refusal != Refusal.Once) continue
            val (after, later) = phone.relaunch()
            assertTrue(after != MovieRoute.AddressType, "the type is confirmed on the phone too")
            later.wallets.at(Place.FIRST).session.run {
                assertEquals(Triple(key, "one", AddressType.TAPROOT), Triple(fingerprint, passphrase, addressType), "the key a restart opens")
            }
        }
    }

    /** No screen leads an import to Address Type now, but the step still takes one, so it is drawn on its own here. */
    @Test
    fun anImportThatLosesARaceOnAddressTypeGoesBackToImportSeed(): Unit = runBlocking {
        for (testnetWords in listOf(false, true)) for (lost in listOf(true, false)) {
            val case = "testnetWords=$testnetWords, lost=$lost"
            val store = FakeSecureStore(network = if (testnetWords) KeyNetwork.MAIN else KeyNetwork.TEST)
            val session = OnboardingSession(SavedWallet(store), onTestnet = { testnetWords })
            session.restoreFromWords(PUBLIC_WORDS_24, if (testnetWords) "" else "pw")
            assertEquals(SaveState.Staged, session.saved, case)
            if (lost) store.write = WriteResult.AlreadyExists
            val went = mutableListOf<String>()
            val screen = Screen {
                AddressTypeScreen(session, { went += "on" }, { went += "edit passphrase" }, { went += "back to Import Seed" }, onBack = null, onOpenCatalog = {})
            }
            screen.tap("cta_address_type")
            screen.tap("cta_fingerprint_ok")
            assertEquals(listOf(if (lost) "back to Import Seed" else "on"), went, case)
            assertEquals(lost, session.lastError != null, "$case: Import Seed says why")
            assertEquals(if (lost) SaveState.NotSaved else SaveState.Saved, session.saved, case)
            screen.close()
        }
    }

    /** Import Seed goes on only without an error, so the end of a setup must never clear one it still has to show. */
    @Test
    fun importSeedStaysAndSaysWhyWhenTheKeyIsRefusedOrLosesARace(): Unit = runBlocking {
        val phone = phoneWithAKeyAndNoWallet()
        val screen = Screen(phone, Stop(MovieRoute.Keyring, Place.FIRST))
        suspend fun type(words: List<String>) {
            screen.tap("cta_keyring_add")
            screen.tap("cta_add_import")
            screen.tap("seed_slot_0")
            screen.type("seed_input", words.joinToString(" ") + " ")
            screen.settle()
        }
        suspend fun refusedWith(line: String) {
            screen.settle()
            assertTrue("screen_onboarding/import-seed" in screen.tags(), "still on Import Seed: ${screen.tags()}")
            assertEquals(line, screen.text("error"))
            assertEquals(1, phone.wallets.listed.size, "no key was added")
        }
        type(PUBLIC_WORDS_24)
        val taken = phone.shelf.places.getValue(Place.all[1])
        taken.write = WriteResult.AlreadyExists // another instance saved a key in the same place a moment ago
        screen.tap("cta_import_seed")
        refusedWith("เครื่องนี้มีกระเป๋าบันทึกไว้แล้ว · ถ้าจะใช้กระเป๋าอื่น ให้เริ่มใหม่จากหน้าปลดล็อก")
        screen.usePassphrase("pw")
        screen.tap("cta_import_seed")
        screen.tap("cta_fingerprint_ok")
        refusedWith("เครื่องนี้มีกระเป๋าบันทึกไว้แล้ว · ถ้าจะใช้กระเป๋าอื่น ให้เริ่มใหม่จากหน้าปลดล็อก")

        taken.write = null
        screen.tap("cta_import_seed")
        screen.tap("cta_fingerprint_ok")
        screen.until("screen_keys/keyring")
        assertEquals(2, phone.wallets.listed.size, "the same import works once the place is free")
        screen.close()
    }

    @Test
    fun receiveWarnsOnlyForAOneKeyWalletWhosePhoneKeyIsGone(): Unit = runBlocking {
        val phone = Phone()
        val session = phone.wallets.at(Place.FIRST).session
        session.restoreFromWords(PUBLIC_WORDS_24)
        session.endFirstSetup()
        phone.book.sync()
        val kept = SingleSigRecord(
            "sig_1", "กระเป๋าใช้จ่าย", AddressType.NATIVE_SEGWIT, session.fingerprint,
            hotAccountXpub(PUBLIC_WORDS_24, "", KeyNetwork.TEST, AddressType.NATIVE_SEGWIT).xpub,
            hotReceiveAddress(PUBLIC_WORDS_24, "", KeyNetwork.TEST, AddressType.NATIVE_SEGWIT, 0u),
            network = KeyNetwork.TEST,
        )
        val taproot = PUBLIC_ACCOUNTS.getValue(AddressType.TAPROOT)
        val gone = SingleSigRecord("sig_2", "กระเป๋าเก่า", AddressType.TAPROOT, PUBLIC_FINGERPRINT, taproot.xpub, taproot.receive0, network = KeyNetwork.TEST)
        phone.book.edit { it.copy(singleSigs = listOf(kept, gone), lastSingleSigNumber = 2, hardware = listOf(PUBLIC_JADE_WALLET), lastHardwareNumber = 1) }

        suspend fun receive(stop: Stop): List<String> = Screen(phone, stop).run {
            settle()
            tags().also { close() }
        }
        val missing = receive(Stop(MovieRoute.S3Receive, Place.FIRST, singleSig = gone.id))
        assertTrue("receive_no_key" in missing && "cta_receive_import_key" in missing, "a wallet whose key is gone: $missing")
        assertTrue("receive_no_key" in receive(Stop(MovieRoute.S2ReceiveBackupGate, Place.FIRST, singleSig = gone.id)), "through the backup gate's route too")
        val present = receive(Stop(MovieRoute.S3Receive, Place.FIRST, singleSig = kept.id))
        assertTrue("screen_send/s3" in present, "the wallet's Receive shows: $present")
        assertFalse("receive_no_key" in present, "a wallet whose key is on the phone, backed up")
        val jade = receive(Stop(MovieRoute.HardwareReceive, Place.FIRST, hardware = PUBLIC_JADE_WALLET.id))
        assertTrue("screen_hw/receive" in jade, "the Jade wallet's Receive shows: $jade")
        assertFalse("receive_no_key" in jade, "a Jade wallet's key is on the Jade")
    }

    @Test
    fun receiveDoesNotWarnForAWalletWhosePhoneKeyIsNotBackedUp(): Unit = runBlocking {
        val phone = Phone()
        val session = phone.wallets.at(Place.FIRST).session
        session.generateThisDevice()
        session.endFirstSetup()
        phone.book.sync()
        assertFalse(session.backupConfirmed)
        val words = session.words
        val wallet = SingleSigRecord(
            "sig_1", "กระเป๋าใช้จ่าย", AddressType.NATIVE_SEGWIT, session.fingerprint,
            hotAccountXpub(words, "", KeyNetwork.TEST, AddressType.NATIVE_SEGWIT).xpub,
            hotReceiveAddress(words, "", KeyNetwork.TEST, AddressType.NATIVE_SEGWIT, 0u),
            network = KeyNetwork.TEST,
        )
        phone.book.edit { it.copy(singleSigs = listOf(wallet), lastSingleSigNumber = 1) }
        Screen(phone, Stop(MovieRoute.S3Receive, Place.FIRST, singleSig = wallet.id)).run {
            settle()
            assertTrue("screen_send/s3" in tags(), "${tags()}")
            assertFalse("receive_no_key" in tags())
            close()
        }
    }

    private fun walletOf(id: String, session: OnboardingSession): SingleSigRecord = SingleSigRecord(
        id, "กระเป๋า $id", AddressType.NATIVE_SEGWIT, session.fingerprint,
        hotAccountXpub(session.words, session.passphrase, KeyNetwork.TEST, AddressType.NATIVE_SEGWIT).xpub,
        hotReceiveAddress(session.words, session.passphrase, KeyNetwork.TEST, AddressType.NATIVE_SEGWIT, 0u),
        network = KeyNetwork.TEST,
    )

    /**
     * A phone after a launch that opened its key at place 1 and got [answer] for the one at place 2, which the user made there without a
     * backup, or imported from the public 24 words. Each key has its one-key wallet, "sig_1" and "sig_2".
     */
    private suspend fun phoneWithAKeyThatDidNotOpen(answer: ReadResult, imported: Boolean = false): Phone {
        val phone = phoneWithAKeyAndNoWallet()
        val second = assertNotNull(phone.wallets.beginAdd()).session
        if (imported) second.restoreFromWords(PUBLIC_WORDS_24) else second.generateThisDevice()
        second.endFirstSetup()
        assertEquals(SaveState.Saved, second.saved)
        val wallets = listOf(walletOf("sig_1", phone.wallets.at(Place.FIRST).session), walletOf("sig_2", second))
        phone.book.edit { it.copy(singleSigs = wallets, lastSingleSigNumber = 2) }
        phone.shelf.places.getValue(Place.all[1]).read = answer
        return phone.relaunch().second.also { it.book.sync() }
    }

    /** One Receive page of a phone key's wallet and one of a Jade's, each over a [SlowCore], as `phone` and `jade`. */
    private fun receivePages(kept: () -> String): List<Triple<String, SlowCore, HomeSource>> {
        val ofThePhone = SlowCore(kept)
        val phone = PhoneSingleSigChain(phoneWallet(), keyLink = { PhoneKeyLink.Missing }, payments = PendingPayments(null), core = ofThePhone.core)
        val ofTheJade = SlowCore(kept)
        val jade = DescribedWallet(PUBLIC_JADE_WALLET, PendingPayments(null), HardwareLink(null, KeyNetwork.TEST) { error("no device") }, ofTheJade.core) { NOW }
        return listOf(Triple("a phone key's wallet", ofThePhone, phone), Triple("a Jade's wallet", ofTheJade, jade))
    }

    @Composable
    private fun Receive(wallet: HomeSource) = S3ReceiveScreen(wallet, "กระเป๋า", {}, null, {})

    private fun Screen.showsTheAddress(address: String, where: String) {
        assertEquals(address, text("ss_receive_address").replace(" ", ""), where)
        assertTrue("ss_receive_qr" in tags() && takesATap("cta_s3_copy") && takesATap("cta_s3_share"), "$where: ${tags()}")
    }

    private suspend fun Screen.untilTheAddressIs(address: String, where: String) {
        val began = TimeSource.Monotonic.markNow()
        while (text("ss_receive_address").replace(" ", "") != address && began.elapsedNow() < 10.seconds) frame()
        showsTheAddress(address, where)
    }

    /** GitHub issue #152. Before the core says which address this phone handed out last, there is none to scan, copy or share. */
    @Test
    fun receiveOffersNothingUntilTheAddressIsKnownThenTheKeptOneWhileTheReadHangs(): Unit = runBlocking {
        val asked = List(2) { CompletableDeferred<Unit>() }
        val free = List(2) { CompletableDeferred<Unit>() }
        for ((i, page) in receivePages { "" }.withIndex()) {
            val (name, slow, wallet) = page
            slow.kept = {
                asked[i].complete(Unit)
                runBlocking { free[i].awaitSoon() }
                RAW_KEY_ADDRESS
            }
            val screen = Screen(height = SMALL_PAGE) { Receive(wallet) }
            screen.until("screen_send/s3")
            asked[i].awaitSoon()
            screen.settle()
            assertEquals("", screen.text("ss_receive_address"), name)
            for (tag in listOf("ss_receive_qr", "cta_s3_share", "offline_address_note")) assertFalse(tag in screen.tags(), "$name with no address shows $tag: ${screen.tags()}")
            assertTrue("cta_s3_copy" in screen.tags(), "$name: ${screen.tags()}")
            assertFalse(screen.takesATap("cta_s3_copy"), "$name: no address to copy")

            free[i].complete(Unit)
            screen.until("ss_receive_qr")
            slow.reads[0].began.awaitSoon()
            screen.showsTheAddress(RAW_KEY_ADDRESS, "$name, while the read hangs")
            slow.reads[0].answer.complete { HotWalletSnapshot(ADDRESS, 1uL, 1uL, KeyNetwork.TEST, HotScan.COMPLETE) }
            screen.untilTheAddressIs(ADDRESS, "$name, once the read ended")
            screen.settle()
            assertFalse(slow.reads[1].began.isCompleted, "$name: one visit reads once")
            screen.close()
        }
    }

    @Test
    fun receiveLeftDuringTheReadAndOpenedAgainIsRight(): Unit = runBlocking {
        for ((name, slow, wallet) in receivePages { RAW_KEY_ADDRESS }) {
            var open by mutableStateOf(true)
            val screen = Screen { if (open) Receive(wallet) }
            screen.until("ss_receive_qr")
            slow.reads[0].began.awaitSoon()
            open = false
            screen.settle()
            assertFalse("screen_send/s3" in screen.tags(), name)
            open = true
            screen.until("ss_receive_qr")
            screen.showsTheAddress(RAW_KEY_ADDRESS, "$name, back while the read hangs")
            slow.reads[0].answer.complete { HotWalletSnapshot(ADDRESS, 1uL, 1uL, KeyNetwork.TEST, HotScan.COMPLETE) }
            screen.untilTheAddressIs(ADDRESS, "$name, once the read that the first visit began ended")
            slow.reads[1].began.awaitSoon()
            open = false
            screen.settle()
            slow.reads[1].answer.complete { HotWalletSnapshot(ADDRESS, 1uL, 1uL, KeyNetwork.TEST, HotScan.COMPLETE) }
            open = true
            screen.until("ss_receive_qr")
            screen.settle()
            screen.showsTheAddress(ADDRESS, "$name, a third visit")
            assertFalse(slow.reads[2].began.isCompleted, "$name: a wallet that was read is not read again")
            screen.close()
        }
    }

    /** The list stops at a scan cut short and waits for one that hangs, so it never reads the wallets after it: Receive must do that itself. */
    @Test
    fun receiveReadsAWalletTheListDidNotReachForAnEarlierOne(): Unit = runBlocking {
        val other = PUBLIC_ACCOUNTS.getValue(AddressType.TAPROOT)
        for (hangs in listOf(true, false)) for (kind in listOf("phone", "hardware")) {
            val where = "$kind, the earlier wallet ${if (hangs) "hangs" else "came back Continuing"}"
            val phone = Phone()
            val slow = SlowCore { RAW_KEY_ADDRESS }
            val first = phoneWallet(PUBLIC_FINGERPRINT)
            val second = SingleSigRecord("sig_2", "ที่สอง", AddressType.TAPROOT, PUBLIC_FINGERPRINT, other.xpub, other.receive0, network = KeyNetwork.TEST)
            val jade = PUBLIC_JADE_WALLET.copy(id = "hw_2", addressType = AddressType.TAPROOT, xpub = other.xpub, address = other.receive0)
            val list: suspend () -> Unit
            val earlier: HomeSource
            val later: HomeSource
            if (kind == "phone") {
                phone.book.edit { it.copy(singleSigs = listOf(first, second), lastSingleSigNumber = 2) }
                val wallets = SingleSigWallets(phone.book, phoneKeys = { emptyList() }, notKept = { null }, unopened = { emptyMap() }, core = slow.core)
                list = wallets::refreshBalances
                earlier = wallets.chain(first)
                later = wallets.chain(second)
            } else {
                phone.book.edit { it.copy(hardware = listOf(PUBLIC_JADE_WALLET, jade), lastHardwareNumber = 2) }
                val wallets = HardwareWallets(phone.book, core = slow.core, keyGuards = PendingPayments(null))
                list = wallets::refreshBalances
                earlier = wallets.chain(PUBLIC_JADE_WALLET)
                later = wallets.chain(jade)
            }
            val reading = launch(Dispatchers.Default) { list() }
            slow.reads[0].began.awaitSoon()
            if (!hangs) {
                slow.reads[0].answer.complete { HotWalletSnapshot(ADDRESS, 1uL, 0uL, KeyNetwork.TEST, HotScan.CONTINUING) }
                reading.join()
                assertEquals(HotScan.CONTINUING, earlier.scan, where)
            }
            assertEquals(WalletMode.Demo to "", later.mode to later.receiveAddress, "$where: the list did not reach the second")

            val screen = Screen { Receive(later) }
            screen.until("ss_receive_qr")
            slow.reads[1].began.awaitSoon()
            assertTrue("tr(" in slow.asked.last(), "$where: the read is of the second wallet, not ${slow.asked}")
            screen.showsTheAddress(RAW_KEY_ADDRESS, where)
            slow.reads[1].answer.complete { HotWalletSnapshot(ADDRESS, 1uL, 1uL, KeyNetwork.TEST, HotScan.COMPLETE) }
            screen.untilTheAddressIs(ADDRESS, "$where, once its own read ended")
            screen.close()
            if (hangs) {
                reading.cancel()
                slow.reads[0].answer.complete { HotWalletSnapshot(ADDRESS, 1uL, 0uL, KeyNetwork.TEST, HotScan.COMPLETE) }
                reading.join()
            }
        }
    }

    /**
     * The phone round that reopened #152, over the whole app and the real core: scan files of an earlier run in which each wallet handed out
     * index 4, a node that takes connections and never answers, and Receive opened from the รับ / ส่ง list with no other page before it.
     */
    @OptIn(ExperimentalForeignApi::class)
    @Test
    fun afterARestartWithANodeThatHangsTheListOpensReceiveOnTheAddressHandedOutLast(): Unit = runBlocking {
        val folder = NSTemporaryDirectory() + "scans-" + NSUUID().UUIDString
        assertTrue(NSFileManager.defaultManager.createDirectoryAtPath(folder, true, null, null))
        for (wallet in KEPT_WALLETS) wallet.keepScanIn(folder)
        val phone = phoneWithAKeyAndNoWallet()
        val (one, two, jade) = KEPT_WALLETS
        phone.book.edit { book ->
            book.copy(
                singleSigs = listOf(one, two).mapIndexed { i, w -> SingleSigRecord("sig_${i + 1}", "กระเป๋า ${i + 1}", AddressType.NATIVE_SEGWIT, w.fingerprint, w.xpub, w.receive0, network = KeyNetwork.TEST) },
                lastSingleSigNumber = 2,
                hardware = listOf(PUBLIC_JADE_WALLET.copy(fingerprint = jade.fingerprint, xpub = jade.xpub, address = jade.receive0)),
                lastHardwareNumber = 1,
            )
        }
        SilentNode().use { node ->
            hotUseStateDir(folder)
            chainUseNode(NodeChoice.Own(node.base), KeyNetwork.TEST)
            try {
                // The first is the wallet that the list itself is reading. A new page each time, because a hanging read keeps its wallet.
                for ((row, page, wallet) in listOf(Triple("choose_sig_sig_1", "screen_send/s3", one), Triple("choose_sig_sig_2", "screen_send/s3", two), Triple("choose_hw_hw_1", "screen_hw/receive", jade))) {
                    Screen(phone, Stop(MovieRoute.ChooseWalletReceive, Place.FIRST)).run {
                        tap(row)
                        until(page)
                        until("ss_receive_qr")
                        showsTheAddress(wallet.receive4, "$row, while the node hangs")
                        assertFalse("offline_address_note" in tags(), "$row: no read has ended")
                        close()
                    }
                }
            } finally {
                useNoNode()
            }
        }
    }

    /** What a wallet whose key did not open must not say, because the key is still on the phone: the badge, lines and banners of a deleted key. */
    private fun Screen.neverCallsTheKeyGone(where: String) {
        for (gone in listOf("ไม่มีกุญแจ", "ไม่พบกุญแจ", "ไม่มีในคลังกุญแจ")) assertFalse(texts().any { gone in it }, "$where says $gone: ${texts()}")
        for (tag in listOf("missing_key_policy", "receive_no_key")) assertFalse(tag in tags(), "$where shows $tag")
    }

    /** What Receive shows over its QR for a key that did not open, and whether it offers the import. */
    private fun Screen.warnsOfAnUnopenedKey(advice: String, import: Boolean, where: String) {
        assertTrue("receive_unopened_key" in tags(), "$where: ${tags()}")
        assertTrue("เปิดกุญแจไม่ได้" in texts() && advice in texts(), "$where: ${texts()}")
        assertEquals(import, "cta_receive_import_key" in tags(), "$where: the import link")
        neverCallsTheKeyGone(where)
    }

    /** GitHub issue #122. The key was never backed up, so before the launch that did not open it Receive stopped at the backup gate. */
    @Test
    fun aWalletWhoseKeyDidNotOpenSaysSoOnItsCardHomeReceiveAndSend(): Unit = runBlocking {
        for ((answer, import) in listOf(ReadResult.KeyGone to true, ReadResult.Unavailable(Why.TryLater) to false)) {
            val receiveAdvice = if (import) "ถ้าไม่มี 24 คำ อย่ารับเงิน" else "ปิดแล้วเปิดแอปใหม่ก่อนรับเงิน"
            val phone = phoneWithAKeyThatDidNotOpen(answer)
            val screen = Screen(phone, Stop(MovieRoute.VaultList, Place.FIRST))
            screen.until("card_spending_sig_2")
            screen.settle()
            assertTrue("กุญแจเดียว · เปิดกุญแจไม่ได้" in screen.spoken("card_spending_sig_2"), "$answer: ${screen.spoken("card_spending_sig_2")}")
            assertTrue("กุญแจเดียว · มือถือของฉัน" in screen.spoken("card_spending_sig_1"), "$answer: the key that opened ${screen.spoken("card_spending_sig_1")}")
            assertTrue("wallets_unopened" in screen.tags(), "$answer: the notice names the key")
            screen.neverCallsTheKeyGone("$answer, the Wallet list")

            screen.tap("card_spending_sig_2")
            screen.until("unopened_key_policy")
            assertEquals("เปิดกุญแจไม่ได้ · ยังส่งเงินไม่ได้", screen.text("key_status_line"))
            screen.tap("key_details_toggle")
            screen.until("key_fingerprint")
            screen.neverCallsTheKeyGone("$answer, Home")

            screen.tap("cta_s1_receive")
            screen.until("screen_send/s3")
            screen.settle()
            screen.warnsOfAnUnopenedKey(receiveAdvice, import, "$answer, Receive")
            screen.close()

            Screen(phone, Stop(MovieRoute.S4Send, Place.FIRST, singleSig = "sig_2")).run {
                until("missing_key_banner")
                settle()
                assertTrue("เปิดกุญแจไม่ได้" in texts(), "$answer: ${texts()}")
                assertEquals(if (import) "นำเข้า 24 คำเดิมเพื่อส่งเงิน" else "ปิดแล้วเปิดแอปใหม่ก่อนส่งเงิน", text("missing_key_banner"))
                assertFalse(takesATap("cta_s4_review"), "$answer: ตรวจสอบ is off")
                neverCallsTheKeyGone("$answer, Send")
                close()
            }
        }
    }

    @Test
    fun everyWayIntoReceiveWarnsOfAKeyThatDidNotOpenOverTheQrOnASmallScreenToo(): Unit = runBlocking {
        for ((answer, import) in listOf(ReadResult.KeyGone to true, ReadResult.Unavailable(Why.TryLater) to false)) {
            val advice = if (import) "ถ้าไม่มี 24 คำ อย่ารับเงิน" else "ปิดแล้วเปิดแอปใหม่ก่อนรับเงิน"
            val phone = phoneWithAKeyThatDidNotOpen(answer)
            Screen(phone, Stop(MovieRoute.ChooseWalletReceive, Place.FIRST)).run {
                until("choose_sig_sig_2")
                assertTrue("กุญแจเดียว · เปิดกุญแจไม่ได้" in spoken("choose_sig_sig_2"), "$answer: ${spoken("choose_sig_sig_2")}")
                neverCallsTheKeyGone("$answer, the รับ / ส่ง list")
                tap("choose_sig_sig_2")
                until("screen_send/s3")
                settle()
                warnsOfAnUnopenedKey(advice, import, "$answer, from the รับ / ส่ง list")
                close()
            }
            for (route in listOf(MovieRoute.S3Receive, MovieRoute.S2ReceiveBackupGate)) Screen(phone, Stop(route, Place.FIRST, singleSig = "sig_2"), height = 640).run {
                until("ss_receive_qr")
                settle()
                warnsOfAnUnopenedKey(advice, import, "$answer, $route")
                assertTrue(inView("receive_unopened_key"), "$answer, $route: in view without a scroll")
                assertTrue(top("receive_unopened_key") < top("ss_receive_qr"), "$answer, $route: over the QR")
                close()
            }
            Screen(phone, Stop(MovieRoute.S3Receive, Place.FIRST, singleSig = "sig_1")).run {
                until("ss_receive_qr")
                settle()
                assertFalse("receive_unopened_key" in tags() || "receive_no_key" in tags(), "$answer: the key that opened")
                close()
            }
        }
    }

    @Test
    fun theImportLinkOfAKeyThatNeverOpensBringsItsWalletBack(): Unit = runBlocking {
        val phone = phoneWithAKeyThatDidNotOpen(ReadResult.KeyGone, imported = true)
        Screen(phone, Stop(MovieRoute.S3Receive, Place.FIRST, singleSig = "sig_2")).run {
            tap("cta_receive_import_key")
            tap("seed_slot_0")
            type("seed_input", PUBLIC_WORDS_24.joinToString(" ") + " ")
            settle()
            tap("cta_import_seed")
            until("screen_keys/keyring")
            tap("tab_wallets")
            tap("card_spending_sig_2")
            until("key_status_line")
            assertFalse("unopened_key_policy" in tags(), "Home names the key again: ${text("key_status_line")}")
            tap("cta_s1_receive")
            until("screen_send/s3")
            settle()
            assertFalse("receive_unopened_key" in tags(), "Receive warns no more")
            close()
        }
        assertEquals(setOf(Place.all[1]), phone.wallets.unopened.keys, "the record that never opens waits for the user to delete it")
    }

    @Test
    fun theDeleteSheetNeverSaysThatAKeyThatDidNotOpenIsOnTheKeyring(): Unit = runBlocking {
        for (answer in listOf(ReadResult.KeyGone, ReadResult.Unavailable(Why.TryLater))) {
            val phone = phoneWithAKeyThatDidNotOpen(answer)
            for ((id, keyLine) in listOf("sig_1" to "และกุญแจยังอยู่ในคลังกุญแจ", "sig_2" to "และ 24 คำเดิมนำกระเป๋ากลับมาได้")) Screen(phone, Stop(MovieRoute.VaultList, Place.FIRST)).run {
                tap("cta_more_$id")
                tap("menu_delete_$id")
                until("cta_remove_confirm")
                settle()
                assertTrue("กระเป๋าจะถูกลบออกจากเครื่องนี้ · เหรียญยังอยู่บนเครือข่าย $keyLine" in texts(), "$answer, $id: ${texts()}")
                close()
            }
        }
    }

    @Test
    fun sendIsOffForAKeyThatDidNotOpenEvenWithAPaymentThatTheWalletCouldMake(): Unit = runBlocking {
        val phone = phoneWithAKeyThatDidNotOpen(ReadResult.KeyGone)
        val singleSigs = SingleSigWallets(
            phone.book, phoneKeys = { phone.wallets.listed }, notKept = phone.wallets::notKept, unopened = { phone.wallets.unopened },
            core = DescribedCore(
                lastReceive = { _, _ -> RAW_KEY_ADDRESS },
                snapshot = { _, n -> HotWalletSnapshot(RAW_KEY_ADDRESS, 80_000uL, 80_000uL, n, HotScan.COMPLETE) },
                history = { _, _ -> emptyList() },
                feeTiers = { error("no network") },
                findTx = ASKS_NO_NODE,
            ),
        )
        for ((id, opened) in listOf("sig_1" to true, "sig_2" to false)) {
            val chain = singleSigs.chain(assertNotNull(singleSigs.find(id))).apply { refresh() }
            val draft = SendDraft().apply {
                destination = PUBLIC_ACCOUNTS.getValue(AddressType.TAPROOT).receive0
                setAmountInSats(10_000L)
            }
            Screen { S4SendScreen(chain, draft, QuoteCache({ null }, { 0L }), { false }, { false }, {}, {}, null, {}) }.run {
                until("cta_s4_review")
                settle()
                assertEquals(opened, takesATap("cta_s4_review"), id)
                assertEquals(!opened, "missing_key_banner" in tags(), id)
                close()
            }
        }
    }

    /** Draws frames until Review has its fee, or the reason it has none, for at most ten seconds. */
    private suspend fun Screen.untilQuoted() {
        val began = TimeSource.Monotonic.markNow()
        do {
            assertTrue(began.elapsedNow() < 10.seconds, "no fee, only ${texts()}")
            settle()
        } while ("กำลังคำนวณ…" in texts())
    }

    /** What Review shows beside [label], in its rows. */
    private fun Screen.row(label: String): String = texts().let { it[it.indexOf(label) + 1] }

    /**
     * Review of a payment of 1,000 sats, or of everything when [all], from each kind of wallet in turn to its own address or, when not
     * [self], to someone else, as [check] reads it. The several-key wallet's comes after its two signatures. A fresh [rig] each.
     */
    private suspend fun eachReview(self: Boolean, all: Boolean = false, balanceKnown: Boolean = true, rig: () -> SelfPaymentRig = { SelfPaymentRig() }, check: suspend Screen.(String) -> Unit) {
        val prices = QuoteCache({ null }, { 0L })
        fun SendDraft.fill(own: String) {
            destination = if (self) own else SelfPaymentRig.SOMEONE
            if (all) setSendAll(20_000) else setAmountInSats(1_000)
        }
        suspend fun Screen.read(kind: String) {
            untilQuoted()
            check(kind)
            close()
        }
        rig().run {
            if (balanceKnown) phone.refresh()
            val draft = SendDraft().apply { fill(ownOneKey) }
            Screen { S5ReviewSignScreen(phone, draft, prices, { false }, { false }, { false }, {}, {}, {}) }.read("phone")
        }
        rig().run {
            if (balanceKnown) jade.refresh()
            val draft = SendDraft().apply { fill(ownOneKey) }
            Screen { HardwareReviewScreen(jade, draft, prices, {}, {}, {}) }.read("Jade")
        }
        rig().run {
            several.draft.fill(ownSeveral)
            assertTrue(several.prepare() && several.sign(signer(0)) { true } && several.sign(signer(1)) { true })
            Screen { VaultReviewScreen(several, 20_000L.takeIf { balanceKnown }, prices, { false }, {}, {}, {}, {}) }.read("several keys")
        }
    }

    private fun Screen.shows(kind: String, amount: String, leaving: String, kept: String) {
        assertTrue(amount in texts(), "$kind: the amount, in ${texts()}")
        assertEquals("141 sat", row("ค่าธรรมเนียม"), kind)
        assertEquals(leaving, row("หักจากกระเป๋ารวม"), kind)
        assertEquals(kept, row("คงเหลือ"), kind)
    }

    @Test
    fun reviewOfAPaymentToTheWalletItselfTakesOnlyTheFeeOffTheBalance(): Unit = runBlocking {
        eachReview(self = true) { shows(it, "0.00001", leaving = "0.00000141 BTC", kept = "0.00019859 BTC") }
        eachReview(self = true, all = true) { shows(it, "0.00019859", leaving = "0.00000141 BTC", kept = "0.00019859 BTC") }
    }

    @Test
    fun reviewOfAPaymentToSomeoneElseTakesTheAmountAndTheFeeOffTheBalance(): Unit = runBlocking {
        eachReview(self = false) { shows(it, "0.00001", leaving = "0.00001141 BTC", kept = "0.00018859 BTC") }
        eachReview(self = false, all = true) { shows(it, "0.00019859", leaving = "0.0002 BTC", kept = "0.0000 BTC") }
    }

    @Test
    fun reviewWhoseCoreCannotSayWhoseTheAddressIsCountsTheAmountAndStillPays(): Unit = runBlocking {
        val known = mutableMapOf<String, List<String>>()
        eachReview(self = true) { known[it] = texts() }
        eachReview(self = true, rig = { SelfPaymentRig(owns = { _, _, _ -> error("the core failed") }) }) {
            shows(it, "0.00001", leaving = "0.00001141 BTC", kept = "0.00018859 BTC")
            assertTrue(takesATap(tags().first { tag -> tag in listOf("cta_s5_sign", "cta_hw_review_sign", "cta_m8_send") }), it)
            val changed = texts().zip(known.getValue(it)).filter { (now, before) -> now != before }.map { (now, _) -> now }
            assertEquals(listOf("0.00001141 BTC", "0.00018859 BTC"), changed, "$it: the two rows, and no address, amount or fee")
        }
    }

    @Test
    fun reviewShowsADashForWhatIsKeptWhileTheBalanceIsUnknown(): Unit = runBlocking {
        eachReview(self = true, balanceKnown = false) { assertEquals("—", row("คงเหลือ"), it) }
    }

    // The coins a payment takes stay the amount and the fee, to whoever it goes.
    @Test
    fun reviewWarnsOfTooFewSpendableSatsForAPaymentToTheWalletItselfToo(): Unit = runBlocking {
        for ((balance, short) in listOf(1_141L to false, 1_140L to true)) SelfPaymentRig(balance).run {
            phone.refresh()
            val draft = SendDraft().apply {
                destination = ownOneKey
                setAmountInSats(1_000)
            }
            Screen { S5ReviewSignScreen(phone, draft, QuoteCache({ null }, { 0L }), { false }, { false }, { false }, {}, {}, {}) }.run {
                untilQuoted()
                assertEquals("0.00000141 BTC", row("หักจากกระเป๋ารวม"))
                assertEquals(short, "ยอดไม่พอ" in texts(), "$balance sats")
                close()
            }
        }
    }

    /**
     * A wallet of a one-key phone, a Jade or several keys, funded and with a payment typed, at its Send. [content] opens the screen
     * ตรวจสอบ leads to once [review] is tapped, and [reviewed] says that screen holds the payment. [panel] is what Send says of a payment
     * that may be out, and [replace] the links it offers beside the retry.
     */
    private class SendCase(
        val name: String,
        val guards: FakePlainFile,
        val guardKey: String,
        val review: String,
        val panel: String,
        val replace: List<String> = emptyList(),
        val reviewed: Screen.() -> Boolean,
        val content: @Composable () -> Unit,
    )

    @Composable
    private fun SendThenReview(send: @Composable (onReview: () -> Unit) -> Unit, review: @Composable () -> Unit) {
        var reviewing by remember { mutableStateOf(false) }
        if (reviewing) review() else send { reviewing = true }
    }

    /** Review quotes the draft a repost emptied, so it called the payment that had just gone out a failed one ([SEND_FALLBACK], with ลองอีกครั้ง). */
    @Test
    fun reviewSaysOnlyThatThePaymentIsOutOnceItsRepostWentOut(): Unit = runBlocking {
        val phone = phoneWithAKeyAndNoWallet()
        val oneKey = walletOf("sig_1", phone.wallets.at(Place.FIRST).session)
        phone.book.edit { it.copy(singleSigs = listOf(oneKey), lastSingleSigNumber = 1) }
        var online = false
        val chain = SingleSigWallets(
            phone.book, phoneKeys = { phone.wallets.listed }, notKept = phone.wallets::notKept, payments = phone.wallets.payments, unopened = { phone.wallets.unopened },
            core = DescribedCore(
                snapshot = { _, n -> HotWalletSnapshot(RAW_KEY_ADDRESS, 80_000uL, 80_000uL, n, HotScan.COMPLETE) },
                history = { _, _ -> emptyList() },
                postHex = { _, _, txid -> if (online) HotSendResult(txid) else throw MobileSignerException.BroadcastUnknown(txid) },
                findTx = ASKS_NO_NODE,
            ),
            quoteSend = { words, passphrase, n, type, to, sats, rate ->
                // The core itself refuses an empty address, before any request. Only a payment it would ask the explorer for is faked.
                if (to.isEmpty()) hotQuoteSend(words, passphrase, n, type, to, sats, rate) else QuotedSend(rate * 141uL, assertNotNull(sats), 0uL, 141uL)
            },
            prepareAtRate = { _, _, _, _, _, sats, rate -> PreparedSend(SIGNED_TXID, SIGNED_HEX, rate * 141uL, sats) },
        ).chain(oneKey).apply { refresh() }
        val draft = SendDraft().apply {
            destination = PUBLIC_ACCOUNTS.getValue(AddressType.TAPROOT).receive0
            setAmountInSats(10_000L)
        }
        var opened = 0
        Screen { S5ReviewSignScreen(chain, draft, QuoteCache({ null }, { 0L }), { true }, { true }, { true }, { opened++ }, null, {}) }.run {
            settle()
            tap("cta_s5_sign")
            until("unconfirmed_repost")
            assertEquals(0, opened, "the outcome is unknown, so no slip")
            online = true
            tap("unconfirmed_repost")
            until("unconfirmed_repost_out")
            settle()
            val says = texts().filter { it.isNotEmpty() }
            assertFalse("not_quoted" in tags(), "beside '${text("unconfirmed_repost_out")}' it says ${says.dropWhile { it != "ยังคำนวณค่าธรรมเนียมไม่ได้" }}")
            assertEquals("0.0001", text("send_amount"), "the amount that went out, not 0")
            assertEquals("", draft.destination, "the draft is still dropped")
            assertFalse(takesATap("cta_s5_sign"), "signing it again could pay twice")
            close()
        }
    }

    /** Each kind of wallet, on a phone of its own whose guard file holds what [guard] writes for the wallet's line. [online] false leaves its balance unknown. [post] is the node's answer to a post, and with one the owner passes every check before it. [node] answers the question of a clear. */
    private suspend fun sendCases(
        online: Boolean = true,
        post: ((txid: String) -> HotSendResult)? = null,
        node: (KeyNetwork, String) -> TxSeen = ASKS_NO_NODE,
        guard: (guardKey: String) -> String,
    ): List<SendCase> {
        val core = DescribedCore(
            lastReceive = { _, _ -> RAW_KEY_ADDRESS },
            snapshot = { _, n -> if (online) HotWalletSnapshot(RAW_KEY_ADDRESS, 80_000uL, 80_000uL, n, HotScan.COMPLETE) else error("no network") },
            history = { _, _ -> emptyList() },
            detail = { _, _, _ -> null },
            feeTiers = { error("no network") },
            draft = { _, _, to, sats, _ -> SpendReview("psbt", "d".repeat(64), listOf(SpendOutput(to, assertNotNull(sats))), 69_718uL, 282uL, emptyList(), 2u) },
            describe = { _, _ -> WalletShape(2u, VAULT.keyFingerprints.map { WalletKey(it.lowercase(), "m/48'/1'/0'/2'", "tpub") }, VAULT.address, 201uL) },
            postHex = { _, _, txid -> checkNotNull(post) { "nothing is posted here" }(txid) },
            findTx = node,
        )
        val owner: suspend () -> Boolean = { post != null }
        val quotes = QuoteCache({ null }, { 0L })
        fun SendDraft.typed() = apply {
            destination = PAYEE
            setAmountInSats(10_000L)
        }
        val oneKeyPanel = "การส่งครั้งก่อนยังยืนยันไม่ได้ รอสักครู่ แล้วเปิดหน้าแรกเพื่อตรวจยอดก่อนส่งอีกครั้ง"

        val phone = phoneWithAKeyAndNoWallet()
        val oneKey = walletOf("sig_1", phone.wallets.at(Place.FIRST).session)
        phone.book.edit { it.copy(singleSigs = listOf(oneKey), lastSingleSigNumber = 1) }
        phone.guards.text = guard(oneKey.guardKey)
        val chain = SingleSigWallets(
            phone.book, phoneKeys = { phone.wallets.listed }, notKept = phone.wallets::notKept, payments = phone.wallets.payments, unopened = { phone.wallets.unopened },
            core = core, quoteSend = { _, _, _, _, _, sats, rate -> QuotedSend(rate * 141uL, assertNotNull(sats), 0uL, 141uL) },
            bumpAtRate = { _, _, _, _, _, _ -> PreparedSend(OTHER_SIGNED_TXID, OTHER_SIGNED_HEX, 2_820uL, 10_000uL) },
        ).chain(oneKey).apply { refresh() }
        val draft = SendDraft().typed()

        val jadeGuards = FakePlainFile().apply { text = guard(PUBLIC_JADE_WALLET.guardKey) }
        val jade = DescribedWallet(PUBLIC_JADE_WALLET, PendingPayments(jadeGuards), HardwareLink(null, KeyNetwork.TEST) { error("no device") }, core) { NOW }.apply { refresh() }
        val jadeDraft = SendDraft().typed()

        val vaultGuards = FakePlainFile().apply { text = guard(vaultGuardKey(VAULT)) }
        val vault = VaultSend(VAULT, PendingPayments(vaultGuards), KeyNetwork.TEST, { NOW }, core = core).apply { this.draft.typed() }

        return listOf(
            SendCase("a phone key's wallet", phone.guards, oneKey.guardKey, "cta_s4_review", oneKeyPanel, listOf("ยกเลิกรายการนี้"), { takesATap("cta_s5_sign") }) {
                SendThenReview({ S4SendScreen(chain, draft, quotes, owner, { owner() }, it, {}, null, {}) }) {
                    S5ReviewSignScreen(chain, draft, quotes, { false }, { false }, { false }, {}, null, {})
                }
            },
            SendCase("a Jade's wallet", jadeGuards, PUBLIC_JADE_WALLET.guardKey, "cta_s4_review", oneKeyPanel, reviewed = { takesATap("cta_hw_review_sign") }) {
                SendThenReview({ HardwareSendScreen(jade, jadeDraft, quotes, owner, it, {}, null, {}) }) {
                    HardwareReviewScreen(jade, jadeDraft, quotes, {}, null, {})
                }
            },
            SendCase(
                "a several-key wallet", vaultGuards, vaultGuardKey(VAULT), "cta_m1_review",
                "การส่งครั้งก่อนจาก Wallet นี้ยังยืนยันไม่ได้ เปิดรายละเอียด Wallet เพื่อตรวจรายการก่อนส่งอีกครั้ง",
                reviewed = { "m2_summary" in tags() },
            ) {
                SendThenReview({ VaultSendScreen(vault, quotes, owner, it, {}, null, {}) }) {
                    CollectSignaturesScreen(vault, keySigners(VAULT, emptyList(), emptyList()), emptyList(), quotes, {}, {}, {}, {}, null, {})
                }
            },
        )
    }

    /** What Send says from the guard panel's [label] down, its button left out. */
    private fun Screen.saysFrom(label: String): List<String> = texts().filter { it.isNotEmpty() }.dropWhile { it != label }.minus("ตรวจสอบ")

    /** After the clear: no panel or control, ตรวจสอบ takes a tap, and the screen it opens holds the payment and speaks of no earlier one. */
    private suspend fun Screen.goesOnToReview(case: SendCase, where: String) {
        settle()
        assertFalse("send_issue" in tags(), "$where: the panel is gone, not ${texts()}")
        assertFalse(tags().any { it.startsWith("unconfirmed_") }, "$where: its controls are gone, not ${tags()}")
        assertTrue(takesATap(case.review), "$where: ตรวจสอบ takes a tap")
        tap(case.review)
        settle()
        assertTrue(case.reviewed(this), "$where: the next screen holds the payment, not ${tags()}")
        assertFalse("send_unknown" in tags(), "$where: ${texts()}")
        speaksOfNoEarlierPayment(where)
    }

    private fun Screen.speaksOfNoEarlierPayment(where: String) {
        for (words in listOf("PAYMENT UNCONFIRMED", "ครั้งก่อน", "รายการเดิม", "txid", "ส่งใหม่")) {
            assertFalse(texts().any { words in it }, "$where says $words: ${texts()}")
        }
    }

    // The file as it is found damaged, and as it stays once another wallet's user cleared the damage, which stops a wallet made later.
    @Test
    fun aDamagedPaymentRecordStopsEveryWalletWithWordsOfTheRecordAndItsClearLeadsToReview(): Unit = runBlocking {
        for (text in listOf("not a guard file", "* damaged\n0badc0de cleared\n")) {
            for (case in sendCases { text }) Screen(content = case.content).run {
                val where = "${case.name}, $text"
                fun says(lines: List<String>, why: String = where) = assertEquals(lines, saysFrom(lines[0]).takeWhile { it != "ส่งไปที่" }, why)
                until("unconfirmed_clear")
                settle()
                val panel = listOf(
                    "PAYMENT RECORD DAMAGED",
                    "บันทึกการส่งในเครื่องนี้เคยเสียหาย แอปจึงไม่รู้ว่า Wallet นี้มีรายการค้างหรือไม่ ถ้ายังไม่เคยส่งจาก Wallet นี้ ส่งต่อได้",
                )
                says(panel + "ไม่มีรายการค้าง ส่งต่อได้")
                speaksOfNoEarlierPayment(where)
                assertFalse(takesATap(case.review), "$where: ตรวจสอบ is off")

                tap("unconfirmed_clear")
                settle()
                val confirm = listOf(
                    "ยืนยันว่า Wallet นี้ไม่มีรายการค้าง",
                    "ถ้าเคยส่งจาก Wallet นี้ ให้ตรวจใน explorer ก่อน ถ้ามีรายการที่ส่งไปแล้วจะจ่ายซ้ำ",
                    "ยืนยันและส่งต่อ",
                )
                says(panel + confirm + "ยกเลิก")
                assertEquals(confirm[0], text("unconfirmed_clear_damaged"), where)
                speaksOfNoEarlierPayment(where)

                tap("unconfirmed_clear_cancel")
                settle()
                says(panel + "ไม่มีรายการค้าง ส่งต่อได้", "$where: ยกเลิก clears nothing")
                assertEquals(text, case.guards.text, where)

                tap("unconfirmed_clear")
                tap("unconfirmed_clear_confirm")
                goesOnToReview(case, where)
                close()
            }
        }
    }

    @Test
    fun aClearOfADamagedRecordThatThePhoneCouldNotSaveKeepsThePanelAndSaysSo(): Unit = runBlocking {
        for (case in sendCases { "not a guard file" }) Screen(content = case.content).run {
            case.guards.failWrite = true
            tap("unconfirmed_clear")
            tap("unconfirmed_clear_confirm")
            settle()
            assertEquals("บันทึกไม่สำเร็จ ลองใหม่ภายหลัง", text("unconfirmed_clear_failed"), case.name)
            assertTrue("PAYMENT RECORD DAMAGED" in texts(), "${case.name}: ${texts()}")
            speaksOfNoEarlierPayment(case.name)
            assertFalse(takesATap(case.review), "${case.name}: ตรวจสอบ is still off")
            assertEquals("not a guard file", case.guards.text, case.name)

            case.guards.failWrite = false
            tap("unconfirmed_clear_confirm")
            goesOnToReview(case, "${case.name}, the second try")
            close()
        }
    }

    @Test
    fun aPaymentThatMayBeOutKeepsItsOwnWordsAndItsClearLeadsToReview(): Unit = runBlocking {
        for (case in sendCases(node = KNOWS_NOTHING) { "$it $SIGNED_TXID 1000 $SIGNED_HEX\n" }) Screen(content = case.content).run {
            until("unconfirmed_clear")
            settle()
            val panel = listOf("PAYMENT UNCONFIRMED", case.panel, "ส่งรายการเดิมอีกครั้ง") + case.replace
            assertEquals(panel + "ตรวจแล้วว่ายังไม่ออก ส่งใหม่ได้", saysFrom(panel[0]), case.name)
            assertFalse(takesATap(case.review), "${case.name}: ตรวจสอบ is off")

            tap("unconfirmed_clear")
            settle()
            val confirm = listOf("กดต่อเมื่อตรวจใน explorer แล้วว่าไม่มีธุรกรรมนี้ ถ้าส่งไปแล้วจะจ่ายซ้ำ", "ยืนยันส่งใหม่")
            assertEquals(panel + txidLine("txid", SIGNED_TXID) + confirm + "ยกเลิก", saysFrom(panel[0]), case.name)
            assertEquals(txidLine("txid", SIGNED_TXID).joinToString("\n"), outLineAt("unconfirmed_clear_txid_0"), case.name)

            // The clear writes the payment's txid in place of its guard, so one the phone cannot save is a write that fails.
            case.guards.failWrite = true
            tap("unconfirmed_clear_confirm")
            settle()
            assertEquals("ล้างสถานะการส่งครั้งก่อนไม่สำเร็จ ลองใหม่ภายหลัง", text("unconfirmed_clear_failed"), case.name)
            assertFalse(takesATap(case.review), "${case.name}: ตรวจสอบ is still off")

            case.guards.failWrite = false
            tap("unconfirmed_clear_confirm")
            goesOnToReview(case, case.name)
            close()
        }
    }

    // Issue #153. The words of a one-key wallet, which a several-key wallet's Send now says too.
    @Test
    fun aOneKeyRepostThatIsOutEmptiesSendAndNamesItsTxid(): Unit = runBlocking {
        for (case in sendCases(post = { HotSendResult(it) }) { "$it $SIGNED_TXID 1000 $SIGNED_HEX\n" }.dropLast(1)) Screen(content = case.content).run {
            repostGoesOut(case.name, case.review)
            close()
        }
    }

    @Test
    fun aOneKeyCancelOrFeeBumpThatIsOutKeepsItsOwnWords(): Unit = runBlocking {
        suspend fun phoneCase(post: (String) -> HotSendResult, line: (String) -> String) = sendCases(post = post, guard = line).first()
        Screen(content = phoneCase({ HotSendResult(it) }) { "$it $SIGNED_TXID 1000 $SIGNED_HEX $OTHER_SIGNED_TXID cancel\n" }.content).run {
            tap("unconfirmed_repost")
            until("replacement_out")
            assertEquals(outLine("ส่งรายการยกเลิกแล้ว รอยืนยันในบล็อก ระหว่างนี้ยังส่งรายการใหม่ไม่ได้", SIGNED_TXID), outLineAt("replacement_out"))
            assertFalse("unconfirmed_repost_out" in tags())
            close()
        }
        var refusals = 1
        val refusedOnce: (String) -> HotSendResult = { if (refusals-- > 0) throw NODE_REFUSED else HotSendResult(it) }
        Screen(content = phoneCase(refusedOnce) { "$it $SIGNED_TXID 1000 $SIGNED_HEX\n" }.content).run {
            tap("unconfirmed_repost")
            tap("unconfirmed_bump")
            tap("replacement_confirm")
            until("replacement_out")
            assertEquals(outLine("ส่งด้วยค่าธรรมเนียมใหม่แล้ว", OTHER_SIGNED_TXID), outLineAt("replacement_out"))
            assertFalse("unconfirmed_repost_out" in tags())
            close()
        }
    }

    /** A line that says [words] of the transaction [txid], as [outLineAt] and [saysWhereItWent] read it: the words, its copy button and all 64 letters in groups of eight. */
    private fun outLine(words: String, txid: String) = txidLine("$words · txid", txid).joinToString("\n")

    private fun txidLine(words: String, txid: String) = listOf(words, "คัดลอก", txid.chunked(8).joinToString(" "))

    /** What the page says in the line [tag] of a transaction. */
    private fun Screen.outLineAt(tag: String): String = partsOf(tag).joinToString("\n") {
        assertTrue(it in tags(), "$it is not on the page: ${texts()}")
        text(it)
    }

    private fun Screen.form(): List<String> = listOf("s4_address", "s4_amount").map { typed(it) }

    /** Taps ส่งรายการเดิมอีกครั้ง on a Send that holds the payment, whose node takes it, and reads what is left. */
    private suspend fun Screen.repostGoesOut(where: String, review: String) {
        until("unconfirmed_repost")
        settle()
        assertEquals(listOf(PAYEE, "0.0001"), form(), "$where: the payment on the form before")
        tap("unconfirmed_repost")
        until("unconfirmed_repost_out")
        settle()
        assertEquals(outLine("ส่งรายการเดิมออกไปแล้ว", SIGNED_TXID), outLineAt("unconfirmed_repost_out"), where)
        assertEquals(listOf("", ""), form(), "$where: the form")
        for (gone in listOf("send_issue", "m1_error", "unconfirmed_repost")) assertFalse(gone in tags(), "$where: $gone is gone, not ${texts()}")
        assertFalse(takesATap(review), "$where: ตรวจสอบ waits for a new payment")
    }

    /** A several-key wallet's send of [PAYEE]'s payment, signed by two keys and posted once with no answer. [post] answers every later post. */
    private suspend fun unansweredVaultSend(guards: FakePlainFile = FakePlainFile(), post: (String) -> HotSendResult): VaultSend {
        var first = true
        fun review(signed: List<String>) = SpendReview(signed.joinToString(","), SIGNED_TXID, listOf(SpendOutput(PAYEE, 10_000uL)), 69_718uL, 282uL, signed, 2u)
        val send = VaultSend(
            VAULT, PendingPayments(guards), KeyNetwork.TEST, { NOW }, EmptyCoroutineContext,
            DescribedCore(
                snapshot = { _, n -> HotWalletSnapshot(RAW_KEY_ADDRESS, 80_000uL, 80_000uL, n, HotScan.COMPLETE) },
                feeTiers = { error("no network") },
                draft = { _, _, _, _, _ -> review(emptyList()) },
                signWithWords = { _, _, psbt, _, words, _ -> review(psbt.split(",").filter { it.isNotEmpty() } + words.single()) },
                finish = { _, _, _, _ -> PreparedSend(SIGNED_TXID, SIGNED_HEX, 282uL, 10_000uL) },
                postHex = { _, _, txid ->
                    if (first) {
                        first = false
                        throw MobileSignerException.BroadcastUnknown(txid)
                    }
                    post(txid)
                },
                describe = { _, _ -> WalletShape(2u, VAULT.keyFingerprints.map { WalletKey(it.lowercase(), "m/48'/1'/0'/2'", "tpub") }, VAULT.address, 201uL) },
                findTx = ASKS_NO_NODE,
            ),
        )
        send.draft.destination = PAYEE
        send.draft.setAmountInSats(10_000L)
        assertTrue(send.prepare())
        for (key in 0..1) assertTrue(send.sign(KeySigner.Phone(key, listOf(VAULT.keyFingerprints[key].lowercase()), "")) { true })
        assertFalse(send.broadcast(), "the first post gets no answer")
        return send
    }

    // Issue #153, from the unknown outcome to the next payment on the same open screen.
    @Test
    fun aSeveralKeyRepostThatIsOutEmptiesSendAndSaysSoUntilTheNextPayment(): Unit = runBlocking {
        val send = unansweredVaultSend { HotSendResult(it) }
        val quotes = QuoteCache({ null }, { 0L })
        var reviewed = 0
        Screen { VaultSendScreen(send, quotes, { true }, { reviewed++ }, {}, null, {}) }.run {
            until("unconfirmed_repost")
            settle()
            assertEquals("ยังไม่ทราบว่าการส่งออกไปแล้วหรือยัง อย่าส่งซ้ำ", text("m1_error"), "before")
            assertFalse("unconfirmed_repost_out" in tags(), "before")
            repostGoesOut("a several-key wallet", "cta_m1_review")

            type("s4_address", ADDRESS)
            type("s4_amount", "0.0002")
            settle()
            assertTrue("unconfirmed_repost_out" in tags(), "the line stays while the next payment is typed")
            send.draft.destination = PAYEE // the one address the fake core pays
            settle()
            tap("cta_m1_review")
            settle()
            assertEquals(1, reviewed, "a new payment starts")
            for (gone in listOf("unconfirmed_repost_out", "m1_error")) assertFalse(gone in tags(), "$gone: ${texts()}")
            close()
        }
    }

    @Test
    fun aSeveralKeyRepostThatIsNotOutKeepsTheFormAndTheUnknownLine(): Unit = runBlocking {
        val ends = mapOf<String, (String) -> HotSendResult>(
            "unconfirmed_repost_unknown" to { throw MobileSignerException.BroadcastUnknown(it) },
            "unconfirmed_repost_refused" to { throw NODE_REFUSED },
            "unconfirmed_repost_failed" to { throw MobileSignerException.InvalidPsbtJson("invalid PSBT json: no such network") },
        )
        for ((note, post) in ends) {
            val send = unansweredVaultSend(post = post)
            val quotes = QuoteCache({ null }, { 0L })
            Screen { VaultSendScreen(send, quotes, { true }, {}, {}, null, {}) }.run {
                tap("unconfirmed_repost")
                until(note)
                settle()
                assertEquals(listOf(PAYEE, "0.0001"), form(), note)
                assertEquals("ยังไม่ทราบว่าการส่งออกไปแล้วหรือยัง อย่าส่งซ้ำ", text("m1_error"), note)
                assertTrue("send_issue" in tags() && takesATap("unconfirmed_repost"), "$note: the guard and its retry stay")
                assertFalse("unconfirmed_repost_out" in tags(), note)
                assertFalse(takesATap("cta_m1_review"), note)
                close()
            }
        }
    }

    @Test
    fun aSeveralKeySendLeftWhileItsRepostRunsOpensEmptyOnceThePaymentIsOut(): Unit = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val send = unansweredVaultSend {
            entered.complete(Unit)
            runBlocking { release.await() }
            HotSendResult(it)
        }
        val quotes = QuoteCache({ null }, { 0L })
        var open by mutableStateOf(true)
        Screen { if (open) VaultSendScreen(send, quotes, { true }, {}, {}, null, {}) }.run {
            tap("unconfirmed_repost")
            while (!entered.isCompleted) frame()
            settle()
            assertEquals(listOf(PAYEE, "0.0001"), form(), "the node has not answered")
            open = false
            settle()
            assertFalse("s4_address" in tags(), "the screen is gone")
            release.complete(Unit)
            withTimeout(10.seconds) { while (send.busy != null) delay(1) }
            open = true
            until("unconfirmed_repost_out")
            settle()
            assertEquals(listOf("", ""), form())
            for (gone in listOf("send_issue", "m1_error")) assertFalse(gone in tags(), "$gone: ${texts()}")
            close()
        }
    }

    // The guard file's last line leaves with the file, so a guard the phone cannot drop is a delete that fails.
    @Test
    fun aSeveralKeyRepostThatIsOutEmptiesSendEvenWhenThePhoneCannotDropTheGuard(): Unit = runBlocking {
        val guards = FakePlainFile()
        val send = unansweredVaultSend(guards) { HotSendResult(it) }
        guards.failDelete = true
        val quotes = QuoteCache({ null }, { 0L })
        Screen { VaultSendScreen(send, quotes, { true }, {}, {}, null, {}) }.run {
            tap("unconfirmed_repost")
            until("unconfirmed_repost_out")
            settle()
            assertEquals(listOf("", ""), form())
            assertFalse("m1_error" in tags(), texts().toString())
            assertTrue("send_issue" in tags(), "the guard still on the phone still stops a payment")
            assertFalse(takesATap("cta_m1_review"))
            close()
        }
    }

    /** One payment of [wallet] on its screens, at the page [at], as the app moves between them. It began on the screens [from], with Home the last. */
    private class SendVisit(val wallet: PayingWallet, start: SendPage, val from: List<Stop> = listOf(Stop(MovieRoute.VaultList, Place.FIRST), wallet.home)) {
        private var page by mutableStateOf(start)

        /** The app's own Back stack of a one-key wallet's visit. The slip lies on it with the payment that the page gave it. */
        var stack by mutableStateOf(stackTo(start))
            private set
        var at: SendPage
            get() = page
            set(value) {
                stack = stackTo(value)
                page = value
            }

        /** How often a page opened the slip, and the payments that a one-key wallet's page gave it, oldest first. */
        var opened = 0
            private set
        val slips = mutableListOf<PostedPayment>()

        /** Whether another page lies on top, so this one is not on the screen. */
        var covered by mutableStateOf(false)

        /** What the owner answers when the page asks to sign, to post the same bytes again and to sign a replacement. */
        var confirm: suspend () -> Boolean = { true }
        var confirmRepost: suspend () -> Boolean = { true }
        var confirmReplacement: suspend () -> Boolean = { true }

        /** What the slip on top shows, or what the wallet's last post answered when the test opened the slip itself. */
        val sent: PostedPayment? get() = stack.last().sent ?: wallet.handed

        private fun stackTo(page: SendPage): List<Stop> = from + routesOf(wallet).filterKeys { if (page == SendPage.Slip) it == page else it <= page }.values

        /** Whether the page stays on the screen after it opened its slip, so a test sees what else it would open. */
        var lingers = false

        /** A one-key page's [sent] is out, as NavGraph has it. */
        fun opensSlip(sent: PostedPayment) {
            slips += sent
            opened++
            if (lingers) return
            stack = stackAfterSent(stack, routesOf(wallet).getValue(SendPage.Slip).route, sent)
            page = SendPage.Slip
        }

        /** How often a one-key wallet's Sign went Back, by the user or by itself. */
        var leftSign = 0
            private set

        /** Back from a one-key wallet's Sign, as NavGraph has it. A Back that skips Review ends on a screen that is no page of this visit. */
        fun leavesSign() {
            leftSign++
            stack = stackBehindSign(stack, drafted = wallet.form.destination.isNotEmpty())
            val under = routesOf(wallet).entries.find { it.value.route == stack.last().route }?.key
            if (under == null) covered = true else page = under
        }

        /** A several-key Review's payment is out. */
        fun opensSlip() {
            opened++
            if (!lingers) at = SendPage.Slip
        }

        /** Every way into Send, as NavGraph has it. */
        fun sendsAgain() {
            wallet.opensSend()
            at = SendPage.Send
        }

        /** Whether a several-key wallet's Sign page asks a device, and not this phone. */
        var onDevice = false
        val quotes = QuoteCache({ null }, { 0L })
        val node = NodeSettings(null, KeyNetwork.TEST, use = {}).current
    }

    /** Sign asks a device, or this phone for a several-key wallet, whose 5.2 is Collect. A phone wallet signs on Review. */
    private enum class SendPage { Send, Collect, Review, Sign, Slip }

    companion object {
        /** The screens of a one-key wallet's payment by their pages, in their order on the Back stack. A several-key wallet has other rules ([stackAfterVaultSend]). */
        private fun routesOf(wallet: PayingWallet): Map<SendPage, Stop> = when (wallet) {
            is PayingPhoneWallet -> listOf(SendPage.Send to MovieRoute.S4Send, SendPage.Review to MovieRoute.S5ReviewSign, SendPage.Slip to MovieRoute.S6SentSlip)
            is PayingDeviceWallet ->
                listOf(SendPage.Send to MovieRoute.HardwareSend, SendPage.Review to MovieRoute.HardwareReview, SendPage.Sign to MovieRoute.HardwareSign, SendPage.Slip to MovieRoute.HardwareSent)
            else -> emptyList()
        }.associate { (page, route) -> page to stopFor(wallet.home, route) }

        /** The wallet's own Home. */
        private val PayingWallet.home: Stop
            get() = when (this) {
                is PayingPhoneWallet -> Stop(MovieRoute.S1HomeSingleSig, Place.FIRST, singleSig = chain.wallet.id)
                is PayingDeviceWallet -> Stop(MovieRoute.HardwareHome, Place.FIRST, hardware = chain.wallet.id)
                else -> Stop(MovieRoute.VaultDetail, Place.FIRST)
            }
    }

    @Composable
    private fun SendPages(visit: SendVisit) = if (visit.covered) Unit else key(visit.at) {
        val go = { page: SendPage -> { visit.at = page } }
        val (send, review) = go(SendPage.Send) to go(SendPage.Review)
        when (val wallet = visit.wallet) {
            is PayingPhoneWallet -> when (visit.at) {
                SendPage.Send -> S4SendScreen(wallet.chain, wallet.form, visit.quotes, { visit.confirmRepost() }, { visit.confirmReplacement() }, review, {}, {}, {})
                SendPage.Slip -> S6SentScreen(visit.sent, visit.quotes, wallet.chain.wallet.name, "slip", visit.node, KeyNetwork.TEST, {}, null, {})
                else -> S5ReviewSignScreen(wallet.chain, wallet.form, visit.quotes, { visit.confirm() }, { visit.confirmRepost() }, { visit.confirmReplacement() }, visit::opensSlip, send, {})
            }
            is PayingDeviceWallet -> when (visit.at) {
                SendPage.Send -> HardwareSendScreen(wallet.chain, wallet.form, visit.quotes, { visit.confirmRepost() }, review, {}, {}, {})
                SendPage.Sign -> HardwareSignScreen(wallet.chain, "Jade ของฉัน", { JADE_FOUND }, false, wallet.form, { visit.confirmRepost() }, visit::opensSlip, visit::leavesSign, {})
                SendPage.Slip -> SentSlip("screen_hw/sent", visit.sent, wallet.chain.wallet.name, visit.node, KeyNetwork.TEST, visit.quotes, {}, {})
                else -> HardwareReviewScreen(wallet.chain, wallet.form, visit.quotes, go(SendPage.Sign), send, {})
            }
            is PayingVault -> when (visit.at) {
                SendPage.Send -> VaultSendScreen(wallet.send, visit.quotes, { visit.confirmRepost() }, go(SendPage.Collect), {}, {}, {})
                SendPage.Collect -> CollectSignaturesScreen(wallet.send, keySigners(wallet.vault, emptyList(), emptyList()), emptyList(), visit.quotes, {}, {}, review, {}, send, {})
                SendPage.Slip -> VaultSentScreen(wallet.send, visit.quotes, visit.node, {}, null, {})
                SendPage.Sign -> go(SendPage.Collect).let { back ->
                    if (visit.onDevice) SignOnDeviceScreen(wallet.send, wallet.device, emptyList(), { JADE_FOUND }, { false }, sample = null, back, back, {})
                    else SignOnPhoneScreen(wallet.send, wallet.words(0), emptyList(), { visit.confirm() }, sample = null, back, back, {})
                }
                else -> VaultReviewScreen(wallet.send, 1_000_000L, visit.quotes, { visit.confirmRepost() }, visit::opensSlip, {}, go(SendPage.Collect), {})
            }
        }
    }

    /**
     * A read of [wallet] that lists [listed] ends while the page is open. The user does what [meanwhile] does while the read is as far as [read].
     * [each] looks at every frame, some before the read ends, the one it ends in and some after it.
     */
    private suspend fun Screen.aReadEnds(
        wallet: PayingWallet,
        listed: List<HotTx> = listing(FIRST_TX),
        read: ReadIs = ReadIs.AtItsHistory,
        meanwhile: suspend Screen.() -> Unit = {},
        each: Screen.() -> Unit = {},
    ) = coroutineScope {
        val began = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<Unit>()
        val hangs = {
            began.complete(Unit)
            runBlocking { answer.awaitSoon() }
        }
        if (read == ReadIs.NotBegun) meanwhile()
        wallet.onHistory = {
            if (read != ReadIs.AtItsCoins) hangs()
            wallet.listed = listed
        }
        if (read == ReadIs.AtItsCoins) wallet.onCoins = hangs
        val reading = launch(Dispatchers.Default) { wallet.read() }
        began.awaitSoon()
        if (read != ReadIs.NotBegun) meanwhile()
        repeat(5) {
            frame()
            each()
        }
        answer.complete(Unit)
        var after = 0
        while (after < 20) {
            if (!reading.isActive) after++
            frame()
            each()
        }
        wallet.onHistory = {}
    }

    private val foundLine = outLine("รายการนี้ส่งออกไปแล้ว", SIGNED_TXID)

    /** What no page says once a read found its payment. */
    private val saidOfAnUnknownPayment = listOf(
        "send_unknown", "error", "not_quoted", "not_signed", "send_issue", "m1_error", "m2_error", "m2_refused", "m8_error",
        "cta_s5_requote", "cta_hw_review_redraft", "unconfirmed_repost", "unconfirmed_cancel", "unconfirmed_bump", "unconfirmed_clear",
    )

    private fun Screen.saysOnlyThatItIsOut(where: String) {
        assertEquals(emptyList(), tags().filter { it in saidOfAnUnknownPayment }, "$where: ${texts()}")
        assertEquals(foundLine, outLineAt("payment_found_out"), where)
        assertFalse("payment_found_cancelled" in tags(), where)
    }

    /** The unknown payment of each wallet, whose first post gets no answer, opened at [page]. */
    private suspend fun unknownAt(page: SendPage, wallets: List<PayingWallet>, check: suspend Screen.(SendVisit) -> Unit) {
        for (wallet in wallets) {
            val visit = SendVisit(wallet.paysUnknown(payee = PAYEE), page)
            Screen { SendPages(visit) }.run {
                settle()
                check(visit)
                close()
            }
        }
    }

    // GitHub issue #165. Review held its failure and the filled form, so it said ส่งไม่สำเร็จ and turned Sign on again for a payment that was out.
    @Test
    fun reviewSaysOnlyThatThePaymentIsOutOnceAReadFindsItAndNoFrameOffersItAgain(): Unit = runBlocking {
        for (wallet in listOf(PayingPhoneWallet(), PayingDeviceWallet())) {
            val phone = wallet is PayingPhoneWallet
            val sign = if (phone) "cta_s5_sign" else "cta_hw_review_sign"
            wallet.fills(PAYEE)
            if (!phone) wallet.paysUnknown(payee = PAYEE)
            val visit = SendVisit(wallet, SendPage.Review)
            Screen { SendPages(visit) }.run {
                untilQuoted()
                if (phone) {
                    wallet.answer = POST_UNKNOWN
                    tap(sign)
                    until("unconfirmed_repost")
                }
                until("send_unknown")
                settle()
                val fee = row("ค่าธรรมเนียม")
                aReadEnds(wallet) {
                    if ("slip_to" in tags()) return@aReadEnds
                    val where = "$wallet, ${tags()}"
                    assertFalse(takesATap(sign), "$where: signing it again pays twice")
                    assertEquals("0.0010", text("send_amount"), where)
                    assertEquals(groupedAddress(PAYEE).text, text("send_to"), where)
                    if (phone) assertEquals(fee, row("ค่าธรรมเนียม"), where)
                    assertTrue(("send_unknown" in tags()) != ("payment_found_out" in tags()), "$where: unknown, then out, with nothing between")
                    if ("payment_found_out" in tags()) saysOnlyThatItIsOut(where)
                }
                // The phone wallet's Review posted it, so the slip takes its place. The Jade's Review only drafts it.
                if (phone) {
                    showsTheSlipOf(paid(FIRST_TX, at = 1_000L), visit, "$wallet")
                    close()
                    continue
                }
                saysOnlyThatItIsOut("$wallet")
                assertEquals("1,128 sat", row("ค่าธรรมเนียม"), "$wallet: the fee that was signed")
                assertEquals("—", row("คงเหลือ"), "$wallet: the balance may be from before or after the payment")
                assertEquals(SendPage.Review, visit.at, "$wallet: the page stays open")

                tap("cta_hw_review_cancel")
                settle()
                assertEquals(listOf("", ""), form(), "$wallet, Back: the form")
                saysOnlyThatItIsOut("$wallet, Back")
                assertFalse(takesATap("cta_s4_review"), "$wallet, Back")
                close()
            }
        }
    }

    @Test
    fun sendEmptiesItsFormOnceAReadFindsThePaymentAndNoFrameOffersItAgain(): Unit = runBlocking {
        unknownAt(SendPage.Send, everyPayer()) { visit ->
            val wallet = visit.wallet
            val review = if (wallet is PayingVault) "cta_m1_review" else "cta_s4_review"
            assertEquals(listOf(PAYEE, "0.001"), form(), "$wallet, before")
            assertTrue("send_issue" in tags(), "$wallet, before: ${tags()}")
            aReadEnds(wallet) {
                assertFalse(takesATap(review), "$wallet, ${tags()}")
                assertTrue(("send_issue" in tags()) != ("payment_found_out" in tags()), "$wallet, ${tags()}")
                assertEquals(if ("send_issue" in tags()) listOf(PAYEE, "0.001") else listOf("", ""), form(), "$wallet: the guard and the form leave together")
            }
            saysOnlyThatItIsOut("$wallet")
        }
    }

    @Test
    fun aJadesSignPageKeepsWhatWasSignedUntilTheSlipOnceAReadFindsItAndItsReviewThenSaysOnlyThatItIsOut(): Unit = runBlocking {
        val wallet = PayingDeviceWallet().apply { fills(PAYEE) }
        assertTrue(wallet.signs())
        val visit = SendVisit(wallet, SendPage.Sign)
        Screen { SendPages(visit) }.run {
            wallet.answer = POST_UNKNOWN
            tap("cta_hw_send")
            until("unconfirmed_repost")
            settle()
            val details = "hw_sign_details"
            aReadEnds(wallet) {
                if ("slip_to" in tags()) return@aReadEnds
                assertFalse(takesATap("cta_hw_send"), tags().toString())
                assertTrue(("send_unknown" in tags()) != ("payment_found_out" in tags()), "${tags()}")
                if ("payment_found_out" in tags()) assertTrue(details in tags(), "what was signed comes back: ${texts()}")
            }
            showsTheSlipOf(paid(FIRST_TX, at = 1_000L), visit, "Sign")

            visit.at = SendPage.Review
            settle()
            saysOnlyThatItIsOut("Back to Review")
            assertEquals(groupedAddress(PAYEE).text, text("send_to"))
            assertFalse(takesATap("cta_hw_review_sign"), "Back to Review")
            close()
        }
    }

    @Test
    fun collectSignaturesSaysOnlyThatThePaymentIsOutOnceAReadFindsIt(): Unit = runBlocking {
        unknownAt(SendPage.Collect, listOf(PayingVault())) { visit ->
            assertTrue("m2_error" in tags(), "before: ${tags()}")
            aReadEnds(visit.wallet) {
                assertTrue("m2_summary" in tags())
                assertTrue(("m2_error" in tags()) != ("payment_found_out" in tags()), "${tags()}")
                if ("payment_found_out" in tags()) assertFalse(takesATap("cta_m2_review"), "nothing is left to send")
            }
            saysOnlyThatItIsOut("5.2")
            assertTrue("เซ็นแล้ว 2 / 2" in texts(), texts().toString())

            visit.at = SendPage.Send
            settle()
            saysOnlyThatItIsOut("Back to 5.1")
            assertEquals(listOf("", ""), form(), "Back to 5.1")
            assertFalse(takesATap("cta_m1_review"), "Back to 5.1")
        }
    }

    /** What the slip on the screen says of its payment: from, to, the amount, the fee with its rate, and the time. */
    private fun Screen.slipSays(): List<String> = listOf("slip_from", "slip_to", "send_amount", "slip_fee", "slip_date").map { text(it) }

    @Test
    fun aSeveralKeyReviewOpensTheSlipOnceAReadFindsItsPayment(): Unit = runBlocking {
        val sent = PayingVault().apply { fills(PAYEE) }
        assertTrue(sent.signs() && sent.posts())
        val slip = Screen { SendPages(SendVisit(sent, SendPage.Slip)) }.run {
            until("slip_to")
            slipSays().also { close() }
        }
        unknownAt(SendPage.Review, listOf(PayingVault())) { visit ->
            assertTrue("m8_error" in tags(), "before: ${tags()}")
            aReadEnds(visit.wallet) { if ("m8_error" !in tags()) assertFalse(takesATap("cta_m8_send"), tags().toString()) }
            assertEquals(SendPage.Slip, visit.at)
            assertEquals(slip, slipSays())
        }
    }

    // The read ends first, and then the post that waited is answered, so the slip opens over a form that holds nothing, not even the tier.
    @Test
    fun theSlipOfAPaymentThatAReadFoundDuringItsPostSaysWhatAnyOtherSlipSays(): Unit = runBlocking {
        val normal = everyPayer()
        for ((n, wallet) in everyPayer().withIndex()) {
            val slips = listOf(normal[n] to false, wallet to true).map { (payer, found) ->
                payer.fills(PAYEE)
                payer.form.chooseTier(FeeTier.Fast)
                assertTrue(payer.signs(), "$payer")
                payer.listed = listing(FIRST_TX)
                if (found) payer.answer = { txid ->
                    payer.reads()
                    POST_UNKNOWN(txid)
                }
                assertTrue(payer.posts(), "$payer")
                assertEquals(if (found) "" else PAYEE, payer.form.destination, "$payer")
                Screen { SendPages(SendVisit(payer, SendPage.Slip)) }.run {
                    until("slip_to")
                    settle()
                    slipSays().also { close() }
                }
            }
            assertEquals(slips[0], slips[1], "$wallet")
            assertTrue(slips[1].all { it.isNotEmpty() } && "15 sat/vB" in slips[1][3], "$wallet: ${slips[1]}")
        }
    }

    // After the found payment the user opens Send again, as every way into it does, and pays someone else.
    @Test
    fun aNewSendAfterAFoundPaymentGoesFromFormToSlipWithNoWordOfTheLastOne(): Unit = runBlocking {
        for (wallet in listOf(PayingPhoneWallet(), PayingDeviceWallet())) {
            wallet.paysUnknown(payee = PAYEE)
            val visit = SendVisit(wallet, SendPage.Send)
            Screen { SendPages(visit) }.run {
                settle()
                aReadEnds(wallet)
                saysOnlyThatItIsOut("$wallet")
                visit.at = SendPage.Slip
                wallet.opensSend()
                settle()
                visit.at = SendPage.Send
                settle()
                speaksOfNoEarlierPayment("$wallet, a new Send")

                type("s4_address", ADDRESS)
                type("s4_amount", "0.0005")
                settle()
                speaksOfNoEarlierPayment("$wallet, typed")
                wallet.signsNext(SECOND_TX)
                tap("cta_s4_review")
                untilQuoted()
                assertEquals("0.0005", text("send_amount"), "$wallet")
                if (wallet is PayingPhoneWallet) tap("cta_s5_sign") else {
                    tap("cta_hw_review_sign")
                    tap("cta_hw_send")
                }
                until("slip_to")
                settle()
                assertEquals(listOf(SIGNED_TXID, OTHER_SIGNED_TXID), wallet.posted, "$wallet")
                assertEquals(listOf<Any?>(OTHER_SIGNED_TXID, 50_000L, 1_128L, ADDRESS, 8L, wallet.clock), wallet.slip(), "$wallet")
                assertTrue(text("send_amount").startsWith("0.0005 "), "$wallet: ${text("send_amount")}")
                assertEquals(ADDRESS, text("slip_to").filterNot { it.isWhitespace() }, "$wallet")
                close()
            }
        }
    }

    // GitHub issue #172. A read of the chain, or the user's clear, finds a payment whose post got no answer. The page of a one-key wallet that
    // posted it goes to the slip then, as a several-key wallet's Review does.

    /** Each wallet of one key: a phone's, a Jade's and a Safe 7's. */
    private fun oneKeyWallets(): List<PayingWallet> = listOf(PayingPhoneWallet()) + devices.map { PayingDeviceWallet(wallet = it) }

    /** A Jade's wallet of one key, and a Safe 7's. */
    private val devices = listOf(PUBLIC_JADE_WALLET, PUBLIC_JADE_WALLET.copy(name = "Safe 7 ของฉัน", kind = WalletKind.TREZOR_SAFE7))

    /** The payment [tx] of [sats] to [payee] as its slip shows it, sent at [at] with the rate [rateSatVb], which nobody knows of a fee bump. */
    private fun paid(tx: SignedTx, payee: String = PAYEE, sats: Long = PAID_SATS, feeSats: Long = 1_128, rateSatVb: Long? = 8, at: Long = PRESSED) =
        PostedPayment(tx.txid, SendRequest(payee, PAID_SATS.takeIf { tx === BUMP_TX } ?: sats, rateSatVb ?: 8, sendAll = false), sats, feeSats, rateSatVb = rateSatVb, sinceSeconds = at)

    /** The words of [slipSays] for [sent]. */
    private fun PayingWallet.slipOf(sent: PostedPayment): List<String> = listOf(
        if (this is PayingPhoneWallet) chain.wallet.name else (this as PayingDeviceWallet).chain.wallet.name,
        groupedLines(sent.request.destination, 6),
        amountText(sent.amountSats, BtcUnit.Btc),
        listOfNotNull("${thousands(sent.feeSats)} sat", sent.rateSatVb?.let { "$it sat/vB" }).joinToString(" · "),
        formatThaiDateTime(sent.sinceSeconds),
    )

    /** What a one-key wallet still holds signed, a payment or a replacement of one. */
    private fun PayingWallet.holds(): List<Any> = when (this) {
        is PayingPhoneWallet -> listOfNotNull(chain.heldSend, chain.heldReplacement)
        is PayingDeviceWallet -> listOfNotNull(chain.payment)
        else -> error("a wallet of one key")
    }

    /** The slip of [sent] is open, the last of [slips] that this visit opened, over the screen where the payment began and no other. Nothing signed waits behind it. */
    private suspend fun Screen.showsTheSlipOf(sent: PostedPayment, visit: SendVisit, where: String, slips: Int = 1) {
        until("slip_to")
        settle()
        val wallet = visit.wallet
        assertEquals(sent, visit.slips.last(), "$where: what the page gave the slip")
        assertEquals(slips to slips, visit.slips.size to visit.opened, "$where: how often a slip opened, ${visit.slips}")
        assertEquals(SendPage.Slip, visit.at, where)
        assertEquals(visit.from + stopFor(wallet.home, visit.stack.last().route).copy(sent = sent), visit.stack, "$where: the Back stack")
        assertEquals(wallet.slipOf(sent), slipSays(), "$where: the slip")
        assertEquals(null, wallet.guard, "$where: a guard is left")
        assertEquals(emptyList(), wallet.holds(), "$where: something signed is left")
    }

    /** No slip opened, and the page still names where the payment went, or its cancel, in the line [tag]. */
    private suspend fun Screen.staysWithItsLine(visit: SendVisit, page: SendPage, where: String, tag: String = "payment_found_out", slips: Int = 0) {
        settle()
        assertEquals(slips to page, visit.opened to visit.at, "$where: ${visit.slips}")
        assertTrue(tag in tags(), "$where: the page names it: ${texts()}")
        assertFalse(listOf("cta_s5_sign", "cta_hw_send", "cta_s4_review", "cta_hw_review_sign").any { takesATap(it) }, "$where: ${buttons()}")
    }

    /** No slip opened while a post runs on the page. The guard stays until its answer, so the page still says that nobody knows. */
    private suspend fun Screen.waitsForItsPost(visit: SendVisit, page: SendPage, where: String) {
        settle()
        assertEquals(0 to page, visit.opened to visit.at, "$where: ${visit.slips}")
        assertNotNull(visit.wallet.guard, "$where: a running post keeps its guard")
        assertFalse("payment_found_out" in tags(), "$where: ${texts()}")
        assertFalse(listOf("cta_s5_sign", "cta_hw_send", "unconfirmed_repost", "unconfirmed_bump", "unconfirmed_cancel", "unconfirmed_clear").any { takesATap(it) }, "$where: ${buttons()}")
    }

    /** Send of [visit] typed for [sats] to [payee], then its pages up to the post of [tx]. */
    private suspend fun Screen.pays(visit: SendVisit, tx: SignedTx, payee: String = PAYEE, sats: Long = PAID_SATS, tier: FeeTier = FeeTier.Normal) {
        visit.wallet.fills(payee, sats)
        visit.wallet.form.chooseTier(tier)
        settle()
        tap(goesToThePost(visit.wallet, visit, tx))
    }

    /** The page of each of [wallets] that posted [FIRST_TX] at [PRESSED]. The answer was lost 90 seconds later, and now it is ten minutes after that. */
    private suspend fun postedHere(wallets: List<PayingWallet> = oneKeyWallets(), check: suspend Screen.(SendVisit) -> Unit) {
        for (wallet in wallets) {
            val phone = wallet is PayingPhoneWallet
            wallet.clock = PRESSED
            wallet.answer = { txid ->
                wallet.clock += 90
                POST_UNKNOWN(txid)
            }
            wallet.fills(PAYEE)
            if (!phone) assertTrue(wallet.signs(), "$wallet")
            val visit = SendVisit(wallet, if (phone) SendPage.Review else SendPage.Sign)
            Screen { SendPages(visit) }.run {
                if (phone) untilQuoted()
                tap(if (phone) "cta_s5_sign" else "cta_hw_send")
                until("unconfirmed_repost")
                settle()
                assertEquals(PRESSED + 90, wallet.clock, "$wallet: the clock went on during the post")
                wallet.clock += 600
                wallet.answer = POST_OUT
                assertEquals(0, visit.opened, "$wallet: no slip of a payment that nobody knows is out")
                check(visit)
                close()
            }
        }
    }

    /** A node that keeps the next post until the test lets it answer. */
    private class SlowPost(wallet: PayingWallet, answers: (String) -> HotSendResult) {
        private val came = CompletableDeferred<Unit>()
        private val answer = CompletableDeferred<Unit>()

        init {
            wallet.answer = { txid ->
                came.complete(Unit)
                runBlocking { answer.awaitSoon() }
                answers(txid)
            }
        }

        suspend fun hasIt() = came.awaitSoon()

        fun answers() = answer.complete(Unit)
    }

    private val postAnswers = listOf("out" to POST_OUT, "unknown" to POST_UNKNOWN, "refused" to POST_REFUSED)

    @Test
    fun aFoundPaymentOpensItsOwnSlipOnceAndTheNextSendStartsEmpty(): Unit = runBlocking {
        for (wallet in oneKeyWallets()) {
            val list = Stop(MovieRoute.VaultList, Place.FIRST)
            for (began in listOf(listOf(list, wallet.home), listOf(list, Stop(MovieRoute.ChooseWalletReceive, Place.FIRST)))) {
                val where = "$wallet from ${began.map { it.route }}"
                val visit = SendVisit(wallet, SendPage.Send, began)
                Screen { SendPages(visit) }.run {
                    // Another payment, with no figure in common, went out the day before, so anything left of it shows.
                    wallet.opensSend()
                    settle()
                    wallet.clock = PRESSED - 86_400
                    pays(visit, SECOND_TX, ADDRESS, 50_000L, FeeTier.Fast)
                    val other = paid(SECOND_TX, ADDRESS, 50_000L, 2_115, 15, PRESSED - 86_400)
                    showsTheSlipOf(other, visit, "$where, the one before")
                    assertEquals(listOf("0.0005 BTC", "2,115 sat · 15 sat/vB", formatThaiDateTime(PRESSED - 86_400)), slipSays().drop(2), where)

                    visit.sendsAgain()
                    settle()
                    wallet.clock = PRESSED
                    wallet.answer = { txid ->
                        wallet.clock += 90
                        POST_UNKNOWN(txid)
                    }
                    pays(visit, FIRST_TX)
                    until("unconfirmed_repost")
                    settle()
                    assertEquals(other, wallet.sent, "$where: nothing says that the second one is out")
                    wallet.clock += 600
                    aReadEnds(wallet) {
                        assertFalse(takesATap("cta_s5_sign") || takesATap("cta_hw_send"), "$where: ${tags()}")
                        if ("slip_to" in tags()) assertEquals(PAYEE, text("slip_to").filterNot { it.isWhitespace() }, "$where: no frame shows the one before")
                    }
                    showsTheSlipOf(paid(FIRST_TX), visit, where, slips = 2)
                    assertEquals(listOf("0.0010 BTC", "1,128 sat · 8 sat/vB", formatThaiDateTime(PRESSED)), slipSays().drop(2), where)
                    assertEquals(paid(FIRST_TX), wallet.sent, where)
                    assertEquals(began, visit.stack.dropLast(1), "$where: Back")
                    val home = stackAfterSlipHome(visit.stack, wallet.home.route)
                    assertEquals(if (began.last() == wallet.home) began else visit.stack + wallet.home, home, "$where: กลับหน้าหลัก")

                    // A read that lists it again tells nobody.
                    aReadEnds(wallet)
                    showsTheSlipOf(paid(FIRST_TX), visit, "$where, read again", slips = 2)

                    visit.sendsAgain()
                    settle()
                    assertEquals(listOf("", ""), form(), "$where: the next ส่ง")
                    speaksOfNoEarlierPayment("$where, the next ส่ง")
                    assertEquals(listOf(SECOND_TX.txid, FIRST_TX.txid), wallet.posted.takeLast(2), where)
                    wallet.listed = emptyList()
                    wallet.answer = POST_OUT
                    close()
                }
            }
        }
    }

    // The slip of a normal send showed when the answer came, and a several-key wallet's when the phone learned of it.
    @Test
    fun everySlipShowsWhenTheUserPressedSend(): Unit = runBlocking {
        for (wallet in oneKeyWallets() + PayingVault()) for (found in listOf(false, true)) {
            val where = "$wallet, found by a read: $found"
            wallet.opensSend()
            wallet.listed = emptyList()
            val visit = SendVisit(wallet, SendPage.Send)
            Screen { SendPages(visit) }.run {
                settle()
                wallet.clock = PRESSED
                wallet.answer = { txid ->
                    wallet.clock += 300
                    if (found) POST_UNKNOWN(txid) else POST_OUT(txid)
                }
                pays(visit, if (found) SECOND_TX else FIRST_TX)
                if (found) {
                    until(if (wallet is PayingVault) "m8_error" else "unconfirmed_repost")
                    settle()
                    wallet.clock += 3_600
                    aReadEnds(wallet, listing(SECOND_TX))
                }
                until("slip_date")
                settle()
                assertEquals(formatThaiDateTime(PRESSED), text("slip_date"), where)
                assertEquals(1, visit.opened, where)
                close()
            }
        }
    }

    // The same transaction keeps its first time, however often its bytes go out again.
    @Test
    fun aRetryOfTheSameBytesKeepsTheTimeOfTheFirstPost(): Unit = runBlocking {
        postedHere { visit ->
            visit.wallet.answer = POST_UNKNOWN
            tap("unconfirmed_repost")
            until("unconfirmed_repost_unknown")
            visit.wallet.clock += 600
            aReadEnds(visit.wallet)
            showsTheSlipOf(paid(FIRST_TX), visit, "${visit.wallet}")
        }
        for (answer in listOf(POST_OUT, POST_UNKNOWN)) {
            val wallet = PayingVault()
            val visit = SendVisit(wallet, SendPage.Send)
            Screen { SendPages(visit) }.run {
                settle()
                wallet.clock = PRESSED
                wallet.answer = POST_UNKNOWN
                pays(visit, FIRST_TX)
                until("m8_error")
                settle()
                wallet.clock += 600
                wallet.answer = answer
                tap("cta_m8_send")
                settle()
                assertEquals(listOf(FIRST_TX.txid, FIRST_TX.txid), wallet.posted, "the same bytes")
                wallet.clock += 600
                if (answer === POST_UNKNOWN) aReadEnds(wallet)
                until("slip_date")
                settle()
                assertEquals(formatThaiDateTime(PRESSED), text("slip_date"))
                assertEquals(1, visit.opened)
                close()
            }
        }
    }

    /** The page that posted the first payment, whose retry the node refused, so a higher fee is offered beside the cancel. */
    private suspend fun refusedHere(check: suspend Screen.(SendVisit, PayingPhoneWallet) -> Unit) = postedHere(listOf(PayingPhoneWallet())) { visit ->
        val wallet = visit.wallet as PayingPhoneWallet
        wallet.answer = POST_REFUSED
        tap("unconfirmed_repost")
        until("unconfirmed_bump")
        settle()
        check(visit, wallet)
    }

    @Test
    fun aFoundFeeBumpShowsItsOwnFiguresWithNoRateAndTheFirstPaymentItsOwnWithItsRate(): Unit = runBlocking {
        for (found in listOf(BUMP_TX, FIRST_TX)) refusedHere { visit, wallet ->
            wallet.bumpSats = 99_000L
            wallet.answer = { txid ->
                wallet.clock += 90
                POST_UNKNOWN(txid)
            }
            tap("unconfirmed_bump")
            until("replacement_confirm")
            val bumpedAt = wallet.clock
            assertTrue(bumpedAt > PRESSED + 600)
            tap("replacement_confirm")
            until("replacement_unknown")
            settle()
            assertEquals(listOf(FIRST_TX.txid, FIRST_TX.txid, BUMP_TX.txid), wallet.posted)
            wallet.clock += 600
            aReadEnds(wallet, listing(found))
            if (found === FIRST_TX) return@refusedHere showsTheSlipOf(paid(FIRST_TX), visit, "the first payment")
            showsTheSlipOf(paid(BUMP_TX, sats = 99_000L, feeSats = 2_115, rateSatVb = null, at = bumpedAt), visit, "the bump")
            assertEquals("2,115 sat", text("slip_fee"), "no rate, not the first payment's")
            assertEquals(formatThaiDateTime(PRESSED + 690), text("slip_date"), "when the bump's own post began")
        }
    }

    // The races of the read with what the page does, each on its own. The page ends that first, and then goes to the slip once.

    @Test
    fun aReadThatEndsWhileTheOwnerIsAskedForTheRetryPostsNothingAndOpensTheSlipAfterTheAnswer(): Unit = runBlocking {
        for (passes in listOf(true, false)) postedHere { visit ->
            val where = "${visit.wallet}, the owner passes: $passes"
            val owner = CompletableDeferred<Boolean>()
            visit.confirmRepost = { owner.await() }
            tap("unconfirmed_repost")
            aReadEnds(visit.wallet)
            staysWithItsLine(visit, if (visit.wallet is PayingPhoneWallet) SendPage.Review else SendPage.Sign, "$where, the sheet is up")
            if (visit.wallet is PayingDeviceWallet) assertTrue("hw_sign_details" in tags(), "$where: what was signed is over the line, ${tags()}")
            owner.complete(passes)
            showsTheSlipOf(paid(FIRST_TX), visit, where)
            assertEquals(listOf(FIRST_TX.txid), visit.wallet.posted, "$where: nothing goes out after the find")
        }
    }

    @Test
    fun aReadThatEndsWhileARetryRunsOpensTheSlipOnceItsAnswerCameWhateverThatSays(): Unit = runBlocking {
        for ((name, answers) in postAnswers) postedHere { visit ->
            val where = "${visit.wallet}, the retry answered $name"
            val slow = SlowPost(visit.wallet, answers)
            tap("unconfirmed_repost")
            slow.hasIt()
            aReadEnds(visit.wallet)
            waitsForItsPost(visit, if (visit.wallet is PayingPhoneWallet) SendPage.Review else SendPage.Sign, "$where, still running")
            slow.answers()
            showsTheSlipOf(paid(FIRST_TX), visit, where)
            assertEquals(List(2) { FIRST_TX.txid }, visit.wallet.posted, where)
        }
    }

    @Test
    fun aReadThatEndsWhileAReplacementIsSignedLeavesNoneOfItAndThenOpensTheSlip(): Unit = runBlocking {
        for (link in listOf("unconfirmed_bump", "unconfirmed_cancel")) for (atTheOwner in listOf(true, false)) refusedHere { visit, wallet ->
            val where = "$link, while the ${if (atTheOwner) "owner is asked" else "core signs"}"
            val here = CompletableDeferred<Unit>()
            val go = CompletableDeferred<Unit>()
            if (atTheOwner) visit.confirmReplacement = {
                here.complete(Unit)
                go.await()
                true
            } else wallet.onReplace = {
                here.complete(Unit)
                runBlocking { go.awaitSoon() }
            }
            tap(link)
            here.awaitSoon()
            aReadEnds(wallet)
            staysWithItsLine(visit, SendPage.Review, where)
            go.complete(Unit)
            showsTheSlipOf(paid(FIRST_TX), visit, where)
            assertEquals(List(2) { FIRST_TX.txid }, wallet.posted, "$where: the replacement stays on the phone")
        }
    }

    @Test
    fun aReadThatEndsUnderTheCardOfAReplacementOpensTheSlipAndLeavesNoneOfIt(): Unit = runBlocking {
        for (link in listOf("unconfirmed_bump", "unconfirmed_cancel")) for (atTheTap in listOf(false, true)) refusedHere { visit, wallet ->
            val where = "$link, at the tap on its confirm: $atTheTap"
            tap(link)
            until("replacement_confirm")
            if (atTheTap) {
                wallet.onClock = {
                    wallet.listed = listing(FIRST_TX)
                    wallet.reads()
                }
                tap("replacement_confirm")
            } else aReadEnds(wallet)
            showsTheSlipOf(paid(FIRST_TX), visit, where)
            assertEquals(List(2) { FIRST_TX.txid }, wallet.posted, "$where: the replacement stays on the phone")
        }
    }

    @Test
    fun aReadThatEndsWhileAReplacementIsPostedOpensTheSlipOfTheOneThatIsOut(): Unit = runBlocking {
        for ((name, answers) in postAnswers) for ((link, found) in listOf("unconfirmed_bump" to FIRST_TX, "unconfirmed_bump" to BUMP_TX, "unconfirmed_cancel" to FIRST_TX)) refusedHere { visit, wallet ->
            val where = "$link answered $name, ${if (found === FIRST_TX) "the first payment" else "the bump"} found"
            tap(link)
            until("replacement_confirm")
            val slow = SlowPost(wallet, answers)
            val at = wallet.clock
            tap("replacement_confirm")
            slow.hasIt()
            wallet.clock += 60
            // Only a block settles a chain that holds a cancel.
            aReadEnds(wallet, listing(found, confirmations = 1u))
            waitsForItsPost(visit, SendPage.Review, "$where, still running")
            slow.answers()
            showsTheSlipOf(if (found === FIRST_TX) paid(FIRST_TX) else paid(BUMP_TX, feeSats = 2_115, rateSatVb = null, at = at), visit, where)
            assertEquals(listOf(FIRST_TX.txid, FIRST_TX.txid, if (link == "unconfirmed_bump") BUMP_TX.txid else CANCEL_TX.txid), wallet.posted, where)
        }
    }

    // The user cleared the first payment and signs it again at a rate that Review asks about.
    @Test
    fun aReadThatEndsUnderTheFeeQuestionOpensTheSlipAndPostsNothingMore(): Unit = runBlocking {
        for (again in listOf(SECOND_TX, FIRST_TX)) postedHere(listOf(PayingPhoneWallet())) { visit ->
            val wallet = visit.wallet as PayingPhoneWallet
            clears()
            wallet.form.takeTiers(LiveFeeTiers(4, 8, 2_500, live = true))
            wallet.form.chooseTier(FeeTier.Fast)
            wallet.signsNext(again)
            untilQuoted()
            tap("cta_s5_sign")
            until("high_fee")
            assertEquals(again.txid, assertNotNull(wallet.chain.heldSend).prepared.txid)
            assertEquals(0, visit.opened, "a held payment opens nothing")
            aReadEnds(wallet)
            showsTheSlipOf(paid(FIRST_TX), visit, "signed again as ${again.txid.take(6)}")
            assertEquals(listOf(FIRST_TX.txid), wallet.posted, "paid once")
        }
    }

    // The user cleared the first payment and signs it again. The owner is asked, or the core signs, as the read ends.
    @Test
    fun aReadThatEndsWhileAClearedPaymentIsSignedAgainLeavesNoneOfItAndOpensTheSlip(): Unit = runBlocking {
        for (again in listOf(SECOND_TX, FIRST_TX)) for (atTheOwner in listOf(true, false)) postedHere(listOf(PayingPhoneWallet())) { visit ->
            val wallet = visit.wallet as PayingPhoneWallet
            val where = "signed again as ${again.txid.take(6)}, while the ${if (atTheOwner) "owner is asked" else "core signs"}"
            clears()
            wallet.signsNext(again)
            untilQuoted()
            val here = CompletableDeferred<Unit>()
            val go = CompletableDeferred<Unit>()
            if (atTheOwner) visit.confirm = {
                here.complete(Unit)
                go.await()
                true
            } else wallet.onBuild = {
                here.complete(Unit)
                runBlocking { go.awaitSoon() }
            }
            tap("cta_s5_sign")
            here.awaitSoon()
            aReadEnds(wallet)
            staysWithItsLine(visit, SendPage.Review, where)
            go.complete(Unit)
            showsTheSlipOf(paid(FIRST_TX), visit, where)
            assertEquals(listOf(FIRST_TX.txid), wallet.posted, "$where: paid once")
        }
    }

    /** The user clears the guard on this page, while no node knows its payment. */
    private suspend fun Screen.clears() {
        tap("unconfirmed_clear")
        tap("unconfirmed_clear_confirm")
        settle()
        assertFalse("unconfirmed_repost" in tags(), "cleared: ${texts()}")
    }

    @Test
    fun aClearThatFindsThePaymentOpensItsSlipOnceAlsoWhenAReadFindsItMeanwhile(): Unit = runBlocking {
        for (seen in listOf(TxSeen.UNCONFIRMED, TxSeen.IN_BLOCK)) postedHere { visit ->
            visit.wallet.knows = { seen }
            tap("unconfirmed_clear")
            tap("unconfirmed_clear_confirm")
            showsTheSlipOf(paid(FIRST_TX), visit, "${visit.wallet}, $seen")
            assertEquals(listOf(FIRST_TX.txid) to listOf(FIRST_TX.txid), visit.wallet.asked to visit.wallet.posted)
            assertEquals(0, visit.leftSign, "${visit.wallet}, $seen: no way over Review")
        }
        for (seen in listOf(TxSeen.UNCONFIRMED, TxSeen.NOT_KNOWN)) postedHere { visit ->
            val nodes = SlowNodes(visit.wallet)
            tap("unconfirmed_clear")
            tap("unconfirmed_clear_confirm")
            nodes.areAsked()
            aReadEnds(visit.wallet)
            nodes.says(seen)
            showsTheSlipOf(paid(FIRST_TX), visit, "${visit.wallet}, a read and then $seen")
            assertEquals(0, visit.leftSign, "${visit.wallet}, a read and then $seen: no way over Review")
        }
    }

    // The read ends inside the post, so the post's own answer and the find come to the page together. A lost answer to the guard's first post too.
    @Test
    fun aReadThatEndsInTheSameMomentAsThePostOpensOneSlip(): Unit = runBlocking {
        for ((name, answers) in postAnswers) for (wallet in oneKeyWallets()) {
            val visit = SendVisit(wallet, SendPage.Send)
            Screen { SendPages(visit) }.run {
                settle()
                wallet.clock = PRESSED
                wallet.answer = { txid ->
                    wallet.clock += 90
                    wallet.listed = listing(FIRST_TX)
                    wallet.reads()
                    answers(txid)
                }
                pays(visit, FIRST_TX)
                showsTheSlipOf(paid(FIRST_TX), visit, "$wallet, answered $name")
                aReadEnds(wallet)
                showsTheSlipOf(paid(FIRST_TX), visit, "$wallet, answered $name, read again")
                assertEquals(listOf(FIRST_TX.txid), wallet.posted)
                close()
            }
        }
    }

    // The post's own answer opens the slip, and the find may not open it again, however long the page is still there.
    @Test
    fun aPageOpensNoSecondSlipWhileItIsStillThere(): Unit = runBlocking {
        for (duringThePost in listOf(true, false)) for (wallet in oneKeyWallets()) {
            val where = "$wallet, found ${if (duringThePost) "in the post" else "after it"}"
            val visit = SendVisit(wallet, SendPage.Send)
            visit.lingers = true
            Screen { SendPages(visit) }.run {
                settle()
                wallet.clock = PRESSED
                wallet.answer = { txid ->
                    if (duringThePost) {
                        wallet.listed = listing(FIRST_TX)
                        wallet.reads()
                    }
                    POST_UNKNOWN(txid)
                }
                pays(visit, FIRST_TX)
                val began = TimeSource.Monotonic.markNow()
                while (wallet.posted.isEmpty()) {
                    assertTrue(began.elapsedNow() < 10.seconds, "$where: nothing was posted")
                    frame()
                }
                settle()
                repeat(3) {
                    aReadEnds(wallet)
                    settle()
                }
                assertEquals(listOf(paid(FIRST_TX)), visit.slips, where)
                close()
            }
        }
    }

    // The first payment was cleared and the second one posted. A read finds the first inside the second's post, or in the read of the coins after it.
    @Test
    fun aPostThatIsAnsweredOpensItsOwnSlipThoughAReadFindsAnOlderPaymentMeanwhile(): Unit = runBlocking {
        for (inThePost in listOf(true, false)) for (wallet in oneKeyWallets()) {
            val where = "$wallet, found ${if (inThePost) "in the post" else "after it"}"
            wallet.paysUnknown(payee = PAYEE)
            assertEquals(ClearAnswer.Cleared, wallet.clearGuard(), where)
            val visit = SendVisit(wallet, SendPage.Send)
            Screen { SendPages(visit) }.run {
                settle()
                wallet.clock = PRESSED
                val finds = {
                    wallet.listed = listing(FIRST_TX)
                    wallet.reads()
                }
                wallet.answer = { txid ->
                    if (inThePost) finds() else wallet.onCoins = finds
                    POST_OUT(txid)
                }
                pays(visit, SECOND_TX)
                showsTheSlipOf(paid(SECOND_TX), visit, where)
                assertEquals(listOf(FIRST_TX.txid, SECOND_TX.txid), wallet.posted, where)
                close()
            }
        }
    }

    // The pages that stay, each with its line.

    @Test
    fun aFoundCancelOpensNoSlipAndTheFirstPaymentThatABlockTookBeforeItDoes(): Unit = runBlocking {
        for (answer in listOf(POST_OUT, POST_UNKNOWN)) for (found in listOf(CANCEL_TX, FIRST_TX)) postedHere(listOf(PayingPhoneWallet())) { visit ->
            val wallet = visit.wallet
            wallet.answer = answer
            tap("unconfirmed_cancel")
            tap("replacement_confirm")
            until(if (answer === POST_OUT) "replacement_out" else "replacement_unknown")
            settle()
            aReadEnds(wallet, listing(found))
            assertEquals(0, visit.opened, "in no block")
            assertNotNull(wallet.guard, "in no block")
            aReadEnds(wallet, listing(found, confirmations = 1u))
            if (found === FIRST_TX) return@postedHere showsTheSlipOf(paid(FIRST_TX), visit, "the cancel came too late")
            staysWithItsLine(visit, SendPage.Review, "the cancel", "payment_found_cancelled")
            assertEquals(null, wallet.sent, "a cancel pays nobody")
        }
    }

    @Test
    fun aReadThatFindsThePaymentUnderAnotherOneTypedMeanwhileOpensNoSlip(): Unit = runBlocking {
        postedHere { visit ->
            val wallet = visit.wallet
            val page = visit.at
            wallet.form.destination = ADDRESS
            aReadEnds(wallet)
            settle()
            assertEquals(0 to page, visit.opened to visit.at, "$wallet")
            assertEquals(ADDRESS to PAID_SATS, wallet.form.destination to wallet.form.amountSats, "$wallet: the form is kept")
            assertEquals(listOf(outLine("ส่งรายการเดิมออกไปแล้ว", SIGNED_TXID)), saysWhereItWent(), "$wallet")
            assertEquals(null, wallet.sent, "$wallet")
        }
    }

    // The question before a new post finds the first payment. The new one never went, with a txid of its own or with the same one.
    @Test
    fun aPaymentThatTheQuestionBeforeANewPostFoundOpensNoSlip(): Unit = runBlocking {
        for (again in listOf(SECOND_TX, FIRST_TX)) postedHere { visit ->
            val wallet = visit.wallet
            val where = "$wallet, signed again as ${again.txid.take(6)}"
            wallet.signsNext(again)
            clears()
            untilQuoted()
            // A device's page is through with its payment and goes Back to Review by itself, where the user signs anew.
            assertEquals(SendPage.Review, visit.at, where)
            if (wallet !is PayingPhoneWallet) {
                tap("cta_hw_review_sign")
                settle()
            }
            wallet.knows = { TxSeen.UNCONFIRMED }
            tap(if (wallet is PayingPhoneWallet) "cta_s5_sign" else "cta_hw_send")
            until("payment_found_out")
            staysWithItsLine(visit, if (wallet is PayingPhoneWallet) SendPage.Review else SendPage.Sign, where)
            aReadEnds(wallet)
            staysWithItsLine(visit, if (wallet is PayingPhoneWallet) SendPage.Review else SendPage.Sign, "$where, read again")
            assertEquals(listOf(FIRST_TX.txid), wallet.posted, "$where: paid once")
        }
    }

    // An earlier run posted the first payment, and its user cleared it. This run signs one, the same or another, and is told of the first.
    @Test
    fun aPaymentOfAnEarlierRunOpensNoSlipWhoeverFindsIt(): Unit = runBlocking {
        for (kind in oneKeyWallets().indices) for (again in listOf(SECOND_TX, FIRST_TX)) {
            val before = oneKeyWallets()[kind].paysUnknown(payee = PAYEE)
            assertEquals(ClearAnswer.Cleared, before.clearGuard())
            val wallet = before.nextRun()
            val where = "$wallet, signed as ${again.txid.take(6)}"
            val visit = SendVisit(wallet, SendPage.Send)
            Screen { SendPages(visit) }.run {
                settle()
                wallet.knows = { TxSeen.UNCONFIRMED }
                pays(visit, again)
                until("unconfirmed_repost_out")
                staysWithItsLine(visit, if (wallet is PayingPhoneWallet) SendPage.Review else SendPage.Sign, where, "unconfirmed_repost_out")
                assertEquals(true to null, wallet.form.found?.earlier to wallet.sent, where)
                assertEquals(emptyList(), wallet.posted, "$where: nothing went")
                close()
            }
        }
        for (kind in oneKeyWallets().indices) {
            val wallet = oneKeyWallets()[kind].paysUnknown(payee = PAYEE).nextRun().apply {
                reads()
                fills(PAYEE)
            }
            for (page in listOf(SendPage.Review, SendPage.Sign)) if (page == SendPage.Review || wallet is PayingDeviceWallet) {
                val visit = SendVisit(wallet, page)
                Screen { SendPages(visit) }.run {
                    settle()
                    aReadEnds(wallet)
                    settle()
                    assertEquals(0 to page, visit.opened to visit.at, "$wallet, after a restart")
                    assertEquals(null, wallet.sent, "$wallet, after a restart")
                    close()
                }
            }
        }
    }

    @Test
    fun aPageThatSignedNothingInThisVisitOpensNoSlip(): Unit = runBlocking {
        // Every other page of a send, and a page that posts opened again after its post.
        for (wallet in oneKeyWallets() + PayingVault()) for (page in SendPage.entries) {
            val exists = if (wallet is PayingVault) page in listOf(SendPage.Send, SendPage.Collect) else page != SendPage.Collect && page != SendPage.Slip && (page != SendPage.Sign || wallet is PayingDeviceWallet)
            if (!exists) continue
            wallet.opensSend()
            wallet.listed = emptyList()
            wallet.paysUnknown(payee = PAYEE)
            val visit = SendVisit(wallet, page)
            Screen { SendPages(visit) }.run {
                settle()
                aReadEnds(wallet)
                staysWithItsLine(visit, page, "$wallet, $page")
                assertEquals(FIRST_TX.txid, if (wallet is PayingVault) FIRST_TX.txid else wallet.sent?.txid, "$wallet, $page: the wallet knows it all the same")
                close()
            }
        }
        // The device's page holds the same payment signed again and never posted it, so only an earlier page's post is out.
        for (again in listOf(SECOND_TX, FIRST_TX)) for (wallet in oneKeyWallets().drop(1)) {
            wallet.paysUnknown(payee = PAYEE)
            assertEquals(ClearAnswer.Cleared, wallet.clearGuard())
            val visit = SendVisit(wallet, SendPage.Send)
            Screen { SendPages(visit) }.run {
                settle()
                val post = goesToThePost(wallet, visit, again)
                assertTrue(takesATap(post))
                aReadEnds(wallet)
                staysWithItsLine(visit, SendPage.Sign, "$wallet, ${again.txid.take(6)} not posted")
                assertFalse(post in tags(), "$wallet: ${tags()}")
                assertEquals(listOf(FIRST_TX.txid), wallet.posted)
                close()
            }
        }
    }

    // A phone wallet and a Jade's wallet of one key share the form and the guard. Both signed the same transaction, and the other one posted it last.
    @Test
    fun aPaymentOfTheOtherWalletOfTheSameKeyOpensNoSlipOnThisOnesPage(): Unit = runBlocking {
        for (jadeOnTheScreen in listOf(false, true)) {
            val (here, other) = twoOfOneKey().let { if (jadeOnTheScreen) it.reversed() else it }
            val where = "$here on the screen"
            postedHere(listOf(here)) { visit ->
                clears()
                // Each wallet asks for the payment again on its Review now: the phone's never left it, and the Jade's Sign went Back to it.
                assertEquals(SendPage.Review, visit.at, where)
                other.reads()
                other.clock = here.clock
                other.paysUnknown(payee = PAYEE)
                other.listed = listing(FIRST_TX)
                other.reads()
                staysWithItsLine(visit, SendPage.Review, where)
                assertEquals(null to FIRST_TX.txid, here.sent?.txid to other.sent?.txid, "$where: who posted the one that was found")
                aReadEnds(here)
                assertEquals(0 to SendPage.Review, visit.opened to visit.at, "$where, read again")
            }
        }
    }

    // The first payment was cleared and the second one waits too. The slip of one may not hide that nobody knows of the other.
    @Test
    fun aPageThatStillHasAGuardOfAnotherPaymentOpensTheSlipOnlyOnceThatOneLeft(): Unit = runBlocking {
        for (endsBy in listOf("a read", "a clear")) postedHere(listOf(PayingPhoneWallet())) { visit ->
            val wallet = visit.wallet
            clears()
            wallet.signsNext(SECOND_TX)
            wallet.answer = POST_UNKNOWN
            untilQuoted()
            tap("cta_s5_sign")
            until("unconfirmed_repost")
            settle()
            val second = assertIs<UnconfirmedSend>(wallet.guard)
            assertEquals(SECOND_TX.txid, second.txid)
            aReadEnds(wallet, listing(FIRST_TX))
            staysWithItsLine(visit, SendPage.Review, "the second one still waits")
            assertEquals(second, wallet.guard)
            assertTrue("unconfirmed_repost" in tags(), "its ways out stay: ${texts()}")
            if (endsBy == "a read") aReadEnds(wallet, listing(SECOND_TX) + listing(FIRST_TX)) else {
                wallet.clock += UNCONFIRMED_CLEAR_OFFER_SECONDS
                tap("unconfirmed_clear")
                tap("unconfirmed_clear_confirm")
            }
            showsTheSlipOf(paid(FIRST_TX), visit, "once $endsBy settled the second one")
        }
    }

    // A read that ends right after the nodes answered that they do not know the cleared payment, and before the new one goes. So the new one does not.

    @Test
    fun theSamePaymentAgainOpensTheSlipOfTheFirstOneOnceWhenAReadFindsThatRightAfterTheQuestion(): Unit = runBlocking {
        for (again in listOf(SECOND_TX, FIRST_TX)) for (samePage in listOf(true, false)) postedHere(if (samePage) listOf(PayingPhoneWallet()) else oneKeyPayers()) { visit ->
            val wallet = visit.wallet
            val where = "$wallet, signed again as ${again.txid.take(6)} on ${if (samePage) "the same" else "a new"} page"
            clears()
            val post = if (samePage) {
                wallet.signsNext(again)
                untilQuoted()
                "cta_s5_sign"
            } else {
                visit.at = SendPage.Send
                settle()
                goesToThePost(wallet, visit, again)
            }
            val page = visit.at
            wallet.afterTheQuestion { wallet.readEnds(FIRST_TX) }
            tap(post)
            // Another page signed the first one unless both are the same transaction, and a slip says that this page sent what it shows.
            val opens = samePage || again === FIRST_TX
            until(if (opens) "slip_to" else "payment_found_out")
            for (read in listOf("", ", read again")) {
                if (opens) showsTheSlipOf(paid(FIRST_TX), visit, where + read) else {
                    staysWithItsLine(visit, page, where + read)
                    saysOnlyThatItIsOut(where + read)
                }
                assertEquals(paid(FIRST_TX) to listOf(FIRST_TX.txid), wallet.sent to wallet.posted, where + read)
                aReadEnds(wallet)
            }
        }
    }

    @Test
    fun anotherPaymentThatAReadStopsRightAfterTheQuestionOpensNoSlipAndTheNextTryOpensItsOwn(): Unit = runBlocking {
        for ((payee, sats) in listOf(ADDRESS to PAID_SATS, PAYEE to PAID_SATS + 1)) for (wallet in everyPayer()) {
            val where = "$wallet, $sats to ${payee.takeLast(4)}"
            val visit = SendVisit(wallet, SendPage.Send)
            Screen { SendPages(visit) }.run {
                settle()
                wallet.clock = PRESSED - 86_400
                pays(visit, CANCEL_TX, ADDRESS, 50_000L)
                until("slip_to")
                settle()
                val before = wallet.sent
                visit.sendsAgain()
                settle()
                wallet.clock = PRESSED
                wallet.answer = POST_UNKNOWN
                pays(visit, FIRST_TX)
                until(if (wallet is PayingVault) "m8_error" else "unconfirmed_repost")
                settle()
                wallet.answer = POST_OUT
                wallet.clock += 600
                assertEquals(ClearAnswer.Cleared, wallet.clearGuard(), where)

                visit.sendsAgain()
                wallet.fills(payee, sats)
                settle()
                val post = goesToThePost(wallet, visit)
                val page = visit.at
                wallet.afterTheQuestion { wallet.readEnds(FIRST_TX) }
                tap(post)
                until("payment_found_typed")
                for (read in listOf("", ", read again")) {
                    settle()
                    assertEquals(1 to page, visit.opened to visit.at, where + read)
                    assertEquals(listOf(outLine("ส่งรายการเดิมออกไปแล้ว", FIRST_TX.txid)), saysWhereItWent(), "$where$read: ${texts()}")
                    assertEquals(typedNotSent, text("payment_found_typed"), where + read)
                    assertEquals(before.takeUnless { wallet is PayingVault }, wallet.sent, "$where$read: the last one out")
                    assertEquals(listOf(CANCEL_TX.txid, FIRST_TX.txid), wallet.posted, where + read)
                    aReadEnds(wallet)
                }

                visit.sendsAgain()
                settle()
                wallet.clock += 60
                pays(visit, SECOND_TX, payee, sats)
                until("slip_to")
                settle()
                assertEquals(listOf(groupedLines(payee, 6), amountText(sats, BtcUnit.Btc)), slipSays().subList(1, 3), "$where: the next try")
                assertEquals(formatThaiDateTime(PRESSED + 660), text("slip_date"), "$where: the next try")
                assertEquals(2 to SECOND_TX.txid, visit.opened to wallet.sent?.txid, "$where: the next try")
                close()
            }
        }
    }

    // The review keeps the signatures over the clear, so its button posts the very bytes that a read then finds.
    @Test
    fun aSeveralKeyReviewOpensOneSlipWithTheFirstTimeWhenAReadFindsTheClearedBytesAsTheyWouldGoAgain(): Unit = runBlocking {
        val wallet = PayingVault()
        val visit = SendVisit(wallet, SendPage.Send)
        Screen { SendPages(visit) }.run {
            settle()
            wallet.clock = PRESSED
            wallet.answer = POST_UNKNOWN
            pays(visit, FIRST_TX)
            until("m8_error")
            settle()
            wallet.clock += 600
            wallet.answer = POST_OUT
            assertEquals(ClearAnswer.Cleared, wallet.clearGuard())
            settle()
            assertTrue(takesATap("cta_m8_send"), "the signatures are kept: ${texts()}")
            wallet.afterTheQuestion { wallet.readEnds(FIRST_TX) }
            tap("cta_m8_send")
            until("slip_date")
            for (read in listOf("found", "read again")) {
                settle()
                assertEquals(1 to SendPage.Slip, visit.opened to visit.at, read)
                assertEquals(listOf(wallet.vault.name, groupedLines(PAYEE, 6), "0.0010 BTC", "1,608 sat · 8 sat/vB", formatThaiDateTime(PRESSED)), slipSays(), read)
                assertEquals(listOf(FIRST_TX.txid), wallet.posted, "$read: posted once")
                aReadEnds(wallet)
            }
            close()
        }
    }

    // The bytes that were held back still wait, so only a read of their own payment opens a slip here.
    @Test
    fun aRepostOrAFeeBumpThatAFoundPaymentHoldsBackOpensNoSlipUntilItsOwnPaymentIsFound(): Unit = runBlocking {
        for (bump in listOf(false, true)) for (wallet in if (bump) listOf(PayingPhoneWallet()) else oneKeyPayers()) {
            val where = "$wallet, ${if (bump) "a fee bump" else "a repost"}"
            wallet.clock = PRESSED - 86_400
            wallet.paysUnknown(payee = ADDRESS)
            wallet.clock = PRESSED
            assertEquals(ClearAnswer.Cleared, wallet.clearGuard(), where)
            val visit = SendVisit(wallet, SendPage.Send)
            Screen { SendPages(visit) }.run {
                settle()
                wallet.answer = POST_UNKNOWN
                pays(visit, SECOND_TX)
                until("unconfirmed_repost")
                settle()
                if (bump) refusesTheBytes(wallet) else wallet.answer = POST_OUT
                val page = visit.at
                val posted = wallet.posted
                if (bump) {
                    tap("unconfirmed_bump")
                    until("replacement_confirm")
                }
                wallet.afterTheQuestion { wallet.readEnds(FIRST_TX) }
                tap(if (bump) "replacement_confirm" else "unconfirmed_repost")
                val stopped = if (bump) "replacement_cleared" else "unconfirmed_repost_stopped"
                until(stopped)
                settle()
                assertEquals(clearedIsOut to txidLine("txid", FIRST_TX.txid).joinToString("\n"), text(stopped) to outLineAt("${stopped}_txid"), where)
                assertEquals(0 to page, visit.opened to visit.at, where)
                assertEquals(null to posted, wallet.sent to wallet.posted, where)

                aReadEnds(wallet, listing(SECOND_TX) + listing(FIRST_TX))
                showsTheSlipOf(paid(SECOND_TX), visit, "$where, found")

                // The next payment is told of the first one once, and then goes.
                visit.sendsAgain()
                settle()
                pays(visit, CANCEL_TX, ADDRESS, 55_000L)
                until("payment_found_typed")
                settle()
                assertEquals(listOf(outLine("ส่งรายการเดิมออกไปแล้ว", FIRST_TX.txid)), saysWhereItWent(), "$where, the next payment")
                assertEquals(1 to paid(SECOND_TX), visit.opened to wallet.sent, "$where, the next payment")
                visit.sendsAgain()
                settle()
                pays(visit, CANCEL_TX, ADDRESS, 55_000L)
                showsTheSlipOf(paid(CANCEL_TX, ADDRESS, 55_000L), visit, "$where, the one after it", slips = 2)
                close()
            }
        }
    }

    // One visit of Review signed the payment twice. The page has the slip of the first at hand while the second one waits.
    @Test
    fun theFirstOfTwoPaymentsOfOneVisitOpensItsSlipOnceTheSecondIsClearedAndStopsNoLaterPayment(): Unit = runBlocking {
        for (heldBy in listOf("the nodes", "a read after the question")) postedHere(listOf(PayingPhoneWallet())) { visit ->
            val wallet = visit.wallet
            val where = "held back by $heldBy"
            clears()
            wallet.signsNext(SECOND_TX)
            wallet.answer = POST_UNKNOWN
            untilQuoted()
            tap("cta_s5_sign")
            until("unconfirmed_repost")
            settle()
            if (heldBy == "the nodes") wallet.knows = { if (it == FIRST_TX.txid) TxSeen.UNCONFIRMED else TxSeen.NOT_KNOWN } else wallet.afterTheQuestion { wallet.readEnds(FIRST_TX) }
            tap("unconfirmed_repost")
            until("unconfirmed_repost_stopped")
            settle()
            assertEquals(0, visit.opened, where)
            aReadEnds(wallet)
            staysWithItsLine(visit, SendPage.Review, "$where, and the second one waits")
            assertEquals(SECOND_TX.txid, assertIs<UnconfirmedSend>(wallet.guard).txid, where)

            wallet.clock += UNCONFIRMED_CLEAR_OFFER_SECONDS
            clears()
            showsTheSlipOf(paid(FIRST_TX), visit, where)

            // Told of the first one, the user pays again, and the nodes are asked about the second alone.
            wallet.answer = POST_OUT
            val asked = wallet.asked.size
            visit.sendsAgain()
            settle()
            pays(visit, CANCEL_TX, ADDRESS, 55_000L)
            showsTheSlipOf(paid(CANCEL_TX, ADDRESS, 55_000L, at = wallet.clock), visit, "$where, the next payment", slips = 2)
            assertEquals(listOf(SECOND_TX.txid), wallet.asked.drop(asked), where)
            assertEquals(listOf(FIRST_TX.txid, SECOND_TX.txid, CANCEL_TX.txid), wallet.posted, where)
        }
    }

    // The app's own navigation. No wallet of it sent anything in this run, so a slip that asked its wallet as it draws would show none of this.
    @Test
    fun everySlipOfTheAppDrawsThePaymentOnItsStop(): Unit = runBlocking {
        val phone = Phone()
        phone.wallets.at(Place.FIRST).session.restoreFromWords(PUBLIC_WORDS_24)
        phone.wallets.at(Place.FIRST).session.endFirstSetup()
        phone.book.sync()
        val wallet = phoneWallet()
        phone.book.edit { it.copy(singleSigs = listOf(wallet), lastSingleSigNumber = 1, hardware = listOf(PUBLIC_JADE_WALLET), lastHardwareNumber = 1) }
        val sent = paid(FIRST_TX)
        val ofPhone = { route: MovieRoute -> Stop(route, Place.FIRST, singleSig = wallet.id, sent = sent) }
        for ((stop, name) in listOf(ofPhone(MovieRoute.S6SentSlip) to wallet.name, Stop(MovieRoute.HardwareSent, Place.FIRST, hardware = PUBLIC_JADE_WALLET.id, sent = sent) to PUBLIC_JADE_WALLET.name)) {
            Screen(phone, stop).run {
                until("slip_to")
                settle()
                val words = slipSays()
                // The app asks for a price, so the baht may stand beside the amount and in place of the fee's sats.
                assertEquals(listOf(name, groupedLines(PAYEE, 6), formatThaiDateTime(PRESSED)), listOf(words[0], words[1], words[4]), "${stop.route}")
                assertTrue(words[2].startsWith("0.0010 BTC") && words[3].endsWith(" · 8 sat/vB"), "${stop.route}: $words")
                close()
            }
        }
        for (route in listOf(MovieRoute.S6Sent, MovieRoute.S6SentBlock, MovieRoute.S6SentPoster)) Screen(phone, ofPhone(route)).run {
            until("s6_txid")
            assertEquals("txid · $SIGNED_TXID", text("s6_txid"), "$route")
            close()
        }
    }

    // Each of these leaves the page with its own line, and a read that lists the payment afterwards moves nothing.
    @Test
    fun anAnsweredRetryBumpOrCancelKeepsThePageAlsoWhenAReadListsItLater(): Unit = runBlocking {
        postedHere { visit ->
            val page = visit.at
            tap("unconfirmed_repost")
            until("unconfirmed_repost_out")
            aReadEnds(visit.wallet)
            staysWithItsLine(visit, page, "${visit.wallet}, the retry", "unconfirmed_repost_out")
        }
        refusedHere { visit, wallet ->
            wallet.answer = POST_OUT
            tap("unconfirmed_bump")
            val at = wallet.clock
            tap("replacement_confirm")
            until("replacement_out")
            wallet.clock += 600
            for (tx in listOf(BUMP_TX, FIRST_TX)) aReadEnds(wallet, listing(tx))
            staysWithItsLine(visit, SendPage.Review, "the bump", "replacement_out")
            assertEquals(paid(BUMP_TX, feeSats = 2_115, rateSatVb = null, at = at), wallet.sent)
        }
    }

    // The user cleared the first payment and paid it again, so both are out. The slip on the screen is of the second one.
    @Test
    fun anOpenSlipNeverChangesWhenAReadFindsAnOlderPayment(): Unit = runBlocking {
        for (wallet in oneKeyWallets()) for (underAnotherPage in listOf(false, true)) {
            val where = "$wallet, under another page: $underAnotherPage"
            wallet.opensSend()
            wallet.listed = emptyList()
            wallet.clock = PRESSED - 86_400
            wallet.paysUnknown(payee = PAYEE)
            assertEquals(ClearAnswer.Cleared, wallet.clearGuard(), where)
            val visit = SendVisit(wallet, SendPage.Send)
            Screen { SendPages(visit) }.run {
                settle()
                wallet.clock = PRESSED
                pays(visit, SECOND_TX, tier = FeeTier.Fast)
                val second = paid(SECOND_TX, feeSats = 2_115, rateSatVb = 15)
                showsTheSlipOf(second, visit, where)
                if (underAnotherPage) visit.covered = true
                aReadEnds(wallet) { if ("slip_to" in tags()) assertEquals(wallet.slipOf(second), slipSays(), where) }
                visit.covered = false
                assertEquals(FIRST_TX.txid, wallet.sent?.txid, "$where: the wallet's last one is the older now")
                showsTheSlipOf(second, visit, "$where, after the read")
                close()
            }
        }
    }

    // The same as [anOpenSlipNeverChangesWhenAReadFindsAnOlderPayment] of a several-key wallet, whose form asks for what the older one asked for.
    @Test
    fun anOpenSlipOfASeveralKeyWalletNeverChangesWhenAReadFindsAnOlderPayment(): Unit = runBlocking {
        val wallet = PayingVault().paysUnknown(payee = PAYEE)
        assertEquals(ClearAnswer.Cleared, wallet.clearGuard())
        wallet.fills(PAYEE)
        wallet.form.chooseTier(FeeTier.Fast)
        assertTrue(wallet.signs(SECOND_TX) && wallet.posts())
        Screen { SendPages(SendVisit(wallet, SendPage.Slip)) }.run {
            until("slip_to")
            settle()
            val before = slipSays()
            assertTrue("15 sat/vB" in before[3], "$before")
            aReadEnds(wallet) { if ("slip_to" in tags()) assertEquals(before, slipSays()) }
            settle()
            assertEquals(FIRST_TX.txid, wallet.form.found?.txid, "the form lost the older one")
            assertEquals(before, slipSays(), "after the read")
            close()
        }
    }

    // Only the debug catalog opens a slip with nothing sent.
    @Test
    fun everySlipOpensWithNothingSent(): Unit = runBlocking {
        val quotes = QuoteCache({ null }, { 0L })
        val node = NodeSettings(null, KeyNetwork.TEST, use = {}).current
        for (variant in listOf("slip", "default", "block", "poster")) Screen { S6SentScreen(null, quotes, "กระเป๋า", variant, node, KeyNetwork.TEST, {}, {}, {}) }.run {
            settle()
            assertTrue("screen_send/s6_$variant" in tags(), "$variant: ${tags()}")
            assertTrue("cta_s6_home" in tags() || variant != "slip", "$variant: ${tags()}")
            close()
        }
        Screen { SentSlip("screen_hw/sent", null, "กระเป๋า", node, KeyNetwork.TEST, quotes, {}, {}) }.run {
            settle()
            assertTrue("screen_hw/sent" in tags())
            assertFalse("slip_date" in tags(), "no time of a payment that was never sent")
            assertEquals("0 บาท", text("slip_fee"), "the fee alone, with no rate")
            close()
        }
    }

    // The page still says กำลังส่ง when the read ends. The post's own answer, lost, then opens the slip.
    @Test
    fun aReadThatFindsThePaymentWhileItsPostWaitsLeadsToTheSlipWithNoFailureOnTheWay(): Unit = runBlocking {
        for ((wallet, page, send) in listOf(
            Triple(PayingPhoneWallet(), SendPage.Review, "cta_s5_sign"),
            Triple(PayingDeviceWallet(), SendPage.Sign, "cta_hw_send"),
            Triple(PayingVault(), SendPage.Review, "cta_m8_send"),
        )) {
            val atNode = CompletableDeferred<Unit>()
            val answer = CompletableDeferred<Unit>()
            wallet.fills(PAYEE)
            if (wallet !is PayingPhoneWallet) assertTrue(wallet.signs(), "$wallet")
            wallet.answer = { txid ->
                atNode.complete(Unit)
                runBlocking { answer.awaitSoon() }
                POST_UNKNOWN(txid)
            }
            val visit = SendVisit(wallet, page)
            Screen { SendPages(visit) }.run {
                if (wallet is PayingPhoneWallet) untilQuoted() else settle()
                tap(send)
                atNode.awaitSoon()
                aReadEnds(wallet) {
                    assertFalse(takesATap(send), "$wallet: ${tags()}")
                    assertFalse("error" in tags(), "$wallet: ${texts()}")
                    if ("payment_found_out" in tags()) saysOnlyThatItIsOut("$wallet")
                    if ("send_amount" in tags()) assertTrue(text("send_amount").startsWith("0.0010"), "$wallet: ${text("send_amount")}")
                }
                answer.complete(Unit)
                until("slip_to")
                settle()
                assertEquals(PAYEE, text("slip_to").filterNot { it.isWhitespace() }, "$wallet")
                assertTrue(text("send_amount").startsWith("0.0010"), "$wallet")
                assertEquals(listOf(SIGNED_TXID), wallet.posted, "$wallet")
                close()
            }
        }
    }

    // Every way into 5.1 makes a new send. The read that finds the payment tells only the one that posted it.
    @Test
    fun aNewSeveralKeySendSaysThatTheLastPaymentIsOutAndNeverOffersItAgain(): Unit = runBlocking {
        val wallet = PayingVault()
        wallet.paysUnknown(payee = PAYEE)
        wallet.opensSend()
        val visit = SendVisit(wallet, SendPage.Send)
        Screen { SendPages(visit) }.run {
            until("unconfirmed_repost")
            type("s4_address", PAYEE)
            type("s4_amount", "0.001")
            settle()
            assertFalse(takesATap("cta_m1_review"), "before the read")
            aReadEnds(wallet) { }
            if ("unconfirmed_repost" in tags()) {
                tap("unconfirmed_repost")
                settle()
            }
            assertFalse(takesATap("cta_m1_review"), "the form still holds the payment that is out: ${texts()}")
            assertTrue("payment_found_out" in tags(), "nothing says where it went: ${texts()}")
            close()
        }
    }

    // The app was closed with the payment unknown, and the user typed it again. No send of this run is there to be told that a read found it.
    @Test
    fun aRepostOfAnEarlierRunsPaymentThatAReadFindsMeanwhileSaysThatItIsOutAndNeverOffersItAgain(): Unit = runBlocking {
        val left = mutableListOf<String>()
        for ((name, answer) in listOf("out" to POST_OUT, "unknown" to POST_UNKNOWN)) for (kind in everyPayer().indices) {
            val file = everyPayer()[kind].paysUnknown(payee = PAYEE).file
            val payments = PendingPayments(file)
            val wallet = listOf(PayingPhoneWallet(file, payments), PayingDeviceWallet(file, payments), PayingVault(file, payments))[kind]
            wallet.reads()
            wallet.opensSend()
            wallet.fills(PAYEE)
            wallet.answer = { txid ->
                wallet.listed = listing(FIRST_TX)
                wallet.reads()
                answer(txid)
            }
            Screen { SendPages(SendVisit(wallet, SendPage.Send)) }.run {
                until("unconfirmed_repost")
                tap("unconfirmed_repost")
                var frames = 0
                while (wallet.guard != null && frames++ < 200) frame()
                settle()
                val review = if (wallet is PayingVault) "cta_m1_review" else "cta_s4_review"
                val says = saysWhereItWent()
                if (wallet.guard != null || says.isEmpty() || takesATap(review)) left += "$wallet, answered $name: guard ${wallet.guard != null}, says $says, form ${form()}, review takes a tap ${takesATap(review)}"
                close()
            }
        }
        assertEquals(emptyList(), left)
    }

    // The user cleared the guard and signs the payment again. The read that began before the clear ends while the owner sheet is up.
    @Test
    fun aReadThatFindsThePaymentWhileTheOwnerConfirmsItASecondTimeStopsTheSecond(): Unit = runBlocking {
        for (read in ReadIs.entries) unknownAt(SendPage.Review, listOf(PayingPhoneWallet())) { visit ->
            val wallet = visit.wallet
            val owner = CompletableDeferred<Boolean>()
            aReadEnds(wallet, read = read, meanwhile = {
                assertEquals(ClearAnswer.Cleared, wallet.clearGuard())
                visit.confirm = { owner.await() }
                wallet.signsNext(SECOND_TX)
                tap("cta_s5_requote")
                untilQuoted()
                assertTrue(takesATap("cta_s5_sign"), "the user may send again: ${texts()}")
                tap("cta_s5_sign")
            })
            assertTrue("payment_found_out" in tags(), "the read, $read, ended: ${texts()}")
            assertEquals(emptyList(), texts().filter { "กำลังส่ง" in it }, "$read: nothing is being sent")
            var signed = 0
            wallet.onBuild = { signed++ }
            owner.complete(true)
            settle()
            assertEquals(0, signed, "$read: the key signs nothing after the read")
            assertEquals(listOf(SIGNED_TXID), wallet.posted, "$read: paid once")
            saysOnlyThatItIsOut("Review, $read")
            assertEquals(SendPage.Review, visit.at)
        }
    }

    // The same with the second payment on the Jade's screen.
    @Test
    fun aReadThatFindsThePaymentWhileTheJadeShowsItASecondTimeSaysOnlyThatItIsOut(): Unit = runBlocking {
        for (read in ReadIs.entries) unknownAt(SendPage.Review, listOf(PayingDeviceWallet())) { visit ->
            val wallet = visit.wallet as PayingDeviceWallet
            val pressed = CompletableDeferred<Unit>()
            val shown = CompletableDeferred<Unit>()
            wallet.onDevice = {
                shown.complete(Unit)
                pressed.await()
            }
            aReadEnds(wallet, read = read, meanwhile = {
                assertEquals(ClearAnswer.Cleared, wallet.clearGuard())
                wallet.signsNext(SECOND_TX)
                assertTrue(wallet.review())
                settle()
                tap("cta_hw_review_sign")
                while (!shown.isCompleted) frame()
            })
            pressed.complete(Unit)
            settle()
            assertEquals(listOf(SIGNED_TXID), wallet.posted, "$read: paid once")
            assertFalse(takesATap("cta_hw_send"))
            saysOnlyThatItIsOut("Sign, $read")
            assertFalse("hw_sign_failed_line" in tags(), texts().toString())
        }
    }

    // The same with one key of a several-key wallet, which this phone or a device holds.
    @Test
    fun aSeveralKeySignPageSaysOnlyThatThePaymentIsOutOnceAReadFindsIt(): Unit = runBlocking {
        for (read in ReadIs.entries) for (onDevice in listOf(false, true)) {
            val where = "${if (onDevice) "a device" else "this phone"} signs, the read $read"
            unknownAt(SendPage.Send, listOf(PayingVault())) { visit ->
                val wallet = visit.wallet as PayingVault
                val asked = CompletableDeferred<Unit>()
                val answer = CompletableDeferred<Unit>()
                val key: suspend () -> Unit = {
                    asked.complete(Unit)
                    answer.await()
                }
                visit.onDevice = onDevice
                visit.confirm = { true.also { key() } }
                wallet.onDevice = key
                val asks = { tags().filter { it.startsWith("hw_sign") || it.startsWith("cta_m3") } }
                aReadEnds(wallet, read = read, meanwhile = {
                    assertEquals(ClearAnswer.Cleared, wallet.clearGuard())
                    wallet.signsNext(SECOND_TX)
                    assertTrue(wallet.review())
                    visit.at = SendPage.Sign
                    while (!asked.isCompleted) frame()
                }) {
                    assertTrue(asks().isEmpty() == ("payment_found_out" in tags()), "$where: the page asks or says that it is out, never both: ${texts()}")
                }
                saysOnlyThatItIsOut(where)
                answer.complete(Unit)
                settle()
                saysOnlyThatItIsOut("$where, once the key answered")
                assertEquals(emptyList(), asks(), where)
                assertEquals(emptySet(), wallet.send.signedFingerprints, where)
                assertEquals(listOf(SIGNED_TXID), wallet.posted, where)
            }
        }
    }

    // The same on 5.2 with one signature of the two, and on the several-key Review with both. The page has no payment left then, and says why.
    @Test
    fun collectAndTheSeveralKeyReviewSayOnlyThatThePaymentIsOutOnceAReadTakesWhatWasSigned(): Unit = runBlocking {
        for ((page, signed) in listOf(SendPage.Collect to 1, SendPage.Review to 2)) unknownAt(SendPage.Send, listOf(PayingVault())) { visit ->
            val wallet = visit.wallet as PayingVault
            aReadEnds(wallet, meanwhile = {
                assertEquals(ClearAnswer.Cleared, wallet.clearGuard())
                wallet.signsNext(SECOND_TX)
                assertTrue(wallet.review())
                for (key in 0 until signed) assertTrue(wallet.send.sign(wallet.words(key)) { true }, "$page, key $key")
                visit.at = page
                settle()
                assertEquals(emptyList(), saysWhereItWent(), "$page: before the read")
            })
            saysOnlyThatItIsOut("$page")
            assertEquals(emptyList(), texts().filter { "กลับไปหน้าก่อน" in it }, "$page")
            assertEquals(emptySet(), wallet.send.signedFingerprints, "$page")
            assertEquals(listOf(SIGNED_TXID), wallet.posted, "$page")
        }
    }

    // The card of a signed cancel is open when the read ends, or the user has tapped its confirm and the file still names the payment.
    @Test
    fun aCancelWhosePaymentAReadFindsFirstIsNeverPostedAndReviewSaysOnlyThatThePaymentIsOut(): Unit = runBlocking {
        for (tapped in listOf(false, true)) unknownAt(SendPage.Review, listOf(PayingPhoneWallet())) { visit ->
            val wallet = visit.wallet as PayingPhoneWallet
            tap("unconfirmed_cancel")
            until("replacement_confirm")
            if (tapped) {
                wallet.onClock = {
                    wallet.listed = listing(FIRST_TX)
                    wallet.reads()
                }
                tap("replacement_confirm")
                settle()
            } else {
                aReadEnds(wallet)
            }
            val where = "tapped $tapped"
            saysOnlyThatItIsOut(where)
            assertFalse("replacement_card" in tags(), where)
            assertFalse(tags().any { it.startsWith("replacement_") }, "$where: ${tags()}")
            assertFalse(takesATap("cta_s5_sign"), where)
            assertEquals(listOf(SIGNED_TXID), wallet.posted, "$where: the cancel stays on the phone")
        }
    }

    /** The wallet of [before]'s kind and guard file in the app's next run, on Send with nothing typed. */
    private suspend fun inTheNextRun(before: PayingWallet, check: suspend Screen.(SendVisit) -> Unit) {
        val wallet = when (before) {
            is PayingPhoneWallet -> PayingPhoneWallet(before.file)
            is PayingDeviceWallet -> PayingDeviceWallet(before.file)
            else -> PayingVault(before.file)
        }
        wallet.opensSend()
        val visit = SendVisit(wallet, SendPage.Send)
        Screen { SendPages(visit) }.run {
            until("unconfirmed_repost")
            check(visit)
            close()
        }
    }

    /** The lines on the page that say where a payment went, each an [outLine]. */
    private fun Screen.saysWhereItWent(): List<String> =
        texts().windowed(3, partialWindows = true).filter { "txid" in it[0] && "แล้ว" in it[0] }.map { it.joinToString("\n") }

    // The app was closed with the payment unknown, so this run cannot know that the user typed the same one again under the panel. It says that the
    // earlier one is out and keeps what is typed. A several-key wallet's 5.1 keeps its panel, whose repost then says the same.
    @Test
    fun sendSaysThatAPaymentOfAnEarlierRunIsOutOnceAReadFindsItAndKeepsWhatIsTyped(): Unit = runBlocking {
        for (before in everyPayer()) inTheNextRun(before.paysUnknown(payee = PAYEE)) { visit ->
            val review = if (before is PayingVault) "cta_m1_review" else "cta_s4_review"
            type("s4_address", PAYEE)
            type("s4_amount", "0.001")
            settle()
            assertFalse(takesATap(review), "$before: before the read")
            aReadEnds(visit.wallet) {
                assertTrue("send_issue" in tags() || saysWhereItWent().isNotEmpty(), "$before: neither the panel nor where the payment went: ${texts()}")
            }
            if (before is PayingVault) {
                assertFalse(takesATap(review), "$before: its panel still stops a payment")
                tap("unconfirmed_repost")
                settle()
                assertEquals(emptyList(), visit.wallet.posted, "$before: nothing goes to the node")
            } else {
                assertEquals(listOf(PAYEE, "0.001"), form(), "$before: what is typed")
            }
            assertEquals(listOf(outLine("ส่งรายการเดิมออกไปแล้ว", SIGNED_TXID)), saysWhereItWent(), "$before")
            assertFalse("send_issue" in tags(), "$before: ${texts()}")
        }
    }

    // The last run ended with a cancel that got no answer. Either transaction of the two may be the one in a block.
    @Test
    fun sendNamesWhicheverOfAnEarlierRunsPaymentAndItsCancelABlockHolds(): Unit = runBlocking {
        for ((held, line) in listOf(CANCEL_TX to "ยกเลิกรายการนี้แล้ว", FIRST_TX to "ส่งรายการเดิมออกไปแล้ว")) {
            val before = PayingPhoneWallet().paysUnknown(payee = PAYEE) as PayingPhoneWallet
            before.answer = POST_UNKNOWN
            assertTrue(before.chain.prepareReplacementNow(Replacement.Cancel, 20))
            assertEquals(Repost.Unknown, before.chain.postReplacementNow())
            inTheNextRun(before) { visit ->
                type("s4_address", PAYEE)
                type("s4_amount", "0.001")
                aReadEnds(visit.wallet, listing(held, confirmations = 1u))
                assertEquals(listOf(outLine(line, held.txid)), saysWhereItWent())
                assertEquals(listOf(PAYEE, "0.001"), form(), "$line: what is typed")
            }
        }
    }

    // The user typed another payment under the panel. The read frees Send for it and says where the first one went.
    @Test
    fun sendSaysThatThePaymentIsOutOnceAReadFindsItAndKeepsAnotherOneTypedMeanwhile(): Unit = runBlocking {
        unknownAt(SendPage.Send, everyPayer()) { visit ->
            val wallet = visit.wallet
            val review = if (wallet is PayingVault) "cta_m1_review" else "cta_s4_review"
            type("s4_amount", "0.002")
            settle()
            assertFalse(takesATap(review), "$wallet: before the read")
            aReadEnds(wallet) {
                assertTrue(("send_issue" in tags()) != saysWhereItWent().isNotEmpty(), "$wallet: the panel, then where the payment went: ${texts()}")
            }
            assertEquals(listOf(outLine("ส่งรายการเดิมออกไปแล้ว", SIGNED_TXID)), saysWhereItWent(), "$wallet")
            assertEquals(listOf(PAYEE, "0.002"), form(), "$wallet: what is typed")
            assertTrue(takesATap(review), "$wallet: ${texts()}")
        }
    }

    // The user cleared the guard and typed another payment before the read listed the first one, so no panel goes as the line comes.
    @Test
    fun aSeveralKeySendSaysThatAClearedPaymentIsOutOnceAReadFindsItAndKeepsAnotherOneTypedMeanwhile(): Unit = runBlocking {
        unknownAt(SendPage.Send, listOf(PayingVault())) { visit ->
            val wallet = visit.wallet
            assertEquals(ClearAnswer.Cleared, wallet.clearGuard())
            settle()
            assertFalse("send_issue" in tags(), "the panel")
            type("s4_amount", "0.002")
            settle()
            assertEquals(emptyList(), saysWhereItWent(), "before the read")
            aReadEnds(wallet)
            assertEquals(listOf(outLine("ส่งรายการเดิมออกไปแล้ว", SIGNED_TXID)), saysWhereItWent())
            assertEquals(listOf(PAYEE, "0.002"), form(), "what is typed")
            assertTrue(takesATap("cta_m1_review"), texts().toString())
        }
    }

    // The user left for Home and opened Send anew while a slow read of the wallet loads. The clear is the last thing that changes the panel, and the
    // read then finds a payment that nothing on the page holds, so only the read itself can bring the line. No step touches the form after it.
    @Test
    fun aOneKeySendSaysThatAClearedPaymentIsOutOnceAReadFindsItAndKeepsAnotherOneTypedMeanwhile(): Unit = runBlocking {
        for (wallet in oneKeyPayers()) {
            wallet.paysUnknown(payee = PAYEE).opensSend()
            opensSendAndClears(wallet, listing(FIRST_TX), outLine("ส่งรายการเดิมออกไปแล้ว", SIGNED_TXID), "$wallet") { visit ->
                type("s4_amount", "0.001")
                settle()
                wallet.signsNext(SECOND_TX)
                tap("cta_s4_review")
                untilQuoted()
                if (wallet is PayingPhoneWallet) tap("cta_s5_sign") else {
                    tap("cta_hw_review_sign")
                    settle()
                    tap("cta_hw_send")
                }
                until("payment_found_out")
                settle()
                saysOnlyThatItIsOut("$wallet, ${visit.at}")
                visit.at = SendPage.Send
                settle()
                saysOnlyThatItIsOut("$wallet, Send again")
                assertEquals(listOf(SIGNED_TXID), wallet.posted, "$wallet")
            }
        }
    }

    // The same with the cancel of a payment, which counts once a block holds it, and with the payment that came before its cancel.
    @Test
    fun aOneKeySendNamesWhicheverOfAClearedPaymentAndItsCancelABlockHoldsAndKeepsAnotherOneTypedMeanwhile(): Unit = runBlocking {
        for ((held, line) in listOf(CANCEL_TX to "ยกเลิกรายการนี้แล้ว", FIRST_TX to "ส่งรายการเดิมออกไปแล้ว")) {
            val wallet = PayingPhoneWallet().paysUnknown(payee = PAYEE) as PayingPhoneWallet
            wallet.answer = POST_UNKNOWN
            assertTrue(wallet.chain.prepareReplacementNow(Replacement.Cancel, 20))
            assertEquals(Repost.Unknown, wallet.chain.postReplacementNow())
            wallet.opensSend()
            opensSendAndClears(wallet, listing(held, confirmations = 1u), outLine(line, held.txid), line) {}
        }
    }

    /** On Send, opened anew while a read of [wallet] loads, the user clears the guard and types another payment. The read then lists [listed], and the page says [line] and keeps what is typed. */
    private suspend fun opensSendAndClears(wallet: PayingWallet, listed: List<HotTx>, line: String, where: String, check: suspend Screen.(SendVisit) -> Unit) {
        wallet.clock += UNCONFIRMED_CLEAR_OFFER_SECONDS
        val visit = SendVisit(wallet, SendPage.Send)
        Screen { SendPages(visit) }.run {
            until("unconfirmed_clear")
            aReadEnds(wallet, listed, ReadIs.AtItsCoins, meanwhile = {
                tap("unconfirmed_clear")
                tap("unconfirmed_clear_confirm")
                settle()
                assertFalse("send_issue" in tags(), "$where: ${texts()}")
                type("s4_address", PAYEE)
                type("s4_amount", "0.002")
                settle()
                assertEquals(emptyList(), saysWhereItWent(), "$where: before the read")
            })
            assertEquals(listOf(line), saysWhereItWent(), "$where: ${texts()}")
            assertEquals(listOf(PAYEE, "0.002"), form(), "$where: what is typed")
            assertTrue(takesATap("cta_s4_review"), "$where: ${texts()}")
            check(visit)
            close()
        }
    }

    // The user looked the payment up and found none, so nothing on Send may go on saying not to send again, and the same payment goes on from there.
    @Test
    fun sendGoesOnAsBeforeOnceTheUserClearedThePaymentOfUnknownOutcome(): Unit = runBlocking {
        val payers = everyPayer().onEach { it.paysUnknown(payee = PAYEE).clock += UNCONFIRMED_CLEAR_OFFER_SECONDS }
        for (wallet in payers) {
            val visit = SendVisit(wallet, SendPage.Send)
            val screen = Screen { SendPages(visit) }
            screen.goesOnOnceCleared(wallet, visit)
            screen.close()
        }
    }

    private suspend fun Screen.goesOnOnceCleared(wallet: PayingWallet, visit: SendVisit) {
        until("unconfirmed_clear")
        tap("unconfirmed_clear")
        tap("unconfirmed_clear_confirm")
        settle()
        assertEquals(emptyList(), tags().filter { it in saidOfAnUnknownPayment }, "$wallet: ${texts()}")
        assertEquals(emptyList(), texts().filter { "อย่าส่งซ้ำ" in it }, "$wallet")
        assertEquals(emptyList(), saysWhereItWent(), "$wallet: nobody found it")
        assertEquals(listOf(PAYEE, "0.001"), form(), "$wallet: what was typed")
        wallet.signsNext(SECOND_TX)
        if (wallet is PayingVault) {
            tap("cta_m1_review")
            settle()
            assertEquals(SendPage.Collect, visit.at, "$wallet")
            assertEquals(emptyList(), tags().filter { it in saidOfAnUnknownPayment }, "$wallet, 5.2: ${texts()}")
        } else {
            tap("cta_s4_review")
            untilQuoted()
            assertEquals(emptyList(), texts().filter { "อย่าส่งซ้ำ" in it }, "$wallet, Review")
            if (wallet is PayingPhoneWallet) tap("cta_s5_sign") else {
                tap("cta_hw_review_sign")
                settle()
                tap("cta_hw_send")
            }
            settle()
            assertEquals(listOf(SIGNED_TXID, SECOND_TX.txid), wallet.posted, "$wallet: ${texts()}")
            assertEquals(SendPage.Slip, visit.at, "$wallet")
        }
    }

    /** Nodes that hold every question of [wallet] until the test [says] what they answer, or [silent] for no answer. */
    private class SlowNodes(wallet: PayingWallet) {
        private val asked = CompletableDeferred<Unit>()
        private val answered = CompletableDeferred<Unit>()
        private var answer: TxSeen? = null

        init {
            wallet.knows = {
                asked.complete(Unit)
                runBlocking { answered.awaitSoon() }
                checkNotNull(answer) { "no connection" }
            }
        }

        suspend fun areAsked() = asked.awaitSoon()

        fun says(seen: TxSeen) {
            answer = seen
            answered.complete(Unit)
        }

        fun silent() {
            answered.complete(Unit)
        }
    }

    private val notAsked = "ยังถามโหนดไม่ได้ว่ารายการเดิมออกไปแล้วหรือยัง จึงยังส่งใหม่ไม่ได้ ลองอีกครั้ง หรือเปลี่ยนโหนดในหน้าตั้งค่า"
    private val waitsForABlock = "โหนดเห็นรายการเดิมแล้ว รอยืนยันในบล็อก ระหว่างนี้ยังส่งรายการใหม่ไม่ได้ ถ้ารอนานแล้วยังไม่ยืนยัน ลองเปลี่ยนโหนดในหน้าตั้งค่า"
    private val typedNotSent = "รายการที่กรอกไว้ยังไม่ได้ส่ง ถ้าเป็นคนละรายการกับรายการเดิม ให้กรอกแล้วส่งใหม่ได้"

    /** [wallet]'s payment and the cancel of it, both posted with no answer. */
    private fun PayingPhoneWallet.cancelsUnknown() = apply {
        paysUnknown(payee = PAYEE)
        answer = POST_UNKNOWN
        assertTrue(chain.prepareReplacementNow(Replacement.Cancel, 20))
        assertEquals(Repost.Unknown, chain.postReplacementNow())
        answer = POST_OUT
    }

    /** Every guard that only a block settles, with the wallet that shows it: a chain that holds a cancel, and a payment kept for the whole key. */
    private fun waitingForABlock(): List<PayingWallet> {
        val ofTheKey = { fingerprint: String -> FakePlainFile().apply { text = "$fingerprint $SIGNED_TXID 1000 $SIGNED_HEX\n" } }
        return listOf(PayingPhoneWallet().cancelsUnknown()) +
            listOf(PayingPhoneWallet(ofTheKey(TEST_CHECK)), PayingDeviceWallet(ofTheKey(PUBLIC_JADE_WALLET.fingerprint))).onEach {
                it.fills(PAYEE)
                it.reads()
            }
    }

    /** Opens Send of [wallet], which holds a guard, and taps the clear's confirm. [check] runs while the nodes are asked. */
    private suspend fun clearsOnSend(wallet: PayingWallet, check: suspend Screen.(SlowNodes, SendVisit) -> Unit) {
        wallet.clock += UNCONFIRMED_CLEAR_OFFER_SECONDS
        val nodes = SlowNodes(wallet)
        val visit = SendVisit(wallet, SendPage.Send)
        Screen { SendPages(visit) }.run {
            tap("unconfirmed_clear")
            tap("unconfirmed_clear_confirm")
            nodes.areAsked()
            settle()
            check(nodes, visit)
            close()
        }
    }

    /** The buttons and links of the guard's panel that take a tap now. */
    private fun Screen.waysOn(): List<String> = buttons().filter { it.startsWith("unconfirmed_") || it.startsWith("cta_") && it.endsWith("_review") }

    private val holdingGuards: List<() -> List<PayingWallet>> = listOf({ everyPayer().onEach { it.paysUnknown(payee = PAYEE) } }, ::waitingForABlock)

    @Test
    fun whileTheNodesAreAskedTheClearSaysSoAndOnlyItsCancelTakesATap(): Unit = runBlocking {
        for (guards in holdingGuards) for (wallet in guards()) clearsOnSend(wallet) { nodes, _ ->
            val file = wallet.file.text
            assertTrue("กำลังถามโหนด…" in texts(), "$wallet: ${texts()}")
            assertFalse("ยืนยันส่งใหม่" in texts(), "$wallet: ${texts()}")
            assertEquals(listOf("unconfirmed_clear_cancel"), waysOn(), "$wallet")
            val questions = wallet.asked.size
            for (tag in listOf("unconfirmed_clear_confirm", "unconfirmed_repost") + listOf("unconfirmed_cancel").filter { it in tags() }) press(tag)
            settle()
            assertEquals(questions to file, wallet.asked.size to wallet.file.text, "$wallet: a tap on a button that is off")
            nodes.silent()
            settle()
        }
    }

    @Test
    fun aClearThatNoNodeCouldAnswerSaysSoAndLeavesEveryWayOn(): Unit = runBlocking {
        for (guards in holdingGuards) for (wallet in guards()) clearsOnSend(wallet) { nodes, _ ->
            val (file, posted) = wallet.file.text to wallet.posted
            nodes.silent()
            until("unconfirmed_clear_not_asked")
            settle()
            assertEquals(notAsked, text("unconfirmed_clear_not_asked"), "$wallet")
            assertTrue("ยืนยันส่งใหม่" in texts() && "กำลังถามโหนด…" !in texts(), "$wallet: ${texts()}")
            assertEquals(emptyList(), texts().filter { "ไม่ออก" in it && "ตรวจ" !in it }, "$wallet: it never says that the payment is not out")
            assertTrue(waysOn().containsAll(listOf("unconfirmed_repost", "unconfirmed_clear_confirm", "unconfirmed_clear_cancel")), "$wallet: ${waysOn()}")
            assertFalse(waysOn().any { it.endsWith("_review") }, "$wallet: no new payment")
            assertEquals(file to listOf(PAYEE, "0.001"), wallet.file.text to form(), "$wallet")

            tap("unconfirmed_repost")
            settle()
            assertEquals(1, wallet.posted.size - posted.size, "$wallet: the same payment still goes again: ${texts()}")
        }
    }

    @Test
    fun aClearOfAPaymentThatWaitsForItsBlockSaysToWaitWithItsTxid(): Unit = runBlocking {
        for (wallet in waitingForABlock()) clearsOnSend(wallet) { nodes, _ ->
            val file = wallet.file.text
            val known = assertIs<UnconfirmedSend>(wallet.guard).txid
            nodes.says(TxSeen.UNCONFIRMED)
            until("unconfirmed_clear_waits")
            settle()
            assertEquals(waitsForABlock, text("unconfirmed_clear_waits"), "$wallet")
            assertEquals(txidLine("txid", known).joinToString("\n"), outLineAt("unconfirmed_clear_waits_txid"), "$wallet")
            copy("cta_copy_unconfirmed_clear_waits_txid")
            assertEquals(listOf<String?>(known), copied, "$wallet")
            assertEquals(file to listOf(PAYEE, "0.001"), wallet.file.text to form(), "$wallet")
            assertFalse(waysOn().any { it.endsWith("_review") }, "$wallet: no new payment")
            assertTrue(waysOn().containsAll(listOf("unconfirmed_repost", "unconfirmed_clear_confirm")), "$wallet: ${waysOn()}")

            // The next try finds it in a block. This run did not see the form that paid it when it is the whole key's.
            wallet.knows = { if (it == known) TxSeen.IN_BLOCK else TxSeen.NOT_KNOWN }
            tap("unconfirmed_clear_confirm")
            settle()
            val cancelled = (wallet as? PayingPhoneWallet)?.posted.orEmpty().contains(CANCEL_TX.txid)
            val says = if (cancelled) listOf(outLine("ยกเลิกรายการนี้แล้ว", known)) else listOf(outLine("ส่งรายการเดิมออกไปแล้ว", known))
            assertEquals(says, saysWhereItWent(), "$wallet: ${texts()}")
            assertEquals(if (cancelled) null else typedNotSent, texts().find { it == typedNotSent }, "$wallet")
            assertEquals(listOf("", "") to null, form() to wallet.file.text, "$wallet")
        }
    }

    @Test
    fun aClearOfAPaymentThatANodeKnowsEmptiesSendAndSaysWhereItWent(): Unit = runBlocking {
        for (wallet in everyPayer().onEach { it.paysUnknown(payee = PAYEE) }) clearsOnSend(wallet) { nodes, _ ->
            nodes.says(TxSeen.UNCONFIRMED)
            until("payment_found_out")
            settle()
            saysOnlyThatItIsOut("$wallet")
            assertFalse(typedNotSent in texts(), "$wallet: it is what was typed")
            assertEquals(listOf("", "") to null, form() to wallet.file.text, "$wallet")
        }
        // Another payment typed under the panel is known not to be the one that is out, so it stays.
        for (wallet in everyPayer().onEach { it.paysUnknown(payee = PAYEE) }) clearsOnSend(wallet) { nodes, _ ->
            type("s4_amount", "0.002")
            nodes.says(TxSeen.UNCONFIRMED)
            until("unconfirmed_repost_out")
            settle()
            assertEquals(listOf(outLine("ส่งรายการเดิมออกไปแล้ว", SIGNED_TXID)), saysWhereItWent(), "$wallet")
            assertEquals(listOf(PAYEE, "0.002") to null, form() to wallet.file.text, "$wallet")
            assertTrue(waysOn().any { it.endsWith("_review") }, "$wallet: it can go on")
        }
        // An earlier run's payment may be what was typed or not, so the user is told both.
        for (before in everyPayer()) clearsOnSend(before.paysUnknown(payee = PAYEE).nextRun().apply { opensSend(); reads(); fills(PAYEE) }) { nodes, visit ->
            nodes.says(TxSeen.UNCONFIRMED)
            until("payment_found_typed")
            settle()
            assertEquals(listOf(outLine("ส่งรายการเดิมออกไปแล้ว", SIGNED_TXID)), saysWhereItWent(), "$before")
            assertEquals(typedNotSent, text("payment_found_typed"), "$before")
            assertEquals(listOf("", "") to null, form() to visit.wallet.file.text, "$before")
        }
    }

    /** Whatever a node says once the user gave the question up, the page and the phone stay as they were. */
    private suspend fun Screen.nothingChanges(wallet: PayingWallet, nodes: SlowNodes, file: String?) {
        nodes.says(TxSeen.NOT_KNOWN)
        settle()
        assertEquals(file, wallet.file.text, "$wallet")
        assertEquals(FIRST_TX.txid, assertIs<UnconfirmedSend>(wallet.guard, "$wallet").txid)
        if (wallet is PayingVault) assertNull(wallet.send.busy, "the send is free")
        assertEquals(emptyList(), tags().filter { it.startsWith("unconfirmed_clear_") || it.startsWith("payment_found") }, "$wallet: ${texts()}")
        assertTrue(waysOn().containsAll(listOf("unconfirmed_repost", "unconfirmed_clear")), "$wallet: ${waysOn()}")
        assertEquals(listOf(PAYEE, "0.001"), form(), "$wallet")
        tap("unconfirmed_repost")
        settle()
        assertEquals(listOf(FIRST_TX.txid, FIRST_TX.txid), wallet.posted, "$wallet: the retry works again")
        assertEquals(listOf(outLine("ส่งรายการเดิมออกไปแล้ว", SIGNED_TXID)), saysWhereItWent(), "$wallet")
    }

    @Test
    fun closingTheConfirmWhileTheNodesAreAskedClearsNothing(): Unit = runBlocking {
        for (wallet in everyPayer().onEach { it.paysUnknown(payee = PAYEE) }) clearsOnSend(wallet) { nodes, _ ->
            val file = wallet.file.text
            tap("unconfirmed_clear_cancel")
            settle()
            nothingChanges(wallet, nodes, file)
        }
    }

    @Test
    fun leavingSendWhileTheNodesAreAskedClearsNothing(): Unit = runBlocking {
        for (wallet in everyPayer().onEach { it.paysUnknown(payee = PAYEE) }) clearsOnSend(wallet) { nodes, visit ->
            val file = wallet.file.text
            visit.at = if (wallet is PayingVault) SendPage.Collect else SendPage.Review
            settle()
            visit.at = SendPage.Send
            settle()
            nothingChanges(wallet, nodes, file)
        }
    }

    // 5.1 holds Back and รับ while a call runs. A clear that asks the nodes is no such call.
    @Test
    fun backAndReceiveOfASeveralKeySendWorkWhileItsClearAsks(): Unit = runBlocking {
        val wallet = PayingVault().paysUnknown(payee = PAYEE) as PayingVault
        wallet.clock += UNCONFIRMED_CLEAR_OFFER_SECONDS
        val nodes = SlowNodes(wallet)
        val left = mutableListOf<String>()
        Screen { VaultSendScreen(wallet.send, QuoteCache({ null }, { 0L }), { true }, {}, { left += "รับ" }, { left += "back" }, {}) }.run {
            tap("unconfirmed_clear")
            tap("unconfirmed_clear_confirm")
            nodes.areAsked()
            settle()
            assertEquals(VaultBusy.Asking, wallet.send.busy)
            tap("switch_receive")
            tap("back")
            assertEquals(listOf("รับ", "back"), left)
            close()
        }
        nodes.says(TxSeen.NOT_KNOWN)
        assertEquals(FIRST_TX.txid, assertIs<UnconfirmedSend>(wallet.guard).txid, "leaving gave the clear up")
        assertTrue(FIRST_TX.hex in wallet.file.text.orEmpty())
    }

    /** Two taps before the next frame, on the clear's confirm and on the retry of the same payment, in both orders. */
    @Test
    fun tapsOnTheClearAndTheRetryInOneFrameNeverDropTheGuardOfAPostThatRuns(): Unit = runBlocking {
        for (clearFirst in listOf(true, false)) for (wallet in everyPayer().onEach { it.paysUnknown(payee = PAYEE) }) {
            val where = "$wallet, the clear first: $clearFirst"
            wallet.clock += UNCONFIRMED_CLEAR_OFFER_SECONDS
            wallet.knows = { TxSeen.NOT_KNOWN }
            val visit = SendVisit(wallet, SendPage.Send)
            Screen { SendPages(visit) }.run {
                tap("unconfirmed_clear")
                settle()
                wallet.answer = { txid ->
                    assertEquals(FIRST_TX.txid, txid, where)
                    assertEquals(txid, assertIs<UnconfirmedSend>(wallet.file.guardOf(wallet.guardKey), "$where: the guard of a post that runs").txid)
                    POST_UNKNOWN(txid)
                }
                val both = listOf("unconfirmed_clear_confirm", "unconfirmed_repost")
                tapTogether(if (clearFirst) both else both.reversed())
                settle()
                settle()
                val cleared = wallet.guard == null
                assertEquals(if (cleared) unseenLine(wallet.guardKey, wallet.clock, FIRST_TX.txid) else text(wallet), wallet.file.text, where)
                assertTrue(wallet.posted.all { it == FIRST_TX.txid }, "$where: only the same payment")
                assertFalse("กำลังถามโหนด…" in texts() || "กำลังส่งรายการเดิม…" in texts(), "$where: nothing hangs: ${texts()}")
                if (!cleared) assertTrue("unconfirmed_repost" in waysOn(), "$where: ${waysOn()}")
                close()
            }
        }
    }

    /** The guard file of [wallet] while it holds the first payment. */
    private fun text(wallet: PayingWallet) = "${wallet.guardKey} ${FIRST_TX.txid} 1000 ${FIRST_TX.hex}\n"

    /** From Send with a payment typed to the page that posts it, signed as [tx], up to its last tap, which this gives. */
    private suspend fun Screen.goesToThePost(wallet: PayingWallet, visit: SendVisit, tx: SignedTx = SECOND_TX): String {
        wallet.signsNext(tx)
        if (wallet is PayingVault) {
            tap("cta_m1_review")
            settle()
            for (key in 0..1) assertTrue(wallet.send.sign(wallet.words(key)) { true })
            visit.at = SendPage.Review
            settle()
            return "cta_m8_send"
        }
        tap("cta_s4_review")
        untilQuoted()
        if (wallet is PayingPhoneWallet) return "cta_s5_sign"
        tap("cta_hw_review_sign")
        settle()
        return "cta_hw_send"
    }

    /** Send of [wallet], whose first payment the user cleared while no node knew it, with another one typed. */
    private suspend fun afterAClear(wallet: PayingWallet, check: suspend Screen.(SendVisit) -> Unit) {
        assertEquals(ClearAnswer.Cleared, wallet.clearGuard(), "$wallet")
        wallet.opensSend()
        wallet.fills(PAYEE, 200_000L)
        val visit = SendVisit(wallet, SendPage.Send)
        Screen { SendPages(visit) }.run {
            settle()
            check(visit)
            close()
        }
    }

    /** What the page that posts says of a payment that [line] stopped. */
    private fun Screen.saysNotSent(wallet: PayingWallet, line: String, where: String) {
        if (wallet is PayingVault) assertEquals(line, text("m8_error"), where) else {
            assertTrue("earlier_payment" in tags(), "$where: ${tags()}")
            assertEquals(listOf("ยังไม่ได้ส่ง", line), texts().filter { it == "ยังไม่ได้ส่ง" || it == line }, "$where: ${texts()}")
        }
        assertEquals(emptyList(), texts().filter { "ไม่สำเร็จ" in it }, "$where: it did not fail")
        assertEquals(emptyList(), saysWhereItWent(), where)
    }

    @Test
    fun aPaymentAfterAClearStopsWithItsReasonAndTheSameTapPostsItOnceTheNodesAnswer(): Unit = runBlocking {
        val waiting = waitingForABlock()
        for (wallet in everyPayer().onEach { it.paysUnknown(payee = PAYEE) } + waiting) afterAClear(wallet) { visit ->
            val before = wallet.posted
            val post = goesToThePost(wallet, visit)
            wallet.knows = { error("no connection") }
            tap(post)
            settle()
            saysNotSent(wallet, notAsked, "$wallet, no answer")
            assertTrue(takesATap(post), "$wallet: the same button tries again")
            if (wallet in waiting) {
                wallet.knows = { TxSeen.UNCONFIRMED }
                tap(post)
                settle()
                saysNotSent(wallet, waitsForABlock, "$wallet, in no block")
                assertTrue(takesATap(post), "$wallet: the same button tries again")
            }
            assertEquals(before, wallet.posted, "$wallet: nothing went")
            wallet.knows = { TxSeen.NOT_KNOWN }
            tap(post)
            settle()
            assertEquals(before + SECOND_TX.txid, wallet.posted, "$wallet: ${texts()}")
            assertEquals(SendPage.Slip, visit.at, "$wallet")
        }
    }

    @Test
    fun aPaymentAfterAClearThatANodeKnowsByNowStopsAndThePageSaysWhereTheFirstOneWent(): Unit = runBlocking {
        for (wallet in everyPayer().onEach { it.paysUnknown(payee = PAYEE) }) afterAClear(wallet) { visit ->
            val post = goesToThePost(wallet, visit)
            wallet.knows = { TxSeen.UNCONFIRMED }
            tap(post)
            until("payment_found_typed")
            settle()
            for (page in listOf(visit.at, SendPage.Send)) {
                visit.at = page
                settle()
                assertEquals(listOf(outLine("ส่งรายการเดิมออกไปแล้ว", SIGNED_TXID)), saysWhereItWent(), "$wallet, $page: ${texts()}")
                assertEquals(typedNotSent, text("payment_found_typed"), "$wallet, $page")
                assertEquals(emptyList(), tags().filter { it in saidOfAnUnknownPayment + "earlier_payment" }, "$wallet, $page: ${texts()}")
                assertFalse(post in tags() && takesATap(post), "$wallet, $page")
            }
            assertEquals(listOf("", "") to null, form() to wallet.file.text, "$wallet")
            assertEquals(listOf(FIRST_TX.txid), wallet.posted, "$wallet: paid once")

            // The user read it, and types the payment anew.
            type("s4_address", PAYEE)
            type("s4_amount", "0.002")
            settle()
            tap(goesToThePost(wallet, visit))
            settle()
            assertEquals(listOf(FIRST_TX.txid, SECOND_TX.txid), wallet.posted, "$wallet: ${texts()}")
        }
    }

    @Test
    fun theSamePaymentAfterAClearThatANodeKnowsByNowReadsAsSent(): Unit = runBlocking {
        for (wallet in everyPayer().onEach { it.paysUnknown(payee = PAYEE) }) {
            assertEquals(ClearAnswer.Cleared, wallet.clearGuard(), "$wallet")
            val visit = SendVisit(wallet, SendPage.Send)
            Screen { SendPages(visit) }.run {
                settle()
                val post = goesToThePost(wallet, visit)
                wallet.knows = { TxSeen.UNCONFIRMED }
                tap(post)
                until("payment_found_out")
                settle()
                saysOnlyThatItIsOut("$wallet, ${visit.at}")
                assertFalse(typedNotSent in texts(), "$wallet: it is what was typed")
                assertEquals(listOf(FIRST_TX.txid), wallet.posted, "$wallet: paid once")
                close()
            }
        }
    }

    private val clearedIsOut = "รายการที่ล้างสถานะไปก่อนหน้านี้ส่งออกไปแล้ว จึงไม่ส่งรายการนี้ซ้ำ ถ้าเป็นคนละรายการ กด \"ตรวจแล้วว่ายังไม่ออก ส่งใหม่ได้\" แล้วส่งใหม่"
    private val clearedNotAsked = "ยังถามโหนดไม่ได้ว่ารายการที่ล้างสถานะไปก่อนหน้านี้ออกไปแล้วหรือยัง จึงยังส่งรายการนี้อีกครั้งไม่ได้ ลองใหม่ หรือเปลี่ยนโหนดในหน้าตั้งค่า"
    private val clearedWaits =
        "โหนดเห็นรายการที่ล้างสถานะไปก่อนหน้านี้แล้ว รอยืนยันในบล็อก ระหว่างนี้ยังส่งรายการนี้อีกครั้งไม่ได้ ถ้ารอนานแล้วยังไม่ยืนยัน ลองเปลี่ยนโหนดในหน้าตั้งค่า"

    /** This wallet's first payment cleared while no node knew it, and a second one, signed as [SECOND_TX], whose post got no answer either. */
    private fun PayingWallet.holdsASecond() = apply {
        paysUnknown(payee = PAYEE)
        assertEquals(ClearAnswer.Cleared, clearGuard(), "$this")
        paysUnknown(SECOND_TX, PAYEE)
        assertEquals(SECOND_TX.txid, assertIs<UnconfirmedSend>(guard, "$this").txid)
    }

    /** The texts that came to the page since [before], in order. */
    private fun Screen.newSince(before: List<String>): List<String> = before.toMutableList().let { old -> texts().filterNot { old.remove(it) } }

    /** What a page shows for a payment held back by the cleared one: its [line] and, when a node knows that one, the whole [txid]. */
    private fun heldBack(line: String, txid: String?) = listOf(line) + if (txid == null) emptyList() else txidLine("txid", txid)

    private val pagesWithARepost: List<() -> SendVisit> = listOf(
        { SendVisit(PayingPhoneWallet(), SendPage.Send) }, { SendVisit(PayingPhoneWallet(), SendPage.Review) },
        { SendVisit(PayingDeviceWallet(), SendPage.Send) }, { SendVisit(PayingDeviceWallet(), SendPage.Sign) },
        { SendVisit(PayingVault(), SendPage.Send) },
    )

    /** Each page that offers the bytes again, under a second payment of unknown outcome beside a first one the user cleared. */
    private suspend fun besideACleared(check: suspend Screen.(SendVisit, String) -> Unit) {
        for (page in pagesWithARepost) {
            val visit = page()
            val wallet = visit.wallet
            val posts = visit.at == SendPage.Sign
            if (!posts) wallet.holdsASecond() else {
                wallet.paysUnknown(payee = PAYEE)
                assertEquals(ClearAnswer.Cleared, wallet.clearGuard())
                wallet.fills(PAYEE)
                assertTrue(wallet.signs(SECOND_TX))
            }
            Screen { SendPages(visit) }.run {
                if (posts) {
                    wallet.answer = POST_UNKNOWN
                    tap("cta_hw_send")
                }
                until("unconfirmed_repost")
                settle()
                wallet.answer = POST_OUT
                assertEquals(listOf(FIRST_TX.txid, SECOND_TX.txid), wallet.posted, "$wallet, ${visit.at}")
                check(visit, "$wallet, ${visit.at}")
                close()
            }
        }
    }

    @Test
    fun aRepostThatAClearedPaymentHoldsBackSaysWhyOnEveryPageAndCopiesItsWholeTxid(): Unit = runBlocking {
        besideACleared { visit, where ->
            val wallet = visit.wallet
            val (before, posted, file) = Triple(texts(), wallet.posted, wallet.file.text)
            val stops = listOf<Triple<(String) -> TxSeen, String, String?>>(
                Triple({ error("no connection") }, clearedNotAsked, null),
                Triple({ TxSeen.UNCONFIRMED }, clearedIsOut, FIRST_TX.txid),
                Triple({ TxSeen.NOT_KNOWN }, clearedIsOut, FIRST_TX.txid), // a node that shows it no more takes nothing back
            )
            for ((says, line, txid) in stops) {
                wallet.knows = says
                tap("unconfirmed_repost")
                settle()
                assertEquals(heldBack(line, txid), newSince(before), "$where: that line and nothing else came")
                assertEquals(line, text("unconfirmed_repost_stopped"), where)
                assertEquals(posted to file, wallet.posted to wallet.file.text, where)
                assertTrue(takesATap("unconfirmed_repost"), "$where: the same button tries again")
            }
            assertEquals(outLineAt("unconfirmed_repost_stopped_txid"), txidLine("txid", FIRST_TX.txid).joinToString("\n"), where)
            copy("cta_copy_unconfirmed_repost_stopped_txid")
            assertEquals(listOf<String?>(FIRST_TX.txid), copied, where)
        }
    }

    // Once the nodes answer, the same tap posts it, and the line that held it back goes with the guard.
    @Test
    fun aRepostHeldBackByAnUnansweredQuestionGoesWithTheSameTapOnceNoNodeKnowsTheClearedPayment(): Unit = runBlocking {
        besideACleared { visit, where ->
            val wallet = visit.wallet
            wallet.knows = { error("no connection") }
            tap("unconfirmed_repost")
            until("unconfirmed_repost_stopped")
            wallet.knows = { TxSeen.NOT_KNOWN }
            tap("unconfirmed_repost")
            settle()
            assertEquals(listOf(FIRST_TX.txid, SECOND_TX.txid, SECOND_TX.txid), wallet.posted, "$where: ${texts()}")
            assertEquals(null, wallet.guard, where)
            assertFalse(texts().any { "ล้างสถานะ" in it }, "$where: ${texts()}")
            assertTrue(visit.at == SendPage.Slip || saysWhereItWent().isNotEmpty(), "$where: ${texts()}")
        }
    }

    // The line tells the user to press a link by its name, so the pages that say it under the repost have that link, once the guard is old enough for it.
    @Test
    fun theLinkThatTheHeldBackLineNamesIsOnThePageByThatName(): Unit = runBlocking {
        besideACleared { visit, where ->
            visit.wallet.knows = { if (it == FIRST_TX.txid) TxSeen.UNCONFIRMED else TxSeen.NOT_KNOWN }
            tap("unconfirmed_repost")
            until("unconfirmed_repost_stopped")
            visit.wallet.clock += UNCONFIRMED_CLEAR_OFFER_SECONDS
            until("unconfirmed_clear")
            assertEquals(clearedIsOut.split('"')[1], spoken("unconfirmed_clear").single(), where)
            assertTrue(takesATap("unconfirmed_clear"), where)
            assertEquals(clearedIsOut, text("unconfirmed_repost_stopped"), "$where: the line is still there beside it")
        }
    }

    // The way on that the line names has to work from the page that says it.
    @Test
    fun theWayOnThatTheHeldBackLineNamesWorksFromTheSamePage(): Unit = runBlocking {
        for (wallet in everyPayer()) clearsOnSend(wallet.holdsASecond()) { nodes, visit ->
            nodes.silent()
            until("unconfirmed_clear_not_asked")
            wallet.knows = { if (it == FIRST_TX.txid) TxSeen.UNCONFIRMED else TxSeen.NOT_KNOWN }
            tap("unconfirmed_repost")
            until("unconfirmed_repost_stopped")
            settle()
            assertEquals(clearedIsOut, text("unconfirmed_repost_stopped"), "$wallet")
            // The repost closes the clear's confirm, unless it ends before a frame.
            if ("unconfirmed_clear_confirm" !in tags()) tap("unconfirmed_clear")
            tap("unconfirmed_clear_confirm")
            settle()
            assertEquals(null, wallet.guard, "$wallet: ${texts()}")
            assertFalse("unconfirmed_repost_stopped" in tags(), "$wallet: ${texts()}")

            // The next payment is told of the first one once, and then goes.
            type("s4_address", PAYEE)
            type("s4_amount", "0.002")
            settle()
            val post = goesToThePost(wallet, visit)
            wallet.signsNext(CANCEL_TX)
            tap(post)
            until("payment_found_typed")
            settle()
            assertEquals(listOf(outLine("ส่งรายการเดิมออกไปแล้ว", FIRST_TX.txid)), saysWhereItWent(), "$wallet: ${texts()}")
            assertEquals(listOf(FIRST_TX.txid, SECOND_TX.txid), wallet.posted, "$wallet")
        }
    }

    /** The node refuses the bytes of [wallet]'s guard, after which a page offers the fee bump. */
    private suspend fun Screen.refusesTheBytes(wallet: PayingWallet) {
        wallet.knows = { TxSeen.NOT_KNOWN }
        wallet.answer = POST_REFUSED
        tap("unconfirmed_repost")
        until("unconfirmed_bump")
        wallet.answer = POST_OUT
        settle()
    }

    @Test
    fun aFeeBumpThatAClearedPaymentHoldsBackSaysWhyOnSendAndReviewAndACancelStillGoes(): Unit = runBlocking {
        for (page in listOf(SendPage.Send, SendPage.Review)) {
            val wallet = PayingPhoneWallet().holdsASecond() as PayingPhoneWallet
            val visit = SendVisit(wallet, page)
            Screen { SendPages(visit) }.run {
                refusesTheBytes(wallet)
                val before = texts()
                for ((says, line, txid) in listOf<Triple<(String) -> TxSeen, String, String?>>(
                    Triple({ error("no connection") }, clearedNotAsked, null),
                    Triple({ TxSeen.IN_BLOCK }, clearedIsOut, FIRST_TX.txid),
                )) {
                    wallet.knows = says
                    tap("unconfirmed_bump")
                    tap("replacement_confirm")
                    until("replacement_cleared")
                    settle()
                    assertEquals(heldBack(line, txid), newSince(before), "$page: that line and nothing else came")
                    assertEquals(line, text("replacement_cleared"), "$page")
                    assertEquals(SECOND_TX.txid, assertIs<UnconfirmedSend>(wallet.guard).txid, "$page")
                }
                copy("cta_copy_replacement_cleared_txid")
                assertEquals(listOf<String?>(FIRST_TX.txid), copied, "$page")
                assertEquals(List(1) { FIRST_TX.txid } + List(2) { SECOND_TX.txid }, wallet.posted, "$page")

                tap("unconfirmed_cancel")
                tap("replacement_confirm")
                until("replacement_out")
                settle()
                assertEquals(CANCEL_TX.txid, wallet.posted.last(), "$page")
                assertFalse(texts().any { it in listOf(clearedIsOut, clearedNotAsked) }, "$page: ${texts()}")
                close()
            }
        }
    }

    // The payment it waits for is one that a block alone settles, so the page says to wait and which one it is.
    @Test
    fun aRepostBesideAClearedCancelChainSaysToWaitWithTheTxidThatTheNodesKnow(): Unit = runBlocking {
        // Cleared at a time still to come, which counts whatever the clock of a page says.
        val unseen = { guardKey: String -> unseenLine(guardKey, 4_000_000_000L, FIRST_TX.txid, CANCEL_TX.txid, cancel = true) }
        val cancelOnly: (KeyNetwork, String) -> TxSeen = { _, txid -> if (txid == CANCEL_TX.txid) TxSeen.UNCONFIRMED else TxSeen.NOT_KNOWN }
        for (case in sendCases(post = { error("$it leaves the phone") }, node = cancelOnly) { "$it ${SECOND_TX.txid} 1000 ${SECOND_TX.hex}\n" + unseen(it) }) {
            Screen(content = case.content).run {
                until("unconfirmed_repost")
                settle()
                val before = texts()
                tap("unconfirmed_repost")
                until("unconfirmed_repost_stopped")
                settle()
                assertEquals(heldBack(clearedWaits, CANCEL_TX.txid), newSince(before), case.name)
                copy("cta_copy_unconfirmed_repost_stopped_txid")
                assertEquals(listOf<String?>(CANCEL_TX.txid), copied, case.name)
                close()
            }
        }
    }

    // 5.2 and the review of a several-key wallet have a line of their own for the last call, and the same bytes go by ส่งธุรกรรม there.
    @Test
    fun theReviewAndCollectOfASeveralKeyWalletSayWhyTheSameBytesAreHeldBackAndKeepTheSignatures(): Unit = runBlocking {
        val wallet = PayingVault().holdsASecond() as PayingVault
        val visit = SendVisit(wallet, SendPage.Review)
        Screen { SendPages(visit) }.run {
            settle()
            for ((says, line, txid) in listOf<Triple<(String) -> TxSeen, String, String?>>(
                Triple({ error("no connection") }, clearedNotAsked, null),
                Triple({ TxSeen.UNCONFIRMED }, clearedIsOut, FIRST_TX.txid),
            )) {
                wallet.knows = says
                tap("cta_m8_send")
                untilSays("m8_error", line)
                settle()
                assertEquals(txid?.let { txidLine("txid", it).joinToString("\n") }, if ("m8_error_txid" in tags()) outLineAt("m8_error_txid") else null, line)
                assertEquals(SendPage.Review to true, visit.at to takesATap("cta_m8_send"), line)
                assertEquals(listOf(FIRST_TX.txid, SECOND_TX.txid), wallet.posted, line)
            }
            copy("cta_copy_m8_error_txid")
            assertEquals(listOf<String?>(FIRST_TX.txid), copied)

            for ((page, tag) in listOf(SendPage.Collect to "m2_error", SendPage.Send to "m1_error")) {
                visit.at = page
                settle()
                assertEquals(clearedIsOut, text(tag), "$page")
                assertEquals(txidLine("txid", FIRST_TX.txid).joinToString("\n"), outLineAt("${tag}_txid"), "$page")
                if (page == SendPage.Collect) assertTrue("เซ็นแล้ว 2 / 2" in texts(), texts().toString())
                copy("cta_copy_${tag}_txid")
            }
            assertEquals(List<String?>(3) { FIRST_TX.txid }, copied)

            // A node that shows the first one no more takes nothing back.
            visit.at = SendPage.Review
            wallet.knows = { TxSeen.NOT_KNOWN }
            settle()
            tap("cta_m8_send")
            settle()
            assertEquals(listOf(FIRST_TX.txid, SECOND_TX.txid), wallet.posted, "it was seen out in this run")
            close()
        }
    }

    // The guard file keeps one cancel mark for a whole chain, so of two cancels of an earlier run only the last is known to be one. A read and a clear
    // say the same of the older one.
    @Test
    fun aReadAndAClearNameTheOlderOfTwoCancelsOfAnEarlierRunInTheSameWords(): Unit = runBlocking {
        fun twoCancels() = PayingPhoneWallet().apply {
            paysUnknown(payee = PAYEE)
            answer = POST_UNKNOWN
            for (tx in listOf(CANCEL_TX, SECOND_TX)) {
                cancel = tx
                assertTrue(chain.prepareReplacementNow(Replacement.Cancel, 20))
                assertEquals(Repost.Unknown, chain.postReplacementNow())
            }
        }
        for ((out, line) in listOf(SECOND_TX to "ยกเลิกรายการนี้แล้ว", CANCEL_TX to "ส่งรายการเดิมออกไปแล้ว", FIRST_TX to "ส่งรายการเดิมออกไปแล้ว")) {
            inTheNextRun(twoCancels()) { visit ->
                aReadEnds(visit.wallet, listing(out, confirmations = 1u))
                assertEquals(listOf(outLine(line, out.txid)), saysWhereItWent(), "a read of ${out.txid}")
            }
            clearsOnSend(twoCancels().nextRun().apply { reads() }) { nodes, visit ->
                nodes.silent()
                until("unconfirmed_clear_not_asked")
                visit.wallet.knows = { if (it == out.txid) TxSeen.IN_BLOCK else TxSeen.NOT_KNOWN }
                tap("unconfirmed_clear_confirm")
                settle()
                assertEquals(listOf(outLine(line, out.txid)), saysWhereItWent(), "a clear of ${out.txid}: ${texts()}")
            }
        }
    }

    // The read listed the first payment while another one was typed, so this form was never told. Typed again and signed, it stops at the post.
    @Test
    fun aPaymentThatAReadListedUnderAnotherOneIsNotPostedAgainAndTheSignPageSaysThatItIsOut(): Unit = runBlocking {
        unknownAt(SendPage.Send, oneKeyPayers()) { visit ->
            val wallet = visit.wallet
            type("s4_amount", "0.002")
            settle()
            aReadEnds(wallet)
            type("s4_amount", "0.001")
            settle()
            wallet.signsNext(SECOND_TX)
            tap("cta_s4_review")
            untilQuoted()
            if (wallet is PayingPhoneWallet) tap("cta_s5_sign") else {
                tap("cta_hw_review_sign")
                tap("cta_hw_send")
            }
            until("payment_found_out")
            settle()
            saysOnlyThatItIsOut("$wallet")
            assertEquals(listOf(SIGNED_TXID), wallet.posted, "$wallet")
            assertTrue(visit.at != SendPage.Slip, "$wallet")
        }
    }

    // The read ends after the tap on the card's confirm and before the file takes the cancel in place of the payment.
    @Test
    fun aCancelOfAnEarlierRunsPaymentThatAReadFindsAtTheTapSaysWhereItWent(): Unit = runBlocking {
        inTheNextRun(PayingPhoneWallet().paysUnknown(payee = PAYEE)) { visit ->
            val wallet = visit.wallet
            type("s4_address", PAYEE)
            type("s4_amount", "0.001")
            tap("unconfirmed_cancel")
            until("replacement_confirm")
            wallet.onClock = {
                wallet.listed = listing(FIRST_TX)
                wallet.reads()
            }
            tap("replacement_confirm")
            settle()
            assertEquals(emptyList(), wallet.posted, "the cancel stays on the phone")
            assertEquals(null, wallet.guard)
            assertEquals(1 to false, saysWhereItWent().size to takesATap("cta_s4_review"), "the lines that say where it went, and whether the form offers it again: ${texts()}")
        }
    }

    @Test
    fun aCancelIsSaidDoneOnlyOnceABlockHoldsItAndNeverAsAPaymentThatWentOut(): Unit = runBlocking {
        unknownAt(SendPage.Review, listOf(PayingPhoneWallet())) { visit ->
            val wallet = visit.wallet as PayingPhoneWallet
            tap("unconfirmed_cancel")
            tap("replacement_confirm")
            until("replacement_out")
            settle()
            aReadEnds(wallet, listing(CANCEL_TX)) {
                assertTrue("replacement_out" in tags(), "a cancel in no block still waits: ${texts()}")
                assertFalse(tags().any { it.startsWith("payment_found") }, "a cancel in no block: ${texts()}")
                assertFalse(takesATap("cta_s5_sign"))
            }
            aReadEnds(wallet, listing(CANCEL_TX, confirmations = 1u)) {
                assertFalse(texts().any { "ส่งออกไปแล้ว" in it }, texts().toString())
                assertFalse(takesATap("cta_s5_sign"))
            }
            assertEquals(outLine("ยกเลิกรายการนี้แล้ว", CANCEL_TX.txid), outLineAt("payment_found_cancelled"))
            assertEquals(emptyList(), tags().filter { it in saidOfAnUnknownPayment }, texts().toString())
            assertEquals("0.0010", text("send_amount"), "the payment it takes back")
        }
    }

    /** A page that says [words] of the transaction [txid] in the line [tag], once [comes] ran on it. */
    private class OutLine(val where: String, val tag: String, val words: String, val txid: String, val page: @Composable () -> Unit, val comes: suspend Screen.() -> Unit)

    /** Every page of every wallet that can say where a payment went, with each of the lines it can say. */
    private suspend fun outLines(): List<OutLine> {
        fun SendVisit.says(tag: String, words: String, txid: String = SIGNED_TXID, comes: suspend Screen.() -> Unit = {}) =
            OutLine("${(wallet as? PayingDeviceWallet)?.chain?.wallet?.kind ?: wallet}, $at, $tag", tag, words, txid, { SendPages(this) }, comes)
        fun PayingWallet.found() = apply {
            listed = listing(FIRST_TX)
            reads()
        }
        fun PayingWallet.foundAt(vararg pages: SendPage) = pages.map { SendVisit(this, it).says("payment_found_out", "รายการนี้ส่งออกไปแล้ว") }
        fun jade() = PayingDeviceWallet()
        fun safe7() = PayingDeviceWallet(wallet = PUBLIC_JADE_WALLET.copy(kind = WalletKind.TREZOR_SAFE7))
        val found = listOf(jade(), safe7()).flatMap { it.paysUnknown(payee = PAYEE).found().foundAt(SendPage.Send, SendPage.Review, SendPage.Sign) } +
            PayingPhoneWallet().paysUnknown(payee = PAYEE).found().foundAt(SendPage.Send, SendPage.Review) +
            PayingVault().paysUnknown(payee = PAYEE).found().foundAt(SendPage.Send, SendPage.Collect)

        // The page that posted the payment keeps what was signed over the line, until it may go to the slip: here its owner has not answered.
        val posted = listOf(jade(), safe7()).map { wallet ->
            wallet.fills(PAYEE)
            assertTrue(wallet.signs(), "$wallet")
            wallet.answer = POST_UNKNOWN
            SendVisit(wallet, SendPage.Sign).apply { confirmRepost = { awaitCancellation() } }.says("payment_found_out", "รายการนี้ส่งออกไปแล้ว") {
                tap("cta_hw_send")
                until("unconfirmed_repost")
                settle()
                tap("unconfirmed_repost")
                wallet.found()
                until("hw_sign_details")
            }
        }

        // The read takes a second payment off a several-key wallet's pages, each of which then has nothing but the line.
        val taken = listOf(SendPage.Collect to false, SendPage.Review to false, SendPage.Sign to false, SendPage.Sign to true).map { (page, onDevice) ->
            val wallet = PayingVault().paysUnknown(payee = PAYEE) as PayingVault
            assertEquals(ClearAnswer.Cleared, wallet.clearGuard())
            wallet.signsNext(SECOND_TX)
            assertTrue(wallet.review())
            for (key in 0..1) if (page == SendPage.Review) assertTrue(wallet.send.sign(wallet.words(key)) { true })
            val visit = SendVisit(wallet, SendPage.Send).apply { this.onDevice = onDevice }
            OutLine("$wallet, $page, device $onDevice, a second payment", "payment_found_out", "รายการนี้ส่งออกไปแล้ว", SIGNED_TXID, { SendPages(visit) }) {
                settle()
                visit.at = page
                wallet.found()
                settle()
                assertEquals(page, visit.at, "the page stays open")
            }
        }

        val reposted = listOf(PayingPhoneWallet() to SendPage.Send, PayingPhoneWallet() to SendPage.Review, jade() to SendPage.Send, PayingVault() to SendPage.Send).map { (wallet, page) ->
            SendVisit(wallet.paysUnknown(payee = PAYEE), page).says("unconfirmed_repost_out", "ส่งรายการเดิมออกไปแล้ว") { tap("unconfirmed_repost") }
        }

        val cancelled = PayingPhoneWallet().paysUnknown(payee = PAYEE) as PayingPhoneWallet
        cancelled.answer = POST_UNKNOWN
        assertTrue(cancelled.chain.prepareReplacementNow(Replacement.Cancel, 20))
        assertEquals(Repost.Unknown, cancelled.chain.postReplacementNow())
        cancelled.listed = listing(CANCEL_TX, confirmations = 1u)
        cancelled.reads()
        val replaced = listOf(SendPage.Send, SendPage.Review).flatMap { page ->
            listOf(
                SendVisit(cancelled, page).says("payment_found_cancelled", "ยกเลิกรายการนี้แล้ว", CANCEL_TX.txid),
                SendVisit(PayingPhoneWallet().paysUnknown(payee = PAYEE), page)
                    .says("replacement_out", "ส่งรายการยกเลิกแล้ว รอยืนยันในบล็อก ระหว่างนี้ยังส่งรายการใหม่ไม่ได้", CANCEL_TX.txid) {
                        tap("unconfirmed_cancel")
                        tap("replacement_confirm")
                    },
            )
        }
        var refusals = 1
        val bumped = sendCases(post = { if (refusals-- > 0) throw NODE_REFUSED else HotSendResult(it) }) { "$it $SIGNED_TXID 1000 $SIGNED_HEX\n" }.first()
        return found + posted + taken + reposted + replaced + OutLine("${bumped.name}, a new fee", "replacement_out", "ส่งด้วยค่าธรรมเนียมใหม่แล้ว", OTHER_SIGNED_TXID, bumped.content) {
            tap("unconfirmed_repost")
            tap("unconfirmed_bump")
            tap("replacement_confirm")
        }
    }

    // The payment that held another one back is looked up in the explorer too.
    @Test
    fun theTxidUnderAHeldBackPaymentShowsWholeOnANarrowPhoneToo(): Unit = runBlocking {
        val cases = listOf<Triple<PayingWallet, SendPage, Pair<String, suspend Screen.() -> Unit>>>(
            Triple(PayingPhoneWallet(), SendPage.Review, "unconfirmed_repost_stopped_txid" to { tap("unconfirmed_repost") }),
            Triple(PayingDeviceWallet(), SendPage.Send, "unconfirmed_repost_stopped_txid" to { tap("unconfirmed_repost") }),
            Triple(PayingVault(), SendPage.Send, "unconfirmed_repost_stopped_txid" to { tap("unconfirmed_repost") }),
            Triple(PayingVault(), SendPage.Review, "m8_error_txid" to { tap("cta_m8_send") }),
        )
        val bumped = PayingPhoneWallet()
        val bump: suspend Screen.() -> Unit = {
            refusesTheBytes(bumped)
            bumped.knows = { TxSeen.UNCONFIRMED }
            tap("unconfirmed_bump")
            tap("replacement_confirm")
        }
        for ((wallet, page, line) in cases + Triple(bumped, SendPage.Send, "replacement_cleared_txid" to bump)) {
            wallet.holdsASecond().knows = { TxSeen.UNCONFIRMED }
            val visit = SendVisit(wallet, page)
            val (tag, comes) = line
            var phone by mutableStateOf(narrow[0])
            Screen(narrow[0].height) { Shown(phone) { SendPages(visit) } }.run {
                settle()
                comes()
                until(tag)
                for (next in narrow) {
                    phone = next
                    repeat(3) { frame() }
                    val where = "$wallet, $page, $next"
                    assertEquals(txidLine("txid", FIRST_TX.txid).joinToString("\n"), outLineAt(tag), where)
                    assertEquals(emptyList(), wrongIn(tag, next.width - 20f), where)
                }
                close()
            }
        }
    }

    /** A phone with a page of [width] by [height] dp whose text is [fontScale] as large. */
    private data class Handset(val width: Int, val fontScale: Float, val height: Int = 3_000)

    private val narrow = listOf(Handset(360, 1f), Handset(320, 1f), Handset(360, 2f), Handset(320, 2f))

    /** [page] as [phone] shows it, which a test may change while the page stays open. */
    @Composable
    private fun Shown(phone: Handset, page: @Composable () -> Unit) = CompositionLocalProvider(LocalDensity provides Density(1f, phone.fontScale)) {
        Box(Modifier.size(phone.width.dp, phone.height.dp)) { page() }
    }

    // An explorer finds a transaction by all of its 64 letters and nothing shorter.
    @Test
    fun everyLineOfWhereAPaymentWentShowsAndCopiesTheWholeTxidOnANarrowPhoneToo(): Unit = runBlocking {
        for (line in outLines()) {
            var phone by mutableStateOf(narrow[0])
            Screen(narrow[0].height) { Shown(phone, line.page) }.run {
                line.comes(this)
                until(line.tag)
                for (next in narrow) {
                    phone = next
                    repeat(3) { frame() }
                    assertEquals(outLine(line.words, line.txid), outLineAt(line.tag), "${line.where}, $next")
                    assertEquals(emptyList(), wrongIn(line.tag, next.width - 20f), "${line.where}, $next")
                }
                copy("cta_copy_${line.tag}")
                assertEquals(listOf<String?>(line.txid), copied, line.where)
                assertEquals(emptyList(), wrongIn(line.tag, phone.width - 20f), "${line.where}, $phone, while the button says คัดลอกแล้ว")
                close()
            }
        }
    }

    // Any transaction of a chain may be the one that is out, so the user looks each one up before the clear.
    @Test
    fun theConfirmOfAChainCopiesEachTxidWithItsOwnButtonAndKeepsItsWaysOnInReachOnANarrowPhone(): Unit = runBlocking {
        val chain = listOf(CANCEL_TX.txid, SIGNED_TXID, OTHER_SIGNED_TXID)
        val lines = chain.indices.map { "unconfirmed_clear_txid_$it" }
        for (case in sendCases(node = KNOWS_NOTHING) { "$it $OTHER_SIGNED_TXID 1000 $OTHER_SIGNED_HEX ${CANCEL_TX.txid},$SIGNED_TXID\n" }) {
            var phone by mutableStateOf(narrow[0])
            Screen(narrow[0].height) { Shown(phone, case.content) }.run {
                for (next in narrow) {
                    val where = "${case.name}, $next"
                    phone = next
                    tap("unconfirmed_clear")
                    repeat(3) { frame() }
                    assertEquals(chain.map { txidLine("txid", it).joinToString("\n") }, lines.map { outLineAt(it) }, "$where: oldest first")
                    assertEquals(lines.flatMap { partsOf(it) }.toSet(), tags().filter { "clear_txid" in it }.toSet(), where)
                    for (line in lines) assertEquals(emptyList(), wrongIn(line, across("unconfirmed_clear_confirm").second), "$where, $line")
                    tap("unconfirmed_clear_cancel")

                    phone = next.copy(height = SMALL_PAGE)
                    tap("unconfirmed_clear")
                    rest()
                    // At 320 dp, and with large text, the confirm is taller than the page, and then its end matters more than its start.
                    if (next == narrow[0]) assertTrue(inView(lines.first()), "$where: the page shows the confirm from its start")
                    val ways = listOf("unconfirmed_clear_confirm", "unconfirmed_clear_cancel")
                    for (way in ways) assertTrue(inView(way), "$where: $way is in view on a small page")
                    press("unconfirmed_clear_cancel")
                    assertFalse(ways.any { it in tags() }, "$where: ยกเลิก closes the confirm")
                }

                phone = narrow[0]
                tap("unconfirmed_clear")
                rest()
                val buttons = lines.map { "cta_copy_$it" }
                for (i in chain.indices) {
                    copy(buttons[i])
                    assertEquals(chain.take(i + 1), copied, "${case.name}: each button copies its own")
                    assertEquals(chain.indices.map { if (it == i) "คัดลอกแล้ว" else "คัดลอก" }, buttons.map { text(it) }, "${case.name}: only the button tapped last says so")
                }
                untilSays(buttons.last(), "คัดลอก")
                assertEquals(List(3) { "คัดลอก" }, buttons.map { text(it) }, case.name)
                press("unconfirmed_clear_confirm")
                goesOnToReview(case, case.name)
                close()
            }
        }
    }

    // A record of a build that kept no txid became such a line. There is nothing to look up by, so there is nothing to copy either.
    @Test
    fun theConfirmOfAGuardThatKnowsNoTxidShowsNoneAndNoCopyButton(): Unit = runBlocking {
        for (case in sendCases { "$it  1000\n" }) Screen(content = case.content).run {
            tap("unconfirmed_clear")
            settle()
            val confirm = listOf("กดต่อเมื่อตรวจใน explorer แล้วว่าไม่มีธุรกรรมนี้ ถ้าส่งไปแล้วจะจ่ายซ้ำ", "ยืนยันส่งใหม่", "ยกเลิก")
            assertEquals(listOf("PAYMENT UNCONFIRMED", case.panel) + confirm, saysFrom("PAYMENT UNCONFIRMED"), case.name)
            assertEquals(emptyList(), tags().filter { it.startsWith("cta_copy") || "clear_txid" in it }, case.name)
            tap("unconfirmed_clear_confirm")
            goesOnToReview(case, case.name)
            close()
        }
    }

    // The page whose groups and copy button the lines above share.
    @Test
    fun theTransactionDetailPageShowsAndCopiesItsWholeTxid(): Unit = runBlocking {
        Screen { S8TxDetailScreen(listing(FIRST_TX, confirmations = 3u).single(), { TxDetailLoad.NotFound }, "กระเป๋า", KeyNetwork.TEST, QuoteCache({ null }, { 0L }), {}, {}) }.run {
            until("tx_txid")
            settle()
            assertEquals(listOf("รหัสธุรกรรม (TXID)", "คัดลอก", "c5ed075e f44b807f 51123cf0 c6e53c75 385a17a5 10f995b5 60bf73b1 102d5474"), texts().dropWhile { it != "รหัสธุรกรรม (TXID)" }.take(3))
            assertEquals("c5ed075e f44b807f 51123cf0 c6e53c75 385a17a5 10f995b5 60bf73b1 102d5474", text("tx_txid"))
            copy("cta_s8_copy_txid")
            assertEquals(listOf<String?>(SIGNED_TXID), copied)
            untilSays("cta_s8_copy_txid", "คัดลอก")
            close()
        }
    }

    // On an iPhone 15 the link sat below the edge of Send, under a panel that says the user can go on.
    @Test
    fun aDamagedRecordShowsItsWayOnAndThenTheWholeWarningWithoutAScroll(): Unit = runBlocking {
        val panel = listOf(
            "PAYMENT RECORD DAMAGED",
            "บันทึกการส่งในเครื่องนี้เคยเสียหาย แอปจึงไม่รู้ว่า Wallet นี้มีรายการค้างหรือไม่ ถ้ายังไม่เคยส่งจาก Wallet นี้ ส่งต่อได้",
        )
        val link = "ไม่มีรายการค้าง ส่งต่อได้"
        val confirm = listOf(
            "ยืนยันว่า Wallet นี้ไม่มีรายการค้าง",
            "ถ้าเคยส่งจาก Wallet นี้ ให้ตรวจใน explorer ก่อน ถ้ามีรายการที่ส่งไปแล้วจะจ่ายซ้ำ",
            "ยืนยันและส่งต่อ",
            "ยกเลิก",
        )
        for (height in listOf(IPHONE_15_PAGE, SMALL_PAGE)) for (case in sendCases { "not a guard file" }) Screen(height, content = case.content).run {
            val where = "${case.name}, a page $height high"
            fun shows(lines: List<String>) = assertEquals(lines, textsInView().filter { it in lines }, "$where: in view, not only ${textsInView()}")
            until("unconfirmed_clear")
            rest()
            shows(panel + link)
            assertEquals(0f, scrolled(), "$where: the page opens at its top and stays there")
            assertTrue(top("unconfirmed_clear") < top("s4_address"), "$where: the panel stands above the form")
            assertTrue(across("unconfirmed_clear").first > across(case.review).first, "$where: the link is inside the panel")

            tap("unconfirmed_clear")
            rest()
            shows(confirm)

            tap("unconfirmed_clear_cancel")
            rest()
            shows(panel + link)
            assertEquals("not a guard file", case.guards.text, where)

            tap("unconfirmed_clear")
            rest()
            case.guards.failWrite = true
            tap("unconfirmed_clear_confirm")
            rest()
            shows(confirm.dropLast(1) + "บันทึกไม่สำเร็จ ลองใหม่ภายหลัง" + "ยกเลิก")

            case.guards.failWrite = false
            tap("unconfirmed_clear_confirm")
            goesOnToReview(case, where)
            close()
        }
    }

    @Test
    fun aDamagedRecordNeverScrollsAPageTheUserMoved(): Unit = runBlocking {
        for (case in sendCases { "not a guard file" }) Screen(IPHONE_15_PAGE - KEYBOARD, content = case.content).run {
            until("unconfirmed_clear")
            rest()
            scroll(toEnd = true)
            val there = scrolled()
            assertFalse(inView("unconfirmed_clear"), "${case.name}: the user left the panel")
            type("s4_amount", "0.0002")
            rest()
            assertEquals(there, scrolled(), "${case.name}: after another amount")
            close()
        }
    }

    // The panel once stood under the form, left while the address was wrong, and scrolled the page to itself when it came back.
    @Test
    fun theAddressStaysInViewWhileTheUserEditsItUnderADamagedRecord(): Unit = runBlocking {
        for (height in listOf(IPHONE_15_PAGE - KEYBOARD, SMALL_PAGE)) for (case in sendCases { "not a guard file" }) Screen(height, content = case.content).run {
            until("unconfirmed_clear")
            rest()
            scroll(toEnd = false)
            focus("s4_address")
            assertTrue(inView("s4_address"), "${case.name}, a page $height high: the address is in view when the user is in it")
            for (text in listOf("t", "", ADDRESS.dropLast(1), ADDRESS)) {
                type("s4_address", text)
                rest()
                assertTrue(inView("s4_address"), "${case.name}, a page $height high: the address is in view after the field became '$text'")
            }
            close()
        }
    }

    // A several-key wallet reads the record after its Send opened, so the panel can push the form down under a user who just tapped the address.
    @Test
    fun aDamagedRecordReadAfterTheUserIsInTheAddressLeavesTheAddressInView(): Unit = runBlocking {
        val case = sendCases { "not a guard file" }.last()
        val read = CompletableDeferred<Unit>()
        case.guards.onRead = { runBlocking { read.await() } }
        Screen(SMALL_PAGE, content = case.content).run {
            focus("s4_address")
            assertFalse("unconfirmed_clear" in tags(), "the record is not read yet")
            read.complete(Unit)
            until("unconfirmed_clear")
            rest()
            assertTrue(inView("s4_address"), "the address is in view once the panel shows")
            assertEquals(0f, scrolled(), "the page did not move")
            close()
        }
    }

    @Test
    fun aDamagedRecordShowsOnceAboveTheFormWhateverElseStopsThePayment(): Unit = runBlocking {
        for (online in listOf(true, false)) for (case in sendCases(online) { "not a guard file" }) Screen(content = case.content).run {
            val where = "${case.name}, " + if (online) "online" else "offline"
            fun shows(under: String?, why: String) {
                assertEquals(
                    listOfNotNull("PAYMENT RECORD DAMAGED", under), texts().filter { it in listOf("PAYMENT RECORD DAMAGED", "PAYMENT UNCONFIRMED", "INVALID ADDRESS", "BALANCE UNAVAILABLE") },
                    "$where, $why: from the top down",
                )
                assertTrue(top("unconfirmed_clear") < top("s4_address"), "$where, $why: the way on stands above the form")
                assertFalse(takesATap(case.review), "$where, $why: ตรวจสอบ is off")
            }
            until("unconfirmed_clear")
            settle()
            shows("BALANCE UNAVAILABLE".takeUnless { online }, "a good address")
            type("s4_address", ADDRESS.dropLast(1))
            settle()
            shows("INVALID ADDRESS", "a wrong address")

            tap("unconfirmed_clear")
            tap("unconfirmed_clear_confirm")
            settle()
            assertFalse("PAYMENT RECORD DAMAGED" in texts(), "$where: the clear removes the panel, not ${texts()}")
            assertTrue("INVALID ADDRESS" in texts(), "$where: the address is still wrong")
            assertFalse(takesATap(case.review), "$where: ตรวจสอบ is off until the address is right")
            type("s4_address", ADDRESS)
            settle()
            assertEquals(online, takesATap(case.review), "$where: ตรวจสอบ once the address is right")
            close()
        }
    }

    @Test
    fun aPaymentThatMayBeOutKeepsItsControlsUnderThePanelAndShowsTheWholeWarning(): Unit = runBlocking {
        val confirm = txidLine("txid", SIGNED_TXID) + listOf(
            "กดต่อเมื่อตรวจใน explorer แล้วว่าไม่มีธุรกรรมนี้ ถ้าส่งไปแล้วจะจ่ายซ้ำ",
            "ยืนยันส่งใหม่",
            "ยกเลิก",
        )
        for (height in listOf(IPHONE_15_PAGE, SMALL_PAGE)) for (case in sendCases(node = KNOWS_NOTHING) { "$it $SIGNED_TXID 1000 $SIGNED_HEX\n" }) Screen(height, content = case.content).run {
            val where = "${case.name}, a page $height high"
            until("unconfirmed_clear")
            rest()
            assertTrue(inView("s4_address"), "$where: the page opens at its top")
            scroll(toEnd = true)
            val controls = listOfNotNull("send_issue", "unconfirmed_repost", "unconfirmed_cancel".takeIf { case.replace.isNotEmpty() }, "unconfirmed_clear")
            val page = listOf("s4_address") + controls
            assertEquals(page, page.sortedBy { top(it) }, "$where: from the top down")
            for (control in controls.drop(1)) assertEquals(across(case.review), across(control), "$where: $control is as wide as the page, not inside the panel")

            tap("unconfirmed_clear")
            rest()
            assertEquals(confirm, textsInView().filter { it in confirm }, "$where: in view, not only ${textsInView()}")

            // The line that says the clear failed makes the card taller, and it must not push the last button off the page.
            case.guards.failWrite = true
            tap("unconfirmed_clear_confirm")
            rest()
            for (tag in listOf("unconfirmed_clear_failed", "unconfirmed_clear_cancel")) assertTrue(inView(tag), "$where: $tag is in view")
            close()
        }
    }

    /** What a small phone leaves a page, in dp. [atTheEnd] says where the user is as they tap: at the page's end, or where the button just came into view. */
    private data class SmallPhone(val width: Int, val height: Int, val atTheEnd: Boolean = false)

    private val smallPhones = listOf(SmallPhone(360, 640), SmallPhone(375, 667, atTheEnd = true))

    /**
     * What a page of [visit] answers to a tap on [button]: every element of [shows], under the title [titled] where it is a banner. [before] brings
     * the page to that tap, and [sets] is what then decides the answer. [again] says that the button stays on and that a second tap says the same.
     */
    private class Answer(
        val name: String,
        val visit: SendVisit,
        val button: String,
        val shows: List<String>,
        val titled: String? = null,
        val again: Boolean = false,
        val sets: () -> Unit = {},
        val before: suspend Screen.() -> Unit = {},
    )

    /** A core or a node that fails in a way that the app has no words for. */
    private val postFailed: (String) -> HotSendResult = { throw MobileSignerException.InvalidPsbtJson("invalid PSBT json: another reason") }
    private val fails: () -> Unit = { error("the core refuses") }

    /** The banner of the last try leaves meanwhile, so the page gets shorter and moves up. */
    private val failsSlowly: () -> Unit = {
        NSThread.sleepForTimeInterval(0.5)
        fails()
    }
    private val noConnection: (String) -> TxSeen = { error("no connection") }
    private val unknownTitle = "ยังไม่ทราบผลการส่ง"
    private val failedTitle = "ส่งไม่สำเร็จ"
    private val notSentTitle = "ยังไม่ได้ส่ง"

    /** What of [answer] is not all in view: its elements, or the title of its banner. */
    private fun Screen.outOfView(answer: Answer): List<String> =
        answer.shows.filterNot { it in tags() && inView(it) } + listOfNotNull(answer.titled?.takeUnless { textInView(it) })

    /** Each of [answers] comes into view by itself after a finger's tap, a second time too: on every one of [smallPhones], or [inTurn] on one of them each. */
    private suspend fun comeIntoView(inTurn: Boolean = false, answers: suspend () -> List<Answer>) {
        val hidden = mutableListOf<String>()
        for ((i, phone) in smallPhones.withIndex()) for ((n, answer) in answers().withIndex()) if (!inTurn || n % smallPhones.size == i) {
            val where = "${answer.visit.wallet}, ${answer.visit.at}, ${answer.name}, $phone"
            Screen(phone.height, phone.width) { MebitTheme { SendPages(answer.visit) } }.run {
                settle()
                answer.before(this)
                rest()
                answer.sets()
                if (phone.atTheEnd) scroll(toEnd = true)
                for (time in if (answer.again) listOf("the first time", "the second time") else listOf("")) {
                    if (time == "the second time") scroll(toEnd = false)
                    lookFor(answer.button)
                    assertTrue(takesATap(answer.button), "$where: ${answer.button} takes a tap: ${texts()}")
                    press(answer.button)
                    settle()
                    until(answer.shows.first())
                    rest()
                    hidden += outOfView(answer).map { "$where, $time: $it, not in ${textsInView()}" }
                }
                close()
            }
        }
        assertEquals("", hidden.joinToString("\n"), "out of view")
    }

    /** Review of a phone wallet that [sets] prepares. */
    private fun review(sets: PayingPhoneWallet.() -> Unit = {}): SendVisit = PayingPhoneWallet().run {
        sets()
        fills(PAYEE)
        SendVisit(this, SendPage.Review)
    }

    /** What Review of a phone wallet can say to เซ็น. */
    private fun answersToSign(): List<Answer> {
        fun signs(name: String, tag: String, title: String?, visit: SendVisit, shows: List<String> = listOf(tag), again: Boolean = true) = Answer(name, visit, "cta_s5_sign", shows, title, again) { untilQuoted() }
        return listOf(
            signs("no answer", "send_unknown", unknownTitle, review { answer = POST_UNKNOWN }, again = false),
            signs("the node refuses", "error", failedTitle, review { answer = POST_REFUSED }),
            signs("the owner did not confirm", "sign_refused", failedTitle, review().apply { confirm = { false } }),
            signs("the core signs nothing", "not_signed", notSentTitle, review { onBuild = fails }),
            signs("the guard is not kept", "guard_not_saved", notSentTitle, review { file.failWrite = true }),
            signs("a cleared payment may be out", "earlier_payment", notSentTitle, review {
                paysUnknown(payee = PAYEE)
                assertEquals(ClearAnswer.Cleared, clearGuard())
                signsNext(SECOND_TX)
                knows = noConnection
            }),
            signs("a cleared payment is out", "unconfirmed_repost_out", null, PayingPhoneWallet().run {
                paysUnknown(payee = PAYEE)
                assertEquals(ClearAnswer.Cleared, clearGuard())
                signsNext(SECOND_TX)
                fills(PAYEE, 200_000L)
                knows = { TxSeen.UNCONFIRMED }
                SendVisit(this, SendPage.Review)
            }, partsOf("unconfirmed_repost_out") + "payment_found_typed", again = false),
        )
    }

    /** What Review of a phone wallet can say of the fee: its question after เซ็น, and that a new try of the quote failed too. */
    private fun answersAboutTheFee(): List<Answer> {
        fun PayingPhoneWallet.asksAboutTheFee() {
            form.takeTiers(LiveFeeTiers(4, 8, 2_500, live = true))
            form.chooseTier(FeeTier.Fast)
        }
        return listOf(
            Answer("the question about the fee", review { asksAboutTheFee() }, "cta_s5_sign", listOf("high_fee_confirm", "high_fee_cancel", "high_fee_total", "high_fee_amount", "high_fee_fee", "high_fee")) { untilQuoted() },
            Answer("no answer after the question about the fee", review { asksAboutTheFee(); answer = POST_UNKNOWN }, "high_fee_confirm", listOf("send_unknown"), unknownTitle) {
                untilQuoted()
                tap("cta_s5_sign")
                until("high_fee")
            },
            Answer("no quote", review { onQuote = failsSlowly }, "cta_s5_requote", listOf("not_quoted", "cta_s5_requote"), "ยังคำนวณค่าธรรมเนียมไม่ได้", again = true) { untilQuoted() },
        )
    }

    /** What the Sign page of a device wallet can say to ส่งธุรกรรม, and its Review to a new try of the draft. */
    private fun answersOfADevice(): List<Answer> {
        fun page(at: SendPage, sets: PayingDeviceWallet.() -> Unit) = PayingDeviceWallet().run {
            fills(PAYEE)
            if (at == SendPage.Sign) assertTrue(signs())
            sets()
            SendVisit(this, at)
        }
        // Its post lets the signed payment go, so the same button takes no second tap.
        fun posts(name: String, tag: String, title: String, sets: PayingDeviceWallet.() -> Unit) = Answer(name, page(SendPage.Sign, sets), "cta_hw_send", listOf(tag), title)
        val cleared = PayingDeviceWallet().run {
            paysUnknown(payee = PAYEE)
            assertEquals(ClearAnswer.Cleared, clearGuard())
            fills(PAYEE)
            assertTrue(signs(SECOND_TX))
            knows = noConnection
            SendVisit(this, SendPage.Sign)
        }
        return listOf(
            posts("no answer", "send_unknown", unknownTitle) { answer = POST_UNKNOWN },
            posts("the node refuses", "error", failedTitle) { answer = POST_REFUSED },
            posts("the guard is not kept", "guard_not_saved", notSentTitle) { file.failWrite = true },
            Answer("a cleared payment may be out", cleared, "cta_hw_send", listOf("earlier_payment"), notSentTitle, again = true),
            Answer("no draft", page(SendPage.Review) { onBuild = failsSlowly }, "cta_hw_review_redraft", listOf("not_quoted", "cta_hw_review_redraft"), "ยังคำนวณค่าธรรมเนียมไม่ได้", again = true),
        )
    }

    /** What a several-key wallet's review can say to ส่งธุรกรรม, and its Send to ตรวจสอบ. */
    private fun answersOfASeveralKeyWallet(): List<Answer> {
        fun page(at: SendPage, sets: PayingVault.() -> Unit) = PayingVault().run {
            fills(PAYEE)
            if (at == SendPage.Review) assertTrue(signs())
            sets()
            SendVisit(this, at)
        }
        return listOf(
            Answer("no answer", page(SendPage.Review) { answer = POST_UNKNOWN }, "cta_m8_send", listOf("m8_error"), again = true),
            Answer("the guard is not kept", page(SendPage.Review) { file.failWrite = true }, "cta_m8_send", listOf("m8_error"), again = true),
            PayingVault().holdsASecond().let {
                it.knows = { TxSeen.UNCONFIRMED }
                Answer("a cleared payment is out", SendVisit(it, SendPage.Review), "cta_m8_send", listOf("m8_error") + partsOf("m8_error_txid"), again = true)
            },
            Answer("no draft", page(SendPage.Send) { onBuild = fails }, "cta_m1_review", listOf("m1_error"), again = true),
        )
    }

    /** [wallet]'s [page] with a payment of unknown outcome on it, a second one when [beside] says that the user cleared a first one, and what brings the page there. */
    private fun unknownOn(wallet: PayingWallet, page: SendPage, beside: Boolean = false): Pair<SendVisit, suspend Screen.() -> Unit> {
        if (page != SendPage.Sign) return SendVisit(if (beside) wallet.holdsASecond() else wallet.paysUnknown(payee = PAYEE), page) to {}
        if (beside) {
            wallet.paysUnknown(payee = PAYEE)
            assertEquals(ClearAnswer.Cleared, wallet.clearGuard())
        }
        wallet.fills(PAYEE)
        assertTrue(wallet.signs(if (beside) SECOND_TX else FIRST_TX))
        return SendVisit(wallet, page) to {
            wallet.answer = POST_UNKNOWN
            tap("cta_hw_send")
            until("unconfirmed_repost")
            settle()
        }
    }

    /** How a retry of the same bytes can end on [page] of the wallets that [wallet] makes. */
    private fun answersToARetry(page: SendPage, wallet: () -> PayingWallet): List<Answer> {
        fun ends(name: String, tags: List<String>, beside: Boolean = false, again: Boolean = true, sets: PayingWallet.() -> Unit): Answer {
            val payer = wallet()
            val (visit, before) = unknownOn(payer, page, beside)
            return Answer("a retry, $name", visit, "unconfirmed_repost", tags, again = again, sets = { payer.sets() }, before = before)
        }
        return listOf(
            ends("no answer", listOf("unconfirmed_repost_unknown")) { answer = POST_UNKNOWN },
            ends("the node refuses", listOf("unconfirmed_repost_refused")) { answer = POST_REFUSED },
            ends("it fails", listOf("unconfirmed_repost_failed")) { answer = postFailed },
            ends("a cleared payment is out", listOf("unconfirmed_repost_stopped") + partsOf("unconfirmed_repost_stopped_txid"), beside = true) { knows = { TxSeen.UNCONFIRMED } },
            ends("it is out", partsOf("unconfirmed_repost_out"), again = false) { answer = POST_OUT },
        )
    }

    /** What [page] of a phone wallet can say to a fee bump or a cancel, up to how its post ends. */
    private fun answersToAReplacement(page: SendPage): List<Answer> {
        fun on(name: String, button: String, tags: List<String>, again: Boolean = false, beside: Boolean = false, sets: PayingPhoneWallet.() -> Unit = {}, before: suspend Screen.(PayingPhoneWallet) -> Unit = {}): Answer {
            val wallet = PayingPhoneWallet()
            val (visit, _) = unknownOn(wallet, page, beside)
            return Answer(name, visit, button, tags, again = again, sets = { wallet.sets() }) { before(wallet) }
        }
        val card = listOf("replacement_confirm", "replacement_drop", "replacement_warning", "replacement_fee", "replacement_amount", "replacement_card")
        val cancels: suspend Screen.(PayingPhoneWallet) -> Unit = {
            tap("unconfirmed_cancel")
            until("replacement_confirm")
        }
        val bumps: suspend Screen.(PayingPhoneWallet) -> Unit = {
            refusesTheBytes(it)
            tap("unconfirmed_bump")
            until("replacement_confirm")
        }
        return listOf(
            on("a cancel that the core does not sign", "unconfirmed_cancel", listOf("replacement_not_signed"), again = true, sets = { onReplace = fails }),
            on("a fee bump that the core does not sign", "unconfirmed_bump", listOf("replacement_not_signed"), again = true, sets = { onReplace = fails }) { refusesTheBytes(it) },
            on("the card of a cancel", "unconfirmed_cancel", card),
            on("the card of a fee bump", "unconfirmed_bump", card) { refusesTheBytes(it) },
            on("an older payment stops the cancel", "unconfirmed_cancel", listOf("replacement_stopped"), sets = { file.text = "$TEST_CHECK $OTHER_SIGNED_TXID 1000 $OTHER_SIGNED_HEX\n" + file.text }),
            on("a cancel, no answer", "replacement_confirm", listOf("replacement_unknown"), sets = { answer = POST_UNKNOWN }, before = cancels),
            on("a cancel, the node refuses", "replacement_confirm", listOf("replacement_refused"), sets = { answer = POST_REFUSED }, before = cancels),
            on("a cancel, it fails", "replacement_confirm", listOf("replacement_failed"), sets = { answer = postFailed }, before = cancels),
            on("a cancel, it is out", "replacement_confirm", partsOf("replacement_out"), before = cancels),
            on("a fee bump, no answer", "replacement_confirm", listOf("replacement_unknown"), sets = { answer = POST_UNKNOWN }, before = bumps),
            on("a fee bump, a cleared payment is out", "replacement_confirm", listOf("replacement_cleared") + partsOf("replacement_cleared_txid"), beside = true, sets = { knows = { TxSeen.UNCONFIRMED } }, before = bumps),
            on("a fee bump, it is out", "replacement_confirm", partsOf("replacement_out"), before = bumps),
        )
    }

    /** What [page] of the wallets that [wallet] makes can say to the clear's confirm, in its card and, where the payment is out, on the page. */
    private fun answersToAClear(page: SendPage, wallet: () -> PayingWallet): List<Answer> {
        fun on(name: String, button: String, tags: List<String>, again: Boolean = false, payer: PayingWallet = wallet().paysUnknown(payee = PAYEE), sets: PayingWallet.() -> Unit, before: suspend Screen.() -> Unit = {}): Answer {
            payer.clock += UNCONFIRMED_CLEAR_OFFER_SECONDS
            return Answer("a clear, $name", SendVisit(payer, page), button, tags, again = again, sets = { payer.sets() }, before = before)
        }
        val opens: suspend Screen.() -> Unit = { tap("unconfirmed_clear") }
        val confirm = "unconfirmed_clear_confirm"
        val cancel = "unconfirmed_clear_cancel"
        return listOfNotNull(
            on("its card", "unconfirmed_clear", partsOf("unconfirmed_clear_txid_0") + confirm + cancel, sets = {}),
            on("no node answers", confirm, listOf("unconfirmed_clear_not_asked", cancel), again = true, sets = { knows = noConnection }, before = opens),
            on("it is not kept", confirm, listOf("unconfirmed_clear_failed", cancel), again = true, sets = { file.failWrite = true }, before = opens),
            on("the payment is out", confirm, partsOf("payment_found_out"), sets = { knows = { TxSeen.UNCONFIRMED } }, before = opens),
            on("the payment is out and another one is typed", confirm, partsOf("unconfirmed_repost_out"), sets = { knows = { TxSeen.UNCONFIRMED } }) {
                type("s4_amount", "0.002")
                opens()
            }.takeIf { page == SendPage.Send },
            wallet().takeIf { it is PayingPhoneWallet }?.let { phone ->
                on("the cancel waits for its block", confirm, listOf("unconfirmed_clear_waits") + partsOf("unconfirmed_clear_waits_txid") + cancel, again = true, payer = (phone as PayingPhoneWallet).cancelsUnknown(), sets = { knows = { TxSeen.UNCONFIRMED } }, before = opens)
            },
        )
    }

    // GitHub issue #182. The answer came in below the edge of the page, so the button went grey and nothing was said.
    @Test
    fun onASmallPhoneReviewShowsTheWholeAnswerToSign(): Unit = runBlocking { comeIntoView { answersToSign() } }

    @Test
    fun onASmallPhoneReviewShowsTheWholeQuestionAboutTheFeeAndTheAnswerToANewQuote(): Unit = runBlocking { comeIntoView { answersAboutTheFee() } }

    @Test
    fun onASmallPhoneReviewShowsHowARetryOfTheSamePaymentEnded(): Unit = runBlocking { comeIntoView(inTurn = true) { answersToARetry(SendPage.Review) { PayingPhoneWallet() } } }

    @Test
    fun onASmallPhoneReviewShowsWhatAFeeBumpOrACancelCameTo(): Unit = runBlocking { comeIntoView(inTurn = true) { answersToAReplacement(SendPage.Review) } }

    @Test
    fun onASmallPhoneReviewShowsWhatAClearCameTo(): Unit = runBlocking { comeIntoView(inTurn = true) { answersToAClear(SendPage.Review) { PayingPhoneWallet() } } }

    @Test
    fun onASmallPhoneADeviceWalletsPagesShowTheWholeAnswer(): Unit = runBlocking {
        comeIntoView(inTurn = true) { answersOfADevice() + answersToARetry(SendPage.Sign) { PayingDeviceWallet() } }
    }

    @Test
    fun onASmallPhoneASeveralKeyWalletsPagesShowTheWholeAnswer(): Unit = runBlocking {
        comeIntoView(inTurn = true) { answersOfASeveralKeyWallet() + answersToARetry(SendPage.Send) { PayingVault() } + answersToAClear(SendPage.Send) { PayingVault() } }
    }

    @Test
    fun onASmallPhoneSendOfAPhoneWalletShowsTheWholeAnswer(): Unit = runBlocking {
        comeIntoView(inTurn = true) { answersToARetry(SendPage.Send) { PayingPhoneWallet() } + answersToAClear(SendPage.Send) { PayingPhoneWallet() } }
    }

    @Test
    fun onASmallPhoneSendOfAPhoneWalletShowsWhatAFeeBumpOrACancelCameTo(): Unit = runBlocking { comeIntoView(inTurn = true) { answersToAReplacement(SendPage.Send) } }

    @Test
    fun onASmallPhoneSendOfADeviceWalletShowsTheWholeAnswer(): Unit = runBlocking {
        comeIntoView(inTurn = true) { answersToARetry(SendPage.Send) { PayingDeviceWallet() } + answersToAClear(SendPage.Send) { PayingDeviceWallet() } }
    }

    /** Each page of a wallet that shows a payment of unknown outcome as it opens, with that wallet. */
    private fun pagesUnderAGuard(): List<SendVisit> =
        listOf(PayingPhoneWallet() to SendPage.Send, PayingPhoneWallet() to SendPage.Review, PayingDeviceWallet() to SendPage.Send, PayingDeviceWallet() to SendPage.Review, PayingVault() to SendPage.Send)
            .map { (wallet, page) -> unknownOn(wallet, page).first.apply { wallet.clock += UNCONFIRMED_CLEAR_OFFER_SECONDS } }

    // Only a tap moves a page. One that opens and a read of the chain leave it where the user has it, or at its new end when it got shorter.
    @Test
    fun aPageUnderAnOldGuardOpensAtItsTopAndAReadThatFindsThePaymentMovesNothing(): Unit = runBlocking {
        for (phone in smallPhones) for (visit in pagesUnderAGuard()) Screen(phone.height, phone.width) { MebitTheme { SendPages(visit) } }.run {
            val where = "${visit.wallet}, ${visit.at}, $phone"
            until(if (visit.at == SendPage.Send) "send_issue" else "send_unknown")
            settle()
            rest()
            assertEquals(0f, scrolled(), "$where: the page opens at its top")
            if (phone.atTheEnd) scroll(toEnd = true)
            val there = scrolled()
            aReadEnds(visit.wallet) { assertTrue(scrolled() <= there, "$where: from $there to ${scrolled()}") }
            rest()
            assertTrue("payment_found_out" in tags(), "$where: ${texts()}")
            assertEquals(minOf(there, scrollsTo()), scrolled(), "$where: after the read")
            close()
        }
    }

    @Test
    fun theAnswerOfARetryMovesNothingWhileTheUserEditsTheAddress(): Unit = runBlocking {
        for (phone in smallPhones) for (wallet in everyPayer()) {
            val (visit, _) = unknownOn(wallet, SendPage.Send)
            wallet.answer = POST_UNKNOWN
            Screen(phone.height, phone.width) { MebitTheme { SendPages(visit) } }.run {
                val where = "$wallet, $phone"
                settle()
                lookFor("unconfirmed_repost")
                press("unconfirmed_repost")
                until("unconfirmed_repost_unknown")
                rest()
                lookFor("s4_address")
                press("s4_address")
                val there = scrolled()
                for ((address, issue) in listOf(PAYEE.dropLast(1) to "INVALID ADDRESS", PAYEE to "PAYMENT UNCONFIRMED")) {
                    type("s4_address", address)
                    rest()
                    assertTrue(issue in texts(), "$where: ${texts()}")
                    assertEquals(there to true, scrolled() to inView("s4_address"), "$where: $issue")
                }
                close()
            }
        }
    }

    // The answer comes while the user types the next payment. The field must not leave from under their fingers, and the next tap shows its answer again.
    @Test
    fun aRetryThatEndsWhileTheUserIsInTheAddressLeavesThePageThereAndTheNextOneShowsItsAnswer(): Unit = runBlocking {
        val phone = smallPhones.first()
        for ((name, answers) in postAnswers) for (wallet in everyPayer()) {
            val (visit, _) = unknownOn(wallet, SendPage.Send)
            val post = SlowPost(wallet, answers)
            Screen(phone.height, phone.width) { MebitTheme { SendPages(visit) } }.run {
                val where = "$wallet, answered $name"
                val says = if (name == "out") "unconfirmed_repost_out" else "unconfirmed_repost_$name"
                settle()
                lookFor("unconfirmed_repost")
                press("unconfirmed_repost")
                post.hasIt()
                settle()
                lookFor("s4_address")
                press("s4_address")
                val there = scrolled()
                post.answers()
                until(says)
                settle()
                rest()
                assertEquals(minOf(there, scrollsTo()) to true, scrolled() to inView("s4_address"), where)
                if (name != "out") {
                    assertFalse(inView(says), "$where: the page is too small for both")
                    lookFor("unconfirmed_repost")
                    press("unconfirmed_repost")
                    settle()
                    rest()
                    assertTrue(inView(says), "$where, the next one: ${textsInView()}")
                }
                close()
            }
        }
    }

    // ตรวจสอบ closes the keyboard, so the page grows while the wallet still builds the draft.
    @OptIn(InternalComposeUiApi::class)
    @Test
    fun aSeveralKeySendShowsWhyItStoppedOnceTheKeyboardOfTheAmountClosed(): Unit = runBlocking {
        for (phone in smallPhones) for (closes in listOf("at once", "after the answer")) {
            val wallet = PayingVault().apply { onBuild = fails }
            wallet.fills(PAYEE)
            val visit = SendVisit(wallet, SendPage.Send)
            val keyboard = Keyboard()
            Screen(phone.height, phone.width) { CompositionLocalProvider(LocalPlatformWindowInsets provides keyboard) { MebitTheme { SendPages(visit) } } }.run {
                val where = "$phone, the keyboard closes $closes"
                settle()
                lookFor("s4_amount")
                press("s4_amount")
                keyboard.height = 260
                rest()
                press("cta_m1_review")
                if (closes == "at once") keyboard.height = 0 else until("m1_error")
                settle()
                keyboard.height = 0
                rest()
                assertTrue(inView("m1_error"), "$where: ${textsInView()}")
                close()
            }
        }
    }

    @Test
    fun aPageWhoseAnswerIsInViewAlreadyStaysWhereItIs(): Unit = runBlocking {
        for ((visit, height) in listOf(SendVisit(PayingPhoneWallet(), SendPage.Review) to TALL_REVIEW, SendVisit(PayingDeviceWallet(), SendPage.Sign) to TALL_SIGN)) {
            val wallet = visit.wallet
            wallet.fills(PAYEE)
            if (visit.at == SendPage.Sign) assertTrue(wallet.signs())
            wallet.answer = { txid ->
                wallet.clock += UNCONFIRMED_CLEAR_OFFER_SECONDS
                POST_UNKNOWN(txid)
            }
            Screen(height, 393) { MebitTheme { SendPages(visit) } }.run {
                settle()
                if (visit.at == SendPage.Review) untilQuoted()
                press(if (visit.at == SendPage.Review) "cta_s5_sign" else "cta_hw_send")
                until("send_unknown")
                settle()
                rest()
                assertTrue(inView("send_unknown"), "$wallet: ${textsInView()}")
                assertTrue(scrollsTo() > 0, "$wallet: the page has more under the answer")
                assertEquals(0f, scrolled(), "$wallet")
                close()
            }
        }
    }

    // The page kept a post of unknown outcome as a failed one, which the guard's own banner hid until the user cleared the guard.
    @Test
    fun aClearAfterAnUnknownOutcomeLeavesNoFailedSendAndALaterFailureStillShows(): Unit = runBlocking {
        for ((page, retried) in listOf(SmallPhone(360, 640) to false, SmallPhone(360, 640) to true, SmallPhone(393, 852) to false, SmallPhone(393, 1_400) to true)) for (wallet in oneKeyPayers()) {
            val phone = wallet is PayingPhoneWallet
            val where = "$wallet, $page, retried: $retried"
            wallet.fills(PAYEE)
            if (!phone) assertTrue(wallet.signs())
            wallet.answer = POST_UNKNOWN
            val visit = SendVisit(wallet, if (phone) SendPage.Review else SendPage.Sign)
            val post = if (phone) "cta_s5_sign" else "cta_hw_send"
            Screen(page.height, page.width) { MebitTheme { SendPages(visit) } }.run {
                settle()
                if (phone) untilQuoted()
                press(post)
                until("send_unknown")
                rest()
                if (retried) {
                    tap("unconfirmed_repost")
                    until("unconfirmed_repost_unknown")
                    rest()
                }
                val posted = wallet.posted
                assertEquals(if (retried) 2 else 1, posted.size, where)
                assertFalse(takesATap(post), "$where: the button is off while nobody knows")
                press(post)
                settle()
                assertEquals(posted, wallet.posted, "$where: a tap on it posts nothing")
                assertEquals(emptyList(), texts().filter { failedTitle in it }, "$where: it may be out")

                wallet.clock += UNCONFIRMED_CLEAR_OFFER_SECONDS
                clears()
                rest()
                assertEquals(null, wallet.guard, where)
                assertEquals(emptyList(), texts().filter { "ไม่สำเร็จ" in it || unknownTitle in it || notSentTitle in it }, "$where: nothing was sent since")
                assertEquals(emptyList(), tags().filter { it in saidOfAnUnknownPayment + listOf("sign_refused", "guard_not_saved", "earlier_payment") }, "$where: ${texts()}")
                assertEquals(posted, wallet.posted, "$where: the clear posts nothing")

                // A device's page let the payment go with its post, so it went Back to Review by itself, where the user asks for a new signature.
                assertEquals(SendPage.Review, visit.at, where)
                if (!phone) {
                    untilQuoted()
                    tap("cta_hw_review_sign")
                    rest()
                }
                wallet.signsNext(SECOND_TX)
                wallet.answer = POST_REFUSED
                assertTrue(takesATap(post), "$where: the user may send again: ${texts()}")
                press(post)
                until("error")
                rest()
                assertEquals(posted.size + 1, wallet.posted.size, where)
                assertEquals(listOf(failedTitle), texts().filter { failedTitle in it }, "$where: this one failed")
                assertTrue(inView("error"), "$where: ${textsInView()}")
                assertEquals(phone, takesATap(post), "$where: nothing is out")
                close()
            }
        }
    }

    /** What a page says of a post that failed, that nobody knows the outcome of, or that something held back. */
    private val saidOfAPost = saidOfAnUnknownPayment + listOf("sign_refused", "guard_not_saved", "earlier_payment")

    /** The line of the guard file for [tx], a payment long ago, under [line]: a wallet's guardKey, or a key's fingerprint for an older guard. */
    private fun guardLine(line: String, tx: SignedTx) = "$line ${tx.txid} 1000 ${tx.hex}\n"

    /** Hardware Sign of [visit] is still on the screen, its button takes no tap, and [posted] is all that went out. */
    private suspend fun Screen.staysOnSign(visit: SendVisit, posted: List<String>, where: String) {
        settle()
        assertEquals(SendPage.Sign to 0, visit.at to visit.leftSign, "$where: ${tags()}")
        assertFalse(takesATap("cta_hw_send"), "$where: ${buttons()}")
        press("cta_hw_send")
        settle()
        assertEquals(posted, visit.wallet.posted, "$where: a tap on the button that is off")
        assertEquals(SendPage.Sign to 0, visit.at to visit.opened, "$where: ${visit.slips}")
    }

    /** Hardware Sign of [visit] went Back once, to a Review that can sign [PAYEE]'s payment again, says nothing of the last post and leads Back to Send. */
    private suspend fun Screen.wentBackToReview(visit: SendVisit, posted: List<String>, where: String) {
        until("cta_hw_review_sign")
        untilQuoted()
        val wallet = visit.wallet as PayingDeviceWallet
        assertEquals(SendPage.Review to 1, visit.at to visit.leftSign, "$where: ${tags()}")
        assertEquals(visit.from + listOf(MovieRoute.HardwareSend, MovieRoute.HardwareReview).map { stopFor(wallet.home, it) }, visit.stack, "$where: the Back stack")
        assertEquals(emptyList(), tags().filter { it in saidOfAPost }, "$where: ${texts()}")
        assertEquals(PAYEE, wallet.form.destination, where)
        assertTrue(takesATap("cta_hw_review_sign"), "$where: ${buttons()}")
        assertIs<DevicePayment.Drafted>(wallet.chain.payment, "$where: nothing is signed by itself")
        assertEquals(posted to 0, wallet.posted to visit.opened, "$where: nothing is posted by itself")
        assertEquals(null, wallet.guard, where)
    }

    // The post let the signed payment go, so once the user cleared its guard Sign has nothing left to send. The core may sign the same payment as the same transaction.
    @Test
    fun aClearOnADevicesSignPageGoesBackToReviewWhereTheSamePaymentIsSignedAgain(): Unit = runBlocking {
        for (device in devices) for (all in listOf(false, true)) for (again in listOf(SECOND_TX, FIRST_TX)) {
            val where = "${device.name}, all: $all, signed again as ${again.txid.take(6)}"
            val wallet = PayingDeviceWallet(wallet = device).apply { clock = PRESSED }
            var signatures = 0
            wallet.onDevice = { signatures++ }
            val visit = SendVisit(wallet, SendPage.Send)
            Screen { SendPages(visit) }.run {
                type("s4_address", PAYEE)
                if (all) tap("s4_send_all") else type("s4_amount", "0.001")
                wallet.form.chooseTier(FeeTier.Fast)
                settle()
                tap("cta_s4_review")
                untilQuoted()
                val (request, review) = wallet.form.request to texts()
                assertEquals(all to FeeTier.Fast.satPerVb, request.sendAll to request.rateSatVb, where)
                tap("cta_hw_review_sign")
                settle()
                wallet.answer = POST_UNKNOWN
                tap("cta_hw_send")
                until("unconfirmed_repost")
                staysOnSign(visit, listOf(FIRST_TX.txid), "$where, nobody knows")

                wallet.signsNext(again)
                wallet.clock += UNCONFIRMED_CLEAR_OFFER_SECONDS
                clears()
                wentBackToReview(visit, listOf(FIRST_TX.txid), where)
                assertEquals(1, signatures, "$where: the device is not asked by itself")
                assertEquals(request to review, wallet.form.request to texts(), "$where: Review shows what it showed before")

                tap("cta_hw_review_sign")
                settle()
                assertEquals(2 to listOf(FIRST_TX.txid), signatures to wallet.posted, "$where: signed again, not sent")
                wallet.answer = POST_OUT
                wallet.clock += 60
                val sent = PostedPayment(
                    again.txid, if (all) request.copy(amountSats = ALL_SATS) else request, if (all) ALL_SATS else PAID_SATS, 15 * 141, rateSatVb = 15, sinceSeconds = wallet.clock,
                )
                tap("cta_hw_send")
                showsTheSlipOf(sent, visit, where)
                assertEquals(listOf(FIRST_TX.txid, again.txid), wallet.posted, where)
                assertEquals(1, visit.leftSign, where)
                close()
            }
        }
    }

    @Test
    fun aDevicesSignPageStaysWithItsBannerUntilItsGuardWentAndTakesNoTapToSend(): Unit = runBlocking {
        postedHere(devices.map { PayingDeviceWallet(wallet = it) }) { visit ->
            val wallet = visit.wallet
            val name = (wallet as PayingDeviceWallet).chain.wallet.name
            val file = wallet.file.text
            suspend fun stays(where: String) {
                staysOnSign(visit, listOf(FIRST_TX.txid), "$name, $where")
                assertTrue("send_unknown" in tags(), "$name, $where: ${texts()}")
                assertEquals(file to FIRST_TX.txid, wallet.file.text to assertIs<UnconfirmedSend>(wallet.guard, "$name, $where").txid, "$name, $where")
            }
            stays("nothing asked yet")
            tap("unconfirmed_clear")
            stays("the confirm is open")
            wallet.file.failWrite = true
            tap("unconfirmed_clear_confirm")
            until("unconfirmed_clear_failed")
            stays("the phone did not save the clear")
            wallet.file.failWrite = false
            wallet.knows = noConnection
            tap("unconfirmed_clear_confirm")
            until("unconfirmed_clear_not_asked")
            stays("no node answered")
            val nodes = SlowNodes(wallet)
            tap("unconfirmed_clear_confirm")
            nodes.areAsked()
            stays("the nodes are asked")
            assertTrue("กำลังถามโหนด…" in texts(), "$name: ${texts()}")
            tap("unconfirmed_clear_cancel")
            stays("ยกเลิก while the nodes are asked")
            nodes.says(TxSeen.NOT_KNOWN)
            stays("the nodes answered after ยกเลิก")

            wallet.knows = { TxSeen.NOT_KNOWN }
            clears()
            wentBackToReview(visit, listOf(FIRST_TX.txid), "$name, cleared after all that")
        }
    }

    // The user can leave while the nodes are asked. What they say then changes nothing, so the page does not go Back a second time.
    @Test
    fun backFromADevicesSignPageWhileTheNodesAreAskedClearsNothingAndLandsOnReview(): Unit = runBlocking {
        postedHere(devices.map { PayingDeviceWallet(wallet = it) }) { visit ->
            val wallet = visit.wallet
            val nodes = SlowNodes(wallet)
            tap("unconfirmed_clear")
            tap("unconfirmed_clear_confirm")
            nodes.areAsked()
            settle()
            tap("back")
            settle()
            nodes.says(TxSeen.NOT_KNOWN)
            settle()
            assertEquals(SendPage.Review to 1, visit.at to visit.leftSign, "${tags()}")
            assertEquals(FIRST_TX.txid, assertIs<UnconfirmedSend>(wallet.guard).txid)
            assertFalse(takesATap("cta_hw_review_sign"), "nobody knows yet: ${buttons()}")
        }
    }

    // The clear ends in the same frame in which the user goes Back, in both orders. The page then goes Back twice, and the second time must not leave Review.
    @Test
    fun backAndTheEndOfAClearInOneFrameLandOnReviewAndNotOnSend(): Unit = runBlocking {
        for (backFirst in listOf(true, false)) postedHere(devices.map { PayingDeviceWallet(wallet = it) }) { visit ->
            val nodes = SlowNodes(visit.wallet)
            tap("unconfirmed_clear")
            tap("unconfirmed_clear_confirm")
            nodes.areAsked()
            settle()
            val back = tapOf("back")
            if (backFirst) back()
            nodes.says(TxSeen.NOT_KNOWN)
            withTimeout(10.seconds) { while (visit.wallet.guard != null) delay(1) }
            if (!backFirst) back()
            assertEquals(2, visit.leftSign, "Back first: $backFirst, both went before the next frame")
            until("cta_hw_review_sign")
            untilQuoted()
            assertEquals(SendPage.Review, visit.at, "Back first: $backFirst, ${tags()}")
            assertEquals(stopFor(visit.wallet.home, MovieRoute.HardwareSend), visit.stack.dropLast(1).last(), "Back first: $backFirst, Back from Review is Send")
        }
    }

    // The other wallet of the key, or an earlier run, left a guard while this page holds a payment that is signed or still on the device. That payment goes from here.
    @Test
    fun aClearWhileADevicesSignPageHoldsAPaymentKeepsThePageAndThePaymentGoes(): Unit = runBlocking {
        for (device in devices) for (signed in listOf(true, false)) {
            val where = "${device.name}, signed before the clear: $signed"
            val wallet = PayingDeviceWallet(wallet = device).apply { clock = PRESSED }
            val pressed = CompletableDeferred<Unit>()
            wallet.fills(PAYEE)
            assertTrue(if (signed) wallet.signs() else wallet.review(), where)
            wallet.onDevice = { pressed.await() }
            wallet.file.text = guardLine(wallet.guardKey, SECOND_TX)
            wallet.reads()
            val visit = SendVisit(wallet, SendPage.Sign)
            Screen { SendPages(visit) }.run {
                until("unconfirmed_clear")
                assertFalse(takesATap("cta_hw_send"), "$where: ${buttons()}")
                clears()
                assertEquals(null, wallet.guard, where)
                assertEquals(SendPage.Sign to 0, visit.at to visit.leftSign, "$where: ${tags()}")
                pressed.complete(Unit)
                settle()
                assertTrue(takesATap("cta_hw_send"), "$where: ${buttons()}")
                tap("cta_hw_send")
                showsTheSlipOf(paid(FIRST_TX), visit, where)
                assertEquals(listOf(FIRST_TX.txid) to 0, wallet.posted to visit.leftSign, where)
                close()
            }
        }
    }

    // The post met that guard only as it claimed its own, and let the signed payment go. Nothing went out, so Review signs it anew.
    @Test
    fun aClearOfAGuardThatADevicesPostMetGoesBackToReview(): Unit = runBlocking {
        for (device in devices) for ((name, line) in listOf("the wallet's own" to device.guardKey, "the key's" to device.fingerprint)) {
            val where = "${device.name}, $name guard"
            val wallet = PayingDeviceWallet(wallet = device).apply { clock = PRESSED }
            wallet.fills(PAYEE)
            assertTrue(wallet.signs(), where)
            wallet.file.text = guardLine(line, SECOND_TX)
            val visit = SendVisit(wallet, SendPage.Sign)
            Screen { SendPages(visit) }.run {
                tap("cta_hw_send")
                until("unconfirmed_clear")
                staysOnSign(visit, emptyList(), where)
                assertEquals(SECOND_TX.txid, assertIs<UnconfirmedSend>(wallet.guard, where).txid)
                if (line == device.fingerprint) {
                    wallet.knows = { TxSeen.UNCONFIRMED }
                    tap("unconfirmed_clear")
                    tap("unconfirmed_clear_confirm")
                    until("unconfirmed_clear_waits")
                    staysOnSign(visit, emptyList(), "$where, it waits for its block")
                    wallet.knows = { TxSeen.NOT_KNOWN }
                    tap("unconfirmed_clear_confirm")
                } else clears()
                wentBackToReview(visit, emptyList(), where)
                tap("cta_hw_review_sign")
                settle()
                tap("cta_hw_send")
                showsTheSlipOf(paid(FIRST_TX), visit, where)
                assertEquals(listOf(FIRST_TX.txid), wallet.posted, where)
                close()
            }
        }
    }

    // The retry emptied the form, so there is no payment to go Back to, and the page says where the first one went.
    @Test
    fun aClearAfterARetryThatIsOutKeepsADevicesSignPageWithItsLine(): Unit = runBlocking {
        postedHere(devices.map { PayingDeviceWallet(wallet = it) }) { visit ->
            val wallet = visit.wallet as PayingDeviceWallet
            val name = wallet.chain.wallet.name
            wallet.file.text += guardLine(wallet.chain.wallet.fingerprint, SECOND_TX)
            tap("unconfirmed_repost")
            until("unconfirmed_repost_out")
            staysOnSign(visit, List(2) { FIRST_TX.txid }, "$name, the other guard shows")
            assertEquals(SECOND_TX.txid, assertIs<UnconfirmedSend>(wallet.guard, name).txid)
            clears()
            assertEquals(null, wallet.guard, name)
            staysOnSign(visit, List(2) { FIRST_TX.txid }, "$name, cleared")
            assertEquals(outLine("ส่งรายการเดิมออกไปแล้ว", FIRST_TX.txid), outLineAt("unconfirmed_repost_out"), name)
            tap("back")
            assertEquals(visit.from, visit.stack, "$name: Back skips the Review of nothing")
        }
    }

    // The clear of one guard shows the next one in its place, whose ways out are on this page.
    @Test
    fun aDevicesSignPageGoesBackOnlyOnceTheLastOfItsGuardsIsCleared(): Unit = runBlocking {
        for (next in listOf("an older guard of the key", "a damaged file")) postedHere(devices.map { PayingDeviceWallet(wallet = it) }) { visit ->
            val wallet = visit.wallet as PayingDeviceWallet
            val where = "${wallet.chain.wallet.name}, $next"
            if (next == "a damaged file") wallet.file.text = "damaged" else wallet.file.text += guardLine(wallet.chain.wallet.fingerprint, SECOND_TX)
            tap("unconfirmed_clear")
            tap("unconfirmed_clear_confirm")
            staysOnSign(visit, listOf(FIRST_TX.txid), where)
            if (next == "a damaged file") assertEquals<Any?>(DamagedGuard, wallet.guard, where) else assertEquals(SECOND_TX.txid, assertIs<UnconfirmedSend>(wallet.guard, where).txid)
            tap("unconfirmed_clear")
            tap("unconfirmed_clear_confirm")
            wentBackToReview(visit, listOf(FIRST_TX.txid), where)
        }
    }

    @Test
    fun aClearOfADamagedGuardFileThatADevicesPostMetGoesBackToReview(): Unit = runBlocking {
        for (device in devices) {
            val wallet = PayingDeviceWallet(wallet = device).apply { clock = PRESSED }
            wallet.fills(PAYEE)
            assertTrue(wallet.signs(), device.name)
            wallet.file.text = "damaged"
            val visit = SendVisit(wallet, SendPage.Sign)
            Screen { SendPages(visit) }.run {
                tap("cta_hw_send")
                until("unconfirmed_clear")
                staysOnSign(visit, emptyList(), device.name)
                clears()
                wentBackToReview(visit, emptyList(), device.name)
                close()
            }
        }
    }

    @Test
    fun aReadThatFindsAClearedPaymentAfterADevicesSignPageWentBackIsSaidOnReview(): Unit = runBlocking {
        postedHere(devices.map { PayingDeviceWallet(wallet = it) }) { visit ->
            val wallet = visit.wallet as PayingDeviceWallet
            val name = wallet.chain.wallet.name
            clears()
            wentBackToReview(visit, listOf(FIRST_TX.txid), name)
            aReadEnds(wallet)
            settle()
            saysOnlyThatItIsOut(name)
            assertFalse(takesATap("cta_hw_review_sign"), "$name: ${buttons()}")
            assertEquals(SendPage.Review to 0, visit.at to visit.opened, name)
            assertEquals(emptyList(), wallet.holds(), "$name: its new draft is gone too")
        }
    }

    @Test
    fun aDraftThatFailsAfterADevicesSignPageWentBackSaysSoAndIsMadeAgain(): Unit = runBlocking {
        postedHere(devices.map { PayingDeviceWallet(wallet = it) }) { visit ->
            val wallet = visit.wallet as PayingDeviceWallet
            val name = wallet.chain.wallet.name
            val request = wallet.form.request
            wallet.onBuild = fails
            clears()
            until("not_quoted")
            settle()
            assertEquals(SendPage.Review to 1, visit.at to visit.leftSign, name)
            assertEquals(listOf("not_quoted", "cta_hw_review_redraft"), tags().filter { it in saidOfAPost }, "$name: ${texts()}")
            assertFalse(takesATap("cta_hw_review_sign"), "$name: ${buttons()}")
            assertEquals(request, wallet.form.request, "$name: what was typed")
            wallet.onBuild = {}
            tap("cta_hw_review_redraft")
            wentBackToReview(visit, listOf(FIRST_TX.txid), "$name, drafted again")
        }
    }

    /**
     * The whole app over its own core, whose node refuses every connection. So no payment is drafted, signed or posted here, and the debug catalog
     * opens Review and Sign over the typed form. The guard is one of an older build that kept no txid, which goes on the user's word with no node.
     */
    @OptIn(ExperimentalForeignApi::class)
    @Test
    fun aClearOnADevicesSignPageOfTheAppLandsOnReviewOverSendWithBackInTheSameFrameToo(): Unit = runBlocking {
        setenv("MEBIT_TEST_MODE", "1", 1) // shows the catalog's link
        try {
            for (device in devices) for (backToo in listOf(false, true)) {
                val where = "${device.name}, Back in the same frame: $backToo"
                val phone = Phone()
                phone.book.edit { it.copy(hardware = listOf(device), lastHardwareNumber = 1) }
                phone.guards.text = "${device.guardKey}  1000\n"
                Screen(phone, Stop(MovieRoute.HardwareHome, Place.FIRST, hardware = device.id), height = 6_000).run {
                    // Home's read takes the guard from the phone, and gives it up when the page is left before.
                    until("cta_s1_retry")
                    tap("cta_s1_send")
                    type("s4_address", PAYEE)
                    type("s4_amount", "0.001")
                    for ((route, page) in listOf(MovieRoute.HardwareReview to "screen_hw/review", MovieRoute.HardwareSign to "screen_hw/sign")) {
                        settle()
                        tap("open_catalog")
                        tap("catalog_${route.path}")
                        until(page)
                    }
                    tap("unconfirmed_clear")
                    settle()
                    val back = tapOf("back")
                    tapOf("unconfirmed_clear_confirm")()
                    if (backToo) {
                        withTimeout(10.seconds) { while (phone.guards.text != null) delay(1) }
                        back()
                    }
                    until("screen_hw/review")
                    untilQuoted()
                    assertEquals(null, phone.guards.text, "$where: the guard is gone")
                    assertFalse("screen_hw/sign" in tags(), "$where: ${tags()}")
                    assertEquals(groupedAddress(PAYEE).text, text("send_to"), where)
                    assertTrue("0.001" in texts().joinToString(" "), "$where: ${texts()}")
                    assertEquals(emptyList(), tags().filter { it in listOf("send_unknown", "error", "guard_not_saved", "earlier_payment") || it.startsWith("unconfirmed_") }, "$where: ${texts()}")
                    tap("back")
                    until("s4_address")
                    settle()
                    assertFalse("screen_hw/review" in tags() || "screen_hw/sign" in tags(), "$where: Back from Review is Send: ${tags()}")
                    assertEquals(listOf(PAYEE, "0.001"), form(), where)
                    tap("back")
                    until("screen_hw/home")
                    close()
                }
            }
        } finally {
            unsetenv("MEBIT_TEST_MODE")
        }
    }

    /** The clear's confirm of the guard [chain], open on a page of [width] x [height] at [fontScale] in the app's own font, for each kind of wallet. */
    private suspend fun confirmsOf(chain: List<String>, width: Int, height: Int, fontScale: Float, check: suspend Screen.(SendCase, String) -> Unit) {
        val replaces = if (chain.size > 1) " " + chain.dropLast(1).joinToString(",") else ""
        for (case in sendCases(node = KNOWS_NOTHING) { "$it ${chain.last()} 1000 ${if (chain.last() == SIGNED_TXID) SIGNED_HEX else OTHER_SIGNED_HEX}$replaces\n" }) {
            Screen(height, width, fontScale) { MebitTheme { case.content() } }.run {
                until("unconfirmed_clear")
                settle()
                lookFor("unconfirmed_clear")
                press("unconfirmed_clear")
                settle()
                rest()
                check(case, "${case.name}, ${chain.size} txid, $width x $height, text x$fontScale")
                close()
            }
        }
    }

    private val threeOfAChain = listOf(CANCEL_TX.txid, SIGNED_TXID, OTHER_SIGNED_TXID)
    private val chainWarning = "กดต่อเมื่อตรวจใน explorer แล้วว่าไม่มีธุรกรรมใดในนี้ ถ้ามีรายการใดส่งไปแล้วจะจ่ายซ้ำ"
    private val clearFailed = "ล้างสถานะการส่งครั้งก่อนไม่สำเร็จ ลองใหม่ภายหลัง"

    // The card of three txids is taller than the page of a phone 320 dp wide, and ยกเลิก was under its edge.
    @Test
    fun theConfirmOfAChainOpensAtItsWarningAndBothButtonsOnThe320DpPhoneAndSaysThereThatItFailed(): Unit = runBlocking {
        for (height in listOf(640, 568)) confirmsOf(threeOfAChain, 320, height, 1f) { case, where ->
            val ways = listOf("unconfirmed_clear_confirm", "unconfirmed_clear_cancel")
            assertTrue(textInView(chainWarning), "$where: ${textsInView()}")
            assertEquals(ways, ways.filter { inView(it) }, "$where: ${textsInView()}")
            case.guards.failWrite = true
            repeat(2) { again ->
                if (again > 0) scroll(toEnd = false)
                lookFor(ways[0])
                press(ways[0])
                until("unconfirmed_clear_failed")
                settle()
                rest()
                assertEquals(clearFailed, text("unconfirmed_clear_failed"), where)
                assertTrue(inView("unconfirmed_clear_failed") && inView(ways[1]), "$where, try ${again + 1}: ${textsInView()}")
            }
            press(ways[1])
            settle()
            assertFalse(ways.any { it in tags() }, "$where: ยกเลิก closes it")
        }
    }

    // The warning and its two buttons fill such a page. The line of a clear that failed leaves ยกเลิก a scroll away.
    @Test
    fun withTheLargestTextAChainsConfirmOpensAtItsWarningAndBothButtonsToo(): Unit = runBlocking {
        for ((width, height) in listOf(320 to 568, 360 to 640)) confirmsOf(threeOfAChain, width, height, 2f) { case, where ->
            val ways = listOf("unconfirmed_clear_confirm", "unconfirmed_clear_cancel")
            assertTrue(textInView(chainWarning), "$where: ${textsInView()}")
            assertEquals(ways, ways.filter { inView(it) }, "$where: ${textsInView()}")
            case.guards.failWrite = true
            press("unconfirmed_clear_confirm")
            until("unconfirmed_clear_failed")
            settle()
            rest()
            assertTrue(inView("unconfirmed_clear_failed"), "$where: ${textsInView()}")
            lookFor("unconfirmed_clear_cancel")
            press("unconfirmed_clear_cancel")
            settle()
            assertFalse("unconfirmed_clear_cancel" in tags(), "$where: ยกเลิก closes it")
        }
    }

    @Test
    fun theConfirmOfOneTxidShowsWholeOnThe360And393DpPhones(): Unit = runBlocking {
        val warning = "กดต่อเมื่อตรวจใน explorer แล้วว่าไม่มีธุรกรรมนี้ ถ้าส่งไปแล้วจะจ่ายซ้ำ"
        for ((width, height) in listOf(360 to 640, 393 to 852)) confirmsOf(listOf(SIGNED_TXID), width, height, 1f) { _, where ->
            val tags = partsOf("unconfirmed_clear_txid_0") + "unconfirmed_clear_confirm" + "unconfirmed_clear_cancel"
            assertEquals(tags, tags.filter { inView(it) }, "$where: ${textsInView()}")
            assertTrue(textInView(warning), "$where: ${textsInView()}")
        }
    }

    // Three buttons that all read คัดลอก tell a screen reader nothing. What stands on the screen does not change.
    @Test
    fun theCopyButtonsOfAChainSayWhichTxidTheyCopyAndTheOneOfASinglePaymentSaysWhatItShows(): Unit = runBlocking {
        confirmsOf(threeOfAChain, 393, 1_400, 1f) { _, where ->
            val buttons = List(3) { "cta_copy_unconfirmed_clear_txid_$it" }
            fun says(copied: Int?) {
                val words = List(3) { if (it == copied) "คัดลอกแล้ว" else "คัดลอก" }
                assertEquals(words.mapIndexed { i, word -> "$word txid ${i + 1} จาก 3" }, buttons.map { readOut(it) }, "$where: what is read, copied $copied")
                assertEquals(words, buttons.map { text(it) }, "$where: what is shown, copied $copied")
            }
            says(null)
            for (i in listOf(1, 0, 2)) {
                copy(buttons[i])
                says(i)
            }
            untilSays(buttons[2], "คัดลอก")
            says(null)
        }
        confirmsOf(listOf(SIGNED_TXID), 393, 1_400, 1f) { _, where ->
            val button = "cta_copy_unconfirmed_clear_txid_0"
            assertEquals("คัดลอก" to "คัดลอก", readOut(button) to text(button), where)
            copy(button)
            assertEquals("คัดลอกแล้ว" to "คัดลอกแล้ว", readOut(button) to text(button), where)
        }
    }

    /** The two buttons of the dialog of a refused wallet file. */
    private val noticeButtons = listOf("import_problem_again", "import_problem_ok")

    /** The status bar and the navigation bar of an Android phone with three buttons, as the system reports them to every window. */
    @OptIn(InternalComposeUiApi::class)
    private class Bars(top: Int = 24, bottom: Int = 48) : PlatformWindowInsets {
        override val systemBars: PlatformInsets = PlatformInsets(getTop = { top }, getBottom = { bottom })

        // The window of a dialog ends at the bars, so what stands in it hears of none.
        override fun excluding(safeInsets: Boolean, ime: Boolean): PlatformWindowInsets = if (safeInsets) Bars(0, 0) else this
    }

    /**
     * The dialog that says [problem] alone on a screen of [width] x [height] at [fontScale] with [bars], as the wallet's scanner shows it. [heard]
     * takes the tag of each button that was tapped.
     */
    @OptIn(InternalComposeUiApi::class)
    private suspend fun notice(problem: ImportProblem, width: Int, height: Int, fontScale: Float, heard: MutableList<String>, bars: Bars = Bars(0, 0)): Screen = Screen(height, width, fontScale) {
        CompositionLocalProvider(LocalPlatformWindowInsets provides bars) {
            MebitTheme {
                NoticeDialog(tag = "import_problem", title = problem.title, body = problem.body) {
                    NoticeButton("สแกนใหม่", noticeButtons[0], filled = true) { heard += noticeButtons[0] }
                    Spacer(modifier = Modifier.height(8.dp))
                    NoticeButton("เข้าใจแล้ว", noticeButtons[1], filled = false) { heard += noticeButtons[1] }
                }
            }
        }
    }.apply {
        settle()
        rest()
    }

    // At the largest text on the smallest screen the text took the room of the buttons, and the dialog closes with nothing else.
    @Test
    fun bothButtonsOfANoticeDialogKeepTheirHeightAndTakeATapOnEveryScreen(): Unit = runBlocking {
        val screens = listOf(320 to 568, 360 to 640, 375 to 667, 393 to 852)
        val others = listOf(WalletFileRead.Unsupported("sh(wsh(sortedmulti()"), WalletFileRead.AddressMismatch("a", "b"), WalletFileRead.Unreadable("why"))
        val all = screens.flatMap { screen -> listOf(1f, 1.5f, 2f).map { Triple(WalletFileRead.WrongNetwork, screen, it) } } + others.map { Triple(it, screens[0], 2f) }
        for ((read, screen, fontScale) in all) {
            val problem = assertNotNull(problemOf(read, KeyNetwork.TEST))
            val (width, height) = screen
            val where = "${problem.title}, $width x $height, text x$fontScale"
            val heard = mutableListOf<String>()
            notice(problem, width, height, fontScale, heard).run {
                assertTrue(inView("import_problem/title"), "$where: it opens at its title")
                if (screen != screens[0] || fontScale < 2f) assertEquals(noticeButtons, noticeButtons.filter { inView(it) }, "$where: it fits, so nothing scrolls")
                for (tag in noticeButtons) {
                    if (!inView(tag)) flickToEnd("import_problem")
                    assertTrue(whole(tag, 48), "$where: $tag")
                    press(tag)
                }
                close()
            }
            assertEquals(noticeButtons, heard, where)
        }
    }

    // Under a bar of the system a word cannot be read and a button takes no tap. Where the dialog fits, the bars move nothing.
    @Test
    fun aNoticeDialogStaysBetweenTheBarsOfTheSystem(): Unit = runBlocking {
        val problem = assertNotNull(problemOf(WalletFileRead.WrongNetwork, KeyNetwork.TEST))
        for ((width, height) in listOf(320 to 568, 360 to 640, 393 to 852)) for (fontScale in listOf(1f, 2f)) {
            val where = "$width x $height, text x$fontScale"
            val plain = notice(problem, width, height, fontScale, mutableListOf()).run {
                (top("import_problem/title") to noticeButtons.all { inView(it) }).also { close() }
            }
            val heard = mutableListOf<String>()
            notice(problem, width, height, fontScale, heard, Bars()).run {
                assertTrue(top("import_problem/title") >= 24, "$where: ${top("import_problem/title")}")
                if (noticeButtons.all { inView(it) }) assertEquals(plain.first, top("import_problem/title"), "$where: it fits, so it stays in the middle")
                else flickToEnd("import_problem")
                for (tag in noticeButtons) {
                    assertTrue(whole(tag, 48, keyboard = 48), "$where: $tag")
                    press(tag)
                }
                close()
            }
            assertEquals(noticeButtons, heard, where)
        }
    }

    // On the wallet list the dialog has a window of its own.
    @OptIn(InternalComposeUiApi::class)
    @Test
    fun aRefusedWalletFileOnTheWalletListIsLeftWithItsButtonAtTheLargestTextToo(): Unit = runBlocking {
        val phone = phoneWithAKeyAndNoWallet()
        for ((width, height) in listOf(320 to 568, 360 to 640)) for (fontScale in listOf(1f, 2f)) {
            var problem by mutableStateOf(problemOf(WalletFileRead.WrongNetwork, KeyNetwork.TEST))
            val where = "$width x $height, text x$fontScale"
            Screen(height, width, fontScale) {
                CompositionLocalProvider(LocalPlatformWindowInsets provides Bars()) {
                    MebitTheme {
                        VaultListScreen(
                            VaultDraft(), phone.book, emptyList(), { null }, { null }, phone.wallets.at(Place.FIRST).session, null, null, {}, {}, {}, {}, {}, {},
                            importProblem = problem, onProblemClear = { problem = null },
                        )
                    }
                }
            }.run {
                until("import_problem_ok")
                rest()
                assertTrue(inView("import_problem/title"), "$where: it opens at its title")
                if (noticeButtons.any { !inView(it) }) flickToEnd("import_problem")
                for (tag in noticeButtons) assertTrue(whole(tag, 48, keyboard = 48), "$where: $tag")
                press("import_problem_ok")
                settle()
                assertFalse("import_problem" in tags(), "$where: the dialog is gone")
                close()
            }
        }
    }

    /** GitHub issues #119, #122 and #125 on one screen: the payment that may be out and the key that did not open, each with its own way on. */
    @Test
    fun sendSaysBothThatAPaymentMayBeOutAndThatTheKeyDidNotOpen(): Unit = runBlocking {
        for (answer in listOf(ReadResult.KeyGone, ReadResult.Unavailable(Why.TryLater))) for (damaged in listOf(false, true)) {
            val story = "$answer, damaged=$damaged"
            val panel = if (damaged) "PAYMENT RECORD DAMAGED" else "PAYMENT UNCONFIRMED"
            val phone = phoneWithAKeyThatDidNotOpen(answer)
            val wallet = phone.book.current.singleSigs.single { it.id == "sig_2" }
            val file = FakePlainFile().apply { text = if (damaged) "garbage\n" else "${wallet.fingerprint} $SIGNED_TXID 900 $SIGNED_HEX\n" }
            val singleSigs = SingleSigWallets(
                phone.book, phoneKeys = { phone.wallets.listed }, notKept = phone.wallets::notKept, unopened = { phone.wallets.unopened },
                payments = PendingPayments(file),
                core = DescribedCore(
                    lastReceive = { _, _ -> RAW_KEY_ADDRESS },
                    snapshot = { _, n -> HotWalletSnapshot(RAW_KEY_ADDRESS, 80_000uL, 80_000uL, n, HotScan.COMPLETE) },
                    history = { _, _ -> emptyList() },
                    detail = { _, _, _ -> null },
                    postHex = { _, _, _ -> error("nothing is posted") },
                    feeTiers = { error("no network") },
                    findTx = KNOWS_NOTHING,
                ),
            )
            val chain = singleSigs.chain(wallet).apply { refresh() }
            val draft = SendDraft().apply {
                destination = PUBLIC_ACCOUNTS.getValue(AddressType.TAPROOT).receive0
                setAmountInSats(10_000L)
            }
            Screen { S4SendScreen(chain, draft, QuoteCache({ null }, { 0L }), { false }, { false }, {}, {}, null, {}) }.run {
                until("unconfirmed_clear")
                settle()
                assertTrue("missing_key_banner" in tags() && panel in texts(), "$story: ${texts()}")
                neverCallsTheKeyGone(story)
                assertFalse(takesATap("cta_s4_review"), story)
                assertEquals(!damaged, "unconfirmed_repost" in tags(), "$story: only kept bytes can go again")
                for (tag in listOf("unconfirmed_bump", "unconfirmed_cancel")) assertFalse(tag in tags(), "$story: $tag needs the key")

                tap("unconfirmed_clear")
                tap("unconfirmed_clear_confirm")
                settle()
                assertFalse("send_issue" in tags() || "unconfirmed_clear_failed" in tags(), "$story: one clear is enough, ${texts()}")
                assertTrue("missing_key_banner" in tags(), "$story: the key is what is left")
                assertFalse(takesATap("cta_s4_review"), "$story: and it still stops the payment")
                close()
            }
        }
    }

    @Test
    fun appLockAfterAFirstImportOffersNoWayBack(): Unit = runBlocking {
        val phone = Phone()
        val screen = Screen(phone, Stop(MovieRoute.Welcome, Place.FIRST))
        screen.tap("cta_import")
        assertTrue("back" in screen.tags(), "before the key is saved the import can still be left")
        screen.tap("seed_slot_0")
        screen.type("seed_input", PUBLIC_WORDS_24.joinToString(" ") + " ")
        screen.settle()
        screen.tap("cta_import_seed")
        screen.until("screen_onboarding/app-lock")
        assertEquals(SaveState.Saved, phone.wallets.at(Place.FIRST).session.saved, "the key is on the phone already")
        assertFalse("eyebrow" in screen.tags(), "an import counts no steps")
        assertFalse("back" in screen.tags(), "Back would leave a saved key behind and every later create or import refused, but App Lock shows ${screen.tags()}")
        screen.close()
    }

    @Test
    fun aPhoneKeyWithNoWalletOpensNoSingleSigScreen(): Unit = runBlocking {
        val phone = phoneWithAKeyAndNoWallet()
        val noWallet = shows(phone, MovieRoute.HardwareHome)
        val routes = listOf(
            MovieRoute.S1HomeSingleSig, MovieRoute.S2ReceiveBackupGate, MovieRoute.S3Receive, MovieRoute.S4Send, MovieRoute.S5ReviewSign,
            MovieRoute.S6Sent, MovieRoute.S6SentSlip, MovieRoute.S6SentBlock, MovieRoute.S6SentPoster, MovieRoute.S7History, MovieRoute.S8TxDetail,
        )
        val opened = routes.associateWith { shows(phone, it) - noWallet.toSet() }.filterValues { it.isNotEmpty() }
        assertTrue(opened.isEmpty(), "no wallet was created, yet these screens show one: ${opened.entries.joinToString { "${it.key} ${it.value}" }}")
    }

    @Test
    fun theHardwareAddressTypeStepGoesOnOnlyWithADevicesKey(): Unit = runBlocking {
        val phone = phoneWithAKeyAndNoWallet()
        val alone = Screen(phone, Stop(MovieRoute.HardwareAddressType, Place.FIRST)).apply { settle() }
        assertFalse(alone.takesATap("cta_hw_address_type"), "a phone key is no device to go on with")
        alone.close()

        // The way a user reaches the step: the Jade picked in Choose Key, beside the phone key that it offers first.
        phone.book.edit { it.copy(keys = listOf(JADE)) }
        val choose = Screen(phone, Stop(MovieRoute.ChooseKey, Place.FIRST))
        choose.tap("pick_${JADE.id}")
        choose.tap("cta_choose_key_next")
        choose.until("screen_vault/hw-address-type")
        choose.settle()
        assertTrue(choose.takesATap("cta_hw_address_type"), "the Jade picked in the Keyring beside the phone key is the device")
        choose.close()
    }

    @Test
    fun theHardwareReadKeyStepNeverReadsAPhoneKey(): Unit = runBlocking {
        val phone = phoneWithAKeyAndNoWallet()
        // The tab bar belongs to the wallet screens and is hidden inside a create step, so only what the step itself shows is compared.
        suspend fun step(route: MovieRoute) = shows(phone, route).filterNot { it.startsWith("tab_") }
        assertEquals(step(MovieRoute.HardwareHome), step(MovieRoute.HardwareReadKey), "there is no device to read")
    }

    /** The create wizard from its first screen to Review, with the 2-of-3 of the phone key and [others] picked. */
    private suspend fun review(phone: Phone, others: List<SavedKey>, height: Int = 1_400): Screen {
        phone.book.edit { it.copy(keys = others) }
        val own = assertNotNull(phone.wallets.at(Place.FIRST).session.ownKey())
        return Screen(phone, Stop(MovieRoute.Policy, Place.FIRST), height = height).apply {
            tap("cta_policy_next")
            (listOf(own) + others).forEach { tap("pick_${it.id}") }
            tap("cta_choose_next")
            tap("cta_script_next")
            until("screen_vault/review")
            settle()
        }
    }

    // Issue #29: a wallet of a key this phone holds in memory only would outlive the key.
    @Test
    fun reviewStaysOpenAndSaysSoForAKeyThePhoneDidNotSaveAndTheNextTapMakesTheWallet(): Unit = runBlocking {
        val phone = Phone()
        val store = phone.shelf.places.getValue(Place.FIRST)
        store.write = WriteResult.Unavailable(Why.Other)
        val session = phone.wallets.at(Place.FIRST).session
        session.restoreFromWords(PUBLIC_WORDS_12)
        session.endFirstSetup()
        assertEquals(SaveState.NotSaved, session.saved)
        phone.book.sync()

        val screen = review(phone, otherPhones())
        assertFalse("error" in screen.tags(), "no line before a tap")
        repeat(2) {
            screen.tap("cta_create_vault")
            screen.settle()
            assertTrue("screen_vault/review" in screen.tags(), "Review stays open: ${screen.tags()}")
            assertEquals("ยังสร้างไม่ได้ · บันทึกกุญแจ “มือถือของฉัน” ลงเครื่องไม่สำเร็จ กดสร้างอีกครั้งเพื่อลองใหม่", screen.text("error"))
            assertEquals(emptyList(), phone.book.current.vaults)
        }

        // The line names the reason of the last try, which can change between taps.
        store.write = WriteResult.Unavailable(Why.NoScreenLock)
        screen.tap("cta_create_vault")
        screen.settle()
        assertEquals("ยังไม่ได้บันทึกกุญแจไว้ในเครื่อง · ตั้งรหัสล็อกหน้าจอ แล้วเปิดแอปอีกครั้ง", screen.text("error"))

        store.write = null
        screen.doubleTap("cta_create_vault")
        screen.until("cta_open_vaults")
        screen.close()
        val made = phone.book.current.vaults.single()
        val (_, later) = phone.relaunch()
        later.book.sync()
        assertEquals(listOf(made), later.book.current.vaults)
        assertEquals(listOf(PUBLIC_FINGERPRINT), later.wallets.listed.map { it.session.fingerprint }, "with its key")
    }

    @Test
    fun onASmallScreenTheRefusalIsInViewOverTheButton(): Unit = runBlocking {
        val phone = phoneWithAKeyAndNoWallet()
        val store = phone.shelf.places.getValue(Place.FIRST)
        store.write = WriteResult.Unavailable(Why.TryLater)
        phone.wallets.lockRead(lockPresent = false) // the lock was removed and set again, and the save that owes has not worked
        val screen = review(phone, otherPhones(), height = 640)
        screen.tap("cta_create_vault")
        screen.settle()
        for (tag in listOf("error", "cta_create_vault")) assertTrue(screen.inView(tag), "$tag is in view")
        assertTrue(screen.top("error") < screen.top("cta_create_vault"), "the line is over the button")
        assertEquals(emptyList(), phone.book.current.vaults)

        store.write = null
        screen.tap("cta_create_vault")
        screen.until("cta_open_vaults")
        screen.close()
        assertEquals(1, phone.book.current.vaults.size)
    }

    @Test
    fun theOneKeyWalletStepSaysTheSameAndItsNextTapMakesTheWallet(): Unit = runBlocking {
        val phone = phoneWithAKeyAndNoWallet()
        val store = phone.shelf.places.getValue(Place.FIRST)
        store.write = WriteResult.Unavailable(Why.TryLater)
        phone.wallets.lockRead(lockPresent = false)
        val screen = Screen(phone, Stop(MovieRoute.ChooseKey, Place.FIRST), height = 640)
        screen.tap("cta_choose_key_next")
        screen.tap("cta_single_sig_create")
        screen.until("error")
        assertEquals("ยังสร้างไม่ได้ · บันทึกกุญแจ “มือถือของฉัน” ลงเครื่องไม่สำเร็จ กดสร้างอีกครั้งเพื่อลองใหม่", screen.text("error"))
        assertEquals(emptyList(), phone.book.current.singleSigs)
        screen.settle()
        for (tag in listOf("error", "cta_single_sig_create")) assertTrue(screen.inView(tag), "$tag is in view on a small screen")
        assertTrue(screen.top("error") < screen.top("cta_single_sig_create"), "the line is over the button")

        store.write = null
        screen.tap("cta_single_sig_create")
        screen.until("screen_vault/single-sig-created")
        screen.close()
        assertEquals(PUBLIC_FINGERPRINT, phone.book.current.singleSigs.single().fingerprint)
    }

    @Test
    fun reviewOpensTheErrorScreenForKeysTheCoreRefuses(): Unit = runBlocking {
        val phone = phoneWithAKeyAndNoWallet()
        val screen = review(phone, listOf(otherPhones().first(), JADE)) // JADE's xpub is made up
        screen.tap("cta_create_vault")
        screen.until("screen_critical/t18")
        screen.close()
        assertEquals(emptyList(), phone.book.current.vaults)
    }

    /** What a page shows of a blocked search: the block's words, the button to the settings, whole on [this] screen, and no other failure's words. */
    private suspend fun Screen.saysTheBlock(block: ScanBlock, where: String) {
        until("cta_scan_settings")
        settle()
        assertEquals(1, texts().count { it == block.title }, "$block $where: ${texts()}")
        assertEquals(1, texts().count { it == block.message }, "$block $where: ${texts()}")
        assertEquals(listOf("ไปที่การตั้งค่า"), spoken("cta_scan_settings"), "$block $where")
        assertTrue(takesATap("cta_scan_settings") && inView("cta_scan_settings"), "$block $where: the button takes a tap")
    }

    @Test
    fun addKeySaysWhatBlocksTheSearchOffersTheSettingsAndFindsTheDeviceOnceItIsLifted(): Unit = runBlocking {
        for (block in ScanBlock.entries) {
            var blocked = true
            var asked = 0
            val store = KeyringStore(scan = { kind ->
                asked++
                if (blocked) throw ScanBlocked(block)
                if (kind == WalletKind.JADE) listOf(JADE_FOUND) else throw BleException.NotFound("no Safe 7")
            })
            val screen = Screen { HardwareWalletScreen(store, onEnrolled = {}, onUnsupported = {}, onBack = null, onOpenCatalog = {}) }
            screen.saysTheBlock(block, "on Add Key")
            assertEquals(1, asked, "$block: opening the page asks once")
            assertEquals("Bluetooth · ค้นหาไม่ได้", screen.text("hw_status"), "$block: the pill does not say that Bluetooth is on, or off")
            for (other in listOf("hw_none_found", "hw_bt_off_banner", "cta_hw_open_bluetooth", "cta_hw_jade")) assertFalse(other in screen.tags(), "$block: $other")
            blocked = false
            screen.tap("cta_hw_rescan")
            screen.until("cta_hw_jade")
            screen.settle()
            for (gone in listOf("hw_scan_issue", "cta_scan_settings")) assertFalse(gone in screen.tags(), "$block is lifted: $gone")
            screen.close()
        }
    }

    @Test
    fun addKeyWithBluetoothOffKeepsItsOwnWordsAndButton(): Unit = runBlocking {
        val store = KeyringStore(scan = { throw BleException.BluetoothOff("off") })
        val screen = Screen { HardwareWalletScreen(store, onEnrolled = {}, onUnsupported = {}, onBack = null, onOpenCatalog = {}) }
        screen.until("hw_bt_off_banner")
        assertEquals("Bluetooth ปิดอยู่ · เปิดเพื่อค้นหา", screen.text("hw_status"))
        assertTrue(screen.takesATap("cta_hw_open_bluetooth"))
        for (other in listOf("hw_scan_issue", "cta_scan_settings")) assertFalse(other in screen.tags(), other)
        screen.close()
    }

    /** The device's search of a sign page: [block] until it is null, then one device in range, which [reached] says shows the payment and which never answers. */
    private class Search(var block: ScanBlock?) {
        var asked = 0
        var reached = false
        val hardware = HardwareWallets(SavedVaults.memoryOnly(), scan = { kind ->
            asked++
            block?.let { throw ScanBlocked(it) }
            listOf(FoundWallet(kind, "ble-1", "device"))
        })
        val link = HardwareLink(null, KeyNetwork.TEST) {
            FakeDeviceLink { _, _, _ ->
                reached = true
                awaitCancellation()
            }
        }
    }

    private val reviewed = SpendReview("unsigned", "d".repeat(64), listOf(SpendOutput("tb1qdestination", 10_000uL)), 39_500uL, 500uL, emptyList(), 1u)

    /** [sign]'s page on a small screen for each block, then with the block lifted: ลองอีกครั้ง ([retry]) reaches the device. */
    private suspend fun signPageSaysEachBlock(where: String, retry: String, sign: suspend (Search) -> (@Composable () -> Unit)) {
        for (block in ScanBlock.entries) {
            val search = Search(block)
            val screen = Screen(content = sign(search))
            screen.saysTheBlock(block, where)
            assertEquals(1, search.asked, "$block $where: opening the page asks once")
            assertEquals("ไม่ได้", screen.text("hw_sign_status"), "$block $where")
            assertEquals("ไม่มีลายเซ็นถูกบันทึก · เงินยังไม่ถูกส่ง", screen.text("hw_sign_failed_line"), "$block $where")
            search.block = null
            screen.tap(retry)
            screen.until("hw_sign_details")
            screen.settle()
            assertEquals(2, search.asked, "$block $where")
            assertTrue(search.reached, "$block $where: the retry reaches the device")
            assertFalse("cta_scan_settings" in screen.tags(), "$block $where is lifted")
            screen.close()
        }
    }

    /** A one-key Jade wallet's sign page with a payment ready, whose device [search] finds. */
    private suspend fun oneKeySignPage(search: Search): @Composable () -> Unit {
        val core = DescribedCore(
            lastReceive = { _, _ -> RAW_KEY_ADDRESS },
            snapshot = { _, n -> HotWalletSnapshot(RAW_KEY_ADDRESS, 50_000uL, 50_000uL, n, HotScan.COMPLETE) },
            history = { _, _ -> emptyList() },
            draft = { _, _, _, _, _ -> reviewed },
            findTx = ASKS_NO_NODE,
        )
        val chain = DescribedWallet(PUBLIC_JADE_WALLET, PendingPayments(null), search.link, core, { 1_000L })
        chain.refresh()
        assertTrue(chain.draft("tb1qdestination", 10_000, 2))
        return { HardwareSignScreen(chain, "Jade ของฉัน", { search.hardware.nearest(WalletKind.JADE) }, false, SendDraft(), { false }, {}, {}, {}) }
    }

    /** A 2-of-2 wallet's sign page of its Safe 7 with a payment ready, whose device [search] finds. */
    private suspend fun severalKeySignPage(search: Search): @Composable () -> Unit {
        val keys = listOf(PUBLIC_FINGERPRINT.uppercase(), "BBBB0000")
        val vault = CreatedVault("vault_1", "Wallet 1", m = 2, n = 2, CustodyPolicy.PersonalCustody, "tb1qvaultreceive0", bsms = "", keyFingerprints = keys)
        val send = VaultSend(
            vault,
            PendingPayments(null),
            KeyNetwork.TEST,
            nowSeconds = { 1_000L },
            worker = EmptyCoroutineContext,
            core = DescribedCore(
                describe = { _, _ -> WalletShape(2u, keys.map { WalletKey(it.lowercase(), "m/48'/1'/0'/2'", "tpub") }, vault.address, 201uL) },
                draft = { _, _, _, _, _ -> reviewed.copy(needed = 2u) },
                findTx = ASKS_NO_NODE,
            ),
            link = search.link,
        )
        send.draft.destination = "tb1qdestination"
        send.draft.setAmountInSats(10_000)
        assertTrue(send.prepare())
        return { SignOnDeviceScreen(send, KeySigner.Device(0, WalletKind.TREZOR_SAFE7), emptyList(), search.hardware::nearest, { false }, sample = null, {}, {}, {}) }
    }

    @Test
    fun aOneKeyWalletsSignPageSaysWhatBlocksTheSearchAndReachesTheDeviceOnceItIsLifted(): Unit = runBlocking {
        signPageSaysEachBlock("on a one-key wallet's sign page", retry = "cta_hw_sign_retry", ::oneKeySignPage)
    }

    @Test
    fun aSeveralKeyWalletsSignPageSaysWhatBlocksTheSearchAndReachesTheDeviceOnceItIsLifted(): Unit = runBlocking {
        signPageSaysEachBlock("on a several-key wallet's sign page", retry = "cta_m3_retry", ::severalKeySignPage)
    }

    /** A device wallet whose guard file is damaged, with the [pages] from Send to its sign page, where [review] and [toSign] lead and [retry] asks again. */
    private class DamagedDeviceWallet(
        val name: String,
        val guards: FakePlainFile,
        val review: String,
        val toSign: List<String>,
        val retry: String,
        val pages: List<@Composable (onNext: () -> Unit) -> Unit>,
    )

    private fun damagedDeviceWallets(search: Search): List<DamagedDeviceWallet> {
        val keys = listOf(PUBLIC_FINGERPRINT.uppercase(), "BBBB0000")
        val saved = CreatedVault("vault_1", "Wallet 1", m = 2, n = 2, CustodyPolicy.PersonalCustody, "tb1qvaultreceive0", bsms = "", keyFingerprints = keys)
        fun core(needed: UByte) = DescribedCore(
            lastReceive = { _, _ -> RAW_KEY_ADDRESS },
            snapshot = { _, n -> HotWalletSnapshot(RAW_KEY_ADDRESS, 50_000uL, 50_000uL, n, HotScan.COMPLETE) },
            history = { _, _ -> emptyList() },
            detail = { _, _, _ -> null },
            feeTiers = { error("no network") },
            draft = { _, _, to, _, _ -> reviewed.copy(payments = listOf(SpendOutput(to, 10_000uL)), needed = needed) },
            describe = { _, _ -> WalletShape(2u, keys.map { WalletKey(it.lowercase(), "m/48'/1'/0'/2'", "tpub") }, saved.address, 201uL) },
            findTx = ASKS_NO_NODE,
        )
        val quotes = QuoteCache({ null }, { 0L })
        fun SendDraft.typed() = apply {
            destination = PUBLIC_ACCOUNTS.getValue(AddressType.TAPROOT).receive0
            setAmountInSats(10_000L)
        }
        val jadeGuards = FakePlainFile().apply { text = "not a guard file" }
        val jade = DescribedWallet(PUBLIC_JADE_WALLET, PendingPayments(jadeGuards), search.link, core(1u)) { NOW }
        val jadeDraft = SendDraft().typed()
        val vaultGuards = FakePlainFile().apply { text = "not a guard file" }
        val vault = VaultSend(saved, PendingPayments(vaultGuards), KeyNetwork.TEST, { NOW }, core = core(2u), link = search.link).apply { draft.typed() }
        return listOf(
            DamagedDeviceWallet(
                "a Jade's wallet", jadeGuards, "cta_s4_review", listOf("cta_s4_review", "cta_hw_review_sign"), "cta_hw_sign_retry",
                listOf(
                    { next ->
                        LaunchedEffect(Unit) { jade.refresh() }
                        HardwareSendScreen(jade, jadeDraft, quotes, { false }, next, {}, null, {})
                    },
                    { next -> HardwareReviewScreen(jade, jadeDraft, quotes, next, null, {}) },
                    { HardwareSignScreen(jade, "Jade ของฉัน", { search.hardware.nearest(WalletKind.JADE) }, false, jadeDraft, { false }, {}, {}, {}) },
                ),
            ),
            DamagedDeviceWallet(
                "a several-key wallet", vaultGuards, "cta_m1_review", listOf("cta_m1_review"), "cta_m3_retry",
                listOf(
                    { next -> VaultSendScreen(vault, quotes, { false }, next, {}, null, {}) },
                    { SignOnDeviceScreen(vault, KeySigner.Device(0, WalletKind.TREZOR_SAFE7), emptyList(), search.hardware::nearest, { false }, sample = null, {}, {}, {}) },
                ),
            ),
        )
    }

    @Composable
    private fun OneAfterAnother(pages: List<@Composable (onNext: () -> Unit) -> Unit>) {
        var at by remember { mutableStateOf(0) }
        key(at) { pages[at] { at++ } }
    }

    // A damaged payment record and then a search the phone blocks, on the way of one payment. Each says its own words, and neither brings the other back.
    @Test
    fun aDamagedRecordAndABlockedSearchOnOneWalletEachKeepTheirOwnWayOn(): Unit = runBlocking {
        for (block in ScanBlock.entries) for (n in 0..1) {
            val search = Search(block)
            val case = damagedDeviceWallets(search)[n]
            val where = "$block, ${case.name}"
            val screen = Screen { OneAfterAnother(case.pages) }
            screen.until("unconfirmed_clear")
            screen.settle()
            assertTrue("PAYMENT RECORD DAMAGED" in screen.texts(), "$where: ${screen.texts()}")
            assertFalse("cta_scan_settings" in screen.tags(), "$where: Send does not search")
            screen.tap("unconfirmed_clear")
            screen.tap("unconfirmed_clear_confirm")
            screen.settle()
            val cleared = case.guards.text
            for (tag in case.toSign) {
                screen.until(tag)
                screen.settle()
                screen.tap(tag)
            }
            screen.saysTheBlock(block, "on the sign page of ${case.name}")
            screen.speaksOfNoEarlierPayment(where)
            assertFalse(screen.tags().any { it.startsWith("unconfirmed_") }, "$where: ${screen.tags()}")
            assertEquals(cleared, case.guards.text, "$where: a search that never started holds no payment")

            search.block = null
            screen.tap(case.retry)
            screen.until("hw_sign_details")
            assertTrue(search.reached, "$where: the retry reaches the device")
            screen.close()

            val again = Screen { OneAfterAnother(case.pages) }
            again.until(case.review)
            again.settle()
            assertFalse("send_issue" in again.tags(), "$where, Send again: ${again.texts()}")
            assertTrue(again.takesATap(case.review), "$where, Send again: ตรวจสอบ takes a tap")
            again.close()
        }
    }

    /** What is left of a 360 x 640 dp phone's screen between a 24 dp status bar and a 48 dp navigation bar, with [content] at [fontScale]. */
    private suspend fun smallPhone(fontScale: Float, content: @Composable () -> Unit): Screen = Screen(height = 568, width = 360, fontScale = fontScale, content = content)

    /** [block]'s words and the button to the settings are whole in view as the page opens, with nothing scrolled. */
    private suspend fun Screen.opensOnTheBlock(block: ScanBlock, where: String) {
        until("cta_scan_settings")
        settle()
        assertTrue(textInView(block.title), "$block $where: the title is in view")
        assertTrue(textInView(block.message), "$block $where: the reason is in view")
        assertTrue(inView("cta_scan_settings"), "$block $where: the button is in view")
    }

    @Test
    fun aSmallPhoneOpensAddKeyOnWhatBlocksTheSearchAndTheWayToLiftIt(): Unit = runBlocking {
        for (block in ScanBlock.entries) for (fontScale in listOf(1f, 1.3f)) {
            val store = KeyringStore(scan = { throw ScanBlocked(block) })
            val screen = smallPhone(fontScale) { HardwareWalletScreen(store, onEnrolled = {}, onUnsupported = {}, onBack = {}, onOpenCatalog = {}) }
            screen.opensOnTheBlock(block, "on Add Key at text x$fontScale")
            assertTrue(screen.takesATap("cta_hw_rescan") && screen.inView("cta_hw_rescan"), "$block at text x$fontScale: search again is in view")
            screen.close()
        }
    }

    @Test
    fun aSmallPhoneOpensBothSignPagesOnWhatBlocksTheSearchAndTheWayToLiftIt(): Unit = runBlocking {
        val pages = mapOf<String, suspend (Search) -> (@Composable () -> Unit)>("a one-key wallet's" to ::oneKeySignPage, "a several-key wallet's" to ::severalKeySignPage)
        for ((whose, page) in pages) for (block in ScanBlock.entries) for (fontScale in listOf(1f, 1.3f)) {
            val screen = smallPhone(fontScale, page(Search(block)))
            screen.opensOnTheBlock(block, "on $whose sign page at text x$fontScale")
            screen.close()
        }
    }

    @Test
    fun aSearchThatFailedKeepsItsWordsUnderTheSteps(): Unit = runBlocking {
        for ((error, banner) in listOf(BleException.BluetoothOff("off") to "hw_bt_off_banner", BleException.Link("lost") to "hw_scan_issue")) {
            val store = KeyringStore(scan = { throw error })
            val screen = Screen { HardwareWalletScreen(store, onEnrolled = {}, onUnsupported = {}, onBack = null, onOpenCatalog = {}) }
            screen.until(banner)
            screen.settle()
            assertTrue(screen.top(banner) > screen.top("hw_steps"), "$error")
            assertFalse("cta_scan_settings" in screen.tags(), "$error")
            screen.close()
        }
    }

    /**
     * GitHub issue #166. A phone whose list held a one-key wallet, a Jade and App Lock's answer, at its next launch: the phone key opens,
     * and the list never will. The route is the one that launch opens at.
     */
    private suspend fun phoneWithAnOldListThatNeverOpens(): Pair<MovieRoute, Phone> {
        val phone = phoneWithAKeyAndNoWallet()
        phone.book.edit { it.copy(keys = listOf(JADE), singleSigs = listOf(walletOf("sig_1", phone.wallets.at(Place.FIRST).session)), lastSingleSigNumber = 1, appLock = true) }
        assertEquals(VaultsHealth.Ok, phone.book.health)
        phone.storage.dead = true
        return phone.relaunch()
    }

    /** The Wallet list of [phone], once it says that its old list never opens. */
    private suspend fun walletListOf(phone: Phone, owner: Biometrics = OwnerCheck(), height: Int = 1_400): Screen =
        Screen(phone, Stop(MovieRoute.VaultList, Place.FIRST), owner, height).apply {
            until("cta_start_list")
            settle()
        }

    private suspend fun Screen.startNewList() {
        tap("cta_start_list")
        tap("cta_start_list_confirm")
        settle()
    }

    /** What the Wallet list shows of an old list that never opens, by tag. */
    private fun Screen.saysOfTheOldList(): List<String> = tags().filter { it in setOf("vaults_notice", "cta_start_list", "remove_failed", "dialog_start_list", "vaults_empty") }

    @Test
    fun aListThatNeverOpensSaysSoAtTheStartAndOffersANewOneInTheApprovedWords(): Unit = runBlocking {
        val (route, phone) = phoneWithAnOldListThatNeverOpens()
        assertEquals(MovieRoute.VaultList, route)
        Screen(phone, Stop(route, Place.FIRST)).run {
            until("cta_start_list")
            settle()
            assertEquals(listOf("vaults_notice", "cta_start_list"), saysOfTheOldList(), "and never that there is no Wallet")
            assertEquals("ระบบล็อกของเครื่องเปิดรายการ Wallet เดิมไม่ได้อีกแล้ว กุญแจในเครื่องยังใช้ได้ และเหรียญไม่ได้ย้ายไปไหน", text("vaults_notice"))
            assertEquals(listOf("เริ่มรายการใหม่"), spoken("cta_start_list"))
            tap("cta_start_list")
            until("dialog_start_list")
            settle()
            for (line in listOf(START_LIST_TITLE, START_LIST_BODY)) assertEquals(1, texts().count { it == line }, "$line in ${texts()}")
            assertEquals(listOf("เริ่มรายการใหม่"), spoken("cta_start_list_confirm"))
            assertEquals(listOf("ยกเลิก"), spoken("cta_start_list_cancel"))
            close()
        }
    }

    @Test
    fun nothingIsDroppedBeforeTheConfirmAndTheOwnerCheckAndALaterTryClearsTheLineOfAFailedOne(): Unit = runBlocking {
        val (_, phone) = phoneWithAnOldListThatNeverOpens()
        val old = phone.storage.text
        val owner = OwnerCheck()
        walletListOf(phone, owner).run {
            tap("cta_start_list")
            tap("cta_start_list_cancel")
            settle()
            assertEquals(listOf("vaults_notice", "cta_start_list"), saysOfTheOldList(), "ยกเลิก closes the sheet")
            assertEquals(emptyList(), owner.asked, "and asks nothing")

            phone.storage.failDelete = true
            for ((answer, line) in listOf(
                BiometricResult.Failed to "ยืนยันตัวตนไม่สำเร็จ · ยังไม่ได้เริ่มรายการใหม่",
                BiometricResult.Cancelled to null,
                BiometricResult.LockedOut to "ยืนยันตัวตนไม่สำเร็จ · ยังไม่ได้เริ่มรายการใหม่",
                BiometricResult.Success to "เริ่มรายการใหม่ไม่สำเร็จ ลองอีกครั้ง",
            )) {
                owner.asked.clear()
                owner.answer = answer
                startNewList()
                assertEquals(listOf("เริ่มรายการ Wallet ใหม่"), owner.asked, "$answer: the owner sheet's reason")
                assertEquals(listOfNotNull("vaults_notice", "cta_start_list", "remove_failed".takeIf { line != null }), saysOfTheOldList(), "$answer")
                if (line != null) assertEquals(line, text("remove_failed"), "$answer")
                assertEquals(old, phone.storage.text, "$answer: the old list stays")
                assertEquals(0, phone.storage.deletes, "$answer")
            }

            phone.storage.failDelete = false
            startNewList()
            assertEquals(listOf("vaults_empty"), saysOfTheOldList(), "the new list is empty, and nothing speaks of the old one")
            close()
        }
        assertEquals(1, phone.storage.deletes)
        assertEquals(listOf(PUBLIC_FINGERPRINT), phone.relaunch().second.wallets.listed.map { it.session.fingerprint }, "the phone key stays")
    }

    @Test
    fun quickTapsOnTheConfirmStartOneNewList(): Unit = runBlocking {
        val (_, phone) = phoneWithAnOldListThatNeverOpens()
        val owner = OwnerCheck().apply { hold = CompletableDeferred() }
        walletListOf(phone, owner).run {
            tap("cta_start_list")
            doubleTap("cta_start_list_confirm")
            settle()
            startNewList() // the owner sheet is still up
            assertEquals(1, owner.asked.size, "one owner sheet for every tap")
            assertNotNull(owner.hold).complete(BiometricResult.Success)
            until("vaults_empty")
            settle()
            assertEquals(listOf("vaults_empty"), saysOfTheOldList())
            close()
        }
        assertEquals(1, phone.storage.deletes)
        assertEquals(1, phone.storage.writes - 1, "one write after the old list's own")
    }

    @Test
    fun aOneKeyWalletIsRefusedUntilTheNewListAndThenIsThereAtTheNextStart(): Unit = runBlocking {
        val (_, phone) = phoneWithAnOldListThatNeverOpens()
        suspend fun Screen.create() {
            tap("cta_vaults_add")
            tap("cta_add_new")
            tap("policy_single")
            tap("cta_policy_next")
            tap("cta_choose_key_next")
            tap("cta_single_sig_create")
        }
        walletListOf(phone).run {
            tap("tab_receive_send")
            until("choose_wallet_line")
            settle()
            assertEquals(START_LIST_FIRST, text("choose_wallet_line"))
            assertFalse(texts().any { it.endsWith(" ใบ") }, "no count says that there are no wallets: ${texts()}")
            tap("back")

            create()
            until("error")
            settle()
            assertEquals(START_LIST_FIRST, text("error"))
            assertTrue("screen_vault/single-sig-address-type" in tags(), "and no page says that a wallet was made: ${tags()}")
            repeat(3) { tap("back") }
            until("cta_start_list")

            startNewList()
            create()
            until("screen_vault/single-sig-created")
            settle()
            tap("cta_open_wallet")
            until("card_spending_sig_1")
            settle()
            assertEquals(emptyList(), saysOfTheOldList())
            tap("tab_receive_send")
            until("choose_sig_sig_1")
            settle()
            assertFalse("choose_wallet_line" in tags())
            tap("back")
            tap("tab_keys")
            until("screen_keys/keyring")
            tap("tab_wallets")
            until("card_spending_sig_1")
            close()
        }
        val (route, next) = phone.relaunch()
        assertEquals(MovieRoute.VaultList, route)
        Screen(next, Stop(route, Place.FIRST)).run {
            until("card_spending_sig_1")
            settle()
            assertEquals(emptyList(), saysOfTheOldList())
            close()
        }
        assertTrue(next.wallets.appLockInForce(next.book), "App Lock is on in the new list")
    }

    @Test
    fun aSeveralKeyWalletAndADeviceKeyAreRefusedWithTheWayOnAndNothingShowsAsSaved(): Unit = runBlocking {
        val (_, phone) = phoneWithAnOldListThatNeverOpens()
        phone.book.sync()
        review(phone, otherPhones()).run {
            tap("cta_create_vault")
            settle()
            assertTrue("screen_vault/review" in tags(), "Review stays open: ${tags()}")
            assertEquals(START_LIST_FIRST, text("error"))
            close()
        }
        assertEquals(emptyList(), phone.book.current.vaults)

        val store = KeyringStore(book = phone.book, openLink = { FakeDeviceLink(fingerprint = "cccc3333") })
        store.enrollHardware(JADE_FOUND)
        var matched = 0
        Screen { VerifyKeyScreen(store, onMatched = { matched++ }, onMismatch = {}, onReconnect = {}, onBack = {}, onOpenCatalog = {}) }.run {
            tap("cta_verify_match")
            until("error")
            assertEquals(START_LIST_FIRST, text("error"))
            assertEquals(0, matched, "Save Key stays open")

            assertTrue(phone.book.startOver())
            tap("cta_verify_match")
            settle()
            assertEquals(1, matched, "the same tap saves the key once the new list started")
            close()
        }
        val saved = phone.relaunch().second.also { it.book.sync() }.book.current.keys
        assertTrue(saved.any { it.fingerprint == "cccc3333" }, "$saved")
    }

    @Test
    fun aPhoneKeysRenameAndDeleteAreRefusedWithTheWayOnAndWorkOnceTheNewListStarted(): Unit = runBlocking {
        val (_, phone) = phoneWithAnOldListThatNeverOpens()
        val id = assertNotNull(phone.wallets.listed.single().session.ownKey()).id
        val owner = OwnerCheck()
        suspend fun Screen.rename() {
            tap("cta_more_$id")
            tap("menu_rename_$id")
            type("rename_field", "กุญแจแม่")
            tap("cta_rename_save")
            settle()
        }
        suspend fun Screen.delete() {
            tap("cta_more_$id")
            tap("menu_delete_$id")
            tap("cta_delete_key_confirm")
            settle()
        }
        walletListOf(phone, owner).run {
            tap("tab_keys")
            until("screen_keys/keyring")
            rename()
            assertEquals(START_LIST_FIRST, text("rename_error"))
            tap("cta_rename_cancel")
            settle()
            assertTrue("มือถือของฉัน" in texts() && "กุญแจแม่" !in texts(), "the old name stays: ${texts()}")
            delete()
            assertEquals(START_LIST_FIRST, text("delete_failed"))
            assertEquals(emptyList(), owner.asked, "refused before the owner sheet")
            assertTrue("key_$id" in tags(), "the key stays")

            tap("tab_wallets")
            startNewList()
            tap("tab_keys")
            until("screen_keys/keyring")
            settle()
            assertFalse("delete_failed" in tags(), "the refusal is gone")
            rename()
            assertFalse("sheet_rename" in tags(), "saved")
            assertTrue("กุญแจแม่" in texts(), "${texts()}")
            assertEquals("กุญแจแม่", phone.relaunch().second.also { it.book.sync() }.wallets.ownKeys().single().label, "at the next start")
            delete()
            assertFalse("key_$id" in tags(), "deleted: ${tags()}")
            close()
        }
    }

    @Test
    fun aListThatIsDamagedNewerUnansweredUnsavedOrGoodOffersNoNewOne(): Unit = runBlocking {
        val opens: Phone.() -> Unit = { storage.dead = false }
        for ((case, spoil, health) in listOf<Triple<String, Phone.() -> Unit, VaultsHealth>>(
            Triple("good", opens, VaultsHealth.Ok),
            Triple("damaged", { storage.dead = false; storage.text = "not a book" }, VaultsHealth.Damaged),
            Triple("a newer app's", { storage.dead = false; storage.text = "MV99\n" }, VaultsHealth.Newer),
            Triple("not answered for now", { storage.cannotAnswer = Why.TryLater }, VaultsHealth.Ok),
            Triple("not saved", { storage.dead = false; storage.failWrite = true; book.sync(); book.edit { it.copy(appLock = false) } }, VaultsHealth.SaveFailed),
        )) {
            val (_, phone) = phoneWithAnOldListThatNeverOpens()
            phone.spoil()
            Screen(phone, Stop(MovieRoute.VaultList, Place.FIRST)).run {
                until("screen_vaults")
                settle()
                assertEquals(health, phone.book.health, case)
                assertFalse("cta_start_list" in tags(), "$case: ${tags()}")
                assertEquals(health != VaultsHealth.Ok, "vaults_notice" in tags(), case)
                close()
            }
        }
    }

    /** The confirm of a new list, open on a phone whose page is [width] x [height] at [fontScale], in the app's own font and line heights. */
    private suspend fun startListSheet(phone: Phone, owner: Biometrics, width: Int, height: Int, fontScale: Float, before: suspend Screen.() -> Unit = {}): Screen =
        Screen(height = height, width = width, fontScale = fontScale) {
            MebitTheme {
                MebitNavHost(phone.wallets, Stop(MovieRoute.VaultList, Place.FIRST), vaults = phone.book, nodeSettings = NodeSettings(null, KeyNetwork.TEST, use = {}), biometrics = owner)
            }
        }.apply {
            until("cta_start_list")
            settle()
            before()
            tap("cta_start_list")
            until("cta_start_list_cancel")
            rest()
        }

    @Test
    fun onASmallPhoneWithLargeTextTheNoticeTheButtonAndTheSheetAreWhole(): Unit = runBlocking {
        for (fontScale in listOf(1f, 1.3f, 2f)) {
            val where = "at text x$fontScale"
            startListSheet(phoneWithAnOldListThatNeverOpens().second, OwnerCheck(), width = 360, height = 568, fontScale) {
                assertTrue(drawnWhole(text("vaults_notice")), "the notice $where")
                if (fontScale > 1.3f) scroll(toEnd = true)
                assertTrue(wholeButton("cta_start_list"), "the button $where")
            }.run {
                for (line in listOf(START_LIST_TITLE, START_LIST_BODY)) assertTrue(drawnWhole(line), "$line $where")
                for (tag in listOf("cta_start_list_confirm", "cta_start_list_cancel")) assertTrue(wholeButton(tag), "$tag $where")
                close()
            }
        }
    }

    // The largest text on the largest display size. The buttons come after the text, so a sheet cut at the page's end has none.
    @Test
    fun aConfirmSheetTallerThanThePageScrollsToItsButtonsAndItsConfirmWorks(): Unit = runBlocking {
        val (_, phone) = phoneWithAnOldListThatNeverOpens()
        startListSheet(phone, OwnerCheck(), width = 320, height = 497, fontScale = 2f).run {
            assertTrue(drawnWhole(START_LIST_TITLE), "the sheet opens at its title")
            swipe(START_LIST_BODY, by = -300f)
            assertTrue(endsOnScreen(START_LIST_BODY), "the end of the text")
            for (tag in listOf("cta_start_list_confirm", "cta_start_list_cancel")) assertTrue(wholeButton(tag), tag)
            press("cta_start_list_confirm")
            until("vaults_empty")
            close()
        }
        assertEquals(1, phone.storage.deletes)
    }

    // A sheet that fits closes on a gentle flick. One that is taller than the page scrolls, and closes on a quick one.
    @Test
    fun aSwipeDownOnAConfirmSheetsTextClosesItAndStartsNothing(): Unit = runBlocking {
        for ((case, width, height, fontScale, by) in listOf(
            Flick("the sheet fits, 30 dp", 360, 568, 1f, by = 30f),
            Flick("the sheet fits, 60 dp", 360, 568, 1f, by = 60f),
            Flick("the sheet is taller than the page, at its top", 320, 497, 2f, by = 200f),
        )) {
            val (_, phone) = phoneWithAnOldListThatNeverOpens()
            val owner = OwnerCheck()
            startListSheet(phone, owner, width, height, fontScale).run {
                // Now and then this host sees no speed at the lift and the sheet springs back, so the finger gets a few tries.
                repeat(5) { if ("dialog_start_list" in tags()) swipe(START_LIST_TITLE, by) }
                assertEquals(listOf("vaults_notice", "cta_start_list"), saysOfTheOldList(), case)
                close()
            }
            assertEquals(emptyList(), owner.asked, case)
            assertEquals(0, phone.storage.deletes, case)
        }
    }

    private data class Flick(val case: String, val width: Int, val height: Int, val fontScale: Float, val by: Float)

    /** The keyboard as the system reports it to every window. It covers the lowest [height] of the screen. */
    @OptIn(InternalComposeUiApi::class)
    private class Keyboard : PlatformWindowInsets {
        var height by mutableStateOf(0)
        override val ime: PlatformInsets = PlatformInsets(getBottom = { height })
    }

    /**
     * A sheet whose [buttons], each with the height it is drawn at, come after its text. [press] is the one that answers and [answer] what the
     * page then hears, [closed] what it hears when the sheet is swiped away, and [opener] the page's button that opens it.
     */
    private class LongSheet(
        val tag: String,
        val title: String,
        val buttons: Map<String, Int>,
        val press: String,
        val answer: String,
        val closed: String?,
        val heard: List<String>,
        val field: String? = null,
        val opener: String? = null,
        val content: @Composable () -> Unit,
    )

    /** The page of an unlock that found a newer mebit's wallet, whose Forget has the longest words. */
    private fun forgetSheet(): LongSheet {
        val shelf = FakeShelf().apply {
            places.getValue(Place.FIRST).run {
                probe = StoreProbe.Present
                read = ReadResult.Bytes(v1Bytes(version = 2), ANY_VERSION)
            }
        }
        val gate = WalletGateState(Phone(shelf).wallets)
        val heard = mutableListOf<String>()
        val buttons = mapOf("cta_forget_confirm" to 54, "cta_forget_cancel" to 40)
        return LongSheet("dialog_forget", "ลบกระเป๋าทั้งหมดออกจากเครื่องนี้ไหม", buttons, "cta_forget_confirm", "erased", closed = null, heard, opener = "cta_unlock_forget") {
            UnlockScreen(gate)
            LaunchedEffect(gate.boot) { if (gate.boot == Boot.Onboarding) heard += "erased" }
        }
    }

    /** [sheet] over an empty page, which takes it away at its first answer. */
    private fun sheetAlone(
        tag: String,
        title: String,
        buttons: Map<String, Int>,
        press: String,
        answer: String,
        closed: String,
        field: String? = null,
        sheet: @Composable (hears: (String) -> Unit) -> Unit,
    ): LongSheet {
        val heard = mutableStateListOf<String>()
        return LongSheet(tag, title, buttons, press, answer, closed, heard, field) { if (heard.isEmpty()) sheet { heard += it } }
    }

    private fun fingerprintSheet(): LongSheet {
        val session = OnboardingSession()
        val buttons = mapOf("cta_fingerprint_ok" to 54, "cta_fingerprint_reject" to 40)
        return sheetAlone("sheet_fingerprint", TestnetWordsCopy.title, buttons, "cta_fingerprint_ok", "ok", closed = "reject") { hears ->
            FingerprintSheet(session, TestnetWordsCopy, onConfirm = { hears("ok") }, onReject = { hears("reject") })
        }
    }

    private fun passphraseSheet(guard: () -> CaptureGuard = { SHOWN }): LongSheet {
        val buttons = mapOf("cta_passphrase_use" to 54, "cta_passphrase_none" to 40)
        return sheetAlone("sheet_passphrase", "Passphrase", buttons, "cta_passphrase_use", "use $TYPED", closed = "closed", field = "seed_passphrase_field") { hears ->
            PassphraseSheet("", ImportPassphraseCopy, guard(), onUse = { hears("use $it") }, onNone = { hears("none") }, onDismiss = { hears("closed") })
        }
    }

    private fun renameSheet(): LongSheet {
        val buttons = mapOf("cta_rename_cancel" to 54, "cta_rename_save" to 54)
        return sheetAlone("sheet_rename", "เปลี่ยนชื่อ Wallet", buttons, "cta_rename_save", "save $TYPED", closed = "closed", field = "rename_field") { hears ->
            RenameSheet(NameTarget.SingleSig("sig_1"), "Wallet 1", onSave = { hears("save $it").run { null } }, onDismiss = { hears("closed") })
        }
    }

    private fun longSheets(): List<LongSheet> = listOf(forgetSheet(), fingerprintSheet(), passphraseSheet(), renameSheet())

    /** [sheet] open and at rest on a page of [width] x [height] at [fontScale], in the app's own font, over a [keyboard] that is down until a test raises it. */
    @OptIn(InternalComposeUiApi::class)
    private suspend fun open(sheet: LongSheet, width: Int, height: Int, fontScale: Float, keyboard: Keyboard = Keyboard()): Screen =
        Screen(height = height, width = width, fontScale = fontScale) {
            CompositionLocalProvider(LocalPlatformWindowInsets provides keyboard) { MebitTheme { sheet.content() } }
        }.apply {
            sheet.opener?.let { tap(it) }
            until(sheet.press)
            rest()
        }

    /** The user taps [sheet]'s field, the [keyboard] comes up by [height], and they type. */
    private suspend fun Screen.typeIn(sheet: LongSheet, keyboard: Keyboard, height: Int) {
        val field = sheet.field ?: return
        focus(field)
        keyboard.height = height
        rest()
        type(field, TYPED)
        rest()
    }

    // The largest text on the largest display size, with the keyboard up where the sheet has a field. The buttons come after the text, so a sheet that cannot scroll has none.
    @Test
    fun aSheetTallerThanItsRoomScrollsToItsButtonsAndItsAnswerWorks(): Unit = runBlocking {
        for (sheet in longSheets()) {
            val keyboard = Keyboard()
            open(sheet, width = 320, height = 497, fontScale = 2f, keyboard).run {
                typeIn(sheet, keyboard, height = 260)
                assertFalse(sheet.buttons.all { (tag, tall) -> whole(tag, tall, keyboard.height) }, "${sheet.tag} is taller than its room")
                flickToEnd(sheet.tag)
                for ((tag, tall) in sheet.buttons) assertTrue(whole(tag, tall, keyboard.height), tag)
                press(sheet.press)
                settle()
                assertFalse(sheet.tag in tags(), "${sheet.press} closed the sheet")
                close()
            }
            assertEquals(sheet.answer, sheet.heard.firstOrNull(), sheet.press)
        }
    }

    // The sheet's room ends at the keyboard, not under it, or a field below that line stays hidden while the user types.
    @Test
    fun theKeyboardLeavesASheetsFieldInViewAndTypingMovesNothing(): Unit = runBlocking {
        for (sheet in longSheets()) {
            val field = sheet.field ?: continue
            val keyboard = Keyboard()
            open(sheet, width = 360, height = 568, fontScale = 2f, keyboard).run {
                focus(field)
                keyboard.height = 260
                rest()
                assertTrue(clear(field, keyboard.height), "$field is above the keyboard")
                val before = top(sheet.tag) to scrolledIn(sheet.tag)
                for (text in listOf("a", TYPED)) {
                    type(field, text)
                    rest()
                    assertEquals(before, top(sheet.tag) to scrolledIn(sheet.tag), "${sheet.tag} after $text")
                }
                close()
            }
        }
    }

    // A sheet that fits closes on a gentle flick. One that is taller than the page scrolls, and closes on a quick one.
    @Test
    fun aSwipeDownOnALongSheetsTitleClosesItAndAnswersNothingElse(): Unit = runBlocking {
        for (flick in listOf(
            Flick("the sheet fits, 30 dp", 360, 568, 1f, by = 30f),
            Flick("the sheet is taller than the page, at its top", 320, 497, 2f, by = 200f),
        )) for (sheet in longSheets()) {
            open(sheet, flick.width, flick.height, flick.fontScale).run {
                // As for a confirm sheet, this host now and then sees no speed at the lift.
                repeat(5) { if (sheet.tag in tags()) swipe(sheet.title, flick.by) }
                assertFalse(sheet.tag in tags(), "${sheet.tag}: ${flick.case}")
                close()
            }
            assertEquals(listOfNotNull(sheet.closed), sheet.heard.toList(), "${sheet.tag}: ${flick.case}")
        }
    }

    // A finger that scrolls back up goes on past the top. It means to scroll, so it closes nothing. A pull that closes a sheet starts at the top.
    @Test
    fun aFlickBackUpALongSheetKeepsItOpenWithWhatWasTypedAndAPullFromItsTopClosesIt(): Unit = runBlocking {
        val closed = mutableListOf<String>()
        for (sheet in longSheets()) {
            val keyboard = Keyboard()
            open(sheet, width = 320, height = 497, fontScale = 2f, keyboard).run {
                typeIn(sheet, keyboard, height = 260)
                for ((by, ms) in BACK_UP) {
                    scrollDown(sheet.tag, 100f)
                    assertTrue(scrolledIn(sheet.tag) >= 50f, "${sheet.tag} is scrolled down")
                    flickBack(sheet.tag, by, ms)
                    if (sheet.tag !in tags()) {
                        closed += "${sheet.tag} by $by dp in $ms ms"
                        break
                    }
                    sheet.field?.let { assertEquals(TYPED, held(it), "${sheet.tag} by $by dp in $ms ms") }
                }
                if (sheet.tag in tags()) {
                    scrollDown(sheet.tag, 0f)
                    // As for a confirm sheet, this host now and then sees no speed at the lift.
                    repeat(5) { if (sheet.tag in tags()) swipe(sheet.title, by = 200f) }
                    assertFalse(sheet.tag in tags(), "a pull from the top closes ${sheet.tag}")
                }
                close()
            }
            assertEquals(listOfNotNull(sheet.closed), sheet.heard.toList(), "${sheet.tag} answers nothing but its close")
        }
        assertEquals(emptyList(), closed, "a flick back up closed the sheet")
    }

    // A new or an imported key whose passphrase went with the sheet is another key, and only the row's empty circle says so.
    @OptIn(InternalComposeUiApi::class)
    @Test
    fun aPassphraseTypedOnASmallPhoneOutlivesAFlickBackUpItsSheetInCreateAndInImport(): Unit = runBlocking {
        for (way in listOf(listOf("cta_create", "cta_phone", "cta_backup", "seed_passphrase"), listOf("cta_import", "seed_passphrase"))) {
            val phone = Phone()
            val keyboard = Keyboard()
            Screen(height = 640, width = 360) {
                CompositionLocalProvider(LocalPlatformWindowInsets provides keyboard) {
                    MebitTheme { MebitNavHost(phone.wallets, Stop(MovieRoute.Welcome, Place.FIRST), vaults = phone.book, nodeSettings = NodeSettings(null, KeyNetwork.TEST, use = {}), biometrics = OwnerCheck()) }
                }
            }.run {
                for (tag in way) tap(tag)
                focus("seed_passphrase_field")
                keyboard.height = 300
                rest()
                type("seed_passphrase_field", TYPED)
                flickToEnd("sheet_passphrase")
                assertTrue(scrolledIn("sheet_passphrase") >= 50f, "the buttons are a scroll away, ${way.first()}")
                flickBack("sheet_passphrase", by = 150f, ms = 100)
                assertTrue("sheet_passphrase" in tags(), "the flick back closed the sheet and what was typed went with it, ${way.first()}")
                assertEquals(TYPED, held("seed_passphrase_field"))
                flickToEnd("sheet_passphrase")
                press("cta_passphrase_use")
                until("seed_passphrase_edit")
                close()
            }
        }
    }

    @Test
    fun aPassphraseSheetDrawsNothingWhileTheScreenIsCapturedScrolledOrNot(): Unit = runBlocking {
        var guard by mutableStateOf(SHOWN)
        val sheet = passphraseSheet { guard }
        val keyboard = Keyboard()
        open(sheet, width = 360, height = 568, fontScale = 2f, keyboard).run {
            typeIn(sheet, keyboard, height = 260)
            assertTrue(colours(sheet.tag).size > 1, "the words show")
            guard = CaptureGuard(CaptureClaim.HidesWhileRecording, hidden = true, screenshotTaken = false)
            settle()
            assertEquals(1, colours(sheet.tag).size, "captured")
            flickToEnd(sheet.tag)
            assertEquals(1, colours(sheet.tag).size, "captured, at the end of the scroll")
            guard = SHOWN
            settle()
            assertTrue(colours(sheet.tag).size > 1, "the buttons show after the capture")
            press(sheet.press)
            close()
        }
        assertEquals(listOf(sheet.answer), sheet.heard.toList(), "what was typed is kept")
    }

    /** Two keys of other phones, real ones, because this host reads them with the real core. */
    private fun otherPhones(): List<SavedKey> = (1..2).map { n ->
        val key = generateSoftwareMultisigKey("", KeyNetwork.TEST, n.toUInt())
        SavedKey("key_${n}_${key.masterFingerprint}", "Phone $n", key.masterFingerprint, key.xpub, key.derivationPath, KeySourceLabel.MebitOther, verified = true)
    }
}

private val JADE = SavedKey("key_1_aaaa0001", "Jade", "aaaa0001", "tpub-jade", "m/48'/1'/0'/2'", KeySourceLabel.Jade, verified = true)

/** The app's drawables and fonts read from `shared/composeResources`, because the build puts none beside a test executable. */
@OptIn(ExperimentalResourceApi::class, ExperimentalForeignApi::class)
internal object SourceResources : ResourceReader {
    private val folder: String = generateSequence(NSBundle.mainBundle.bundlePath) { it.substringBeforeLast('/', "").ifEmpty { null } }
        .map { "$it/shared/composeResources" }
        .first { NSFileManager.defaultManager.fileExistsAtPath(it) }

    override suspend fun read(path: String): ByteArray {
        val data = checkNotNull(NSData.dataWithContentsOfFile("$folder/" + path.substringAfter("com.mebit.app.resources/"))) { "no resource $path" }
        return checkNotNull(data.bytes).readBytes(data.length.toInt())
    }

    override suspend fun readPart(path: String, offset: Long, size: Long): ByteArray =
        read(path).copyOfRange(offset.toInt(), (offset + size).toInt())

    override fun getUri(path: String): String = "file://$folder/$path"
}

/** The three elements of the line [tag] of a transaction: its words, its copy button and the whole txid under them. */
private fun partsOf(tag: String): List<String> = listOf(tag, "cta_copy_$tag", "${tag}_full")

/** The phone's clipboard, standing in for the system's, which other programs on the simulator use too. */
private class FakeClipboard : Clipboard {
    /** Each text put on it, oldest first. */
    val taken = mutableListOf<String?>()

    override suspend fun getClipEntry(): ClipEntry? = null

    override suspend fun setClipEntry(clipEntry: ClipEntry?) {
        taken += clipEntry?.plainText()
    }

    override val nativeClipboard: NativeClipboard get() = error("no page here asks for the system's clipboard")
}

/** A node that takes every connection and answers none, as the host of the phone round did, until it is closed. */
@OptIn(ExperimentalForeignApi::class)
private class SilentNode : AutoCloseable {
    private val listener = socket(AF_INET, SOCK_STREAM, 0)
    val base: String

    init {
        val port = memScoped {
            val at = alloc<sockaddr_in>()
            at.sin_family = AF_INET.convert()
            at.sin_addr.s_addr = inet_addr("127.0.0.1")
            check(bind(listener, at.ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) == 0) { "no port" }
            check(listen(listener, 64) == 0) { "no listener" }
            val size = alloc<socklen_tVar>()
            size.value = sizeOf<sockaddr_in>().convert()
            check(getsockname(listener, at.ptr.reinterpret(), size.ptr) == 0) { "no name" }
            at.sin_port.toInt().let { (it and 0xff shl 8) or (it shr 8) } // the port is in network order
        }
        base = "https://127.0.0.1:$port/api"
    }

    override fun close() {
        platform.posix.close(listener)
    }
}

/** The testnet Native SegWit account of a public test phrase that no other test reads through the core, and [scanFile], the core's name for its scan. */
private class KeptWallet(val fingerprint: String, val xpub: String, val receive0: String, val receive4: String, private val scanFile: String) {
    /** Writes the scan that an earlier run left in [folder]: receive 0 to 3 were paid, and 4 is the address it handed out. */
    fun keepScanIn(folder: String) {
        val used = List(4) { 3 }
        val unused = List(20) { 0 }
        val text = """{"version":2,"wallet":"$scanFile","full":null,"handedOut":4,"chains":[{"proof":3,"seen":${used + unused}},{"proof":null,"seen":$unused}]}"""
        assertTrue(NSFileManager.defaultManager.createFileAtPath("$folder/$scanFile.json", text.encodeToByteArray().toNSData(), null))
    }
}

/** Derived outside this app from "legal winner thank ... yellow", "letter advice cage ... above" and "zoo zoo ... wrong". */
private val KEPT_WALLETS = listOf(
    KeptWallet(
        "b8688df1",
        "tpubDDA3frU31t8hSUKpX7UmhvJuDGG1r7UNzx85fQ49Xa15ax6Yby2sLQYCwCDWgdXQeb4iK8EZGKwRHDdKZTgvpHNi5WeUQn5ZBpEFSnM8FkE",
        "tb1qjgx204hxfwuse548jc34fjzg6ffq8pvrqwlex4",
        "tb1q5tqmjggqq6ea5f6mdsmr0lmal3ugz30npm3d89",
        "fe8228a5007656bdb954282b9e40f83dc98c2b38e44024e53dcc3e071c8e4e6a",
    ),
    KeptWallet(
        "28645006",
        "tpubDCnW3YAJzfsKCEVFC7an5tM48aqZnU7Ti2grDC8axwCrJSccWzYT3LDF5sNC5fcPpdcCU2LjKVLuPBB59AqEsbX1B1SfM9Jc46SaCizgixu",
        "tb1q8ks2gl5934232qeg44g2en0u948akr2umws9tv",
        "tb1q89a7peq04twd573v78eykxkw5u884527awlt08",
        "908b774ae36378d921bfddf59d44f7490854bf090d0281099228703a39758931",
    ),
    KeptWallet(
        "3f635a63",
        "tpubDCgYNDYFCZpc5H8LExm81BQd8YcpJndx14YXjFV5XZrFxexwZKMVAycjDvmdLJELb6NgeVAM4UyGbqVqqdATXQh5FnYkS4C9DkzmFc9A86Z",
        "tb1qc74th7kymdhva56ntt26yzzsn5ujz2wtqcyjz8",
        "tb1qkdqktnm0uplqap8zx8x7t29x499muhcm7s3n2g",
        "c67679fb73ffd6b1c96c7ec60d13c95617f7a033397a0438f09cfae7877a35d6",
    ),
)

/** Flicks back up a sheet that is scrolled down by 100, in dp and ms: two that go on past the top, and one that lifts before it and leaves the rest to its speed. */
private val BACK_UP = listOf(200f to 80, 200f to 160, 60f to 40)

/** What a test types in a sheet's field, and a screen that nothing captures. */
private const val TYPED = "abcd"
private val SHOWN = CaptureGuard(CaptureClaim.HidesWhileRecording, hidden = false, screenshotTaken = false)

private const val RAW_KEY_ADDRESS = "tb1qrawkeyaddress"

/** What an iPhone 15 leaves a page between its status bar and its home indicator, in dp, and the smaller page of the other small-screen tests. */
private const val IPHONE_15_PAGE = 759
private const val SMALL_PAGE = 640

/** How high Review and a device's sign page are when they show their answer without a scroll, and not all that comes under it. */
private const val TALL_REVIEW = 790
private const val TALL_SIGN = 640

/** What an iPhone 15's keyboard takes from that page. */
private const val KEYBOARD = 302

/** A good testnet address, which is a wrong one without its last letter. */
private const val ADDRESS = "tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx"

/** The payee of the payments typed on Send, the public Taproot account's first address. */
private val PAYEE = PUBLIC_ACCOUNTS.getValue(AddressType.TAPROOT).receive0

private val NODE_REFUSED = MobileSignerException.InvalidPsbtJson("invalid PSBT json: esplora post: bad-txns-inputs-missingorspent")

/** The phone clock as the user sends a payment on a page: 23 ต.ค. 2569 · 14:32 น. in Bangkok, the time on board 4.6. */
private const val PRESSED = 1_792_740_720L

/** The phone clock of a device's or a several-key wallet's send. */
private const val NOW = 1_790_000_000L

/** A 2-of-3 wallet the fake core describes. */
private val VAULT = CreatedVault(
    id = "vault_1",
    name = "Wallet 1",
    m = 2,
    n = 3,
    policy = CustodyPolicy.PersonalCustody,
    address = "tb1qvaultreceive0",
    bsms = "BSMS 1.0\nwsh(sortedmulti(2,[aaaa0000/48'/1'/0'/2']tpubA,[bbbb0000/48'/1'/0'/2']tpubB,[cccc0000/48'/1'/0'/2']tpubC))\n/0/*,/1/*\ntb1qvaultreceive0",
    keyFingerprints = listOf("AAAA0000", "BBBB0000", "CCCC0000"),
)

/** The confirm of a new list, in the approved words. */
private const val START_LIST_TITLE = "เริ่มรายการ Wallet ใหม่ไหม"
private const val START_LIST_BODY =
    "Wallet เดิมและกุญแจ Jade กับ Safe 7 ต้องเพิ่มกลับเอง · Wallet หลายกุญแจใช้ไฟล์ที่ส่งออกไว้ · Wallet กุญแจเดียวสร้างใหม่จากกุญแจเดิมได้ · กุญแจในเครื่องไม่ถูกลบ"

/** What everything that cannot be saved or deleted says until the user starts a new list. */
private const val START_LIST_FIRST = "เปิดรายการ Wallet เดิมไม่ได้อีกแล้ว · กด “เริ่มรายการใหม่” ในหน้า Wallet ของคุณ ก่อน"

/** The App Lock step's line for a check that did not succeed. */
private const val STEP_NOT_CHECKED =
    "ยังตรวจสอบไม่สำเร็จในตอนนี้ · ลองอีกครั้ง หรือใช้ปุ่มด้านล่างเพื่อไปต่อได้ แอปจะขอยืนยันตัวตนก่อนส่งเงินด้วยกุญแจในเครื่องนี้ทุกครั้ง"

/** The reason line of the owner sheet in front of a signature. */
private const val SIGN_REASON = "ยืนยันการเซ็นส่งเงิน"

/** The reason line of the owner sheet in front of the 24 words, which the system sheet shows. */
private const val WORDS_REASON = "ยืนยันตัวตนเพื่อดู 24 คำ"

package com.mebit.app.navigation

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import com.mebit.app.Place
import com.mebit.app.data.FakeShelf
import com.mebit.app.data.FakeVaultsStorage
import com.mebit.app.data.KeySourceLabel
import com.mebit.app.data.NodeSettings
import com.mebit.app.data.PUBLIC_WORDS_12
import com.mebit.app.data.PUBLIC_WORDS_24
import com.mebit.app.data.SaveState
import com.mebit.app.data.SavedKey
import com.mebit.app.data.SavedVaults
import com.mebit.app.data.SingleSigWallet
import com.mebit.app.data.Wallets
import com.mebit.ffi.signer.HotScan
import com.mebit.ffi.signer.HotWalletSnapshot
import com.mebit.ffi.signer.KeyNetwork
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.readBytes
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.ExperimentalResourceApi
import org.jetbrains.compose.resources.LocalResourceReader
import org.jetbrains.compose.resources.ResourceReader
import platform.Foundation.NSBundle
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.dataWithContentsOfFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * The whole navigation host, composed off screen over fake stores and driven through its semantics tree, as a screen reader would. Only iOS
 * can: the host JVM that runs the Android tests has no Compose renderer.
 */
class NavHostIosTest {
    /** A phone after its unlock, with real key derivation, no network and nothing saved but what a test adds. */
    private class Phone {
        val storage = FakeVaultsStorage()
        val wallets: Wallets = Wallets(
            FakeShelf(),
            forgetScans = {},
            newChain = {
                SingleSigWallet(
                    snapshot = { _, _, n, _ -> HotWalletSnapshot(RAW_KEY_ADDRESS, 9_000uL, 9_000uL, n, HotScan.COMPLETE) },
                    fetchHistory = { _, _, _, _ -> emptyList() },
                )
            },
            probeBook = storage::probe,
        )
        val book = SavedVaults(storage, KeyNetwork.TEST, owners = { wallets.vaultOwners() })
    }

    @OptIn(ExperimentalResourceApi::class)
    private class Screen(phone: Phone, start: Stop) {
        private val scene = ImageComposeScene(393, 1_400, Density(1f)) {
            CompositionLocalProvider(LocalResourceReader provides SourceResources) {
                MebitNavHost(phone.wallets, start, vaults = phone.book, nodeSettings = NodeSettings(null, KeyNetwork.TEST, use = {}))
            }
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

        suspend fun settle() = repeat(20) { frame() }

        private suspend fun frame() {
            scene.render(frames.elapsedNow().inWholeNanoseconds)
            delay(16.milliseconds)
        }

        fun takesATap(tag: String): Boolean = tag in tags() && SemanticsProperties.Disabled !in node(tag).config

        fun close() = scene.close()

        suspend fun tap(tag: String) {
            until(tag)
            assertNotNull(node(tag).config.getOrNull(SemanticsActions.OnClick)?.action, "$tag takes a tap").invoke()
            frame()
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
}

private val JADE = SavedKey("key_1_aaaa0001", "Jade", "aaaa0001", "tpub-jade", "m/48'/1'/0'/2'", KeySourceLabel.Jade, verified = true)

/** The app's drawables and fonts read from `shared/composeResources`, because the build puts none beside a test executable. */
@OptIn(ExperimentalResourceApi::class, ExperimentalForeignApi::class)
private object SourceResources : ResourceReader {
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

private const val RAW_KEY_ADDRESS = "tb1qrawkeyaddress"

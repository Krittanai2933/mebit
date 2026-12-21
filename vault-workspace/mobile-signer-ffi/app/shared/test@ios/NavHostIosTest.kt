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
import com.mebit.app.ReadResult
import com.mebit.app.Why
import com.mebit.app.data.FakeShelf
import com.mebit.app.data.FakeVaultsStorage
import com.mebit.app.data.KeySourceLabel
import com.mebit.app.data.NodeSettings
import com.mebit.app.data.PUBLIC_ACCOUNTS
import com.mebit.app.data.PUBLIC_FINGERPRINT
import com.mebit.app.data.PUBLIC_JADE_WALLET
import com.mebit.app.data.PUBLIC_WORDS_12
import com.mebit.app.data.PUBLIC_WORDS_24
import com.mebit.app.data.SaveState
import com.mebit.app.data.SavedKey
import com.mebit.app.data.SavedVaults
import com.mebit.app.data.SingleSigRecord
import com.mebit.app.data.ownKey
import com.mebit.app.data.SingleSigWallet
import com.mebit.app.data.Wallets
import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.HotScan
import com.mebit.ffi.signer.HotWalletSnapshot
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.hotAccountXpub
import com.mebit.ffi.signer.hotReceiveAddress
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
    /**
     * A phone after its unlock, with real key derivation, no network and nothing saved but what a test adds. [shelf] and [storage] are
     * what it keeps between processes, so a Phone made over another's is that phone's next launch.
     */
    private class Phone(val shelf: FakeShelf = FakeShelf(), val storage: FakeVaultsStorage = FakeVaultsStorage()) {
        val wallets: Wallets = Wallets(
            shelf,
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

        /** The app killed and opened again over what this phone kept: the gate's route once the owner's unlock passed, and the new process. */
        suspend fun relaunch(): Pair<MovieRoute, Phone> {
            val next = Phone(shelf, storage)
            val gate = WalletGateState(next.wallets)
            gate.unlock("test")
            val boot = gate.boot
            assertTrue(boot is Boot.Open, "the relaunch opened, not $boot")
            return boot.route to next
        }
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

        fun close() = scene.close()

        fun text(tag: String): String = node(tag).config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }.orEmpty()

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

    @Test
    fun aFirstImportKilledOnAppLockThatIsThenAnsweredOffOpensTheWalletList(): Unit = runBlocking {
        val phone = Phone()
        Screen(phone, Stop(MovieRoute.Welcome, Place.FIRST)).run {
            import()
            close() // killed on App Lock
        }
        val (route, second) = phone.relaunch()
        assertEquals(MovieRoute.AppLock, route)
        // The read-back cannot answer, so the link goes on without a lock: the off answer.
        phone.shelf.places.getValue(Place.FIRST).read = ReadResult.Unavailable(Why.TryLater)
        Screen(second, Stop(route, Place.FIRST)).run {
            tap("cta_skip_lock")
            until("screen_keys/keyring")
            close()
        }
        phone.shelf.places.getValue(Place.FIRST).read = null
        assertEquals(false, second.book.current.appLock)
        val (after, third) = phone.relaunch()
        assertEquals(MovieRoute.VaultList, after)
        third.book.sync()
        assertFalse(third.wallets.appLockInForce(third.book), "App Lock is off as answered")
    }

    @Test
    fun anOffAnswerTheBookCouldNotSaveOpensAppLockAgain(): Unit = runBlocking {
        val phone = Phone()
        Screen(phone, Stop(MovieRoute.Welcome, Place.FIRST)).run {
            import()
            phone.shelf.places.getValue(Place.FIRST).read = ReadResult.Unavailable(Why.TryLater)
            phone.storage.failWrite = true
            tap("cta_skip_lock")
            until("screen_keys/keyring")
            close()
        }
        phone.shelf.places.getValue(Place.FIRST).read = null
        phone.storage.failWrite = false
        assertEquals(MovieRoute.AppLock, phone.relaunch().first, "the off answer was lost, so App Lock asks again")
    }

    @Test
    fun aKeyNotBackedUpOffersItsBackupInPlaceOfDeleteAndDeleteOnceVerified(): Unit = runBlocking {
        val phone = Phone()
        val session = phone.wallets.at(Place.FIRST).session
        session.generateThisDevice()
        session.endFirstSetup()
        phone.book.sync()
        val id = assertNotNull(session.ownKey()).id
        val screen = Screen(phone, Stop(MovieRoute.Keyring, Place.FIRST))
        screen.tap("cta_more_$id")
        screen.settle()
        val menu = screen.tags()
        assertTrue("menu_blocked_$id" in menu && "menu_fix_$id" in menu, "the delete is blocked with its fix: $menu")
        assertFalse("menu_delete_$id" in menu, "no delete before the backup")
        assertFalse("menu_backup_$id" in menu, "the backup is offered once, by the fix")
        screen.tap("menu_fix_$id")
        screen.until("screen_onboarding/backup-words")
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

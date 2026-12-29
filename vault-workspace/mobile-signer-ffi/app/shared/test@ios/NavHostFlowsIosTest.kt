package com.mebit.app.navigation

import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.mebit.app.BiometricResult
import com.mebit.app.Biometrics
import com.mebit.app.Place
import com.mebit.app.data.ASKS_NO_NODE
import com.mebit.app.data.AppLockState
import com.mebit.app.data.BUMP_TX
import com.mebit.app.data.CANCEL_TX
import com.mebit.app.data.CreatedVault
import com.mebit.app.data.CustodyPolicy
import com.mebit.app.data.DescribedCore
import com.mebit.app.data.FIRST_TX
import com.mebit.app.data.FakeDeviceLink
import com.mebit.app.data.FakePlainFile
import com.mebit.app.data.FakeShelf
import com.mebit.app.data.FakeVaultsStorage
import com.mebit.app.data.HardwareLink
import com.mebit.app.data.HardwareWallets
import com.mebit.app.data.KeySourceLabel
import com.mebit.app.data.NodeSettings
import com.mebit.app.data.PAID_SATS
import com.mebit.app.data.POST_OUT
import com.mebit.app.data.POST_REFUSED
import com.mebit.app.data.POST_UNKNOWN
import com.mebit.app.data.PUBLIC_ACCOUNTS
import com.mebit.app.data.PUBLIC_FINGERPRINT
import com.mebit.app.data.PUBLIC_JADE_WALLET
import com.mebit.app.data.PUBLIC_WORDS_12
import com.mebit.app.data.PUBLIC_WORDS_24
import com.mebit.app.data.PendingPayments
import com.mebit.app.data.QuoteCache
import com.mebit.app.data.SavedKey
import com.mebit.app.data.SavedVaults
import com.mebit.app.data.SignedTx
import com.mebit.app.data.SingleSigRecord
import com.mebit.app.data.SingleSigWallets
import com.mebit.app.data.VaultSend
import com.mebit.app.data.Wallets
import com.mebit.app.data.listing
import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.FoundWallet
import com.mebit.ffi.signer.HotScan
import com.mebit.ffi.signer.HotSendResult
import com.mebit.ffi.signer.HotTx
import com.mebit.ffi.signer.HotWalletSnapshot
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.PreparedSend
import com.mebit.ffi.signer.QuotedSend
import com.mebit.ffi.signer.SpendOutput
import com.mebit.ffi.signer.SpendReview
import com.mebit.ffi.signer.WalletBalance
import com.mebit.ffi.signer.WalletKind
import com.mebit.ffi.signer.hotAccountXpub
import com.mebit.ffi.signer.hotReceiveAddress
import com.mebit.ffi.signer.restoreSoftwareMultisigKey
import com.mebit.ffi.signer.walletDescribe
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.update
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource
import kotlin.time.TimeSource

/**
 * What only [MebitNavHost] joins: the lock with the app's way to the background and back, the owner's check with the buttons that sign or post,
 * and Review with the slip and the wallet's Home. Each test walks the pages of the whole app from the wallet list as a user does, over a fake
 * core, device and clock, so it fails once its line leaves NavGraph.kt, which a test of one page or one class does not see.
 */
class NavHostFlowsIosTest {
    /** A wallet of each kind that has pages of its own for a payment, by its card on the wallet list, its Home and the buttons and pages on the way out. */
    private enum class Kind(val card: String, val home: String, val send: String, val review: String, val slip: String) {
        Phone("card_spending_sig_1", "screen_send/s1", "cta_s1_send", "cta_s4_review", "screen_send/s6_slip"),
        Jade("card_hw_hw_1", "screen_hw/home", "cta_s1_send", "cta_s4_review", "screen_hw/sent"),
        Safe7("card_hw_hw_1", "screen_hw/home", "cta_s1_send", "cta_s4_review", "screen_hw/sent"),
        SeveralKeys("cta_open_vault_1", "screen_vaults/detail", "cta_vault_send", "cta_m1_review", "screen_send/m9"),
    }

    /**
     * The app on a phone that holds one key and one wallet of [kind]. The several-key wallet needs the phone's key and a Safe 7's. [did] lists
     * each sheet of the owner's check, each signature and each post, in their order.
     */
    private class App(val kind: Kind) : LifecycleOwner {
        private val all = atomic(emptyList<String>())

        private fun does(what: String) = all.update { it + what }

        /** What the app did since the last call. */
        fun did(): List<String> = all.getAndSet(emptyList())

        fun hasDone(what: String): Boolean = what in all.value

        /** How the owner's sheet ends. */
        var owner: BiometricResult = BiometricResult.Success
        val check = object : Biometrics {
            override fun available() = true

            override suspend fun authenticate(reason: String, allowPasscode: Boolean): BiometricResult = owner.also { does("owner: $reason") }
        }

        /** The clock that the app's lock reads. */
        private val clock = TestTimeSource()
        val lock = AppLockState(clock)

        override val lifecycle = LifecycleRegistry(this).apply { currentState = Lifecycle.State.RESUMED }

        /** The user leaves the app for [time] and comes back. */
        fun isAwayFor(time: Duration) {
            lifecycle.currentState = Lifecycle.State.CREATED
            clock += time
            lifecycle.currentState = Lifecycle.State.RESUMED
        }

        /** How the node answers a post, and what a read of the wallet lists. */
        var answer: (String) -> HotSendResult = POST_OUT
        var listed: List<HotTx> = emptyList()
        private val drafts = mutableMapOf<String, SpendReview>()

        private fun signed(psbt: String, fingerprint: String, by: String): SpendReview {
            does("signed by $by")
            val held = drafts.getValue(psbt)
            return held.copy(psbt = "$psbt $fingerprint", signed_ = held.signed_ + fingerprint).also { drafts[it.psbt] = it }
        }

        private val core = DescribedCore(
            snapshot = { _, n -> HotWalletSnapshot(PAYEE, 1_000_000uL, 1_000_000uL, n, HotScan.COMPLETE) },
            balance = { _, _ -> WalletBalance(1_000_000uL, HotScan.COMPLETE) },
            history = { _, _ -> listed },
            detail = { _, _, _ -> null },
            lastReceive = { _, _ -> PAYEE },
            feeTiers = { error("no network") },
            draft = { d, _, to, sats, rate ->
                SpendReview("psbt", FIRST_TX.txid, listOf(SpendOutput(to, checkNotNull(sats))), 1_000uL, rate * 141uL, emptyList(), if ("multi" in d) 2u else 1u).also { drafts[it.psbt] = it }
            },
            signWithWords = { _, _, psbt, _, _, _ -> signed(psbt, phoneFingerprint, "the phone") },
            finish = { _, _, psbt, txid -> drafts.getValue(psbt).let { PreparedSend(txid, FIRST_TX.hex, it.feeSats, it.payments.single().sats) } },
            postHex = { _, _, txid ->
                does("posted $txid")
                answer(txid)
            },
            findTx = ASKS_NO_NODE,
        )

        private val vaultGuards = FakePlainFile()
        val wallets: Wallets = Wallets(
            FakeShelf(),
            payments = PendingPayments(FakePlainFile()),
            forgetScans = {},
            bookAnswersAppLock = { book.answersAppLock() },
            vaultCore = core,
            vaultPayments = PendingPayments(vaultGuards),
        )
        val book: SavedVaults = SavedVaults(FakeVaultsStorage(), KeyNetwork.TEST, owners = { wallets.vaultOwners() }, afterSync = { wallets.moveAppLockInto(book) })
        private val session = wallets.at(Place.FIRST).session.apply {
            restoreFromWords(PUBLIC_WORDS_24)
            endFirstSetup()
        }
        private val phoneFingerprint: String = session.fingerprint

        private fun signsOnce(tx: SignedTx, rate: ULong): PreparedSend {
            does("signed by the phone")
            return PreparedSend(tx.txid, tx.hex, rate * 141uL, PAID_SATS.toULong())
        }

        val singleSigs = SingleSigWallets(
            book, phoneKeys = { wallets.listed }, notKept = wallets::notKept, payments = wallets.payments, unopened = { wallets.unopened }, core = core,
            quoteSend = { _, _, _, _, _, sats, rate -> QuotedSend(rate * 141uL, checkNotNull(sats), 0uL, 141uL) },
            prepareAtRate = { _, _, _, _, _, _, rate -> signsOnce(FIRST_TX, rate) },
            bumpAtRate = { _, _, _, _, _, rate -> signsOnce(BUMP_TX, rate) },
            cancelAtRate = { _, _, _, _, _, rate -> signsOnce(CANCEL_TX, rate) },
        )
        private val device = FakeDeviceLink(PUBLIC_FINGERPRINT, sign = { _, psbt, _ -> signed(psbt, PUBLIC_FINGERPRINT, "the device") })
        val hardware = HardwareWallets(book, payments = wallets.payments, openLink = { device }, core = core, scan = { listOf(FoundWallet(it, "found", "$it")) }, keyGuards = wallets.keyGuards)

        fun newSend(vault: CreatedVault, own: HardwareLink) = VaultSend(vault, wallets.vaultPayments, KeyNetwork.TEST, core = core, link = own)

        init {
            book.sync()
            assertTrue(
                book.editSaved {
                    when (kind) {
                        Kind.Phone -> it.copy(singleSigs = listOf(oneKeyWallet()), lastSingleSigNumber = 1)
                        Kind.Jade -> it.copy(hardware = listOf(PUBLIC_JADE_WALLET), lastHardwareNumber = 1)
                        Kind.Safe7 -> it.copy(hardware = listOf(PUBLIC_JADE_WALLET.copy(name = "Safe 7", kind = WalletKind.TREZOR_SAFE7)), lastHardwareNumber = 1)
                        Kind.SeveralKeys -> it.copy(keys = listOf(safe7Key), vaults = listOf(severalKeyWallet()), lastVaultNumber = 1)
                    }
                },
                "the phone keeps its wallet",
            )
        }

        private fun oneKeyWallet() = SingleSigRecord(
            "sig_1", "กระเป๋าใช้จ่าย", AddressType.NATIVE_SEGWIT, phoneFingerprint,
            hotAccountXpub(PUBLIC_WORDS_24, "", KeyNetwork.TEST, AddressType.NATIVE_SEGWIT).xpub,
            hotReceiveAddress(PUBLIC_WORDS_24, "", KeyNetwork.TEST, AddressType.NATIVE_SEGWIT, 0u),
            network = KeyNetwork.TEST,
        )

        private val safe7Key get() = SavedKey(
            "key_1_$PUBLIC_FINGERPRINT", "Safe 7", PUBLIC_FINGERPRINT, restoreSoftwareMultisigKey(PUBLIC_WORDS_12, "", KeyNetwork.TEST, 0u).xpub,
            MULTISIG_PATH, KeySourceLabel.TrezorSafe7, verified = true,
        )

        private fun severalKeyWallet(): CreatedVault {
            val keys = listOf(phoneFingerprint to session.xpub, PUBLIC_FINGERPRINT to safe7Key.xpub)
            val descriptor = "wsh(sortedmulti(2,${keys.joinToString(",") { (fingerprint, xpub) -> "[$fingerprint/${MULTISIG_PATH.removePrefix("m/")}]$xpub" }}))"
            val first = walletDescribe(descriptor, KeyNetwork.TEST).firstAddress
            return CreatedVault("vault_1", "Wallet 1", 2, 2, CustodyPolicy.PersonalCustody, first, "BSMS 1.0\n$descriptor\n/0/*,/1/*\n$first", keys.map { it.first })
        }

        /** A read of the wallet, as its Home does one. */
        suspend fun reads() = when (kind) {
            Kind.Phone -> singleSigs.chain(singleSigs.all.single()).refresh()
            Kind.Jade, Kind.Safe7 -> hardware.chain(hardware.all.single()).refresh()
            Kind.SeveralKeys -> wallets.readVaultDetail(book.current.vaults.single(), force = true)
        }

        /** The file that keeps the several-key wallets' guards got damaged. */
        fun damagesTheVaultGuards() {
            vaultGuards.text = "damaged"
        }
    }

    /** Runs [check] on the app that [kind] names, opened on its wallet list, over the fakes of [App]. */
    private suspend fun open(kind: Kind, check: suspend NavHostIosTest.Screen.(App) -> Unit) {
        val app = App(kind)
        NavHostIosTest.Screen(currentCoroutineContext(), 1_400, 393, 1f) {
            CompositionLocalProvider(LocalLifecycleOwner provides app) {
                MebitNavHost(
                    app.wallets, Stop(MovieRoute.VaultList, Place.FIRST), vaults = app.book, nodeSettings = NodeSettings(null, KeyNetwork.TEST, use = {}),
                    biometrics = app.check, appLock = app.lock, quotes = NO_PRICE, singleSigs = app.singleSigs, hardwareWallets = app.hardware, newVaultSend = app::newSend,
                )
            }
        }.run {
            check(app)
            close()
        }
    }

    /** Taps [tag] once its button is on. */
    private suspend fun NavHostIosTest.Screen.tapWhenOn(tag: String, where: String) {
        val began = TimeSource.Monotonic.markNow()
        while (!takesATap(tag)) {
            assertTrue(began.elapsedNow() < 10.seconds, "$where: $tag never came on, ${tags()} say ${texts()}")
            frame()
        }
        tap(tag)
    }

    /** Whether a screen reader reaches [tag], which it does not behind a block though the page is still there. */
    private fun NavHostIosTest.Screen.reads(tag: String): Boolean = runCatching { spoken(tag) }.isSuccess

    private suspend fun NavHostIosTest.Screen.untilItDid(app: App, what: String, where: String) {
        val began = TimeSource.Monotonic.markNow()
        while (!app.hasDone(what)) {
            assertTrue(began.elapsedNow() < 10.seconds, "$where: never $what, ${tags()} say ${texts()}")
            frame()
        }
    }

    /** From the wallet list over the wallet's Home and its Send to the page that signs. */
    private suspend fun NavHostIosTest.Screen.goesToSign(kind: Kind) {
        tapWhenOn(kind.card, "$kind")
        tapWhenOn(kind.send, "$kind")
        type("s4_address", PAYEE)
        type("s4_amount", "0.001")
        tapWhenOn(kind.review, "$kind")
        when (kind) {
            Kind.Phone -> until("cta_s5_sign")
            Kind.Jade, Kind.Safe7 -> tapWhenOn("cta_hw_review_sign", "$kind")
            Kind.SeveralKeys -> tapWhenOn("cta_m2_sign_0", "$kind")
        }
    }

    /** From [goesToSign]'s page to the one whose button, which this answers, posts the payment. The owner passes and every key signs. */
    private suspend fun NavHostIosTest.Screen.goesToThePost(kind: Kind): String = when (kind) {
        Kind.Phone -> "cta_s5_sign"
        Kind.Jade, Kind.Safe7 -> "cta_hw_send"
        Kind.SeveralKeys -> {
            tapWhenOn("cta_m3_continue", "$kind, the phone's key")
            tapWhenOn("cta_m2_sign_1", "$kind")
            tapWhenOn("cta_m3_continue", "$kind, the Safe 7's key")
            tapWhenOn("cta_m2_review", "$kind")
            "cta_m8_send"
        }
    }

    /** The payment of [app] posted, with no answer from the node, on the page that posts it. */
    private suspend fun NavHostIosTest.Screen.postsWithNoAnswer(app: App) {
        goesToSign(app.kind)
        val post = goesToThePost(app.kind)
        app.answer = POST_UNKNOWN
        tapWhenOn(post, "${app.kind}")
        until(if (app.kind == Kind.SeveralKeys) "m8_error" else "send_unknown")
        settle()
    }

    @Test
    fun theAppLocksOnTheWayBackAfterMoreThanAMinuteAwayAndNotAfterLess(): Unit = runBlocking {
        for (kind in Kind.entries) open(kind) { app ->
            tapWhenOn(kind.card, "$kind")
            until(kind.home)
            settle()
            // Two short times away are not one long one.
            for (away in listOf(59.seconds, 40.seconds, 40.seconds)) {
                app.isAwayFor(away)
                settle()
                assertTrue(reads(kind.send) && "screen_unlock" !in tags(), "$kind, away for $away: ${tags()}")
            }
            assertEquals(emptyList(), app.did(), "$kind: nobody is asked")

            app.owner = BiometricResult.Failed
            app.isAwayFor(61.seconds)
            until("screen_unlock")
            settle()
            assertFalse(reads(kind.send), "$kind: the lock covers the page")
            tapWhenOn("cta_unlock", "$kind")
            settle()
            assertTrue("screen_unlock" in tags(), "$kind: only a match opens it, ${tags()}")
            assertEquals(List(2) { "owner: $UNLOCK" }, app.did(), "$kind")

            app.owner = BiometricResult.Success
            tapWhenOn("cta_unlock", "$kind")
            settle()
            assertTrue(reads(kind.send) && "screen_unlock" !in tags(), "$kind: a match opens the page it covered, ${tags()}")
        }
    }

    /** A Jade and a Safe 7 ask their own user, so the phone asks nobody for their signature. */
    @Test
    fun signAsksTheOwnerFirstAndOnlyAMatchSignsAndPosts(): Unit = runBlocking {
        for (kind in Kind.entries) open(kind) { app ->
            val asks = listOf("owner: $SIGN")
            val post = "posted ${FIRST_TX.txid}"
            app.owner = BiometricResult.Cancelled
            goesToSign(kind)
            when (kind) {
                Kind.Phone -> for (end in NO_MATCH) {
                    app.owner = end
                    tapWhenOn("cta_s5_sign", "$kind")
                    settle()
                    assertEquals(asks, app.did(), "$kind, $end: asked, and nothing signed or posted")
                    assertTrue("screen_send/s5" in tags(), "$kind, $end: ${tags()}")
                }
                // The page asks by itself as it opens, and once more for each try.
                Kind.SeveralKeys -> NO_MATCH.forEachIndexed { i, end ->
                    app.owner = end
                    if (i > 0) tapWhenOn("cta_m3_retry", "$kind")
                    until("cta_m3_retry")
                    settle()
                    assertEquals(asks, app.did(), "$kind, $end: asked, and nothing signed or posted")
                }
                Kind.Jade, Kind.Safe7 -> Unit
            }
            app.owner = BiometricResult.Success
            if (kind == Kind.SeveralKeys) tapWhenOn("cta_m3_retry", "$kind")
            tapWhenOn(goesToThePost(kind), "$kind")
            until(kind.slip)
            val signs = when (kind) {
                Kind.Phone -> asks + "signed by the phone"
                Kind.Jade, Kind.Safe7 -> listOf("signed by the device")
                Kind.SeveralKeys -> asks + "signed by the phone" + "signed by the device"
            }
            assertEquals(signs + post, app.did(), "$kind")
        }
    }

    /** A payment that may be out goes again, higher or as a cancel only behind the owner's check, from Send as from the page that posted it. */
    @Test
    fun everyButtonOfAPaymentThatMayBeOutAsksTheOwnerFirst(): Unit = runBlocking {
        for (kind in Kind.entries) open(kind) { app ->
            postsWithNoAnswer(app)
            app.did()
            suspend fun asks(button: String, reason: String, then: String) {
                for ((end, all) in listOf(BiometricResult.Failed to listOf("owner: $reason"), BiometricResult.Success to listOf("owner: $reason", then))) {
                    app.owner = end
                    tapWhenOn(button, "$kind, $reason")
                    untilItDid(app, all.last(), "$kind, $button, $end")
                    settle()
                    assertEquals(all, app.did(), "$kind, $button, $end")
                }
            }
            // A node that refused the bytes is when a higher fee is offered too, and it leaves the guard, so every button can be tried.
            app.answer = POST_REFUSED
            val again = "posted ${FIRST_TX.txid}"
            suspend fun everyButton() {
                asks("unconfirmed_repost", REPOST, again)
                if (kind != Kind.Phone) return
                for ((button, reason) in listOf("unconfirmed_bump" to BUMP, "unconfirmed_cancel" to CANCEL)) {
                    asks(button, reason, "signed by the phone")
                    tapWhenOn("replacement_drop", "$kind, $reason")
                }
            }
            when (kind) {
                Kind.Phone -> {
                    everyButton()
                    tapWhenOn("cta_s5_cancel", "$kind")
                }
                Kind.Jade, Kind.Safe7 -> {
                    everyButton()
                    tapWhenOn("back", "$kind")
                    tapWhenOn("cta_hw_review_cancel", "$kind")
                }
                Kind.SeveralKeys -> {
                    asks("cta_m8_send", REPOST, again)
                    tapWhenOn("cta_m8_cancel", "$kind")
                    until("screen_send/m2")
                    tapWhenOn("back", "$kind")
                }
            }
            until(kind.review)
            settle()
            everyButton()
        }
    }

    @Test
    fun aPaymentThatTheAppLaterFindsGoesFromItsPageToTheSlipAndOnToItsWalletsHome(): Unit = runBlocking {
        for (kind in Kind.entries) open(kind) { app ->
            postsWithNoAnswer(app)
            val post = if (kind == Kind.SeveralKeys) "cta_m8_send" else if (kind == Kind.Phone) "cta_s5_sign" else "cta_hw_send"
            assertTrue(post in tags() && kind.slip !in tags(), "$kind: the page waits, ${tags()}")

            app.listed = listing(FIRST_TX)
            coroutineScope {
                launch(Dispatchers.Default) { app.reads() }
                until(kind.slip)
            }
            settle()
            assertFalse(post in tags(), "$kind: the page is gone, ${tags()}")
            assertEquals(PAYEE, text("slip_to").filterNot { it.isWhitespace() }, "$kind")
            assertTrue(text("send_amount").startsWith("0.0010 "), "$kind: ${text("send_amount")}")

            tapWhenOn("cta_s6_home", "$kind")
            until(kind.home)
            settle()
            assertFalse(kind.slip in tags(), "$kind: ${tags()}")
            assertEquals(1, app.did().count { it.startsWith("posted") }, "$kind: posted once")
        }
    }

    /** With no send handed in, the host's own one of a several-key wallet reads the guards that the phone's wallets keep. A damaged file shows before any balance, and this send has none, for its core reaches no node. */
    @Test
    fun theHostsOwnSendOfASeveralKeyWalletReadsTheGuardsOfThePhonesWallets(): Unit = runBlocking {
        val app = App(Kind.SeveralKeys)
        app.damagesTheVaultGuards()
        NavHostIosTest.Screen(currentCoroutineContext(), 1_400, 393, 1f) {
            MebitNavHost(app.wallets, Stop(MovieRoute.VaultList, Place.FIRST), vaults = app.book, nodeSettings = NodeSettings(null, KeyNetwork.TEST, use = {}), biometrics = app.check, quotes = NO_PRICE)
        }.run {
            tapWhenOn(app.kind.card, "the wallet list")
            tapWhenOn(app.kind.send, "the wallet's detail")
            until("unconfirmed_clear")
            close()
        }
    }
}

private const val MULTISIG_PATH = "m/48'/1'/0'/2'"

/** The payee of every payment here, the public Taproot account's first address. */
private val PAYEE = PUBLIC_ACCOUNTS.getValue(AddressType.TAPROOT).receive0

private val NO_PRICE = QuoteCache({ null }, { 0L })

/** How the owner's sheet can end without a match. */
private val NO_MATCH = listOf(BiometricResult.Cancelled, BiometricResult.Failed, BiometricResult.LockedOut, BiometricResult.Unavailable("NoScreenLock"))

/** The reason line of each of the owner's sheets. */
private const val UNLOCK = "ปลดล็อก mebit"
private const val SIGN = "ยืนยันการเซ็นส่งเงิน"
private const val REPOST = "ยืนยันการส่งรายการเดิมอีกครั้ง"
private const val BUMP = "ยืนยันการเพิ่มค่าธรรมเนียมแล้วส่งใหม่"
private const val CANCEL = "ยืนยันการยกเลิกรายการ"

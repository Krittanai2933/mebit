package com.mebit.app.data

import com.mebit.app.Place
import com.mebit.app.WriteMode
import com.mebit.app.WriteResult
import com.mebit.app.data.SingleSigWallet.DamagedGuard
import com.mebit.app.data.SingleSigWallet.UnconfirmedSend
import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.HotScan
import com.mebit.ffi.signer.HotSendResult
import com.mebit.ffi.signer.HotTx
import com.mebit.ffi.signer.HotWalletSnapshot
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.MobileSignerException
import com.mebit.ffi.signer.WalletKind
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Issue #120. A guard kept under a phone key's fingerprint does not say which wallet of the key paid, so the list of the wallet on screen
 * may never name that payment. The explorer settles it by its txid, whichever wallet paid, and nothing less does. Run on the app as it is
 * wired, over an explorer that gives each wallet only its own payments and answers any txid it holds.
 */
class OlderGuardLookupTest {
    private val fp = fingerprintOfKey(wordsOfKey(1))
    private val older = UnconfirmedSend(SIGNED_TXID, 900L, SIGNED_HEX)

    /** A replacement of [older], a fee bump or a [cancel]. */
    private fun replacement(cancel: Boolean) = UnconfirmedSend(OTHER_SIGNED_TXID, 950L, OTHER_SIGNED_HEX, listOf(SIGNED_TXID), cancel)

    private fun line(guard: UnconfirmedSend, key: String = fp): String =
        listOfNotNull(key, guard.txid, "${guard.sinceSeconds}", guard.hex, guard.replaces.joinToString(",").ifEmpty { null }, "cancel".takeIf { guard.holdsCancel }).joinToString(" ", postfix = "\n")

    /** The wallet on screen. The wallet that made the older payment is another one. */
    private enum class On(val kind: WalletKind?) { Phone(null), Jade(WalletKind.JADE), Safe7(WalletKind.TREZOR_SAFE7) }

    private class Run(val on: On) {
        val phone = NamedPhone()

        /** The payments the explorer holds, each with the descriptor of the wallet that made it. */
        val chain = mutableMapOf<String, Pair<String, HotTx>>()
        val asked = mutableListOf<Pair<KeyNetwork, String>>()
        val posts = mutableListOf<String>()
        var node: suspend (String) -> HotSendResult = { HotSendResult(it) }
        var onLookUp: (String) -> Unit = {}
        lateinit var app: NamedApp

        suspend fun launch() {
            app = phone.open()
            app.historyOf = { d -> chain.values.filter { it.first == d }.map { it.second } }
            app.lookUp = { n, txid ->
                asked += n to txid
                onLookUp(txid)
                chain[txid]?.second
            }
            app.next = NEW_TXID to NEW_HEX
            app.post = {
                posts += it
                runBlocking { node(it) }
            }
        }

        fun lists(txid: String, confirmations: Int, by: String = "a wallet of nobody here") {
            chain[txid] = by to HotTx(txid, -10_500, confirmations.toUInt(), if (confirmations == 0) null else 1_790_000_000uL)
        }

        private val phoneWallet get() = app.singleSigs.all.single { it.addressType == AddressType.NATIVE_SEGWIT }
        private val device get() = app.hardware.all.single()

        /** The descriptor of the wallet on screen. */
        val descriptor get() = if (on == On.Phone) phoneWallet.descriptor else device.descriptor

        /** The wallet's screen, read again. */
        suspend fun shown(on: On = this.on): GuardExits =
            if (on == On.Phone) app.singleSigs.chain(phoneWallet).apply { refresh() } else app.hardware.chain(device).apply { refresh() }

        suspend fun pay(on: On = this.on): Boolean = if (on == On.Phone) app.pay(phoneWallet) else app.pay(device)

        /** The wallet on screen names [guard]'s payment, refuses to pay, and posts nothing. */
        suspend fun assertStopped(guard: UnconfirmedSend, story: String) {
            assertEquals(guard.txid, assertIs<UnconfirmedSend>(shown().unconfirmedSend, story).txid, story)
            val before = posts.size
            assertFalse(pay(), story)
            assertEquals(before, posts.size, "nothing reached the node, $story")
        }

        /** The wallet on screen holds no guard, pays once, and leaves no line behind. */
        suspend fun assertFree(story: String) {
            assertNull(shown().unconfirmedSend, story)
            val before = posts.size
            assertTrue(pay(), story)
            assertEquals(listOf(NEW_TXID), posts.drop(before), story)
            assertNull(phone.guards.text, "no guard is left in the file, $story")
        }
    }

    /** Key 1 with a Native SegWit wallet, and a Taproot wallet that made the older payment and is still in the book when [payerStays]. Gives the run and that payer's descriptor. */
    private suspend fun phoneOfKey1(on: On, payerStays: Boolean = true): Pair<Run, String> {
        val run = Run(on).apply { launch() }
        run.app.importKey(1)
        val payer = run.app.addSingleSig(fp, AddressType.TAPROOT)
        run.app.addSingleSig(fp, AddressType.NATIVE_SEGWIT)
        on.kind?.let { run.app.addHardware(it, fp, AddressType.LEGACY) }
        if (!payerStays) assertEquals(SingleSigRemoval.Removed, run.app.singleSigs.remove(payer.id) { true })
        return run to payer.descriptor
    }

    private suspend fun Run.keeps(text: String) = apply {
        phone.guards.text = text
        launch()
    }

    private enum class Where { File, KeysRecord, BrokenRecord }

    /** Leaves [older] on the phone at [where], and starts the app on it. A record has no signed bytes. */
    private suspend fun Run.keepsOlder(where: Where) {
        if (where == Where.File) {
            keeps(line(older))
            return
        }
        if (where == Where.KeysRecord) assertEquals(KeyRemoval.Removed, app.wallets.removeKey(app.wallets.listed.single(), app.book, { true }))
        val words = wordsOfKey(if (where == Where.KeysRecord) 1 else 5).joinToString(" ").encodeToByteArray()
        val record = v1Bytes(words = words, flags = 8 or 1, fingerprint = fp.encodeToByteArray()) + sendSection(SIGNED_TXID.encodeToByteArray(), 900L)
        assertIs<WriteResult.Written>(phone.shelf.places.getValue(Place.parse(3)!!).write(record, WriteMode.Create))
        // The file cannot take the record's payment at first, so the record or the memory of it is the only place that knows it.
        phone.guards.failWrite = true
        launch()
        phone.guards.failWrite = false
    }

    @Test
    fun everyWalletOfTheKeyIsFreeOnceTheExplorerKnowsAPaymentAnotherWalletMade(): Unit = runBlocking {
        for (on in On.entries) for (payerStays in listOf(true, false)) for (where in Where.entries) for (confirmations in listOf(0, 3)) for (restarts in listOf(false, true)) {
            val story = "$on, payerStays=$payerStays, $where, confirmations=$confirmations, restarts=$restarts"
            val (run, payer) = phoneOfKey1(on, payerStays)
            run.keepsOlder(where)
            run.assertStopped(older, "the explorer does not know it, $story")

            run.lists(SIGNED_TXID, confirmations, by = payer)
            if (restarts) run.launch()
            run.assertFree(story)
            run.launch()
            assertNull(run.shown().unconfirmedSend, "a restart brings nothing back, $story")
        }
    }

    @Test
    fun aSettleInOneWalletFreesTheOthersWithNoQuestionOfTheirOwn(): Unit = runBlocking {
        for ((first, second) in listOf(On.Phone to On.Jade, On.Jade to On.Phone)) {
            val (run, payer) = phoneOfKey1(On.Jade)
            run.keeps(line(older))
            for (on in listOf(first, second)) assertNotNull(run.shown(on).unconfirmedSend)
            run.lists(SIGNED_TXID, 0, by = payer)
            assertNull(run.shown(first).unconfirmedSend)
            run.asked.clear()
            assertNull(run.shown(second).unconfirmedSend, "$second after $first, without a restart")
            assertEquals(emptyList(), run.asked)
            assertTrue(run.pay(second))
        }
    }

    @Test
    fun anExplorerThatFailsOrDoesNotKnowThePaymentSettlesNothing(): Unit = runBlocking {
        val failures = mapOf<String, (Run) -> Unit>(
            "not known" to {},
            "the look throws" to { run ->
                run.lists(SIGNED_TXID, 3)
                run.onLookUp = { throw MobileSignerException.InvalidPsbtJson("esplora get: timed out") }
            },
            "the list throws" to { run ->
                run.lists(SIGNED_TXID, 3)
                run.app.historyOf = { throw MobileSignerException.InvalidPsbtJson("esplora get: timed out") }
            },
            "no connection" to { run ->
                run.lists(SIGNED_TXID, 3)
                run.app.offline = true
            },
            "it knows another payment" to { run -> run.lists(OTHER_SIGNED_TXID, 3) },
        )
        for (on in On.entries) for ((name, breaks) in failures) {
            val (run, _) = phoneOfKey1(on)
            run.keeps(line(older))
            breaks(run)
            run.assertStopped(older, "$on, $name")
            assertEquals(line(older), run.phone.guards.text, "$on, $name")
            assertEquals(name != "no connection", (run.shown() as HomeSource).balanceKnown, "a look costs the wallet no figure, $on, $name")
        }
    }

    // Until a block holds one payment of a chain with a cancel, the payment the cancel replaces may still confirm.
    @Test
    fun aChainWithACancelSettlesOnlyByABlock(): Unit = runBlocking {
        val cancel = replacement(cancel = true)
        for (on in On.entries) for (confirmed in listOf(SIGNED_TXID, OTHER_SIGNED_TXID)) {
            val story = "$on, ${if (confirmed == SIGNED_TXID) "the payment" else "the cancel"} in a block"
            val (run, _) = phoneOfKey1(on)
            run.keeps(line(cancel))
            run.lists(SIGNED_TXID, 0)
            run.assertStopped(cancel, "the payment waits, $story")
            run.lists(OTHER_SIGNED_TXID, 0)
            run.assertStopped(cancel, "both wait, $story")
            assertEquals(line(cancel), run.phone.guards.text, story)
            run.lists(confirmed, 1)
            run.assertFree(story)
        }
    }

    @Test
    fun aRaisedFeeSettlesByAnyPaymentOfItsChain(): Unit = runBlocking {
        val bump = replacement(cancel = false)
        for (on in On.entries) for (listed in listOf(SIGNED_TXID, OTHER_SIGNED_TXID)) for (confirmations in listOf(0, 2)) {
            val story = "$on, ${listed.take(4)}, confirmations=$confirmations"
            val (run, _) = phoneOfKey1(on)
            run.keeps(line(bump))
            run.assertStopped(bump, story)
            run.lists(listed, confirmations)
            // One look of the chain that fails does not silence the other.
            run.onLookUp = { if (it != listed) throw MobileSignerException.InvalidPsbtJson("esplora get: timed out") }
            run.assertFree(story)
        }
    }

    @Test
    fun aGuardWithNoTxidIsNeverAskedForAndStays(): Unit = runBlocking {
        for (on in On.entries) {
            val (run, _) = phoneOfKey1(on)
            run.keeps("$fp  900\n")
            run.lists("", 3)
            run.assertStopped(UnconfirmedSend("", 900L), "$on")
            assertEquals(emptyList(), run.asked, "$on")
            assertEquals("$fp  900\n", run.phone.guards.text, "$on")
        }
    }

    @Test
    fun aDamagedGuardIsNeverSettledByTheExplorer(): Unit = runBlocking {
        for (on in On.entries) for (text in listOf("garbage\n", "* damaged\n", "$fp damaged\n", line(older) + "x")) {
            val (run, _) = phoneOfKey1(on)
            run.keeps(text)
            run.lists(SIGNED_TXID, 3)
            assertEquals(DamagedGuard, run.shown().unconfirmedSend, "$on, $text")
            assertFalse(run.pay(), "$on, $text")
            assertEquals(emptyList(), run.posts, "$on, $text")
            assertEquals(emptyList(), run.asked, "$on, $text")
        }
    }

    // A file goes bad while a wallet shows the older payment. The settle drops that payment alone, and the damage shows in its place.
    @Test
    fun aFileThatGoesBadDuringTheLookStillStopsTheWallet(): Unit = runBlocking {
        for (on in On.entries) {
            val (run, payer) = phoneOfKey1(on)
            run.keeps(line(older))
            assertNotNull(run.shown().unconfirmedSend)
            run.lists(SIGNED_TXID, 1, by = payer)
            run.onLookUp = { run.phone.guards.text = "garbage\n" }
            assertEquals(DamagedGuard, run.shown().unconfirmedSend, "$on")
            assertFalse(run.pay(), "$on")
            assertEquals("garbage\n", run.phone.guards.text, "$on")
        }
    }

    @Test
    fun aWalletsOwnPaymentIsSettledByItsOwnListAlone(): Unit = runBlocking {
        for (on in On.entries) for (withOlder in listOf(false, true)) {
            val story = "$on, withOlder=$withOlder"
            val (run, payer) = phoneOfKey1(on)
            run.app.next = OTHER_SIGNED_TXID to OTHER_SIGNED_HEX
            run.node = { throw MobileSignerException.BroadcastUnknown("answer lost") }
            assertFalse(run.pay(), story)
            run.node = { HotSendResult(it) }
            val own = assertNotNull(run.phone.guards.text)
            assertFalse(own.startsWith(fp), "under a key of its own, $story")
            run.keeps(own + if (withOlder) line(older) else "")
            run.lists(OTHER_SIGNED_TXID, 3)
            run.lists(SIGNED_TXID, 3, by = payer)

            run.assertStopped(UnconfirmedSend(OTHER_SIGNED_TXID, 0L), story)
            assertEquals(emptyList(), run.asked, "the wallet's own payment is not looked up, $story")

            run.lists(OTHER_SIGNED_TXID, 0, by = run.descriptor)
            val next = run.shown().unconfirmedSend
            assertEquals(if (withOlder) SIGNED_TXID else null, (next as UnconfirmedSend?)?.txid, "its own list settles it, and the older one is next, $story")
            run.assertFree(story)
        }
    }

    // The key's other wallet replaces the payment while the explorer is asked about it. The settle names the payment that was judged.
    @Test
    fun aReplacementWrittenDuringTheLookStaysAndIsJudgedOnItsOwn(): Unit = runBlocking {
        for (on in On.entries) for (cancel in listOf(false, true)) {
            val story = "$on, cancel=$cancel"
            val (run, payer) = phoneOfKey1(on)
            val next = replacement(cancel)
            run.keeps(line(older))
            assertNotNull(run.shown().unconfirmedSend)
            run.lists(SIGNED_TXID, 0, by = payer)
            run.onLookUp = {
                run.onLookUp = {}
                assertEquals(Swap.Written, PendingPayments(run.phone.guards).swap(fp, older, next))
            }
            val exits = run.shown()
            assertEquals(OTHER_SIGNED_TXID, assertIs<UnconfirmedSend>(exits.unconfirmedSend, story).txid, story)
            assertEquals(line(next), run.phone.guards.text, story)
            if (cancel) {
                run.assertStopped(next, story)
                run.lists(SIGNED_TXID, 1, by = payer)
            }
            run.assertFree(story)
        }
    }

    // While the older payment's bytes are on the way to the node, no list and no look can let another payment start.
    @Test
    fun aRepostThatRunsKeepsTheGuardWhateverTheExplorerSays(): Unit = runBlocking {
        for ((posting, on) in listOf(On.Phone to On.Jade, On.Jade to On.Phone)) for (lost in listOf(true, false)) {
            val story = "$posting posts, $on on screen, lost=$lost"
            val (run, payer) = phoneOfKey1(On.Jade)
            run.keeps(line(older))
            val poster = run.shown(posting)
            assertNotNull(run.shown(on).unconfirmedSend, story)
            run.lists(SIGNED_TXID, 0, by = payer)
            run.node = { txid ->
                if (txid == SIGNED_TXID) {
                    assertNotNull(run.shown(on).unconfirmedSend, story)
                    assertFalse(run.pay(on), story)
                    if (lost) throw MobileSignerException.BroadcastUnknown("answer lost")
                }
                HotSendResult(txid)
            }
            assertEquals(if (lost) Repost.Unknown else Repost.Out, poster.repost(), story)
            assertEquals(listOf(SIGNED_TXID), run.posts, "only the older payment's bytes went, $story")
            assertNull(run.shown(on).unconfirmedSend, "and the next look settles it, $story")
            assertTrue(run.pay(on), story)
        }
    }

    @Test
    fun aGuardThePhoneCannotDropStaysAfterTheExplorerKnowsThePayment(): Unit = runBlocking {
        for (on in On.entries) {
            val (run, payer) = phoneOfKey1(on)
            run.keeps(line(older))
            run.lists(SIGNED_TXID, 3, by = payer)
            run.phone.guards.failDelete = true
            run.assertStopped(older, "$on")
            run.phone.guards.failDelete = false
            run.assertFree("$on")
        }
    }

    @Test
    fun aKeyDeletedDuringTheLookLeavesNoGuardOfASettledPayment(): Unit = runBlocking {
        for (on in On.entries) for (known in listOf(true, false)) {
            val story = "$on, known=$known"
            val (run, payer) = phoneOfKey1(on)
            run.keeps(line(older))
            if (known) run.lists(SIGNED_TXID, 1, by = payer)
            val session = run.app.wallets.listed.single().session
            run.onLookUp = {
                run.onLookUp = {}
                assertTrue(session.forgetSavedWallet())
            }
            assertEquals(known, run.shown().unconfirmedSend == null, story)
            assertEquals(if (known) null else line(older), run.phone.guards.text, story)
        }
    }

    @Test
    fun aWalletOfAnotherKeyNeitherAsksForThisKeysPaymentNorDropsItsGuard(): Unit = runBlocking {
        val run = Run(On.Jade).apply { launch() }
        run.app.importKey(1)
        run.app.importKey(2)
        run.app.addSingleSig(fingerprintOfKey(wordsOfKey(2)))
        run.app.addHardware(WalletKind.JADE, "aabb0001")
        run.keeps(line(older))
        run.lists(SIGNED_TXID, 3)
        for (on in listOf(On.Phone, On.Jade)) {
            assertNull(run.shown(on).unconfirmedSend, "$on")
            assertTrue(run.pay(on), "$on")
        }
        assertEquals(emptyList(), run.asked)
        assertEquals(line(older), run.phone.guards.text)
    }

    /** One look for each payment of the chain in a refresh, no more, and none once it is settled. */
    @Test
    fun aRefreshAsksOnceForEachPaymentOfTheChainAndNeverAgainAfterItSettled(): Unit = runBlocking {
        for (on in On.entries) {
            val (run, payer) = phoneOfKey1(on)
            run.keeps(line(replacement(cancel = false)))
            assertNotNull(run.shown().unconfirmedSend, "$on")
            assertEquals(listOf(SIGNED_TXID, OTHER_SIGNED_TXID).map { KeyNetwork.TEST to it }, run.asked, "$on")
            run.lists(OTHER_SIGNED_TXID, 0, by = payer)
            assertNull(run.shown().unconfirmedSend, "$on")
            run.asked.clear()
            run.shown()
            assertEquals(emptyList(), run.asked, "$on")
        }
    }

    @Test
    fun thePaymentIsLookedUpOnTheNetworkOfTheWalletOnScreen(): Unit = runBlocking {
        for (network in KeyNetwork.entries) {
            val asked = mutableListOf<Pair<KeyNetwork, String>>()
            val core = DescribedCore(
                snapshot = { _, n -> HotWalletSnapshot("next", 80_000uL, 75_000uL, n, HotScan.COMPLETE) },
                history = { _, _ -> emptyList() },
                detail = { _, n, txid ->
                    asked += n to txid
                    null
                },
            )
            val payments = PendingPayments(FakePlainFile().apply { text = line(older, PUBLIC_FINGERPRINT) })
            val jade = PUBLIC_JADE_WALLET.copy(network = network)
            val own = SingleSigRecord("sig_1", "w", AddressType.TAPROOT, PUBLIC_FINGERPRINT, "tpub", "tb1p", network = network)
            assertNotEquals(jade.guardKey, own.guardKey)
            DescribedWallet(jade, payments, HardwareLink(null, network) { FakeDeviceLink() }, core, { 1_000L }, keyGuards = payments).refresh()
            PhoneSingleSigChain(own, keyLink = { PhoneKeyLink.Missing }, payments = payments, core = core, nowSeconds = { 1_000L }).refresh()
            assertEquals(listOf(network to SIGNED_TXID, network to SIGNED_TXID), asked)
        }
    }

    private companion object {
        /** The bytes and the txid of the payment a freed wallet makes, which is none of the guards' payments. */
        val NEW_HEX: String = "02000000" + "01" + "11".repeat(32) + "00000000" + "00" + "fdffffff" + "01" + "e803000000000000" + "00" + "00000000"
        val NEW_TXID: String = txidOf(NEW_HEX)!!
    }
}

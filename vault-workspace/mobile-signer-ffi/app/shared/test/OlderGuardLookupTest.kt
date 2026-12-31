package com.mebit.app.data

import com.mebit.app.Place
import com.mebit.app.WriteMode
import com.mebit.app.WriteResult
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
 * Issues #120 and #185. A guard kept under a phone key's fingerprint does not say which wallet of the key paid, so the list of the wallet on screen
 * may never name that payment. The explorer settles it by its txid once a proven block holds it, whichever wallet paid, and the payer's own list
 * does as soon as it names it. Run on the app as it is wired, over an explorer that gives each wallet only its own payments and answers any
 * txid it holds.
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

        /** The explorer holds [txid], in no block with no [confirmations]. A payment in a block says whether that block is [proven], because only then may it settle a guard that needs one. */
        fun lists(txid: String, confirmations: Int, by: String = "a wallet of nobody here", proven: Boolean? = null) {
            require(proven != null || confirmations == 0) { "is the block of $txid proven?" }
            chain[txid] = by to HotTx(txid, -10_500, confirmations.toUInt(), if (confirmations == 0) null else 1_790_000_000uL, proven == true)
        }

        /** The wallet that made the older payment, while it is in the book. */
        val payer get() = app.singleSigs.all.single { it.addressType == AddressType.TAPROOT }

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
            assertEquals(emptyList(), phone.guards.guardLines(), "no guard is left in the file, $story")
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
        for (on in On.entries) for (payerStays in listOf(true, false)) for (where in Where.entries) for (confirmations in listOf(1, 3)) for (restarts in listOf(false, true)) {
            val story = "$on, payerStays=$payerStays, $where, confirmations=$confirmations, restarts=$restarts"
            val (run, payer) = phoneOfKey1(on, payerStays)
            run.keepsOlder(where)
            run.assertStopped(older, "the explorer does not know it, $story")
            run.lists(SIGNED_TXID, 0, by = payer)
            run.assertStopped(older, "no block holds it, $story")

            run.lists(SIGNED_TXID, confirmations, by = payer, proven = true)
            if (restarts) run.launch()
            run.assertFree(story)
            run.launch()
            assertNull(run.shown().unconfirmedSend, "a restart brings nothing back, $story")
        }
    }

    // Issue #185. The explorer names a block for the payment, and nobody could show that the block is still on the best chain.
    @Test
    fun aPaymentInABlockThatNobodyProvedFreesNoWalletOfTheKeyUntilTheLookWorks(): Unit = runBlocking {
        for (on in On.entries) for (payerStays in listOf(true, false)) for (where in Where.entries) for (confirmations in listOf(1, 5, 6)) {
            val story = "$on, payerStays=$payerStays, $where, confirmations=$confirmations"
            val (run, payer) = phoneOfKey1(on, payerStays)
            run.keepsOlder(where)
            run.lists(SIGNED_TXID, confirmations, by = payer, proven = false)
            run.assertStopped(older, story)
            run.launch()
            run.assertStopped(older, "after a restart, $story")
            assertEquals(1, run.phone.guards.guardLines().size, story)

            run.lists(SIGNED_TXID, confirmations, by = payer, proven = true)
            val exits = run.shown()
            assertNull(exits.unconfirmedSend, story)
            assertEquals(SIGNED_TXID, exits.foundUntold(SIGNED_TXID), "the page names it, $story")
            run.assertFree(story)
        }
    }

    // The payer's own list lists it with no block proven, and that is enough, because the wallet holds it whatever block it lands in.
    @Test
    fun aPhoneAndAJadeOfTheKeyBothWaitForTheProofAndThePayersListNeedsNone(): Unit = runBlocking {
        for (first in listOf(On.Phone, On.Jade)) for (byPayer in listOf(false, true)) {
            val story = "$first first, byPayer=$byPayer"
            val (run, payer) = phoneOfKey1(On.Jade)
            run.keeps(line(older))
            run.lists(SIGNED_TXID, 2, by = payer, proven = false)
            for (on in listOf(On.Phone, On.Jade)) {
                assertNotNull(run.shown(on).unconfirmedSend, "$on, $story")
                assertFalse(run.pay(on), "$on, $story")
            }
            assertEquals(emptyList(), run.posts, story)
            if (byPayer) assertNull(run.app.singleSigs.chain(run.payer).apply { refresh() }.unconfirmedSend, story) else run.lists(SIGNED_TXID, 2, by = payer, proven = true)
            for (on in listOf(first, On.entries.first { it != first })) {
                assertNull(run.shown(on).unconfirmedSend, "$on, $story")
                assertTrue(run.pay(on), "$on, $story")
            }
        }
    }

    // A reorg took the block that the explorer named, so the next look says in no block. A later block settles the payment.
    @Test
    fun anOlderPaymentWhoseBlockWasLostStopsTheKeyUntilALaterBlockIsProven(): Unit = runBlocking {
        for (on in On.entries) for (chain in listOf(older, replacement(cancel = false), replacement(cancel = true))) for (out in chain.replaces + chain.txid) {
            val story = "$on, ${chain.replaces.size} replaced, cancel=${chain.holdsCancel}, ${out.take(4)}"
            val (run, _) = phoneOfKey1(on)
            run.keeps(line(chain))
            run.lists(out, 2, proven = false)
            run.assertStopped(chain, "in a block nobody proved, $story")
            run.lists(out, 0)
            run.assertStopped(chain, "in the mempool again, $story")
            run.lists(out, 1, proven = false)
            run.assertStopped(chain, "in the next block, not proven yet, $story")
            run.lists(out, 1, proven = true)
            run.assertFree(story)
        }
    }

    // What the look by txid may not decide, the payer's own history does: a row of the older payment settles it with no block too,
    // the row of a block that was lost included, and the page says that the payment is out. Only a cancel in the chain asks for the proof there.
    @Test
    fun theOlderPaymentInThePayersOwnHistoryWithItsBlockLostIsSaidToBeOut(): Unit = runBlocking {
        val run = Run(On.Phone).apply { launch() }
        run.app.importKey(1)
        val payer = run.app.addSingleSig(fp).descriptor
        for ((guard, settles) in listOf(older to true, replacement(cancel = false) to true, replacement(cancel = true) to false)) {
            run.chain.clear()
            run.keeps(line(guard))
            run.lists(SIGNED_TXID, 0, by = payer)
            val exits = run.shown()
            assertEquals(settles, exits.unconfirmedSend == null, "$guard")
            assertEquals(SIGNED_TXID.takeIf { settles }, exits.foundUntold(guard.txid), "$guard")
            if (!settles) run.assertStopped(guard, "$guard")
        }
    }

    // An answer by txid with no block may be of a block that went stale. The payer's own list is read from what its addresses hold now.
    @Test
    fun aPaymentWithNoBlockSettlesOnlyByItsPayersListWhichFreesEveryWalletOfTheKey(): Unit = runBlocking {
        for (on in On.entries) {
            val (run, payer) = phoneOfKey1(on)
            run.keeps(line(older))
            run.lists(SIGNED_TXID, 0, by = payer)
            run.assertStopped(older, "$on")
            assertEquals(line(older), run.phone.guards.text, "$on")

            run.asked.clear()
            assertNull(run.app.singleSigs.chain(run.payer).apply { refresh() }.unconfirmedSend, "the payer's list names it, $on")
            assertNull(run.phone.guards.text, "$on")
            run.assertFree("$on")
            assertEquals(emptyList(), run.asked, "no look was needed, $on")
        }
    }

    @Test
    fun aSettleInOneWalletFreesTheOthersWithNoQuestionOfTheirOwn(): Unit = runBlocking {
        for ((first, second) in listOf(On.Phone to On.Jade, On.Jade to On.Phone)) {
            val (run, payer) = phoneOfKey1(On.Jade)
            run.keeps(line(older))
            for (on in listOf(first, second)) assertNotNull(run.shown(on).unconfirmedSend)
            run.lists(SIGNED_TXID, 1, by = payer, proven = true)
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
                run.lists(SIGNED_TXID, 3, proven = true)
                run.onLookUp = { throw MobileSignerException.InvalidPsbtJson("esplora get: timed out") }
            },
            "the list throws" to { run ->
                run.lists(SIGNED_TXID, 3, proven = true)
                run.app.historyOf = { throw MobileSignerException.InvalidPsbtJson("esplora get: timed out") }
            },
            "no connection" to { run ->
                run.lists(SIGNED_TXID, 3, proven = true)
                run.app.offline = true
            },
            "it knows another payment" to { run -> run.lists(OTHER_SIGNED_TXID, 3, proven = true) },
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
    fun aChainWithACancelSettlesOnlyByAProvenBlock(): Unit = runBlocking {
        val cancel = replacement(cancel = true)
        for (on in On.entries) for (confirmed in listOf(SIGNED_TXID, OTHER_SIGNED_TXID)) {
            val story = "$on, ${if (confirmed == SIGNED_TXID) "the payment" else "the cancel"} in a block"
            val (run, _) = phoneOfKey1(on)
            run.keeps(line(cancel))
            run.lists(SIGNED_TXID, 0)
            run.assertStopped(cancel, "the payment waits, $story")
            run.lists(OTHER_SIGNED_TXID, 0)
            run.assertStopped(cancel, "both wait, $story")
            run.lists(confirmed, 5, proven = false)
            run.assertStopped(cancel, "nobody proved the block, $story")
            run.lists(confirmed, 5, by = run.descriptor, proven = false)
            run.assertStopped(cancel, "nor in the wallet's own list, $story")
            assertEquals(line(cancel), run.phone.guards.text, story)
            run.lists(confirmed, 1, proven = true)
            run.assertFree(story)
        }
    }

    @Test
    fun aRaisedFeeSettlesByAnyPaymentOfItsChain(): Unit = runBlocking {
        val bump = replacement(cancel = false)
        for (on in On.entries) for (listed in listOf(SIGNED_TXID, OTHER_SIGNED_TXID)) {
            val story = "$on, ${listed.take(4)}"
            val (run, _) = phoneOfKey1(on)
            run.keeps(line(bump))
            run.lists(SIGNED_TXID, 0)
            run.lists(OTHER_SIGNED_TXID, 0)
            run.assertStopped(bump, "no block holds either, $story")
            run.lists(listed, 1, proven = true)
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
            run.lists("", 3, proven = true)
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
            run.lists(SIGNED_TXID, 3, proven = true)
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
            run.lists(SIGNED_TXID, 1, by = payer, proven = true)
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
            run.lists(OTHER_SIGNED_TXID, 3, proven = true)
            run.lists(SIGNED_TXID, 3, by = payer, proven = true)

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
            run.lists(SIGNED_TXID, 1, by = payer, proven = true)
            run.onLookUp = {
                run.onLookUp = {}
                assertEquals(Swap.Written, PendingPayments(run.phone.guards).swap(fp, older, next))
            }
            val exits = run.shown()
            assertEquals(OTHER_SIGNED_TXID, assertIs<UnconfirmedSend>(exits.unconfirmedSend, story).txid, story)
            assertEquals(line(next), run.phone.guards.text, story)
            run.lists(SIGNED_TXID, 0, by = payer) // the block went stale
            run.assertStopped(next, story)
            run.lists(SIGNED_TXID, 1, by = payer, proven = true)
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
            run.lists(SIGNED_TXID, 1, by = payer, proven = true)
            run.node = { txid ->
                if (txid == SIGNED_TXID) {
                    assertNotNull(run.shown(on).unconfirmedSend, story)
                    assertFalse(run.pay(on), story)
                    if (lost) throw MobileSignerException.BroadcastUnknown("answer lost")
                }
                HotSendResult(txid)
            }
            assertEquals(Repost.Out, poster.repost(), "the look found it in a block before the node answered, $story")
            assertEquals(listOf(SIGNED_TXID), run.posts, "only the older payment's bytes went, $story")
            assertNull(run.shown(on).unconfirmedSend, "and the next look settles it, $story")
            assertTrue(run.pay(on), story)
        }
    }

    // One wallet raises the fee or cancels, the answer is lost, and another wallet still shows the payment that was replaced.
    @Test
    fun aWalletThatShowsAReplacedPaymentTakesTheReplacementAndSettlesIt(): Unit = runBlocking {
        for (on in On.entries) for (cancel in listOf(false, true)) for (confirmed in listOf(SIGNED_TXID, OTHER_SIGNED_TXID)) {
            val story = "$on, cancel=$cancel, ${confirmed.take(4)} in a block"
            val (run, _) = phoneOfKey1(on)
            run.keeps(line(older))
            run.assertStopped(older, story)
            run.app.next = OTHER_SIGNED_TXID to OTHER_SIGNED_HEX
            run.node = { throw MobileSignerException.BroadcastUnknown("answer lost") }
            val payer = run.app.singleSigs.chain(run.payer).apply { refresh() }
            assertTrue(if (cancel) payer.prepareReplacement(Replacement.Cancel, 9L) else payer.prepareReplacement(Replacement.FeeBump, 9L), story)
            assertEquals(Repost.Unknown, payer.postReplacement(), story)
            run.app.next = NEW_TXID to NEW_HEX
            run.node = { HotSendResult(it) }

            val now = assertIs<UnconfirmedSend>(run.shown().unconfirmedSend, story)
            assertEquals(replacement(cancel).copy(sinceSeconds = now.sinceSeconds), now, "the replacement, with its bytes and its chain, $story")
            run.assertStopped(now, story)
            run.lists(confirmed, 1, proven = true)
            run.assertFree(story)
        }
    }

    // A wallet with a payment of its own shows the key's older one once that stopped its fee bump. Another wallet of the key settles the older one.
    @Test
    fun aWalletThatShowsTheOlderPaymentGoesBackToItsOwnOnceAnotherWalletSettledTheOlder(): Unit = runBlocking {
        val run = phoneOfKey1(On.Phone).first
        run.app.next = OTHER_SIGNED_TXID to OTHER_SIGNED_HEX
        run.node = { throw MobileSignerException.BroadcastUnknown("answer lost") }
        assertFalse(run.pay())
        run.node = { HotSendResult(it) }
        run.phone.guards.text += line(older)
        val chain = run.shown() as PhoneSingleSigChain
        assertFalse(chain.prepareReplacement(Replacement.FeeBump, 9L), "the older payment stops it")
        run.assertStopped(older, "the older payment shows while the phone keeps it")
        assertEquals(older, chain.unconfirmedSend, "with its bytes, over a refresh")

        run.lists(SIGNED_TXID, 0, by = run.payer.descriptor)
        assertNull(run.app.singleSigs.chain(run.payer).apply { refresh() }.unconfirmedSend, "the payer's list settles it")
        run.assertStopped(UnconfirmedSend(OTHER_SIGNED_TXID, 0L), "its own payment is back")
        assertEquals(OTHER_SIGNED_HEX, (chain.unconfirmedSend as UnconfirmedSend).hex, "with its bytes, so it can go again")
        run.app.next = NEW_TXID to NEW_HEX
        run.lists(OTHER_SIGNED_TXID, 0, by = run.descriptor)
        run.assertFree("its own list settles it")
    }

    // The same for a wallet of any kind that meets a line of its own while it shows the older payment.
    @Test
    fun aLineOfTheWalletsOwnShowsOnceTheOlderPaymentItShowedIsGone(): Unit = runBlocking {
        for (on in On.entries) {
            val (run, _) = phoneOfKey1(on)
            val own = UnconfirmedSend(OTHER_SIGNED_TXID, 950L, OTHER_SIGNED_HEX)
            val key = if (on == On.Phone) run.app.singleSigs.all.single { it.descriptor == run.descriptor }.guardKey else run.app.hardware.all.single().guardKey
            run.keeps(line(older))
            assertEquals(older, run.shown().unconfirmedSend, "$on")
            run.phone.guards.text = line(older) + line(own, key)
            assertEquals(older, run.shown().unconfirmedSend, "both are kept, so the screen does not change, $on")
            run.phone.guards.text = line(own, key)
            run.assertStopped(own, "$on")
            assertEquals(own, run.shown().unconfirmedSend, "$on")
        }
    }

    /** The three ways the guard file stops saying what a wallet has out. In the last one another wallet's user cleared the damage. */
    private enum class Damage { Garbage, Unreadable, ClearedByAnother }

    private fun Run.damages(how: Damage) {
        when (how) {
            Damage.Garbage -> phone.guards.text = "garbage\n"
            Damage.Unreadable -> phone.guards.unreadable = true
            Damage.ClearedByAnother -> {
                phone.guards.text = "garbage\n"
                assertTrue(PendingPayments(phone.guards).settle("0badf00d", DamagedGuard))
            }
        }
    }

    /** Key 1's phone with a payment on screen: the key's [older] one, or with [own] the wallet's own, whose answer was lost. */
    private suspend fun showingAPayment(on: On, own: Boolean): Pair<Run, UnconfirmedSend> {
        val run = phoneOfKey1(on, payerStays = false).first
        if (own) {
            run.app.next = OTHER_SIGNED_TXID to OTHER_SIGNED_HEX
            run.node = { throw MobileSignerException.BroadcastUnknown("answer lost") }
            assertFalse(run.pay())
            run.app.next = NEW_TXID to NEW_HEX
            run.node = { HotSendResult(it) }
        } else {
            run.keeps(line(older))
        }
        return run to assertIs<UnconfirmedSend>(run.shown().unconfirmedSend)
    }

    /** Clears [guard] on the wallet's screen, as its user does. */
    private suspend fun Run.clears(guard: Unsettled, story: String) {
        val exits = shown()
        assertEquals(guard, exits.unconfirmedSend, story)
        assertEquals(ClearAnswer.Cleared, exits.clearNow(guard), story)
    }

    // The txid on screen is what the user looks up before the clear. The payment and the damage are two questions, so each takes its own clear.
    @Test
    fun aPaymentOnScreenStaysWhileTheFileIsDamagedAndTheDamageIsAskedAboutAfterIt(): Unit = runBlocking {
        for (on in On.entries) for (own in listOf(false, true)) for (how in Damage.entries) {
            val story = "$on, own=$own, $how"
            val (run, payment) = showingAPayment(on, own)
            run.damages(how)
            repeat(2) {
                run.assertStopped(payment, story)
                assertFalse(run.shown().unconfirmedClearOffered(), "the damage does not bring the clear forward, $story")
            }
            assertEquals(payment, run.shown().unconfirmedSend, "with its bytes, $story")
            val before = run.posts.size
            run.clears(payment, story)
            assertFalse(run.pay(), "the damage still stops it, $story")
            run.clears(DamagedGuard, story)
            assertEquals(before, run.posts.size, story)
            assertNull(run.shown().unconfirmedSend, story)
            assertTrue(run.pay(), story)
        }
    }

    @Test
    fun aFileThatReadsAgainDecidesWhatTheWalletThatKeptItsPaymentShows(): Unit = runBlocking {
        val next = replacement(cancel = false)
        for (on in On.entries) for ((name, now) in mapOf("still there" to older, "replaced" to next, "gone" to null)) {
            val story = "$on, $name"
            val (run, payment) = showingAPayment(on, own = false)
            run.damages(Damage.Unreadable)
            run.assertStopped(payment, story)
            run.phone.guards.text = now?.let(::line)
            run.phone.guards.unreadable = false
            assertEquals(now, run.shown().unconfirmedSend, story)
            if (now != null) run.lists(now.txid, 1, proven = true)
            run.assertFree(story)
        }
    }

    @Test
    fun aWalletThatShowsNothingWhenTheFileGoesBadShowsTheDamage(): Unit = runBlocking {
        for (on in On.entries) for (how in Damage.entries) {
            val (run, _) = phoneOfKey1(on)
            assertNull(run.shown().unconfirmedSend, "$on, $how")
            run.damages(how)
            assertEquals(DamagedGuard, run.shown().unconfirmedSend, "$on, $how")
            assertFalse(run.pay(), "$on, $how")
            assertEquals(emptyList(), run.posts, "$on, $how")
        }
    }

    // An older payment moves from a record into a file that was damaged while a wallet shows the damage. The clear of the damage does not speak for it.
    @Test
    fun aPaymentThatArrivesWhileAWalletShowsTheDamageStopsItAfterTheDamageIsCleared(): Unit = runBlocking {
        for (on in On.entries) {
            val (run, _) = phoneOfKey1(on)
            run.damages(Damage.ClearedByAnother)
            assertEquals(DamagedGuard, run.shown().unconfirmedSend, "$on")
            assertTrue(PendingPayments(run.phone.guards).moved(fp, older), "$on")
            run.clears(DamagedGuard, "$on")
            run.assertStopped(older, "$on")
            run.lists(SIGNED_TXID, 1, proven = true)
            run.shown()
            assertTrue((run.shown().unconfirmedSend as? UnconfirmedSend) == null, "a block settles it, $on")
        }
    }

    // A damaged file cannot say that the older payment is the key's, so no look settles it. The wallet's own list still settles its own payment.
    @Test
    fun aPaymentThatIsOutWhileTheFileIsDamagedLeavesTheScreenByTheWalletsListOrByItsUser(): Unit = runBlocking {
        for (on in On.entries) for (how in Damage.entries) {
            val (own, payment) = showingAPayment(on, own = true)
            own.damages(how)
            own.lists(payment.txid, 0, by = own.descriptor)
            assertEquals(DamagedGuard, own.shown().unconfirmedSend, "its own list settles it, $on, $how")

            val old = older.copy(sinceSeconds = 800L)
            val (run, _) = phoneOfKey1(on, payerStays = false)
            run.keeps(line(old))
            assertEquals(old, run.shown().unconfirmedSend, "$on, $how")
            run.damages(how)
            run.lists(SIGNED_TXID, 3, proven = true)
            run.assertStopped(old, "$on, $how")
            assertTrue(run.shown().unconfirmedClearOffered(), "its user has a way out, $on, $how")
            run.clears(old, "$on, $how")
            run.clears(DamagedGuard, "$on, $how")
            assertTrue(run.pay(), "$on, $how")
        }
    }

    // The refresh has read the payment and has not shown it yet when the user's clear drops it. The cleared payment does not come back.
    @Test
    fun aClearThatLandsWhileARefreshReadsThePhoneIsNotUndone(): Unit = runBlocking {
        for (on in On.entries) for (at in 1..3) {
            val (run, _) = phoneOfKey1(on)
            run.keeps(line(older))
            val exits = run.shown()
            var reads = 0
            run.phone.guards.onRead = {
                if (++reads == at) assertEquals(ClearAnswer.Cleared, exits.clearNow(older), "$on, read $at")
            }
            assertNull(run.shown().unconfirmedSend, "$on, read $at")
            run.phone.guards.onRead = {}
            assertTrue(reads >= at, "the clear ran, $on, read $at")
            run.assertFree("$on, read $at")
        }
    }

    @Test
    fun aFileThatReadsAgainShowsItsPaymentAgain(): Unit = runBlocking {
        for (on in On.entries) {
            val (run, _) = phoneOfKey1(on)
            run.keeps(line(older))
            run.phone.guards.unreadable = true
            assertEquals(DamagedGuard, run.shown().unconfirmedSend, "$on")
            assertFalse(run.pay(), "$on")
            run.phone.guards.unreadable = false
            assertEquals(older, run.shown().unconfirmedSend, "the payment, not the damage, $on")
            run.lists(SIGNED_TXID, 1, proven = true)
            run.assertFree("$on")
        }
    }

    @Test
    fun aGuardThePhoneCannotDropStaysAfterTheExplorerKnowsThePayment(): Unit = runBlocking {
        for (on in On.entries) {
            val (run, payer) = phoneOfKey1(on)
            run.keeps(line(older))
            run.lists(SIGNED_TXID, 3, by = payer, proven = true)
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
            if (known) run.lists(SIGNED_TXID, 1, by = payer, proven = true)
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
        run.lists(SIGNED_TXID, 3, proven = true)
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
            run.lists(OTHER_SIGNED_TXID, 1, by = payer, proven = true)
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
                lastReceive = { _, _ -> "next" },
                snapshot = { _, n -> HotWalletSnapshot("next", 80_000uL, 75_000uL, n, HotScan.COMPLETE) },
                history = { _, _ -> emptyList() },
                detail = { _, n, txid ->
                    asked += n to txid
                    null
                },
                findTx = ASKS_NO_NODE,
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

package com.mebit.app.data

import androidx.compose.runtime.snapshots.Snapshot
import com.mebit.app.Place
import com.mebit.app.Why
import com.mebit.app.WriteMode
import com.mebit.app.WriteResult
import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.HotSendResult
import com.mebit.ffi.signer.HotTx
import com.mebit.ffi.signer.MobileSignerException
import com.mebit.ffi.signer.WalletKind
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Issue #125. A build before the key/wallet split kept a pay-twice guard under the phone key's fingerprint, which does not say which
 * wallet of those words paid. A Jade or Safe 7 wallet of the same words must refuse until that payment settles or its user clears it,
 * wherever the phone still keeps that guard. Run on the app as it is wired.
 */
class DeviceWalletOldGuardTest {
    private val fp = fingerprintOfKey(wordsOfKey(1))

    /** Where an earlier build left word of a payment of key 1 that may be out. */
    private enum class Old(val inRecord: Boolean = false, val damaged: Boolean = false) {
        /** The guard file's line of release 1.0.0. */
        Line,

        /** "fingerprint damaged", which release 1.0.0 wrote for the phone keys when another wallet's user cleared a damaged file. */
        DamagedLine(damaged = true),

        /** A damaged file another wallet's user cleared. */
        ClearedFile(damaged = true),

        /** A damaged file as it is. */
        Garbage(damaged = true),

        /** The key's own record, which the guard file could not take the guard from yet. */
        Record(inRecord = true),

        /** A record that names key 1 and does not install, whose guard the guard file could not take yet. */
        BrokenRecord(inRecord = true),
    }

    private class Run(val restarts: Boolean = false) {
        val phone = NamedPhone()
        val posts = mutableListOf<String>()
        var node: (String) -> HotSendResult = { HotSendResult(it) }
        var next = OTHER_SIGNED_TXID to OTHER_SIGNED_HEX
        lateinit var app: NamedApp

        suspend fun launch() {
            app = phone.open()
            app.next = next
            app.post = {
                posts += it
                node(it)
            }
        }

        suspend fun step() {
            if (restarts) launch()
        }

        val jadeOrSafe7: HardwareWallet get() = app.hardware.all.first()

        suspend fun chain(wallet: HardwareWallet = jadeOrSafe7) = app.hardware.chain(wallet).apply { refresh() }
    }

    private val lost: (String) -> HotSendResult = { throw MobileSignerException.BroadcastUnknown("answer lost") }
    private val takes: (String) -> HotSendResult = { HotSendResult(it) }

    /** Writes a record of key [n] at [place] that claims the fingerprint of key [claims] and holds the older payment, as a build before the guard file did. */
    private fun NamedPhone.oldRecord(place: Int, n: Int, claims: Int = n) {
        val bytes = v1Bytes(words = wordsOfKey(n).joinToString(" ").encodeToByteArray(), flags = 8 or 1, fingerprint = fingerprintOfKey(wordsOfKey(claims)).encodeToByteArray()) +
            sendSection(SIGNED_TXID.encodeToByteArray(), 900L)
        assertIs<WriteResult.Written>(shelf.places.getValue(Place.parse(place)!!).write(bytes, WriteMode.Create))
    }

    /** A phone with a device wallet of key 1's words that an earlier build left [old] on, just opened, and with the guard file writable. */
    private suspend fun upgraded(old: Old, kind: WalletKind, type: AddressType, keyOnPhone: Boolean, restarts: Boolean): Run {
        val run = Run(restarts).apply { launch() }
        run.app.importKey(9)
        if (keyOnPhone && !old.inRecord) run.app.importKey(1)
        run.app.addHardware(kind, fp, type)
        val guards = run.phone.guards
        when (old) {
            Old.Line -> guards.text = "$fp $SIGNED_TXID 900 $SIGNED_HEX\n"
            Old.DamagedLine -> guards.text = "$fp damaged\n"
            Old.ClearedFile -> guards.text = "* damaged\naabb0009 cleared\n"
            Old.Garbage -> guards.text = "garbage\n"
            Old.Record -> run.phone.oldRecord(place = 3, n = 1)
            Old.BrokenRecord -> run.phone.oldRecord(place = 3, n = 5, claims = 1)
        }
        guards.failWrite = old.inRecord
        run.launch()
        guards.failWrite = false
        return run
    }

    /** A record that never installs gives its guard back at every launch, so its user removes that broken key first. The guard stays in the file. */
    private suspend fun removeBrokenRecord(old: Old, run: Run) {
        if (old == Old.BrokenRecord) assertEquals(KeyRemoval.Removed, run.app.wallets.removeBrokenKey(Place.parse(3)!!, run.app.book) { true })
    }

    private suspend fun eachStory(stories: suspend (story: String, old: Old, run: Run) -> Unit) {
        for (old in Old.entries) for (kind in listOf(WalletKind.JADE, WalletKind.TREZOR_SAFE7)) for (type in listOf(AddressType.NATIVE_SEGWIT, AddressType.TAPROOT)) {
            for (keyOnPhone in if (old.inRecord) listOf(old == Old.Record) else listOf(true, false)) for (restarts in listOf(false, true)) {
                stories("$old, $kind, $type, keyOnPhone=$keyOnPhone, restarts=$restarts", old, upgraded(old, kind, type, keyOnPhone, restarts))
            }
        }
    }

    @Test
    fun aDeviceWalletRefusesUntilItsUserClearsTheOlderPaymentAndThenPays(): Unit = runBlocking {
        eachStory { story, old, run ->
            assertFalse(run.app.pay(run.jadeOrSafe7), story)
            assertEquals(emptyList(), run.posts, "nothing reached the node, $story")
            run.step()
            val shown = run.chain().unconfirmedSend
            if (old.damaged) assertEquals(DamagedGuard, shown, story) else assertEquals(SIGNED_TXID, assertIs<UnconfirmedSend>(shown, story).txid, story)
            removeBrokenRecord(old, run)
            assertFalse(run.app.pay(run.jadeOrSafe7), story)

            assertEquals(ClearAnswer.Cleared, run.chain().run { clearNow(assertNotNull(unconfirmedSend, story)) }, story)
            run.step()
            assertNull(run.chain().unconfirmedSend, "one clear is enough, $story")
            assertTrue(run.app.pay(run.jadeOrSafe7), story)
            assertEquals(listOf(OTHER_SIGNED_TXID), run.posts, story)
            run.launch()
            assertNull(run.chain().unconfirmedSend, "a restart brings nothing back, $story")
            assertTrue(run.app.pay(run.jadeOrSafe7), story)
        }
    }

    // The screen's state was free when the user signed, so the claim alone stands between the signed payment and the node.
    @Test
    fun aPaymentAlreadySignedOnTheDeviceIsNotPostedOnceTheOlderOneIsFound(): Unit = runBlocking {
        for (old in listOf(Old.Line, Old.DamagedLine, Old.ClearedFile, Old.Garbage)) for (keyOnPhone in listOf(true, false)) {
            val story = "$old, keyOnPhone=$keyOnPhone"
            val run = Run().apply { launch() }
            run.app.importKey(9)
            if (keyOnPhone) run.app.importKey(1)
            val wallet = run.app.addHardware(WalletKind.JADE, fp, AddressType.TAPROOT)
            val chain = run.chain(wallet)
            assertTrue(run.app.signOnDevice(wallet), story)
            run.phone.guards.text = when (old) {
                Old.Line -> "$fp $SIGNED_TXID 900 $SIGNED_HEX\n"
                Old.DamagedLine -> "$fp damaged\n"
                Old.ClearedFile -> "* damaged\n${wallet.guardKey} cleared\n"
                else -> "garbage\n"
            }
            val before = run.phone.guards.text
            assertFalse(chain.post(formOf("tb1qdest", 10_000L)), story)
            assertEquals(emptyList(), run.posts, story)
            assertEquals(before, run.phone.guards.text, "and no guard of its own is left behind, $story")
            assertEquals(old.damaged, chain.unconfirmedSend == DamagedGuard, story)
            assertNotNull(chain.unconfirmedSend, "Send says why, $story")
            assertNotNull(chain.lastError, story)
        }
    }

    @Test
    fun aDeviceWalletIsFreeOnceItsHistoryListsTheOlderPayment(): Unit = runBlocking {
        for (old in listOf(Old.Line, Old.Record, Old.BrokenRecord)) for (restarts in listOf(false, true)) {
            val story = "$old, restarts=$restarts"
            val run = upgraded(old, WalletKind.JADE, AddressType.NATIVE_SEGWIT, keyOnPhone = true, restarts)
            assertNotNull(run.chain().unconfirmedSend, "a history without it settles nothing, $story")
            removeBrokenRecord(old, run)
            run.app.history = listOf(HotTx(SIGNED_TXID, -10_500, 0u, null))
            assertNull(run.chain().unconfirmedSend, story)
            run.step()
            assertTrue(run.app.pay(run.jadeOrSafe7), story)
            run.launch()
            assertNull(run.chain().unconfirmedSend, story)
            assertNull(run.phone.guards.text, "and nothing of it is left in the file, $story")
        }
    }

    @Test
    fun aDeviceWalletPostsTheOlderPaymentsOwnBytesAgain(): Unit = runBlocking {
        for (keyOnPhone in listOf(true, false)) {
            val run = upgraded(Old.Line, WalletKind.TREZOR_SAFE7, AddressType.TAPROOT, keyOnPhone, restarts = false)
            val chain = run.chain()
            run.node = lost
            assertEquals(Repost.Unknown, chain.repost())
            run.node = { throw MobileSignerException.InvalidPsbtJson("invalid PSBT json: esplora post: missing inputs") }
            assertEquals(Repost.Refused, chain.repost())
            assertFalse(run.app.pay(run.jadeOrSafe7), "no answer that it is out, so the guard stays")
            run.node = takes
            assertEquals(Repost.Out, chain.repost())
            assertEquals(listOf(SIGNED_TXID, SIGNED_TXID, SIGNED_TXID), run.posts, "only ever the older payment's bytes")
            assertNull(chain.unconfirmedSend)
            run.launch()
            assertTrue(run.app.pay(run.jadeOrSafe7))
        }
    }

    // A guard from a record has no signed bytes, so there is nothing to post again and it stays.
    @Test
    fun anOlderPaymentWithNoBytesCannotBePostedAgainAndStays(): Unit = runBlocking {
        for (old in listOf(Old.Record, Old.BrokenRecord)) {
            val run = upgraded(old, WalletKind.JADE, AddressType.TAPROOT, keyOnPhone = true, restarts = false)
            assertEquals(Repost.Failed, run.chain().repost(), "$old")
            assertFalse(run.app.pay(run.jadeOrSafe7), "$old")
            assertEquals(emptyList(), run.posts, "$old")
        }
    }

    @Test
    fun aWalletsOwnPaymentAndAnOlderOneAreEachShownAndEachNeedItsOwnWayOut(): Unit = runBlocking {
        for (keyOnPhone in listOf(true, false)) for (restarts in listOf(false, true)) for (way in listOf("clear", "repost", "history")) {
            val story = "$way, keyOnPhone=$keyOnPhone, restarts=$restarts"
            val run = Run(restarts).apply { launch() }
            run.app.importKey(9)
            if (keyOnPhone) run.app.importKey(1)
            val wallet = run.app.addHardware(WalletKind.JADE, fp, AddressType.TAPROOT)
            run.node = lost
            assertFalse(run.app.pay(wallet), story)
            run.node = takes
            // Release 1.0.0 left both: the phone wallet's payment under the key and the device wallet's under its own.
            run.phone.guards.text += "$fp $SIGNED_TXID 900 $SIGNED_HEX\n"
            run.launch()
            run.posts.clear()

            assertEquals(OTHER_SIGNED_TXID, assertIs<UnconfirmedSend>(run.chain().unconfirmedSend, story).txid, "its own first, $story")
            val own = run.chain()
            when (way) {
                "clear" -> assertEquals(ClearAnswer.Cleared, own.clearNow(assertNotNull(own.unconfirmedSend)), story)
                "repost" -> assertEquals(Repost.Out, own.repost(), story)
                else -> {
                    run.app.history = listOf(HotTx(OTHER_SIGNED_TXID, -10_500, 0u, null))
                    own.refresh()
                    run.app.history = emptyList()
                }
            }
            assertEquals(SIGNED_TXID, assertIs<UnconfirmedSend>(own.unconfirmedSend, story).txid, "then the older one, at once, $story")
            run.step()
            run.posts.clear()
            assertFalse(run.app.pay(run.jadeOrSafe7), story)
            assertEquals(emptyList(), run.posts, story)
            assertEquals(ClearAnswer.Cleared, run.chain().run { clearNow(assertNotNull(unconfirmedSend)) }, story)
            run.step()
            assertTrue(run.app.pay(run.jadeOrSafe7), story)
            run.launch()
            assertEquals(emptyList(), run.phone.guards.guardLines(), story)
        }
    }

    // A clear speaks for the payment on the screen. The one that took its place meanwhile must stay.
    @Test
    fun aClearOfAPaymentThatIsNoLongerTheOneKeptFreesNothingElse(): Unit = runBlocking {
        val run = upgraded(Old.Line, WalletKind.JADE, AddressType.TAPROOT, keyOnPhone = true, restarts = false)
        val chain = run.chain()
        val seen = assertIs<UnconfirmedSend>(chain.unconfirmedSend)
        // The phone wallet of the key raised the fee of the older payment.
        assertEquals(Swap.Written, PendingPayments(run.phone.guards).swap(fp, seen, UnconfirmedSend(OTHER_SIGNED_TXID, 950L, OTHER_SIGNED_HEX, listOf(SIGNED_TXID))))
        assertEquals(ClearAnswer.Cleared, chain.clearNow(seen))
        assertEquals(OTHER_SIGNED_TXID, assertIs<UnconfirmedSend>(chain.unconfirmedSend).txid, "the replacement shows in its place")
        assertFalse(run.app.pay(run.jadeOrSafe7))

        // A damage the user did not see: the screen shows a payment while the file goes bad.
        run.phone.guards.text += "x"
        assertEquals(ClearAnswer.Cleared, chain.clearNow(assertNotNull(chain.unconfirmedSend)))
        assertEquals(DamagedGuard, chain.unconfirmedSend)
        assertFalse(run.app.pay(run.jadeOrSafe7))
        assertEquals(emptyList(), run.posts)
    }

    @Test
    fun aClearInOneWalletOfTheKeyIsSeenByTheOthersAndFreesNoGuardOfTheirOwn(): Unit = runBlocking {
        for (byDevice in listOf(true, false)) {
            val run = Run().apply { launch() }
            run.app.importKey(1)
            val phoneWallet = run.app.addSingleSig(fp)
            val taproot = run.app.addHardware(WalletKind.JADE, fp, AddressType.TAPROOT)
            val legacy = run.app.addHardware(WalletKind.TREZOR_SAFE7, fp, AddressType.LEGACY)
            run.node = lost
            assertFalse(run.app.pay(legacy))
            run.node = takes
            run.posts.clear()
            run.phone.guards.text += "$fp $SIGNED_TXID 900 $SIGNED_HEX\n"
            run.launch()
            val phoneChain = run.app.singleSigs.chain(phoneWallet).apply { refresh() }
            val deviceChain = run.chain(taproot)
            assertNotNull(phoneChain.unconfirmedSend)
            assertNotNull(deviceChain.unconfirmedSend)
            val cleared = if (byDevice) deviceChain.clearNow(assertNotNull(deviceChain.unconfirmedSend)) else phoneChain.clearNow(assertNotNull(phoneChain.unconfirmedSend))
            assertEquals(ClearAnswer.Cleared, cleared)
            assertTrue(run.app.pay(phoneWallet), "byDevice=$byDevice")
            assertTrue(run.app.pay(taproot), "byDevice=$byDevice")
            assertFalse(run.app.pay(legacy), "its own payment is another one, byDevice=$byDevice")
            assertEquals(2, run.posts.size)
        }
    }

    /** Key 1, a Jade wallet of its words, and a record that names key 1 and holds the older payment, which this run has not read yet. */
    private suspend fun keyJadeWalletAndUnreadRecord(): Run = Run().apply {
        launch()
        app.importKey(1)
        app.addHardware(WalletKind.JADE, fp, AddressType.TAPROOT)
        phone.oldRecord(place = 3, n = 5, claims = 1)
    }

    /**
     * An owner check reads the record, and then key 1 is deleted inside read [read] of the guard file from now. That read is made for the
     * key's session, to move the record's payment into the file, so the session is empty when it goes on, as a delete on another thread
     * can leave it.
     */
    private suspend fun Run.keyDeletedInRead(read: Int) {
        assertNull(app.wallets.proveOwner("test"), "the owner is proven")
        val session = app.wallets.listed.single().session
        var reads = 0
        phone.guards.onRead = { if (++reads == read) assertTrue(session.forgetSavedWallet()) }
    }

    private fun Run.assertKeyWasDeletedInTheRead() = assertEquals(emptyList(), app.wallets.listed, "the delete landed in the read")

    @Test
    fun aKeyDeletedWhileASignedPaymentAsksForItsOlderOneDoesNotLetItOut(): Unit = runBlocking {
        val run = keyJadeWalletAndUnreadRecord()
        val chain = run.chain()
        assertTrue(run.app.signOnDevice(run.jadeOrSafe7))
        run.keyDeletedInRead(1)
        assertFalse(chain.post(formOf("tb1qdest", 10_000L)))
        run.assertKeyWasDeletedInTheRead()
        assertEquals(emptyList(), run.posts)
        assertEquals(SIGNED_TXID, assertIs<UnconfirmedSend>(chain.unconfirmedSend, "Send says why").txid)
    }

    @Test
    fun aKeyDeletedWhileADeviceWalletOpensStillShowsItsOlderPayment(): Unit = runBlocking {
        val run = keyJadeWalletAndUnreadRecord()
        run.keyDeletedInRead(2) // the first read is for the wallet's own line
        val chain = run.chain()
        run.assertKeyWasDeletedInTheRead()
        assertEquals(SIGNED_TXID, assertIs<UnconfirmedSend>(chain.unconfirmedSend).txid)
    }

    // The clear reads the key's line more than once, and the session it asks is empty from the delete on. The payment must not stay in the file then,
    // where it would stop the wallet again after the next start.
    @Test
    fun aKeyDeletedWhileItsOlderPaymentIsClearedStillLeavesNothingOfThatPayment(): Unit = runBlocking {
        for (read in 1..50) {
            val run = keyJadeWalletAndUnreadRecord()
            assertNull(run.app.wallets.proveOwner("test"))
            val chain = run.chain()
            val older = assertIs<UnconfirmedSend>(chain.unconfirmedSend)
            run.keyDeletedInRead(read)
            assertEquals(ClearAnswer.Cleared, chain.clearNow(older), "read $read")
            if (run.app.wallets.listed.isNotEmpty()) {
                assertTrue(read > 2, "the clear read the file ${read - 1} times")
                return@runBlocking
            }
            run.phone.guards.onRead = {}
            assertNull(run.phone.guards.guardOf(fp), "read $read")
            assertNull(chain.unconfirmedSend, "read $read")
            assertTrue(run.app.pay(run.jadeOrSafe7), "read $read")
            assertEquals(listOf(OTHER_SIGNED_TXID), run.posts, "read $read")
        }
        error("the clear never ended without the delete")
    }

    /** Runs [action] and deletes key 1 at its [look]-th look at that key's fingerprint, as another thread could. False when it looked fewer times. */
    private fun Run.keyDeletedAtLook(look: Int, action: () -> Unit): Boolean {
        val session = app.wallets.listed.single { it.session.fingerprint == fp }.session
        val fingerprint = mutableSetOf<Any>()
        Snapshot.observe(readObserver = { fingerprint += it }) { session.fingerprint }
        var looks = 0
        var deleted = false
        Snapshot.observe(readObserver = {
            if (!deleted && it in fingerprint && ++looks == look) {
                deleted = true
                assertTrue(session.forgetSavedWallet())
            }
        }) { action() }
        return deleted
    }

    @Test
    fun aKeyDeletedWhileADeviceWalletClearsADamagedFileDoesNotDamageItAgain(): Unit = clearsDamageWhileTheKeyIsDeleted(byDevice = true)

    @Test
    fun aKeyDeletedWhileItsPhoneWalletClearsADamagedFileDoesNotDamageItAgain(): Unit = clearsDamageWhileTheKeyIsDeleted(byDevice = false)

    /** One run for each look the clear takes at the key, with the delete at that look, and a last run with no delete. */
    private fun clearsDamageWhileTheKeyIsDeleted(byDevice: Boolean): Unit = runBlocking {
        val others = listOf("aabb0008", "aabb0009", "aabb0010")
        val files = listOf(
            "garbage\n",
            "* damaged\naabb0009 cleared\naabb0008 $SIGNED_TXID 900 $SIGNED_HEX\n",
            "$fp damaged\naabb0008 $SIGNED_TXID 900 $SIGNED_HEX\n",
        )
        for (file in files) {
            var look = 0
            do {
                val story = "look ${++look}, ${file.take(12).trim()}"
                val run = Run().apply { launch() }
                run.app.importKey(1)
                val phoneWallet = run.app.addSingleSig(fp)
                val jade = run.app.addHardware(WalletKind.JADE, fp, AddressType.TAPROOT)
                val guards = run.phone.guards.apply { text = file }
                val before = others.map(guards::guardOf)
                val wallet: GuardExits = if (byDevice) run.chain(jade) else run.app.singleSigs.chain(phoneWallet).apply { refresh() }
                assertEquals(DamagedGuard, wallet.unconfirmedSend, story)

                val deleted = run.keyDeletedAtLook(look) { assertEquals(ClearAnswer.Cleared, wallet.clearNow(DamagedGuard), story) }

                assertEquals(before, others.map(guards::guardOf), "the other wallets keep what they had, $story")
                run.launch()
                val reopened: GuardExits = if (byDevice) run.chain(run.jadeOrSafe7) else run.app.singleSigs.run { chain(all.single()).apply { refresh() } }
                assertNull(reopened.unconfirmedSend, "the damage no longer stops this wallet, $story")
                if (byDevice) assertTrue(run.app.pay(run.jadeOrSafe7), story)
            } while (deleted)
            assertTrue(look > 1, "the clear looks at the key, so a delete can meet it")
        }
    }

    @Test
    fun anOlderPaymentStopsADeviceWalletThroughADeleteAndAnImportOfTheKey(): Unit = runBlocking {
        for (old in listOf(Old.Line, Old.Record)) {
            val run = upgraded(old, WalletKind.JADE, AddressType.TAPROOT, keyOnPhone = true, restarts = true)
            val key = run.app.wallets.listed.single { it.session.fingerprint == fp }
            assertEquals(KeyRemoval.Removed, run.app.wallets.removeKey(key, run.app.book, { true }), "$old")
            assertFalse(run.app.pay(run.jadeOrSafe7), "the key is gone and its payment is not, $old")
            run.launch()
            assertFalse(run.app.pay(run.jadeOrSafe7), "$old")

            // An import waiting at its fingerprint check is no key of the phone yet.
            val staged = assertNotNull(run.app.wallets.beginAdd())
            staged.session.restoreFromWords(wordsOfKey(1), "", accepted = false)
            assertEquals(SaveState.Staged, staged.session.saved)
            assertFalse(run.app.pay(run.jadeOrSafe7), "$old")
            staged.session.acceptStagedKey()
            assertFalse(run.app.pay(run.jadeOrSafe7), "$old")

            // The device wallet itself deleted and made again.
            assertEquals(HardwareRemoval.Removed, run.app.hardware.remove(run.jadeOrSafe7.id) { true })
            run.app.addHardware(WalletKind.TREZOR_SAFE7, fp, AddressType.LEGACY)
            assertFalse(run.app.pay(run.jadeOrSafe7), "$old")
            assertEquals(emptyList(), run.posts, "$old")
            assertEquals(ClearAnswer.Cleared, run.chain().run { clearNow(assertNotNull(unconfirmedSend)) }, "$old")
            assertTrue(run.app.pay(run.jadeOrSafe7), "$old")
        }
    }

    // The rule of a phone wallet is the same one, and its key's own record is where only that key's session looks.
    @Test
    fun aPhoneWalletIsStoppedByTheOlderPaymentInItsKeysRecordUntilItsUserClearsIt(): Unit = runBlocking {
        for (restarts in listOf(false, true)) {
            val run = upgraded(Old.Record, WalletKind.JADE, AddressType.TAPROOT, keyOnPhone = true, restarts)
            val wallet = run.app.addSingleSig(fp)
            assertFalse(run.app.pay(wallet))
            run.step()
            val chain = run.app.singleSigs.chain(wallet).apply { refresh() }
            assertEquals(SIGNED_TXID, assertIs<UnconfirmedSend>(chain.unconfirmedSend).txid)
            assertEquals(ClearAnswer.Cleared, chain.clearNow(assertNotNull(chain.unconfirmedSend)))
            run.step()
            assertTrue(run.app.pay(wallet), "restarts=$restarts")
            assertTrue(run.app.pay(run.jadeOrSafe7), "one clear speaks for the key's older payment, restarts=$restarts")
            assertEquals(2, run.posts.size)
        }
    }

    // Its payment may be out all the same, and the way to post it again needs no key.
    @Test
    fun aPhoneWalletWhoseKeyIsGoneStillShowsTheOlderPayment(): Unit = runBlocking {
        val run = upgraded(Old.Line, WalletKind.JADE, AddressType.TAPROOT, keyOnPhone = true, restarts = true)
        val wallet = run.app.addSingleSig(fp)
        assertEquals(KeyRemoval.Removed, run.app.wallets.removeKey(run.app.wallets.listed.single { it.session.fingerprint == fp }, run.app.book, { true }))
        run.launch()
        val chain = run.app.singleSigs.chain(wallet).apply { refresh() }
        assertFalse(chain.keyPresent)
        assertEquals(SIGNED_TXID, assertIs<UnconfirmedSend>(chain.unconfirmedSend).txid)
        assertEquals(Repost.Out, chain.repost())
        assertTrue(run.app.pay(run.jadeOrSafe7), "and the key's other wallets are free")
    }

    // While the guard is only in a record, a clear that dropped nothing must say so, or the guard comes back at the next launch.
    @Test
    fun aClearTheFileOrTheRecordCannotKeepSaysSoAndTheWalletStaysStopped(): Unit = runBlocking {
        for (old in Old.entries) for (keyOnPhone in if (old.inRecord) listOf(old == Old.Record) else listOf(true, false)) {
            val story = "$old, keyOnPhone=$keyOnPhone"
            val run = upgraded(old, WalletKind.JADE, AddressType.TAPROOT, keyOnPhone, restarts = false)
            run.phone.guards.failWrite = true
            run.phone.guards.failDelete = true
            run.phone.shelf.places.values.forEach { it.write = WriteResult.Unavailable(Why.Other) }
            val chain = run.chain()
            val guard = assertNotNull(chain.unconfirmedSend, story)
            assertEquals(ClearAnswer.NotSaved, chain.clearNow(guard), story)
            assertEquals(guard, chain.unconfirmedSend, story)
            run.phone.guards.failWrite = false
            run.phone.guards.failDelete = false
            run.phone.shelf.places.values.forEach { it.write = null }
            assertFalse(run.app.pay(run.jadeOrSafe7), story)
            assertEquals(emptyList(), run.posts, story)
            removeBrokenRecord(old, run)
            assertEquals(ClearAnswer.Cleared, run.chain().run { clearNow(assertNotNull(unconfirmedSend)) }, story)
            run.launch()
            assertTrue(run.app.pay(run.jadeOrSafe7), story)
        }
    }

    @Test
    fun aClearOfAWalletsOwnPaymentThatTheFileCannotDropSaysSoAndTheWalletStaysStopped(): Unit = runBlocking {
        for (byDevice in listOf(true, false)) {
            val story = "byDevice=$byDevice"
            val run = Run().apply { launch() }
            run.app.importKey(1)
            val phoneWallet = run.app.addSingleSig(fp)
            val jade = run.app.addHardware(WalletKind.JADE, fp, AddressType.TAPROOT)
            suspend fun pay() = if (byDevice) run.app.pay(jade) else run.app.pay(phoneWallet)
            run.node = lost
            assertFalse(pay(), story)
            run.node = takes
            val wallet: GuardExits = if (byDevice) run.app.hardware.chain(jade) else run.app.singleSigs.chain(phoneWallet)
            val own = assertIs<UnconfirmedSend>(wallet.unconfirmedSend, story)
            run.phone.guards.failWrite = true
            run.phone.guards.failDelete = true
            assertEquals(ClearAnswer.NotSaved, wallet.clearNow(own), story)
            assertEquals(own, wallet.unconfirmedSend, story)
            run.phone.guards.failWrite = false
            run.phone.guards.failDelete = false
            assertFalse(pay(), story)
            assertEquals(1, run.posts.size, "only the first payment reached the node, $story")
            assertEquals(ClearAnswer.Cleared, wallet.clearNow(own), story)
            assertTrue(pay(), story)
        }
    }

    @Test
    fun aDeviceWalletOfOtherWordsOrWithNoOlderPaymentPaysAndLeavesTheKeysGuardAlone(): Unit = runBlocking {
        for (old in listOf(null, Old.Line, Old.DamagedLine, Old.Record, Old.BrokenRecord)) for (restarts in listOf(false, true)) {
            val story = "$old, restarts=$restarts"
            val run = if (old == null) Run(restarts).apply { launch() } else upgraded(old, WalletKind.JADE, AddressType.TAPROOT, keyOnPhone = true, restarts)
            if (old == null) run.app.importKey(1)
            val other = run.app.addHardware(WalletKind.TREZOR_SAFE7, if (old == null) fp else "aabb0001")
            repeat(3) {
                assertNull(run.chain(other).unconfirmedSend, story)
                assertTrue(run.app.pay(other), story)
                run.step()
            }
            assertEquals(3, run.posts.size, story)
            if (old == null) assertNull(run.phone.guards.text, "no file is left, $story")
            else assertFalse(run.app.pay(run.app.hardware.all.first()), "the wallet of the key stays stopped, $story")
        }
    }

    // The build before cleared the wallet's own key alone, so its user is asked once more and never again.
    @Test
    fun aDeviceWalletThatClearedADamagedFileInTheBuildBeforeIsAskedOnceMore(): Unit = runBlocking {
        val run = Run(restarts = true).apply { launch() }
        run.app.importKey(9)
        val wallet = run.app.addHardware(WalletKind.JADE, "aabb0001")
        run.phone.guards.text = "* damaged\n${wallet.guardKey} cleared\n"
        assertEquals(DamagedGuard, run.chain(wallet).unconfirmedSend)
        assertTrue(run.chain(wallet).unconfirmedClearOffered(), "the way out is there at once")
        assertEquals(ClearAnswer.Cleared, run.chain(wallet).clearNow(DamagedGuard))
        repeat(2) {
            run.launch()
            assertNull(run.chain(run.app.hardware.all.single()).unconfirmedSend)
            assertTrue(run.app.pay(run.app.hardware.all.single()))
        }
    }

    // Release 1.0.0 wrote no line for the damage it could not name, so its user's clear holds.
    @Test
    fun aDeviceWalletThatClearedADamagedFileInRelease100IsNotAskedAgain(): Unit = runBlocking {
        val run = Run(restarts = true).apply { launch() }
        run.app.importKey(1)
        val wallet = run.app.addHardware(WalletKind.JADE, "aabb0001")
        run.phone.guards.text = "$fp damaged\n"
        run.launch()
        assertTrue(run.app.pay(wallet))
        assertEquals("$fp damaged\n", run.phone.guards.text, "the phone key's word stays")
    }

    // A several-key wallet spends other coins from other addresses behind a guard of its own, so an older one-key payment does not stop it.
    @Test
    fun anOlderPaymentOfOneKeyDoesNotStopASeveralKeyWalletOfTheSameWords(): Unit = runBlocking {
        val run = Run().apply { launch() }
        run.app.importKey(1)
        for (n in 1..2) run.app.addDeviceKey(WalletKind.JADE, "ccdd000$n", "key $n")
        val vault = run.app.addVault(run.app.keyring.keys.take(3))
        assertTrue(vault.keyFingerprints.any { it.equals(fp, ignoreCase = true) })
        run.phone.guards.text = "$fp $SIGNED_TXID 900 $SIGNED_HEX\n"
        assertTrue(run.app.pay(vault))
        assertEquals("$fp $SIGNED_TXID 900 $SIGNED_HEX\n", run.phone.guards.text)
    }
}

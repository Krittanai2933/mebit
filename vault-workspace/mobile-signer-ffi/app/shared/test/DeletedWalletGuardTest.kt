package com.mebit.app.data

import com.mebit.app.Place
import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.HotSendResult
import com.mebit.ffi.signer.MobileSignerException
import com.mebit.ffi.signer.TxSeen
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
 * Issue #119. A wallet deleted while its payment may be out must refuse when it comes back, although the guard file was damaged and
 * another wallet's user cleared that meanwhile. Run on the app as it is wired, for each kind of wallet that broadcasts.
 */
class DeletedWalletGuardTest {
    /** The wallet that pays and leaves the phone ("mine"), and one of the same kind that stays and whose user clears the damage. */
    private abstract class Kind(val name: String) {
        abstract fun file(phone: NamedPhone): FakePlainFile
        abstract suspend fun setUp(app: NamedApp)
        abstract suspend fun pay(app: NamedApp, mine: Boolean): Boolean
        abstract suspend fun guard(app: NamedApp, mine: Boolean): Unsettled?
        abstract suspend fun clear(app: NamedApp, mine: Boolean): ClearAnswer
        abstract suspend fun delete(app: NamedApp)
        abstract suspend fun bringBack(app: NamedApp)
        override fun toString() = name
    }

    private class PhoneWallets : Kind("a phone wallet") {
        private val fps = listOf(1, 2).map { fingerprintOfKey(wordsOfKey(it)) }
        private fun wallet(app: NamedApp, mine: Boolean) = app.singleSigs.all.single { it.fingerprint == fps[if (mine) 0 else 1] }
        private suspend fun chain(app: NamedApp, mine: Boolean) = app.singleSigs.chain(wallet(app, mine)).apply { refresh() }

        override fun file(phone: NamedPhone) = phone.guards
        override suspend fun setUp(app: NamedApp) {
            for (n in listOf(1, 2)) app.importKey(n)
            for (fp in fps) app.addSingleSig(fp)
        }
        override suspend fun pay(app: NamedApp, mine: Boolean) = app.pay(wallet(app, mine))
        override suspend fun guard(app: NamedApp, mine: Boolean) = chain(app, mine).unconfirmedSend
        override suspend fun clear(app: NamedApp, mine: Boolean) = chain(app, mine).run { clearNow(assertNotNull(unconfirmedSend)) }
        override suspend fun delete(app: NamedApp) {
            assertEquals(SingleSigRemoval.Removed, app.singleSigs.remove(wallet(app, mine = true).id) { true })
            assertEquals(KeyRemoval.Removed, app.wallets.removeKey(app.wallets.listed.single { it.session.fingerprint == fps[0] }, app.book, { true }))
        }
        override suspend fun bringBack(app: NamedApp) {
            app.importKey(1)
            app.addSingleSig(fps[0])
        }
    }

    private class HardwareKind : Kind("a hardware wallet") {
        private val fps = listOf("aabb0001", "aabb0002")
        private fun wallet(app: NamedApp, mine: Boolean) = app.hardware.all.single { it.fingerprint == fps[if (mine) 0 else 1] }
        private suspend fun chain(app: NamedApp, mine: Boolean) = app.hardware.chain(wallet(app, mine)).apply { refresh() }

        override fun file(phone: NamedPhone) = phone.guards
        override suspend fun setUp(app: NamedApp) {
            app.importKey(9)
            for (fp in fps) app.addHardware(WalletKind.JADE, fp)
        }
        override suspend fun pay(app: NamedApp, mine: Boolean) = app.pay(wallet(app, mine))
        override suspend fun guard(app: NamedApp, mine: Boolean) = chain(app, mine).unconfirmedSend
        override suspend fun clear(app: NamedApp, mine: Boolean) = chain(app, mine).run { clearNow(assertNotNull(unconfirmedSend)) }
        override suspend fun delete(app: NamedApp) = assertEquals(HardwareRemoval.Removed, app.hardware.remove(wallet(app, mine = true).id) { true })
        override suspend fun bringBack(app: NamedApp) {
            app.addHardware(WalletKind.JADE, fps[0])
        }
    }

    private class SeveralKeys : Kind("a several-key wallet") {
        private val fps = List(4) { "ccdd000$it" }
        private fun keysOf(app: NamedApp, mine: Boolean) = (if (mine) fps.take(3) else fps.drop(1)).map { fp -> app.keyring.keys.single { it.fingerprint.equals(fp, ignoreCase = true) } }
        private fun vault(app: NamedApp, mine: Boolean) = app.vaults.created.single { v -> v.keyFingerprints.any { it.equals(fps[if (mine) 0 else 3], ignoreCase = true) } }
        private fun send(app: NamedApp, mine: Boolean) = app.vaultSend(vault(app, mine)).apply { load() }

        override fun file(phone: NamedPhone) = phone.vaultGuards
        override suspend fun setUp(app: NamedApp) {
            app.importKey(9)
            for (fp in fps) app.addDeviceKey(WalletKind.JADE, fp, "key $fp")
            for (mine in listOf(true, false)) app.addVault(keysOf(app, mine))
        }
        override suspend fun pay(app: NamedApp, mine: Boolean) = app.pay(vault(app, mine))
        override suspend fun guard(app: NamedApp, mine: Boolean) = send(app, mine).guard
        override suspend fun clear(app: NamedApp, mine: Boolean) = send(app, mine).run {
            assertNotNull(guard)
            clearGuard()
        }
        override suspend fun delete(app: NamedApp) = assertEquals(VaultRemoval.Removed, app.vaults.remove(vault(app, mine = true).id) { true })
        override suspend fun bringBack(app: NamedApp) {
            app.addVault(keysOf(app, mine = true))
        }
    }

    private fun kinds() = listOf(PhoneWallets(), HardwareKind(), SeveralKeys())

    private val damages = listOf<Pair<String, (FakePlainFile) -> Unit>>(
        "garbage" to { it.text = "garbage\n" },
        "cut short" to { it.text = it.text.orEmpty().dropLast(5) },
        "unreadable" to { it.unreadable = true },
    )

    /** A phone and its node. [posts] is every payment that reached the node, over every launch. */
    private inner class Run(val restarts: Boolean) {
        val phone = NamedPhone()
        val posts = mutableListOf<String>()
        var node: (String) -> HotSendResult = { HotSendResult(it) }
        lateinit var app: NamedApp
        private var payment = SIGNED_TXID to SIGNED_HEX

        suspend fun launch() {
            app = phone.open()
            app.next = payment
            app.post = {
                posts += it
                node(it)
            }
        }

        /** Between two steps of a story: the app killed and opened again, when this run [restarts]. */
        suspend fun next() {
            if (restarts) launch()
        }

        /** From here on the next signature makes another payment than the first one. */
        fun anotherPayment() {
            payment = OTHER_SIGNED_TXID to OTHER_SIGNED_HEX
            app.next = payment
        }

        val unknown: (String) -> HotSendResult = { throw MobileSignerException.BroadcastUnknown("answer lost") }
        val takes: (String) -> HotSendResult = { HotSendResult(it) }
    }

    @Test
    fun aWalletDeletedWithAPaymentOutStillRefusesOnceItIsBackAfterAnotherWalletsClear(): Unit = runBlocking {
        for (kind in kinds()) for ((damage, damaged) in damages) for (damagedFirst in listOf(false, true)) for (restarts in listOf(false, true)) {
            val story = "$kind, $damage, damaged ${if (damagedFirst) "before" else "after"} the delete, restarts=$restarts"
            val run = Run(restarts).apply { launch() }
            kind.setUp(run.app)
            run.next()

            run.node = run.unknown
            assertFalse(kind.pay(run.app, mine = true), story)
            assertEquals(listOf(SIGNED_TXID), run.posts, "the payment may be out, $story")
            run.node = run.takes
            run.next()

            if (damagedFirst) damaged(kind.file(run.phone))
            kind.delete(run.app)
            if (!damagedFirst) damaged(kind.file(run.phone))
            run.next()

            assertEquals(DamagedGuard, kind.guard(run.app, mine = false), story)
            assertEquals(ClearAnswer.Cleared, kind.clear(run.app, mine = false), "the other wallet's clear, $story")
            run.next()
            assertTrue(kind.pay(run.app, mine = false), "the other wallet pays, $story")
            run.next()

            kind.bringBack(run.app)
            run.next()
            val before = run.posts.toList()
            run.anotherPayment()
            assertFalse(kind.pay(run.app, mine = true), "a second payment while the first may be out, $story")
            assertEquals(before, run.posts, "nothing reached the node, $story")
            assertEquals(DamagedGuard, kind.guard(run.app, mine = true), "and Send says so, $story")

            assertEquals(ClearAnswer.Cleared, kind.clear(run.app, mine = true), "its own user's clear, $story")
            run.next()
            assertTrue(kind.pay(run.app, mine = true), story)
            assertEquals(before + OTHER_SIGNED_TXID, run.posts, story)
            run.launch()
            for (mine in listOf(true, false)) assertNull(kind.guard(run.app, mine), "one clear each is enough, $story")
        }
    }

    @Test
    fun aPaymentClearedBeforeItsWalletWasDeletedIsAskedAboutOnceTheWalletIsBack(): Unit = runBlocking {
        for (kind in kinds()) for (restarts in listOf(false, true)) {
            val story = "$kind, restarts=$restarts"
            val run = Run(restarts).apply { launch() }
            kind.setUp(run.app)
            run.node = run.unknown
            assertFalse(kind.pay(run.app, mine = true), story)
            assertEquals(ClearAnswer.Cleared, kind.clear(run.app, mine = true), story)
            run.next()
            kind.delete(run.app)
            run.next()
            kind.bringBack(run.app)
            run.next()

            run.node = run.takes
            run.anotherPayment()
            run.app.node = { _, txid -> if (txid == SIGNED_TXID) TxSeen.UNCONFIRMED else TxSeen.NOT_KNOWN }
            assertFalse(kind.pay(run.app, mine = true), "the first payment is out after all, $story")
            assertEquals(listOf(SIGNED_TXID), run.posts, story)
            assertTrue(kind.pay(run.app, mine = true), "told once, $story")
            assertEquals(listOf(SIGNED_TXID, OTHER_SIGNED_TXID), run.posts, story)
        }
    }

    @Test
    fun aPaymentMadeAfterTheClearIsKeptThroughADeleteAndASecondDamage(): Unit = runBlocking {
        for (kind in kinds()) for (restarts in listOf(false, true)) {
            val story = "$kind, restarts=$restarts"
            val run = Run(restarts).apply { launch() }
            kind.setUp(run.app)
            kind.file(run.phone).text = "garbage\n"
            assertEquals(ClearAnswer.Cleared, kind.clear(run.app, mine = true), story)
            assertEquals(ClearAnswer.Cleared, kind.clear(run.app, mine = false), story)
            run.next()

            run.node = run.unknown
            assertFalse(kind.pay(run.app, mine = true), story)
            run.next()
            kind.delete(run.app)
            run.next()
            kind.bringBack(run.app)
            run.next()
            assertEquals(SIGNED_TXID, assertIs<UnconfirmedSend>(kind.guard(run.app, mine = true), story).txid)
            run.anotherPayment()
            assertFalse(kind.pay(run.app, mine = true), story)

            kind.delete(run.app)
            kind.file(run.phone).text += "x"
            run.next()
            assertEquals(ClearAnswer.Cleared, kind.clear(run.app, mine = false), "the other wallet's second clear, $story")
            kind.bringBack(run.app)
            run.next()
            assertFalse(kind.pay(run.app, mine = true), "its clear of the first damage says nothing of the second, $story")
            assertEquals(DamagedGuard, kind.guard(run.app, mine = true), story)
            assertEquals(listOf(SIGNED_TXID), run.posts, story)
        }
    }

    @Test
    fun aWalletMadeAfterTheDamageAsksForOneClearAndNoneOnAPhoneWhoseFileWasNeverDamaged(): Unit = runBlocking {
        for (damaged in listOf(true, false)) {
            val run = Run(restarts = true).apply { launch() }
            run.app.importKey(1)
            val first = run.app.addSingleSig(fingerprintOfKey(wordsOfKey(1)))
            if (damaged) {
                run.phone.guards.text = "garbage\n"
                val chain = run.app.singleSigs.chain(first).apply { refresh() }
                assertEquals(ClearAnswer.Cleared, chain.clearNow(DamagedGuard))
            }
            assertTrue(run.app.pay(first))
            val made = run.app.createKey(wordsOfKey(3)).session.fingerprint
            run.app.addSingleSig(made)
            run.app.addHardware(WalletKind.JADE, "aabb0001")
            run.launch()
            val phoneWallet = run.app.singleSigs.all.last()
            val jade = run.app.hardware.all.single()
            for ((name, exits) in listOf("a new key" to run.app.singleSigs.chain(phoneWallet).apply { refresh() }, "a Jade" to run.app.hardware.chain(jade).apply { refresh() })) {
                assertEquals(DamagedGuard.takeIf { damaged }, exits.unconfirmedSend, "$name, damaged=$damaged")
                assertEquals(damaged, exits.unconfirmedClearOffered(), "the way out is there at once, $name, damaged=$damaged")
                if (damaged) assertEquals(ClearAnswer.Cleared, exits.clearNow(DamagedGuard), name)
            }
            repeat(2) {
                assertTrue(run.app.pay(phoneWallet), "payment ${it + 1}, damaged=$damaged")
                assertTrue(run.app.pay(jade), "payment ${it + 1}, damaged=$damaged")
                run.launch()
            }
            if (!damaged) assertNull(run.phone.guards.text, "a phone whose file was never damaged keeps no file")
        }
    }

    @Test
    fun aClearOfOneWalletOfAKeyLeavesTheKeysOtherAddressTypeStopped(): Unit = runBlocking {
        val fp = fingerprintOfKey(wordsOfKey(1))
        val run = Run(restarts = true).apply { launch() }
        run.app.importKey(1)
        val native = run.app.addSingleSig(fp)
        run.app.addSingleSig(fp, AddressType.TAPROOT)
        // The payment an earlier build kept under the key's fingerprint does not say which of the two wallets paid.
        run.phone.guards.text = "$fp $TEST_TXID 900\nx"
        run.launch()
        assertEquals(ClearAnswer.Cleared, run.app.singleSigs.chain(native).apply { refresh() }.clearNow(DamagedGuard))
        run.launch()
        assertTrue(run.app.pay(run.app.singleSigs.all.first()), "the wallet whose user cleared it")
        assertFalse(run.app.pay(run.app.singleSigs.all.last()), "the key's other wallet")

        for (wallet in run.app.singleSigs.all) assertEquals(SingleSigRemoval.Removed, run.app.singleSigs.remove(wallet.id) { true })
        assertEquals(KeyRemoval.Removed, run.app.wallets.removeKey(run.app.wallets.listed.single(), run.app.book, { true }))
        run.launch()
        run.app.importKey(1)
        val taproot = run.app.addSingleSig(fp, AddressType.TAPROOT)
        val chain = run.app.singleSigs.chain(taproot).apply { refresh() }
        assertEquals(DamagedGuard, chain.unconfirmedSend, "back after a delete")
        assertEquals(1, run.posts.size)
        assertEquals(ClearAnswer.Cleared, chain.clearNow(DamagedGuard))
        run.launch()
        assertTrue(run.app.pay(run.app.singleSigs.all.single()), "one clear of its own is enough")
    }

    // An older record's payment moves into a file that was damaged, under the key's fingerprint, which stops both wallets of the key.
    @Test
    fun aPaymentKeptUnderTheKeyInAFileThatWasDamagedStopsItsWalletUntilEachPartIsCleared(): Unit = runBlocking {
        val fp = fingerprintOfKey(wordsOfKey(1))
        val run = Run(restarts = false).apply { launch() }
        run.app.importKey(1)
        val wallet = run.app.addSingleSig(fp)
        run.phone.guards.text = "garbage\n"
        assertTrue(PendingPayments(run.phone.guards).settle("aabb0001", DamagedGuard))
        assertTrue(PendingPayments(run.phone.guards).moved(fp, UnconfirmedSend(TEST_TXID, 900L)))
        val chain = run.app.singleSigs.chain(wallet).apply { refresh() }
        var clears = 0
        while (chain.unconfirmedSend != null) {
            assertFalse(run.app.pay(wallet), "after $clears clears")
            assertEquals(ClearAnswer.Cleared, chain.clearNow(assertNotNull(chain.unconfirmedSend)))
            assertTrue(++clears <= 3, "the wallet is never locked for good")
        }
        assertEquals(emptyList(), run.posts)
        run.launch()
        assertTrue(run.app.pay(run.app.singleSigs.all.single()))
    }

    // A phone wallet's clear is two writes, one for its own line and one for the key's.
    @Test
    fun aClearThatStopsHalfwaySaysSoAndTheWalletStaysStoppedUntilAnotherOneEnds(): Unit = runBlocking {
        for (writesBeforeFailure in listOf(0, 1)) for (restart in listOf(false, true)) {
            val story = "$writesBeforeFailure writes, restart=$restart"
            val run = Run(restarts = restart).apply { launch() }
            run.app.importKey(1)
            run.app.addSingleSig(fingerprintOfKey(wordsOfKey(1)))
            val guards = run.phone.guards.apply { text = "garbage\n" }
            val chain = run.app.singleSigs.chain(run.app.singleSigs.all.single()).apply { refresh() }
            val writes = guards.writes
            guards.onRead = { guards.failWrite = guards.writes - writes >= writesBeforeFailure }
            assertEquals(ClearAnswer.NotSaved, chain.clearNow(DamagedGuard), story)
            assertEquals(DamagedGuard, chain.unconfirmedSend, "the screen still says so, $story")
            run.next()
            assertFalse(run.app.pay(run.app.singleSigs.all.single()), story)
            assertEquals(emptyList(), run.posts, story)
            guards.onRead = {}
            guards.failWrite = false
            assertEquals(ClearAnswer.Cleared, run.app.singleSigs.chain(run.app.singleSigs.all.single()).apply { refresh() }.clearNow(DamagedGuard), story)
            run.next()
            assertTrue(run.app.pay(run.app.singleSigs.all.single()), story)
        }
    }

    @Test
    fun aReplacementInAFileThatWasDamagedSurvivesADeleteAndLeavesTheOthersStopped(): Unit = runBlocking {
        val fp = fingerprintOfKey(wordsOfKey(1))
        val run = Run(restarts = true).apply { launch() }
        run.app.importKey(1)
        val wallet = run.app.addSingleSig(fp)
        run.phone.guards.text = "garbage\n"
        val chain = run.app.singleSigs.chain(wallet).apply { refresh() }
        assertEquals(ClearAnswer.Cleared, chain.clearNow(DamagedGuard))
        run.node = run.unknown
        assertFalse(run.app.pay(wallet))
        run.anotherPayment()
        assertTrue(chain.prepareReplacement(Replacement.FeeBump, 10L))
        assertEquals(Repost.Unknown, chain.postReplacement())

        assertEquals(SingleSigRemoval.Removed, run.app.singleSigs.remove(wallet.id) { true })
        run.launch()
        val again = run.app.singleSigs.chain(run.app.addSingleSig(fp)).apply { refresh() }
        val held = assertIs<UnconfirmedSend>(again.unconfirmedSend)
        assertEquals(OTHER_SIGNED_TXID to listOf(SIGNED_TXID), held.txid to held.replaces)
        run.node = run.takes
        assertEquals(Repost.Out, again.repost(), "the same bytes go out again")
        assertNull(again.unconfirmedSend)
        val jade = run.app.addHardware(WalletKind.JADE, "aabb0001")
        assertFalse(run.app.pay(jade), "a wallet that was not here at the damage")
    }

    @Test
    fun forgettingEveryWalletAfterAClearForgetsNoDamage(): Unit = runBlocking {
        for (kind in kinds()) {
            val run = Run(restarts = true).apply { launch() }
            kind.setUp(run.app)
            run.node = run.unknown
            assertFalse(kind.pay(run.app, mine = true))
            run.node = run.takes
            kind.file(run.phone).text += "x"
            assertEquals(ClearAnswer.Cleared, kind.clear(run.app, mine = false), "$kind")
            assertTrue(run.app.wallets.forgetEvery(), "$kind")
            run.launch()
            assertEquals(Place.FIRST, run.app.wallets.all.single().place)
            kind.setUp(run.app)
            run.anotherPayment()
            assertFalse(kind.pay(run.app, mine = true), "$kind")
            assertEquals(listOf(SIGNED_TXID), run.posts, "$kind")
        }
    }

    @Test
    fun aClearOfOneGuardFileNeverFreesTheOther(): Unit = runBlocking {
        val run = Run(restarts = false).apply { launch() }
        val vaults = SeveralKeys().apply { setUp(run.app) }
        val jade = run.app.addHardware(WalletKind.JADE, "aabb0001")
        for (file in listOf(run.phone.guards, run.phone.vaultGuards)) file.text = "garbage\n"
        assertEquals(ClearAnswer.Cleared, run.app.hardware.chain(jade).apply { refresh() }.clearNow(DamagedGuard))
        assertTrue(run.app.pay(jade))
        assertFalse(vaults.pay(run.app, mine = true))
        assertEquals("garbage\n", run.phone.vaultGuards.text)
        assertEquals(ClearAnswer.Cleared, vaults.clear(run.app, mine = true))
        assertTrue(vaults.pay(run.app, mine = true))
        assertFalse(vaults.pay(run.app, mine = false))
    }
}

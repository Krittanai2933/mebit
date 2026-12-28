package com.mebit.app.data

import com.mebit.app.Place
import com.mebit.app.ReadResult
import com.mebit.app.Why
import com.mebit.ffi.signer.HotScan
import com.mebit.ffi.signer.HotSendResult
import com.mebit.ffi.signer.HotWalletSnapshot
import com.mebit.ffi.signer.MobileSignerException
import com.mebit.ffi.signer.PreparedSend
import com.mebit.ffi.signer.QuotedSend
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

private const val MAY_OPEN_LATER_LINE = "เปิดกุญแจไม่ได้ · ปิดแล้วเปิดแอปใหม่ก่อนส่งเงิน"
private const val NEVER_OPENS_LINE = "เปิดกุญแจไม่ได้ · นำเข้า 24 คำเดิมเพื่อส่งเงิน"
private const val DELETED_LINE = "ไม่พบกุญแจนี้ในเครื่อง · นำเข้า 24 คำเดิมเข้าคลังกุญแจเพื่อส่งเงิน"

/** GitHub issue #122: a one-key wallet whose key is on the phone but did not open in this run. */
class UnopenedKeyTest {
    /** One run of the app on a phone, whose one-key wallets are wired as NavGraph wires them and count what they sign and post. */
    private class Run(val app: NamedApp) {
        var signed = 0
        val posted = mutableListOf<String>()
        var post: () -> HotSendResult = { HotSendResult(SIGNED_TXID) }

        private fun signs(rate: ULong): PreparedSend {
            signed++
            return PreparedSend(SIGNED_TXID, SIGNED_HEX, rate * 141uL, 10_000uL)
        }

        val singleSigs = SingleSigWallets(
            app.book,
            phoneKeys = { app.wallets.listed },
            notKept = app.wallets::notKept,
            payments = app.wallets.payments,
            unopened = { app.wallets.unopened },
            core = DescribedCore(
                snapshot = { _, n -> HotWalletSnapshot("tb1qnext", 80_000uL, 75_000uL, n, HotScan.COMPLETE) },
                history = { _, _ -> emptyList() },
                postHex = { _, hex, _ ->
                    posted += hex
                    post()
                },
                lastReceive = { _, _ -> "tb1qoffline" },
                findTx = ASKS_NO_NODE,
            ),
            nowSeconds = { 1_000L },
            quoteSend = { _, _, _, _, _, amount, rate -> QuotedSend(rate * 141uL, amount ?: 50_000uL, 0uL, 141uL) },
            prepareAtRate = { _, _, _, _, _, _, rate -> signs(rate) },
            prepareAll = { _, _, _, _, _, rate -> signs(rate) },
            bumpAtRate = { _, _, _, _, _, rate -> signs(rate) },
            cancelAtRate = { _, _, _, _, _, rate -> signs(rate) },
        )

        fun walletOf(key: Int): SingleSigRecord = singleSigs.all.first { it.fingerprint == fingerprintOfKey(wordsOfKey(key)) }

        fun link(key: Int): PhoneKeyLink = singleSigs.keyLink(walletOf(key))

        suspend fun chain(key: Int): PhoneSingleSigChain = singleSigs.chain(walletOf(key)).apply { refresh() }
    }

    /** A phone with keys 1 to [keys] at their places, each with its one-key wallet. */
    private suspend fun phoneWith(keys: Int): NamedPhone = NamedPhone().also { phone ->
        val app = phone.open()
        for (n in 1..keys) app.importKey(n).also { assertEquals(n, it.place.number) }
        for (n in 1..keys) app.addSingleSig(fingerprintOfKey(wordsOfKey(n)))
    }

    private fun NamedPhone.reads(place: Int, answer: ReadResult?) {
        shelf.places.getValue(Place.all[place - 1]).read = answer
    }

    private suspend fun NamedPhone.launch(): Run = Run(open())

    private suspend fun PhoneSingleSigChain.quoted(): QuoteLoad.Done = quote(SendRequest("tb1qdest", 10_000L, 5L, sendAll = false))

    private val neverOpens = listOf(ReadResult.KeyGone, ReadResult.Unreadable)
    private val mayOpenLater = Why.entries.map { ReadResult.Unavailable(it) } + listOf(ReadResult.Cancelled, ReadResult.Denied, ReadResult.LockedOut)

    @Test
    fun aKeyThatDidNotOpenIsNeverCalledGoneAndTheLineSaysWhetherAnotherLaunchCanHelp(): Unit = runBlocking {
        val phone = phoneWith(2)
        for ((answers, line) in listOf(neverOpens to NEVER_OPENS_LINE, mayOpenLater to MAY_OPEN_LATER_LINE)) for (answer in answers) {
            phone.reads(2, answer)
            val run = phone.launch()
            assertIs<PhoneKeyLink.Present>(run.link(1), "$answer: the key that opened")
            assertIs<QuoteLoad.Quoted>(run.chain(1).quoted(), "$answer: and it can send")
            assertEquals("เปิดกุญแจไม่ได้", run.link(2).keyLine(), "$answer")
            assertEquals(QuoteLoad.Failed(line), run.chain(2).quoted(), "$answer")
            assertEquals(80_000L, run.chain(2).balanceSats, "$answer: the balance still shows")
        }
    }

    @Test
    fun withTwoKeysThatDidNotOpenBothWalletsWaitForAnotherLaunchWhileEitherKeyMayOpen(): Unit = runBlocking {
        val gone = ReadResult.KeyGone
        val later = ReadResult.Unavailable(Why.TryLater)
        val phone = phoneWith(3)
        for ((second, third, line) in listOf(
            Triple(gone, later, MAY_OPEN_LATER_LINE),
            Triple(later, gone, MAY_OPEN_LATER_LINE),
            Triple(later, later, MAY_OPEN_LATER_LINE),
            Triple(gone, gone, NEVER_OPENS_LINE),
        )) {
            phone.reads(2, second)
            phone.reads(3, third)
            val run = phone.launch()
            val case = "key 2 $second, key 3 $third"
            for (n in 2..3) assertEquals(QuoteLoad.Failed(line), run.chain(n).quoted(), "$case: the wallet of key $n")
            assertIs<PhoneKeyLink.Present>(run.link(1), case)
            // The line says to import only when the phone takes an import now.
            assertEquals(line == NEVER_OPENS_LINE, run.app.wallets.addRefusal() == null, case)
        }
    }

    @Test
    fun theOnlyKeyThatNeverOpensLeavesItsWalletWithTheImportLine(): Unit = runBlocking {
        val phone = phoneWith(1)
        phone.reads(1, ReadResult.KeyGone)
        val run = phone.launch()
        assertEquals(emptyList(), run.app.wallets.listed)
        assertEquals("เปิดกุญแจไม่ได้", run.link(1).keyLine())
        assertEquals(QuoteLoad.Failed(NEVER_OPENS_LINE), run.chain(1).quoted())
    }

    @Test
    fun theKeySendsAgainOnceALaterLaunchOpensIt(): Unit = runBlocking {
        val phone = phoneWith(2)
        phone.reads(2, ReadResult.Unavailable(Why.TryLater))
        assertIs<PhoneKeyLink.Unopened>(phone.launch().link(2))
        phone.reads(2, null)
        val run = phone.launch()
        assertEquals(run.app.wallets.at(Place.all[1]), assertIs<PhoneKeyLink.Present>(run.link(2)).key)
        val chain = run.chain(2)
        assertTrue(chain.prepare(10_000L, 5L, "tb1qdest"))
        assertNotNull(chain.post(formOf("tb1qdest", 10_000L)))
        assertEquals(listOf(SIGNED_HEX), run.posted)
    }

    @Test
    fun importingTheSameWordsBringsTheWalletBackWhileTheOldRecordStillDoesNotOpen(): Unit = runBlocking {
        val phone = phoneWith(3)
        phone.reads(2, ReadResult.KeyGone)
        phone.reads(3, ReadResult.KeyGone)
        val run = phone.launch()
        val chain = run.chain(2)
        assertEquals(QuoteLoad.Failed(NEVER_OPENS_LINE), chain.quoted())

        val place = run.app.importKey(2).place
        for ((case, now) in listOf("right after the import" to run, "after a restart" to phone.launch())) {
            assertEquals(setOf(Place.all[1], Place.all[2]), now.app.wallets.unopened.keys, "$case: both records are still listed")
            assertEquals(place, assertIs<PhoneKeyLink.Present>(now.link(2), case).key.place, case)
            assertIs<QuoteLoad.Quoted>(now.chain(2).quoted(), case)
            assertEquals(QuoteLoad.Failed(NEVER_OPENS_LINE), now.chain(3).quoted(), "$case: the other key did not come back with it")
        }
        assertTrue(chain.prepare(10_000L, 5L, "tb1qdest"), "the wallet page open since before the import signs too")
    }

    @Test
    fun aDeletedKeyKeepsItsOwnWordsOnceNoOtherKeyIsUnopened(): Unit = runBlocking {
        val phone = phoneWith(2)
        val run = phone.launch()
        assertEquals(KeyRemoval.Removed, run.app.wallets.removeKey(run.app.wallets.at(Place.all[1]), run.app.book, ownerCheck = { true }))
        for ((case, now) in listOf("right after the delete" to run, "after a restart" to phone.launch())) {
            assertSame(PhoneKeyLink.Missing, now.link(2), case)
            assertEquals("ไม่มีกุญแจในเครื่อง", now.link(2).keyLine(), case)
            assertEquals(QuoteLoad.Failed(DELETED_LINE), now.chain(2).quoted(), case)
            assertEquals("กระเป๋านี้ดูยอดและรับเงินได้เท่านั้น · นำเข้า 24 คำเดิมเข้าคลังกุญแจเพื่อส่งเงิน", now.link(2).cannotSend()?.message, case)
        }

        val other = phoneWith(2)
        other.reads(2, ReadResult.KeyGone)
        val broken = other.launch()
        assertIs<PhoneKeyLink.Unopened>(broken.link(2))
        assertEquals(KeyRemoval.Removed, broken.app.wallets.removeBrokenKey(Place.all[1], broken.app.book) { true })
        assertSame(PhoneKeyLink.Missing, broken.link(2), "the user removed the record that never opens, so its key is gone")
    }

    @Test
    fun noPaymentOrReplacementIsSignedOrPostedForAKeyThatDidNotOpen(): Unit = runBlocking {
        for ((answer, line) in listOf(ReadResult.KeyGone to NEVER_OPENS_LINE, ReadResult.Unavailable(Why.TryLater) to MAY_OPEN_LATER_LINE)) {
            val phone = phoneWith(2)
            phone.reads(2, answer)
            val run = phone.launch()
            val chain = run.chain(2)
            for (sendAll in listOf(false, true)) {
                assertEquals(QuoteLoad.Failed(line), chain.quote(SendRequest("tb1qdest", 10_000L, 5L, sendAll)), "$answer")
                assertFalse(chain.prepare(10_000L, 5L, "tb1qdest", sendAll), "$answer")
                assertEquals(line, chain.lastError)
                assertNull(chain.heldSend)
            }
            assertNull(chain.post(formOf("tb1qdest", 10_000L)), "$answer")
            assertEquals(line, chain.lastError)

            val guard = "${run.walletOf(2).guardKey} $OTHER_SIGNED_TXID 900 $OTHER_SIGNED_HEX\n"
            phone.guards.text = guard
            chain.refresh()
            for (kind in Replacement.entries) {
                assertFalse(chain.prepareReplacement(kind, 10L), "$answer, $kind")
                assertEquals(line, chain.lastError, "$answer, $kind")
                assertEquals(Repost.Failed, chain.postReplacement(), "$answer, $kind")
            }
            assertEquals(0 to emptyList(), run.signed to run.posted.toList(), "$answer: nothing was signed or posted")
            assertEquals(guard, phone.guards.text, "$answer: the payment that may be out still waits")
        }
    }

    /** The retry sends the bytes that the key signed before, so it needs no key, as for a deleted one. */
    @Test
    fun aPaymentSignedBeforeTheKeyStoppedOpeningCanStillBeSentAgainAsItWas(): Unit = runBlocking {
        val phone = phoneWith(2)
        phone.reads(2, ReadResult.KeyGone)
        val run = phone.launch()
        phone.guards.text = "${run.walletOf(2).guardKey} $OTHER_SIGNED_TXID 900 $OTHER_SIGNED_HEX\n"
        assertEquals(Repost.Out, run.chain(2).repost())
        assertEquals(0 to listOf(OTHER_SIGNED_HEX), run.signed to run.posted.toList())
    }

    /** A key deleted beside one that did not open: the app cannot tell the two apart, so the wallet takes the words of the one that did not. */
    @Test
    fun whatAKeySignedIsDroppedWhenTheKeyIsDeletedBesideOneThatDidNotOpen(): Unit = runBlocking {
        for (replacement in listOf(false, true)) {
            val phone = phoneWith(2)
            phone.reads(2, ReadResult.KeyGone)
            val run = phone.launch()
            val chain = run.chain(1)
            assertTrue(chain.prepare(10_000L, 5L, "tb1qdest"))
            if (replacement) {
                run.post = { throw MobileSignerException.BroadcastUnknown("timeout") }
                assertNull(chain.post(formOf("tb1qdest", 10_000L)), "the payment may be out")
                assertTrue(chain.prepareReplacement(Replacement.FeeBump, 10L))
            }
            val before = run.signed to run.posted.toList()

            assertEquals(KeyRemoval.Removed, run.app.wallets.removeKey(run.app.wallets.at(Place.FIRST), run.app.book, ownerCheck = { true }))
            if (replacement) assertEquals(Repost.Failed, chain.postReplacement()) else assertNull(chain.post(formOf("tb1qdest", 10_000L)))
            assertEquals(NEVER_OPENS_LINE, chain.lastError, "replacement $replacement")
            assertNull(chain.heldSend)
            assertNull(chain.heldReplacement)
            assertEquals(before, run.signed to run.posted.toList(), "nothing more was signed or posted, replacement $replacement")
        }
    }

    @Test
    fun onlyAKeyThatOpenedCanBePickedForANewWallet(): Unit = runBlocking {
        val phone = phoneWith(2)
        for (answer in listOf(ReadResult.KeyGone, ReadResult.Unavailable(Why.TryLater))) {
            phone.reads(2, answer)
            val run = phone.launch()
            assertEquals(listOf(fingerprintOfKey(wordsOfKey(1))), run.app.keyring.keys.map { it.fingerprint }, "$answer: only the open key can be picked")
        }
    }

    @Test
    fun deletingTheWalletOfAKeyThatDidNotOpenLeavesItsRecordAndTheSameWordsBringTheWalletBack(): Unit = runBlocking {
        val phone = phoneWith(2)
        phone.reads(2, ReadResult.KeyGone)
        val run = phone.launch()
        val id = run.walletOf(2).id
        assertEquals(SingleSigRemoval.Removed, run.singleSigs.remove(id) { true })
        assertNull(run.singleSigs.find(id))
        assertEquals(setOf(Place.all[1]), run.app.wallets.unopened.keys, "the record that did not open is untouched")
        assertEquals(0, phone.shelf.places.getValue(Place.all[1]).erases)

        run.app.importKey(2)
        run.app.addSingleSig(fingerprintOfKey(wordsOfKey(2)))
        assertIs<PhoneKeyLink.Present>(run.link(2))
    }
}

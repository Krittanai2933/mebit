package com.mebit.app.data

import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.WalletKind
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * What a send captured of a payment before a read of the chain took that payment off its form: a request being built, a signature being
 * made, a signed payment, a post on its way to the claim. Nothing of it may go out after the read, and everything else still may.
 */
class CapturedPaymentTest {
    private val nothing = listOf<Any>("", "", 0L, false)

    /**
     * The first payment of [payer] got no answer. The user clears its guard while a read is as far as [read], and [then] is what the user does
     * next. The read lists the first payment and ends once [then] calls ends, or after it.
     */
    private fun whileAReadRuns(payer: PayingWallet, read: ReadIs, reader: PayingWallet = payer, then: (ends: () -> Unit) -> Unit) = runBlocking {
        val asked = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<Unit>()
        val hangs = {
            asked.complete(Unit)
            runBlocking { answer.awaitSoon() }
        }
        reader.onHistory = {
            if (read == ReadIs.AtItsHistory) hangs()
            reader.listed = listing(FIRST_TX)
        }
        if (read == ReadIs.AtItsCoins) reader.onCoins = hangs
        val runs = launch(Dispatchers.Default, if (read == ReadIs.NotBegun) CoroutineStart.LAZY else CoroutineStart.DEFAULT) { reader.read() }
        if (read != ReadIs.NotBegun) asked.awaitSoon()
        assertEquals(ClearAnswer.Cleared, payer.clearGuard(), "$payer: the clear")
        val ends = {
            answer.complete(Unit)
            runBlocking { runs.join() }
        }
        then(ends)
        ends()
        reader.onHistory = {}
    }

    /** Every wallet of [payers], made anew for each place its read can be at. */
    private fun <T : PayingWallet> atEveryPlace(payers: () -> List<T>, check: (T, ReadIs, where: String) -> Unit) {
        for (read in ReadIs.entries) for (payer in payers()) check(payer, read, "$payer, the read $read")
    }

    /** Nothing but the first payment ever left [wallet], or [payer], the object of it that posted. */
    private fun paidOnce(wallet: PayingWallet, where: String, payer: PayingWallet = wallet) {
        assertEquals(nothing, wallet.typed(), "$where: the form")
        assertEquals(FIRST_TX.txid, wallet.form.found?.txid, "$where: the payment the screens name")
        assertNull(wallet.line, "$where: no second line")
        assertNull(wallet.guard, "$where: the guard")
        assertNull(wallet.file.text, "$where: the guard file")
        assertFalse(wallet.posts(), "$where: one more tap")
        assertNull(wallet.line, "$where: one more tap says nothing new")
        assertEquals(listOf(FIRST_TX.txid), (payer.posted + wallet.posted).distinct(), "$where: paid once")
    }

    // The last moment there is: the post looked at its own state, took the signed payment and is about to claim its guard.
    @Test
    fun aPostOnItsWayToTheClaimStopsThereOnceAReadTookThePayment() = atEveryPlace(::everyPayer) { wallet, read, where ->
        wallet.paysUnknown()
        whileAReadRuns(wallet, read) { ends ->
            assertTrue(wallet.signs(SECOND_TX), "$where: signed again")
            val writes = wallet.file.writes
            wallet.onClock = ends
            assertFalse(wallet.posts(), "$where: the post")
            assertEquals(writes, wallet.file.writes, "$where: no guard is written for it")
        }
        paidOnce(wallet, where)
    }

    @Test
    fun aPaymentThatTheCoreBuildsWhileAReadFindsItIsHeldNowhere() = atEveryPlace(::everyPayer) { wallet, read, where ->
        wallet.paysUnknown()
        whileAReadRuns(wallet, read) { ends ->
            wallet.onBuild = {
                wallet.onBuild = {}
                ends()
            }
            assertFalse(wallet.signs(SECOND_TX), "$where: signed")
            assertFalse(wallet.ready, "$where: held")
        }
        paidOnce(wallet, where)
    }

    // It was signed before the read and waits for one tap.
    @Test
    fun aSignedPaymentThatWaitsForOneTapIsDroppedOnceAReadTookThePayment() = atEveryPlace(::everyPayer) { wallet, read, where ->
        wallet.paysUnknown()
        whileAReadRuns(wallet, read) { ends ->
            assertTrue(wallet.signs(SECOND_TX), where)
            ends()
            assertFalse(wallet.ready, "$where: held")
        }
        paidOnce(wallet, where)
    }

    // One signature of the two is on the payment already, or none.
    @Test
    fun aSeveralKeySignatureMadeWhileAReadFindsThePaymentCountsForNothing() {
        for (read in ReadIs.entries) for (signed in 0..1) for ((name, during) in listOf<Pair<String, PayingVault.(ends: () -> Unit) -> Boolean>>(
            "the owner is asked" to { ends -> runBlocking { send.sign(words(signed)) { true.also { ends() } } } },
            "the core signs" to { ends ->
                onWords = ends
                runBlocking { send.sign(words(signed)) { true } }
            },
        )) {
            val where = "the read $read, $signed signed, $name"
            val wallet = PayingVault().paysUnknown() as PayingVault
            whileAReadRuns(wallet, read) { ends ->
                wallet.signsNext(SECOND_TX)
                assertTrue(wallet.send.prepare(), where)
                for (key in 0 until signed) assertTrue(runBlocking { wallet.send.sign(wallet.words(key)) { true } }, where)
                var asked = 0
                wallet.onWords = { asked++ }
                assertFalse(wallet.during(ends), "$where: the signature")
                assertEquals(0, asked, "$where: the key's words are never used once the payment is found")
            }
            assertEquals(VaultSendState.Form, wallet.send.state, "$where: the payment and its signatures")
            assertNull(wallet.send.busy, "$where: the send is free")
            paidOnce(wallet, where)
        }
    }

    @Test
    fun aDeviceThatSignsWhileAReadFindsThePaymentSignsNothingToPost() {
        atEveryPlace({ listOf(PayingDeviceWallet()) }) { jade, read, where ->
            jade.paysUnknown()
            whileAReadRuns(jade, read) { ends ->
                jade.onDevice = { ends() }
                assertFalse(jade.signs(SECOND_TX), where)
            }
            assertNull(jade.chain.payment, where)
            paidOnce(jade, where)
        }
        atEveryPlace({ listOf(PayingVault()) }) { vault, read, where ->
            vault.paysUnknown()
            whileAReadRuns(vault, read) { ends ->
                vault.signsNext(SECOND_TX)
                assertTrue(vault.send.prepare(), where)
                vault.onDevice = { ends() }
                assertFailsWith<AnswerRefused>(where) { runBlocking { vault.send.signOnDevice(vault.device, JADE_FOUND, NO_CODES, NO_STEPS) } }
            }
            assertEquals(VaultSendState.Form, vault.send.state, where)
            assertNull(vault.send.busy, where)
            paidOnce(vault, where)
        }
    }

    // The new object of the wallet holds the second payment, and the read is told by the old one, which the book no longer names.
    @Test
    fun aWalletRemovedAndAddedAgainPostsNothingOfAPaymentThatItsFormLost() {
        val makes = listOf<(FakePlainFile, PendingPayments) -> PayingWallet>({ f, p -> PayingPhoneWallet(f, p) }, { f, p -> PayingDeviceWallet(f, p) })
        for (make in makes) for (read in ReadIs.entries) for (oldReads in listOf(false, true)) {
            val file = FakePlainFile()
            val payments = PendingPayments(file)
            val old = make(file, payments).paysUnknown()
            val again = make(file, payments)
            val where = "$again, read by the ${if (oldReads) "old" else "new"} object, the read $read"
            assertEquals(FIRST_TX.txid, (again.guard as? UnconfirmedSend)?.txid, "$where: the guard came along")
            whileAReadRuns(again, read, reader = if (oldReads) old else again) { ends ->
                assertTrue(again.signs(SECOND_TX), where)
                ends()
                assertFalse(again.posts(), "$where: the post")
            }
            paidOnce(again, where, payer = old)
        }
    }

    /**
     * A wallet whose payment got no answer, and the wallet the user added in its place: the same words and address type, from the phone to a Jade and
     * from a Jade to the phone. The two share one line of the guard file, and each takes its form from its own list of wallets, as its screens do.
     */
    private fun sameKeyAgain(): List<Pair<PayingWallet, PayingWallet>> {
        val key = phoneWallet()
        val ofDevice = PUBLIC_JADE_WALLET.copy(fingerprint = key.fingerprint, xpub = key.xpub)
        assertEquals(key.guardKey, ofDevice.guardKey)
        fun phone(file: FakePlainFile, payments: PendingPayments): PayingWallet {
            val wallets = SingleSigWallets(SavedVaults.memoryOnly(), phoneKeys = { emptyList() }, notKept = EVERY_KEY_KEPT, unopened = { emptyMap() }, payments = payments)
            return PayingPhoneWallet(file, payments, form = wallets.sendDraft(key))
        }
        fun device(file: FakePlainFile, payments: PendingPayments): PayingWallet =
            PayingDeviceWallet(file, payments, ofDevice, HardwareWallets(SavedVaults.memoryOnly(), payments = payments, keyGuards = payments).sendDraft(ofDevice))
        return listOf(::phone to ::device, ::device to ::phone).map { (first, second) ->
            val file = FakePlainFile()
            val payments = PendingPayments(file)
            first(file, payments).paysUnknown() to second(file, payments)
        }
    }

    // A removal must not make the app forget the form, or the wallet added next starts one that no read of the payment can empty.
    @Test
    fun theWalletsOfOneKeyAndAddressTypeHaveOneFormThroughEveryRemoval(): Unit = runBlocking {
        val app = NamedPhone().open()
        val key = app.importKey(1)
        val fingerprint = app.fingerprintAt(key)
        val phone = app.addSingleSig(fingerprint)
        val form = app.singleSigs.sendDraft(phone)
        assertNotSame(form, app.singleSigs.sendDraft(app.addSingleSig(fingerprint, AddressType.TAPROOT)), "another address type is another wallet")
        assertEquals(SingleSigRemoval.Removed, app.singleSigs.remove(phone.id) { true })
        val jade = app.addHardware(WalletKind.JADE, fingerprint)
        assertSame(form, app.hardware.sendDraft(jade))
        assertEquals(HardwareRemoval.Removed, app.hardware.remove(jade.id) { true })
        assertSame(form, app.singleSigs.sendDraft(app.addSingleSig(fingerprint)))
    }

    @Test
    fun aPaymentOfTheWalletThatTheSameKeyHadOnAnotherDeviceLeavesTheFormThatAsksForItNow() {
        for ((before, now) in sameKeyAgain()) {
            val where = "$before, then $now"
            assertEquals(FIRST_TX.txid, (now.guard as? UnconfirmedSend)?.txid, "$where: the guard came along")
            now.fills()
            assertFalse(now.signs(SECOND_TX) && now.posts(), "$where: before the read")
            assertEquals(EARLIER_UNSETTLED, now.line, where)
            now.listed = listing(FIRST_TX)
            now.reads()
            assertFalse(now.signs(SECOND_TX) && now.posts(), "$where: the same payment again")
            paidOnce(now, where, payer = before)
        }
    }

    @Test
    fun aPaymentOfTheWalletThatTheSameKeyHadOnAnotherDeviceIsNotPaidAgainByWhatIsSignedNow() {
        for (read in ReadIs.entries) for ((before, now) in sameKeyAgain()) {
            val where = "$before, then $now, the read $read"
            now.fills()
            whileAReadRuns(now, read) { ends ->
                assertTrue(now.signs(SECOND_TX), "$where: signed")
                ends()
                assertFalse(now.ready, "$where: what is signed")
                assertFalse(now.posts(), "$where: the post after the read")
            }
            paidOnce(now, where, payer = before)
        }
    }

    @Test
    fun aPaymentOfTheWalletThatTheSameKeyHadOnAnotherDeviceStopsAPostOnItsWayToTheClaim() {
        for (read in ReadIs.entries) for (oldReads in listOf(false, true)) for ((before, now) in sameKeyAgain()) {
            val where = "$before, then $now, read by the ${if (oldReads) "removed" else "new"} one, the read $read"
            now.fills()
            whileAReadRuns(now, read, reader = if (oldReads) before else now) { ends ->
                assertTrue(now.signs(SECOND_TX), "$where: signed")
                now.onClock = ends
                assertFalse(now.posts(), "$where: the post")
            }
            paidOnce(now, where, payer = before)
        }
    }

    // No read has to end for this one: what was signed for one payment never goes out for a form that asks for another.
    @Test
    fun whatIsSignedGoesOutOnlyForTheFormThatStillAsksForIt() {
        val changes = listOf<Pair<String, PayingWallet.() -> Unit>>(
            "another recipient" to { form.destination = OTHER_PAYEE },
            "one sat more" to { form.setAmountInSats(PAID_SATS + 1) },
            "a send all" to { form.setSendAll(ALL_SATS) },
        )
        for ((name, change) in changes) for (wallet in everyPayer()) {
            val where = "$wallet, $name"
            wallet.fills()
            assertTrue(wallet.signs(), "$where: signed")
            wallet.change()
            val typed = wallet.typed()
            assertFalse(wallet.posts(), "$where: the post")
            assertEquals(emptyList(), wallet.posted, where)
            assertNull(wallet.line, "$where: nothing went wrong")
            assertEquals(typed, wallet.typed(), "$where: the form")
            assertNull(wallet.form.found, where)
            assertNull(wallet.file.text, "$where: the guard file")
        }
    }

    // The fee tiers can come back between the signature and the post, and a send all is worked out from them again.
    @Test
    fun aSendAllWhoseSumMovedSinceItWasSignedStillGoesOut() {
        for (wallet in everyPayer()) {
            wallet.form.destination = FIRST_PAYEE
            wallet.form.setSendAll(ALL_SATS)
            assertTrue(wallet.signs(), "$wallet: signed")
            wallet.form.setSendAll(ALL_SATS - 500)
            assertTrue(wallet.posts(), "$wallet: ${wallet.line}")
            assertEquals(listOf(FIRST_TX.txid), wallet.posted, "$wallet")
        }
    }

    // What the form asks now is not what the read found, so the read leaves it alone. Its post stops once, because nobody told the user of the first one yet.
    @Test
    fun aPaymentThatIsNotTheFoundOneStopsOnceForItThoughTheReadEndsAsItIsPostedAndThenGoes() {
        val others = listOf<Pair<String, PayingWallet.() -> Unit>>(
            "another recipient" to { fills(OTHER_PAYEE) },
            "one sat more" to { fills(sats = PAID_SATS + 1) },
            "a send all to the same recipient" to {
                form.destination = FIRST_PAYEE
                form.setSendAll(ALL_SATS)
            },
        )
        for ((name, types) in others) atEveryPlace(::everyPayer) { wallet, read, at ->
            val where = "$at, $name"
            wallet.paysUnknown()
            whileAReadRuns(wallet, read) { ends ->
                wallet.types()
                val typed = wallet.typed()
                assertTrue(wallet.signs(SECOND_TX), "$where: signed")
                wallet.onClock = {
                    ends()
                    assertEquals(typed, wallet.typed(), "$where: the read leaves the form")
                    assertNull(wallet.form.found, "$where: and no word of the first payment over it")
                }
                assertFalse(wallet.posts(), "$where: the post, before the user was told of the first one")
            }
            val questions = wallet.asked.size
            assertEquals(listOf(FIRST_TX.txid), wallet.posted, where)
            assertEquals(FIRST_TX.txid, wallet.form.found?.txid, "$where: the payment the screens name")
            assertEquals(nothing, wallet.typed(), "$where: the form, which the user fills again once they read of it")
            assertNull(wallet.file.text, "$where: the user was told, so the phone forgets the first one")
            assertFalse(wallet.posts(), "$where: one more tap")

            wallet.types()
            assertTrue(wallet.signs(SECOND_TX), "$where: signed again")
            assertTrue(wallet.posts(), "$where: the next try, ${wallet.line}")
            assertEquals(questions, wallet.asked.size, "$where: and nobody is asked about the first one")
            assertEquals(listOf(FIRST_TX.txid, SECOND_TX.txid), wallet.posted, where)
            assertEquals(SECOND_TX.txid, wallet.slip().first(), "$where: its slip")
            assertNull(wallet.guard, where)
            assertNull(wallet.file.text, where)
        }
    }

    // The user reads that the payment is out, and pays the same amount to the same recipient again on purpose, from the page that says so.
    @Test
    fun theSamePaymentTypedAgainAfterItWasFoundIsANewPayment() {
        for (sendAll in listOf(false, true)) for (wallet in everyPayer()) {
            val where = "$wallet, a send all $sendAll"
            val types = {
                wallet.form.destination = FIRST_PAYEE
                if (sendAll) wallet.form.setSendAll(ALL_SATS) else wallet.form.setAmountInSats(PAID_SATS)
            }
            types()
            assertTrue(wallet.signs(), where)
            wallet.answer = POST_UNKNOWN
            assertFalse(wallet.posts(), where)
            wallet.listed = listing(FIRST_TX)
            wallet.reads()
            assertEquals(nothing, wallet.typed(), where)

            types()
            val typed = wallet.typed()
            assertTrue(wallet.signs(SECOND_TX), "$where: signed")
            wallet.reads()
            assertTrue(wallet.ready, "$where: a read that lists the first one again keeps it")
            assertEquals(typed, wallet.typed(), where)
            assertFalse(wallet.posts(), "$where: its answer is lost")
            assertEquals(SECOND_TX.txid, (wallet.guard as? UnconfirmedSend)?.txid, "$where: its guard")
            wallet.reads()
            assertEquals(SECOND_TX.txid, (wallet.guard as? UnconfirmedSend)?.txid, "$where: the first payment does not settle it")
            assertEquals(typed, wallet.typed(), where)
            wallet.listed = listing(FIRST_TX) + listing(SECOND_TX)
            wallet.reads()
            assertNull(wallet.guard, where)
            assertEquals(SECOND_TX.txid, wallet.form.found?.txid, where)
            assertEquals(nothing, wallet.typed(), where)
        }
    }

    // The claim comes first here. The read waits for it, and what it finds never takes the guard of the payment that went out meanwhile.
    @Test
    fun aReadThatMeetsTheClaimOfTheSecondPaymentWaitsForItAndKeepsItsGuard() {
        for (wallet in everyPayer()) {
            wallet.paysUnknown()
            var formAtTheClaim: List<Any>? = null
            var foundAtTheClaim: PostedPayment? = null
            whileAReadRuns(wallet, ReadIs.AtItsHistory) { ends ->
                assertTrue(wallet.signs(SECOND_TX), "$wallet")
                wallet.file.onWrite = {
                    wallet.file.onWrite = {}
                    // On a scope of its own, because the read ends only once this write lets the lock go.
                    CoroutineScope(Dispatchers.Default).launch { ends() }
                    // Long enough for a read that does not wait for the claim to take the payment off the form under it.
                    runBlocking { delay(100) }
                    formAtTheClaim = wallet.typed()
                    foundAtTheClaim = wallet.form.found
                }
                wallet.answer = { txid ->
                    ends()
                    POST_UNKNOWN(txid)
                }
                assertFalse(wallet.posts(), "$wallet: its answer is lost")
            }
            assertEquals(listOf<Any>(FIRST_PAYEE, "0.001", PAID_SATS, false), formAtTheClaim, "$wallet: the form at the claim")
            assertNull(foundAtTheClaim, "$wallet: at the claim")
            assertEquals(SECOND_TX.txid, (assertNotNull(wallet.guard, "$wallet") as UnconfirmedSend).txid, "$wallet: the second payment may be out, and its guard stays")
            assertEquals(nothing, wallet.typed(), "$wallet: the form")
            assertEquals(FIRST_TX.txid, wallet.form.found?.txid, "$wallet")
            assertFalse(wallet.signs(CANCEL_TX), "$wallet: no third payment")
        }
    }

    // The mempool dropped the payment that a read found, and the core signs the same bytes again. The phone cannot keep their guard, so they stay here.
    @Test
    fun bytesThatNeverLeftThePhoneAreNotReadAsSentThoughAReadFoundThemBefore() {
        val left = mutableListOf<String>()
        for (wallet in everyPayer()) {
            wallet.paysUnknown()
            wallet.listed = listing(FIRST_TX)
            wallet.reads()
            wallet.listed = emptyList()
            wallet.opensSend()
            wallet.fills()
            assertTrue(wallet.signs(FIRST_TX), "$wallet")
            wallet.file.failWrite = true
            val out = wallet.posts()
            assertEquals(1, wallet.posted.size, "$wallet: nothing left the phone")
            if (out || wallet.line == null) left += "$wallet: reads as sent $out, and says ${wallet.line}"
        }
        assertEquals(emptyList(), left)
    }

    // The user cleared the first payment, paid someone else, and typed the first one again, all while one slow read loaded.
    @Test
    fun aPaymentThatWentOutToSomeoneElseMeanwhileDoesNotHideTheFirstFromTheRead() = atEveryPlace(::everyPayer) { wallet, read, where ->
        wallet.paysUnknown()
        whileAReadRuns(wallet, read) { ends ->
            wallet.fills(OTHER_PAYEE)
            assertTrue(wallet.signs(SECOND_TX) && wallet.posts(), "$where: the payment to someone else")
            wallet.opensSend()
            wallet.fills()
            assertTrue(wallet.signs(CANCEL_TX), "$where: the first one signed again")
            ends()
            assertFalse(wallet.posts(), "$where: the first recipient is paid a second time")
        }
        assertEquals(nothing, wallet.typed(), "$where: the form")
        assertEquals(FIRST_TX.txid, wallet.form.found?.txid, where)
        assertEquals(listOf(FIRST_TX.txid, SECOND_TX.txid), wallet.posted, where)
    }

    // The node said no, and the network has the payment all the same: another node took it, or this one had it already.
    @Test
    fun aRefusedPaymentThatALaterReadListsLeavesTheFormAndEverythingSignedSince() {
        for (signed in listOf(false, true)) for (wallet in everyPayer()) {
            val where = "$wallet, signed again $signed"
            wallet.fills()
            assertTrue(wallet.signs(), where)
            wallet.answer = POST_REFUSED
            assertFalse(wallet.posts(), "$where: refused")
            wallet.reads()
            assertNull(wallet.form.found, "$where: no read listed it yet")
            if (signed) assertTrue(wallet.signs(SECOND_TX), "$where: the next try")
            wallet.answer = POST_OUT
            wallet.listed = listing(FIRST_TX)
            wallet.reads()
            assertFalse(wallet.ready, where)
            paidOnce(wallet, where)
        }
    }

    // The node was asked for the history before the payment left the phone, and answers after it.
    @Test
    fun aPaymentThatLeavesWhileTheHistoryLoadsIsFoundByTheSameLoadWhenItListsIt() {
        for (refused in listOf(true, false)) for (wallet in everyPayer()) {
            val where = "$wallet, refused $refused"
            wallet.onHistory = {
                wallet.onHistory = {}
                if (refused) {
                    wallet.fills()
                    wallet.answer = POST_REFUSED
                    assertTrue(wallet.signs() && !wallet.posts(), where)
                    wallet.answer = POST_OUT
                } else {
                    wallet.paysUnknown()
                    assertEquals(ClearAnswer.Cleared, wallet.clearGuard(), where)
                }
                wallet.listed = listing(FIRST_TX)
            }
            wallet.reads()
            paidOnce(wallet, where)
        }
    }

    // The user typed someone else's payment when the read listed the first one, so its form was not told. The next payment that would be posted is
    // stopped, the first one typed again at the claim. After a clear it is any payment, so the user may read of the first one under the other.
    @Test
    fun aPaymentThatAReadListedUnderAnotherOneIsRefusedWhenItIsTypedAgain() {
        for (paysTheOther in listOf(false, true)) for (cleared in listOf(false, true)) for (wallet in everyPayer()) {
            val where = "$wallet, cleared $cleared, the other one paid $paysTheOther"
            wallet.paysUnknown()
            if (cleared) assertEquals(ClearAnswer.Cleared, wallet.clearGuard(), where)
            wallet.fills(OTHER_PAYEE)
            wallet.listed = listing(FIRST_TX)
            wallet.reads()
            assertEquals(OTHER_PAYEE, wallet.form.destination, "$where: what is typed stays")
            assertNull(wallet.guard, "$where: the guard")
            if (paysTheOther && cleared) {
                assertFalse(wallet.signs(SECOND_TX) && wallet.posts(), "$where: the other one waits for a word of the first")
                assertEquals(listOf(FIRST_TX.txid), wallet.posted, "$where: nothing leaves the phone")
                assertEquals(FIRST_TX.txid, wallet.form.found?.txid, "$where: where it went")
                assertEquals(nothing, wallet.typed(), "$where: the form")
                wallet.fills(OTHER_PAYEE)
            }
            if (paysTheOther) assertTrue(wallet.signs(SECOND_TX) && wallet.posts(), "$where: the other one goes out, ${wallet.line}")
            val sent = wallet.posted
            if (paysTheOther && cleared) {
                wallet.opensSend()
                wallet.fills()
                assertTrue(wallet.signs(CANCEL_TX) && wallet.posts(), "$where: once told, the first one typed again is a new payment")
                continue
            }

            wallet.opensSend()
            wallet.fills()
            val writes = wallet.file.writes
            assertFalse(wallet.signs(CANCEL_TX) && wallet.posts(), "$where: the first one again")
            assertEquals(sent, wallet.posted, "$where: nothing leaves the phone")
            assertEquals(writes, wallet.file.writes, "$where: no guard is written for it")
            assertEquals(nothing, wallet.typed(), "$where: the form")
            assertEquals(FIRST_TX.txid, wallet.form.found?.txid, "$where: where it went")
            assertNull(wallet.line, where)

            wallet.fills()
            assertTrue(wallet.signs(CANCEL_TX) && wallet.posts(), "$where: once told, it is a new payment")
        }
    }

    // Two payments may be out, and the user typed one of them again. The page speaks of that one, and a later read of the other.
    @Test
    fun oneReadThatFindsTwoPaymentsNamesTheOneThatTheFormHeld() {
        for (held in listOf(FIRST_TX to FIRST_PAYEE, SECOND_TX to OTHER_PAYEE)) for (wallet in everyPayer()) {
            wallet.paysUnknown()
            assertEquals(ClearAnswer.Cleared, wallet.clearGuard(), "$wallet")
            wallet.paysUnknown(SECOND_TX, OTHER_PAYEE)
            assertEquals(ClearAnswer.Cleared, wallet.clearGuard(), "$wallet")
            wallet.opensSend()
            wallet.fills(held.second)
            wallet.listed = listing(FIRST_TX) + listing(SECOND_TX)
            wallet.reads()
            assertEquals(nothing, wallet.typed(), "$wallet, ${held.second}")
            assertEquals(held.first.txid, wallet.form.found?.txid, "$wallet, ${held.second}: what the page names")

            val other = if (held.first == FIRST_TX) SECOND_TX to OTHER_PAYEE else FIRST_TX to FIRST_PAYEE
            wallet.opensSend()
            wallet.fills(other.second)
            wallet.reads()
            assertEquals(nothing, wallet.typed(), "$wallet, ${other.second} after it")
            assertEquals(other.first.txid, wallet.form.found?.txid, "$wallet, ${other.second} after it: what the page names")
        }
    }

    // Three ways to be told that a payment is out. From then on the same payment typed again is another one, whatever the reads list.
    @Test
    fun onceToldThatAPaymentIsOutTheSamePaymentTypedAgainIsNeverTakenByTheReadsThatListTheFirst() {
        for (told in listOf("its post", "a repost", "a read")) for (wallet in everyPayer()) {
            val where = "$wallet, told by $told"
            if (told == "its post") {
                wallet.fills()
                assertTrue(wallet.signs() && wallet.posts(), where)
            } else {
                wallet.paysUnknown()
            }
            if (told == "a repost") assertEquals(Repost.Out, wallet.reposts(), where)
            wallet.listed = listing(FIRST_TX)
            if (told == "a read") wallet.reads()

            wallet.opensSend()
            wallet.fills()
            val typed = wallet.typed()
            wallet.reads()
            assertEquals(typed, wallet.typed(), "$where: typed again")
            assertNull(wallet.form.found, where)
            assertTrue(wallet.signs(SECOND_TX), "$where: signed")
            wallet.reads()
            assertTrue(wallet.ready, "$where: held")
            wallet.onClock = { wallet.reads() }
            assertTrue(wallet.posts(), "$where: it goes out")
            assertEquals(SECOND_TX.txid, wallet.slip().first(), where)

            wallet.opensSend()
            wallet.fills()
            assertTrue(wallet.signs(CANCEL_TX), "$where: a third one")
            wallet.answer = POST_UNKNOWN
            assertFalse(wallet.posts(), where)
            wallet.reads()
            assertEquals(CANCEL_TX.txid, (wallet.guard as? UnconfirmedSend)?.txid, "$where: the guard of the third")
            assertEquals(typed, wallet.typed(), "$where: and its form")
        }
    }
}

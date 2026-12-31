package com.mebit.app.navigation

import com.mebit.app.Place
import com.mebit.app.data.PostedPayment
import com.mebit.app.data.SendRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class BackStackTest {
    private val p1 = Place.FIRST
    private val p2 = Place.parse(2)!!

    private fun stops(place: Place, vararg routes: MovieRoute) = routes.map { Stop(it, place) }

    @Test
    fun theWalletListAndTheKeyringAreTheOnlyEntryHoweverTheyOpen() {
        val stacks = listOf(
            "first setup" to stops(p1, MovieRoute.Welcome, MovieRoute.KeySource, MovieRoute.KeyCreated, MovieRoute.AddressType, MovieRoute.AppLock),
            "a later add" to stops(p1, MovieRoute.Keyring, MovieRoute.AddKey) + stops(p2, MovieRoute.KeyCreated, MovieRoute.AddressType),
            "a hardware start" to stops(p1, MovieRoute.Welcome, MovieRoute.KeySource, MovieRoute.HardwareWallet, MovieRoute.VerifyKey),
            "a hardware add" to stops(p1, MovieRoute.Keyring, MovieRoute.AddKey, MovieRoute.HardwareWallet, MovieRoute.VerifyKey),
            "a finished vault" to stops(p1, MovieRoute.VaultList, MovieRoute.Policy, MovieRoute.ChooseKeys, MovieRoute.Review, MovieRoute.VaultCreated),
            "the detail a vault send's slip went back to, which its X closes to the list" to stops(
                p1, MovieRoute.VaultList, MovieRoute.ChooseWalletReceive, MovieRoute.VaultDetail,
            ),
        )
        for ((case, stack) in stacks) for (tab in MovieRoute.entries.filter { it.tab }) {
            assertEquals(listOf(Stop(tab, p2)), stackAfterOpen(stack, Stop(tab, p2)), "$case, ${tab.name}")
        }
    }

    @Test
    fun anyOtherScreenGoesOnTopOnce() {
        val base = stops(p1, MovieRoute.VaultList)
        for (route in MovieRoute.entries.filter { !it.tab }) {
            val once = stackAfterOpen(base, Stop(route, p1))
            assertEquals(base + Stop(route, p1), once, route.name)
            assertSame(once, stackAfterOpen(once, Stop(route, p1)), "${route.name} again changes nothing")
        }
    }

    @Test
    fun aFirstSetupBackupGoesToAppLockFromWelcomeAndFinishesKeyAddFromAddKey() {
        val verified = stops(p1, MovieRoute.Welcome, MovieRoute.KeySource, MovieRoute.KeyCreated, MovieRoute.BackupWords, MovieRoute.VerifyWords)
        assertEquals(verified + Stop(MovieRoute.AppLock, p1), stackAfterBackup(verified, inFirstSetup = true), "verified from Welcome")
        val skipped = verified.dropLast(1)
        assertEquals(skipped + Stop(MovieRoute.AppLock, p1), stackAfterBackup(skipped, inFirstSetup = true), "skipped from Welcome")

        val fromKeyring = stops(p1, MovieRoute.Keyring, MovieRoute.AddKey) + stops(p2, MovieRoute.KeyCreated, MovieRoute.BackupWords, MovieRoute.VerifyWords)
        assertEquals(stops(p2, MovieRoute.Keyring), stackAfterBackup(fromKeyring, inFirstSetup = true), "verified from Keyring AddKey")
        val fromChooseKey = stops(p1, MovieRoute.VaultList, MovieRoute.Policy, MovieRoute.ChooseKey, MovieRoute.AddKey) + stops(p2, MovieRoute.KeyCreated, MovieRoute.BackupWords)
        assertEquals(stops(p1, MovieRoute.VaultList, MovieRoute.Policy, MovieRoute.ChooseKey), stackAfterBackup(fromChooseKey, inFirstSetup = true), "skipped from ChooseKey AddKey")
    }

    @Test
    fun aLaterBackupReturnsToTheScreenThatOpenedItWithTheBackupScreensGone() {
        val gate = stops(p1, MovieRoute.VaultList) + stops(p2, MovieRoute.S1HomeSingleSig, MovieRoute.S2ReceiveBackupGate)
        assertEquals(gate, stackAfterBackup(gate + stops(p2, MovieRoute.BackupWords, MovieRoute.VerifyWords), inFirstSetup = false), "after Verify Words")
        assertEquals(gate, stackAfterBackup(gate + stops(p2, MovieRoute.BackupWords), inFirstSetup = false), "a skip from Backup Words")
        assertEquals(gate, stackAfterBackup(gate + stops(p2, MovieRoute.BackupWords, MovieRoute.VerifyWords, MovieRoute.BackupWords), inFirstSetup = false), "a repeated run")
    }

    @Test
    fun aLaterBackupWithNothingBelowItEndsOnTheKeyring() {
        assertEquals(stops(p2, MovieRoute.Keyring), stackAfterBackup(stops(p2, MovieRoute.BackupWords), inFirstSetup = false))
        assertEquals(stops(p1, MovieRoute.Keyring), stackAfterBackup(stops(p1, MovieRoute.VerifyWords), inFirstSetup = false), "the catalog's Verify Words alone")
    }

    private val wizard = stops(p1, MovieRoute.VaultList, MovieRoute.Policy, MovieRoute.ChooseKeys)

    @Test
    fun everyAddThatBeganOnChooseKeysReturnsThereWithTheWizardKept() {
        val retried = keyRetryBackStack(
            (wizard + stops(p1, MovieRoute.AddKey, MovieRoute.HardwareWallet, MovieRoute.VerifyKey, MovieRoute.T14VerifyMismatch)).map { it.route },
            MovieRoute.HardwareWallet,
        ).map { Stop(it, p1) } + Stop(MovieRoute.VerifyKey, p1)
        val adds = listOf(
            "a hardware key" to wizard + stops(p1, MovieRoute.AddKey, MovieRoute.HardwareWallet, MovieRoute.VerifyKey),
            "a pasted key" to wizard + stops(p1, MovieRoute.AddKey, MovieRoute.PairMebitOther, MovieRoute.VerifyKey),
            "a retried hardware key" to retried,
            "a new phone wallet, backed up, with App Lock" to wizard + stops(p1, MovieRoute.AddKey) +
                stops(p2, MovieRoute.KeyCreated, MovieRoute.BackupWords, MovieRoute.VerifyWords, MovieRoute.AddressType, MovieRoute.AppLock),
            "a new phone wallet, backup skipped" to wizard + stops(p1, MovieRoute.AddKey) + stops(p2, MovieRoute.KeyCreated, MovieRoute.AddressType),
            "an imported wallet" to wizard + stops(p1, MovieRoute.AddKey) + stops(p2, MovieRoute.ImportSeed, MovieRoute.AddressType),
            "a new wallet that shares the wizard's place" to wizard + stops(p1, MovieRoute.AddKey, MovieRoute.KeyCreated, MovieRoute.AddressType, MovieRoute.AppLock),
        )
        for ((case, stack) in adds) {
            assertEquals(wizard, stackAfterAdd(stack, MovieRoute.Keyring), "$case ends on the Keyring's rule")
            assertEquals(wizard, stackAfterAdd(stack, MovieRoute.VaultList), "$case ends on the Wallet list's rule")
        }

        val singleSigWizard = stops(p1, MovieRoute.VaultList, MovieRoute.Policy, MovieRoute.ChooseKey)
        val singleSigAdds = listOf(
            "phone create from ChooseKey" to singleSigWizard + stops(p1, MovieRoute.AddKey) + stops(p2, MovieRoute.KeyCreated),
            "phone import from ChooseKey" to singleSigWizard + stops(p1, MovieRoute.AddKey) + stops(p2, MovieRoute.ImportSeed),
            "hardware key from ChooseKey" to singleSigWizard + stops(p1, MovieRoute.AddKey, MovieRoute.HardwareWallet, MovieRoute.VerifyKey),
        )
        for ((case, stack) in singleSigAdds) {
            assertEquals(singleSigWizard, stackAfterAdd(stack, MovieRoute.Keyring), "$case returns to ChooseKey")
            assertTrue(inCreateFlow(stackAfterAdd(stack, MovieRoute.Keyring)), "$case keeps wizard draft")
        }
    }

    @Test
    fun aReturnKeepsEachStopOnItsOwnPlace() {
        val mixed = stops(p1, MovieRoute.VaultList) + stops(p2, MovieRoute.Policy, MovieRoute.ChooseKeys, MovieRoute.AddKey, MovieRoute.HardwareWallet)
        assertEquals(stops(p1, MovieRoute.VaultList) + stops(p2, MovieRoute.Policy, MovieRoute.ChooseKeys), stackAfterAdd(mixed, MovieRoute.Keyring))
    }

    @Test
    fun anAddThatBeganAnywhereElseOpensTheTabAsBefore() {
        val keyringHardware = stops(p1, MovieRoute.Keyring, MovieRoute.AddKey, MovieRoute.HardwareWallet, MovieRoute.VerifyKey)
        assertEquals(stops(p1, MovieRoute.Keyring), stackAfterAdd(keyringHardware, MovieRoute.Keyring), "the Keyring's hardware add")
        val keyringPhone = stops(p1, MovieRoute.Keyring, MovieRoute.AddKey) + stops(p2, MovieRoute.KeyCreated, MovieRoute.AddressType)
        assertEquals(stops(p2, MovieRoute.VaultList), stackAfterAdd(keyringPhone, MovieRoute.VaultList), "the Keyring's phone add")
        val firstSetup = stops(p1, MovieRoute.Welcome, MovieRoute.KeySource, MovieRoute.KeyCreated, MovieRoute.AddressType, MovieRoute.AppLock)
        assertEquals(stops(p1, MovieRoute.VaultList), stackAfterAdd(firstSetup, MovieRoute.VaultList), "a first setup")
        val hardwareStart = stops(p1, MovieRoute.Welcome, MovieRoute.KeySource, MovieRoute.HardwareWallet, MovieRoute.VerifyKey)
        assertEquals(stops(p1, MovieRoute.Keyring), stackAfterAdd(hardwareStart, MovieRoute.Keyring), "a hardware start")
        val singleSig = stops(p1, MovieRoute.VaultList, MovieRoute.Policy) + stops(p2, MovieRoute.KeyCreated, MovieRoute.AddressType, MovieRoute.AppLock)
        assertEquals(stops(p2, MovieRoute.VaultList), stackAfterAdd(singleSig, MovieRoute.VaultList), "3.1.1's single-sig start")
        val catalog = stops(p1, MovieRoute.T15KeyringEmpty, MovieRoute.AddKey, MovieRoute.HardwareWallet, MovieRoute.VerifyKey)
        assertEquals(stops(p1, MovieRoute.Keyring), stackAfterAdd(catalog, MovieRoute.Keyring), "the catalog's empty Keyring")
        val alone = stops(p1, MovieRoute.AddKey, MovieRoute.VerifyKey)
        assertEquals(stops(p1, MovieRoute.Keyring), stackAfterAdd(alone, MovieRoute.Keyring), "an Add Key with nothing under it")
    }

    @Test
    fun anAddEndsOnATabOrNotAtAll() {
        assertFailsWith<IllegalArgumentException> { stackAfterAdd(wizard, MovieRoute.Review) }
    }

    @Test
    fun theWizardIsOpenExactlyWhilePolicyIsOnTheStack() {
        val detour = wizard + stops(p1, MovieRoute.AddKey, MovieRoute.HardwareWallet)
        assertTrue(inCreateFlow(stops(p1, MovieRoute.VaultList, MovieRoute.Policy)))
        assertTrue(inCreateFlow(detour), "the Add Key detour keeps it")
        assertTrue(inCreateFlow(stackAfterAdd(detour, MovieRoute.Keyring)), "so does the return to Choose Keys")
        assertFalse(inCreateFlow(stops(p1, MovieRoute.VaultList)), "Back from Policy drops it")
        assertFalse(inCreateFlow(stackAfterOpen(detour, Stop(MovieRoute.Keyring, p1))), "a tab drops it")
        assertFalse(inCreateFlow(stackAfterOpen(detour, Stop(MovieRoute.VaultList, p1))), "the Wallet list drops it")
        assertFalse(inCreateFlow(stackAfterCreate(wizard + stops(p1, MovieRoute.ScriptType, MovieRoute.Review))), "a created wallet drops it")
    }

    @Test
    fun aVaultPaymentOutLandsOnItsSlipWhoseBackIsTheWalletsDetailWithNoSendScreenUnderIt() {
        val send = arrayOf(MovieRoute.M1SendVault, MovieRoute.M2CollectSignatures, MovieRoute.M8ReviewVault)
        // กลับหน้าหลัก and the system Back both go Back from the slip, so the stack under it is where they land.
        val slip = Stop(MovieRoute.M9SentVault, p1)
        val fromDetail = stops(p1, MovieRoute.VaultList, MovieRoute.VaultDetail, *send)
        assertEquals(stops(p1, MovieRoute.VaultList, MovieRoute.VaultDetail) + slip, stackAfterVaultSend(fromDetail), "back to the detail it began on")
        val viaReceive = stops(p1, MovieRoute.VaultList, MovieRoute.VaultDetail, MovieRoute.M1SendVault, MovieRoute.VaultReceive, *send)
        assertEquals(stops(p1, MovieRoute.VaultList, MovieRoute.VaultDetail) + slip, stackAfterVaultSend(viaReceive), "every send and Receive screen above the detail goes")
        val fromChooser = stops(p1, MovieRoute.VaultList, MovieRoute.ChooseWalletReceive, *send)
        assertEquals(stops(p1, MovieRoute.VaultList, MovieRoute.ChooseWalletReceive, MovieRoute.VaultDetail) + slip, stackAfterVaultSend(fromChooser), "the detail on top of what opened the send")
        assertEquals(stops(p1, MovieRoute.VaultList, MovieRoute.VaultDetail) + slip, stackAfterVaultSend(stops(p1, *send)), "the catalog's send alone")
        val withSignPages = stops(p1, MovieRoute.VaultList, MovieRoute.VaultDetail, MovieRoute.M1SendVault, MovieRoute.M2CollectSignatures, MovieRoute.M3SignOnPhone, MovieRoute.M3SignOnDevice, MovieRoute.M8ReviewVault)
        assertEquals(stops(p1, MovieRoute.VaultList, MovieRoute.VaultDetail) + slip, stackAfterVaultSend(withSignPages), "a sign page left on the stack goes too, the phone's included")
    }

    @Test
    fun adjustFeeLandsOnTheFormAndNeverAboveTheRefusedPayment() {
        val fromDetail = stops(p1, MovieRoute.VaultList, MovieRoute.VaultDetail, MovieRoute.M1SendVault, MovieRoute.M2CollectSignatures)
        assertEquals(stops(p1, MovieRoute.VaultList, MovieRoute.VaultDetail, MovieRoute.M1SendVault), stackAfterAdjustFee(fromDetail), "back to the form under 5.2")
        val catalog = stops(p1, MovieRoute.VaultList, MovieRoute.M2CollectSignatures)
        assertEquals(stops(p1, MovieRoute.VaultList, MovieRoute.M1SendVault), stackAfterAdjustFee(catalog), "the form takes 5.2's place")
        assertEquals(stops(p1, MovieRoute.VaultList, MovieRoute.M1SendVault), stackAfterAdjustFee(stops(p1, MovieRoute.M2CollectSignatures)), "5.2 alone")
        val withSignPage = stops(p2, MovieRoute.VaultDetail, MovieRoute.M2CollectSignatures, MovieRoute.M3SignOnPhone, MovieRoute.M2CollectSignatures)
        assertEquals(stops(p2, MovieRoute.VaultDetail, MovieRoute.M1SendVault), stackAfterAdjustFee(withSignPage), "no send screen stays under the form")
    }

    @Test
    fun aCreatedWalletIsAloneOnTheStackAtTheWizardsPlace() {
        val review = wizard + stops(p2, MovieRoute.ScriptType, MovieRoute.Review)
        assertEquals(listOf(Stop(MovieRoute.VaultCreated, p2)), stackAfterCreate(review))
    }

    /** Opens each of [routes] in turn from [start] the way NavGraph's navigate does, and returns every stack on the way. */
    private fun walk(start: List<Stop>, vararg routes: MovieRoute): List<List<Stop>> =
        routes.toList().runningFold(start) { stack, route -> stackAfterOpen(stack, stopFor(stack.last(), route)) }

    private val oneKeySteps = arrayOf(MovieRoute.Policy, MovieRoute.ChooseKey, MovieRoute.HardwareAddressType, MovieRoute.HardwareReadKey, MovieRoute.HardwareConfirmKey)

    @Test
    fun eachOneKeySetupStepGoesOnTopAndBackReturnsToTheStepBefore() {
        val stacks = walk(stops(p1, MovieRoute.VaultList), *oneKeySteps)
        for (i in 1 until stacks.size) {
            assertEquals(stacks[i - 1], stacks[i].dropLast(1), "Back from ${stacks[i].last().route.name}")
            assertTrue(inCreateFlow(stacks[i]), "the wizard's draft, and so the pick and the type, lives on ${stacks[i].last().route.name}")
            assertEquals(null, stacks[i].last().hardware, "no setup step names a wallet yet")
        }
    }

    @Test
    fun aSavedOneKeyWalletIsAloneOnTheStackNamingItsWallet() {
        val confirm = walk(stops(p1, MovieRoute.VaultList), *oneKeySteps).last()
        val created = stackAfterHardwareCreate(confirm, "hw_2")
        assertEquals(listOf(Stop(MovieRoute.HardwareCreated, p1, "hw_2")), created)
        assertFalse(inCreateFlow(created), "nothing on the stack can reach Confirm Key and save the key again")
        assertEquals(listOf(Stop(MovieRoute.VaultList, p1)), walk(created, MovieRoute.VaultList).last(), "เข้าใช้งานกระเป๋า opens the list alone")
    }

    @Test
    fun aHardwareWalletsScreensKeepItsNameAndBackWalksThemHome() {
        val home = stackAfterOpen(stops(p1, MovieRoute.VaultList), Stop(MovieRoute.HardwareHome, p1, "hw_1"))
        val stacks = walk(home, MovieRoute.HardwareHistory, MovieRoute.HardwareTxDetail)
        assertEquals(listOf("hw_1", "hw_1", "hw_1"), stacks.map { it.last().hardware })
        assertEquals(home, stacks.last().dropLast(2), "Back twice from the detail is Home")
        val other = stackAfterOpen(stacks.last(), Stop(MovieRoute.HardwareReceive, p1, "hw_2"))
        assertEquals(stacks.last(), other.dropLast(1), "a switch to another hardware wallet is a push, and Back undoes it")
        assertEquals(listOf(Stop(MovieRoute.VaultList, p1)), walk(other, MovieRoute.VaultList).last(), "the bar's กระเป๋า drops every hardware screen")
    }

    @Test
    fun aHardwarePaymentGoesOnTopStepByStepAndItsSlipTakesThePlaceOfItsScreens() {
        val home = stackAfterOpen(stops(p1, MovieRoute.VaultList), Stop(MovieRoute.HardwareHome, p1, "hw_1"))
        val stacks = walk(home, MovieRoute.HardwareSend, MovieRoute.HardwareReview, MovieRoute.HardwareSign)
        for (i in 1 until stacks.size) {
            assertEquals(stacks[i - 1], stacks[i].dropLast(1), "Back from ${stacks[i].last().route.name}")
            assertEquals("hw_1", stacks[i].last().hardware)
        }
        val sent = stackAfterSent(stacks.last(), MovieRoute.HardwareSent, PAID)
        assertEquals(home + Stop(MovieRoute.HardwareSent, p1, "hw_1", sent = PAID), sent, "Back from the slip is Home, never a screen that could sign again")
        assertEquals(home, stackAfterSlipHome(sent, MovieRoute.HardwareHome), "the slip's way home is Back to the Home under it")

        assertEquals(stacks[stacks.lastIndex - 1], stackBehindSign(stacks.last(), drafted = true), "Back from Sign is Review")
        assertEquals(home, stackBehindSign(stacks.last(), drafted = false), "Back from Sign once a repost there is out skips Review, whose draft is empty")
        val untypedSend = home + Stop(MovieRoute.HardwareSend, p1, "hw_1")
        val fromCatalog = untypedSend + Stop(MovieRoute.HardwareSign, p1, "hw_1")
        assertEquals(untypedSend, stackBehindSign(fromCatalog, drafted = false), "Back from a Sign the catalog opened over an untyped Send")

        val chooser = stops(p1, MovieRoute.VaultList, MovieRoute.ChooseWalletReceive)
        val fromChooser = stackAfterOpen(chooser, Stop(MovieRoute.HardwareSend, p1, "hw_1"))
        val sentFromChooser = stackAfterSent(walk(fromChooser, MovieRoute.HardwareReview, MovieRoute.HardwareSign).last(), MovieRoute.HardwareSent, PAID)
        assertEquals(chooser + Stop(MovieRoute.HardwareSent, p1, "hw_1", sent = PAID), sentFromChooser)
        assertEquals(sentFromChooser + Stop(MovieRoute.HardwareHome, p1, "hw_1"), stackAfterSlipHome(sentFromChooser, MovieRoute.HardwareHome), "with no Home under it the slip opens one")
        val signAlone = listOf(Stop(MovieRoute.HardwareSign, p1, "hw_1"))
        assertEquals(listOf(Stop(MovieRoute.VaultList, p1), Stop(MovieRoute.HardwareSent, p1, "hw_1", sent = PAID)), stackAfterSent(signAlone, MovieRoute.HardwareSent, PAID), "the catalog's Sign alone")
        assertEquals(signAlone, stackBehindSign(signAlone, drafted = false), "a stale tap on Back never empties the stack")
    }

    // Sign also goes Back by itself, once a clear left it nothing to send. A Back that comes with it, or after it, must not leave the next screen too.
    @Test
    fun backFromHardwareSignChangesNothingOnceSignIsNoLongerOnTop() {
        val home = stackAfterOpen(stops(p1, MovieRoute.VaultList), Stop(MovieRoute.HardwareHome, p1, "hw_1"))
        val (_, send, review, sign) = walk(home, MovieRoute.HardwareSend, MovieRoute.HardwareReview, MovieRoute.HardwareSign)
        val slip = stackAfterSent(sign, MovieRoute.HardwareSent, PAID)
        for (drafted in listOf(true, false)) {
            for (stack in listOf(home, send, review, slip)) {
                assertEquals(stack, stackBehindSign(stack, drafted), "${stack.last().route.name} on top, drafted: $drafted")
            }
            for (then in listOf(true, false)) {
                assertEquals(if (drafted) review else home, stackBehindSign(stackBehindSign(sign, drafted), then), "two Backs of Sign in one frame, drafted: $drafted and then $then")
            }
        }
    }

    @Test
    fun theReceiveSendSwitchTakesThePlaceOfTheScreenItSwitchesFromSoBackLeavesThePair() {
        val pairs = listOf(
            MovieRoute.S3Receive to MovieRoute.S4Send,
            MovieRoute.S2ReceiveBackupGate to MovieRoute.S4Send,
            MovieRoute.VaultReceive to MovieRoute.M1SendVault,
        )
        for ((receive, send) in pairs) {
            val under = stops(p1, MovieRoute.VaultList, MovieRoute.S1HomeSingleSig)
            val switched = walk(under, receive, send, receive, send, receive)
            assertEquals(under + Stop(receive, p1), switched.last(), "${receive.name}: four switches leave one screen over where it opened")
            assertEquals(under, switched.last().dropLast(1), "${receive.name}: one Back leaves the pair")
        }
        val hw = stackAfterOpen(stops(p1, MovieRoute.VaultList), Stop(MovieRoute.HardwareHome, p1, "hw_1"))
        val hwSend = stackAfterOpen(stackAfterOpen(hw, Stop(MovieRoute.HardwareReceive, p1, "hw_1")), Stop(MovieRoute.HardwareSend, p1, "hw_1"))
        assertEquals(hw + Stop(MovieRoute.HardwareSend, p1, "hw_1"), hwSend, "a hardware wallet's switch too")
        val otherWallet = stackAfterOpen(hwSend, Stop(MovieRoute.HardwareReceive, p1, "hw_2"))
        assertEquals(hwSend + Stop(MovieRoute.HardwareReceive, p1, "hw_2"), otherWallet, "another wallet's Receive is a push")
        val otherPlace = stackAfterOpen(stops(p1, MovieRoute.S3Receive), Stop(MovieRoute.S4Send, p2))
        assertEquals(stops(p1, MovieRoute.S3Receive) + Stop(MovieRoute.S4Send, p2), otherPlace, "another phone wallet's Send is a push")
    }

    @Test
    fun aPhoneWalletPaymentsSlipTakesThePlaceOfItsScreensAndItsWayHomeIsBack() {
        val home = stops(p1, MovieRoute.VaultList, MovieRoute.S1HomeSingleSig)
        val sent = stackAfterSent(walk(home, MovieRoute.S4Send, MovieRoute.S5ReviewSign).last(), MovieRoute.S6SentSlip, PAID)
        assertEquals(home + Stop(MovieRoute.S6SentSlip, p1, sent = PAID), sent, "Back from the slip is Home, never the review of a paid payment")
        assertEquals(home, stackAfterSlipHome(sent, MovieRoute.S1HomeSingleSig), "the slip's way home is Back to the Home under it")
        val viaReceive = walk(home, MovieRoute.S3Receive, MovieRoute.S4Send, MovieRoute.S5ReviewSign).last()
        assertEquals(sent, stackAfterSent(viaReceive, MovieRoute.S6SentSlip, PAID), "a switch from Receive leaves no Receive under the slip")
        val chooser = stops(p1, MovieRoute.VaultList, MovieRoute.ChooseWalletReceive)
        val sentFromChooser = stackAfterSent(walk(chooser, MovieRoute.S4Send, MovieRoute.S5ReviewSign).last(), MovieRoute.S6SentSlip, PAID)
        assertEquals(chooser + Stop(MovieRoute.S6SentSlip, p1, sent = PAID), sentFromChooser, "Back from a slip begun on the chooser is the chooser")
    }

    @Test
    fun aSlipKeepsItsPaymentWithItsPlaceAndNoOtherScreenCarriesOne() {
        val next = PAID.copy(txid = "cd".repeat(32), amountSats = 50_000)
        val kinds = listOf(
            Triple(Stop(MovieRoute.S1HomeSingleSig, p1, singleSig = "sig_1"), MovieRoute.S6SentSlip, listOf(MovieRoute.S4Send, MovieRoute.S5ReviewSign)),
            Triple(Stop(MovieRoute.HardwareHome, p1, "hw_1"), MovieRoute.HardwareSent, listOf(MovieRoute.HardwareSend, MovieRoute.HardwareReview, MovieRoute.HardwareSign)),
        )
        for ((home, slip, payment) in kinds) {
            val under = stops(p1, MovieRoute.VaultList, MovieRoute.ChooseWalletReceive)
            val sent = stackAfterSent(under + payment.map { stopFor(home, it) }, slip, PAID)
            assertSame(sent.last(), stackAfterSent(sent, slip, PAID).last(), "$slip: the same payment told twice")
            assertEquals(sent, stackAfterSent(sent, slip, PAID), "$slip: opens once")

            // The way home puts Home on this slip, and the next payment goes out from there.
            val again = stackAfterSent(stackAfterSlipHome(sent, home.route) + payment.map { stopFor(home, it) }, slip, next)
            assertEquals(sent + home + stopFor(home, slip).copy(sent = next), again, "$slip: each slip its own payment")
            assertEquals(listOf(PAID, next), again.mapNotNull { it.sent }, "$slip")
            assertEquals(sent + home, stackAfterSlipHome(again, home.route), "$slip: the way home from the second one")
            for (route in MovieRoute.entries) assertNull(stopFor(again.last(), route).sent, "${route.name} from $slip")
        }
    }

    @Test
    fun aHardwareScreenStaysOnItsWalletAndNoOtherScreenCarriesOne() {
        val created = Stop(MovieRoute.HardwareCreated, p1, "hw_2")
        for (route in MovieRoute.entries) {
            assertEquals(if (route.hardware) "hw_2" else null, stopFor(created, route).hardware, route.name)
            assertEquals(null, stopFor(Stop(MovieRoute.VaultList, p1), route).hardware, "${route.name} from a phone screen")
        }
        assertEquals(p2, stopFor(created, MovieRoute.KeyCreated, p2).place, "a place given wins")
    }

    @Test
    fun aSingleSigScreenStaysOnItsWalletAndSwitchesOnlyWithinTheSameWallet() {
        val created = stackAfterSingleSigCreate(stops(p1, MovieRoute.VaultList, MovieRoute.Policy, MovieRoute.ChooseKey, MovieRoute.SingleSigAddressType), "sig_2")
        assertEquals(listOf(Stop(MovieRoute.SingleSigCreated, p1, singleSig = "sig_2")), created)
        assertFalse(inCreateFlow(created))
        for (route in MovieRoute.entries) {
            assertEquals(if (route.singleSig) "sig_2" else null, stopFor(created.single(), route).singleSig, route.name)
            assertEquals(null, stopFor(Stop(MovieRoute.VaultList, p1), route).singleSig, "${route.name} from VaultList")
        }
        val home = stackAfterOpen(stops(p1, MovieRoute.VaultList), Stop(MovieRoute.S1HomeSingleSig, p1, singleSig = "sig_1"))
        val switched = stackAfterOpen(stackAfterOpen(home, Stop(MovieRoute.S3Receive, p1, singleSig = "sig_1")), Stop(MovieRoute.S4Send, p1, singleSig = "sig_1"))
        assertEquals(home + Stop(MovieRoute.S4Send, p1, singleSig = "sig_1"), switched, "Receive/Send switch replaces within same singleSig wallet")
        val otherSig = stackAfterOpen(switched, Stop(MovieRoute.S3Receive, p1, singleSig = "sig_2"))
        assertEquals(switched + Stop(MovieRoute.S3Receive, p1, singleSig = "sig_2"), otherSig, "another singleSig wallet's Receive is a push")
    }

    @Test
    fun noBarOnlyOverWelcome() {
        assertEquals(false, barShown(MovieRoute.Welcome), "Welcome, then Settings or its node screen")
        for (bottom in listOf(MovieRoute.Keyring, MovieRoute.VaultList)) assertEquals(true, barShown(bottom), "${bottom.name} at the bottom")
        val hardwareFirst = stackAfterAdd(stops(p1, MovieRoute.Welcome, MovieRoute.KeySource, MovieRoute.HardwareWallet, MovieRoute.VerifyKey), MovieRoute.Keyring)
        assertEquals(true, barShown(hardwareFirst.first().route), "a hardware-first first run lands on the Keyring with its bar")
    }
}

/** A payment that is out, as the page that posted it gives it to its slip. */
private val PAID = PostedPayment("ab".repeat(32), SendRequest("tb1qdestination", 10_000, 8, sendAll = false), 10_000, 1_128, sinceSeconds = 1_792_740_720)

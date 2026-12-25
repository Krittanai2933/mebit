package com.mebit.app

import com.mebit.app.data.ANY_VERSION
import com.mebit.ffi.signer.KeyNetwork
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.fail
import platform.LocalAuthentication.LAErrorAppCancel
import platform.LocalAuthentication.LAErrorAuthenticationFailed
import platform.LocalAuthentication.LAErrorBiometryLockout
import platform.LocalAuthentication.LAErrorBiometryNotAvailable
import platform.LocalAuthentication.LAErrorBiometryNotEnrolled
import platform.LocalAuthentication.LAErrorInvalidContext
import platform.LocalAuthentication.LAErrorNotInteractive
import platform.LocalAuthentication.LAErrorPasscodeNotSet
import platform.LocalAuthentication.LAErrorSystemCancel
import platform.LocalAuthentication.LAErrorUserCancel
import platform.LocalAuthentication.LAErrorUserFallback
import platform.Security.errSecAuthFailed
import platform.Security.errSecDuplicateItem
import platform.Security.errSecInteractionNotAllowed
import platform.Security.errSecItemNotFound
import platform.Security.errSecMissingEntitlement
import platform.Security.errSecNotAvailable
import platform.Security.errSecParam
import platform.Security.errSecSuccess
import platform.Security.errSecUserCanceled

/**
 * The Keychain store's decisions, fed plain statuses, owner-check error codes, account names, slots and creation dates. The test
 * executable cannot reach the Keychain (every call answers errSecMissingEntitlement, measured), so the calls themselves are proven
 * on a simulator instead.
 */
class KeychainMappingTest {
    @Test
    fun anyListedItemIsPresentWhateverTheStatusThePasscodeOrTheLock() {
        listOf(errSecSuccess, errSecItemNotFound, errSecInteractionNotAllowed, errSecNotAvailable, errSecParam).forEach { status ->
            everyPhone { passcodeSet, unlocked ->
                assertEquals("Present", name(probeOutcome(status, listOf("wallet.a"), passcodeSet, unlocked)), "status $status passcode $passcodeSet unlocked $unlocked")
            }
        }
        assertEquals("Present", name(probeOutcome(errSecSuccess, listOf("wallet.a", "wallet.b"), passcodeSet = true, protectedDataAvailable = true)))
    }

    @Test
    fun nothingFoundIsEmptyOnAPhoneWithAPasscode() {
        listOf(errSecItemNotFound, errSecSuccess).forEach { status ->
            listOf(true, false).forEach { unlocked ->
                assertEquals("Empty", name(probeOutcome(status, emptyList(), passcodeSet = true, protectedDataAvailable = unlocked)), "status $status unlocked $unlocked")
            }
        }
    }

    @Test
    fun nothingFoundOnAPhoneWithoutAPasscodeCannotHoldAWallet() {
        listOf(errSecItemNotFound, errSecSuccess).forEach { status ->
            listOf(true, false).forEach { unlocked ->
                assertEquals(
                    "Unavailable(NoScreenLock)",
                    name(probeOutcome(status, emptyList(), passcodeSet = false, protectedDataAvailable = unlocked)),
                    "status $status unlocked $unlocked",
                )
            }
        }
    }

    @Test
    fun aRefusedListOnAnUnlockedPhoneIsAWalletThatNeedsItsOwner() {
        // What an iPhone answered on 2 Nov 2026 for the silent list while its wallet was there and the phone was unlocked.
        listOf(true, false).forEach { passcodeSet ->
            assertEquals("Present", name(probeOutcome(errSecInteractionNotAllowed, emptyList(), passcodeSet, protectedDataAvailable = true)), "passcode $passcodeSet")
        }
    }

    @Test
    fun aRefusedListOnALockedPhoneIsTryLater() {
        listOf(true, false).forEach { passcodeSet ->
            assertEquals(
                "Unavailable(TryLater)",
                name(probeOutcome(errSecInteractionNotAllowed, emptyList(), passcodeSet, protectedDataAvailable = false)),
                "passcode $passcodeSet",
            )
        }
    }

    @Test
    fun anUnavailableKeychainIsTryLater() {
        everyPhone { passcodeSet, unlocked ->
            assertEquals("Unavailable(TryLater)", name(probeOutcome(errSecNotAvailable, emptyList(), passcodeSet, unlocked)), "passcode $passcodeSet unlocked $unlocked")
        }
    }

    @Test
    fun anyOtherProbeStatusIsOther() {
        listOf(errSecMissingEntitlement, errSecParam, errSecAuthFailed).forEach { status ->
            everyPhone { passcodeSet, unlocked ->
                assertEquals("Unavailable(Other)", name(probeOutcome(status, emptyList(), passcodeSet, unlocked)), "status $status passcode $passcodeSet unlocked $unlocked")
            }
        }
    }

    @Test
    fun aSuccessfulReadHandsOverTheBytesAndTheCopyTheyCameFrom() {
        val result = assertIs<ReadResult.Bytes>(readOutcome(errSecSuccess, byteArrayOf(1, 2, 3), LATER_VERSION))
        assertContentEquals(byteArrayOf(1, 2, 3), result.bytes)
        assertEquals(LATER_VERSION, result.version, "the copy the bytes came from")
    }

    @Test
    fun aReadThatFindsNothingIsNotFound() {
        assertEquals("NotFound", name(readOutcome(errSecItemNotFound, null, ANY_VERSION)))
        assertEquals("NotFound", name(readOutcome(errSecSuccess, null, ANY_VERSION)))
    }

    @Test
    fun aCancelledSheetIsCancelled() {
        assertEquals("Cancelled", name(readOutcome(errSecUserCanceled, null, ANY_VERSION)))
    }

    @Test
    fun aFailedOwnerCheckIsDenied() {
        assertEquals("Denied", name(readOutcome(errSecAuthFailed, null, ANY_VERSION)))
    }

    @Test
    fun aReadWhileLockedIsTryLater() {
        assertEquals("Unavailable(TryLater)", name(readOutcome(errSecInteractionNotAllowed, null, ANY_VERSION)))
    }

    @Test
    fun anyOtherReadStatusIsOther() {
        listOf(errSecMissingEntitlement, errSecParam, errSecDuplicateItem).forEach { status ->
            assertEquals("Unavailable(Other)", name(readOutcome(status, null, ANY_VERSION)), "status $status")
        }
    }

    // iPhone 15, iOS 27.0.1, 24 Dec 2026: what a read answers after its owner check for an item saved before the passcode was removed.
    @Test
    fun aReadOfAnItemThatDiedWithThePasscodeIsKeyGone() {
        assertEquals("KeyGone", name(readOutcome(errSecNotAvailable, null, ANY_VERSION)))
        // Beside a copy that opens, that copy is the wallet, and beside an empty slot the place is dead and not free.
        val copy = ReadResult.Bytes(byteArrayOf(1, 2, 3), ANY_VERSION)
        for ((dead, other) in listOf(Slot.A to Slot.B, Slot.B to Slot.A)) {
            assertSame(copy, slotsOutcome(mapOf(dead to ReadResult.KeyGone, other to copy), ::noDateRead), "dead in $dead")
            assertEquals("KeyGone", name(slotsOutcome(mapOf(dead to ReadResult.KeyGone, other to ReadResult.NotFound), ::noDateRead)), "dead in $dead alone")
        }
    }

    @Test
    fun anAccountThatOpensMakesTheStorePresentWhateverIsDeadBesideIt() {
        for (opens in listOf(errSecInteractionNotAllowed, errSecSuccess)) {
            for (beside in listOf(errSecNotAvailable, errSecItemNotFound, errSecParam)) {
                for (statuses in listOf(listOf(opens, beside), listOf(beside, opens), listOf(beside, beside, opens, beside))) {
                    assertEquals("Present", name(namedProbeOutcome(statuses, passcodeSet = true, unlocked = true)), "$statuses")
                }
            }
        }
    }

    @Test
    fun onlyDeadAccountsAreKeyGoneAndNoAccountIsEmpty() {
        val none = List(20) { errSecItemNotFound }
        assertEquals("Empty", name(namedProbeOutcome(none, passcodeSet = true, unlocked = true)))
        for (at in none.indices) {
            assertEquals("KeyGone", name(namedProbeOutcome(none.toMutableList().also { it[at] = errSecNotAvailable }, passcodeSet = true, unlocked = true)), "dead at $at")
        }
    }

    // A real dead item sits beside a slot that answers it is empty. When no account says so, the Keychain itself may be out.
    @Test
    fun aKeychainWhereNoAccountAnswersIsTryLaterAndNeverOffersToErase() {
        for (accounts in 1..20) {
            assertEquals("Unavailable(TryLater)", name(namedProbeOutcome(List(accounts) { errSecNotAvailable }, passcodeSet = true, unlocked = true)), "$accounts accounts")
        }
        assertEquals("Unavailable(TryLater)", name(slotsOutcome(mapOf(Slot.A to ReadResult.KeyGone, Slot.B to ReadResult.KeyGone), ::noDateRead)))
        assertEquals(VaultsProbe.Unavailable(Why.TryLater), vaultsProbeOutcome(listOf(errSecNotAvailable, errSecNotAvailable), passcodeSet = true, unlocked = true))
    }

    @Test
    fun aPhoneThatIsLockedOrHasNoPasscodeProvesNothingAboutItsAccounts() {
        val all = listOf(errSecSuccess, errSecInteractionNotAllowed, errSecNotAvailable, errSecItemNotFound, errSecParam)
        for (a in all) for (b in all) everyPhone { passcodeSet, unlocked ->
            if (passcodeSet && unlocked) return@everyPhone
            assertEquals("Unavailable(TryLater)", name(namedProbeOutcome(listOf(a, b), passcodeSet, unlocked)), "$a $b passcode $passcodeSet unlocked $unlocked")
        }
    }

    @Test
    fun anAccountWithAnUnknownStatusIsNeverCalledDeadOrMissing() {
        for (unknown in listOf(errSecMissingEntitlement, errSecParam, errSecAuthFailed)) {
            for (beside in listOf(errSecNotAvailable, errSecItemNotFound)) {
                assertEquals("Unavailable(TryLater)", name(namedProbeOutcome(listOf(beside, unknown), passcodeSet = true, unlocked = true)), "$unknown beside $beside")
                assertEquals("Unavailable(TryLater)", name(namedProbeOutcome(listOf(unknown, beside), passcodeSet = true, unlocked = true)), "$unknown beside $beside")
            }
        }
    }

    @Test
    fun aSlotWithBytesIsTheWalletWhateverTheOtherSlotAnswers() {
        val copy = ReadResult.Bytes(byteArrayOf(1, 2, 3), ANY_VERSION)
        listOf(ReadResult.NotFound, ReadResult.Cancelled, ReadResult.Denied, ReadResult.Unavailable(Why.TryLater)).forEach { other ->
            assertSame(copy, slotsOutcome(mapOf(Slot.A to copy, Slot.B to other), ::noDateRead), "the copy in A, B answers ${name(other)}")
            assertSame(copy, slotsOutcome(mapOf(Slot.A to other, Slot.B to copy), ::noDateRead), "the copy in B, A answers ${name(other)}")
        }
    }

    @Test
    fun twoCopiesGoToTheNewestAndOnlyTheyReadTheDates() {
        val inA = ReadResult.Bytes(byteArrayOf(1), ANY_VERSION)
        val inB = ReadResult.Bytes(byteArrayOf(2), LATER_VERSION)
        Slot.entries.forEach { newest ->
            var datesRead = 0
            val result = slotsOutcome(mapOf(Slot.A to inA, Slot.B to inB)) {
                datesRead++
                newest
            }
            assertSame(if (newest == Slot.A) inA else inB, result, "newest $newest")
            assertEquals(if (newest == Slot.A) ANY_VERSION else LATER_VERSION, assertIs<ReadResult.Bytes>(result).version, "the version of $newest")
            assertEquals(1, datesRead, "newest $newest")
        }
    }

    @Test
    fun noCopyInEitherSlotIsNotFound() {
        assertEquals("NotFound", name(slotsOutcome(mapOf(Slot.A to ReadResult.NotFound, Slot.B to ReadResult.NotFound), ::noDateRead)))
    }

    @Test
    fun aRefusalIsNeverTakenForAMissingWallet() {
        assertEquals("Cancelled", name(slotsOutcome(mapOf(Slot.A to ReadResult.NotFound, Slot.B to ReadResult.Cancelled), ::noDateRead)))
        assertEquals("Denied", name(slotsOutcome(mapOf(Slot.A to ReadResult.Denied, Slot.B to ReadResult.NotFound), ::noDateRead)))
        assertEquals("Unavailable(Other)", name(slotsOutcome(mapOf(Slot.A to ReadResult.NotFound, Slot.B to ReadResult.Unavailable(Why.Other)), ::noDateRead)))
        // Two refusals: the first slot's answer.
        assertEquals(
            "Unavailable(TryLater)",
            name(slotsOutcome(mapOf(Slot.A to ReadResult.Unavailable(Why.TryLater), Slot.B to ReadResult.Cancelled), ::noDateRead)),
        )
    }

    @Test
    fun theNewestCopyIsTheOneAddedLast() {
        assertEquals(Slot.B, pickNewest(mapOf(Slot.A to 100.0, Slot.B to 100.5)))
        assertEquals(Slot.A, pickNewest(mapOf(Slot.A to 813_000_000.25, Slot.B to 812_999_999.0)))
    }

    @Test
    fun aSingleCopyIsTheNewest() {
        assertEquals(Slot.B, pickNewest(mapOf(Slot.B to 5.0)))
        assertEquals(Slot.A, pickNewest(mapOf(Slot.A to null)))
    }

    @Test
    fun aDateThatCouldNotBeReadLosesToAnyThatCould() {
        assertEquals(Slot.B, pickNewest(mapOf(Slot.A to null, Slot.B to 1.0)))
        // A date before 2001, the reference date, is still a date.
        assertEquals(Slot.A, pickNewest(mapOf(Slot.A to -60.0, Slot.B to null)))
    }

    @Test
    fun aTieGoesToSlotA() {
        assertEquals(Slot.A, pickNewest(mapOf(Slot.A to 42.0, Slot.B to 42.0)))
        assertEquals(Slot.A, pickNewest(mapOf(Slot.A to null, Slot.B to null)))
    }

    @Test
    fun aPassedOwnerCheckGoesOnToTheKeychainRead() {
        assertNull(evaluateOutcome(null))
    }

    @Test
    fun anOwnerCheckCancelledByTheUserTheSystemOrTheAppIsCancelled() {
        listOf(LAErrorUserCancel, LAErrorSystemCancel, LAErrorAppCancel).forEach { code ->
            assertEquals("Cancelled", name(evaluateOutcome(code)), "code $code")
        }
    }

    @Test
    fun anOwnerCheckThatRejectsTheFaceOrCodeIsDenied() {
        assertEquals("Denied", name(evaluateOutcome(LAErrorAuthenticationFailed)))
    }

    @Test
    fun aFaceIdLockoutIsLockedOut() {
        assertEquals("LockedOut", name(evaluateOutcome(LAErrorBiometryLockout)))
    }

    @Test
    fun anOwnerCheckOnAPhoneWithoutAPasscodeIsNoScreenLock() {
        assertEquals("Unavailable(NoScreenLock)", name(evaluateOutcome(LAErrorPasscodeNotSet)))
    }

    @Test
    fun anyOtherOwnerCheckErrorIsOtherAndNeverGoesOnToTheRead() {
        listOf(LAErrorUserFallback, LAErrorBiometryNotAvailable, LAErrorBiometryNotEnrolled, LAErrorInvalidContext, LAErrorNotInteractive, 0L).forEach { code ->
            assertEquals("Unavailable(Other)", name(evaluateOutcome(code)), "code $code")
        }
    }

    @Test
    fun theWalletIsKeptInTheAccountsWalletAAndWalletB() {
        // The stored accounts: renaming one would hide every wallet already saved under it.
        assertEquals(listOf("wallet.a", "wallet.b"), Slot.entries.map { it.account })
    }

    @Test
    fun eachPlaceHasItsOwnAccountsAndPlaceOneKeepsTodays() {
        assertEquals("wallet.a", Place.FIRST.account(Slot.A), "the account the real wallet is already under")
        assertEquals("wallet.b", Place.FIRST.account(Slot.B))
        assertEquals("wallet.2.a", Place.parse(2)!!.account(Slot.A))
        assertEquals("wallet.2.b", Place.parse(2)!!.account(Slot.B))
        assertEquals("wallet.10.b", Place.parse(10)!!.account(Slot.B))
        val every = Place.all.flatMap { p -> Slot.entries.map { p.account(it) } }
        assertEquals(every.size, every.toSet().size, "two places share an account")
    }

    @Test
    fun testnetKeychainNamesAreWhereTheyAlwaysWere() {
        assertEquals("com.mebit.app.wallet", walletService(KeyNetwork.TEST))
        assertEquals("com.mebit.app.vaults", vaultsService(KeyNetwork.TEST))
        assertEquals("wallet-marker", markerName(KeyNetwork.TEST))
        assertEquals("com.mebit.app.pairing", pairingService(KeyNetwork.TEST))
    }

    @Test
    fun mainnetKeychainNamesAreOutsideEveryTestnetOne() {
        assertEquals("com.mebit.app.wallet.main", walletService(KeyNetwork.MAIN))
        assertEquals("com.mebit.app.vaults.main", vaultsService(KeyNetwork.MAIN))
        assertEquals("main/wallet-marker", markerName(KeyNetwork.MAIN))
        assertNotEquals(walletService(KeyNetwork.TEST), walletService(KeyNetwork.MAIN))
        assertNotEquals(vaultsService(KeyNetwork.TEST), vaultsService(KeyNetwork.MAIN))
        assertEquals("com.mebit.app.pairing.main", pairingService(KeyNetwork.MAIN))
        assertNotEquals(pairingService(KeyNetwork.TEST), pairingService(KeyNetwork.MAIN))
    }

    @Test
    fun aCreateOnAnEmptyPlaceLeavesOneCopyInSlotA() {
        val place = FakeSlots()
        assertEquals(errSecSuccess, place.create())
        assertEquals(setOf(Slot.A), place.held, "the copy")
        assertEquals(listOf(Slot.B), place.deleted, "only the second add is undone")
    }

    @Test
    fun aCreateNeverLandsBesideACopyInEitherSlot() {
        // Measured on the iPhone, 10 Nov: only slot B holds a copy, so the second add answers duplicate and the first is undone.
        val onlyInB = FakeSlots(Slot.B)
        assertEquals(errSecDuplicateItem, onlyInB.create())
        assertEquals(setOf(Slot.B), onlyInB.held, "the copy in B must survive and A must be empty")
        assertEquals(listOf(Slot.A), onlyInB.deleted, "only the add this Create made")

        val inA = FakeSlots(Slot.A)
        assertEquals(errSecDuplicateItem, inA.create())
        assertEquals(setOf(Slot.A), inA.held, "the copy in A is never deleted")
        assertTrue(inA.deleted.isEmpty(), "a duplicate on the first add must touch nothing")

        assertEquals("AlreadyExists", name(writeRefusal(onlyInB.create(), WriteMode.Create, passcodeSet = true)))
    }

    @Test
    fun aCreateWhoseAddFailsUndoesWhatItAddedAndSaysWhy() {
        val firstFails = FakeSlots().apply { fail[Slot.A] = errSecInteractionNotAllowed }
        assertEquals(errSecInteractionNotAllowed, firstFails.create())
        assertTrue(firstFails.held.isEmpty() && firstFails.deleted.isEmpty(), "a failed first add must change nothing")

        val secondFails = FakeSlots().apply { fail[Slot.B] = errSecNotAvailable }
        assertEquals(errSecNotAvailable, secondFails.create())
        assertTrue(secondFails.held.isEmpty(), "the first add must be undone, leaving the place empty")
        assertEquals("Unavailable(Other)", name(writeRefusal(errSecNotAvailable, WriteMode.Create, passcodeSet = true)))
    }

    @Test
    fun aReplaceToAnEmptyPlaceGoesToSlotA() {
        assertEquals(Slot.A, slotToAdd(emptySet()))
    }

    @Test
    fun aReplaceGoesToTheFirstSlotWhoseAddWasNotADuplicate() {
        assertEquals(Slot.B, slotToAdd(setOf(Slot.A)))
        assertEquals(Slot.A, slotToAdd(setOf(Slot.B)))
    }

    @Test
    fun aReplaceWithBothSlotsTakenAddsNothing() {
        assertNull(slotToAdd(setOf(Slot.A, Slot.B)))
    }

    @Test
    fun aWriteDeletesTheOtherSlotNeverTheOneItAdded() {
        assertEquals(Slot.B, Slot.A.other)
        assertEquals(Slot.A, Slot.B.other)
    }

    @Test
    fun aReplaceOverDeadCopiesLeavesTheNewCopyAlone() {
        // Dead copies: slot, the slot this run knows as the newest, and where the new copy lands. Both are dead when an earlier delete failed.
        val cases = listOf(
            Triple(setOf(Slot.A), null, Slot.B),
            Triple(setOf(Slot.A), Slot.A, Slot.B),
            Triple(setOf(Slot.B), null, Slot.A),
            Triple(setOf(Slot.B), Slot.B, Slot.A),
            Triple(setOf(Slot.A, Slot.B), Slot.A, Slot.B),
            Triple(setOf(Slot.A, Slot.B), Slot.B, Slot.A),
        )
        for ((dead, newest, lands) in cases) {
            val case = "dead $dead, newest $newest"
            val place = CycledSlots(dead.associateWith { Copy.Dead })
            assertEquals(errSecSuccess, place.replace(newest), case)
            assertEquals(mapOf(lands to Copy.New), place.held, case)
            assertEquals(lands, place.lastAdded, case)
        }
    }

    @Test
    fun aReplaceBesideADeadCopyFreesItAndThenTheOlderOne() {
        // The older copy opens and the other slot is dead, as when the delete of a dead copy failed in this run.
        for (good in Slot.entries) {
            val place = CycledSlots(mapOf(good to Copy.Old, good.other to Copy.Dead))
            assertEquals(errSecSuccess, place.replace(newest = good), "good in $good")
            assertEquals(mapOf(good.other to Copy.New), place.held, "good in $good")
        }
    }

    // The read of the place tells the Replace which copy is the newest. Without that it refuses, whichever copies are dead.
    @Test
    fun aReplaceThatDoesNotKnowTheNewestCopyDeletesNothing() {
        for (start in listOf(mapOf(Slot.A to Copy.Dead, Slot.B to Copy.Old), mapOf(Slot.A to Copy.Old, Slot.B to Copy.Dead), mapOf(Slot.A to Copy.Dead, Slot.B to Copy.Dead))) {
            val place = CycledSlots(start)
            assertEquals(errSecDuplicateItem, place.replace(newest = null), "$start")
            assertEquals(start, place.held, "$start")
        }
    }

    /** Every phone a Replace can meet: each slot empty, dead or good, whatever this run knows, with each add and delete that can fail failing. */
    @Test
    fun noReplaceEverLosesTheOnlyCopyThatOpens() {
        val answers = listOf(null, errSecNotAvailable, errSecInteractionNotAllowed, errSecParam)
        val slots = listOf(null, Copy.Dead, Copy.Old)
        var runs = 0
        for (a in slots) for (b in slots) for (newest in listOf(null, Slot.A, Slot.B)) for (failA in answers) for (failB in answers) for (failDelete in listOf(false, true)) for (failNote in listOf(false, true)) {
            if (a == Copy.Old && b == Copy.Old) continue // which of two good copies is the older is NewestCopyTest's
            val start = listOfNotNull(a?.let { Slot.A to it }, b?.let { Slot.B to it }).toMap()
            if (newest != null && start[newest] != Copy.Old && Copy.Old in start.values) continue // this run never takes a dead copy for the newest while one opens
            val place = CycledSlots(start, listOfNotNull(failA?.let { Slot.A to it }, failB?.let { Slot.B to it }).toMap(), failDelete, failNote)
            val case = "start $start, newest $newest, add A $failA, add B $failB, failDelete $failDelete, failNote $failNote"
            val status = place.replace(newest)
            runs++
            if (status == errSecSuccess) {
                assertTrue(Copy.New in place.held.values, "$case: answered saved and is not there")
                val slot = place.held.entries.first { it.value == Copy.New }.key
                assertTrue(slot.other !in place.held || place.noted == slot, "$case: the older copy is left and nothing says which is newer")
            } else if (Copy.Old in start.values) {
                assertTrue(place.held.values.any { it != Copy.Dead }, "$case: answered $status and no copy opens any more")
            }
        }
        assertTrue(runs > 500, "only $runs phones")
    }

    @Test
    fun aGenericFailureOfBothAddsNeverDeletesTheNewestCopy() {
        // Without a passcode, or while the Keychain is out, every add answers as an add over a dead copy does.
        for (good in Slot.entries) for (newest in listOf(null, good)) {
            val place = CycledSlots(mapOf(good to Copy.Old), Slot.entries.associateWith { errSecNotAvailable })
            assertNotEquals(errSecSuccess, place.replace(newest), "good in $good, newest $newest")
            assertEquals(mapOf(good to Copy.Old), place.held, "good in $good, newest $newest")
            assertNull(place.lastAdded)
        }
    }

    @Test
    fun anAddThatSucceedsIsNotRefusedUnderEitherKind() {
        MODES.forEach { mode -> assertNull(writeRefusal(errSecSuccess, mode, passcodeSet = true), "$mode") }
    }

    @Test
    fun aDuplicateOnCreateIsAlreadyExists() {
        assertEquals("AlreadyExists", name(writeRefusal(errSecDuplicateItem, WriteMode.Create, passcodeSet = true)))
    }

    @Test
    fun aDuplicateOnReplaceIsAFailureNotAnExistingWallet() {
        // A Replace reaches this only when both slots answered duplicate.
        assertEquals("Unavailable(Other)", name(writeRefusal(errSecDuplicateItem, WriteMode.Replace(ANY_VERSION), passcodeSet = true)))
    }

    @Test
    fun aFailedWriteOnAPhoneWithoutAPasscodeIsNoScreenLock() {
        listOf(errSecParam, errSecNotAvailable, errSecInteractionNotAllowed).forEach { status ->
            MODES.forEach { mode ->
                assertEquals("Unavailable(NoScreenLock)", name(writeRefusal(status, mode, passcodeSet = false)), "status $status $mode")
            }
        }
    }

    @Test
    fun anyOtherWriteFailureIsOther() {
        listOf(errSecInteractionNotAllowed, errSecNotAvailable, errSecMissingEntitlement).forEach { status ->
            MODES.forEach { mode ->
                assertEquals("Unavailable(Other)", name(writeRefusal(status, mode, passcodeSet = true)), "status $status $mode")
            }
        }
    }

    @Test
    fun eraseIsDoneWhenItDeletedOrFoundNothing() {
        assertEquals("Erased", name(eraseOutcome(errSecSuccess, ANY_VERSION)))
        assertEquals("Erased", name(eraseOutcome(errSecItemNotFound, ANY_VERSION)))
    }

    @Test
    fun anyOtherEraseStatusFails() {
        assertEquals("Failed(Other)", name(eraseOutcome(errSecInteractionNotAllowed, ANY_VERSION)))
        assertEquals("Failed(Other)", name(eraseOutcome(errSecMissingEntitlement, ANY_VERSION)))
    }

    @Test
    fun theMarkerFileSaysEmptyOrKept() {
        assertEquals(Marker.Empty, markerOf("empty"))
        assertEquals(Marker.Kept, markerOf("kept"))
    }

    @Test
    fun anyOtherMarkerContentIsUnreadableNeverAbsent() {
        listOf(null, "", "Kept", "kept\n", " kept", "absent", "unsupported", "unreadable", "emptykept").forEach { content ->
            assertEquals(Marker.Unreadable, markerOf(content), "content [$content]")
        }
    }

    @Test
    fun onlyEmptyAndKeptCanBeWritten() {
        assertEquals("empty", markerContent(Marker.Empty))
        assertEquals("kept", markerContent(Marker.Kept))
        listOf(Marker.Absent, Marker.Unsupported, Marker.Unreadable).forEach { assertNull(markerContent(it), "$it") }
    }

    @Test
    fun vaultsProbeWithoutPasscodeIsUnavailableNoScreenLock() {
        val cases = listOf(
            listOf(errSecItemNotFound, errSecItemNotFound),
            listOf(errSecSuccess, errSecItemNotFound),
            listOf(errSecInteractionNotAllowed, errSecItemNotFound),
            listOf(errSecNotAvailable, errSecNotAvailable),
        )
        cases.forEach { statuses ->
            listOf(true, false).forEach { unlocked ->
                assertEquals(
                    VaultsProbe.Unavailable(Why.NoScreenLock),
                    vaultsProbeOutcome(statuses, passcodeSet = false, unlocked = unlocked),
                    "statuses $statuses unlocked $unlocked",
                )
            }
        }
    }

    @Test
    fun vaultsProbeWithAnySuccessIsPresent() {
        val cases = listOf(
            listOf(errSecSuccess, errSecItemNotFound),
            listOf(errSecItemNotFound, errSecSuccess),
            listOf(errSecSuccess, errSecSuccess),
            listOf(errSecSuccess, errSecNotAvailable),
        )
        cases.forEach { statuses ->
            listOf(true, false).forEach { unlocked ->
                assertEquals(
                    VaultsProbe.Present,
                    vaultsProbeOutcome(statuses, passcodeSet = true, unlocked = unlocked),
                    "statuses $statuses unlocked $unlocked",
                )
            }
        }
    }

    @Test
    fun vaultsProbeWithInteractionNotAllowedIsPresentWhenUnlockedAndTryLaterWhenLocked() {
        val cases = listOf(
            listOf(errSecInteractionNotAllowed, errSecItemNotFound),
            listOf(errSecItemNotFound, errSecInteractionNotAllowed),
            listOf(errSecInteractionNotAllowed, errSecInteractionNotAllowed),
            listOf(errSecInteractionNotAllowed, errSecNotAvailable),
        )
        cases.forEach { statuses ->
            assertEquals(
                VaultsProbe.Present,
                vaultsProbeOutcome(statuses, passcodeSet = true, unlocked = true),
                "unlocked statuses $statuses",
            )
            assertEquals(
                VaultsProbe.Unavailable(Why.TryLater),
                vaultsProbeOutcome(statuses, passcodeSet = true, unlocked = false),
                "locked statuses $statuses",
            )
        }
    }

    @Test
    fun vaultsProbeWithAllSlotsNotFoundIsEmpty() {
        listOf(true, false).forEach { unlocked ->
            assertEquals(
                VaultsProbe.Empty,
                vaultsProbeOutcome(listOf(errSecItemNotFound, errSecItemNotFound), passcodeSet = true, unlocked = unlocked),
                "unlocked $unlocked",
            )
        }
    }

    @Test
    fun vaultsProbeWithOnlyDeadCopiesIsKeyGoneOnAnUnlockedPhoneAndTryLaterOnALockedOne() {
        listOf(
            listOf(errSecItemNotFound, errSecNotAvailable),
            listOf(errSecNotAvailable, errSecItemNotFound),
        ).forEach { statuses ->
            assertEquals(VaultsProbe.KeyGone, vaultsProbeOutcome(statuses, passcodeSet = true, unlocked = true), "$statuses")
            assertEquals(VaultsProbe.Unavailable(Why.TryLater), vaultsProbeOutcome(statuses, passcodeSet = true, unlocked = false), "locked, $statuses")
        }
    }

    /** The two copies and the account nothing is saved under, on an unlocked phone, on a locked one, and with the passcode off. */
    @Test
    fun theAccountNothingIsSavedUnderTellsDeadCopiesFromAKeychainThatIsOut() {
        val none = errSecItemNotFound
        val good = errSecInteractionNotAllowed
        val dead = errSecNotAvailable
        val tryLater = VaultsProbe.Unavailable(Why.TryLater)
        fun check(name: String, copies: List<List<Int>>, third: Int, unlocked: VaultsProbe, locked: VaultsProbe) = copies.forEach { two ->
            assertEquals(unlocked, vaultsProbeOutcome(two + third, passcodeSet = true, unlocked = true), "$name, $two")
            assertEquals(locked, vaultsProbeOutcome(two + third, passcodeSet = true, unlocked = false), "$name, $two, locked")
            for (open in listOf(true, false)) assertEquals(VaultsProbe.Unavailable(Why.NoScreenLock), vaultsProbeOutcome(two + third, passcodeSet = false, unlocked = open), "$name, $two, no passcode")
        }
        check("healthy", listOf(listOf(good, none), listOf(none, good), listOf(good, good)), none, VaultsProbe.Present, tryLater)
        check("a good copy beside a dead one", listOf(listOf(good, dead), listOf(dead, good)), none, VaultsProbe.Present, tryLater)
        check("nothing saved", listOf(listOf(none, none)), none, VaultsProbe.Empty, VaultsProbe.Empty)
        check("one dead", listOf(listOf(dead, none), listOf(none, dead)), none, VaultsProbe.KeyGone, tryLater)
        check("both dead", listOf(listOf(dead, dead)), none, VaultsProbe.KeyGone, tryLater)
        check("a Keychain that is out", listOf(listOf(dead, dead)), dead, tryLater, tryLater)
        check("an error on the third", listOf(listOf(dead, dead), listOf(dead, none), listOf(none, none)), errSecParam, tryLater, tryLater)
    }

    @Test
    fun vaultsProbeWithTransientErrorsOrEmptyStatusesIsUnavailableTryLater() {
        val cases = listOf(
            listOf(errSecMissingEntitlement, errSecNotAvailable),
            listOf(errSecMissingEntitlement, errSecItemNotFound),
            listOf(errSecParam, errSecItemNotFound),
            listOf(errSecAuthFailed, errSecItemNotFound),
            emptyList(),
        )
        cases.forEach { statuses ->
            listOf(true, false).forEach { unlocked ->
                assertEquals(
                    VaultsProbe.Unavailable(Why.TryLater),
                    vaultsProbeOutcome(statuses, passcodeSet = true, unlocked = unlocked),
                    "statuses $statuses unlocked $unlocked",
                )
            }
        }
    }
}

/** Both write kinds. A Replace names a version, so the sealed WriteMode has no entries list. */
private val MODES = listOf(WriteMode.Create, WriteMode.Replace(ANY_VERSION))

/** One place's two slots for [createInBothSlots]: an add answers duplicate when the slot is held. [fail] scripts an add's status instead. */
private class FakeSlots(vararg start: Slot) {
    val held = start.toMutableSet()
    val deleted = mutableListOf<Slot>()
    val fail = mutableMapOf<Slot, Int>()

    fun create(): Int = createInBothSlots(::add, ::delete)

    private fun add(slot: Slot): Int = fail[slot] ?: if (held.add(slot)) errSecSuccess else errSecDuplicateItem

    private fun delete(slot: Slot) {
        deleted += slot
        held -= slot
    }
}

/** What a slot of [CycledSlots] holds. */
private enum class Copy {
    /** The class key went with the passcode: it never opens again. */
    Dead,

    /** The copy that opens and that a Replace is to follow. */
    Old,
    New,
}

/**
 * One place's two slots for [replaceInFreeSlot] on an iPhone whose passcode was cycled, by what the phone answered on 24 Dec 2026: an add over
 * a dead copy answers errSecNotAvailable, over one that opens errSecDuplicateItem, and a delete works on both. [failAdd] scripts an add's
 * status instead, and with [failDelete] no delete works.
 */
private class CycledSlots(start: Map<Slot, Copy>, private val failAdd: Map<Slot, Int> = emptyMap(), private val failDelete: Boolean = false, private val failNote: Boolean = false) {
    val held = start.toMutableMap()
    var noted: Slot? = null
        private set
    var lastAdded: Slot? = null
        private set

    fun replace(newest: Slot?): Int = replaceInFreeSlot(newest, ::add, ::delete, added = { lastAdded = it }, note = ::note)

    private fun add(slot: Slot): Int = failAdd[slot] ?: when (held[slot]) {
        Copy.Dead -> errSecNotAvailable
        Copy.Old, Copy.New -> errSecDuplicateItem
        null -> errSecSuccess.also { held[slot] = Copy.New }
    }

    private fun delete(slot: Slot): Int = when {
        failDelete -> errSecParam
        held.remove(slot) == null -> errSecItemNotFound
        else -> errSecSuccess
    }

    private fun note(slot: Slot?): Boolean {
        if (failNote) return false
        noted = slot
        return true
    }
}

/** A version after one advance, distinct from [ANY_VERSION]. */
private val LATER_VERSION = CopyCounter().advance()

/** Runs [check] for every phone: with and without a passcode, unlocked and locked. */
private fun everyPhone(check: (passcodeSet: Boolean, unlocked: Boolean) -> Unit) =
    listOf(true, false).forEach { passcodeSet -> listOf(true, false).forEach { unlocked -> check(passcodeSet, unlocked) } }

/** The creation dates are read only when both slots hold a copy, so any other read that asks for them fails. */
private fun noDateRead(): Slot = fail("the dates were read although at most one slot holds a copy")

/** A result's name for an assertion. The plain result classes would otherwise print an object id instead of the reason. */
private fun name(result: Any?): String = when (result) {
    is StoreProbe.Unavailable -> "Unavailable(${result.why})"
    is ReadResult.Unavailable -> "Unavailable(${result.why})"
    is WriteResult.Unavailable -> "Unavailable(${result.why})"
    is EraseResult.Failed -> "Failed(${result.why})"
    is ReadResult.Bytes -> "Bytes"
    else -> result.toString()
}

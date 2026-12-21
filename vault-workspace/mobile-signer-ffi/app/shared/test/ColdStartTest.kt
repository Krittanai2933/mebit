package com.mebit.app.navigation

import com.mebit.app.StoreProbe
import com.mebit.app.Why
import com.mebit.app.data.Cause
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class ColdStartTest {
    @Test
    fun emptyStartsOnboarding() = assertEquals(Boot.Onboarding, coldStart(StoreProbe.Empty))

    @Test
    fun presentStartsLocked() = assertEquals(Boot.Locked, coldStart(StoreProbe.Present))

    @Test
    fun keyGoneStartsBroken() = assertEquals(Cause.KeyGone, assertIs<Boot.Broken>(coldStart(StoreProbe.KeyGone)).cause)

    @Test
    fun noScreenLockAndNotWiredStartOnboarding() {
        for (why in listOf(Why.NoScreenLock, Why.NotWired)) {
            assertEquals(Boot.Onboarding, coldStart(StoreProbe.Unavailable(why)), "$why")
        }
    }

    @Test
    fun unknownErrorAndTryLaterStayLocked() {
        for (why in listOf(Why.TryLater, Why.Other)) {
            assertEquals(Boot.Locked, coldStart(StoreProbe.Unavailable(why)), "$why")
        }
    }

    @Test
    fun aWalletPastAddressTypeWhoseFirstSetupAnsweredAppLockOpensTheWalletList() {
        assertEquals(MovieRoute.VaultList, startRoute(addressTypeConfirmed = true, appLockAnswered = true))
    }

    // A restart while the user was choosing never finalizes the type: the wallet opens on Address Type, whatever App Lock's answer.
    @Test
    fun startRouteSendsAWalletWithAnUnconfirmedAddressTypeBackToAddressType() {
        assertEquals(MovieRoute.AddressType, startRoute(addressTypeConfirmed = false, appLockAnswered = true))
        assertEquals(MovieRoute.AddressType, startRoute(addressTypeConfirmed = false, appLockAnswered = false), "Address Type comes before App Lock")
    }

    // A first setup killed after its key was saved and before App Lock was answered goes back to App Lock, never to an empty Wallet list.
    @Test
    fun aFirstSetupThatNeverAnsweredAppLockOpensAppLock() {
        assertEquals(MovieRoute.AppLock, startRoute(addressTypeConfirmed = true, appLockAnswered = false))
    }
}

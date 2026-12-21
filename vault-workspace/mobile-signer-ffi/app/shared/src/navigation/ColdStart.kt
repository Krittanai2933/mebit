package com.mebit.app.navigation

import com.mebit.app.Place
import com.mebit.app.StoreProbe
import com.mebit.app.Why
import com.mebit.app.data.Cause

/** Where the app starts, decided before the first frame and before the nav host exists. */
sealed interface Boot {
    /** Welcome: nothing saved, or this phone cannot hold a wallet. */
    data object Onboarding : Boot

    /** A wallet is saved: the owner check comes first. */
    data object Locked : Boot

    /** A record is saved, none can ever open, and no book is saved beside it: recovery only. A saved book opens the app instead. */
    class Broken(val cause: Cause) : Boot

    /** Every wallet installed: show the nav host at this route, for the wallet at [place]. */
    class Open(val route: MovieRoute, val place: Place) : Boot
}

/** Pure. Never offers Welcome on a guess: an unknown error may be hiding a saved wallet, so it stays Locked. */
fun coldStart(probe: StoreProbe): Boot = when (probe) {
    StoreProbe.Empty -> Boot.Onboarding
    StoreProbe.Present -> Boot.Locked
    StoreProbe.KeyGone -> Boot.Broken(Cause.KeyGone)
    is StoreProbe.Unavailable -> when (probe.why) {
        Why.NoScreenLock, Why.NotWired -> Boot.Onboarding // this phone cannot hold a wallet, so none can be hiding
        Why.TryLater, Why.Other -> Boot.Locked
    }
}

/**
 * Pure. A wallet whose address type the user has not confirmed opens at Address Type, before App Lock or any address. A first setup that
 * never answered App Lock ([com.mebit.app.data.Wallets.appLockAnswered]) opens there. Any other opens the Wallet list, backed up or not,
 * because each card says which wallet is not backed up. The Back stack holds only this route.
 */
fun startRoute(addressTypeConfirmed: Boolean, appLockAnswered: Boolean): MovieRoute = when {
    !addressTypeConfirmed -> MovieRoute.AddressType
    !appLockAnswered -> MovieRoute.AppLock
    else -> MovieRoute.VaultList
}

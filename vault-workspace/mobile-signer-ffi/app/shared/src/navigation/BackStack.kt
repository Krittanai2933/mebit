package com.mebit.app.navigation

import com.mebit.app.Place
import com.mebit.app.data.OnboardingSession
import com.mebit.app.data.PostedPayment

/**
 * Pure. The Back stack after [stop] opens. A bar tab ([MovieRoute.tab], the Wallet list and the Keyring) becomes the only entry however it
 * was opened, so it never shows a back chip and nothing of a finished flow stays under it. The รับ / ส่ง switch's other side takes the
 * place of the screen it switches from ([SwitchSides]), so Back leaves the pair, however often it switched, instead of replaying each
 * switch. Any other screen goes on top, once. Returns [stack] itself when nothing changes, else a new list. [stack] is never empty.
 */
internal fun stackAfterOpen(stack: List<Stop>, stop: Stop): List<Stop> = when {
    stop.route.tab -> listOf(stop)
    stack.last() == stop -> stack
    switches(stack.last(), stop) -> stack.dropLast(1) + stop
    else -> stack + stop
}

/** Pure. No tab bar on the screens above Welcome, so Settings opened from Welcome (Penpot 7.1.3) has none. A tab is always the stack's only entry. */
internal fun barShown(bottom: MovieRoute): Boolean = bottom != MovieRoute.Welcome

/** The two sides of each รับ / ส่ง switch: a phone, hardware or several-key wallet's Receive (or its backup gate) and Send. */
private val SwitchSides = listOf(
    setOf(MovieRoute.S2ReceiveBackupGate, MovieRoute.S3Receive, MovieRoute.S4Send),
    setOf(MovieRoute.HardwareReceive, MovieRoute.HardwareSend),
    setOf(MovieRoute.VaultReceive, MovieRoute.M1SendVault),
)

/** Whether [to] is the other side of [from]'s switch, of the same wallet. Opening another wallet's Receive or Send stays a push. */
private fun switches(from: Stop, to: Stop): Boolean =
    from.place == to.place && from.hardware == to.hardware && from.singleSig == to.singleSig && SwitchSides.any { from.route in it && to.route in it }

/**
 * Pure. The Stop a plain open of [route] from [top] makes: a hardware wallet's screen ([MovieRoute.hardware]) stays on the wallet [top]
 * names, a phone single-sig wallet's screen ([MovieRoute.singleSig]) stays on the wallet [top] names, and any other screen names none.
 */
internal fun stopFor(top: Stop, route: MovieRoute, place: Place = top.place): Stop =
    Stop(route, place, top.hardware.takeIf { route.hardware }, top.singleSig.takeIf { route.singleSig })

/**
 * Pure. Wallet Created 3.5.2 alone, for the hardware wallet [id] just saved. The wizard leaves the stack, as [stackAfterCreate] has it for
 * a several-key wallet, so nothing can reach Confirm Key and save the device's key again.
 */
internal fun stackAfterHardwareCreate(stack: List<Stop>, id: String): List<Stop> = listOf(Stop(MovieRoute.HardwareCreated, stack.last().place, hardware = id))

/** Pure. Wallet Created alone, for the phone single-sig wallet [id] just saved. */
internal fun stackAfterSingleSigCreate(stack: List<Stop>, id: String): List<Stop> = listOf(Stop(MovieRoute.SingleSigCreated, stack.last().place, singleSig = id))

/** The screens of one payment, from the form to the signature, by the slip that takes their place once the payment is out. */
private val PaymentScreens = mapOf(
    MovieRoute.S6SentSlip to setOf(MovieRoute.S4Send, MovieRoute.S5ReviewSign),
    MovieRoute.HardwareSent to setOf(MovieRoute.HardwareSend, MovieRoute.HardwareReview, MovieRoute.HardwareSign),
)

/**
 * Pure. The [slip] 4.6 of the phone or hardware wallet on top of [stack], once its payment [sent] is out. The payment's screens leave, so under
 * the slip is where the payment began, Home or a chooser, and never a screen that could sign the same payment again. The slip itself leads to
 * the wallet's Home ([stackAfterSlipHome]). It keeps [sent] with its place on the stack, so nothing that happens later can change what it
 * shows, and one already open is not opened again.
 */
internal fun stackAfterSent(stack: List<Stop>, slip: MovieRoute, sent: PostedPayment): List<Stop> =
    stackAfterOpen(stackBeforePayment(stack, slip), stopFor(stack.last(), slip).copy(sent = sent))

/** Pure. [stack] without the screens of the payment whose slip is [slip], so where that payment began. */
internal fun stackBeforePayment(stack: List<Stop>, slip: MovieRoute): List<Stop> =
    stack.dropLastWhile { it.route in PaymentScreens.getValue(slip) }.ifEmpty { listOf(Stop(MovieRoute.VaultList, stack.last().place)) }

/**
 * Pure. Back from hardware Sign on top of [stack], by the user or by Sign itself once a clear left it nothing to send. A repost there that is
 * out empties the draft, so a Review with nothing [drafted] is skipped for where the payment began. The debug catalog can open Sign over
 * another screen, and Back returns to that one. Once Sign left, a second Back of it changes nothing, so the two together never skip Review.
 */
internal fun stackBehindSign(stack: List<Stop>, drafted: Boolean): List<Stop> = when {
    stack.size == 1 || stack.last().route != MovieRoute.HardwareSign -> stack
    !drafted && stack[stack.lastIndex - 1].route == MovieRoute.HardwareReview -> stackBeforePayment(stack, MovieRoute.HardwareSent)
    else -> stack.dropLast(1)
}

/** Pure. Where กลับหน้าหลัก and the system Back lead from the slip of a one-key wallet: down to that wallet's [home] when it is right under it, else that Home on top. */
internal fun stackAfterSlipHome(stack: List<Stop>, home: MovieRoute): List<Stop> {
    val stop = stopFor(stack.last(), home)
    return if (stack.getOrNull(stack.lastIndex - 1) == stop) stack.dropLast(1) else stackAfterOpen(stack, stop)
}

/**
 * The phone key leaves first setup here. Adding a key never auto-creates a wallet, so this lands on the Keyring unless the add began on
 * Choose Key or Choose Keys ([stackAfterAdd]).
 */
internal fun endSetup(session: OnboardingSession): MovieRoute {
    session.endFirstSetup()
    return MovieRoute.Keyring
}

/**
 * Pure. Whether the create-wallet wizard is open, which is while its first screen, Policy, is on [stack]. NavGraph keeps one
 * CreateWalletDraft exactly while this holds: the + starts a fresh one, the Add Key detour from Choose Key / Choose Keys keeps it, and Back,
 * a tab and [stackAfterCreate] drop Policy and so the draft.
 */
internal fun inCreateFlow(stack: List<Stop>): Boolean = stack.any { it.route == MovieRoute.Policy }

/**
 * Pure. The Back stack once an add ends, by Confirm Key's match or by the end of a phone key's setup ([otherwise] is the Keyring).
 * An add opened from Choose Key or Choose Keys, the Stop right under the last Add Key, returns there with every Stop above it gone and
 * each kept Stop on its own place, so the wizard is on screen again with its picks. Any other add opens [otherwise], a tab. [stack] is never empty.
 */
internal fun stackAfterAdd(stack: List<Stop>, otherwise: MovieRoute): List<Stop> {
    require(otherwise.tab) { "${otherwise.name} is not a tab" }
    val add = stack.indexOfLast { it.route == MovieRoute.AddKey }
    val opener = stack.getOrNull(add - 1)?.route
    return if (add > 0 && (opener == MovieRoute.ChooseKeys || opener == MovieRoute.ChooseKey)) stack.take(add)
    else stackAfterOpen(stack, Stop(otherwise, stack.last().place))
}

/**
 * Pure. The Back stack once a several-key wallet's payment is out: every send screen, the review included, gone, and the slip (Penpot 5.9)
 * on the wallet's detail, so กลับหน้าหลัก and the system Back, which both go Back from the slip, land on the detail. A detail under the
 * send stays and the stack is cut back to it, else the detail goes on top of what opened the send, so nothing returns to a payment that
 * went. [stack] is never empty.
 */
internal fun stackAfterVaultSend(stack: List<Stop>): List<Stop> {
    val place = stack.last().place
    val below = stack.dropLastWhile { it.route == MovieRoute.M1SendVault || it.route == MovieRoute.M2CollectSignatures || it.route == MovieRoute.M3SignOnDevice || it.route == MovieRoute.M3SignOnPhone || it.route == MovieRoute.M8ReviewVault }
    val detail = below.indexOfLast { it.route == MovieRoute.VaultDetail }
    val home = if (detail >= 0) below.take(detail + 1) else stackAfterOpen(below.ifEmpty { listOf(Stop(MovieRoute.VaultList, place)) }, Stop(MovieRoute.VaultDetail, place))
    return home + Stop(MovieRoute.M9SentVault, place)
}

/**
 * Pure. 5.8.1's ปรับค่าธรรมเนียม: back to the form 5.1 under the refused payment, else 5.1 in place of the send screens on top, as when
 * the catalog opened 5.2. Back from 5.1 never returns to a payment that can no longer go out. [stack] is never empty.
 */
internal fun stackAfterAdjustFee(stack: List<Stop>): List<Stop> {
    val form = stack.indexOfLast { it.route == MovieRoute.M1SendVault }
    if (form >= 0) return stack.take(form + 1)
    val place = stack.last().place
    val below = stack.dropLastWhile { it.route == MovieRoute.M2CollectSignatures || it.route == MovieRoute.M3SignOnDevice || it.route == MovieRoute.M3SignOnPhone || it.route == MovieRoute.M8ReviewVault }
    return stackAfterOpen(below.ifEmpty { listOf(Stop(MovieRoute.VaultList, place)) }, Stop(MovieRoute.M1SendVault, place))
}

/**
 * Pure. Wallet Created alone, at the place the wizard ended on. The wizard leaves the stack, so Wallet Created has no back chip (Penpot 3.5
 * draws none) and nothing on the stack can reach Review and run "สร้าง Wallet" again.
 */
internal fun stackAfterCreate(stack: List<Stop>): List<Stop> = listOf(Stop(MovieRoute.VaultCreated, stack.last().place))

/**
 * Pure. The Back stack once Backup Words or Verify Words ends, by a verify or a skip. In first setup from Welcome the flow goes on to
 * App Lock; from Add Key it completes the key add via [stackAfterAdd]. A later backup returns to the screen that opened it, every Stop
 * above it gone. With none under the backup screens it ends on the Keyring.
 */
internal fun stackAfterBackup(stack: List<Stop>, inFirstSetup: Boolean): List<Stop> {
    val top = stack.last()
    if (inFirstSetup) {
        return if (stack.first().route == MovieRoute.Welcome) stackAfterOpen(stack, Stop(MovieRoute.AppLock, top.place))
        else stackAfterAdd(stack, MovieRoute.Keyring)
    }
    val opener = stack.indexOfLast { it.route != MovieRoute.BackupWords && it.route != MovieRoute.VerifyWords }
    return if (opener >= 0) stack.take(opener + 1) else stackAfterOpen(stack, Stop(MovieRoute.Keyring, top.place))
}

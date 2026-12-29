package com.mebit.app.data

import com.mebit.app.Pairings
import com.mebit.ffi.signer.FoundWallet
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.WalletKind
import com.mebit.ffi.signer.WalletShape
import com.mebit.ffi.signer.scanWallets
import com.mebit.ffi.signer.walletDescribe

/**
 * The device wallets of a phone that holds no key, so the only guards are their own. Named as the class, whose constructor asks for the
 * phone keys' guards: a test that has [Wallets] calls that one and gives it [Wallets.keyGuards].
 */
internal fun HardwareWallets(
    book: SavedVaults,
    pairings: Pairings? = null,
    openLink: (FoundWallet) -> DeviceLink = ::bleLink,
    describe: (String, KeyNetwork) -> WalletShape = { d, n -> walletDescribe(d, n) },
    core: DescribedCore = DescribedCore(findTx = ASKS_NO_NODE),
    scan: suspend (WalletKind) -> List<FoundWallet> = { scanWallets(it) },
): HardwareWallets = PendingPayments(null).let { HardwareWallets(book, pairings, it, openLink, describe, core, scan = scan, keyGuards = it) }

/** One device wallet of a phone that holds no key, as [HardwareWallets] above. */
internal fun DescribedWallet(wallet: HardwareWallet, payments: PendingPayments, link: HardwareLink, core: DescribedCore, nowSeconds: () -> Long): DescribedWallet =
    DescribedWallet(wallet, payments, link, core, nowSeconds, keyGuards = payments)

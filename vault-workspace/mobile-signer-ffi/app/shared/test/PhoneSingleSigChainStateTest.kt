package com.mebit.app.data

import com.mebit.ffi.signer.HotTx
import com.mebit.ffi.signer.HotScan
import com.mebit.ffi.signer.HotWalletSnapshot
import com.mebit.ffi.signer.KeyNetwork
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.fail

private val KEY_WORDS = List(11) { "abandon" } + "about"
private const val KEY_PASSPHRASE = "mebit-test"
private const val CHAIN_ADDRESS = "tb1qaddressthesnapshotreported"
private const val OFFLINE_ADDRESS = "tb1qaddressderivedfromthekeyalone"
private val HISTORY = listOf(HotTx("txid-0", 1_000_000L, 3u, 1_760_000_000uL))

// What Home would print raw for a snapshot that failed, so it is the Thai line for the Rust "esplora get" prefix, never the English text.
private const val UNREACHABLE_SHOWN = "ติดต่อ explorer ไม่ได้ ลองใหม่ภายหลัง"

// The Rust text of a load that lost the same request three times, as the bindings hand it over.
private const val RUST_FAILURE = "invalid PSBT json: esplora get: http://node.internal:8889/api/address/tb1qexample: Network Error: connection reset by peer, gave up after 3 attempts"

/** Everything the screens read from a wallet once it was read. */
private data class Shown(
    val mode: WalletMode,
    val balanceSats: Long,
    val receiveAddress: String,
    val history: List<HotTx>,
    val lastError: String?,
    val balanceKnown: Boolean,
    val addressIsReal: Boolean,
)

private fun PhoneSingleSigChain.shown() = Shown(mode, balanceSats, receiveAddress, history, lastError, balanceKnown, addressIsReal)

private data class Derivation(val descriptor: String, val network: KeyNetwork)

/** Fakes for the calls a read makes. A test swaps a result to change what the next read gets. Nothing here may send. */
private class FakeChain {
    var snapshotResult: () -> HotWalletSnapshot = { HotWalletSnapshot(CHAIN_ADDRESS, 1_000_000uL, 1_000_000uL, KeyNetwork.TEST, HotScan.COMPLETE) }
    var historyResult: () -> List<HotTx> = { HISTORY }
    var offlineResult: () -> String = { OFFLINE_ADDRESS }
    val derivations = mutableListOf<Derivation>()
    val wallet = PhoneSingleSigChain(
        phoneWallet(),
        keyLink = sessionWithWords(KEY_WORDS, KEY_PASSPHRASE).let { linkTo { it } },
        payments = PendingPayments(FakePlainFile()),
        core = DescribedCore(
            snapshot = { _, _ -> snapshotResult() },
            history = { _, _ -> historyResult() },
            postHex = { _, _, _ -> fail("post ran") },
            lastReceive = { descriptor, network ->
                derivations += Derivation(descriptor, network)
                offlineResult()
            },
            findTx = ASKS_NO_NODE,
        ),
        prepareAtRate = { _, _, _, _, _, _, _ -> fail("prepare ran") },
    )

    fun read() = wallet.refreshNow()
}

class PhoneSingleSigChainStateTest {
    @Test
    fun aLoadedSnapshotIsLiveWithItsBalanceAddressAndHistory() {
        val chain = FakeChain()
        chain.read()
        assertEquals(
            Shown(WalletMode.Live, 1_000_000L, CHAIN_ADDRESS, HISTORY, null, balanceKnown = true, addressIsReal = true),
            chain.wallet.shown(),
        )
    }

    // The core answers a scan that stopped short, and refuses the history then, as it does for a payment.
    @Test
    fun aSnapshotWhoseScanGoesOnIsLiveWithItsAddressAndADashAndAPaymentStopsBeforeTheCore() {
        val chain = FakeChain()
        chain.snapshotResult = { HotWalletSnapshot(CHAIN_ADDRESS, 400_000uL, 0uL, KeyNetwork.TEST, HotScan.CONTINUING) }
        chain.historyResult = { throw IllegalStateException("esplora get: receive index 190 could not be asked: esplora get: HTTP status 429, gave up after 3 attempts") }
        chain.read()
        assertEquals(
            Shown(WalletMode.Live, 400_000L, CHAIN_ADDRESS, emptyList(), null, balanceKnown = false, addressIsReal = true),
            chain.wallet.shown(),
        )
        assertFalse(chain.wallet.prepareNow(10_000L, 8L, CHAIN_ADDRESS))
        assertEquals("ยังดึงยอดคงเหลือไม่ได้ จึงยังส่งไม่ได้", chain.wallet.lastError)
    }

    @Test
    fun aSnapshotWhoseScanAHostLiedInShowsTheRedLineAndADash() {
        val chain = FakeChain()
        chain.snapshotResult = { HotWalletSnapshot(CHAIN_ADDRESS, 400_000uL, 0uL, KeyNetwork.TEST, HotScan.UNVERIFIED) }
        chain.historyResult = { throw IllegalStateException("esplora scan: receive index 19: tb1qexample: the raw answer is not a transaction") }
        chain.read()
        assertEquals(
            Shown(WalletMode.Live, 400_000L, CHAIN_ADDRESS, emptyList(), "ประวัติของกระเป๋านี้ผิดปกติ ตรวจกับ explorer ก่อนส่ง", balanceKnown = false, addressIsReal = true),
            chain.wallet.shown(),
        )
    }

    @Test
    fun aCompleteSnapshotAfterOneThatWentOnShowsTheWholeBalance() {
        val chain = FakeChain()
        chain.snapshotResult = { HotWalletSnapshot(CHAIN_ADDRESS, 400_000uL, 0uL, KeyNetwork.TEST, HotScan.CONTINUING) }
        chain.read()
        chain.snapshotResult = { HotWalletSnapshot(CHAIN_ADDRESS, 1_000_000uL, 1_000_000uL, KeyNetwork.TEST, HotScan.COMPLETE) }
        chain.read()
        assertEquals(
            Shown(WalletMode.Live, 1_000_000L, CHAIN_ADDRESS, HISTORY, null, balanceKnown = true, addressIsReal = true),
            chain.wallet.shown(),
        )
    }

    @Test
    fun aFailedSnapshotIsUnavailableWithTheWalletsOwnAddressAndNoBalance() {
        val chain = FakeChain()
        chain.snapshotResult = { throw IllegalStateException("esplora get: connection refused") }
        chain.read()
        assertEquals(
            Shown(WalletMode.Unavailable, 0L, OFFLINE_ADDRESS, emptyList(), UNREACHABLE_SHOWN, balanceKnown = false, addressIsReal = true),
            chain.wallet.shown(),
        )
        val asked = Derivation(phoneWallet().descriptor, KeyNetwork.TEST)
        assertEquals(listOf(asked, asked), chain.derivations, "the offline address of this wallet, from the scan the phone keeps, before the read and again after it failed")
    }

    // The wallet's first address comes from its own descriptor and was saved with it, so it is this wallet's even when nothing can be read.
    @Test
    fun aFailedSnapshotAndAFailedDerivationShowTheAddressTheWalletWasSavedWith() {
        val chain = FakeChain()
        chain.snapshotResult = { throw IllegalStateException("esplora get: connection refused") }
        chain.offlineResult = { throw IllegalStateException("derivation failed") }
        chain.read()
        assertEquals(
            Shown(WalletMode.Unavailable, 0L, phoneWallet().address, emptyList(), UNREACHABLE_SHOWN, balanceKnown = false, addressIsReal = true),
            chain.wallet.shown(),
        )
    }

    @Test
    fun aLiveWalletWhoseNextReadFailsIsUnavailableAndKeepsNoStaleBalance() {
        val chain = FakeChain()
        chain.read()
        chain.snapshotResult = { throw IllegalStateException("esplora get: connection refused") }
        chain.read()
        assertEquals(
            Shown(WalletMode.Unavailable, 0L, OFFLINE_ADDRESS, emptyList(), UNREACHABLE_SHOWN, balanceKnown = false, addressIsReal = true),
            chain.wallet.shown(),
        )
        assertFalse(chain.wallet.payNow(100_000, 8, "tb1qdestinationthatneverleaves"), "the old balance pays for no mock payment")
        assertEquals("", chain.wallet.lastTxid, "no mock txid")
    }

    @Test
    fun anUnavailableWalletWhoseNextReadLoadsIsLive() {
        val chain = FakeChain()
        chain.snapshotResult = { throw IllegalStateException("esplora get: connection refused") }
        chain.read()
        chain.snapshotResult = { HotWalletSnapshot(CHAIN_ADDRESS, 1_000_000uL, 1_000_000uL, KeyNetwork.TEST, HotScan.COMPLETE) }
        chain.read()
        assertEquals(
            Shown(WalletMode.Live, 1_000_000L, CHAIN_ADDRESS, HISTORY, null, balanceKnown = true, addressIsReal = true),
            chain.wallet.shown(),
        )
    }

    @Test
    fun aFailedSnapshotKeepsItsRustTextForTheDebugLineAndTheNextLoadClearsIt() {
        val chain = FakeChain()
        chain.snapshotResult = { throw IllegalStateException(RUST_FAILURE) }
        chain.read()
        assertEquals("snapshot: $RUST_FAILURE", chain.wallet.lastFailure)
        assertEquals(UNREACHABLE_SHOWN, chain.wallet.lastError, "the Thai line is unchanged")
        chain.snapshotResult = { HotWalletSnapshot(CHAIN_ADDRESS, 1_000_000uL, 1_000_000uL, KeyNetwork.TEST, HotScan.COMPLETE) }
        chain.read()
        assertNull(chain.wallet.lastFailure)
    }

    @Test
    fun aFailedHistoryKeepsItsRustTextWhileTheWalletStaysLive() {
        val chain = FakeChain()
        chain.historyResult = { throw IllegalStateException(RUST_FAILURE) }
        chain.read()
        assertEquals("history: $RUST_FAILURE", chain.wallet.lastFailure)
        assertEquals(WalletMode.Live, chain.wallet.mode)
        assertNull(chain.wallet.lastError)
    }

    @Test
    fun aFailedHistoryLeavesTheWalletLiveWithItsBalance() {
        val chain = FakeChain()
        chain.historyResult = { throw IllegalStateException("history page unreadable") }
        chain.read()
        assertEquals(
            Shown(WalletMode.Live, 1_000_000L, CHAIN_ADDRESS, emptyList(), null, balanceKnown = true, addressIsReal = true),
            chain.wallet.shown(),
        )
    }

    @Test
    fun anUnknownBalanceKeepsEveryPaymentFromReview() {
        assertEquals(SendIssue.BalanceUnavailable, sendIssue(null, 0, 1_128, 0, balanceKnown = false), "before anything is typed")
        assertEquals(SendIssue.BalanceUnavailable, sendIssue(true, 100_000, 1_128, 0, balanceKnown = false), "not a shortfall against a balance nobody knows")
        assertEquals(SendIssue.BalanceUnavailable, sendIssue(true, 1_000, 1_128, 1_000_000, balanceKnown = false), "a balance number that is not known pays for nothing")
        assertEquals(SendIssue.Insufficient(1_128), sendIssue(true, 100_000, 1_128, 100_000), "a known balance still names the shortfall")
    }

    @Test
    fun anInvalidAddressIsNamedBeforeAnUnknownBalance() {
        assertEquals(SendIssue.InvalidAddress, sendIssue(false, 100_000, 1_128, 0, balanceKnown = false))
    }

    @Test
    fun anUnsettledPaymentKeepsEveryNewOneFromReviewAfterTheAddressAndBalanceChecks() {
        assertEquals(SendIssue.PaymentUnconfirmed, sendIssue(null, 0, 1_128, 1_000_000, unconfirmedSend = true), "before anything is typed")
        assertEquals(SendIssue.PaymentUnconfirmed, sendIssue(true, 100_000, 1_128, 1_000_000, unconfirmedSend = true), "a payment the balance covers")
        assertEquals(SendIssue.PaymentUnconfirmed, sendIssue(true, 2_000_000, 1_128, 1_000_000, unconfirmedSend = true), "named before a shortfall")
        assertEquals(SendIssue.BalanceUnavailable, sendIssue(true, 100_000, 1_128, 0, balanceKnown = false, unconfirmedSend = true))
        assertEquals(SendIssue.InvalidAddress, sendIssue(false, 100_000, 1_128, 1_000_000, unconfirmedSend = true))
    }
}

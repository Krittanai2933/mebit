package com.mebit.app.data

import com.mebit.app.Place
import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.FeeTiers
import com.mebit.ffi.signer.HotScan
import com.mebit.ffi.signer.HotSendResult
import com.mebit.ffi.signer.HotWalletSnapshot
import com.mebit.ffi.signer.HwAccountKey
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.PreparedSend
import com.mebit.ffi.signer.QuotedSend
import com.mebit.ffi.signer.SpendOutput
import com.mebit.ffi.signer.SpendReview
import com.mebit.ffi.signer.hotAccountXpub
import com.mebit.ffi.signer.hotReceiveAddress
import com.mebit.ffi.signer.restoreSoftwareMultisigKey
import com.mebit.ffi.signer.walletDescribe
import com.mebit.ffi.signer.walletOwnsAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Of these wallets' key, so no wallet here is one that another test reads: the core holds one lock a wallet for as long as a read of it takes. */
private const val PASSPHRASE = "self payment"

private fun accountOf(type: AddressType): HwAccountKey = hotAccountXpub(PUBLIC_WORDS_12, PASSPHRASE, KeyNetwork.TEST, type)

private fun receive0Of(type: AddressType): String = hotReceiveAddress(PUBLIC_WORDS_12, PASSPHRASE, KeyNetwork.TEST, type, 0u)

/**
 * One wallet of each kind over the real core's answer to whose address a destination is ([owns] replaces it), with the chain, the signing
 * and the post faked: every wallet holds [balanceSats] and every payment costs [FEE]. [calls] lists what reached the core, the keys and
 * the node, in order.
 */
internal class SelfPaymentRig(
    private val balanceSats: Long = 20_000,
    owns: (String, KeyNetwork, String) -> Boolean = { d, n, address -> walletOwnsAddress(d, n, address) },
) {
    val calls = mutableListOf<String>()

    private val passphrases = listOf(PASSPHRASE, "a", "b")
    private val keys = passphrases.map { restoreSoftwareMultisigKey(PUBLIC_WORDS_12, it, KeyNetwork.TEST, 0u) }
    private val multisig = "wsh(sortedmulti(2," + keys.joinToString(",") { "[${it.masterFingerprint}/48'/1'/0'/2']${it.xpub}" } + "))"
    private val drafts = mutableMapOf<String, SpendReview>()

    private fun answer(review: SpendReview) = review.also { drafts[it.psbt] = it }

    private val core = DescribedCore(
        lastReceive = { _, _ -> "tb1qnextunused" },
        snapshot = { _, n -> HotWalletSnapshot("tb1qnextunused", balanceSats.toULong(), balanceSats.toULong(), n, HotScan.COMPLETE) },
        history = { _, _ -> emptyList() },
        feeTiers = { FeeTiers(1uL, 1uL, 1uL, true) },
        draft = { d, _, to, amount, rate ->
            calls += "draft $to $amount $rate"
            val sats = amount ?: (balanceSats.toULong() - FEE.toULong())
            answer(SpendReview("unsigned", SIGNED_TXID, listOf(SpendOutput(to.lowercase(), sats)), balanceSats.toULong() - sats - FEE.toULong(), FEE.toULong(), emptyList(), if (d == multisig) 2u else 1u))
        },
        signWithWords = { _, _, psbt, txid, _, passphrase ->
            calls += "sign $psbt $txid"
            val held = drafts.getValue(psbt)
            val signer = keys[passphrases.indexOf(passphrase)]
            answer(held.copy(psbt = "$psbt+$passphrase", signed_ = held.signed_ + signer.masterFingerprint))
        },
        finish = { _, _, psbt, txid ->
            calls += "finish $psbt $txid"
            PreparedSend(txid, SIGNED_HEX, FEE.toULong(), drafts.getValue(psbt.removeSuffix("+signed")).payments.single().sats)
        },
        postHex = { _, hex, txid ->
            calls += "post $hex $txid"
            HotSendResult(txid)
        },
        ownsAddress = owns,
        findTx = ASKS_NO_NODE,
    )

    private val account = accountOf(AddressType.NATIVE_SEGWIT)

    /** Receive address 0 of the one-key wallets, which hold one key and so one set of addresses. */
    val ownOneKey: String = receive0Of(AddressType.NATIVE_SEGWIT)

    val phone: PhoneSingleSigChain = run {
        val key = Wallets(FakeShelf(), forgetScans = {}).at(Place.FIRST).apply { session.restoreFromWords(PUBLIC_WORDS_12) } // the words alone, because the quote and the signing are faked
        PhoneSingleSigChain(
            SingleSigRecord("sig_1", "กระเป๋าใช้จ่าย", AddressType.NATIVE_SEGWIT, account.masterFingerprint, account.xpub, ownOneKey, network = KeyNetwork.TEST),
            keyLink = { PhoneKeyLink.Present(key) }, PendingPayments(FakePlainFile()), core, { 1_000L }, Dispatchers.Default,
            quoteSend = { _, _, _, _, to, amount, rate ->
                calls += "quote $to $amount $rate"
                QuotedSend(FEE.toULong(), amount ?: (balanceSats.toULong() - FEE.toULong()), 0uL, 141uL)
            },
            prepareAtRate = { _, _, _, _, to, amount, rate ->
                calls += "sign $to $amount $rate"
                PreparedSend(SIGNED_TXID, SIGNED_HEX, FEE.toULong(), amount)
            },
        )
    }

    private val device = FakeDeviceLink(account.masterFingerprint) { _, psbt, txid ->
        calls += "device $psbt $txid"
        drafts.getValue(psbt).copy(psbt = "$psbt+signed", signed_ = listOf(account.masterFingerprint))
    }
    private val jadeWallet = PUBLIC_JADE_WALLET.copy(fingerprint = account.masterFingerprint, xpub = account.xpub, address = ownOneKey)
    val jade = DescribedWallet(jadeWallet, PendingPayments(FakePlainFile()), HardwareLink(null, KeyNetwork.TEST) { device }, core, { 1_000L })

    private val vault = walletDescribe(multisig, KeyNetwork.TEST).firstAddress.let {
        CreatedVault("vault_1", "Wallet 1", 2, 3, CustodyPolicy.PersonalCustody, it, "BSMS 1.0\n$multisig\n/0/*,/1/*\n$it", keys.map { key -> key.masterFingerprint.uppercase() })
    }
    val several = VaultSend(vault, PendingPayments(FakePlainFile()), KeyNetwork.TEST, { 1_000L }, EmptyCoroutineContext, core)

    /** The several-key wallet's row [index], signed by this phone. */
    fun signer(index: Int) = KeySigner.Phone(index, PUBLIC_WORDS_12, passphrases[index])

    val ownSeveral: String = vault.address

    companion object {
        const val FEE = 141L

        /** An address of none of the three wallets. */
        val SOMEONE: String = PUBLIC_ACCOUNTS.getValue(AddressType.TAPROOT).receive0
    }
}

/** A payment to the wallet's own address, for each kind of wallet: only what Review counts as leaving changes, and nothing of the payment. */
class SelfPaymentTest {
    private val someone = SelfPaymentRig.SOMEONE

    @Test
    fun theCoreKnowsItsOwnAddressOfEveryTypeAndAnswersNoWhereItCannotSay() {
        val core = DescribedCore(findTx = ASKS_NO_NODE)
        for (type in AddressType.entries) {
            val account = accountOf(type)
            val own = receive0Of(type)
            val descriptor = oneKeyDescriptor(type, KeyNetwork.TEST, account.masterFingerprint, account.xpub)
            for (other in AddressType.entries) assertEquals(type == other, core.toSelf(descriptor, KeyNetwork.TEST, receive0Of(other)), "$other of $type")
            if (own.startsWith("tb1")) assertTrue(core.toSelf(descriptor, KeyNetwork.TEST, own.uppercase()), "$type in capitals")
            for (text in listOf("", "junk", "ที่อยู่", "bitcoin:$own", someone)) assertFalse(core.toSelf(descriptor, KeyNetwork.TEST, text), text)
            assertFalse(core.toSelf(descriptor, KeyNetwork.MAIN, own), "$type asked on the other network")
        }
        assertFalse(core.toSelf("no descriptor", KeyNetwork.TEST, someone))
    }

    @Test
    fun aQuoteOfAPhoneWalletSaysWhetherItPaysItself(): Unit = runBlocking {
        val rig = SelfPaymentRig()
        rig.phone.refresh()
        suspend fun quote(to: String, all: Boolean = false) = assertIs<QuoteLoad.Quoted>(rig.phone.quote(SendRequest(to, 1_000, 1, all))).quote
        assertEquals(141, quote(rig.ownOneKey).leavingSats)
        assertEquals(141, quote(rig.ownOneKey.uppercase()).leavingSats)
        assertEquals(1_141, quote(someone).leavingSats)
        assertEquals(1_141, quote(rig.ownSeveral).leavingSats, "another wallet of this phone")
        assertEquals(141, quote(rig.ownOneKey, all = true).leavingSats)
        assertEquals(20_000, quote(someone, all = true).leavingSats)
        assertEquals(1_141, quote(rig.ownOneKey).totalSats, "the coins that it takes stay the amount and the fee")
    }

    @Test
    fun aDevicesPaymentKeepsWhetherItPaysItselfOnceSigned(): Unit = runBlocking {
        val rig = SelfPaymentRig()
        rig.jade.refresh()
        for ((to, self) in listOf(rig.ownOneKey to true, someone to false)) {
            assertTrue(rig.jade.draft(to, 1_000, 1))
            assertEquals(self, assertIs<DevicePayment.Drafted>(rig.jade.payment).toSelf, to)
            assertTrue(rig.jade.sign(JADE_FOUND, NO_CODES, NO_STEPS))
            assertEquals(self, assertIs<DevicePayment.Signed>(rig.jade.payment).toSelf, to)
        }
    }

    @Test
    fun aSeveralKeyPaymentKeepsWhetherItPaysItselfThroughEverySignatureAndThePost(): Unit = runBlocking {
        for (self in listOf(true, false)) {
            val rig = SelfPaymentRig()
            val send = rig.several
            send.draft.destination = if (self) rig.ownSeveral else someone
            send.draft.setAmountInSats(1_000)
            assertTrue(send.prepare(), send.lastError)
            assertEquals(self, send.payment?.toSelf, "drafted")
            for (key in listOf(2, 0)) {
                assertTrue(send.sign(rig.signer(key)) { true }, send.lastError)
                assertEquals(self, send.payment?.toSelf, "signed by key $key")
            }
            assertTrue(send.broadcast(), send.lastError)
            assertEquals(self, assertIs<VaultSendState.Sent>(send.state).payment.toSelf, "out")
        }
    }

    /** Pays 1,000 sats to its own address from each wallet, up to the post, and lists what each step was given and what the user is shown. */
    private suspend fun payEach(rig: SelfPaymentRig): List<String> {
        rig.phone.refresh()
        val quote = assertIs<QuoteLoad.Quoted>(rig.phone.quote(SendRequest(rig.ownOneKey, 1_000, 1, false))).quote
        assertTrue(rig.phone.prepare(1_000, 1, rig.ownOneKey))
        assertNull(rig.phone.heldQuestion(quote), "no question before the post")
        assertNotNull(rig.phone.post(formOf(rig.ownOneKey, 1_000)))

        rig.jade.refresh()
        assertTrue(rig.jade.draft(rig.ownOneKey, 1_000, 1))
        val drafted = assertNotNull(rig.jade.payment).review
        assertTrue(rig.jade.sign(JADE_FOUND, NO_CODES, NO_STEPS) && rig.jade.post(formOf(rig.ownOneKey, 1_000)) != null)

        val send = rig.several
        send.draft.destination = rig.ownSeveral
        send.draft.setAmountInSats(1_000)
        assertTrue(send.prepare())
        assertTrue(send.sign(rig.signer(0)) { true } && send.sign(rig.signer(1)) { true })
        val held = assertNotNull(send.payment)
        assertTrue(send.broadcast())
        return rig.calls + "phone ${quote.request} ${quote.quoted}" + "jade $drafted" + "several ${held.destination} ${held.review}"
    }

    @Test
    fun theAnswerChangesNothingThatIsSignedOrPostedAndACoreThatFailsStopsNoPayment(): Unit = runBlocking {
        val paid = payEach(SelfPaymentRig())
        assertEquals(3, paid.count { it.startsWith("post") })
        assertEquals(paid, payEach(SelfPaymentRig(owns = { _, _, _ -> false })))
        val failing = SelfPaymentRig(owns = { _, _, _ -> error("the core failed") })
        assertEquals(paid, payEach(failing))
        assertEquals(1_141, assertIs<QuoteLoad.Quoted>(failing.phone.quote(SendRequest(failing.ownOneKey, 1_000, 1, false))).quote.leavingSats, "it counts the amount as leaving, as before")
    }
}

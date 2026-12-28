package com.mebit.app.data

import com.mebit.app.Place
import com.mebit.app.ReadResult
import com.mebit.app.SecureShelf
import com.mebit.app.SecureStore
import com.mebit.app.StoreProbe
import com.mebit.app.Why
import com.mebit.app.WriteMode
import com.mebit.app.WriteResult
import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.WalletKind
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val MAY_OPEN_LATER = "เปิดกุญแจไม่ได้ · ปิดแล้วเปิดแอปใหม่ก่อนส่งเงิน"
private const val NEVER_OPENS = "เปิดกุญแจไม่ได้ · นำเข้า 24 คำเดิมเพื่อส่งเงิน"

/** A phone's store that runs [onWrite] before each write of a key's record, while the session that writes is halfway. */
private class WatchedShelf(private val files: SecureShelf) : SecureShelf by files {
    var onWrite: () -> Unit = {}

    override fun store(place: Place): SecureStore = object : SecureStore by files.store(place) {
        override fun write(bytes: ByteArray, mode: WriteMode): WriteResult {
            onWrite()
            return files.store(place).write(bytes, mode)
        }
    }
}

/**
 * A payment that may be out (issues #119 and #125) beside a phone key in trouble: one that did not open (#122), one whose passphrase change
 * was undone (#128) or one the phone did not save (#29). The guard must stop every wallet of the key all the same, and one clear must free it.
 */
class GuardsOfKeysInTroubleTest {
    private val fp = fingerprintOfKey(wordsOfKey(1))
    private val older = "$fp $SIGNED_TXID 900 $SIGNED_HEX\n"

    private suspend fun PhoneSingleSigChain.quoted(): QuoteLoad.Done = quote(SendRequest("tb1qdest", 10_000L, 5L, sendAll = false))

    /** What the guard file holds when the app opens. */
    private enum class File(val damaged: Boolean) {
        Older(false),
        Own(false),
        Garbage(true),
        ClearedByAnother(true),
    }

    private fun NamedApp.phoneWallet() = singleSigs.all.single { it.fingerprint == fp }

    private suspend fun NamedApp.phoneChain() = singleSigs.chain(phoneWallet()).apply { refresh() }

    private suspend fun NamedApp.deviceChain() = hardware.chain(hardware.all.single()).apply { refresh() }

    /** Keys 1 and 9 on the phone, a one-key wallet of key 1, and a Jade wallet of the same words in another address type. */
    private suspend fun phoneWithBothWallets(): NamedPhone = NamedPhone().also { phone ->
        phone.open().run {
            importKey(1)
            importKey(9)
            addSingleSig(fp)
            addSingleSig(fingerprintOfKey(wordsOfKey(9)))
            addHardware(WalletKind.JADE, fp, AddressType.TAPROOT)
        }
    }

    private fun NamedPhone.key1Reads(answer: ReadResult?) {
        shelf.places.getValue(Place.FIRST).read = answer
    }

    private fun assertShown(file: File, shown: Unsettled?, story: String) =
        if (file.damaged) assertEquals(DamagedGuard, shown, story) else assertEquals(SIGNED_TXID, assertIs<UnconfirmedSend>(shown, story).txid, story)

    @Test
    fun aWalletWhoseKeyDidNotOpenShowsItsPaymentAndPaysNothingBeforeOrAfterTheClear(): Unit = runBlocking {
        for (file in File.entries) for ((answer, line) in listOf(ReadResult.Unavailable(Why.TryLater) to MAY_OPEN_LATER, ReadResult.KeyGone to NEVER_OPENS)) {
            val story = "$file, $answer"
            val phone = phoneWithBothWallets()
            val own = phone.open().phoneWallet().guardKey
            phone.guards.text = when (file) {
                File.Older -> older
                File.Own -> "$own $SIGNED_TXID 900 $SIGNED_HEX\n"
                File.Garbage -> "garbage\n"
                File.ClearedByAnother -> "* damaged\naabb0009 cleared\n"
            }
            phone.key1Reads(answer)
            val app = phone.open()
            val chain = app.phoneChain()
            assertShown(file, chain.unconfirmedSend, story)
            assertEquals(line, chain.link.cannotSend()?.line, "Send says both, $story")
            assertEquals(QuoteLoad.Failed(EARLIER_UNSETTLED), chain.quoted(), story)
            assertFalse(app.pay(app.phoneWallet()), story)
            if (file != File.Own) assertFalse(app.pay(app.hardware.all.single()), "nor does the Jade of the same words, $story")
            assertEquals(emptyList(), app.posts, story)

            assertEquals(ClearAnswer.Cleared, chain.clearNow(assertNotNull(chain.unconfirmedSend, story)), "the clear needs no key, $story")
            assertNull(app.phoneChain().unconfirmedSend, "one clear is enough, $story")
            assertEquals(QuoteLoad.Failed(line), chain.quoted(), "then the key is what is left, $story")
            assertFalse(app.pay(app.phoneWallet()), story)
            assertEquals(emptyList(), app.posts, story)
            // The clear spoke for this wallet and for its key. A damaged file may still hide the Jade wallet's own payment.
            if (file.damaged) assertEquals(DamagedGuard, app.deviceChain().unconfirmedSend, story) else assertNull(app.deviceChain().unconfirmedSend, story)

            phone.key1Reads(null)
            val later = phone.open()
            assertNull(later.phoneChain().unconfirmedSend, "the clear holds once the key opens, $story")
            assertTrue(later.pay(later.phoneWallet()), story)
        }
    }

    // One user's clear used to be refused while a key might still open. Now it goes through and says nothing about that key's wallets.
    @Test
    fun aClearWhileAKeyDidNotOpenLeavesThatKeysWalletsStoppedWhenItOpens(): Unit = runBlocking {
        for (answer in listOf(ReadResult.Unavailable(Why.TryLater), ReadResult.KeyGone)) {
            val phone = phoneWithBothWallets()
            phone.guards.text = "garbage\n"
            phone.key1Reads(answer)
            val app = phone.open()
            val other = app.singleSigs.all.single { it.fingerprint != fp }
            app.singleSigs.chain(other).run {
                refresh()
                assertEquals(ClearAnswer.Cleared, clearNow(assertNotNull(unconfirmedSend)))
            }
            assertTrue(app.pay(other), "$answer: the wallet that cleared it")
            app.posts.clear()

            phone.key1Reads(null)
            val later = phone.open()
            assertFalse(later.pay(later.phoneWallet()), "$answer")
            assertFalse(later.pay(later.hardware.all.single()), "$answer")
            assertEquals(emptyList(), later.posts, "$answer")
            for (wallet in listOf(later.phoneChain(), later.deviceChain())) {
                assertEquals(DamagedGuard, wallet.unconfirmedSend, "$answer")
                assertTrue(wallet.unconfirmedClearOffered(), "$answer: the way out is there at once")
                assertEquals(ClearAnswer.Cleared, wallet.clearNow(DamagedGuard), "$answer")
            }
            assertTrue(later.pay(later.phoneWallet()), "$answer")
            assertTrue(later.pay(later.hardware.all.single()), "$answer")
        }
    }

    // Only the record knows this payment, so the wallets learn of it at the launch that opens the record.
    @Test
    fun aPaymentInARecordThatDidNotOpenStopsEveryWalletOfTheKeyOnceItOpens(): Unit = runBlocking {
        val phone = NamedPhone()
        val record = v1Bytes(words = wordsOfKey(1).joinToString(" ").encodeToByteArray(), flags = 8 or 1, fingerprint = fp.encodeToByteArray())
        assertIs<WriteResult.Written>(phone.shelf.places.getValue(Place.FIRST).write(record + sendSection(SIGNED_TXID.encodeToByteArray(), 900L), WriteMode.Create))
        phone.guards.failWrite = true // so the record keeps the payment through the launch that makes the wallets
        phone.open().run {
            importKey(9) // another key, so the app opens while key 1 does not
            addSingleSig(fp)
            addHardware(WalletKind.JADE, fp, AddressType.TAPROOT)
        }
        phone.guards.failWrite = false

        phone.key1Reads(ReadResult.Unavailable(Why.TryLater))
        phone.open().run {
            assertFalse(pay(phoneWallet()), "a wallet with no key signs nothing")
            assertEquals(emptyList(), posts)
        }
        phone.key1Reads(null)
        val later = phone.open()
        assertEquals(SIGNED_TXID, assertIs<UnconfirmedSend>(later.phoneChain().unconfirmedSend).txid)
        assertEquals(SIGNED_TXID, assertIs<UnconfirmedSend>(later.deviceChain().unconfirmedSend).txid)
        assertFalse(later.pay(later.phoneWallet()))
        assertFalse(later.pay(later.hardware.all.single()))
        assertEquals(emptyList(), later.posts)
        assertEquals(ClearAnswer.Cleared, later.deviceChain().run { clearNow(assertNotNull(unconfirmedSend)) })
        assertTrue(later.pay(later.phoneWallet()), "one clear speaks for the key's payment")
        assertTrue(later.pay(later.hardware.all.single()))
    }

    /** Which of the two fingerprints of a passphrase change holds a payment. */
    private enum class Held(val before: Boolean, val after: Boolean) { Before(true, false), After(false, true), Both(true, true), Damaged(true, true) }

    // While the phone refuses the change, the session names the new key for a moment, and a device wallet may ask at that moment.
    @Test
    fun aPassphraseChangeThatIsUndoneNeverHidesOrMovesAPayment(): Unit = runBlocking {
        for (held in Held.entries) for (saves in listOf(false, true)) {
            val story = "$held, the phone saves the change=$saves"
            lateinit var shelf: WatchedShelf
            val phone = NamedPhone { files -> WatchedShelf(files).also { shelf = it } }
            val app = phone.open()
            app.importKey(9)
            val before = fingerprintOfKey(wordsOfKey(7))
            val after = fingerprintOfKey(wordsOfKey(7), "pw")
            val jade = app.addHardware(WalletKind.JADE, before, AddressType.TAPROOT)
            val safe7 = app.addHardware(WalletKind.TREZOR_SAFE7, after, AddressType.TAPROOT)
            val key = app.createKey(wordsOfKey(7))
            phone.guards.text = when (held) {
                Held.Before -> "$before $SIGNED_TXID 900 $SIGNED_HEX\n"
                Held.After -> "$after $SIGNED_TXID 900 $SIGNED_HEX\n"
                Held.Both -> "$before $SIGNED_TXID 900 $SIGNED_HEX\n$after $SIGNED_TXID 900 $SIGNED_HEX\n"
                Held.Damaged -> "garbage\n"
            }
            val file = phone.guards.text

            fun assertGuards(moment: String) {
                assertEquals(held.before, app.wallets.keyGuards.of(before) != null, "the key before the change, $moment, $story")
                assertEquals(held.after, app.wallets.keyGuards.of(after) != null, "the key after the change, $moment, $story")
                assertEquals(file, phone.guards.text, "$moment, $story")
            }
            var asked = 0
            shelf.onWrite = {
                asked++
                assertEquals(after, key.session.fingerprint, story)
                assertGuards("while the change is written")
            }
            if (!saves) phone.shelf.places.getValue(key.place).write = WriteResult.Unavailable(Why.Other)
            key.session.changeNewKeyPassphrase("pw")
            assertEquals(1, asked, story)
            shelf.onWrite = {}
            assertEquals(if (saves) after else before, key.session.fingerprint, story)
            assertGuards("after the change")

            phone.shelf.places.getValue(key.place).write = null
            key.session.markBackupConfirmed()
            key.session.endFirstSetup()
            val own = app.addSingleSig(key.session.fingerprint)
            for ((run, now) in listOf("this run" to app, "after a restart" to phone.open())) {
                val stopped = if (saves) held.after else held.before
                assertEquals(!stopped, now.pay(own), "the wallet of the key shown, $run, $story")
                assertEquals(!held.before, now.pay(jade), "$run, $story")
                assertEquals(!held.after, now.pay(safe7), "$run, $story")
            }
        }
    }

    // The phone holds no copy of the key, so no wallet is made from it, and its older payment stops and is cleared as any other.
    @Test
    fun aKeyThePhoneDidNotSaveIsNoWayRoundItsPaymentAndNoBarToClearingIt(): Unit = runBlocking {
        for (cleared in listOf(true, false)) for (file in listOf(File.Older, File.Garbage)) {
            val story = "$file, cleared by the Jade first=$cleared"
            val phone = NamedPhone()
            val app = phone.open()
            app.importKey(9)
            val jade = app.addHardware(WalletKind.JADE, fp, AddressType.TAPROOT)
            phone.guards.text = if (file == File.Older) older else "garbage\n"
            val stored = phone.shelf.places.getValue(Place.all[1])
            stored.write = WriteResult.Unavailable(Why.Other)
            app.importKey(1)
            assertEquals(SaveState.NotSaved, app.wallets.at(Place.all[1]).session.saved, story)

            suspend fun create() = app.singleSigs.add(AddressType.NATIVE_SEGWIT, app.accountKey(fp, AddressType.NATIVE_SEGWIT))
            val book = phone.book.text
            assertFalse(app.pay(jade), story)
            assertEquals(SingleSigAdd.KeyNotSaved, create(), story)
            assertShown(file, app.deviceChain().unconfirmedSend, story)
            if (cleared) {
                assertEquals(ClearAnswer.Cleared, app.deviceChain().run { clearNow(assertNotNull(unconfirmedSend)) }, story)
                assertTrue(app.pay(jade), story)
                assertEquals(SingleSigAdd.KeyNotSaved, create(), "a clear saves no key, $story")
            }
            assertEquals(book, phone.book.text, "nothing is written, $story")

            stored.write = null
            val own = assertIs<SingleSigAdd.Added>(create(), "the same tap once the phone saves, $story").wallet
            for ((run, now) in listOf("this run" to app, "after a restart" to phone.open())) {
                // A damaged file hides the new wallet's own payment as well, so its user is asked once whoever cleared the Jade.
                assertEquals(cleared && !file.damaged, now.pay(own), "$run, $story")
                assertEquals(cleared, now.pay(jade), "$run, $story")
            }
            val later = phone.open()
            later.phoneChain().run { unconfirmedSend?.let { assertEquals(ClearAnswer.Cleared, clearNow(it), story) } }
            assertTrue(later.pay(own), story)
        }
    }

    // An earlier build's record holds the payment, and its copy may no longer open, so a clear must wait for a save that works.
    @Test
    fun aPaymentInACopyThatMayNotOpenStaysUntilThePhoneSavesTheKeyAgain(): Unit = runBlocking {
        val phone = NamedPhone()
        val stored = phone.shelf.places.getValue(Place.FIRST)
        val record = v1Bytes(words = wordsOfKey(1).joinToString(" ").encodeToByteArray(), flags = 8 or 1, fingerprint = fp.encodeToByteArray())
        assertIs<WriteResult.Written>(stored.write(record + sendSection(SIGNED_TXID.encodeToByteArray(), 900L), WriteMode.Create))
        phone.guards.failWrite = true
        val app = phone.open()
        phone.guards.failWrite = false
        val jade = app.addHardware(WalletKind.JADE, fp, AddressType.TAPROOT)
        phone.shelf.probe = StoreProbe.KeyGone // the lock was removed and set again, and nothing told the app
        stored.write = WriteResult.Unavailable(Why.TryLater)

        suspend fun create() = app.singleSigs.add(AddressType.NATIVE_SEGWIT, app.accountKey(fp, AddressType.NATIVE_SEGWIT))
        assertFalse(app.pay(jade))
        assertEquals(SingleSigAdd.KeyNotSaved, create())
        assertEquals(ClearAnswer.NotSaved, app.deviceChain().run { clearNow(assertNotNull(unconfirmedSend)) }, "the record still holds it")
        assertFalse(app.pay(jade))
        assertEquals(emptyList(), app.posts)

        phone.shelf.probe = null
        stored.write = null
        val own = assertIs<SingleSigAdd.Added>(create(), "the create saves the key again").wallet
        for ((run, now) in listOf("this run" to app, "after a restart" to phone.open())) {
            assertFalse(now.pay(own), run)
            assertFalse(now.pay(jade), run)
            assertEquals(emptyList(), now.posts, run)
        }
        val later = phone.open()
        assertEquals(ClearAnswer.Cleared, later.phoneChain().run { clearNow(assertNotNull(unconfirmedSend)) })
        for ((run, now) in listOf("this run" to later, "after a restart" to phone.open())) {
            assertTrue(now.pay(own), run)
            assertTrue(now.pay(jade), run)
        }
    }
}

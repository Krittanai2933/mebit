package com.mebit.app.data

import com.mebit.app.EveryRead
import com.mebit.app.Place
import com.mebit.app.ReadResult
import com.mebit.app.SecureShelf
import com.mebit.app.SecureStore
import com.mebit.app.Why
import com.mebit.app.WriteMode
import com.mebit.app.WriteResult
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Passphrase changes on one thread while others do what the app does beside them: the gate's retries, the lock going away, the book's
 * sync, a create's question and a payment's guard. Each takes other locks, so an order that can deadlock ends the test, and every record
 * that reaches the store must be one whole key.
 */
class PassphraseChangeConcurrencyTest {
    /** A real phone's store takes one lock for every call. Every third write fails while [flaky]. */
    private class LockedShelf(private val shelf: FakeShelf) : SecureShelf by shelf {
        private val lock = Any()
        private val count = AtomicInteger()
        val flaky = AtomicBoolean(true)
        val halfRecords = AtomicInteger()

        override suspend fun readEvery(reason: String): EveryRead = shelf.readEvery(reason)

        override fun store(place: Place): SecureStore = shelf.store(place).let { inner ->
            object : SecureStore by inner {
                override fun probe() = synchronized(lock) { inner.probe() }

                override fun write(bytes: ByteArray, mode: WriteMode): WriteResult = synchronized(lock) {
                    val served = SavedWallet(inner).decoded(ReadResult.Bytes(bytes.copyOf(), ANY_VERSION))
                    val record = (served as? UnlockResult.Opened)?.record
                    if (record == null || record.fingerprint != fingerprintOfKey(record.words, record.passphrase)) halfRecords.incrementAndGet()
                    if (flaky.get() && count.incrementAndGet() % 3 == 0) WriteResult.Unavailable(Why.Other) else inner.write(bytes, mode)
                }
            }
        }
    }

    @Test
    fun changesBesideEveryOtherWriterNeverDeadlockOrSaveHalfAKey(): Unit = runBlocking {
        lateinit var locked: LockedShelf
        val phone = NamedPhone { shelf -> LockedShelf(shelf).also { locked = it } }
        val app = phone.open()
        app.importKey(1)
        val session = app.createKey(wordsOfKey(7)).session
        val place = session.place

        val stop = AtomicBoolean(false)
        val go = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>()
        fun worker(body: () -> Unit) = thread(isDaemon = true) {
            go.await()
            try {
                while (!stop.get()) body()
            } catch (e: Throwable) {
                failure.compareAndSet(null, e)
            }
        }
        val shownWrong = AtomicInteger()
        val refused = AtomicInteger()
        val changed = AtomicInteger()
        val changer = thread(isDaemon = true) {
            go.await()
            try {
                repeat(CHANGES) {
                    val to = listOf("one", "two", "")[it % 3]
                    val before = session.passphrase
                    session.changeNewKeyPassphrase(to)
                    val after = session.passphrase
                    if (session.lastError != null) refused.incrementAndGet() else changed.incrementAndGet()
                    if (after != if (session.lastError == null) to else before) shownWrong.incrementAndGet()
                    if (session.fingerprint != fingerprintOfKey(session.words, after)) shownWrong.incrementAndGet()
                }
            } catch (e: Throwable) {
                failure.compareAndSet(null, e)
            }
        }
        val others = listOf(
            worker { app.wallets.lockRead(lockPresent = true) },
            worker { app.wallets.lockRead(lockPresent = false) },
            worker { app.book.sync() },
            worker { app.wallets.notKept(app.wallets.ownKeys()) },
            worker { session.unconfirmedSend() },
        )
        go.countDown()
        changer.join(60_000)
        assertTrue(!changer.isAlive, "the changes did not end in 60 s: deadlock")
        stop.set(true)
        others.forEach {
            it.join(10_000)
            assertTrue(!it.isAlive, "a thread beside the changes did not end: deadlock")
        }
        failure.get()?.let { throw AssertionError("a thread failed: $it", it) }
        assertTrue(refused.get() > 0 && changed.get() > 0, "both outcomes ran: $refused refused, $changed changed")
        assertEquals(0, shownWrong.get(), "a change that ended on neither its own key nor the one before")
        assertEquals(0, locked.halfRecords.get(), "a record that is not one whole key reached the store")

        locked.flaky.set(false)
        session.flushPendingSave()
        assertEquals(SaveState.Saved, session.saved, "no change met its own version of the copy as another's")
        val copy = assertIs<UnlockResult.Opened>(SavedWallet(phone.shelf.store(place)).openNow()).record
        assertEquals(session.passphrase to session.fingerprint, copy.passphrase to copy.fingerprint, "the phone holds the key shown")
    }

    private companion object {
        const val CHANGES = 1_500
    }
}

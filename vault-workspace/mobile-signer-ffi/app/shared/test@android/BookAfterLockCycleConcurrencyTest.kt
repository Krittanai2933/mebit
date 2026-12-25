package com.mebit.app.data

import com.mebit.app.Place
import com.mebit.app.SecureShelf
import com.mebit.app.SecureStore
import com.mebit.app.StoreProbe
import com.mebit.app.VaultsProbe
import com.mebit.app.VaultsStorage
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.SoftwareAccountKey
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

private val JADE = SavedKey("key_0", "Jade", "abcd0123", "tpub-a", "m/48'/1'/0'/2'", KeySourceLabel.Jade, verified = true)

/** Syncs that meet the screens' own use of the book on the JVM's threads, on a phone whose screen lock was cycled. */
class BookAfterLockCycleConcurrencyTest {
    private lateinit var mainThread: Thread
    private val main = Executors.newSingleThreadExecutor { Thread(it, "main-of-the-test").apply { isDaemon = true }.also { t -> mainThread = t } }
    private val others = Executors.newFixedThreadPool(3) { Thread(it).apply { isDaemon = true } }

    @AfterTest
    fun stop() {
        main.shutdownNow()
        others.shutdownNow()
    }

    /** As iOS's protectedDataAvailable: the main thread answers, and any other thread waits for it. */
    private fun askTheMainThread() {
        if (Thread.currentThread() !== mainThread) main.submit {}.get()
    }

    private inner class AsksMain(private val inner: FakeVaultsStorage) : VaultsStorage by inner {
        override fun probe(): VaultsProbe {
            askTheMainThread()
            return synchronized(inner) { inner.probe() }
        }

        override fun read() = synchronized(inner) { inner.read() }
        override fun write(text: String) = synchronized(inner) { inner.write(text) }
        override fun delete() = synchronized(inner) { inner.delete() }
    }

    private inner class ShelfAsksMain(private val inner: FakeShelf) : SecureShelf by inner {
        override fun store(place: Place): SecureStore = object : SecureStore by inner.store(place) {
            override fun probe(): StoreProbe {
                askTheMainThread()
                return inner.store(place).probe()
            }
        }
    }

    @Test
    fun aSyncOffTheMainThreadNeverWaitsForAMainThreadThatWaitsForTheBook() {
        val storage = FakeVaultsStorage()
        val files = FakeShelf()
        val words = wordsOfKey(1)
        assertIs<SaveResult.Written>(SavedWallet(files.places.getValue(Place.FIRST)).save(testRecord(words = words, fingerprint = fingerprintOfKey(words)), com.mebit.app.WriteMode.Create))
        lateinit var book: SavedVaults
        val asking = AsksMain(storage)
        val wallets = Wallets(
            ShelfAsksMain(files),
            forgetBook = {},
            forgetScans = {},
            restoreKey = { w, p, _, _ -> SoftwareAccountKey(w, fingerprintOfKey(w, p), "tpub", "m/48'/1'/0'/2'") },
            bookAnswersAppLock = { book.answersAppLock() },
            probeBook = asking::probe,
        )
        book = SavedVaults(asking, KeyNetwork.TEST, owners = { wallets.vaultOwners() }, afterSync = { wallets.moveAppLockInto(book) })
        main.submit(Callable { wallets.start() }).get(10, TimeUnit.SECONDS)
        runBlocking { assertIs<Every.Open>(wallets.unlockEvery("test")) }

        val edits = 400
        val made = AtomicInteger()
        val jobs = List(2) {
            others.submit {
                repeat(edits) {
                    storage.dead = true // the lock was cycled again
                    book.sync()
                    book.answersAppLock()
                    book.savePending
                }
            }
        }
        // Each one a task of its own, so the threads that wait for the main thread get their turn between them.
        val screens = List(edits) { i ->
            main.submit {
                book.edit { b -> b.copy(keys = b.keys + JADE.copy(id = "key_$i")) }
                book.judged
                made.incrementAndGet()
            }
        }
        (jobs + screens).forEach { it.get(20, TimeUnit.SECONDS) } // a deadlock ends here
        assertEquals(edits, made.get())
        book.sync()
        storage.dead = false
        val later = SavedVaults(storage, KeyNetwork.TEST, owners = { VaultOwners(listOf(fingerprintOfKey(words)), everyPlaceOpened = true) }).apply { sync() }
        assertEquals(List(edits) { "key_$it" }, later.current.keys.map { it.id }, "every change is saved, once and in order")
    }
}

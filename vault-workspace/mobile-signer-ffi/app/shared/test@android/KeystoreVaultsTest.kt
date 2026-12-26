package com.mebit.app

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.util.AtomicFile
import com.mebit.app.data.SavedVaults
import com.mebit.app.data.SavedKey
import com.mebit.app.data.KeySourceLabel
import com.mebit.app.data.VaultOwners
import com.mebit.app.data.VaultsHealth
import com.mebit.ffi.signer.KeyNetwork
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.security.InvalidKeyException
import java.security.Key
import java.security.KeyStoreException
import java.security.KeyStoreSpi
import java.security.Provider
import java.security.ProviderException
import java.security.SecureRandom
import java.security.Security
import java.security.UnrecoverableKeyException
import java.security.cert.Certificate
import java.security.spec.AlgorithmParameterSpec
import java.util.Date
import java.util.Enumeration
import javax.crypto.KeyGeneratorSpi
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** What the Keystore answers for a key that was made: the way each fails is copied from a phone, or from the API's contract. */
internal enum class AesKey(val gone: Boolean) {
    Works(gone = false),

    /** Its alias is gone: Android 12 and later delete a key the screen lock protected. */
    Deleted(gone = true),

    /** The key is there and a cipher that takes it says it was invalidated. */
    InvalidatedAtInit(gone = true),

    /** API 30's getKey: the invalidation's message and no cause. */
    InvalidatedAtGetKey(gone = true),

    /** The phone is locked, so a key that needs an unlocked phone is refused. */
    LockedAtInit(gone = false),

    /** API 30's getKey on a locked phone. */
    LockedAtGetKey(gone = false),

    /** The Keystore daemon does not answer. */
    KeystoreDown(gone = false),
}

/** The phone's "AndroidKeyStore" as JCA sees it, with a real AES key per alias. [state] is what every key made before answers, and a new key [AesKey.Works]. */
internal class FakeAesKeystore : KeyStoreSpi() {
    val keys = mutableMapOf<String, SecretKey>()
    private val states = mutableMapOf<String, AesKey>()
    val touched = mutableSetOf<String>()

    private val provider = object : Provider("AndroidKeyStore", 1.0, "test only") {
        init {
            putService(object : Provider.Service(this, "KeyStore", "AndroidKeyStore", FakeAesKeystore::class.java.name, null, null) {
                override fun newInstance(constructorParameter: Any?): Any = this@FakeAesKeystore
            })
            putService(object : Provider.Service(this, "KeyGenerator", "AES", FakeAesKeystore::class.java.name, null, null) {
                override fun newInstance(constructorParameter: Any?): Any = Generator()
            })
        }
    }

    fun install() {
        Security.insertProviderAt(provider, 1)
    }

    fun uninstall() = Security.removeProvider(provider.name)

    fun every(state: AesKey) {
        keys.keys.forEach { states[it] = state }
        if (state == AesKey.Deleted) keys.clear()
    }

    inner class Generator : KeyGeneratorSpi() {
        private lateinit var alias: String

        override fun engineInit(random: SecureRandom?) = throw UnsupportedOperationException()
        override fun engineInit(keysize: Int, random: SecureRandom?) = throw UnsupportedOperationException()
        override fun engineInit(params: AlgorithmParameterSpec, random: SecureRandom?) {
            alias = (params as KeyGenParameterSpec).keystoreAlias
        }

        override fun engineGenerateKey(): SecretKey {
            touched += alias
            val key = SecretKeySpec(ByteArray(32).also { SecureRandom().nextBytes(it) }, "AES")
            keys[alias] = key
            states[alias] = AesKey.Works
            return key
        }
    }

    /** A key that a cipher refuses with [why] when it takes it. */
    private class Refusing(private val why: Exception) : SecretKey {
        override fun getAlgorithm() = "AES"
        override fun getFormat() = "RAW"
        override fun getEncoded(): ByteArray = throw why
    }

    override fun engineGetKey(alias: String, password: CharArray?): Key? {
        touched += alias
        val key = keys[alias] ?: return null
        return when (states.getValue(alias)) {
            AesKey.Works -> key
            AesKey.Deleted -> null
            AesKey.InvalidatedAtInit -> Refusing(KeyPermanentlyInvalidatedException())
            AesKey.InvalidatedAtGetKey -> throw UnrecoverableKeyException("User changed or deleted their auth credentials")
            AesKey.LockedAtInit -> Refusing(InvalidKeyException("Keystore operation failed", KeyStoreException("LOCKED")))
            AesKey.LockedAtGetKey -> throw UnrecoverableKeyException("Failed to obtain information about key").apply { initCause(KeyStoreException("LOCKED")) }
            AesKey.KeystoreDown -> throw ProviderException("Failed to talk to Keystore")
        }
    }

    override fun engineDeleteEntry(alias: String) {
        touched += alias
        keys -= alias
    }

    override fun engineLoad(stream: InputStream?, password: CharArray?) = Unit
    override fun engineGetCertificate(alias: String): Certificate? = throw UnsupportedOperationException()
    override fun engineContainsAlias(alias: String): Boolean = alias in keys
    override fun engineGetCertificateChain(alias: String): Array<Certificate>? = throw UnsupportedOperationException()
    override fun engineGetCreationDate(alias: String): Date? = throw UnsupportedOperationException()
    override fun engineSetKeyEntry(alias: String, key: Key, password: CharArray?, chain: Array<Certificate>?) = throw UnsupportedOperationException()
    override fun engineSetKeyEntry(alias: String, key: ByteArray, chain: Array<Certificate>?) = throw UnsupportedOperationException()
    override fun engineSetCertificateEntry(alias: String, cert: Certificate) = throw UnsupportedOperationException()
    override fun engineAliases(): Enumeration<String> = throw UnsupportedOperationException()
    override fun engineSize(): Int = throw UnsupportedOperationException()
    override fun engineIsKeyEntry(alias: String): Boolean = throw UnsupportedOperationException()
    override fun engineIsCertificateEntry(alias: String): Boolean = throw UnsupportedOperationException()
    override fun engineGetCertificateAlias(cert: Certificate): String? = throw UnsupportedOperationException()
    override fun engineStore(stream: OutputStream?, password: CharArray?) = throw UnsupportedOperationException()
}

/**
 * Android's store of the saved wallets, run whole over a fake Keystore with real AES keys and a real file. How a phone's own Keystore
 * answers after its screen lock was removed, on each Android version, only a phone can show.
 */
class KeystoreVaultsTest {
    private val keystore = FakeAesKeystore()
    private val dir: File = Files.createTempDirectory("mebit-vaults").toFile()

    @BeforeTest
    fun start() = keystore.install()

    @AfterTest
    fun stop() {
        keystore.uninstall()
        AtomicFile.failStart = false
        dir.deleteRecursively()
    }

    private fun file(network: KeyNetwork = KeyNetwork.TEST) = File(dir, vaultsPath(network))

    /** The store of [network] as a process that starts now makes it. The class is private, and Compose alone makes one. */
    private fun store(network: KeyNetwork = KeyNetwork.TEST): VaultsStorage =
        Class.forName("com.mebit.app.KeystoreVaults").getDeclaredConstructor(File::class.java, String::class.java).apply { isAccessible = true }
            .newInstance(file(network), vaultsAlias(network)) as VaultsStorage

    @Test
    fun aSavedTextIsPresentAndReadsBackInTheNextProcess() {
        assertEquals(VaultsProbe.Empty, store().probe())
        assertEquals("", store().read())
        assertTrue(store().write("one"))
        val key = keystore.keys.values.single()
        assertTrue(store().write("two"))
        assertSame(key, keystore.keys.values.single(), "a working key is kept")
        assertEquals(VaultsProbe.Present, store().probe())
        assertEquals("two", store().read())
    }

    @Test
    fun aCopyWhoseKeyIsGoneIsKeyGoneAndTheNextWriteMakesANewKey() {
        for (state in AesKey.entries.filter { it.gone }) {
            assertTrue(store().write("before"), "$state")
            val old = keystore.keys.values.single()
            keystore.every(state)
            assertEquals(VaultsProbe.KeyGone, store().probe(), "$state")
            assertNull(store().read(), "$state: it never opens")
            assertTrue(file().exists(), "$state: a probe and a read delete nothing")

            assertTrue(store().write("after"), "$state")
            assertFalse(keystore.keys.values.single() === old, "$state: the dead key was replaced")
            assertEquals(VaultsProbe.Present, store().probe(), "$state")
            assertEquals("after", store().read(), "$state")
        }
    }

    @Test
    fun aKeystoreThatCannotAnswerNowIsNeverKeyGoneAndLosesNothing() {
        for (state in AesKey.entries.filter { !it.gone && it != AesKey.Works }) {
            assertTrue(store().write("kept"), "$state")
            val key = keystore.keys.values.single()
            val bytes = file().readBytes()
            keystore.every(state)
            assertEquals(VaultsProbe.Present, store().probe(), "$state")
            assertNull(store().read(), "$state: nothing is known, so it is not empty")
            assertFalse(store().write("lost"), "$state")
            assertSame(key, keystore.keys.values.single(), "$state: the key stays")
            assertContentEquals(bytes, file().readBytes(), "$state: the copy stays")
            keystore.every(AesKey.Works)
            assertEquals("kept", store().read(), "$state: and opens once the Keystore answers")
        }
    }

    @Test
    fun aDeadKeyWithNoCopyIsEmptyAndTheFirstWriteWorks() {
        for (state in AesKey.entries.filter { it.gone }) {
            assertTrue(store().write("before"), "$state")
            keystore.every(state)
            file().delete()
            assertEquals(VaultsProbe.Empty, store().probe(), "$state")
            assertTrue(store().write("after"), "$state")
            assertEquals("after", store().read(), "$state")
        }
    }

    @Test
    fun aDeleteOfADeadCopyLeavesNothing() {
        for (state in AesKey.entries.filter { it.gone }) {
            assertTrue(store().write("before"), "$state")
            keystore.every(state)
            assertTrue(store().delete(), "$state")
            assertEquals(VaultsProbe.Empty, store().probe(), "$state")
            assertEquals("", store().read(), "$state")
        }
    }

    // One lock removal kills both networks' keys. A write of one network's book must judge and replace its own key only.
    @Test
    fun aWriteOfOneNetworkNeverTouchesTheOthersKey() {
        assertTrue(store(KeyNetwork.TEST).write("test"))
        assertTrue(store(KeyNetwork.MAIN).write("main"))
        keystore.every(AesKey.InvalidatedAtInit)
        val testKey = keystore.keys.getValue(vaultsAlias(KeyNetwork.TEST))
        keystore.touched.clear()
        assertTrue(store(KeyNetwork.MAIN).write("main again"))
        assertEquals(VaultsProbe.Present, store(KeyNetwork.MAIN).probe())
        assertEquals(setOf(vaultsAlias(KeyNetwork.MAIN)), keystore.touched)
        assertSame(testKey, keystore.keys.getValue(vaultsAlias(KeyNetwork.TEST)))
        assertEquals(VaultsProbe.KeyGone, store(KeyNetwork.TEST).probe())
    }

    private val jade = SavedKey("key_1_abcd0123", "กุญแจบ้าน", "abcd0123", "tpub-a", "m/48'/1'/0'/2'", KeySourceLabel.Jade, verified = true)

    private fun openBook(network: KeyNetwork = KeyNetwork.TEST) =
        SavedVaults(store(network), network, owners = { VaultOwners(listOf("0a1b2c3d"), everyPlaceOpened = true) }).apply { sync() }

    /** GitHub issue #151 on Android, from the wallet list down to the file. */
    @Test
    fun theBookInMemoryIsSavedAgainUnderANewKey() {
        for (state in AesKey.entries.filter { it.gone }) {
            val book = openBook()
            book.edit { it.copy(keys = listOf(jade)) }
            keystore.every(state)
            AtomicFile.failStart = true
            book.sync()
            assertTrue(book.savePending, "$state: a full disk leaves the save owed")
            AtomicFile.failStart = false
            book.sync()
            assertFalse(book.savePending, "$state")
            val later = openBook()
            assertEquals(listOf(jade), later.current.keys, "$state: after a restart")
            assertEquals(VaultsHealth.Ok, later.health, "$state")
            store().delete()
        }
    }

    @Test
    fun aLockedPhoneAtAReturnRewritesNothing() {
        val book = openBook()
        book.edit { it.copy(keys = listOf(jade)) }
        val bytes = file().readBytes()
        for (state in AesKey.entries.filter { !it.gone }) {
            keystore.every(state)
            book.sync()
            assertFalse(book.savePending, "$state")
            assertContentEquals(bytes, file().readBytes(), "$state")
        }
        keystore.every(AesKey.Works)
        assertEquals(listOf(jade), openBook().current.keys)
    }

    /** GitHub issue #166 from the wallet list down to the file. One lock removal kills both networks' keys, and each list is the user's to start over. */
    @Test
    fun aListStartedOverOnOneNetworkLeavesTheOthersOldListAlone() {
        for (state in AesKey.entries.filter { it.gone }) for (network in KeyNetwork.entries) {
            val case = "$state, $network"
            val other = KeyNetwork.entries.single { it != network }
            for (n in KeyNetwork.entries) openBook(n).edit { it.copy(appLock = false) }
            keystore.every(state)
            val files = KeyNetwork.entries.associateWith { file(it).readBytes() }

            val book = openBook(network)
            book.edit { it.copy(keys = listOf(jade)) }
            book.sync()
            assertEquals(VaultsHealth.KeyGone, book.health, case)
            for ((n, bytes) in files) assertContentEquals(bytes, file(n).readBytes(), "$case: nothing is written before the user confirms")

            assertTrue(book.startOver(), case)
            val later = openBook(network)
            assertEquals(VaultsHealth.Ok, later.health, case)
            assertEquals(listOf(jade), later.current.keys, "$case: at the next start")
            assertEquals(true, later.current.appLock, case)
            assertContentEquals(files.getValue(other), file(other).readBytes(), "$case: the other network's list")
            assertEquals(VaultsHealth.KeyGone, openBook(other).health, case)
            for (n in KeyNetwork.entries) store(n).delete()
        }
    }

    @Test
    fun aListTheKeystoreCannotOpenNowIsNeverStartedOver() {
        openBook().edit { it.copy(keys = listOf(jade)) }
        val bytes = file().readBytes()
        for (state in AesKey.entries.filter { !it.gone && it != AesKey.Works }) {
            keystore.every(state)
            val book = openBook()
            assertFalse(book.startOver(), "$state")
            assertEquals(VaultsHealth.Ok, book.health, "$state: and nothing offers it")
            assertContentEquals(bytes, file().readBytes(), "$state")
        }
        keystore.every(AesKey.Works)
        assertEquals(listOf(jade), openBook().current.keys)
    }
}

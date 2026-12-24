package com.mebit.app

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.mebit.ffi.signer.KeyNetwork
import java.io.File
import java.io.IOException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Testnet's Keystore alias of the saved vaults' key, which stays as it was. Nothing ever lists aliases. */
private const val ALIAS = "mebit_vaults_v1"

/** Where each network keeps its book, under `noBackupFilesDir`, and under which alias. */
internal fun vaultsPath(network: KeyNetwork): String = network.folder("vaults/book")

internal fun vaultsAlias(network: KeyNetwork): String = network.alias(ALIAS)

private const val AES_GCM = "AES/GCM/NoPadding"
private const val IV_SIZE = 12
private const val TAG_BITS = 128

/** One lock for every [KeystoreVaults], one per network: a write holds it only for a moment, so sharing it is harmless. */
private val vaultsFileLock = Any()

/** The file holds the IV, then the AES-256-GCM ciphertext and tag. Its key needs an unlocked phone but no owner check, because the wallet's key prompts at every use and this read must not. */
private class KeystoreVaults(path: File, private val alias: String) : VaultsStorage {
    private val file = AtomicFile(path)

    override fun read(): String? = synchronized(vaultsFileLock) {
        if (!fileExists()) return ""
        try {
            val sealed = file.readFully()
            val key = keyStore().getKey(alias, null) as? SecretKey ?: return null
            val aes = Cipher.getInstance(AES_GCM).apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, sealed, 0, IV_SIZE)) }
            aes.doFinal(sealed, IV_SIZE, sealed.size - IV_SIZE).decodeToString()
        } catch (e: Exception) {
            null
        }
    }

    override fun write(text: String): Boolean = synchronized(vaultsFileLock) {
        val sealed = try {
            val aes = Cipher.getInstance(AES_GCM).apply { init(Cipher.ENCRYPT_MODE, workingKey(alias) ?: remadeKey(alias)) }
            check(aes.iv.size == IV_SIZE) { "unexpected GCM IV size" }
            aes.iv + aes.doFinal(text.encodeToByteArray())
        } catch (e: Exception) {
            return false
        }
        file.baseFile.parentFile?.mkdirs()
        val out = try {
            file.startWrite()
        } catch (e: IOException) {
            return false
        }
        try {
            out.write(sealed)
            file.finishWrite(out)
        } catch (e: IOException) {
            file.failWrite(out)
            return false
        }
        // finishWrite logs a failed sync, close or rename instead of throwing, so only a read-back proves the text is there.
        read() == text
    }

    override fun delete(): Boolean = synchronized(vaultsFileLock) {
        file.delete()
        try {
            keyStore().deleteEntry(alias)
        } catch (e: Exception) {
            // A key left without its file is harmless, because the next write reuses it, so the file decides.
        }
        !fileExists()
    }

    override fun probe(): VaultsProbe = synchronized(vaultsFileLock) {
        if (!fileExists()) return@synchronized VaultsProbe.Empty
        try {
            if (workingKey(alias) == null) VaultsProbe.KeyGone else VaultsProbe.Present
        } catch (e: Exception) {
            VaultsProbe.Present // the Keystore cannot answer now, which proves nothing about the key
        }
    }

    private fun fileExists(): Boolean = file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()
}

@Composable
internal actual fun rememberVaultsStorage(network: KeyNetwork): VaultsStorage {
    val context = LocalContext.current
    return remember(context, network) { KeystoreVaults(File(context.noBackupFilesDir, vaultsPath(network)), vaultsAlias(network)) }
}

private fun keyStore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

/** The key under [alias], or null when it is gone or invalidated for good, as after the screen lock was removed. Throws when the Keystore cannot answer now. */
private fun workingKey(alias: String): SecretKey? = try {
    (keyStore().getKey(alias, null) as? SecretKey)?.also { Cipher.getInstance(AES_GCM).init(Cipher.ENCRYPT_MODE, it) }
} catch (e: Exception) {
    if (androidKeyInvalidated(e)) null else throw e
}

/** A fresh key under [alias]. The dead one goes first, because the Keystore would keep answering with it. */
private fun remadeKey(alias: String): SecretKey {
    keyStore().deleteEntry(alias)
    return newKey(alias)
}

private fun newKey(alias: String): SecretKey {
    val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
        .setKeySize(256)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setUnlockedDeviceRequired(true)
        .build()
    return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply { init(spec) }.generateKey()
}

package com.mebit.app.feature.onboarding

import com.mebit.app.data.FakeSecureStore
import com.mebit.app.data.OnboardingSession
import com.mebit.app.data.PUBLIC_WORDS_24
import com.mebit.app.data.SavedWallet
import com.mebit.app.data.TEST_CHECK
import com.mebit.app.data.UnlockResult
import com.mebit.app.data.openNow
import com.mebit.ffi.signer.AddressType
import com.mebit.ffi.signer.KeyNetwork
import com.mebit.ffi.signer.SoftwareAccountKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Penpot 1.5.1's rows and eyebrow. */
class AddressTypeScreenTest {
    @Test
    fun theRowsAreEveryTypeInPenpotsOrder() {
        assertEquals(
            listOf(AddressType.LEGACY, AddressType.NESTED_SEGWIT, AddressType.NATIVE_SEGWIT, AddressType.TAPROOT),
            AddressTypeRows.map { it.type },
        )
        assertEquals(listOf("Legacy", "Nested SegWit", "Native SegWit", "Taproot"), AddressTypeRows.map { it.label })
    }

    // The detail line names the prefixes of the network the wallet runs on, so it agrees with the address Receive shows.
    @Test
    fun eachRowsPrefixesFollowTheNetwork() {
        assertEquals(
            listOf("BIP44 · เริ่มด้วย m หรือ n", "BIP49 · เริ่มด้วย 2", "BIP84 · เริ่มด้วย tb1q", "BIP86 · เริ่มด้วย tb1p"),
            AddressTypeRows.map { it.detail(KeyNetwork.TEST) },
        )
        assertEquals(
            listOf("BIP44 · เริ่มด้วย 1", "BIP49 · เริ่มด้วย 3", "BIP84 · เริ่มด้วย bc1q", "BIP86 · เริ่มด้วย bc1p"),
            AddressTypeRows.map { it.detail(KeyNetwork.MAIN) },
        )
    }

    // Mainnet takes Native SegWit alone, as the core's accounts refuse the rest, so only its row is enabled there. Testnet takes all four.
    @Test
    fun onMainnetOnlyNativeSegwitsRowIsEnabled() {
        assertEquals(listOf(true, true, true, true), AddressTypeRows.map { it.enabled(KeyNetwork.TEST) })
        assertEquals(listOf(false, false, true, false), AddressTypeRows.map { it.enabled(KeyNetwork.MAIN) })
    }

    @Test
    fun theEyebrowNamesTheFlow() {
        assertEquals("NEW WALLET · ADDRESS TYPE · ขั้น 3 / 4", addressTypeEyebrow(imported = false))
        assertEquals("IMPORT WALLET · ADDRESS TYPE", addressTypeEyebrow(imported = true))
    }

    // The Create fingerprint sheet (1.5.4) follows saved facts, a Create whose passphrase words were verified, so the screen a restart
    // brings back asks it too. An import, or a key with no passphrase, never does.
    @Test
    fun theCreateFingerprintIsDueForAVerifiedPassphraseCreateInTheRunAndAfterARestart() {
        val store = FakeSecureStore()
        val created = session(store)
        created.generateThisDevice("a passphrase")
        assertFalse(createFingerprintDue(created), "before Verify Words")
        created.markBackupConfirmed()
        assertTrue(createFingerprintDue(created), "after Verify Words")
        val opened = assertIs<UnlockResult.Opened>(SavedWallet(store).openNow())
        val restarted = session(FakeSecureStore())
        assertTrue(restarted.install(opened.record, opened.version), "install")
        assertTrue(createFingerprintDue(restarted), "after a restart")
        val plain = session(FakeSecureStore()).apply {
            generateThisDevice()
            markBackupConfirmed()
        }
        assertFalse(createFingerprintDue(plain), "no passphrase")
        val imported = session(FakeSecureStore()).apply { restoreFromWords(PUBLIC_WORDS_24, "a passphrase", accepted = false) }
        assertFalse(createFingerprintDue(imported), "an import")
    }

    @Test
    fun passphraseFingerprintDueRequiresFirstSetupCreatedKeyWithPassphraseRegardlessOfBackupState() {
        val created = session(FakeSecureStore())
        created.generateThisDevice()
        assertFalse(passphraseFingerprintDue(created), "new key without passphrase before backup")
        created.markBackupConfirmed()
        assertFalse(passphraseFingerprintDue(created), "new key without passphrase after backup")

        created.changeNewKeyPassphrase("a passphrase")
        assertFalse(created.backupConfirmed, "changing passphrase resets backup confirmation")
        assertTrue(passphraseFingerprintDue(created), "created key with passphrase in first setup before backup")

        created.markBackupConfirmed()
        assertTrue(passphraseFingerprintDue(created), "created key with passphrase stays due while still in first setup after backup")

        created.changeNewKeyPassphrase("")
        assertFalse(passphraseFingerprintDue(created), "clearing passphrase clears fingerprint requirement")

        created.changeNewKeyPassphrase("a passphrase")
        assertTrue(passphraseFingerprintDue(created), "re-adding passphrase in first setup requires fingerprint again")
        created.endFirstSetup()
        assertFalse(passphraseFingerprintDue(created), "leaving first setup clears requirement when unbacked-up")
        created.markBackupConfirmed()
        assertFalse(passphraseFingerprintDue(created), "outside first setup stays false after backup")

        val store = FakeSecureStore()
        val persisted = session(store).apply {
            generateThisDevice("a passphrase")
            markBackupConfirmed()
        }
        assertTrue(passphraseFingerprintDue(persisted), "in first setup before restart")
        val opened = assertIs<UnlockResult.Opened>(SavedWallet(store).openNow())
        val restarted = session(FakeSecureStore())
        assertTrue(restarted.install(opened.record, opened.version), "install")
        assertFalse(restarted.inFirstSetup, "confirmed key leaves first setup after restart")
        assertFalse(passphraseFingerprintDue(restarted), "restarted key outside first setup does not re-prompt")

        val importedPlain = session(FakeSecureStore()).apply { restoreFromWords(PUBLIC_WORDS_24) }
        assertTrue(importedPlain.inFirstSetup, "fresh import is in first setup")
        assertFalse(passphraseFingerprintDue(importedPlain), "plain import never uses create passphrase gate")

        val importedStaged = session(FakeSecureStore()).apply { restoreFromWords(PUBLIC_WORDS_24, "a passphrase", accepted = false) }
        assertTrue(importedStaged.inFirstSetup, "staged passphrase import is in first setup")
        assertFalse(passphraseFingerprintDue(importedStaged), "staged passphrase import uses ImportSeedScreen sheet, not create gate")
        importedStaged.acceptStagedKey()
        assertFalse(passphraseFingerprintDue(importedStaged), "accepted passphrase import never uses create gate")
        importedStaged.endFirstSetup()
        assertFalse(passphraseFingerprintDue(importedStaged), "imported key outside first setup")
    }

    private fun session(store: FakeSecureStore) = OnboardingSession(
        SavedWallet(store),
        newKey = { p, _, _ -> key(p) },
        restoreKey = { _, p, _, _ -> key(p) },
        forgetScans = {},
    )

    private fun key(passphrase: String) =
        SoftwareAccountKey(PUBLIC_WORDS_24, if (passphrase.isEmpty()) TEST_CHECK else "5a5a5a5a", "tpub-test", "m/84'/1'/0'")
}

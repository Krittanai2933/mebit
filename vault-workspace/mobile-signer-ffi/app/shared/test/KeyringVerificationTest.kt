package com.mebit.app.data

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class KeyringVerificationTest {
    // A mock key has no words behind it, so on mainnet a wallet built on it could receive money no one can ever sign for.
    @Test
    fun theMockPairingMakesNothingOnMainnet() {
        val store = KeyringStore(book = SavedVaults(null, com.mebit.ffi.signer.KeyNetwork.MAIN, owners = { null }))
        store.startMebitOtherMock()
        assertNull(store.pending)
        assertNull(store.lastError)
    }

    // The test-mode Jade and Safe 7 are mock keys too, with no words behind them.
    @Test
    fun theHardwareMockMakesNothingOnMainnet() {
        val store = KeyringStore(book = SavedVaults(null, com.mebit.ffi.signer.KeyNetwork.MAIN, owners = { null }))
        for (source in listOf(KeySourceLabel.Jade, KeySourceLabel.TrezorSafe7)) {
            store.startHardwareMock(source)
            assertNull(store.pending, "$source")
            assertNull(store.lastError, "$source")
        }
    }

    private fun staged(fingerprint: String = "abcd0123"): KeyringStore = KeyringStore().also {
        assertTrue(it.startMebitOtherFromPaste("$fingerprint\n$tpubA\nm/48'/1'/0'/2'"))
    }

    @Test
    fun typedMatchSavesTheActualStagedKeyWithItsEditedName() {
        val store = staged()
        assertTrue(store.confirmFingerprint("ABCD0123", "  กุญแจบ้าน  "))
        val key = store.keys.single()
        assertEquals("กุญแจบ้าน", key.label)
        assertEquals("abcd0123", key.fingerprint)
        assertEquals(tpubA, key.xpub)
        assertEquals(KeySourceLabel.MebitOther, key.source)
        assertTrue(key.verified)
        assertNull(store.pending)
    }

    @Test
    fun groupedObservationIgnoresWhitespaceWithoutChangingHexDigits() {
        val store = staged()
        assertTrue(store.confirmFingerprint("  ABCD 0123\n"))
        assertEquals("abcd0123", store.keys.single().fingerprint)
        assertFalse(store.keys.single().isMock)
        val wrong = staged()
        assertFalse(wrong.confirmFingerprint("abcd 0124"))
        assertTrue(wrong.keys.isEmpty())
    }

    @Test
    fun blankNameKeepsTheStagedName() {
        val store = staged()
        val name = store.pending!!.label
        assertTrue(store.confirmFingerprint("abcd0123", "  "))
        assertEquals(name, store.keys.single().label)
    }

    @Test
    fun wrongObservationDoesNotSave() {
        val store = staged()
        assertFalse(store.confirmFingerprint("00000000"))
        assertTrue(store.keys.isEmpty())
        assertNull(store.pending)
        assertTrue(store.lastMismatch)
    }

    @Test
    fun explicitDiscardNeverSavesEvenWhenFingerprintIsDeadbeef() {
        val store = staged("deadbeef")
        store.discardPending()
        assertTrue(store.keys.isEmpty())
        assertNull(store.pending)
        assertFalse(store.confirmFingerprint("DEADBEEF"))
        assertTrue(store.keys.isEmpty())
    }

    @Test
    fun aKeyAddedAfterADeleteNeverRepeatsASavedId(): Unit = runBlocking {
        val store = KeyringStore()
        fun add(fingerprint: String) {
            assertTrue(store.startMebitOtherFromPaste("$fingerprint\n$tpubA\nm/48'/1'/0'/2'"))
            assertTrue(store.confirmFingerprint(fingerprint))
        }
        add("aaaa0001")
        add("bbbb0002")
        add("bbbb0002")
        assertEquals(KeyRemoval.Removed, store.tryDelete(store.keys[1].id) { true })
        add("bbbb0002")
        assertEquals(listOf("key_1_aaaa0001", "key_3_bbbb0002", "key_4_bbbb0002"), store.keys.map { it.id })
    }

    @Test
    fun deletingAKeyUsedByAVaultSucceedsWithoutRemovingTheVaultAndRefusedPhoneKeyDeleteLeavesNoErrorLine(): Unit = runBlocking {
        val jade = SavedKey("key_1_aaaa1111", "Jade", "aaaa1111", "xpub", "m/48'/1'/0'/2'", KeySourceLabel.Jade, true)
        val phone = SavedKey("onboard_bbbb2222", "มือถือของฉัน", "bbbb2222", "xpub-p", "m/48'/1'/0'/2'", KeySourceLabel.ThisDevice, true)
        val vault = CreatedVault("vault_1", "Wallet 1", 1, 1, CustodyPolicy.PersonalCustody, "addr", "bsms", listOf(jade.fingerprint))
        val book = SavedVaults.memoryOnly().also { it.edit { b -> b.copy(keys = listOf(jade), vaults = listOf(vault)) } }
        val store = KeyringStore(book = book, ownKeys = { listOf(phone) })

        assertEquals(KeyRemoval.Removed, store.tryDelete(jade.id) { true }, "deleting an external key is never blocked by vaults")
        assertEquals(listOf(vault), book.current.vaults, "the referencing vault survives intact")
        assertEquals(listOf(phone), store.keys)

        assertEquals(KeyRemoval.NotErased, store.tryDelete(phone.id) { true }, "phone keys are deleted via Wallets.removeKey, not KeyringStore.tryDelete")
        assertEquals(listOf(phone), store.keys)
        assertNull(store.lastError)
    }

    @Test
    fun pastedAndHardwareKeysDefaultToReal() {
        val pasted = staged().pending!!
        assertFalse(pasted.isMock)
        assertFalse(pasted.copy(source = KeySourceLabel.Jade).isMock)
        assertFalse(pasted.copy(source = KeySourceLabel.TrezorSafe7).isMock)
    }
}

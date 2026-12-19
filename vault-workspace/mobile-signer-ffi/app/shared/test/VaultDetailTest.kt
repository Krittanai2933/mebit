package com.mebit.app.feature.vault

import com.mebit.app.data.CreatedVault
import com.mebit.app.data.CustodyPolicy
import com.mebit.app.data.FiatQuote
import com.mebit.app.data.KeySourceLabel
import com.mebit.app.data.SavedKey
import com.mebit.app.data.deletedKeys
import com.mebit.app.data.walletBsms
import com.mebit.app.data.walletDescriptor
import com.mebit.app.feature.send.HISTORY_EMPTY_TEXT
import com.mebit.app.feature.send.KeyRowText
import com.mebit.app.feature.send.vaultLine
import com.mebit.ffi.signer.HotTx
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import com.mebit.app.feature.send.HISTORY_UNKNOWN_TEXT

private fun key(n: Int, source: KeySourceLabel, label: String, fingerprint: String) =
    SavedKey("key_$n", label, fingerprint, "tpub$n", "m/48'/1'/0'/2'", source, verified = true)

private val phone = key(1, KeySourceLabel.ThisDevice, "iPhone ของฉัน", "3a9f21c4")
private val jade = key(2, KeySourceLabel.Jade, "Jade ของฉัน", "7f2ca91b")
private val trezor = key(3, KeySourceLabel.TrezorSafe7, "Trezor ในตู้เซฟ", "c04d88e1")

/** A 2-of-3 over [keys] in this order, its BSMS built by the functions Create uses, so the test reads what the app writes. */
private fun vaultOf(keys: List<SavedKey>) = CreatedVault(
    "vault_1", "Wallet ครอบครัว", 2, 3, CustodyPolicy.PersonalCustody, "tb1qvault",
    walletBsms(walletDescriptor(2, keys), keys, "tb1qvault"), keys.map { it.fingerprint },
)

private val family = vaultOf(listOf(phone, jade, trezor))

class VaultDetailTest {
    @Test
    fun theKeysOf371AreReadBackWholeInTheOrderTheWalletWasMade() {
        assertEquals(
            listOf(
                KeyRowText("iPhone ของฉัน", "mebit บนเครื่องนี้ · 3a9f 21c4", "vault_key_line_0"),
                KeyRowText("Jade ของฉัน", "Jade · 7f2c a91b", "vault_key_line_1"),
                KeyRowText("Trezor ในตู้เซฟ", "Trezor Safe 7 · c04d 88e1", "vault_key_line_2"),
            ),
            vaultKeyRows(family, keyring = listOf(trezor, jade, phone)),
            "the BSMS order, not the keyring's, with 3.7.1's texts",
        )
    }

    @Test
    fun aKeyringKeyWithTheSameFingerprintButAnotherXpubNamesNoRow() {
        val sameSeedOtherAccount = jade.copy(id = "key_9", label = "Jade บัญชีอื่น", xpub = "tpub-other")
        assertEquals(
            KeyRowText("กุญแจ 2", "ไม่ทราบที่มา · 7f2c a91b", "vault_key_line_1"),
            vaultKeyRows(family, keyring = listOf(phone, sameSeedOtherAccount, trezor))[1],
            "one seed at another account path shares the fingerprint, so only the xpub tells them apart",
        )
    }

    @Test
    fun aFingerprintMatchesWhateverItsCase() {
        val rows = vaultKeyRows(family, keyring = listOf(phone, jade.copy(fingerprint = "7F2CA91B"), trezor))
        assertEquals("Jade ของฉัน", rows[1].name)
    }

    @Test
    fun aKeyTheKeyringDoesNotNameKeepsItsNumberedRow() {
        val rows = vaultKeyRows(family, keyring = listOf(jade))
        assertEquals(listOf("กุญแจ 1", "Jade ของฉัน", "กุญแจ 3"), rows.map { it.name }, "always n rows, each at its own number")
        assertEquals("ไม่ทราบที่มา · 3a9f 21c4", rows[0].line, "the fingerprint the wallet holds, in groups of four")
    }

    @Test
    fun aBsmsWhoseKeysCannotBeReadNamesNoKeyRatherThanAWrongOne() {
        val broken = family.copy(bsms = "BSMS 1.0\nnot a descriptor")
        assertEquals(listOf("กุญแจ 1", "กุญแจ 2", "กุญแจ 3"), vaultKeyRows(broken, listOf(phone, jade, trezor)).map { it.name })
    }

    @Test
    fun unknownAndEmptyHistoriesSayDifferentThings() {
        val tx = HotTx("t1", 12_000_000, 6u, 1_787_036_520uL)
        assertEquals(VAULT_TX_READING, vaultTxNote(history = null, reading = true))
        assertEquals(HISTORY_UNKNOWN_TEXT, vaultTxNote(history = null, reading = false))
        assertEquals(HISTORY_EMPTY_TEXT, vaultTxNote(history = emptyList(), reading = false))
        assertEquals(HISTORY_EMPTY_TEXT, vaultTxNote(history = emptyList(), reading = true), "a known empty list stays empty during a re-read")
        assertNull(vaultTxNote(history = listOf(tx), reading = false), "rows show")
        assertNotEquals(vaultTxNote(null, reading = false), vaultTxNote(emptyList(), reading = false))
    }

    @Test
    fun theHeroShowsTheChoosersBalanceAndBahtOnceKnownAndNeverAGuess() {
        val quote = FiatQuote(thbPerBtc = 3_602_256.0, fetchedAtSeconds = 0L)
        val known = vaultLine(family, 84_200_000, quote)
        assertEquals("0.8420 BTC", known.balance)
        assertEquals("≈ ฿3,033,100", vaultHeroLine(84_200_000, known.baht, reading = false), "4.2's line for 0.8420 BTC")
        assertEquals("≈ ฿3,033,100", vaultHeroLine(84_200_000, known.baht, reading = true), "a re-read keeps the known figure's line")
        assertEquals("—", vaultLine(family, null, quote).balance)
        assertEquals("กำลังดึงยอด…", vaultHeroLine(null, null, reading = true))
        assertNull(vaultHeroLine(null, null, reading = false), "an unknown balance is the dash alone")
        assertNull(vaultHeroLine(84_200_000, vaultLine(family, 84_200_000, null).baht, reading = false), "no price, no line, as on Home")
    }

    @Test
    fun theEyebrowNamesThePolicyAs37Does() {
        assertEquals("MULTISIG 2-OF-3", vaultEyebrow(family))
    }
}

/** [vaultOf] as the Create flow saves it: each key's id at its place. */
private fun picked(keys: List<SavedKey>) = vaultOf(keys).copy(keyIds = keys.map { it.id })

private const val SOME_GONE = "ไม่มีบางกุญแจ"
private const val ALL_GONE = "ไม่มีกุญแจ"

class DeletedKeyTest {
    private val vault = picked(listOf(phone, jade, trezor))

    @Test
    fun aDeletedKeyReadsNotInTheDeviceWithItsFingerprintAndTheCardSaysSomeAreMissing() {
        val whole = listOf(phone, jade)
        assertEquals(setOf(2), deletedKeys(vault, whole))
        val rows = vaultKeyRows(vault, keyring = whole, wholeKeyring = whole)
        assertEquals("กุญแจ 3", rows[2].name)
        assertEquals("ไม่มีกุญแจในเครื่อง · c04d 88e1", rows[2].line)
        assertEquals("Jade · 7f2c a91b", rows[1].line, "a key still held keeps its keyring line")
        assertEquals(SOME_GONE, vaultKeyBadge(vault, whole))
    }

    @Test
    fun withNoKeyLeftTheCardSaysNoKeyAndEveryRowSaysDeleted() {
        assertEquals(setOf(0, 1, 2), deletedKeys(vault, emptyList()))
        assertEquals(ALL_GONE, vaultKeyBadge(vault, emptyList()))
        assertEquals(
            listOf("ไม่มีกุญแจในเครื่อง · 3a9f 21c4", "ไม่มีกุญแจในเครื่อง · 7f2c a91b", "ไม่มีกุญแจในเครื่อง · c04d 88e1"),
            vaultKeyRows(vault, keyring = emptyList(), wholeKeyring = emptyList()).map { it.line },
        )
    }

    @Test
    fun nothingDeletedMeansNoBadgeAndNoDeletedRow() {
        val whole = listOf(phone, jade, trezor)
        assertNull(vaultKeyBadge(vault, whole))
        assertEquals(emptySet(), deletedKeys(vault, whole))
        assertEquals(listOf("mebit บนเครื่องนี้ · 3a9f 21c4", "Jade · 7f2c a91b", "Trezor Safe 7 · c04d 88e1"), vaultKeyRows(vault, whole, whole).map { it.line })
    }

    @Test
    fun aBookThatCannotBeJudgedClaimsNothing() {
        assertEquals(emptySet(), deletedKeys(vault, null))
        assertNull(vaultKeyBadge(vault, null))
        val rows = vaultKeyRows(vault, keyring = emptyList(), wholeKeyring = null)
        assertEquals(List(3) { UNKNOWN_KEY_SOURCE }, rows.map { it.line.substringBefore(" · ") })
    }

    @Test
    fun aCosignerKeyThatWasNeverInThisKeyringIsNeverCalledDeleted() {
        val withCosigner = vault.copy(keyIds = listOf(phone.id, "", trezor.id))
        val whole = listOf(phone, trezor)
        assertEquals(emptySet(), deletedKeys(withCosigner, whole))
        assertNull(vaultKeyBadge(withCosigner, whole))
        assertEquals("ไม่ทราบที่มา · 7f2c a91b", vaultKeyRows(withCosigner, whole, whole)[1].line)
    }

    @Test
    fun aDeletedKeyBesideNeverHereCosignersIsStillSaidAndTheOthersAreNot() {
        val mixed = vault.copy(keyIds = listOf(phone.id, "", trezor.id))
        val whole = listOf(phone)
        assertEquals(setOf(2), deletedKeys(mixed, whole))
        val rows = vaultKeyRows(mixed, whole, whole)
        assertEquals("ไม่ทราบที่มา · 7f2c a91b", rows[1].line)
        assertEquals("ไม่มีกุญแจในเครื่อง · c04d 88e1", rows[2].line)
        assertEquals(SOME_GONE, vaultKeyBadge(mixed, whole))
    }

    @Test
    fun onlyNeverHereCosignersAndNoKeyLeftClaimsNoDeletion() {
        val allForeign = vault.copy(keyIds = listOf("", "", ""))
        assertEquals(emptySet(), deletedKeys(allForeign, emptyList()))
        assertNull(vaultKeyBadge(allForeign, emptyList()))
    }

    @Test
    fun aWalletSavedBeforeKeyIdsWereKeptNeverClaimsADeletion() {
        val old = vault.copy(keyIds = emptyList())
        assertEquals(emptySet(), deletedKeys(old, emptyList()))
        assertNull(vaultKeyBadge(old, emptyList()))
        assertEquals(List(3) { UNKNOWN_KEY_SOURCE }, vaultKeyRows(old, emptyList(), emptyList()).map { it.line.substringBefore(" · ") })
    }

    @Test
    fun aBsmsThatCannotBeReadClaimsNothing() {
        val broken = vault.copy(bsms = "BSMS 1.0\nnot a descriptor")
        assertEquals(emptySet(), deletedKeys(broken, emptyList()))
        assertNull(vaultKeyBadge(broken, emptyList()))
        assertEquals(List(3) { UNKNOWN_KEY_SOURCE }, vaultKeyRows(broken, emptyList(), emptyList()).map { it.line.substringBefore(" · ") })
    }

    @Test
    fun aKeyImportedAgainUnderANewIdClearsTheDeletedState() {
        val before = listOf(phone, jade)
        assertEquals(SOME_GONE, vaultKeyBadge(vault, before))
        val after = before + trezor.copy(id = "key_77")
        assertEquals(emptySet(), deletedKeys(vault, after))
        assertNull(vaultKeyBadge(vault, after))
        assertEquals("Trezor Safe 7 · c04d 88e1", vaultKeyRows(vault, after, after)[2].line)
    }

    @Test
    fun aDeviceKeyAddedAgainUnderANewIdClearsItToo() {
        val gone = listOf(phone, trezor)
        assertEquals(setOf(1), deletedKeys(vault, gone))
        val back = gone + jade.copy(id = "key_5_7f2ca91b")
        assertEquals(emptySet(), deletedKeys(vault, back))
        assertNull(vaultKeyBadge(vault, back))
    }

    @Test
    fun aSavedKeyAtAnotherAccountDoesNotMakeAPhoneKeyDeletedWhileTheKeyIsStillThere() {
        val sameSeedOtherAccount = jade.copy(id = "key_9", fingerprint = phone.fingerprint, xpub = "tpub-other", label = "Jade บัญชีอื่น")
        val whole = listOf(phone, sameSeedOtherAccount, jade, trezor)
        assertEquals(emptySet(), deletedKeys(vault, whole), "the phone key is hidden from the Keyring list by the shared fingerprint, but it is here")
        assertNull(vaultKeyBadge(vault, whole))
    }

    @Test
    fun aSavedKeyAtAnotherAccountDoesNotKeepADeletedPhoneKeyAlive() {
        val sameSeedOtherAccount = jade.copy(id = "key_9", fingerprint = phone.fingerprint, xpub = "tpub-other", label = "Jade บัญชีอื่น")
        val whole = listOf(sameSeedOtherAccount, jade, trezor)
        assertEquals(setOf(0), deletedKeys(vault, whole), "the fingerprint matches, the xpub does not")
        assertEquals(SOME_GONE, vaultKeyBadge(vault, whole))
    }

    @Test
    fun theSendsScreensPassNoWholeKeyringAndSoNeverSayDeleted() {
        assertEquals(List(3) { UNKNOWN_KEY_SOURCE }, vaultKeyRows(vault, emptyList()).map { it.line.substringBefore(" · ") })
    }
}

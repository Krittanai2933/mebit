package com.mebit.app.feature.onboarding

import com.mebit.app.Why
import com.mebit.app.WriteResult
import com.mebit.app.data.FakeSecureStore
import com.mebit.app.data.OnboardingSession
import com.mebit.app.data.PUBLIC_WORDS_12
import com.mebit.app.data.SaveState
import com.mebit.app.data.SavedWallet
import com.mebit.ffi.signer.SoftwareAccountKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class NotSavedNoticeTest {
    @Test
    fun aSavedWalletWhoseLastWriteFailedIsToldItWillBeTriedAgain() {
        assertEquals("บันทึกสถานะล่าสุดไม่สำเร็จ จะลองใหม่เมื่อเปิดแอปอีกครั้ง", saveNoticeText(SaveState.Saved, null, lastSaveFailed = true))
        assertNull(saveNoticeText(SaveState.Saved, null, lastSaveFailed = false), "a saved wallet with nothing failed")
        assertNull(saveNoticeText(SaveState.Staged, null, lastSaveFailed = true), "a staged import has no copy to update")
        assertEquals(notSavedText(Why.TryLater), saveNoticeText(SaveState.NotSaved, Why.TryLater, lastSaveFailed = true), "an unsaved wallet keeps its own line")
    }

    @Test
    fun aPhoneWithNoScreenLockIsToldToSetOneAndOpenTheAppAgain() {
        assertEquals("ยังไม่ได้บันทึกกุญแจไว้ในเครื่อง · ตั้งรหัสล็อกหน้าจอ แล้วเปิดแอปอีกครั้ง", notSavedText(Why.NoScreenLock))
    }

    @Test
    fun aPhoneThatCannotSaveYetIsToldToWriteTheWordsDown() {
        assertEquals("เครื่องนี้ยังบันทึกกุญแจไว้ไม่ได้ · จด 24 คำไว้ให้ดี", notSavedText(Why.NotWired))
    }

    @Test
    fun aRefusedWalletNamesTheKeyAndSaysToTapAgainUnlessATapCannotHelp() {
        val again = "ยังสร้างไม่ได้ · บันทึกกุญแจ “มือถือของฉัน” ลงเครื่องไม่สำเร็จ กดสร้างอีกครั้งเพื่อลองใหม่"
        fun session(store: FakeSecureStore) =
            OnboardingSession(SavedWallet(store), restoreKey = { w, _, _, _ -> SoftwareAccountKey(w, "0a1b2c3d", "tpub", "m/48'/1'/0'/2'") }).also { it.restoreFromWords(PUBLIC_WORDS_12) }
        for (why in listOf(Why.TryLater, Why.Other)) assertEquals(again, keyNotKeptText(session(FakeSecureStore(write = WriteResult.Unavailable(why)))), "$why")
        for (why in listOf(Why.NoScreenLock, Why.NotWired)) {
            assertEquals(notSavedText(why), keyNotKeptText(session(FakeSecureStore(write = WriteResult.Unavailable(why)))), "$why")
        }

        val store = FakeSecureStore()
        val saved = session(store)
        assertEquals(again, keyNotKeptText(saved), "a saved key that owes nothing, refused because the store could not answer")
        store.write = WriteResult.Unavailable(Why.TryLater)
        saved.markBackupConfirmed()
        assertEquals(again, keyNotKeptText(saved), "a saved key that owes a save")
        store.write = null
        store.erase() // another instance deleted the key, so this one never writes again in this run
        saved.markBackupConfirmed()
        assertEquals(notSavedText(Why.Other), keyNotKeptText(saved), "no tap of this run can help")
        assertEquals(notSavedText(Why.Other), keyNotKeptText(session(FakeSecureStore(write = WriteResult.AlreadyExists))), "another key holds the place")
    }

    @Test
    fun aSaveThatFailedIsToldToWriteTheWordsDown() {
        for (why in listOf(Why.TryLater, Why.Other, null)) {
            assertEquals("บันทึกกุญแจไว้ในเครื่องไม่สำเร็จ · จด 24 คำไว้ให้ดี", notSavedText(why), "$why")
        }
    }
}

package com.mebit.app.data

import com.mebit.app.EraseResult
import com.mebit.app.Place
import com.mebit.app.ReadResult
import com.mebit.app.Why
import com.mebit.app.WriteResult
import com.mebit.ffi.signer.WalletKind
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** How long the name of a phone key lives: as long as the key, under every fingerprint its first setup gives it, and no longer. */
class PhoneKeyNameTest {
    private val first = NameTarget.PhoneKey(Place.FIRST)
    private val second = NameTarget.PhoneKey(Place.parse(2)!!)
    private val third = NameTarget.PhoneKey(Place.parse(3)!!)

    @Test
    fun theNameSurvivesEveryPassphraseChangeOfFirstSetup(): Unit = runBlocking {
        val phone = NamedPhone()
        val app = phone.open()
        val session = app.createKey(wordsOfKey(1)).session
        assertEquals(NameSave.Saved, app.names.rename(first, "กุญแจแม่"))
        val fingerprints = mutableSetOf(session.fingerprint)
        for (passphrase in listOf("one", "two", "", "three")) {
            session.changeNewKeyPassphrase(passphrase)
            app.book.sync()
            fingerprints += session.fingerprint
            assertEquals("กุญแจแม่", app.names.of(first), "after \"$passphrase\"")
            assertEquals("กุญแจแม่", phone.open().names.of(first), "after \"$passphrase\", the next launch")
        }
        assertEquals(4, fingerprints.size, "each passphrase makes another key, or this proves nothing")
    }

    @Test
    fun aNameGivenUnderAPassphraseSurvivesItsRemoval(): Unit = runBlocking {
        val phone = NamedPhone()
        val app = phone.open()
        val session = app.createKey(wordsOfKey(1)).session
        session.changeNewKeyPassphrase("one")
        app.book.sync()
        assertEquals(NameSave.Saved, app.names.rename(first, "กุญแจแม่"))
        session.changeNewKeyPassphrase("")
        app.book.sync()
        assertEquals("กุญแจแม่", app.names.of(first))
        assertEquals("กุญแจแม่", phone.open().names.of(first))
    }

    @Test
    fun theNameGivenInSetupStaysAtItsEnd(): Unit = runBlocking {
        for (passphrase in listOf("", "one")) for (nameFirst in listOf(true, false)) {
            val phone = NamedPhone()
            val app = phone.open()
            val session = app.createKey(wordsOfKey(1)).session
            if (nameFirst) assertEquals(NameSave.Saved, app.names.rename(first, "กุญแจแม่"))
            session.changeNewKeyPassphrase(passphrase)
            app.book.sync()
            if (!nameFirst) assertEquals(NameSave.Saved, app.names.rename(first, "กุญแจแม่"))
            app.names.settlePhoneKey(first.place, isNew = false)
            assertEquals("กุญแจแม่", app.names.of(first), "\"$passphrase\", named first: $nameFirst")
            assertEquals("กุญแจแม่", phone.open().names.of(first), "\"$passphrase\", named first: $nameFirst, the next launch")
        }
    }

    @Test
    fun theEndOfSetupGivesAFreeNameWhenItCouldNotBeSavedAtTheStart(): Unit = runBlocking {
        val phone = NamedPhone()
        val app = phone.open()
        app.addDeviceKey(WalletKind.JADE, "aaaa0001", "มือถือของฉัน")
        phone.book.failWrite = true
        app.createKey(wordsOfKey(1))
        phone.book.failWrite = false
        app.names.settlePhoneKey(first.place, isNew = false)
        assertEquals(listOf("มือถือ 11", "มือถือของฉัน"), phone.open().keyNames())
    }

    @Test
    fun aNewKeyOfTheSameWordsNeverTakesTheOldNameUnderAnyPassphrase(): Unit = runBlocking {
        for (passphrase in listOf("", "one")) {
            val phone = NamedPhone()
            val app = phone.open()
            app.importKey(1)
            val session = app.createKey(wordsOfKey(2)).session
            session.changeNewKeyPassphrase("one")
            app.book.sync()
            app.names.rename(second, "กุญแจพ่อ")
            phone.book.failWrite = true
            assertEquals(KeyRemoval.Removed, app.wallets.removeKey(app.wallets.at(second.place), app.book, ownerCheck = { true }))
            phone.book.failWrite = false
            assertEquals(second, app.importKey(2, passphrase))
            assertEquals(listOf("มือถือของฉัน", "มือถือ 2"), app.keyNames(), "\"$passphrase\"")
            assertFalse("กุญแจพ่อ" in phone.book.text)
        }
    }

    @Test
    fun theNameStaysWhenThePassphraseCouldNotBeSaved(): Unit = runBlocking {
        for (renamedAfter in listOf(false, true)) {
            val phone = NamedPhone()
            val app = phone.open()
            val session = app.createKey(wordsOfKey(1)).session
            if (!renamedAfter) app.names.rename(first, "กุญแจแม่")
            val store = phone.shelf.places.getValue(Place.FIRST)
            store.write = WriteResult.Unavailable(Why.Other)
            session.changeNewKeyPassphrase("one")
            app.book.sync()
            if (renamedAfter) assertEquals(NameSave.Saved, app.names.rename(first, "กุญแจแม่"))
            assertEquals("กุญแจแม่", app.names.of(first), "renamed after: $renamedAfter")
            assertEquals("กุญแจแม่", phone.open().names.of(first), "the phone still holds the key without the passphrase, renamed after: $renamedAfter")
            store.write = null
            session.flushPendingSave()
            app.book.sync()
            assertEquals("กุญแจแม่", phone.open().names.of(first), "and once the passphrase is saved, renamed after: $renamedAfter")
        }
    }

    @Test
    fun aKeyDeletedAndImportedAgainGetsItsAutomaticName(): Unit = runBlocking {
        val phone = NamedPhone()
        val app = phone.open()
        app.importKey(1)
        app.importKey(2)
        assertEquals(NameSave.Saved, app.names.rename(first, "กุญแจแม่"))
        assertEquals(NameSave.Saved, app.names.rename(second, "กุญแจพ่อ"))
        assertEquals(KeyRemoval.Removed, app.wallets.removeKey(app.wallets.at(second.place), app.book, ownerCheck = { true }))
        assertEquals(listOf("กุญแจแม่"), app.keyNames())
        assertEquals(second, app.importKey(2))
        assertEquals(listOf("กุญแจแม่", "มือถือ 2"), app.keyNames())
        assertEquals(listOf("กุญแจแม่", "มือถือ 2"), phone.open().keyNames())
    }

    @Test
    fun theNameOfADeletedKeyIsFreeForAnotherKey(): Unit = runBlocking {
        val app = NamedPhone().open()
        app.importKey(1)
        app.importKey(2)
        app.names.rename(second, "กุญแจพ่อ")
        assertEquals(NameSave.Taken, app.names.rename(first, "กุญแจพ่อ"))
        assertEquals(KeyRemoval.Removed, app.wallets.removeKey(app.wallets.at(second.place), app.book, ownerCheck = { true }))
        assertEquals(NameSave.Saved, app.names.rename(first, "กุญแจพ่อ"))
    }

    @Test
    fun aNewKeyAtAFreedPlaceNeverTakesTheOldNameEvenWhenItCouldNotBeDropped(): Unit = runBlocking {
        for (recoversBeforeTheNewKey in listOf(true, false)) {
            val phone = NamedPhone()
            val app = phone.open()
            app.importKey(1)
            app.importKey(2)
            assertEquals(NameSave.Saved, app.names.rename(second, "กุญแจพ่อ"))
            phone.book.failWrite = true
            assertEquals(KeyRemoval.Removed, app.wallets.removeKey(app.wallets.at(second.place), app.book, ownerCheck = { true }), "the book's write failed, the key is gone all the same")
            assertEquals(listOf("มือถือของฉัน"), app.keyNames())
            if (recoversBeforeTheNewKey) phone.book.failWrite = false
            assertEquals(second, app.importKey(3))
            phone.book.failWrite = false
            assertEquals("มือถือ 2", app.names.of(second), "recovers before: $recoversBeforeTheNewKey")
            assertEquals("มือถือ 2", phone.open().names.of(second), "the next launch, recovers before: $recoversBeforeTheNewKey")
            assertEquals(NameSave.Saved, app.names.rename(first, "กุญแจพ่อ"), "and no key has the old name")
        }
    }

    @Test
    fun aNewKeyThatLaterStopsOpeningIsNotNamedAsTheKeyBeforeItAtItsPlace(): Unit = runBlocking {
        val phone = NamedPhone()
        val app = phone.open()
        app.importKey(1)
        app.importKey(2)
        app.names.rename(second, "กุญแจพ่อ")
        phone.book.failWrite = true
        assertEquals(KeyRemoval.Removed, app.wallets.removeKey(app.wallets.at(second.place), app.book, ownerCheck = { true }))
        phone.book.failWrite = false
        app.importKey(3)
        phone.shelf.places.getValue(second.place).read = ReadResult.Unreadable
        assertEquals(listOf("มือถือ 2"), phone.open().wallets.brokenKeys.map { it.name })
    }

    @Test
    fun theSameWordsImportedAfterADropThatFailedGetTheAutomaticNameAndNeverAnotherKeysName(): Unit = runBlocking {
        val phone = NamedPhone()
        val app = phone.open()
        app.importKey(1)
        app.importKey(2)
        app.names.rename(second, "กุญแจพ่อ")
        phone.book.failWrite = true
        assertEquals(KeyRemoval.Removed, app.wallets.removeKey(app.wallets.at(second.place), app.book, ownerCheck = { true }))
        phone.book.failWrite = false
        assertEquals(NameSave.Saved, app.names.rename(first, "กุญแจพ่อ"), "no key on the phone has the name")
        assertEquals(second, app.importKey(2))
        assertEquals(listOf("กุญแจพ่อ", "มือถือ 2"), app.keyNames())
        assertEquals(listOf("กุญแจพ่อ", "มือถือ 2"), phone.open().keyNames())
    }

    @Test
    fun aDeleteThatDidNotHappenKeepsTheName(): Unit = runBlocking {
        val phone = NamedPhone()
        val app = phone.open()
        app.importKey(1)
        app.importKey(2)
        assertEquals(NameSave.Saved, app.names.rename(second, "กุญแจพ่อ"))
        val w = app.wallets.at(second.place)

        assertEquals(KeyRemoval.Refused, app.wallets.removeKey(w, app.book, ownerCheck = { false }))
        assertEquals("กุญแจพ่อ", app.names.of(second), "the owner check was refused")

        val store = phone.shelf.places.getValue(second.place)
        store.erase = failedErase(Why.Other)
        assertEquals(KeyRemoval.NotErased, app.wallets.removeKey(w, app.book, ownerCheck = { true }))
        assertEquals("กุญแจพ่อ", app.names.of(second), "the erase failed")
        assertEquals("กุญแจพ่อ", phone.open().names.of(second), "the next launch")

        store.erase = EraseResult.Erased
        assertEquals(KeyRemoval.Removed, app.wallets.removeKey(w, app.book, ownerCheck = { true }))
    }

    @Test
    fun deletingOneKeyKeepsTheNamesOfTheOthersAndOfTheLastOneAfterItOwnsTheBook(): Unit = runBlocking {
        val phone = NamedPhone()
        val app = phone.open()
        (1..3).forEach { app.importKey(it) }
        for ((target, name) in listOf(first to "กุญแจแม่", second to "กุญแจพ่อ", third to "กุญแจยาย")) assertEquals(NameSave.Saved, app.names.rename(target, name))
        assertEquals(KeyRemoval.Removed, app.wallets.removeKey(app.wallets.at(first.place), app.book, ownerCheck = { true }))
        assertEquals(listOf("กุญแจพ่อ", "กุญแจยาย"), app.keyNames())
        assertEquals(listOf("กุญแจพ่อ", "กุญแจยาย"), phone.open().keyNames())
    }

    @Test
    fun aKeyThatCanNeverOpenShowsTheNameItWasGivenAndLosesItWhenRemoved(): Unit = runBlocking {
        for (bad in listOf(ReadResult.Unreadable, ReadResult.KeyGone)) {
            val phone = NamedPhone()
            phone.open().apply {
                (1..3).forEach { importKey(it) }
                assertEquals(NameSave.Saved, names.rename(second, "กุญแจพ่อ"))
            }
            for (key in listOf(second, third)) phone.shelf.places.getValue(key.place).read = bad
            val app = phone.open()
            assertEquals(listOf("กุญแจพ่อ", "มือถือ 3"), app.wallets.brokenKeys.map { it.name }, "the Keyring's broken cards and their delete sheets")
            assertEquals("เปิด กุญแจพ่อ, มือถือ 3 ไม่ได้แล้ว · ดูที่คลังกุญแจ", unopenedNotice(app.wallets.unopened, app.wallets::unopenedName))

            assertEquals(KeyRemoval.Refused, app.wallets.removeBrokenKey(second.place, app.book) { false })
            assertEquals("กุญแจพ่อ", app.wallets.brokenKeys.first().name)
            assertEquals(KeyRemoval.Removed, app.wallets.removeBrokenKey(second.place, app.book) { true })
            assertEquals(listOf("มือถือ 3"), app.wallets.brokenKeys.map { it.name })
            assertFalse("กุญแจพ่อ" in phone.book.text, "the name went with the key")
            assertEquals(second, app.importKey(2), "its 24 words again")
            assertEquals("มือถือ 2", app.names.of(second))
        }
    }

    @Test
    fun aBrokenKeyIsRemovedEvenWhenItsNameCannotBeDropped(): Unit = runBlocking {
        val phone = NamedPhone()
        phone.open().apply {
            (1..2).forEach { importKey(it) }
            names.rename(second, "กุญแจพ่อ")
        }
        phone.shelf.places.getValue(second.place).read = ReadResult.Unreadable
        val app = phone.open()
        assertEquals(KeyRemoval.Removed, app.wallets.removeBrokenKey(second.place, app.book) { phone.book.failWrite = true; true })
        assertTrue(app.wallets.brokenKeys.isEmpty())
        phone.book.failWrite = false
        app.importKey(3)
        assertEquals(listOf("มือถือของฉัน", "มือถือ 2"), app.keyNames())
        assertEquals(listOf("มือถือของฉัน", "มือถือ 2"), phone.open().keyNames())
    }

    @Test
    fun aKeyThatMayOpenLaterIsNamedAsTheUserNamedItAndComesBackWithTheName(): Unit = runBlocking {
        val phone = NamedPhone()
        phone.open().apply {
            (1..2).forEach { importKey(it) }
            names.rename(second, "กุญแจพ่อ")
        }
        val store = phone.shelf.places.getValue(second.place)
        store.read = ReadResult.Unavailable(Why.TryLater)
        val app = phone.open()
        assertEquals("เปิด กุญแจพ่อ ไม่ได้ในตอนนี้ กุญแจอื่นใช้ได้ตามปกติ", unopenedNotice(app.wallets.unopened, app.wallets::unopenedName))
        assertEquals(NameSave.Saved, app.names.rename(first, "กุญแจแม่"), "the others can still be named")
        store.read = null
        assertEquals(listOf("กุญแจแม่", "กุญแจพ่อ"), phone.open().keyNames())
    }

    @Test
    fun aForgottenPhoneForgetsItsNames(): Unit = runBlocking {
        val phone = NamedPhone()
        phone.open().apply {
            importKey(1)
            names.rename(first, "กุญแจแม่")
        }
        assertTrue(NamedApp(phone).wallets.forgetEvery())
        val app = phone.open()
        app.importKey(1)
        assertEquals(listOf("มือถือของฉัน"), app.keyNames())
    }
}

package com.mebit.app

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The store's copy counter lives in one process, so only this app's one process may write the wallet file. This pins the two
 * manifest facts that rests on: no element runs in another process, and MainActivity stays singleTask so the launcher cannot
 * stack a second one.
 */
class AndroidManifestTest {
    private val text: String by lazy {
        val here = File(System.getProperty("user.dir")).absoluteFile
        val manifest = generateSequence(here) { it.parentFile }.map { File(it, "androidApp/src/AndroidManifest.xml") }.firstOrNull { it.isFile }
        assertNotNull(manifest, "androidApp/src/AndroidManifest.xml above $here").readText()
    }

    private val main: String get() = Regex("<activity[^>]*>").findAll(text).single { ".MainActivity" in it.value }.value

    @Test
    fun theAppRunsInOneProcessAndMainActivityIsSingleTask() {
        assertFalse("android:process" in text, "an element sets android:process")
        assertTrue("android:launchMode=\"singleTask\"" in main, "MainActivity lost launchMode singleTask")
    }

    /** Every page makes room for the keyboard itself. With any other mode, or none, Android may slide the whole window up as well, over the clock. */
    @Test
    fun androidLeavesTheRoomForTheKeyboardToThePages() {
        val mode = Regex("""android:windowSoftInputMode="([^"]*)"""").find(main)?.groupValues?.get(1)
        assertEquals("adjustResize", mode, "MainActivity's windowSoftInputMode")
        assertEquals(1, Regex("windowSoftInputMode").findAll(text).count(), "no other element sets one")
    }
}

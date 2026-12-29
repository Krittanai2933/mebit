package com.mebit.app

import android.view.View
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.core.graphics.Insets
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import sun.misc.Unsafe
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * [WhenKeyboardRests] on a clock of the test's own, with a keyboard that moves as Android moves it: the frame runs first and the new height
 * comes after it. The host JVM has no window, so [Phone] puts the height where Compose keeps the one that the system reports.
 */
class KeyboardRestTest {
    @Test
    fun itRunsOnceTheKeyboardHasStoppedAndNotOnTheWay() = onAPhone { ran ->
        for (height in RISING) {
            frame(height)
            assertEquals(emptyList(), ran, "on the way, at $height")
        }
        rest()
        assertEquals(listOf(TOP), ran, "once it stopped")
        rest(frames = 120)
        assertEquals(listOf(TOP), ran, "a keyboard that stays runs nothing more")
    }

    @Test
    fun itRunsAgainForEachNewHeightItRestsAt() = onAPhone { ran ->
        // Google's keyboard has a row of its own over the letters that comes and goes, and it does so in one step.
        for (height in listOf(TOP, TOP - 96, TOP)) {
            frame(height)
            rest()
        }
        assertEquals(listOf(TOP, TOP - 96, TOP), ran)
    }

    @Test
    fun itRunsNothingForAKeyboardThatGoesDownAndRunsForTheNextOneUp() = onAPhone { ran ->
        rest()
        assertEquals(emptyList(), ran, "no keyboard yet")
        RISING.forEach { frame(it) }
        rest()
        ran.clear()
        for (height in RISING.reversed() + 0) frame(height)
        rest()
        assertEquals(emptyList(), ran, "down")
        RISING.forEach { frame(it) }
        rest()
        assertEquals(listOf(TOP), ran, "the same height again, after it was down")
    }

    @Test
    fun itRunsWhatThePageGaveItLast() = onAPhone { ran ->
        frame(RISING.first())
        page = "a new one"
        for (height in RISING.drop(1)) frame(height)
        assertEquals(emptyList(), ran, "a new one alone runs nothing")
        rest()
        assertEquals(listOf(TOP), ran)
        assertEquals("a new one", ranFor)
        page = "a third"
        rest()
        assertEquals(listOf(TOP), ran, "a new one alone runs nothing while the keyboard rests")
    }

    /** A scroll takes a while, and the place it goes to is wrong once the keyboard moves on. */
    @Test
    fun aNewHeightEndsTheRunBeforeIt() = onAPhone(hangs = true) { ran ->
        frame(TOP - 96)
        rest()
        frame(TOP)
        rest()
        assertEquals(listOf(TOP - 96, TOP), ran)
        assertEquals(1, ended, "the first run ended when the keyboard moved")
    }

    /** A whole page cannot be composed on this host, so the import page's own call is read from its source. */
    @Test
    fun theImportPageShowsItsRowAndListOnceTheKeyboardRests() {
        val here = File(checkNotNull(System.getProperty("user.dir"))).absoluteFile
        val page = generateSequence(here) { it.parentFile }.map { File(it, "shared/src/feature/onboarding/ImportSeedScreen.kt") }.firstOrNull { it.isFile }
        val grid = assertNotNull(page, "ImportSeedScreen.kt above $here").readText().substringAfter("\nprivate fun SeedGrid(", "").substringBefore("\n}\n")
        val given = Regex("""(?m)^ {4}WhenKeyboardRests\((\w+)\)$""").find(grid)?.groupValues?.get(1)
        assertNotNull(given, "SeedGrid calls WhenKeyboardRests")
        assertTrue(Regex("""val $given: suspend \(\) -> Unit = \{[^}]*\n( {8}.*\n)* {12}reveal\.bringIntoView\(""").containsMatchIn(grid), "$given brings the row into view")
    }

    private fun onAPhone(hangs: Boolean = false, check: suspend Phone.(ran: MutableList<Int>) -> Unit): Unit = runBlocking {
        val clock = BroadcastFrameClock()
        withContext(clock) {
            val phone = Phone(clock, hangs)
            val recomposer = Recomposer(coroutineContext)
            val loop = launch(start = CoroutineStart.UNDISPATCHED) { recomposer.runRecomposeAndApplyChanges() }
            val composition = Composition(NoNodes(), recomposer)
            composition.setContent {
                CompositionLocalProvider(LocalView provides phone.view, LocalDensity provides Density(2f)) {
                    val said = phone.page
                    WhenKeyboardRests { phone.reveal(said) }
                }
            }
            withTimeout(20.seconds) { phone.check(phone.ran) }
            composition.dispose()
            recomposer.close()
            loop.join()
        }
    }

    private class Phone(private val clock: BroadcastFrameClock, private val hangs: Boolean) {
        val view: View = made(View::class.java)
        private val ime = Class.forName("$LAYOUT.AndroidWindowInsets").getConstructor(Int::class.java, String::class.java).newInstance(8, "ime") as WindowInsets
        private val report = ime.javaClass.methods.single { it.name.startsWith("setInsets") }
        private var height = 0
        private var now = 0L
        val ran = mutableListOf<Int>()
        var ended = 0
        var ranFor = ""

        /** What the page gives its lambda. A new value composes the page again. */
        var page by mutableStateOf("the first one")

        init {
            // The insets of the window that holds the view, with only the keyboard's. It counts as read by someone else already, so nothing here
            // asks the view for the real ones.
            val holder = Class.forName("$LAYOUT.WindowInsetsHolder")
            val insets = made(holder)
            holder.getDeclaredField("ime").apply { isAccessible = true }.set(insets, ime)
            holder.getDeclaredField("accessCount").apply { isAccessible = true }.setInt(insets, 1)
            @Suppress("UNCHECKED_CAST")
            (holder.getDeclaredField("viewMap").apply { isAccessible = true }.get(null) as MutableMap<View, Any>)[view] = insets
        }

        suspend fun reveal(said: String) {
            ran += height
            ranFor = said
            if (hangs) try { awaitCancellation() } finally { ended++ }
        }

        /** One frame of the screen, and then the keyboard at [to]. */
        suspend fun frame(to: Int = height) {
            now += 16_666_667
            clock.sendFrame(now)
            settle()
            height = to
            report.invoke(ime, Insets.of(0, 0, 0, to))
            settle()
        }

        suspend fun rest(frames: Int = 10) = repeat(frames) { frame() }

        private suspend fun settle() {
            Snapshot.sendApplyNotifications()
            repeat(10) { yield() }
        }

        /** An object of a class whose constructor the host JVM's android.jar only declares, or which wants a real window. */
        private fun <T : Any> made(type: Class<T>): T =
            type.cast(Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null).let { it as Unsafe }.allocateInstance(type))
    }

    private class NoNodes : AbstractApplier<Unit>(Unit) {
        override fun insertTopDown(index: Int, instance: Unit) = Unit
        override fun insertBottomUp(index: Int, instance: Unit) = Unit
        override fun remove(index: Int, count: Int) = Unit
        override fun move(from: Int, to: Int, count: Int) = Unit
        override fun onClear() = Unit
    }

    private companion object {
        const val LAYOUT = "androidx.compose.foundation.layout"
        const val TOP = 680

        /** The heights of one way up, a new one with every frame. */
        val RISING = listOf(12, 60, 140, 250, 370, 480, 570, 630, 665, TOP)
    }
}

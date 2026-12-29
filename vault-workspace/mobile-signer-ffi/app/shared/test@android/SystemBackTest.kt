package com.mebit.app

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.HostDefaultKey
import androidx.compose.runtime.HostDefaultProvider
import androidx.compose.runtime.LocalHostDefaultProvider
import androidx.compose.runtime.Recomposer
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.mebit.app.ui.components.LocalCovered
import java.io.File
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Where the phone's Back goes. A whole screen cannot be composed on this host, so the slip's own handler is read from its source. */
class SystemBackTest {
    @Test
    fun aScreenUnderABlockLeavesBackToTheBlockThoughItOpenedLast() {
        assertEquals("the screen", backTakenBy(covered = false))
        assertEquals("the block", backTakenBy(covered = true))
    }

    @Test
    fun everySlipTakesBackToWhereItsLinkHomeGoes() {
        val slip = File(appRoot(), "shared/src/feature/send/SentSlip.kt").readText()
        val body = slip.substringAfter("\nfun SentSlip(", "").substringAfter("\n) {\n", "").substringBefore("\n}\n")
        assertTrue(Regex("""(?m)^ {4}SystemBack\(onHome\)$""").containsMatchIn(body), "SentSlip runs SystemBack(onHome), whatever it draws")
    }

    /** Who takes one Back when a screen opens after the block's own handler, as the slip of a payment found under the App Lock does. */
    private fun backTakenBy(covered: Boolean): String {
        var taken = "nobody"
        val phone = Phone()
        val composition = Composition(NoTree(), Recomposer(EmptyCoroutineContext))
        composition.setContent {
            CompositionLocalProvider(LocalHostDefaultProvider provides NoHost, LocalLifecycleOwner provides phone, LocalOnBackPressedDispatcherOwner provides phone) {
                SystemBack { taken = "the block" }
                CompositionLocalProvider(LocalCovered provides covered) { SystemBack { taken = "the screen" } }
            }
        }
        phone.onBackPressedDispatcher.onBackPressed()
        composition.dispose()
        return taken
    }

    private class Phone : OnBackPressedDispatcherOwner {
        override val onBackPressedDispatcher = OnBackPressedDispatcher()
        override val lifecycle: Lifecycle = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
    }

    /** No view holds the composition, so [Phone] alone offers a Back. */
    private object NoHost : HostDefaultProvider {
        @Suppress("UNCHECKED_CAST")
        override fun <T> getHostDefault(key: HostDefaultKey<T>): T = null as T
    }

    private class NoTree : AbstractApplier<Unit>(Unit) {
        override fun insertTopDown(index: Int, instance: Unit) = Unit
        override fun insertBottomUp(index: Int, instance: Unit) = Unit
        override fun remove(index: Int, count: Int) = Unit
        override fun move(from: Int, to: Int, count: Int) = Unit
        override fun onClear() = Unit
    }

    private fun appRoot(): File {
        val here = File(checkNotNull(System.getProperty("user.dir"))).absoluteFile
        val app = generateSequence(here) { it.parentFile }.firstOrNull { File(it, "shared/src").isDirectory }
        return assertNotNull(app, "an app folder holding shared/src above $here")
    }
}

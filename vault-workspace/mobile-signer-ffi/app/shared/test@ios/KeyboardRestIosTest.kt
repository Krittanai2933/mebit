package com.mebit.app

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalPlatformWindowInsets
import androidx.compose.ui.platform.PlatformInsets
import androidx.compose.ui.platform.PlatformWindowInsets
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds

/** [WhenKeyboardRests] is Android's alone. Its Android side is in KeyboardRestTest. */
@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class KeyboardRestIosTest {
    private class Keyboard : PlatformWindowInsets {
        var height by mutableStateOf(0)
        override val ime: PlatformInsets = PlatformInsets(getBottom = { height })
    }

    @Test
    fun aKeyboardThatRestsRunsNothingOnAnIphone(): Unit = runBlocking {
        val keyboard = Keyboard()
        var seen = 0
        var ran = 0
        val scene = ImageComposeScene(393, 852, Density(1f), coroutineContext = coroutineContext.minusKey(Job)) {
            CompositionLocalProvider(LocalPlatformWindowInsets provides keyboard) {
                seen = WindowInsets.ime.getBottom(LocalDensity.current)
                WhenKeyboardRests { ran++ }
            }
        }
        var frame = 0L
        for (height in listOf(0, 90, 210, 300, 336) + List(10) { 336 } + listOf(291) + List(10) { 291 }) {
            keyboard.height = height
            scene.render(frame++ * 16_666_667)
            delay(16.milliseconds)
        }
        assertEquals(291, seen, "the page is told where the keyboard is")
        assertEquals(0, ran)
        scene.close()
    }
}

package com.mebit.app

import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocal
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.PlatformTextInputSession
import androidx.compose.ui.text.input.KeyboardType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.time.Duration.Companion.seconds

/** What [SecretField] asks of Android's keyboard. The numbers are the ones `adb shell dumpsys input_method` prints, so they are written out. */
class SecretFieldAndroidTest {
    @Test
    fun theTwoFlagsAreAddedAndNothingIsLost() {
        // The Next and the Done key, bare and with the no-fullscreen flag Compose sets.
        assertEquals(0x81000005.toInt(), secretImeOptions(0x5))
        assertEquals(0x81000006.toInt(), secretImeOptions(0x6))
        assertEquals(NEXT_TOLD, secretImeOptions(NEXT_OF_COMPOSE))
        assertEquals(DONE_TOLD, secretImeOptions(DONE_OF_COMPOSE))
        for (bit in 0..31) {
            val had = 1 shl bit
            assertEquals(had, secretImeOptions(had) and had, "bit $bit is lost")
        }
        assertEquals(NEXT_TOLD, secretImeOptions(NEXT_TOLD), "a second pass changes nothing")
    }

    /** The host JVM draws nothing, so this composes [SecretKeyboard] alone and calls the interceptor Compose would call for its field. */
    @Test
    fun aSecretFieldGetsAVisiblePasswordTypeAndBothFlagsOnTheRequestItMade(): Unit = runBlocking {
        val given = given(recompositions = 0).single()
        assertEquals(KeyboardType.PasswordVisible, given.type, "KeyboardType.Password would tag the field as a password for autofill")
        for ((had, told) in listOf(NEXT_OF_COMPOSE to NEXT_TOLD, DONE_OF_COMPOSE to DONE_TOLD)) {
            val connection = fake<InputConnection>()
            val request = object : PlatformTextInputMethodRequest {
                override fun createInputConnection(outAttributes: EditorInfo): InputConnection {
                    outAttributes.inputType = VISIBLE_PASSWORD
                    outAttributes.imeOptions = had
                    return connection
                }
            }
            val passedOn = CompletableDeferred<PlatformTextInputMethodRequest>()
            val phone = object : PlatformTextInputSession {
                override val view: View get() = error("the interceptor needs no view")
                override suspend fun startInputMethod(request: PlatformTextInputMethodRequest): Nothing {
                    passedOn.complete(request)
                    awaitCancellation()
                }
            }
            val session = launch(start = CoroutineStart.UNDISPATCHED) { given.interceptor.interceptStartInputMethod(request, phone) }
            val info = EditorInfo()
            assertSame(connection, withTimeout(5.seconds) { passedOn.await() }.createInputConnection(info), "the keys reach the field that asked")
            assertEquals(VISIBLE_PASSWORD, info.inputType, "the type stays as Compose set it")
            assertEquals(told, info.imeOptions, "the keyboard is told 0x${info.imeOptions.toUInt().toString(16)}")
            session.cancelAndJoin()
        }
    }

    @Test
    fun aRecompositionKeepsTheInterceptorBecauseANewOneRestartsTheKeyboard(): Unit = runBlocking {
        val given = given(recompositions = 3)
        assertEquals(4, given.size, "the field was composed again each time")
        for (later in given) assertSame(given.first().interceptor, later.interceptor)
        assertEquals(setOf(KeyboardType.PasswordVisible), given.map { it.type }.toSet())
    }

    private class Given(val type: KeyboardType, val interceptor: PlatformTextInputInterceptor)

    /** What [SecretKeyboard] gave its field in the first composition and in each of [recompositions]. */
    private suspend fun given(recompositions: Int): List<Given> {
        val given = mutableListOf<Given>()
        val clock = BroadcastFrameClock()
        withContext(clock) {
            val recomposer = Recomposer(coroutineContext)
            val loop = launch(start = CoroutineStart.UNDISPATCHED) { recomposer.runRecomposeAndApplyChanges() }
            var pass by mutableStateOf(0)
            // A field of its own for each pass, because Compose skips SecretKeyboard while the one it is given stays the same.
            val fields = List<@Composable (KeyboardType) -> Unit>(recompositions + 1) { made ->
                { type ->
                    check(made <= recompositions)
                    given += Given(type, interceptorOf(currentComposer.currentCompositionLocalMap[ChainOfInterceptors]))
                }
            }
            val composition = Composition(NoNodes(), recomposer)
            composition.setContent { SecretKeyboard(fields[pass]) }
            repeat(recompositions) {
                pass++
                Snapshot.sendApplyNotifications()
                withTimeout(5.seconds) {
                    while (given.size < it + 2) {
                        clock.sendFrame(System.nanoTime())
                        yield()
                    }
                }
            }
            composition.dispose()
            recomposer.close()
            loop.join()
        }
        return given
    }

    private class NoNodes : AbstractApplier<Unit>(Unit) {
        override fun insertTopDown(index: Int, instance: Unit) = Unit
        override fun insertBottomUp(index: Int, instance: Unit) = Unit
        override fun remove(index: Int, count: Int) = Unit
        override fun move(from: Int, to: Int, count: Int) = Unit
        override fun onClear() = Unit
    }

    private companion object {
        const val NEXT_OF_COMPOSE = 0x02000005
        const val DONE_OF_COMPOSE = 0x02000006
        const val NEXT_TOLD = 0x83000005.toInt()
        const val DONE_TOLD = 0x83000006.toInt()
        const val VISIBLE_PASSWORD = 0x91

        /** Where Compose keeps what InterceptPlatformTextInput was given. It is private, and nothing public tells a test. */
        val ChainOfInterceptors: CompositionLocal<*> =
            Class.forName("androidx.compose.ui.platform.PlatformTextInputModifierNodeKt")
                .getDeclaredField("LocalChainedPlatformTextInputInterceptor").apply { isAccessible = true }.get(null) as CompositionLocal<*>

        fun interceptorOf(chain: Any?): PlatformTextInputInterceptor {
            assertNotNull(chain, "SecretKeyboard draws its field inside InterceptPlatformTextInput")
            val read = chain.javaClass.declaredMethods.single { it.returnType == PlatformTextInputInterceptor::class.java && it.parameterCount == 0 }
            return read.apply { isAccessible = true }.invoke(chain) as PlatformTextInputInterceptor
        }

        inline fun <reified T> fake(): T = Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { proxy, method, args ->
            when (method.name) {
                "equals" -> proxy === args[0]
                "hashCode" -> 0
                "toString" -> "a fake"
                else -> error("nothing calls ${method.name}")
            }
        } as T
    }
}

@file:OptIn(ExperimentalForeignApi::class)

package com.mebit.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertTrue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.interpretObjCPointer
import kotlinx.cinterop.objcPtr
import platform.UIKit.UIViewController

/** The open sheet with real UIKit controllers. UIKit hands a delegate the presented controller in a new Kotlin wrapper, as [rewrapped] does. */
class OpenSheetIosTest {
    private val controller = UIViewController()
    private val fromCallback = rewrapped(controller)
    private val closed = mutableListOf<UIViewController>()
    private var cancels = 0
    private val slot = OpenSheet<UIViewController>().apply { opened(controller) { cancels++ } }

    private fun rewrapped(controller: UIViewController): UIViewController {
        val second = interpretObjCPointer<UIViewController>(controller.objcPtr())
        assertNotSame(controller, second, "the test needs two wrappers of one controller")
        return second
    }

    @Test
    fun theAnswerCountsOnceWhenTheCallbackBringsANewWrapper() {
        assertTrue(slot.answered(fromCallback), "the user's answer was dropped")
        assertFalse(slot.answered(fromCallback))
        slot.cover { closed += it }
        assertEquals(0, closed.size)
        assertEquals(0, cancels)
    }

    @Test
    fun aCoverClosesTheControllerOnceAndItsLateCallbackIsDropped() {
        slot.cover { closed += it }
        slot.cover { closed += it }
        assertEquals(listOf(controller), closed)
        assertEquals(1, cancels)
        assertFalse(slot.answered(fromCallback))
    }

    @Test
    fun anotherControllerIsRefusedAndTheOpenOneCanStillAnswer() {
        assertFalse(slot.answered(UIViewController()))
        assertTrue(slot.answered(fromCallback), "the user's answer was dropped")
    }
}

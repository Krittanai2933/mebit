package com.mebit.app.data

import kotlin.test.Test

/** [NoOrderPaysTwiceTest] over the longer orders, which are too many for a simulator. */
class NoOrderOfThreePaysTwiceTest {
    @Test
    fun noOrderOfThreeStepsPaysTwiceOrLocksTheWallet() = NoOrderPaysTwiceTest().everyOrder(3)
}

package com.mebit.app.ui.components

import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos

/**
 * Scrolls a page to what a tap came to: the line, banner or card at one of the places given. Only a tap calls it, once it ended, so a page
 * stays where it is as it opens and while a read of the chain changes it. An answer that is in view already moves nothing.
 */
internal class AnswerScroll(private val touch: FieldTouch?) {
    /**
     * Shows each of [places] that has something on it, the last one last, because that one stays in view when they do not all fit. Nothing
     * moves for a user who went on to a text field while the tap ran, because the field would leave the page under their fingers.
     */
    suspend fun show(vararg places: BringIntoViewRequester) {
        // The first frame draws the answer, and the second begins once it has its place on the page.
        repeat(2) { withFrameNanos { } }
        if (touch?.onField == true) return
        places.forEach { it.bringIntoView() }
    }
}

@Composable
internal fun rememberAnswerScroll(): AnswerScroll {
    val touch = LocalFieldTouch.current
    return remember(touch) { AnswerScroll(touch) }
}

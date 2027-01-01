package com.mebit.app

import androidx.compose.foundation.ComposeFoundationFlags
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuComponent
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuItem
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuKeys
import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.Composition
import androidx.compose.runtime.Recomposer
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyInputModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.SemanticsModifierNode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.copyText
import androidx.compose.ui.semantics.cutText
import androidx.compose.ui.semantics.pasteText
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * What keeps the passphrase off Android's clipboard, taken from the modifier that its field gets, because the host JVM draws no field.
 * PassphraseClipboardIosTest runs the same modifier on the page.
 */
class KeptFromClipboardAndroidTest {
    private val kept: Modifier = run {
        var given: Modifier? = null
        val composition = Composition(NoTree(), Recomposer(EmptyCoroutineContext))
        composition.setContent { KeptFromClipboard { given = it } }
        composition.dispose()
        assertNotNull(given, "the field is drawn")
    }

    private val nodes: List<Modifier.Node> = kept.foldIn(emptyList()) { all, part -> if (part is ModifierNodeElement<*>) all + part.create() else all }

    /** Compose has an older menu too, which asks no filter. */
    @OptIn(ExperimentalFoundationApi::class)
    @Test
    fun theMenuThatAsksTheFilterIsTheOneAndroidShows() =
        assertTrue(ComposeFoundationFlags.isNewContextMenuEnabled, "with the older menu, copy and cut must also go from LocalTextToolbar, as on iOS")

    @Test
    fun theMenuKeepsPasteSelectAllAndAutofillAndLosesTheRest() {
        // The filter's class is private to Compose.
        val filters = nodes.filter { it.javaClass.simpleName == "FilterTextContextMenuDataComponentsNode" }.map {
            @Suppress("UNCHECKED_CAST")
            it.javaClass.getMethod("getFilter").apply { isAccessible = true }.invoke(it) as (TextContextMenuComponent) -> Boolean
        }
        assertTrue(filters.isNotEmpty(), "the field filters its menu, or Compose names its filter otherwise: ${nodes.map { it.javaClass.name }}")
        val translator = Class.forName("androidx.compose.foundation.text.contextmenu.data.ProcessTextKey").getConstructor(Int::class.java).newInstance(0)
        val menu = mapOf(
            "cut" to TextContextMenuKeys.CutKey,
            "copy" to TextContextMenuKeys.CopyKey,
            "paste" to TextContextMenuKeys.PasteKey,
            "select all" to TextContextMenuKeys.SelectAllKey,
            "autofill" to TextContextMenuKeys.AutofillKey,
            "a translator" to translator,
            "an item of a later Compose" to Any(),
        )
        val stays = menu.filterValues { key -> filters.all { it(TextContextMenuItem(key, label = "", onClick = {})) } }.keys
        assertEquals(setOf("paste", "select all", "autofill"), stays)
    }

    /** Compose's own table says which keys copy and cut a field. The field must see neither, and each key that does something else. */
    @Test
    fun theFieldNeverSeesAKeyThatComposeCopiesOrCutsOnAndSeesEveryOther() {
        val table = Class.forName("androidx.compose.foundation.text.KeyMapping_androidKt").getMethod("getPlatformDefaultKeyMapping").invoke(null)
        val map = Class.forName("androidx.compose.foundation.text.KeyMapping").methods.single { it.returnType.simpleName == "KeyCommand" }
        val inputs = nodes.filterIsInstance<KeyInputModifierNode>()
        assertTrue(inputs.isNotEmpty(), "the field's keys pass through the modifier")
        val seen = mutableMapOf<String, MutableSet<Boolean>>()
        val wrong = mutableListOf<String>()
        for (code in 0..400) for (held in 0 until 16) {
            val event = android.view.KeyEvent(code, ctrl = held and 1 != 0, alt = held and 2 != 0, shift = held and 4 != 0, meta = held and 8 != 0)
            val does = map.invoke(table, event)?.toString() ?: continue
            val taken = inputs.any { it.onPreKeyEvent(KeyEvent(event)) }
            seen.getOrPut(does) { mutableSetOf() } += taken
            if (taken != (does == "COPY" || does == "CUT")) wrong += "$does by key $code with held $held"
        }
        assertEquals(emptyList(), wrong)
        for (does in listOf("COPY", "CUT", "PASTE", "SELECT_ALL", "LEFT_CHAR", "SELECT_LEFT_CHAR", "UNDO")) assertTrue(does in seen, "Compose has a key for $does")
        // Ctrl+Alt is the AltGr of some keyboards and types a letter.
        for (code in listOf(31, 52)) assertEquals(false, inputs.any { it.onPreKeyEvent(KeyEvent(android.view.KeyEvent(code, ctrl = true, alt = true, shift = false, meta = false))) })
    }

    /** The two come from the field itself, while text is selected and drawn in letters, before the modifier's own part runs. */
    @Test
    fun aScreenReadersCopyAndCutSayThatNothingWasDoneAndItsPasteStays() {
        var did = ""
        val field = SemanticsConfiguration().apply {
            copyText { did += "copied"; true }
            cutText { did += "cut"; true }
            pasteText { did += "pasted"; true }
        }
        fun SemanticsConfiguration.throughTheModifier() = apply { for (node in nodes.filterIsInstance<SemanticsModifierNode>()) with(node) { applySemantics() } }
        field.throughTheModifier()
        for (key in listOf(SemanticsActions.CopyText, SemanticsActions.CutText)) assertEquals(false, field[key].action?.invoke(), key.name)
        assertEquals(true, field[SemanticsActions.PasteText].action?.invoke())
        assertEquals("pasted", did)

        val nothingSelected = SemanticsConfiguration().throughTheModifier()
        assertEquals(emptyList(), listOf(SemanticsActions.CopyText, SemanticsActions.CutText).filter { it in nothingSelected }.map { it.name }, "a field with nothing selected offers neither")
    }

    private class NoTree : AbstractApplier<Unit>(Unit) {
        override fun insertTopDown(index: Int, instance: Unit) = Unit
        override fun insertBottomUp(index: Int, instance: Unit) = Unit
        override fun remove(index: Int, count: Int) = Unit
        override fun move(from: Int, to: Int, count: Int) = Unit
        override fun onClear() = Unit
    }
}

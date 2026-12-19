package com.mebit.app

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import com.mebit.app.data.cutName
import com.mebit.app.data.isMark

/** Hands text or a PNG image to the system share sheet. Get one from [rememberSharer]. */
interface Sharer {
    /** Opens the share sheet with [text] as plain text. */
    fun text(text: String)

    /**
     * Opens the share sheet with [png], the bytes of a PNG such as [encodePng] returns.
     * Android shares it as the file `safeShareName(name).png`. iOS shares it as an image, so that Save Image can put
     * it in Photos, and the app that receives it picks its own name.
     */
    fun image(png: ByteArray, name: String)
}

/** The system share sheet. Composable because Android reaches a Context only through [androidx.compose.ui.platform.LocalContext]. */
@Composable
expect fun rememberSharer(): Sharer

/** How one save dialog or share sheet ended. */
sealed interface ExportOutcome {
    /** Saved, or handed to the share sheet (Android's chooser never says whether the user picked a target, so it counts as handed over). */
    data object Done : ExportOutcome

    /** The user closed the dialog or sheet without choosing. The screen says nothing. */
    data object Cancelled : ExportOutcome

    /** The file could not be written or the system UI could not open. [reason] is for logs, and the screen shows its own line. */
    data class Failed(val reason: String) : ExportOutcome
}

/** Pure. The one rule both platforms map their answer through: an error wins, then a choice is Done and no choice is Cancelled. */
internal fun exportOutcome(chose: Boolean, error: String?): ExportOutcome = when {
    error != null -> ExportOutcome.Failed(error)
    chose -> ExportOutcome.Done
    else -> ExportOutcome.Cancelled
}

/** Saves or shares one small text file through the system UI. Get one from [rememberTextFileExport]. */
interface TextFileExport {
    /** The system save dialog for a file [name] holding [text]. */
    fun save(name: String, text: String)

    /** The share sheet with a file [name] holding [text]. */
    fun share(name: String, text: String)
}

/**
 * [onResult] runs on the main thread once per [TextFileExport.save] or [TextFileExport.share]. Composable because Android's save
 * dialog needs an activity-result launcher made in composition.
 */
@Composable
expect fun rememberTextFileExport(onResult: (ExportOutcome) -> Unit): TextFileExport

/** The largest file [TextFilePicker] reads, in bytes. A wallet file is a few hundred bytes. */
const val MAX_PICKED_BYTES = 64 * 1024

/** How one open-file dialog ended. */
sealed interface FilePick {
    /** [name] is the file's name as the system shows it, and [text] its UTF-8 content. */
    data class Picked(val name: String, val text: String) : FilePick

    /** The user closed the dialog without choosing. The screen says nothing. */
    data object Cancelled : FilePick

    /** The file was chosen and could not be read: over [MAX_PICKED_BYTES], not UTF-8, or unreadable. [reason] is for logs. */
    data class Refused(val reason: String) : FilePick
}

/** Opens one small text file through the system file picker. Get one from [rememberTextFilePicker]. */
interface TextFilePicker {
    fun pick()
}

/** [onResult] runs on the main thread once per [TextFilePicker.pick]. Composable because Android's picker needs an activity-result launcher made in composition. */
@Composable
expect fun rememberTextFilePicker(onResult: (FilePick) -> Unit): TextFilePicker

/** This bitmap as PNG bytes. Throws [IllegalStateException] when the platform encoder fails. */
expect fun ImageBitmap.encodePng(): ByteArray

/**
 * [name] as a safe file name: each character that is not a letter, a mark or a digit of some script, `.`, `_` or `-` becomes `_` and
 * takes its marks with it, a leading dot becomes `_` so the file is never hidden and never a `.` or `..` path piece, and the result
 * keeps at most 60 UTF-16 units, 180 bytes in UTF-8, cut where [cutName] cuts. Only an empty [name] gives `mebit-share`.
 */
internal fun safeShareName(name: String): String {
    // Whether the character the next mark sits on became `_`. An invisible joiner between them carries no mark itself.
    var baseReplaced = false
    return cutName(name, 60)
        // A surrogate pair, an emoji mostly, is one character and so one `_`.
        .filterIndexed { i, c -> !(c.isLowSurrogate() && i > 0 && name[i - 1].isHighSurrogate()) }
        .mapNotNull {
            when {
                it.isMark() -> it.takeUnless { baseReplaced }
                it.category == CharCategory.FORMAT -> '_'
                else -> {
                    baseReplaced = !it.isLetterOrDigit() && it !in "._-"
                    if (baseReplaced) '_' else it
                }
            }
        }
        .joinToString("")
        .replaceFirstChar { if (it == '.') '_' else it }
        .ifEmpty { "mebit-share" }
}

/** Pixels of page colour around a card in a shared picture, so the card's rounded corners show the page and not transparency. */
internal const val SHARE_MARGIN = 32

/** The shared picture's size in pixels for a card of size [card]. */
internal fun shareFrameSize(card: IntSize) = IntSize(card.width + 2 * SHARE_MARGIN, card.height + 2 * SHARE_MARGIN)

/** Fills the scope with [page] and draws [card] [SHARE_MARGIN] pixels in from the top left. */
internal fun DrawScope.drawShareFrame(page: Color, card: DrawScope.() -> Unit) {
    drawRect(page)
    translate(SHARE_MARGIN.toFloat(), SHARE_MARGIN.toFloat(), card)
}

/** Shares the card recorded in [card] as a PNG on [page], drawn through [frame]. Throws what [encodePng] and [image] throw. */
internal suspend fun Sharer.imageOfCard(card: GraphicsLayer, frame: GraphicsLayer, page: Color, name: String) {
    frame.record(density = Density(1f), layoutDirection = LayoutDirection.Ltr, size = shareFrameSize(card.size)) {
        drawShareFrame(page) { drawLayer(card) }
    }
    image(frame.toImageBitmap().encodePng(), name)
}

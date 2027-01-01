package android.view

/** Stands in for the phone's own class, which the host JVM's android.jar only declares: one key going down, with what is held beside it. */
class KeyEvent(val keyCode: Int, private val ctrl: Boolean, private val alt: Boolean, private val shift: Boolean, private val meta: Boolean) {
    val action: Int get() = 0 // ACTION_DOWN

    fun isCtrlPressed() = ctrl

    fun isAltPressed() = alt

    fun isShiftPressed() = shift

    fun isMetaPressed() = meta
}

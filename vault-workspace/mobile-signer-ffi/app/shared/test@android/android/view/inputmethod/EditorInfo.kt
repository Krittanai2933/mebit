package android.view.inputmethod

/** Stands in for the phone's own class, which the host JVM's android.jar only declares: it carries what a field tells the keyboard. */
class EditorInfo {
    @JvmField var inputType: Int = 0

    @JvmField var imeOptions: Int = 0
}

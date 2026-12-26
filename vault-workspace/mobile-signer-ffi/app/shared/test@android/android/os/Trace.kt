package android.os

/** Stands in for the phone's own class, which the host JVM's android.jar only declares: Compose marks each composition with it. */
object Trace {
    @JvmStatic
    fun isEnabled(): Boolean = false

    @JvmStatic
    fun beginSection(@Suppress("UNUSED_PARAMETER") sectionName: String) = Unit

    @JvmStatic
    fun endSection() = Unit
}

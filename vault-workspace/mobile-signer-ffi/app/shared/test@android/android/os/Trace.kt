package android.os

/** Stands in for the phone's own class, which the host JVM's android.jar only declares: Compose marks each composition with it, for a profiler. */
object Trace {
    @JvmStatic
    fun beginSection(@Suppress("UNUSED_PARAMETER") name: String) = Unit

    @JvmStatic
    fun endSection() = Unit
}

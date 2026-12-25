package android.util

import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Stands in for the phone's own class, which the host JVM's android.jar only declares: the new text goes to a second file that replaces the
 * first when the write finishes. [failStart] makes the next write fail before it began, as a full disk does.
 */
class AtomicFile(private val base: File) {
    private val fresh = File(base.path + ".new")

    fun getBaseFile(): File = base

    fun readFully(): ByteArray = base.readBytes()

    fun startWrite(): FileOutputStream {
        if (failStart) throw IOException("no space left")
        return FileOutputStream(fresh)
    }

    fun finishWrite(out: FileOutputStream) {
        out.close()
        fresh.renameTo(base)
    }

    fun failWrite(out: FileOutputStream) {
        out.close()
        fresh.delete()
    }

    fun delete() {
        base.delete()
        fresh.delete()
    }

    companion object {
        var failStart = false
    }
}

package app.margent.voicespike.voice

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants

/**
 * The write end of the pipe handed to the recognizer via EXTRA_AUDIO_SOURCE, made
 * non-blocking so the capture thread never stalls when the recognizer does not read.
 *
 * The pipe is shrunk to one page if the kernel allows it, so that "the recognizer has read"
 * becomes visible after ~128 ms of audio instead of the default 64 KiB (2 s).
 */
class PipeSink(private val writeEnd: ParcelFileDescriptor) {
    val capacityBytes: Int
    val capacityMeasured: Boolean

    init {
        val fd = writeEnd.fileDescriptor
        // Os.fcntlVoid is not public API; fcntlInt with an ignored argument does the same.
        val flags = Os.fcntlInt(fd, OsConstants.F_GETFL, 0)
        Os.fcntlInt(fd, OsConstants.F_SETFL, flags or OsConstants.O_NONBLOCK)
        runCatching { Os.fcntlInt(fd, F_SETPIPE_SZ, 4096) }
        val measured: Int? = runCatching { Os.fcntlInt(fd, F_GETPIPE_SZ, 0) }.getOrNull()?.takeIf { it > 0 }
        capacityBytes = measured ?: DEFAULT_PIPE_BYTES
        capacityMeasured = measured != null
    }

    /** Bytes written; 0 when the pipe is full; -1 when the reader has closed its end. */
    fun write(bytes: ByteArray, offset: Int, length: Int): Int = try {
        Os.write(writeEnd.fileDescriptor, bytes, offset, length)
    } catch (e: ErrnoException) {
        when (e.errno) {
            OsConstants.EAGAIN -> 0
            OsConstants.EPIPE -> -1
            else -> throw e
        }
    }

    fun close() {
        runCatching { writeEnd.close() }
    }

    private companion object {
        // Linux fcntl commands (F_LINUX_SPECIFIC_BASE + 7 / + 8); not exposed in OsConstants.
        const val F_SETPIPE_SZ = 1031
        const val F_GETPIPE_SZ = 1032
        const val DEFAULT_PIPE_BYTES = 65_536
    }
}

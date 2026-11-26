package app.margent.voicespike.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import android.util.Log
import app.margent.voicespike.pure.PcmQueue
import java.io.File

/**
 * Owns the microphone: AudioRecord (VOICE_RECOGNITION, 16 kHz mono PCM16) on its own thread,
 * teeing every buffer to the .m4a writer and to the current recognizer pipe
 * (SPEC.md → Speech recognition → Capture pipeline, steps 1–2).
 *
 * The pipe can be swapped while recording, for a recognizer restart during one hold.
 */
class AudioCapture(clipFile: File, private val pressAtMs: Long) {
    private val writer = AacFileWriter(clipFile)
    private val lock = Any()
    private var target: Target? = null
    @Volatile private var running = false
    private var thread: Thread? = null

    @Volatile var error: Throwable? = null
        private set

    class Target(val sink: PipeSink, val queue: PcmQueue)

    val clipDurationMs: Long get() = writer.durationMs

    fun newTarget(sink: PipeSink): Target {
        val queue = PcmQueue(
            maxPendingBytes = MAX_PENDING_MS * BYTES_PER_MS,
            pipeCapacityBytes = sink.capacityBytes,
        ) { SystemClock.elapsedRealtime() - pressAtMs }
        return Target(sink, queue)
    }

    /** Points the tee at [next] and returns the previous target, whose pipe the caller closes. */
    fun swapTarget(next: Target?): Target? = synchronized(lock) {
        val previous = target
        target = next
        previous
    }

    @SuppressLint("MissingPermission") // checked by the caller before a hold starts
    fun start() {
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBuf, CHUNK_BYTES * 4),
        )
        check(record.state == AudioRecord.STATE_INITIALIZED) { "AudioRecord failed to initialise" }
        running = true
        record.startRecording()
        thread = Thread({
            val buf = ByteArray(CHUNK_BYTES)
            try {
                while (running) {
                    val n = record.read(buf, 0, buf.size)
                    if (n <= 0) continue
                    writer.write(buf, n)
                    synchronized(lock) {
                        target?.let { t ->
                            t.queue.offer(buf, n)
                            t.queue.pump(t.sink::write)
                        }
                    }
                }
            } catch (t: Throwable) {
                Log.e(TAG, "capture failed", t)
                error = t
            } finally {
                runCatching { record.stop() }
                record.release()
            }
        }, "margent-capture").apply { start() }
    }

    /**
     * Stops recording, gives the current pipe up to [flushMs] to take what is still queued,
     * then closes it (end of audio for the recognizer) and finalises the clip. Blocking;
     * synchronised and idempotent, because closing the pipe can make the recognizer end the
     * session, and the session's own cleanup calls stop() again.
     */
    @Synchronized
    fun stop(flushMs: Long = 300) {
        running = false
        thread?.join(2_000)
        thread = null
        val last = swapTarget(null)
        if (last != null) {
            val deadline = SystemClock.elapsedRealtime() + flushMs
            while (last.queue.pendingBytes > 0 && !last.queue.readerClosed && SystemClock.elapsedRealtime() < deadline) {
                last.queue.pump(last.sink::write)
                if (last.queue.pendingBytes > 0) Thread.sleep(10)
            }
            last.sink.close()
        }
        runCatching { writer.finish() }.onFailure { Log.e(TAG, "finishing clip failed", it); error = error ?: it }
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val BYTES_PER_MS = 32
        private const val CHUNK_BYTES = 40 * BYTES_PER_MS // 40 ms
        private const val MAX_PENDING_MS = 10_000
        private const val TAG = "AudioCapture"
    }
}

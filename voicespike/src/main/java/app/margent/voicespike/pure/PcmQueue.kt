package app.margent.voicespike.pure

/**
 * Buffers PCM between the capture thread and a non-blocking pipe into the recognizer.
 *
 * Audio captured before the recognizer starts reading is kept (up to [maxPendingBytes]) so
 * that speech right after the press is not lost. Whole chunks are dropped oldest-first when
 * the limit is exceeded, never the partly written head, so 16-bit sample alignment survives.
 *
 * Read detection: the pipe holds at most [pipeCapacityBytes]. Once more than that has been
 * accepted, the reader must have consumed data; [firstDrainAtMs] records when that happened.
 *
 * Not thread-safe; callers synchronise.
 */
class PcmQueue(
    private val maxPendingBytes: Int,
    val pipeCapacityBytes: Int,
    private val clockMs: () -> Long,
) {
    private val pending = ArrayDeque<ByteArray>()
    private var headOffset = 0

    var pendingBytes: Int = 0
        private set
    var acceptedBytes: Long = 0
        private set
    var droppedBytes: Long = 0
        private set
    var firstDrainAtMs: Long? = null
        private set

    /** True once the sink reported that the reader end is gone. */
    var readerClosed: Boolean = false
        private set

    fun offer(chunk: ByteArray, length: Int = chunk.size) {
        if (length <= 0 || readerClosed) return
        pending.addLast(chunk.copyOf(length))
        pendingBytes += length
        while (pendingBytes > maxPendingBytes && pending.size > 1) {
            // Drop the oldest chunk that has not been started; the head may be half written.
            val victim = if (headOffset > 0) pending.removeAt(1) else pending.removeFirst()
            pendingBytes -= victim.size
            droppedBytes += victim.size
        }
    }

    /**
     * Writes as much pending data as [sink] accepts. The sink returns the number of bytes
     * written, 0 when the pipe is full, or a negative value when the reader has closed it.
     */
    fun pump(sink: (bytes: ByteArray, offset: Int, length: Int) -> Int) {
        while (pending.isNotEmpty() && !readerClosed) {
            val head = pending.first()
            val n = sink(head, headOffset, head.size - headOffset)
            if (n < 0) {
                readerClosed = true
                return
            }
            if (n == 0) return
            headOffset += n
            pendingBytes -= n
            acceptedBytes += n
            if (firstDrainAtMs == null && acceptedBytes > pipeCapacityBytes) firstDrainAtMs = clockMs()
            if (headOffset == head.size) {
                pending.removeFirst()
                headOffset = 0
            }
        }
    }
}

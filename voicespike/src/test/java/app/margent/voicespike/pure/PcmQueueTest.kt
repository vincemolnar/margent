package app.margent.voicespike.pure

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PcmQueueTest {
    /** A fake pipe with a fixed capacity; [drain] simulates the reader. */
    private class FakePipe(val capacity: Int) {
        val inPipe = ArrayDeque<Byte>()
        val readByReader = mutableListOf<Byte>()
        var closed = false

        fun write(b: ByteArray, off: Int, len: Int): Int {
            if (closed) return -1
            val n = minOf(len, capacity - inPipe.size)
            for (i in 0 until n) inPipe.addLast(b[off + i])
            return n
        }

        fun drain(max: Int) {
            repeat(minOf(max, inPipe.size)) { readByReader.add(inPipe.removeFirst()) }
        }
    }

    private var now = 0L
    private fun queue(maxPending: Int = 1_000, capacity: Int = 8) = PcmQueue(maxPending, capacity) { now }
    private fun chunk(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test
    fun fillsPipeUpToCapacityWithoutSeeingARead() {
        val q = queue(capacity = 8)
        val pipe = FakePipe(8)
        q.offer(chunk(1, 2, 3, 4, 5, 6))
        q.offer(chunk(7, 8, 9, 10))
        q.pump(pipe::write)
        assertEquals(8, q.acceptedBytes)
        assertEquals(2, q.pendingBytes)
        assertNull(q.firstDrainAtMs, "accepting exactly the capacity does not prove a read")
    }

    @Test
    fun recordsFirstDrainOnceMoreThanCapacityIsAccepted() {
        val q = queue(capacity = 8)
        val pipe = FakePipe(8)
        q.offer(chunk(1, 2, 3, 4, 5, 6, 7, 8, 9, 10))
        q.pump(pipe::write)
        now = 350
        pipe.drain(4)
        q.pump(pipe::write)
        assertEquals(10, q.acceptedBytes)
        assertEquals(350, q.firstDrainAtMs)
    }

    @Test
    fun deliversBytesInOrderAcrossPartialWrites() {
        val q = queue(capacity = 3)
        val pipe = FakePipe(3)
        q.offer(chunk(1, 2, 3, 4))
        q.offer(chunk(5, 6))
        repeat(5) {
            q.pump(pipe::write)
            pipe.drain(2)
        }
        q.pump(pipe::write)
        pipe.drain(10)
        assertContentEquals(chunk(1, 2, 3, 4, 5, 6).toList(), pipe.readByReader)
        assertEquals(0, q.pendingBytes)
    }

    @Test
    fun dropsOldestWholeChunksButNeverTheStartedHead() {
        val q = queue(maxPending = 6, capacity = 2)
        val pipe = FakePipe(2)
        q.offer(chunk(1, 2, 3, 4))
        q.pump(pipe::write) // head is now half written: 1, 2 in the pipe
        q.offer(chunk(5, 6))
        q.offer(chunk(7, 8)) // pending 2 + 2 + 2 = 6, at the limit
        q.offer(chunk(9, 10)) // over the limit: drop [5, 6], keep the started head
        assertEquals(2, q.droppedBytes)
        pipe.drain(10)
        repeat(4) {
            q.pump(pipe::write)
            pipe.drain(10)
        }
        assertContentEquals(chunk(1, 2, 3, 4, 7, 8, 9, 10).toList(), pipe.readByReader)
    }

    @Test
    fun stopsWhenReaderCloses() {
        val q = queue(capacity = 4)
        val pipe = FakePipe(4)
        pipe.closed = true
        q.offer(chunk(1, 2))
        q.pump(pipe::write)
        assertTrue(q.readerClosed)
        q.offer(chunk(3, 4))
        assertEquals(2, q.pendingBytes, "offers after the reader closed are ignored")
    }
}

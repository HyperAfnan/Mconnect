package dev.desx.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpusEncoderWrapperTest {

    @Test
    fun pendingQueuePreservesFifoOrderAndClear() {
        val queue = PendingPcmQueue(maxFrames = 3)
        val f1 = shortArrayOf(1, 2)
        val f2 = shortArrayOf(3, 4)

        assertTrue(queue.enqueue(f1))
        assertTrue(queue.enqueue(f2))
        assertEquals(2, queue.size())

        assertArrayEquals(f1, queue.poll())
        assertArrayEquals(f2, queue.poll())
        assertNull(queue.poll())

        queue.enqueue(f1)
        queue.clear()
        assertEquals(0, queue.size())
        assertNull(queue.poll())
    }

    @Test
    fun pendingQueueDropsOldestWhenFull() {
        val queue = PendingPcmQueue(maxFrames = 2)
        val f1 = shortArrayOf(10)
        val f2 = shortArrayOf(20)
        val f3 = shortArrayOf(30)

        assertTrue(queue.enqueue(f1))
        assertTrue(queue.enqueue(f2))
        assertFalse(queue.enqueue(f3))
        assertEquals(2, queue.size())

        assertArrayEquals(f2, queue.poll())
        assertArrayEquals(f3, queue.poll())
        assertNull(queue.poll())
    }

    @Test
    fun shouldEmitOutputBufferSkipsCodecConfigAndEmptyFrames() {
        val codecConfig = 2
        assertFalse(shouldEmitOutputBuffer(flags = 0, size = 0, codecConfigFlag = codecConfig))
        assertFalse(shouldEmitOutputBuffer(flags = 0, size = -1, codecConfigFlag = codecConfig))
        assertFalse(shouldEmitOutputBuffer(flags = codecConfig, size = 19, codecConfigFlag = codecConfig))
        assertFalse(shouldEmitOutputBuffer(flags = codecConfig or 1, size = 19, codecConfigFlag = codecConfig))
        assertTrue(shouldEmitOutputBuffer(flags = 0, size = 80, codecConfigFlag = codecConfig))
        assertTrue(shouldEmitOutputBuffer(flags = 1, size = 80, codecConfigFlag = codecConfig))
    }
}

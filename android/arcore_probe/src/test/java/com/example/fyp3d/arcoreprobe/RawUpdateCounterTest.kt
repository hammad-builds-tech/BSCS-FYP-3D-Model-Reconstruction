package com.example.fyp3d.arcoreprobe

import com.example.fyp3d.arcoreprobe.RawUpdateCounter.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RawUpdateCounterTest {

    @Test
    fun `a new timestamp with valid pixels is a new measurement`() {
        val c = RawUpdateCounter()
        assertEquals(Kind.NEW_WITH_DATA, c.record(100, 5000))
        assertEquals(1, c.newWithData)
    }

    @Test
    fun `a new timestamp with no valid pixels is NOT a measurement`() {
        // The run-1 stationary case: new timestamps every frame, all empty.
        val c = RawUpdateCounter()
        for (ts in 1L..30L) assertEquals(Kind.NEW_EMPTY, c.record(ts, 0))
        assertEquals(0, c.newWithData)
        assertEquals(30, c.newEmpty)
        assertEquals("the old metric would have reported 30", 30, c.timestampChanges)
    }

    @Test
    fun `a repeated timestamp is a reprojection even if it has data`() {
        val c = RawUpdateCounter()
        c.record(100, 9000)
        assertEquals(Kind.REPEATED, c.record(100, 9000))
        assertEquals(Kind.REPEATED, c.record(100, 9000))
        assertEquals(1, c.newWithData)
        assertEquals(2, c.repeated)
    }

    @Test
    fun `mixed stream counts each class once`() {
        val c = RawUpdateCounter()
        val seq = listOf(1L to 0, 1L to 0, 2L to 800, 2L to 800, 2L to 800, 3L to 0, 4L to 1200, 4L to 1200)
        seq.forEach { (ts, v) -> c.record(ts, v) }
        assertEquals(2, c.newWithData)
        assertEquals(2, c.newEmpty)
        assertEquals(4, c.repeated)
        assertEquals(4, c.timestampChanges)
    }

    @Test
    fun `isNewTimestamp does not change state`() {
        val c = RawUpdateCounter()
        assertTrue(c.isNewTimestamp(5))
        assertTrue(c.isNewTimestamp(5))
        c.record(5, 1)
        assertFalse(c.isNewTimestamp(5))
        assertTrue(c.isNewTimestamp(6))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `negative valid count is rejected`() {
        RawUpdateCounter().record(1, -1)
    }

    @Test
    fun `countValid counts non-zero samples`() {
        assertEquals(3, DepthStats.countValid(intArrayOf(0, 5, 0, 7, 9)))
        assertEquals(0, DepthStats.countValid(IntArray(4)))
    }
}

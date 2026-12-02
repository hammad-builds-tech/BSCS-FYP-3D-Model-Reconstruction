package com.example.fyp3d.arcoreprobe

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * JVM tests for [DepthStats]. These test OUR parsing and statistics only;
 * nothing here claims anything about ARCore or the device.
 */
class DepthStatsTest {

    private val eps = 1e-9

    /** Build a 16-bit LE plane with explicit row padding and pixel stride. */
    private fun u16Plane(values: Array<IntArray>, rowStride: Int, pixelStride: Int, fill: Byte = 0x7F): ByteBuffer {
        val h = values.size
        val w = values[0].size
        val size = (h - 1) * rowStride + (w - 1) * pixelStride + 2
        val b = ByteBuffer.allocate(size)
        for (i in 0 until size) b.put(i, fill)          // garbage in padding
        for (y in 0 until h) for (x in 0 until w) {
            val o = y * rowStride + x * pixelStride
            b.put(o, (values[y][x] and 0xFF).toByte())
            b.put(o + 1, ((values[y][x] ushr 8) and 0xFF).toByte())
        }
        return b
    }

    @Test
    fun `16-bit samples are decoded little-endian`() {
        // 0x1234 stored LE is 34 12; big-endian reading would give 0x3412.
        val b = ByteBuffer.wrap(byteArrayOf(0x34, 0x12, 0xE8.toByte(), 0x03))
        val v = DepthStats.decodeU16(b, 2, 1, 4, 2)
        assertArrayEquals(intArrayOf(0x1234, 1000), v)
    }

    @Test
    fun `decoding ignores the buffer's own byte order setting`() {
        val b = ByteBuffer.wrap(byteArrayOf(0x34, 0x12)).order(ByteOrder.BIG_ENDIAN)
        assertArrayEquals(intArrayOf(0x1234), DepthStats.decodeU16(b, 1, 1, 2, 2))
    }

    @Test
    fun `full unsigned 16-bit range is preserved`() {
        val b = ByteBuffer.wrap(byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0, 0x80.toByte()))
        assertArrayEquals(intArrayOf(65535, 32768), DepthStats.decodeU16(b, 2, 1, 4, 2))
    }

    @Test
    fun `row padding is skipped`() {
        val vals = arrayOf(intArrayOf(1, 2, 3), intArrayOf(4, 5, 6))
        val b = u16Plane(vals, rowStride = 16, pixelStride = 2)   // 6 B data + 10 B padding
        assertArrayEquals(intArrayOf(1, 2, 3, 4, 5, 6), DepthStats.decodeU16(b, 3, 2, 16, 2))
    }

    @Test
    fun `pixel stride larger than the sample size is honoured`() {
        val vals = arrayOf(intArrayOf(500, 600), intArrayOf(700, 800))
        val b = u16Plane(vals, rowStride = 10, pixelStride = 4)
        assertArrayEquals(intArrayOf(500, 600, 700, 800), DepthStats.decodeU16(b, 2, 2, 10, 4))
    }

    @Test
    fun `the last row may be unpadded`() {
        // Android planes often omit trailing padding on the final row.
        val vals = arrayOf(intArrayOf(9, 8), intArrayOf(7, 6))
        val b = u16Plane(vals, rowStride = 8, pixelStride = 2)
        assertEquals(12, b.limit())
        assertArrayEquals(intArrayOf(9, 8, 7, 6), DepthStats.decodeU16(b, 2, 2, 8, 2))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `a buffer too small for the stated geometry is rejected`() {
        DepthStats.decodeU16(ByteBuffer.allocate(6), 2, 2, 4, 2)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `a row stride smaller than the row is rejected`() {
        DepthStats.decodeU16(ByteBuffer.allocate(64), 4, 2, 6, 2)
    }

    @Test
    fun `confidence bytes decode as unsigned 0 to 255 with strides`() {
        val b = ByteBuffer.allocate(2 * 6)
        b.put(0, 0); b.put(2, 0x80.toByte()); b.put(6, 0xFF.toByte()); b.put(8, 127)
        // width 2, pixelStride 2, rowStride 6
        assertArrayEquals(intArrayOf(0, 128, 255, 127), DepthStats.decodeU8(b, 2, 2, 6, 2))
    }

    @Test
    fun `zero depth is invalid and excluded from statistics`() {
        val s = DepthStats.summarize(intArrayOf(0, 1000, 0, 3000, 2000, 0))
        assertEquals(6, s.total)
        assertEquals(3, s.valid)
        assertEquals(3, s.zero)
        assertEquals(50.0, s.validPct, eps)
        assertEquals(1000, s.minMm)
        assertEquals(2000.0, s.medianMm!!, eps)
        assertEquals(3000, s.maxMm)
    }

    @Test
    fun `an all-zero image has no statistics rather than zeros`() {
        val s = DepthStats.summarize(IntArray(10))
        assertEquals(0, s.valid)
        assertEquals(0.0, s.validPct, eps)
        assertNull(s.medianMm)
        assertNull(s.minMm)
    }

    @Test
    fun `median and percentiles use linear interpolation`() {
        val sorted = intArrayOf(10, 20, 30, 40)
        assertEquals(25.0, DepthStats.percentile(sorted, 0.5), eps)        // numpy: 25
        assertEquals(37.0, DepthStats.percentile(sorted, 0.9), eps)        // 0.9*3=2.7 -> 30+0.7*10
        assertEquals(10.0, DepthStats.percentile(sorted, 0.0), eps)
        assertEquals(40.0, DepthStats.percentile(sorted, 1.0), eps)
        assertEquals(7.0, DepthStats.percentile(intArrayOf(7), 0.9), eps)
    }

    @Test
    fun `p90 of 1 to 10`() {
        val s = DepthStats.summarize(IntArray(10) { it + 1 })
        assertEquals(5.5, s.medianMm!!, eps)
        assertEquals(9.1, s.p90Mm!!, eps)
    }

    @Test
    fun `confidence statistics consider only valid-depth pixels`() {
        val depth = intArrayOf(0, 900, 1200, 0, 1500)
        val conf = intArrayOf(0, 200, 100, 0, 255)
        val c = DepthStats.confidence(conf, depth, threshold = 128)
        assertEquals(3, c.validDepthPixels)
        assertEquals((200 + 100 + 255) / 3.0, c.meanOnValid!!, eps)
        assertEquals(2.0 / 3.0, c.fracValidAtOrAbove!!, eps)
        assertEquals(2.0 / 5.0, c.fracAllUsable, eps)
        // bins of 32: 0,0 -> bin0 (x2); 100 -> bin3; 200 -> bin6; 255 -> bin7
        assertArrayEquals(intArrayOf(2, 0, 0, 1, 0, 0, 1, 1), c.histogram8)
    }

    @Test
    fun `confidence with no valid depth reports nulls not zeros`() {
        val c = DepthStats.confidence(intArrayOf(0, 0), intArrayOf(0, 0))
        assertNull(c.meanOnValid)
        assertNull(c.fracValidAtOrAbove)
        assertEquals(0.0, c.fracAllUsable, eps)
    }

    @Test
    fun `centre box is centred and clamped`() {
        // 10x6 image with value = index
        val img = IntArray(60) { it }
        val (box, geo) = DepthStats.centreBox(img, 10, 6, fraction = 0.2, minSide = 2)
        assertArrayEquals(intArrayOf(4, 2, 2, 2), geo)       // x0, y0, w, h
        assertArrayEquals(intArrayOf(24, 25, 34, 35), box)
        val (_, big) = DepthStats.centreBox(img, 10, 6, fraction = 0.1, minSide = 50)
        assertArrayEquals(intArrayOf(0, 0, 10, 6), big)
    }

    @Test
    fun `median of valid ignores zeros`() {
        assertEquals(1500.0, DepthStats.medianValid(intArrayOf(0, 1000, 2000, 0))!!, eps)
        assertNull(DepthStats.medianValid(intArrayOf(0, 0)))
    }
}

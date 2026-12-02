package com.example.fyp3d.arcoreprobe

import java.nio.ByteBuffer

/**
 * Pure parsing and statistics for ARCore depth / confidence image planes.
 *
 * No Android or ARCore types, so every function here runs in JVM unit tests.
 *
 * REPRESENTATION (ARCore documentation, Frame reference):
 *  - acquireDepthImage16Bits / acquireRawDepthImage16Bits: one plane of
 *    unsigned 16-bit LITTLE-ENDIAN samples, in MILLIMETRES, 0..65535.
 *    The value 0 means "no depth" and is never a distance.
 *  - acquireRawDepthConfidenceImage: one plane of unsigned 8-bit samples,
 *    0 (least confident) .. 255 (most confident).
 *
 * Planes are NOT assumed contiguous: every sample is addressed as
 *     offset = y * rowStride + x * pixelStride
 * from the buffer's absolute index 0, so padding at the end of rows and a
 * pixel stride larger than the sample size are both handled.
 */
object DepthStats {

    /** Decode a 16-bit little-endian plane to an IntArray (row-major w*h). */
    fun decodeU16(buf: ByteBuffer, width: Int, height: Int, rowStride: Int, pixelStride: Int): IntArray {
        checkGeometry(buf, width, height, rowStride, pixelStride, bytesPerSample = 2)
        val out = IntArray(width * height)
        var i = 0
        for (y in 0 until height) {
            val row = y * rowStride
            for (x in 0 until width) {
                val o = row + x * pixelStride
                // Explicit little-endian assembly: independent of the buffer's
                // ByteOrder setting, which callers cannot be trusted to set.
                out[i++] = (buf.get(o).toInt() and 0xFF) or ((buf.get(o + 1).toInt() and 0xFF) shl 8)
            }
        }
        return out
    }

    /** Decode an 8-bit plane (confidence) to an IntArray (row-major w*h). */
    fun decodeU8(buf: ByteBuffer, width: Int, height: Int, rowStride: Int, pixelStride: Int): IntArray {
        checkGeometry(buf, width, height, rowStride, pixelStride, bytesPerSample = 1)
        val out = IntArray(width * height)
        var i = 0
        for (y in 0 until height) {
            val row = y * rowStride
            for (x in 0 until width) out[i++] = buf.get(row + x * pixelStride).toInt() and 0xFF
        }
        return out
    }

    private fun checkGeometry(buf: ByteBuffer, w: Int, h: Int, rowStride: Int, pixelStride: Int, bytesPerSample: Int) {
        require(w > 0 && h > 0) { "bad size ${w}x$h" }
        require(pixelStride >= bytesPerSample) { "pixelStride $pixelStride < sample size $bytesPerSample" }
        require(rowStride >= (w - 1) * pixelStride + bytesPerSample) { "rowStride $rowStride too small for width $w" }
        val needed = (h - 1).toLong() * rowStride + (w - 1).toLong() * pixelStride + bytesPerSample
        require(needed <= buf.limit()) { "buffer ${buf.limit()} B < required $needed B" }
    }

    /**
     * Percentile of an ascending-sorted array, linear interpolation between
     * closest ranks (the same definition as numpy's default), p in [0, 1].
     */
    fun percentile(sorted: IntArray, p: Double): Double {
        require(sorted.isNotEmpty()) { "empty" }
        require(p in 0.0..1.0) { "p out of range" }
        val pos = p * (sorted.size - 1)
        val lo = pos.toInt()
        val hi = minOf(lo + 1, sorted.size - 1)
        return sorted[lo] + (sorted[hi] - sorted[lo]) * (pos - lo)
    }

    data class DepthSummary(
        val total: Int,
        val valid: Int,
        val zero: Int,
        val validPct: Double,
        val minMm: Int?,
        val medianMm: Double?,
        val p90Mm: Double?,
        val maxMm: Int?,
    )

    /** Statistics over VALID (non-zero) depth only; zeros are counted, never averaged. */
    fun summarize(depthMm: IntArray): DepthSummary {
        val valid = depthMm.filter { it > 0 }.toIntArray()
        valid.sort()
        val n = depthMm.size
        return if (valid.isEmpty()) {
            DepthSummary(n, 0, n, 0.0, null, null, null, null)
        } else {
            DepthSummary(
                total = n, valid = valid.size, zero = n - valid.size,
                validPct = 100.0 * valid.size / n,
                minMm = valid.first(), medianMm = percentile(valid, 0.5),
                p90Mm = percentile(valid, 0.9), maxMm = valid.last(),
            )
        }
    }

    data class ConfidenceSummary(
        /** 8 bins of width 32: [0-31], [32-63], ..., [224-255], over ALL pixels. */
        val histogram8: IntArray,
        val validDepthPixels: Int,
        /** Mean confidence over pixels with valid (non-zero) depth. */
        val meanOnValid: Double?,
        /** Fraction of valid-depth pixels with confidence >= threshold. */
        val fracValidAtOrAbove: Double?,
        /** Fraction of ALL pixels with valid depth AND confidence >= threshold. */
        val fracAllUsable: Double,
        val threshold: Int,
    )

    /**
     * Confidence statistics. [depthMm] (same size) identifies valid pixels;
     * the documented rule is that pixels without depth carry confidence 0.
     */
    fun confidence(conf: IntArray, depthMm: IntArray, threshold: Int = 128): ConfidenceSummary {
        require(conf.size == depthMm.size) { "size mismatch ${conf.size} vs ${depthMm.size}" }
        val hist = IntArray(8)
        var validN = 0
        var sum = 0L
        var above = 0
        for (i in conf.indices) {
            val c = conf[i]
            require(c in 0..255) { "confidence $c out of 0..255" }
            hist[c ushr 5]++
            if (depthMm[i] > 0) {
                validN++
                sum += c
                if (c >= threshold) above++
            }
        }
        return ConfidenceSummary(
            histogram8 = hist,
            validDepthPixels = validN,
            meanOnValid = if (validN > 0) sum.toDouble() / validN else null,
            fracValidAtOrAbove = if (validN > 0) above.toDouble() / validN else null,
            fracAllUsable = if (conf.isNotEmpty()) above.toDouble() / conf.size else 0.0,
            threshold = threshold,
        )
    }

    /**
     * Extract a centred box covering [fraction] of each dimension (at least
     * [minSide] px per side, clamped to the image) from a row-major array.
     * Returns the box values and its geometry [x0, y0, w, h].
     */
    fun centreBox(values: IntArray, width: Int, height: Int, fraction: Double, minSide: Int = 5): Pair<IntArray, IntArray> {
        require(values.size == width * height) { "size mismatch" }
        val bw = maxOf(minSide, (width * fraction).toInt()).coerceAtMost(width)
        val bh = maxOf(minSide, (height * fraction).toInt()).coerceAtMost(height)
        val x0 = (width - bw) / 2
        val y0 = (height - bh) / 2
        val out = IntArray(bw * bh)
        var i = 0
        for (y in y0 until y0 + bh) for (x in x0 until x0 + bw) out[i++] = values[y * width + x]
        return out to intArrayOf(x0, y0, bw, bh)
    }

    /** Number of valid (non-zero) depth samples. */
    fun countValid(depthMm: IntArray): Int = depthMm.count { it > 0 }

    /** Median of the values > 0, or null if none. */
    fun medianValid(values: IntArray): Double? {
        val v = values.filter { it > 0 }.toIntArray()
        if (v.isEmpty()) return null
        v.sort()
        return percentile(v, 0.5)
    }
}

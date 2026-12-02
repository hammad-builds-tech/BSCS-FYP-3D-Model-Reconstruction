package com.example.fyp3d.arcoreprobe

/**
 * Classifies each acquired raw-depth image. Pure Kotlin, unit-tested.
 *
 * Why this exists (probe run 1, 28 Nov 2026): counting "the timestamp
 * changed" as a new measurement over-counted badly. While the phone was
 * stationary ARCore returned a NEW timestamp on every frame (~30/s), but
 * every one of those raw images was EMPTY (0 valid pixels). A raw image is
 * therefore a new MEASUREMENT only when its timestamp is new AND it contains
 * at least one valid (non-zero) depth sample.
 */
class RawUpdateCounter {

    enum class Kind { REPEATED, NEW_EMPTY, NEW_WITH_DATA }

    var repeated = 0L; private set
    var newEmpty = 0L; private set
    var newWithData = 0L; private set
    private var lastTs: Long? = null

    /** Timestamp changes of any kind (the old, over-counting metric). */
    val timestampChanges: Long get() = newEmpty + newWithData

    /** True if [ts] differs from the previous image's timestamp. */
    fun isNewTimestamp(ts: Long): Boolean = ts != lastTs

    /**
     * Record one image. [validPixels] is only consulted for a new timestamp;
     * a repeated image is a reprojection and never a new measurement,
     * whatever it contains.
     */
    fun record(ts: Long, validPixels: Int): Kind {
        require(validPixels >= 0) { "validPixels < 0" }
        if (ts == lastTs) { repeated++; return Kind.REPEATED }
        lastTs = ts
        return if (validPixels > 0) { newWithData++; Kind.NEW_WITH_DATA } else { newEmpty++; Kind.NEW_EMPTY }
    }
}

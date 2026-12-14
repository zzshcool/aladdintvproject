package com.aladdin.tv.vod.model

internal object PosterHash {
    // 9 x 8 filtered samples. Reject flat images and low-detail placeholders.
    fun compute(pixels: IntArray): Long? {
        require(pixels.size == 72)
        var bits = 0L
        var edges = 0
        var previous = 0
        for ((i, rgb) in pixels.withIndex()) {
            val gray = ((rgb shr 16 and 255) * 77 + (rgb shr 8 and 255) * 150 + (rgb and 255) * 29) shr 8
            if (i % 9 != 0) {
                bits = (bits shl 1) or if (previous > gray) 1L else 0L
                if (kotlin.math.abs(previous - gray) >= 12) edges++
            }
            previous = gray
        }
        return bits.takeIf { edges >= 12 && it.countOneBits() in 8..56 }
    }
}

package com.aladdin.tv.vod.model

internal object PosterHash {
    const val THUMB_WIDTH = 18
    const val THUMB_HEIGHT = 16
    const val THUMB_BYTES = THUMB_WIDTH * THUMB_HEIGHT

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

    fun grayThumbnail(pixels: IntArray): ByteArray {
        val out = ByteArray(pixels.size)
        for (i in pixels.indices) {
            val rgb = pixels[i]
            val gray = ((rgb shr 16 and 255) * 77 + (rgb shr 8 and 255) * 150 + (rgb and 255) * 29) shr 8
            out[i] = gray.toByte()
        }
        return out
    }

    /** 計算兩張灰階縮圖的正規化互相關係數（NCC，範圍 -1..1）；對亮度平移與對比縮放不敏感。 */
    fun ncc(a: ByteArray, b: ByteArray): Double {
        if (a.isEmpty() || a.size != b.size) return 0.0
        val n = a.size
        var sumA = 0.0
        var sumB = 0.0
        for (i in 0 until n) {
            sumA += a[i].toInt() and 255
            sumB += b[i].toInt() and 255
        }
        val meanA = sumA / n
        val meanB = sumB / n
        var num = 0.0
        var denA = 0.0
        var denB = 0.0
        for (i in 0 until n) {
            val da = (a[i].toInt() and 255) - meanA
            val db = (b[i].toInt() and 255) - meanB
            num += da * db
            denA += da * da
            denB += db * db
        }
        val denom = kotlin.math.sqrt(denA * denB)
        // 近乎純色圖不具辨識度，直接視為不相似
        if (denom < 1.0 || denA / n < 25.0 || denB / n < 25.0) return 0.0
        return (num / denom).coerceIn(-1.0, 1.0)
    }
}

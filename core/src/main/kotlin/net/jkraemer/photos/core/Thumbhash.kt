package net.jkraemer.photos.core

import java.util.Base64
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A decoded ThumbHash: [rgba] holds four bytes per pixel, row by row. */
class ThumbImage(val width: Int, val height: Int, val rgba: ByteArray) {
    // Content-based, so two decodings of one hash are equal.
    override fun equals(other: Any?) =
        other is ThumbImage && width == other.width && height == other.height && rgba.contentEquals(other.rgba)

    override fun hashCode() = 31 * (31 * width + height) + rgba.contentHashCode()
}

/**
 * Decodes an Immich ThumbHash (standard base64, padding optional) into a
 * small image, or null when it is not base64 or too short for its header.
 *
 * A port of `thumbHashToRGBA` from Evan Wallace's ThumbHash
 * (https://github.com/evanw/thumbhash, MIT licence).
 */
fun decodeThumbhash(base64: String): ThumbImage? {
    val hash = try {
        Base64.getDecoder().decode(base64)
    } catch (_: IllegalArgumentException) {
        return null
    }
    if (hash.size < 5) return null
    fun byte(index: Int) = hash[index].toInt() and 0xFF

    val header24 = byte(0) or (byte(1) shl 8) or (byte(2) shl 16)
    val header16 = byte(3) or (byte(4) shl 8)
    val lDc = (header24 and 63) / 63f
    val pDc = ((header24 shr 6) and 63) / 31.5f - 1
    val qDc = ((header24 shr 12) and 63) / 31.5f - 1
    val lScale = ((header24 shr 18) and 31) / 31f
    val hasAlpha = (header24 shr 23) != 0
    val pScale = ((header16 shr 3) and 63) / 63f
    val qScale = ((header16 shr 9) and 63) / 63f
    val isLandscape = (header16 shr 15) != 0
    val rawLx = if (isLandscape) (if (hasAlpha) 5 else 7) else header16 and 7
    val rawLy = if (isLandscape) header16 and 7 else (if (hasAlpha) 5 else 7)
    if (rawLx == 0 || rawLy == 0) return null
    val lx = max(3, rawLx)
    val ly = max(3, rawLy)
    val acStart = if (hasAlpha) 6 else 5
    val acCount = acCount(lx, ly) + 2 * acCount(3, 3) + (if (hasAlpha) acCount(5, 5) else 0)
    if (hash.size < acStart + (acCount + 1) / 2) return null

    val aDc = if (hasAlpha) (byte(5) and 15) / 15f else 1f
    val aScale = (byte(5) shr 4) / 15f

    var acIndex = 0
    fun decodeChannel(nx: Int, ny: Int, scale: Float): FloatArray {
        val ac = FloatArray(acCount(nx, ny))
        var j = 0
        for (cy in 0 until ny) {
            var cx = if (cy > 0) 0 else 1
            while (cx * ny < nx * (ny - cy)) {
                val nibble = (byte(acStart + (acIndex shr 1)) shr ((acIndex and 1) shl 2)) and 15
                acIndex++
                ac[j++] = ((nibble / 7.5f - 1) * scale)
                cx++
            }
        }
        return ac
    }
    val lAc = decodeChannel(lx, ly, lScale)
    val pAc = decodeChannel(3, 3, pScale * 1.25f)
    val qAc = decodeChannel(3, 3, qScale * 1.25f)
    val aAc = if (hasAlpha) decodeChannel(5, 5, aScale) else FloatArray(0)

    val ratio = rawLx.toFloat() / rawLy
    val w = (if (ratio > 1) 32f else 32f * ratio).roundToInt()
    val h = (if (ratio > 1) 32f / ratio else 32f).roundToInt()
    val rgba = ByteArray(w * h * 4)
    val fx = FloatArray(max(lx, if (hasAlpha) 5 else 3))
    val fy = FloatArray(max(ly, if (hasAlpha) 5 else 3))
    var i = 0
    for (y in 0 until h) {
        for (x in 0 until w) {
            var l = lDc
            var p = pDc
            var q = qDc
            var a = aDc
            for (cx in fx.indices) fx[cx] = cos(PI.toFloat() / w * (x + 0.5f) * cx)
            for (cy in fy.indices) fy[cy] = cos(PI.toFloat() / h * (y + 0.5f) * cy)

            var j = 0
            for (cy in 0 until ly) {
                var cx = if (cy > 0) 0 else 1
                val fy2 = fy[cy] * 2
                while (cx * ly < lx * (ly - cy)) {
                    l += lAc[j] * fx[cx] * fy2
                    cx++
                    j++
                }
            }
            j = 0
            for (cy in 0 until 3) {
                var cx = if (cy > 0) 0 else 1
                val fy2 = fy[cy] * 2
                while (cx < 3 - cy) {
                    val f = fx[cx] * fy2
                    p += pAc[j] * f
                    q += qAc[j] * f
                    cx++
                    j++
                }
            }
            if (hasAlpha) {
                j = 0
                for (cy in 0 until 5) {
                    var cx = if (cy > 0) 0 else 1
                    val fy2 = fy[cy] * 2
                    while (cx < 5 - cy) {
                        a += aAc[j] * fx[cx] * fy2
                        cx++
                        j++
                    }
                }
            }

            val b = l - 2f / 3 * p
            val r = (3 * l - b + q) / 2
            val g = r - q
            rgba[i++] = channelByte(r)
            rgba[i++] = channelByte(g)
            rgba[i++] = channelByte(b)
            rgba[i++] = channelByte(a)
        }
    }
    return ThumbImage(w, h, rgba)
}

/** The number of cosine terms a channel of [nx] by [ny] keeps beside its DC term. */
private fun acCount(nx: Int, ny: Int): Int {
    var count = 0
    for (cy in 0 until ny) {
        var cx = if (cy > 0) 0 else 1
        while (cx * ny < nx * (ny - cy)) {
            count++
            cx++
        }
    }
    return count
}

private fun channelByte(value: Float): Byte = (255 * min(1f, max(0f, value))).toInt().toByte()

private const val COMPARE_SIZE = 16

/**
 * How different two thumbhashes look, 0 (identical) to 1: the mean
 * difference per RGB channel after sampling both on a 16 by 16 grid.
 */
fun thumbhashDistance(a: ThumbImage, b: ThumbImage): Float {
    var sum = 0
    for (gy in 0 until COMPARE_SIZE) {
        for (gx in 0 until COMPARE_SIZE) {
            val pa = pixelOffset(a, gx, gy)
            val pb = pixelOffset(b, gx, gy)
            for (c in 0..2) sum += abs((a.rgba[pa + c].toInt() and 0xFF) - (b.rgba[pb + c].toInt() and 0xFF))
        }
    }
    return sum / (COMPARE_SIZE * COMPARE_SIZE * 3 * 255f)
}

private fun pixelOffset(image: ThumbImage, gx: Int, gy: Int): Int =
    ((gy * image.height / COMPARE_SIZE) * image.width + gx * image.width / COMPARE_SIZE) * 4

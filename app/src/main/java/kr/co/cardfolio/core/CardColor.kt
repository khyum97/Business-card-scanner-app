package kr.co.cardfolio.core

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Pure-Kotlin color & position index for (5) 로고색으로 찾기.
 * Stored as small columns on Entry (accent_rgb, accent_bucket, accent_zone); zero extra models or deps.
 */
enum class AccentColor(val id: String, val label: String, val swatchRgb: Int) {
    RED("red", "빨강", 0xDC2626),
    ORANGE("orange", "주황", 0xEA580C),
    YELLOW("yellow", "노랑", 0xEAB308),
    GOLD("gold", "갈색·금색", 0x92400E),
    GREEN("green", "초록", 0x16A34A),
    TEAL("teal", "청록", 0x0D9488),
    BLUE("blue", "파랑", 0x2563EB),
    NAVY("navy", "남색", 0x1E3A8A),
    PURPLE("purple", "보라", 0x7C3AED),
    PINK("pink", "분홍", 0xDB2777),
    DARK("dark", "검정", 0x1F2937);

    companion object {
        const val NONE_ID = "none"

        fun fromId(id: String?): AccentColor? =
            if (id.isNullOrBlank() || id == NONE_ID) null
            else entries.firstOrNull { it.id == id }
    }
}

enum class AccentZone(val id: String, val label: String) {
    TOP("top", "상단"),
    BOTTOM("bottom", "하단"),
    LEFT("left", "왼쪽"),
    RIGHT("right", "오른쪽"),
    CENTER("center", "중앙");

    companion object {
        fun fromId(id: String?): AccentZone? =
            if (id.isNullOrBlank()) null
            else entries.firstOrNull { it.id == id }
    }
}

data class AccentInfo(
    val rgb: Int,
    val bucket: AccentColor,
    val zone: AccentZone,
)

object CardAccent {
    private const val MIN_COVERAGE = 0.008 // >= 0.8% of sampled pixels avoids text anti-aliasing noise
    private const val MIN_DARK_BAND_COVERAGE = 0.06

    fun rgbToHsv(r: Int, g: Int, b: Int): FloatArray {
        val rf = r / 255f
        val gf = g / 255f
        val bf = b / 255f
        val maxC = maxOf(rf, gf, bf)
        val minC = minOf(rf, gf, bf)
        val delta = maxC - minC
        val h = when {
            delta == 0f -> 0f
            maxC == rf -> 60f * (((gf - bf) / delta) % 6f)
            maxC == gf -> 60f * (((bf - rf) / delta) + 2f)
            else -> 60f * (((rf - gf) / delta) + 4f)
        }.let { if (it < 0f) it + 360f else it }
        val s = if (maxC == 0f) 0f else delta / maxC
        return floatArrayOf(h, s, maxC)
    }

    fun classifyColor(r: Int, g: Int, b: Int): AccentColor? {
        val (h, s, v) = rgbToHsv(r, g, b)
        if (s < 0.20f) {
            return if (v < 0.24f) AccentColor.DARK else null
        }
        if (v < 0.14f) return AccentColor.DARK
        return when {
            h < 14f || h >= 344f -> if (v < 0.35f && s < 0.45f) AccentColor.GOLD else AccentColor.RED
            h < 38f -> if (v < 0.62f) AccentColor.GOLD else AccentColor.ORANGE
            h < 64f -> if (v < 0.64f) AccentColor.GOLD else AccentColor.YELLOW
            h < 155f -> AccentColor.GREEN
            h < 194f -> AccentColor.TEAL
            h < 252f -> if (v < 0.56f) AccentColor.NAVY else AccentColor.BLUE
            h < 292f -> AccentColor.PURPLE
            else -> AccentColor.PINK
        }
    }

    /**
     * Extracts the dominant non-background accent color and position zone from ARGB pixel buffer.
     * Returns null for plain monochrome cards with no clear logo/color band.
     */
    fun extractFromPixels(pixels: IntArray, width: Int, height: Int): AccentInfo? {
        if (width <= 0 || height <= 0 || pixels.size < width * height) return null
        val total = width * height

        // 1. Estimate card background using quantized 12-bit RGB histogram (border pixels weighted 2x).
        val bgBins = IntArray(4096)
        val bx = maxOf(1, width / 10)
        val by = maxOf(1, height / 10)
        for (y in 0 until height) {
            val rowOff = y * width
            val onBorderY = y < by || y >= height - by
            for (x in 0 until width) {
                val c = pixels[rowOff + x]
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF
                val bin = ((r ushr 4) shl 8) or ((g ushr 4) shl 4) or (b ushr 4)
                bgBins[bin] += if (onBorderY || x < bx || x >= width - bx) 2 else 1
            }
        }
        var bestBin = 0
        var bestCount = -1
        for (i in bgBins.indices) {
            if (bgBins[i] > bestCount) {
                bestCount = bgBins[i]
                bestBin = i
            }
        }
        val bgR = (((bestBin ushr 8) and 0xF) shl 4) + 8
        val bgG = (((bestBin ushr 4) and 0xF) shl 4) + 8
        val bgB = ((bestBin and 0xF) shl 4) + 8
        val bgVal = maxOf(bgR, bgG, bgB) / 255f

        // 2. Accumulate non-background pixels per AccentColor bucket.
        val bucketCount = AccentColor.entries.size
        val counts = IntArray(bucketCount)
        val weights = DoubleArray(bucketCount)
        val sumR = DoubleArray(bucketCount)
        val sumG = DoubleArray(bucketCount)
        val sumB = DoubleArray(bucketCount)
        val sumX = DoubleArray(bucketCount)
        val sumY = DoubleArray(bucketCount)

        for (y in 0 until height) {
            val rowOff = y * width
            val ny = if (height > 1) y.toFloat() / (height - 1) else 0.5f
            for (x in 0 until width) {
                val c = pixels[rowOff + x]
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF
                val dr = r - bgR
                val dg = g - bgG
                val db = b - bgB
                val dist = sqrt((dr * dr + dg * dg + db * db).toDouble())
                if (dist < 42.0) continue

                val (_, s, v) = rgbToHsv(r, g, b)
                val bucket = classifyColor(r, g, b) ?: continue
                if (bucket == AccentColor.DARK && bgVal < 0.35f) continue
                val idx = bucket.ordinal
                val w = if (bucket == AccentColor.DARK) 0.35 else (s * 2.2 + 0.5) * (0.4 + 0.6 * v)
                counts[idx]++
                weights[idx] += w
                sumR[idx] += r * w
                sumG[idx] += g * w
                sumB[idx] += b * w
                val nx = if (width > 1) x.toFloat() / (width - 1) else 0.5f
                sumX[idx] += nx * w
                sumY[idx] += ny * w
            }
        }

        // Prefer chromatic colors over DARK unless there is no clear chromatic accent.
        var chosenIdx = -1
        var bestWeight = 0.0
        for (bucket in AccentColor.entries) {
            if (bucket == AccentColor.DARK) continue
            val idx = bucket.ordinal
            if (counts[idx].toDouble() / total < MIN_COVERAGE) continue
            if (weights[idx] > bestWeight) {
                bestWeight = weights[idx]
                chosenIdx = idx
            }
        }
        if (chosenIdx < 0) {
            val darkIdx = AccentColor.DARK.ordinal
            if (bgVal > 0.60f && counts[darkIdx].toDouble() / total >= MIN_DARK_BAND_COVERAGE) {
                chosenIdx = darkIdx
            } else {
                return null
            }
        }

        val wSum = weights[chosenIdx]
        val mr = (sumR[chosenIdx] / wSum).toInt().coerceIn(0, 255)
        val mg = (sumG[chosenIdx] / wSum).toInt().coerceIn(0, 255)
        val mb = (sumB[chosenIdx] / wSum).toInt().coerceIn(0, 255)
        val cx = (sumX[chosenIdx] / wSum).toFloat()
        val cy = (sumY[chosenIdx] / wSum).toFloat()
        val zone = classifyZone(cx, cy)
        val packed = (mr shl 16) or (mg shl 8) or mb
        return AccentInfo(rgb = packed, bucket = AccentColor.entries[chosenIdx], zone = zone)
    }

    private fun classifyZone(cx: Float, cy: Float): AccentZone {
        val dx = abs(cx - 0.5f)
        val dy = abs(cy - 0.5f)
        return when {
            dx < 0.16f && dy < 0.16f -> AccentZone.CENTER
            dy >= dx -> if (cy < 0.5f) AccentZone.TOP else AccentZone.BOTTOM
            else -> if (cx < 0.5f) AccentZone.LEFT else AccentZone.RIGHT
        }
    }
}

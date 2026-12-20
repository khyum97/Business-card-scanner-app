package kr.co.cardfolio.scan

import android.graphics.Bitmap
import kr.co.cardfolio.core.AccentInfo
import kr.co.cardfolio.core.CardAccent
import kotlin.math.roundToInt

/** Downsamples rectified front card bitmap on a background thread and extracts dominant accent color + zone. */
object CardColorExtractor {
    fun extract(bitmap: Bitmap): AccentInfo? {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) return null
        val longest = maxOf(bitmap.width, bitmap.height)
        val scale = minOf(1f, 96f / longest)
        val w = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
        val h = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
        val sample = if (scale < 1f) Bitmap.createScaledBitmap(bitmap, w, h, true) else bitmap
        return try {
            val pixels = IntArray(w * h)
            sample.getPixels(pixels, 0, w, 0, 0, w, h)
            CardAccent.extractFromPixels(pixels, w, h)
        } finally {
            if (sample !== bitmap) sample.recycle()
        }
    }
}

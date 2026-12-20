package kr.co.cardfolio.scan

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import kotlinx.coroutines.tasks.await
import kr.co.cardfolio.core.CardFields
import kr.co.cardfolio.core.CardParser
import kr.co.cardfolio.core.OcrBox
import kr.co.cardfolio.core.OcrLayout
import kr.co.cardfolio.core.OcrLayoutResult
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.io.IOException
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt

object CardScanner {
    private val cvReady by lazy { runCatching { OpenCVLoader.initLocal() }.getOrDefault(false) }

    /** Subsample before decoding. Only the user-selected content URI is opened. */
    fun load(context: Context, uri: Uri): Bitmap {
        require(uri.scheme == "content")
        fun stream() = context.contentResolver.openInputStream(uri) ?: throw IOException("사진을 열 수 없어요.")
        val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        stream().use { BitmapFactory.decodeStream(it, null, info) }
        val w = info.outWidth
        val h = info.outHeight
        require(w > 0 && h > 0)
        val options = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inSampleSize = 1
            while (maxOf(w, h) / inSampleSize > 3700 ||
                w.toLong() * h / inSampleSize / inSampleSize > 7_500_000) inSampleSize *= 2
        }
        val exif = runCatching { stream().use { ExifInterface(it) } }.getOrNull()
        val source = stream().use { BitmapFactory.decodeStream(it, null, options) }
            ?: throw IOException("지원하지 않는 사진 형식이에요.")
        val transform = Matrix()
        if (exif?.isFlipped == true) transform.postScale(-1f, 1f)
        transform.postRotate(exif?.rotationDegrees?.toFloat() ?: 0f)
        return if (transform.isIdentity) source else
            Bitmap.createBitmap(source, 0, 0, source.width, source.height, transform, true).also {
                if (it !== source) source.recycle()
            }
    }

    fun rotate(bitmap: Bitmap, degrees: Float = 90f): Bitmap {
        val norm = ((degrees % 360f) + 360f) % 360f
        if (norm == 0f) return bitmap
        return Bitmap.createBitmap(
            bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postRotate(norm) }, true
        )
    }

    /** Work at a fixed detection scale. The perspective transform uses the original bitmap. */
    fun find(bitmap: Bitmap): Quad? {
        if (!cvReady || minOf(bitmap.width, bitmap.height) < 64) return null
        val scale = minOf(1f, 1120f / maxOf(bitmap.width, bitmap.height))
        val w = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
        val h = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
        val preview = Bitmap.createScaledBitmap(bitmap, w, h, true)
        val rgba = Mat()
        val gray = Mat()
        val mask = Mat()
        val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(5.0, 5.0))
        val hierarchy = Mat()
        var best: Quad? = null
        var bestScore = .0
        fun inspect() {
            val contours = ArrayList<MatOfPoint>()
            try {
                Imgproc.findContours(mask, contours, hierarchy, Imgproc.RETR_LIST, Imgproc.CHAIN_APPROX_SIMPLE)
                for (contour in contours) {
                    val ratio = abs(Imgproc.contourArea(contour)) / (w * h)
                    if (ratio !in 0.065..0.98) continue
                    val edge = MatOfPoint2f(*contour.toArray())
                    val poly = MatOfPoint2f()
                    try {
                        val length = Imgproc.arcLength(edge, true)
                        for (epsilon in listOf(.012, .022, .035, .05)) {
                            Imgproc.approxPolyDP(edge, poly, epsilon * length, true)
                            if (poly.total() != 4L) continue
                            val corners = ordered(poly.toArray())
                            val quad = Quad(corners.map { Corner(it.x.toFloat() / (w - 1), it.y.toFloat() / (h - 1)) })
                            if (!quad.valid) continue
                            val score = score(corners, ratio, w, h)
                            if (score > bestScore) {
                                bestScore = score
                                best = quad
                            }
                            break
                        }
                    } finally {
                        edge.release()
                        poly.release()
                    }
                }
            } finally {
                contours.forEach { it.release() }
            }
        }
        try {
            Utils.bitmapToMat(preview, rgba)
            Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
            Imgproc.GaussianBlur(gray, gray, Size(5.0, 5.0), 0.0)
            // Two edge thresholds handle both high-contrast and white-on-white shots.
            for (threshold in listOf(85.0, 26.0)) {
                Imgproc.Canny(gray, mask, threshold / 3, threshold)
                Imgproc.morphologyEx(mask, mask, Imgproc.MORPH_CLOSE, kernel)
                inspect()
            }
            // A filled contour can survive gaps caused by reflections on glossy paper.
            Imgproc.threshold(gray, mask, 0.0, 255.0, Imgproc.THRESH_BINARY or Imgproc.THRESH_OTSU)
            Imgproc.morphologyEx(mask, mask, Imgproc.MORPH_CLOSE, kernel)
            inspect()
            return best
        } finally {
            listOf(rgba, gray, mask, kernel, hierarchy).forEach { it.release() }
            if (preview !== bitmap) preview.recycle()
        }
    }

    private fun ordered(raw: Array<Point>): List<Point> {
        val x = raw.sumOf { it.x } / 4
        val y = raw.sumOf { it.y } / 4
        val byAngle = raw.sortedBy { atan2(it.y - y, it.x - x) }
        val start = byAngle.indices.minBy { byAngle[it].x + byAngle[it].y }
        return List(4) { byAngle[(start + it) % 4] }
    }

    private fun score(pts: List<Point>, area: Double, w: Int, h: Int): Double {
        fun distance(a: Point, b: Point) = hypot(a.x - b.x, a.y - b.y)
        val lengths = List(4) { distance(pts[it], pts[(it + 1) % 4]) }
        val a = lengths[0] + lengths[2]
        val b = lengths[1] + lengths[3]
        val ratio = maxOf(a, b) / minOf(a, b)
        if (ratio > 3.4) return 0.0
        var anglePenalty = 0.0
        for (i in 0..3) {
            val p = pts[i]
            val prev = pts[(i + 3) % 4]
            val next = pts[(i + 1) % 4]
            val cos = abs((prev.x - p.x) * (next.x - p.x) + (prev.y - p.y) * (next.y - p.y)) /
                (lengths[(i + 3) % 4] * lengths[i])
            if (cos > .83) return 0.0
            anglePenalty += cos * .12
        }
        val border = pts.count { it.x <= 1 || it.y <= 1 || it.x >= w - 2 || it.y >= h - 2 }
        if (border == 4) return 0.0
        val shape = 1.0 - .22 * abs(ratio - 1.75) - anglePenalty
        return area * shape * (1.0 - border * .18)
    }

    /** Four point projective map. Keep a native Android fallback if edge detection is unavailable. */
    fun warp(source: Bitmap, quad: Quad, standardRatio: Boolean = false): Bitmap {
        val (rawW, rawH) = quad.outputSize(source.width, source.height)
        val w = if (standardRatio && rawH > rawW) (rawH / 1.8f).roundToInt() else rawW
        val h = if (standardRatio && rawW >= rawH) (rawW / 1.8f).roundToInt() else rawH
        val src = FloatArray(8) { i ->
            val point = quad[i / 2]
            if (i % 2 == 0) point.x * source.width else point.y * source.height
        }
        val dst = floatArrayOf(0f, 0f, w.toFloat(), 0f, w.toFloat(), h.toFloat(), 0f, h.toFloat())
        val projection = Matrix()
        require(projection.setPolyToPoly(src, 0, dst, 0, 4))
        val corrected = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(corrected).apply {
            drawColor(Color.WHITE)
            drawBitmap(source, projection, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        }
        return corrected
    }

    data class ScanResult(
        val bitmap: Bitmap,
        val text: String,
        val layout: OcrLayoutResult,
        val passTexts: List<String> = emptyList(),
        val passBoxes: List<List<OcrBox>> = emptyList(),
    )

    suspend fun recognize(bitmap: Bitmap): String = orientAndRecognize(bitmap).second

    suspend fun orientAndRecognize(bitmap: Bitmap): Pair<Bitmap, String> =
        orientAndRecognizeWithLayout(bitmap).let { it.bitmap to it.text }

    /**
     * Automatically orient the warped card to landscape upright using ML Kit line angles,
     * reconstruct 2D reading order (XY-cut column separation + noise filtering), and compare
     * against an OpenCV CLAHE/unsharp (plus auto-invert for dark cards) pass when helpful.
     * Always returns the clean original color bitmap for display/storage.
     */
    suspend fun orientAndRecognizeWithLayout(bitmap: Bitmap): ScanResult {
        val client = TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
        var activeTask: Task<Text>? = null
        suspend fun runPass(candidate: Bitmap): OcrPass {
            val task = client.process(InputImage.fromBitmap(candidate, 0))
            activeTask = task
            val result = task.await()
            activeTask = null
            val boxes = mutableListOf<OcrBox>()
            val angles = mutableListOf<Float>()
            val confs = mutableListOf<Float>()
            result.textBlocks.forEachIndexed { blockIdx, block ->
                for (line in block.lines) {
                    val box = line.boundingBox ?: continue
                    val conf = line.confidence
                    boxes.add(
                        OcrBox(
                            left = box.left,
                            top = box.top,
                            right = box.right,
                            bottom = box.bottom,
                            text = line.text,
                            confidence = conf,
                            blockId = blockIdx,
                            angle = line.angle,
                        )
                    )
                    angles.add(normalizedAbsAngle(line.angle))
                    if (conf > 0f) confs.add(conf)
                }
            }
            val layout = OcrLayout.analyze(boxes, candidate.width, candidate.height)
            val ordered = layout.text.ifBlank { result.text }
            val parsed = runCatching { CardParser.parse(ordered) }.getOrDefault(CardFields())
            val avgAngle = if (angles.isEmpty()) 0f else angles.average().toFloat()
            val avgConf = if (confs.isEmpty()) 0f else confs.average().toFloat()
            val score = scoreOrientation(ordered, parsed, avgAngle, avgConf)
            return OcrPass(candidate, ordered, layout, parsed, avgAngle, avgConf, score, candidate.width, candidate.height)
        }
        try {
            val pass0 = runPass(bitmap)
            val chosen: OcrPass = if (bitmap.height > bitmap.width) {
                // Warped card is portrait; prefer landscape (90° vs 270°) unless 0° is clearly upright vertical Hangul.
                val b90 = rotate(bitmap, 90f)
                val b270 = rotate(bitmap, 270f)
                val pass90 = runPass(b90)
                val pass270 = runPass(b270)
                val bestLandscape = if (pass270.score > pass90.score) pass270 else pass90
                val keepVertical = pass0.score > 150.0 &&
                    pass0.score > bestLandscape.score * 1.5 &&
                    pass0.avgAbsAngle < 20f &&
                    (pass0.parsed.name + pass0.parsed.company).any { it in '\uAC00'..'\uD7A3' }
                val winner = if (keepVertical) pass0 else bestLandscape
                if (b90 !== winner.bitmap) b90.recycle()
                if (b270 !== winner.bitmap) b270.recycle()
                winner
            } else if (pass0.avgAbsAngle in 55f..125f) {
                // Check sideways angles (55°..125°) BEFORE upside-down so 110°..125° is never skipped.
                val b90 = rotate(bitmap, 90f)
                val b270 = rotate(bitmap, 270f)
                val pass90 = runPass(b90)
                val pass270 = runPass(b270)
                val winner = listOf(pass0, pass90, pass270).maxBy { it.score }
                if (b90 !== winner.bitmap) b90.recycle()
                if (b270 !== winner.bitmap) b270.recycle()
                winner
            } else if (pass0.avgAbsAngle > 125f ||
                (pass0.score < 90.0 && pass0.parsed.phone1.isBlank() && pass0.parsed.email.isBlank())
            ) {
                // Card is already landscape but may be upside down (180°).
                val b180 = rotate(bitmap, 180f)
                val pass180 = runPass(b180)
                if (pass180.score > pass0.score + 15.0) pass180
                else {
                    b180.recycle()
                    pass0
                }
            } else {
                pass0
            }

            // Stage 2 OCR pass: run OpenCV CLAHE + unsharp (+ dark-card auto-invert) when original
            // pass isn't already crisp and complete. Always keep `chosen.bitmap` (clean original color)
            // and rescale any enhanced-pass OcrBox coordinates back to `chosen.bitmap`'s space.
            var bestText = chosen.text
            var bestLayout = chosen.layout
            var bestScore = chosen.score
            val collectedPasses = linkedSetOf(chosen.text)
            val collectedPassBoxes = mutableListOf(chosen.layout.boxes)

            fun rescaleBoxes(layout: OcrLayoutResult, passW: Int, passH: Int): OcrLayoutResult {
                if (passW <= 0 || passH <= 0 || (passW == chosen.bitmap.width && passH == chosen.bitmap.height)) {
                    return layout
                }
                val sx = chosen.bitmap.width.toFloat() / passW.toFloat()
                val sy = chosen.bitmap.height.toFloat() / passH.toFloat()
                return layout.copy(
                    boxes = layout.boxes.map { b ->
                        b.copy(
                            left = (b.left * sx).roundToInt(),
                            top = (b.top * sy).roundToInt(),
                            right = (b.right * sx).roundToInt(),
                            bottom = (b.bottom * sy).roundToInt(),
                        )
                    }
                )
            }

            val alreadyCrisp = chosen.avgConf >= 0.88f &&
                chosen.parsed.name.isNotBlank() &&
                chosen.parsed.phone1.isNotBlank() &&
                chosen.parsed.email.isNotBlank() &&
                chosen.parsed.address.isNotBlank()
            if (cvReady && !alreadyCrisp) {
                val dark = isDarkCard(chosen.bitmap)
                val enhanced = enhanceForOcr(chosen.bitmap, invert = false)
                if (enhanced != null) {
                    try {
                        val enhPass = runPass(enhanced)
                        val scaledEnh = rescaleBoxes(enhPass.layout, enhPass.passW, enhPass.passH)
                        if (enhPass.text.isNotBlank()) {
                            collectedPasses.add(enhPass.text)
                            collectedPassBoxes.add(scaledEnh.boxes)
                        }
                        if (enhPass.score > bestScore + 4.0) {
                            bestText = enhPass.text
                            bestLayout = scaledEnh
                            bestScore = enhPass.score
                        }
                    } finally {
                        enhanced.recycle()
                    }
                }
                if (dark || bestScore < 120.0) {
                    val inverted = enhanceForOcr(chosen.bitmap, invert = true)
                    if (inverted != null) {
                        try {
                            val invPass = runPass(inverted)
                            val scaledInv = rescaleBoxes(invPass.layout, invPass.passW, invPass.passH)
                            if (invPass.text.isNotBlank()) {
                                collectedPasses.add(invPass.text)
                                collectedPassBoxes.add(scaledInv.boxes)
                            }
                            if (invPass.score > bestScore + 4.0) {
                                bestText = invPass.text
                                bestLayout = scaledInv
                            }
                        } finally {
                            inverted.recycle()
                        }
                    }
                }
            }
            return ScanResult(chosen.bitmap, bestText, bestLayout, collectedPasses.toList(), collectedPassBoxes)
        } finally {
            val pending = activeTask
            if (pending != null) pending.addOnCompleteListener { client.close() }
            else client.close()
        }
    }

    private fun isDarkCard(bitmap: Bitmap): Boolean {
        if (!cvReady) return false
        val scale = minOf(1f, 160f / maxOf(bitmap.width, bitmap.height).coerceAtLeast(1))
        val w = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
        val h = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
        val tiny = Bitmap.createScaledBitmap(bitmap, w, h, true)
        val rgba = Mat()
        val gray = Mat()
        return try {
            Utils.bitmapToMat(tiny, rgba)
            Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
            Core.mean(gray).`val`[0] < 105.0
        } catch (_: Exception) {
            false
        } finally {
            rgba.release()
            gray.release()
            if (tiny !== bitmap) tiny.recycle()
        }
    }

    /**
     * Lightweight OpenCV OCR enhancement: bicubic upscale for small text, CLAHE local
     * contrast normalization (fixes shadows & glare), optional invert for dark cards,
     * and gentle unsharp masking.
     */
    internal fun enhanceForOcr(source: Bitmap, invert: Boolean): Bitmap? {
        if (!cvReady) return null
        val srcRgba = Mat()
        val lab = Mat()
        val channels = ArrayList<Mat>()
        val enhancedL = Mat()
        val blurred = Mat()
        val sharp = Mat()
        val outGray = Mat()
        val outRgba = Mat()
        val scaled = if (source.width < 1300 && source.width > 0) {
            val factor = minOf(2.0f, 1600f / source.width).coerceAtLeast(1.25f)
            val nw = (source.width * factor).roundToInt().coerceAtMost(2200)
            val nh = (source.height * factor).roundToInt().coerceAtMost(2200)
            Bitmap.createScaledBitmap(source, nw, nh, true)
        } else source
        return try {
            Utils.bitmapToMat(scaled, srcRgba)
            val bgr = Mat()
            try {
                Imgproc.cvtColor(srcRgba, bgr, Imgproc.COLOR_RGBA2BGR)
                Imgproc.cvtColor(bgr, lab, Imgproc.COLOR_BGR2Lab)
            } finally {
                bgr.release()
            }
            Core.split(lab, channels)
            val lChan = channels[0]
            val clahe = Imgproc.createCLAHE(2.2, Size(8.0, 8.0))
            clahe.apply(lChan, enhancedL)
            if (invert) {
                Core.bitwise_not(enhancedL, enhancedL)
            }
            Imgproc.GaussianBlur(enhancedL, blurred, Size(0.0, 0.0), 1.2)
            Core.addWeighted(enhancedL, 1.32, blurred, -0.32, 0.0, sharp)
            Core.normalize(sharp, outGray, 0.0, 255.0, Core.NORM_MINMAX)
            Imgproc.cvtColor(outGray, outRgba, Imgproc.COLOR_GRAY2RGBA)
            val result = Bitmap.createBitmap(outRgba.cols(), outRgba.rows(), Bitmap.Config.ARGB_8888)
            Utils.matToBitmap(outRgba, result)
            result
        } catch (_: Exception) {
            null
        } finally {
            channels.forEach { it.release() }
            listOf(srcRgba, lab, enhancedL, blurred, sharp, outGray, outRgba).forEach { it.release() }
            if (scaled !== source) scaled.recycle()
        }
    }

    private data class OcrPass(
        val bitmap: Bitmap,
        val text: String,
        val layout: OcrLayoutResult,
        val parsed: CardFields,
        val avgAbsAngle: Float,
        val avgConf: Float,
        val score: Double,
        val passW: Int,
        val passH: Int,
    )

    private fun normalizedAbsAngle(rawDegrees: Float): Float {
        var a = abs(rawDegrees) % 360f
        if (a > 180f) a = 360f - a
        return a
    }

    private fun scoreOrientation(text: String, parsed: CardFields, avgAbsAngle: Float, avgConf: Float): Double {
        if (text.isBlank()) return -avgAbsAngle * 1.5
        val hangulCount = text.count { it in '\uAC00'..'\uD7A3' }
        val asciiCount = text.count { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }
        var score = minOf(hangulCount, 80) * 3.0 + minOf(asciiCount, 60) * 0.5
        if (parsed.name.isNotBlank()) score += if (parsed.name.any { it in '\uAC00'..'\uD7A3' }) 80.0 else 45.0
        if (parsed.company.isNotBlank()) score += if (parsed.company.any { it in '\uAC00'..'\uD7A3' }) 50.0 else 30.0
        if (parsed.department.isNotBlank()) score += 20.0
        if (parsed.title.isNotBlank()) score += 25.0
        if (parsed.phone1.isNotBlank()) score += 55.0
        if (parsed.phone2.isNotBlank()) score += 20.0
        if (parsed.fax.isNotBlank()) score += 20.0
        if (parsed.email.isNotBlank()) score += 45.0
        if (parsed.address.isNotBlank()) score += if (parsed.address.any { it in '\uAC00'..'\uD7A3' }) 45.0 else 25.0
        if (parsed.website.isNotBlank()) score += 20.0
        if (avgConf > 0f) score += avgConf * 15.0
        score -= avgAbsAngle * 1.5
        return score
    }

}

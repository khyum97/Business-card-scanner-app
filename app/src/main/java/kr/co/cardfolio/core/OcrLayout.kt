package kr.co.cardfolio.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Geometry + confidence metadata extracted from an OCR engine line or element. */
data class OcrBox(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val text: String,
    val confidence: Float = 0f,
    val blockId: Int = -1,
    val angle: Float = 0f,
) {
    val width: Int get() = (right - left).coerceAtLeast(1)
    val height: Int get() = (bottom - top).coerceAtLeast(1)
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f
}

/** Structured result preserving 2D reading order, size hints, and low-confidence notes. */
data class OcrLayoutResult(
    val text: String,
    val droppedNoiseCount: Int = 0,
    val largeTextHints: List<String> = emptyList(),
    val columnCount: Int = 1,
    val boxes: List<OcrBox> = emptyList(),
)

/**
 * Pure-Kotlin 2D layout analyzer for business cards.
 *
 * Instead of flattening all OCR lines strictly by Y (which merges left/right
 * columns and breaks multi-line addresses), this:
 *   1. Drops very-low-confidence decorative/watermark fragments.
 *   2. Pairs standalone labels (`T`, `F`, `M`, `C.P`, `H·P`, `E-mail`, `주소`, ...)
 *      with their immediately adjacent value on the same horizontal band so a
 *      vertical gutter between label and number never splits them apart.
 *   3. Applies recursive XY-cut (horizontal/vertical empty whitespace gutters) to
 *      separate independent columns/regions before reading each region top-to-bottom.
 */
object OcrLayout {
    private val STANDALONE_LABEL_SET = setOf(
        "t", "tel", "phone", "direct", "d", "p", "m", "mob", "mobile", "c", "cell",
        "hp", "h.p", "h·p", "h/p", "cp", "c.p", "c·p", "c/p", "f", "fax", "t/f", "tel/fax",
        "e", "email", "e-mail", "e.mail", "mail", "w", "web", "website", "url", "homepage",
        "h", "a", "addr", "address", "office",
        "전화", "대표", "대표전화", "대표번호", "직통", "직통전화", "휴대폰", "휴대전화", "핸드폰",
        "팩스", "모사전송", "이메일", "메일", "주소", "본사", "지사", "홈페이지", "웹", "웹사이트"
    )

    private val PURE_NOISE_PUNCT = Regex("^[\\s.,:;|/\\\\~`^_*+=<>(){}\\[\\]\"'·•●○■□◆◇★☆-]+$")

    fun isStandaloneLabel(raw: String): Boolean {
        val norm = raw.trim().trimEnd(':', '.', ',', '/', '·').lowercase()
        return norm in STANDALONE_LABEL_SET
    }

    fun analyze(rawBoxes: List<OcrBox>, pageWidth: Int = 0, pageHeight: Int = 0): OcrLayoutResult {
        val cleaned = rawBoxes.mapNotNull { box ->
            val trimmed = box.text.trim()
            if (trimmed.isEmpty() || box.right <= box.left || box.bottom <= box.top) null
            else box.copy(text = trimmed)
        }
        if (cleaned.isEmpty()) return OcrLayoutResult("")

        // 1. Filter out decorative / watermark / pure punctuation noise.
        val filtered = ArrayList<OcrBox>(cleaned.size)
        var dropped = 0
        for (box in cleaned) {
            if (isNoiseBox(box)) dropped++ else filtered.add(box)
        }
        if (filtered.isEmpty()) return OcrLayoutResult("", droppedNoiseCount = dropped)

        val heights = filtered.map { it.height }.sorted()
        val medianH = heights[heights.size / 2].toFloat().coerceAtLeast(1f)
        val effPageW = if (pageWidth > 0) pageWidth else filtered.maxOf { it.right } - filtered.minOf { it.left }

        // Large-font hints (e.g. printed person name / company title).
        val largeHints = filtered
            .filter { it.height >= medianH * 1.32f && it.text.length in 2..20 && !isStandaloneLabel(it.text) }
            .sortedByDescending { it.height }
            .map { it.text }
            .distinct()

        // 2. Bind standalone labels to their right-hand value on the same band FIRST
        //    so XY-cut never cleaves a label away from its own phone/email/address value.
        val paired = bindStandaloneLabels(filtered, medianH)

        // 3. Also fuse adjacent fragments on the same line whose horizontal gap is small
        //    (e.g. "T:" + "010-..." or "서울시" + "강남구" split into separate OCR boxes).
        val merged = mergeCloseHorizontalPeers(paired, medianH)

        // 4. Recursive XY-cut layout ordering.
        val regions = mutableListOf<List<OcrBox>>()
        xyCut(merged, medianH, effPageW, depth = 0, out = regions)
        val columnCount = estimateColumnRegions(merged, medianH, effPageW)

        // 5. Render each independent region top-to-bottom.
        val linesOut = mutableListOf<String>()
        for (region in regions) {
            val rows = groupRows(region)
            for (row in rows) {
                val rendered = renderRow(row)
                if (rendered.isNotBlank()) linesOut.add(rendered)
            }
        }
        return OcrLayoutResult(
            text = linesOut.joinToString("\n"),
            droppedNoiseCount = dropped,
            largeTextHints = largeHints,
            columnCount = columnCount,
            boxes = filtered,
        )
    }

    private fun isNoiseBox(box: OcrBox): Boolean {
        val t = box.text
        if (PURE_NOISE_PUNCT.matches(t)) return true
        // Keep anything with contact markers even if ML Kit reported low confidence.
        val hasContactSignal = '@' in t || t.count(Char::isDigit) >= 6 || isStandaloneLabel(t)
        if (hasContactSignal) return false
        val conf = box.confidence
        if (conf > 0f) {
            // Very low confidence fragments are almost always logo art or paper grain.
            if (conf < 0.25f) return true
            val hangul = t.count { it in '\uAC00'..'\uD7A3' }
            val alnum = t.count { it.isLetterOrDigit() }
            if (conf < 0.40f && hangul < 2 && alnum <= 3) return true
        }
        return false
    }

    private fun sameHorizontalBand(a: OcrBox, b: OcrBox): Boolean {
        val minH = min(a.height, b.height).toFloat()
        if (abs(a.centerY - b.centerY) <= minH * 0.50f) return true
        val overlap = min(a.bottom, b.bottom) - max(a.top, b.top)
        return overlap >= minH * 0.55f
    }

    private fun bindStandaloneLabels(boxes: List<OcrBox>, medianH: Float): List<OcrBox> {
        val used = BooleanArray(boxes.size)
        val sorted = boxes.sortedWith(compareBy({ it.top }, { it.left }))
        val out = mutableListOf<OcrBox>()
        var i = 0
        while (i < sorted.size) {
            if (used[i]) {
                i++
                continue
            }
            var cur = sorted[i]
            if (isStandaloneLabel(cur.text)) {
                // Find the closest unconsumed box directly to the right on the same row.
                val maxGap = max(cur.height, medianH.toInt()) * 5.0f
                var bestIdx = -1
                var bestGap = Float.MAX_VALUE
                for (j in sorted.indices) {
                    if (j == i || used[j]) continue
                    val cand = sorted[j]
                    if (!sameHorizontalBand(cur, cand)) continue
                    val gap = (cand.left - cur.right).toFloat()
                    if (gap in (-cur.height * 0.6f)..maxGap && gap < bestGap) {
                        bestGap = gap
                        bestIdx = j
                    }
                }
                if (bestIdx >= 0) {
                    val value = sorted[bestIdx]
                    used[bestIdx] = true
                    cur = unionBox(cur, value, sep = " ")
                }
            }
            used[i] = true
            out.add(cur)
            i++
        }
        return out
    }

    private fun mergeCloseHorizontalPeers(boxes: List<OcrBox>, medianH: Float): List<OcrBox> {
        val sorted = boxes.sortedWith(compareBy({ it.top }, { it.left })).toMutableList()
        var changed = true
        while (changed) {
            changed = false
            outer@ for (i in sorted.indices) {
                val a = sorted[i]
                for (j in i + 1 until sorted.size) {
                    val b = sorted[j]
                    if (!sameHorizontalBand(a, b)) continue
                    val left = if (a.left <= b.left) a else b
                    val right = if (a.left <= b.left) b else a
                    val gap = right.left - left.right
                    val refH = min(left.height, right.height).toFloat().coerceAtLeast(medianH * 0.6f)
                    // Only merge if genuinely close (same phrase/column) and heights are compatible.
                    val heightRatio = max(left.height, right.height).toFloat() / min(left.height, right.height).toFloat()
                    if (gap <= refH * 1.45f && gap >= -refH * 0.6f && heightRatio <= 1.85f) {
                        val merged = unionBox(left, right, sep = " ")
                        sorted[i] = merged
                        sorted.removeAt(j)
                        changed = true
                        break@outer
                    }
                }
            }
        }
        return sorted
    }

    private fun unionBox(a: OcrBox, b: OcrBox, sep: String): OcrBox {
        val conf = when {
            a.confidence > 0f && b.confidence > 0f -> (a.confidence + b.confidence) / 2f
            a.confidence > 0f -> a.confidence
            else -> b.confidence
        }
        return OcrBox(
            left = min(a.left, b.left),
            top = min(a.top, b.top),
            right = max(a.right, b.right),
            bottom = max(a.bottom, b.bottom),
            text = "${a.text}$sep${b.text}".trim(),
            confidence = conf,
            blockId = if (a.blockId == b.blockId) a.blockId else -1,
            angle = (a.angle + b.angle) / 2f,
        )
    }

    private fun findBestGap(
        intervals: List<Pair<Int, Int>>,
        minGap: Float,
    ): Pair<Float, Float>? {
        if (intervals.size < 2) return null
        val sorted = intervals.sortedBy { it.first }
        var curEnd = sorted[0].second
        var bestPos = 0f
        var bestWidth = -1f
        for (i in 1 until sorted.size) {
            val (start, end) = sorted[i]
            val gap = (start - curEnd).toFloat()
            if (gap >= minGap && gap > bestWidth) {
                bestWidth = gap
                bestPos = (curEnd + start) / 2f
            }
            if (end > curEnd) curEnd = end
        }
        return if (bestWidth >= minGap) bestPos to bestWidth else null
    }

    private fun estimateColumnRegions(boxes: List<OcrBox>, medianH: Float, pageWidth: Int): Int {
        val minXGutter = max(medianH * 1.9f, pageWidth * 0.055f)
        val sorted = boxes.map { it.left to it.right }.sortedBy { it.first }
        var cols = 1
        var curEnd = sorted[0].second
        for (i in 1 until sorted.size) {
            val (s, e) = sorted[i]
            if (s - curEnd >= minXGutter) cols++
            if (e > curEnd) curEnd = e
        }
        return cols
    }

    private fun xyCut(
        boxes: List<OcrBox>,
        medianH: Float,
        pageWidth: Int,
        depth: Int,
        out: MutableList<List<OcrBox>>,
    ) {
        if (boxes.size <= 1 || depth >= 8) {
            if (boxes.isNotEmpty()) out.add(boxes)
            return
        }
        val regionW = boxes.maxOf { it.right } - boxes.minOf { it.left }
        val minXGutter = max(medianH * 1.9f, min(pageWidth, regionW) * 0.055f)
        val minYGutter = medianH * 0.85f

        val vGap = findBestGap(boxes.map { it.left to it.right }, minXGutter)
        val hGap = findBestGap(boxes.map { it.top to it.bottom }, minYGutter)

        // Prefer vertical (left/right column) split when it clearly separates two multi-line columns
        // OR when there is no wider horizontal banner separator above/below it.
        val doVertical = when {
            vGap == null -> false
            hGap == null -> true
            else -> {
                val (vx, vw) = vGap
                val leftBoxes = boxes.filter { it.centerX < vx }
                val rightBoxes = boxes.filter { it.centerX >= vx }
                val bothMultiLine = leftBoxes.size >= 2 && rightBoxes.size >= 2
                bothMultiLine && vw >= hGap.second * 1.1f
            }
        }

        if (doVertical && vGap != null) {
            val cutX = vGap.first
            val left = boxes.filter { it.centerX < cutX }
            val right = boxes.filter { it.centerX >= cutX }
            if (left.isNotEmpty() && right.isNotEmpty()) {
                xyCut(left, medianH, pageWidth, depth + 1, out)
                xyCut(right, medianH, pageWidth, depth + 1, out)
                return
            }
        }

        if (hGap != null) {
            val cutY = hGap.first
            val top = boxes.filter { it.centerY < cutY }
            val bottom = boxes.filter { it.centerY >= cutY }
            if (top.isNotEmpty() && bottom.isNotEmpty()) {
                xyCut(top, medianH, pageWidth, depth + 1, out)
                xyCut(bottom, medianH, pageWidth, depth + 1, out)
                return
            }
        }

        // Fallback: check if a vertical gutter still exists even when hGap was slightly taller
        // (handles side-by-side single-line or asymmetric logo + info blocks).
        if (vGap != null) {
            val cutX = vGap.first
            val left = boxes.filter { it.centerX < cutX }
            val right = boxes.filter { it.centerX >= cutX }
            if (left.isNotEmpty() && right.isNotEmpty()) {
                xyCut(left, medianH, pageWidth, depth + 1, out)
                xyCut(right, medianH, pageWidth, depth + 1, out)
                return
            }
        }

        out.add(boxes)
    }

    private fun groupRows(boxes: List<OcrBox>): List<List<OcrBox>> {
        val rows = mutableListOf<MutableList<OcrBox>>()
        for (box in boxes.sortedBy { it.centerY }) {
            val last = rows.lastOrNull()
            val ref = last?.firstOrNull()
            if (ref != null && sameHorizontalBand(ref, box)) {
                last.add(box)
            } else {
                rows.add(mutableListOf(box))
            }
        }
        return rows
    }

    private fun renderRow(row: List<OcrBox>): String {
        val sorted = row.sortedBy { it.left }
        return buildString {
            var lastRight: Int? = null
            for (item in sorted) {
                if (isNotEmpty()) {
                    val gap = item.left - (lastRight ?: 0)
                    val distant = gap > item.height * 1.8f
                    val afterLabel = isStandaloneLabel(toString().substringAfterLast('|'))
                    append(if (distant && !afterLabel) " | " else " ")
                }
                append(item.text)
                lastRight = item.right
            }
        }
    }
}

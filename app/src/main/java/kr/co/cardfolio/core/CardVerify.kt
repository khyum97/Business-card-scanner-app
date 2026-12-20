package kr.co.cardfolio.core

import kotlin.math.max
import kotlin.math.min

/** Ephemeral (in-memory only, never written to DB) OCR proof for one side of a card. */
data class ScanProof(
    val boxes: List<OcrBox>,
    val passTexts: List<String>,
    val width: Int,
    val height: Int,
    val isBack: Boolean = false,
    /** Normalized-coordinate OCR boxes for each pass (same coordinate space as `boxes`). */
    val passBoxes: List<List<OcrBox>> = emptyList(),
)

/** Matched line snippet + optional cross-pass OCR disagreement for user verification. */
data class VerifySnippet(
    val cropBox: OcrBox,
    val isBack: Boolean,
    val primaryLine: String,
    val altLine: String?,
    val diffIndices: Set<Int>,
    val altDiffIndices: Set<Int> = emptySet(),
    val hasDisagreement: Boolean,
)

/**
 * Pure-Kotlin helper that links a parsed phone/fax/email field back to the exact
 * printed line bounding box on the rectified card image and highlights positions
 * where the original vs enhanced OCR passes disagreed.
 */
object CardVerify {

    fun findSnippet(
        fieldLabel: String,
        value: String,
        frontProof: ScanProof?,
        backProof: ScanProof?,
        isPhone: Boolean,
    ): VerifySnippet? {
        val target = value.trim()
        if (target.isEmpty()) return null

        val proofs = listOfNotNull(frontProof, backProof)
        // P1 fix: 3-tier matching across BOTH sides so substring hits never hide exact token matches:
        //   Tier 1: normalized full token equality (e.g. "ann@example.com" != "joann@example.com")
        //   Tier 2: normalized substring containment
        //   Tier 3: fuzzy similarity fallback
        var bestProof: ScanProof? = null
        var bestBox: OcrBox? = null
        for (proof in proofs) {
            val tokenExact = findTokenExactBox(target, proof.boxes, isPhone)
            if (tokenExact != null) {
                bestProof = proof
                bestBox = tokenExact
                break
            }
        }
        if (bestBox == null) {
            for (proof in proofs) {
                val contains = findContainsBox(target, proof.boxes, isPhone)
                if (contains != null) {
                    bestProof = proof
                    bestBox = contains
                    break
                }
            }
        }
        if (bestBox == null) {
            var bestScore = 0.0
            for (proof in proofs) {
                val fuzzy = findFuzzyBox(target, proof.boxes, isPhone) ?: continue
                if (fuzzy.second > bestScore) {
                    bestScore = fuzzy.second
                    bestProof = proof
                    bestBox = fuzzy.first
                }
            }
        }
        val proof = bestProof ?: return null
        val matchBox = bestBox ?: return null
        val crop = paddedBox(matchBox, proof.width, proof.height)
        val altLine = findAltPassLine(target, matchBox, proof, isPhone)
        val (primaryDiffs, altDiffs) = if (altLine != null) {
            val pCmp = if (isPhone) normalizePhoneTokensInLine(matchBox.text) else matchBox.text
            val aCmp = if (isPhone) normalizePhoneTokensInLine(altLine) else altLine
            alignedDiffIndices(pCmp, aCmp, isPhone)
        } else {
            emptySet<Int>() to emptySet()
        }
        val primaryNorm = if (isPhone) normPhone(matchBox.text) else normEmail(matchBox.text)
        val altNorm = if (altLine != null) (if (isPhone) normPhone(altLine) else normEmail(altLine)) else primaryNorm
        return VerifySnippet(
            cropBox = crop,
            isBack = proof.isBack,
            primaryLine = matchBox.text,
            altLine = altLine,
            diffIndices = primaryDiffs,
            altDiffIndices = altDiffs,
            hasDisagreement = altLine != null && (primaryNorm != altNorm || primaryDiffs.isNotEmpty() || altDiffs.isNotEmpty()),
        )
    }

    fun hasDisagreement(
        value: String,
        frontProof: ScanProof?,
        backProof: ScanProof?,
        isPhone: Boolean,
    ): Boolean = findSnippet("", value, frontProof, backProof, isPhone)?.hasDisagreement == true

    /** Backwards-compatible single-side diff indices helper (used by UI / tests). */
    internal fun disagreementIndices(primary: String, alt: String, isPhone: Boolean): Set<Int> =
        alignedDiffIndices(primary, alt, isPhone).first

    /**
     * Bidirectional Levenshtein-aligned character diff indices so insertions/deletions
     * highlight only the changed characters rather than shifting the rest of the line,
     * and trailing missing/extra digits always trigger disagreement.
     */
    internal fun alignedDiffIndices(primary: String, alt: String, isPhone: Boolean): Pair<Set<Int>, Set<Int>> {
        val n = primary.length
        val m = alt.length
        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in 0..n) dp[i][0] = i
        for (j in 0..m) dp[0][j] = j
        for (i in 1..n) {
            for (j in 1..m) {
                val cost = if (primary[i - 1] == alt[j - 1]) 0 else 1
                dp[i][j] = min(
                    min(dp[i - 1][j] + 1, dp[i][j - 1] + 1),
                    dp[i - 1][j - 1] + cost,
                )
            }
        }
        val pDiff = linkedSetOf<Int>()
        val aDiff = linkedSetOf<Int>()
        var i = n
        var j = m
        while (i > 0 || j > 0) {
            when {
                i > 0 && j > 0 && dp[i][j] == dp[i - 1][j - 1] && primary[i - 1] == alt[j - 1] -> {
                    i--
                    j--
                }
                i > 0 && j > 0 && dp[i][j] == dp[i - 1][j - 1] + 1 -> {
                    if (isSignificantDiff(primary[i - 1], isPhone) || isSignificantDiff(alt[j - 1], isPhone)) {
                        pDiff.add(i - 1)
                        aDiff.add(j - 1)
                    }
                    i--
                    j--
                }
                i > 0 && dp[i][j] == dp[i - 1][j] + 1 -> {
                    if (isSignificantDiff(primary[i - 1], isPhone)) pDiff.add(i - 1)
                    i--
                }
                else -> {
                    if (isSignificantDiff(alt[j - 1], isPhone)) aDiff.add(j - 1)
                    j--
                }
            }
        }
        return pDiff to aDiff
    }

    private fun isSignificantDiff(c: Char, isPhone: Boolean): Boolean =
        if (isPhone) c.isDigit() || c == '+' else !c.isWhitespace()

    private fun normalizePhoneLookalikes(s: String): String = buildString(s.length) {
        for (c in s) {
            append(
                when (c) {
                    'O', 'o' -> '0'
                    'I', 'l' -> '1'
                    else -> c
                }
            )
        }
    }

    /** Normalize O/o->0 and I/l->1 ONLY inside matched phone-number tokens so "Tel" vs "TEL" never triggers diffs. */
    private fun normalizePhoneTokensInLine(line: String): String =
        PHONE_TOKEN_REGEX.replace(line) { m -> normalizePhoneLookalikes(m.value) }

    private fun normPhone(s: String): String {
        val tokens = extractNormPhoneTokens(s)
        return if (tokens.isNotEmpty()) tokens.joinToString("") else s.filter { it.isDigit() }
    }
    private fun normEmail(s: String): String = s.lowercase().replace(" ", "").replace(',', '.')

    private val EMAIL_TOKEN_REGEX = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:[.,][A-Za-z0-9-]+)*[.,][A-Za-z]{2,15}")
    private val PHONE_TOKEN_REGEX = Regex("\\+?[0-9OoIl][0-9OoIl().\\-\\s]{5,22}[0-9OoIl]")

    private fun extractNormPhoneTokens(text: String): List<String> =
        PHONE_TOKEN_REGEX.findAll(text).mapNotNull { m ->
            val digits = m.value.map {
                when (it) {
                    'O', 'o' -> '0'
                    'I', 'l' -> '1'
                    else -> it
                }
            }.filter { it.isDigit() }.joinToString("")
            digits.takeIf { it.length >= 4 }
        }.toList()

    private fun extractNormEmailTokens(text: String): List<String> =
        EMAIL_TOKEN_REGEX.findAll(text).map { m ->
            normEmail(m.value)
        }.toList()

    private fun findTokenExactBox(target: String, boxes: List<OcrBox>, isPhone: Boolean): OcrBox? {
        if (boxes.isEmpty()) return null
        if (isPhone) {
            val tDigits = normPhone(target)
            if (tDigits.length < 4) return null
            return boxes.filter { box ->
                normPhone(box.text) == tDigits || tDigits in extractNormPhoneTokens(box.text)
            }.minByOrNull { it.text.length }
        } else {
            val tEmail = normEmail(target)
            if (tEmail.length < 4) return null
            return boxes.filter { box ->
                val compact = box.text.lowercase().replace(Regex("\\s*@\\s*"), "@").replace(Regex("\\.\\s+"), ".")
                normEmail(box.text) == tEmail || tEmail in extractNormEmailTokens(compact)
            }.minByOrNull { it.text.length }
        }
    }

    private fun findContainsBox(target: String, boxes: List<OcrBox>, isPhone: Boolean): OcrBox? {
        if (boxes.isEmpty()) return null
        if (isPhone) {
            val tDigits = normPhone(target)
            if (tDigits.length < 4) return null
            return boxes.filter { normPhone(it.text).contains(tDigits) }.minByOrNull { it.text.length }
        } else {
            val tEmail = normEmail(target)
            if (tEmail.length < 4) return null
            return boxes.filter { normEmail(it.text).contains(tEmail) }.minByOrNull { it.text.length }
        }
    }

    private fun findFuzzyBox(target: String, boxes: List<OcrBox>, isPhone: Boolean): Pair<OcrBox, Double>? {
        if (boxes.isEmpty()) return null
        if (isPhone) {
            val tDigits = normPhone(target)
            if (tDigits.length < 4) return null
            return boxes.mapNotNull { box ->
                val bDigits = normPhone(box.text)
                if (bDigits.length < 4) return@mapNotNull null
                val score = digitOverlapScore(tDigits, bDigits)
                if (score >= 0.72) box to score else null
            }.maxByOrNull { it.second }
        } else {
            val tEmail = normEmail(target)
            val localPart = tEmail.substringBefore('@')
            if (localPart.length < 2) return null
            val hit = boxes.firstOrNull { normEmail(it.text).contains(localPart) && '@' in it.text } ?: return null
            return hit to charSimilarity(tEmail, normEmail(hit.text))
        }
    }

    private fun boxesSameSpot(a: OcrBox, b: OcrBox): Boolean {
        val overlapX = min(a.right, b.right) - max(a.left, b.left)
        val overlapY = min(a.bottom, b.bottom) - max(a.top, b.top)
        if (overlapX <= 0 || overlapY <= 0) return false
        val minH = min(a.height, b.height).toFloat().coerceAtLeast(1f)
        val minW = min(a.width, b.width).toFloat().coerceAtLeast(1f)
        return overlapY >= minH * 0.50f && overlapX >= minW * 0.45f
    }

    private fun findAltPassLine(
        target: String,
        primaryBox: OcrBox,
        proof: ScanProof,
        isPhone: Boolean,
    ): String? {
        val primaryLine = primaryBox.text
        val pNorm = if (isPhone) normPhone(primaryLine) else normEmail(primaryLine)
        val tNorm = if (isPhone) normPhone(target) else normEmail(target)

        // P1 fix: when per-pass coordinates exist, ONLY compare boxes located at the same
        // physical spot on the card so a fax line is never mistaken as an alt reading of a phone line.
        val candidates: List<String> = if (proof.passBoxes.size >= 2) {
            proof.passBoxes.flatMap { passList ->
                passList.filter { boxesSameSpot(primaryBox, it) }.map { it.text.trim() }
            }.filter { it.isNotEmpty() }.distinct()
        } else if (proof.passTexts.size >= 2) {
            proof.passTexts.flatMap { it.lines() }.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        } else {
            return null
        }

        var bestLine: String? = null
        var bestScore = 0.0
        for (line in candidates) {
            if (line == primaryLine) continue
            val lNorm = if (isPhone) normPhone(line) else normEmail(line)
            if (lNorm.isEmpty() || lNorm == pNorm) continue
            val score = if (isPhone) digitOverlapScore(tNorm, lNorm) else charSimilarity(tNorm, lNorm)
            if (score >= 0.65 && score > bestScore) {
                bestScore = score
                bestLine = line
            }
        }
        return bestLine
    }

    private fun digitOverlapScore(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        if (b.contains(a) || a.contains(b)) {
            return min(a.length, b.length).toDouble() / max(a.length, b.length).toDouble() + 0.25
        }
        val maxLen = max(a.length, b.length)
        val dist = levenshtein(a, b)
        return (1.0 - dist.toDouble() / maxLen.toDouble()).coerceAtLeast(0.0)
    }

    private fun charSimilarity(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val dist = levenshtein(a, b)
        return (1.0 - dist.toDouble() / max(a.length, b.length).toDouble()).coerceAtLeast(0.0)
    }

    private fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        val prev = IntArray(b.length + 1) { it }
        val cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = min(min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost)
            }
            cur.copyInto(prev)
        }
        return prev[b.length]
    }

    private fun paddedBox(box: OcrBox, pageW: Int, pageH: Int): OcrBox {
        val padX = max(24, (box.height * 0.9f).toInt())
        val padY = max(18, (box.height * 0.65f).toInt())
        val maxW = if (pageW > 0) pageW else box.right + padX
        val maxH = if (pageH > 0) pageH else box.bottom + padY
        return box.copy(
            left = (box.left - padX).coerceAtLeast(0),
            top = (box.top - padY).coerceAtLeast(0),
            right = (box.right + padX).coerceAtMost(maxW),
            bottom = (box.bottom + padY).coerceAtMost(maxH),
        )
    }
}
